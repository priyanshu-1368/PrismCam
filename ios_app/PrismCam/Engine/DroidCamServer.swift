import Foundation
import Darwin

struct DroidCamServerMetrics {
    var isRunning: Bool = false
    var isPaused: Bool = false
    var connectedClients: Int = 0
    var droidCamClients: Int = 0
    var audioClients: Int = 0
    var lastClientIp: String? = nil
    var servedFps: Int = 0
    var bitrateMbps: Float = 0
    var latencyMs: Int = 0
}

private final class PacketSlot {
    let data: Data
    let ptsUs: Int64
    let isKeyFrame: Bool
    let configGen: Int64
    let configBytes: Data?

    init(data: Data, ptsUs: Int64, isKeyFrame: Bool, configGen: Int64, configBytes: Data?) {
        self.data = data
        self.ptsUs = ptsUs
        self.isKeyFrame = isKeyFrame
        self.configGen = configGen
        self.configBytes = configBytes
    }
}

/// Bounded drop-oldest per-client packet queue so slow Wi-Fi never stalls camera capture.
private final class ClientPacketQueue {
    private let cond = NSCondition()
    private var items: [PacketSlot] = []
    private let capacity: Int
    private var closed = false

    init(capacity: Int) { self.capacity = capacity }

    func enqueue(_ item: PacketSlot) {
        cond.lock()
        if closed { cond.unlock(); return }
        if items.count >= capacity {
            items.removeFirst()
        }
        items.append(item)
        cond.signal()
        cond.unlock()
    }

    func dequeue(timeoutSec: TimeInterval) -> PacketSlot? {
        cond.lock()
        let deadline = Date(timeIntervalSinceNow: timeoutSec)
        while items.isEmpty && !closed {
            if !cond.wait(until: deadline) { break }
        }
        let item = items.isEmpty ? nil : items.removeFirst()
        cond.unlock()
        return item
    }

    func close() {
        cond.lock()
        closed = true
        items.removeAll()
        cond.broadcast()
        cond.unlock()
    }
}

private final class StreamClient {
    let fd: Int32
    let ip: String
    let kind: String // "avc", "hevc", "mjpeg", "audio"
    let queue: ClientPacketQueue

    init(fd: Int32, ip: String, kind: String, capacity: Int) {
        self.fd = fd
        self.ip = ip
        self.kind = kind
        self.queue = ClientPacketQueue(capacity: capacity)
    }

    func close() {
        queue.close()
        Darwin.shutdown(fd, SHUT_RDWR)
        Darwin.close(fd)
    }
}

/// Dual-transport POSIX BSD TCP server listening on `0.0.0.0:<port>` (default 4747).
/// Automatically accepts BOTH Wi-Fi LAN connections AND wired USB connections forwarded by Apple `usbmuxd`
/// onto `127.0.0.1:<port>`. Byte-for-byte compatible with Android v4.3 / HandyCam DroidCam v5 protocol:
/// - NO HTTP header on video/audio binary sockets
/// - 12-byte big-endian packet header: [8B ptsUs (-1L for CSD config)][4B len][payload]
/// - Mid-session SPS/PPS/VPS resync on configGen changes (zero grey screen on 720p/1440p/4K switches)
final class DroidCamServer {
    private var port: Int
    private var listenFd: Int32 = -1
    private var acceptQueue = DispatchQueue(label: "com.prismcam.ios.droidcam.accept", qos: .utility)
    private var metricsTimer: DispatchSourceTimer?

    private let lock = NSLock()
    private var videoClients: [StreamClient] = []
    private var audioClients: [StreamClient] = []
    private var running = false
    private var paused = false

    private var streamStartUs: Int64 = -1
    private var framesWindow: Int = 0
    private var bytesWindow: Int64 = 0
    private var lastLatencyMs: Int = 0
    private var lastClientIp: String?
    private var statusJson: String = "{}"
    private var batteryPercent: Int = 100

    var onClientCountChanged: ((Int, Int, VideoCodec?) -> Void)?
    var onMetrics: ((DroidCamServerMetrics) -> Void)?
    var onRequestKeyFrame: (() -> Void)?
    var onStreamHint: ((VideoCodec, Int?, Int?, Int?) -> Void)?
    var onRemoteControl: ((String, String?) -> Bool)?
    var getCodecConfig: (() -> (Data?, Int64))?
    var getAudioConfig: (() -> Data)?

    init(port: Int = 4747) {
        self.port = port
    }

    func updateMeta(statusJson: String, batteryPercent: Int) {
        lock.lock()
        self.statusJson = statusJson
        self.batteryPercent = batteryPercent
        lock.unlock()
    }

    func updatePort(_ newPort: Int) {
        guard newPort >= 1024 && newPort <= 65535 else { return }
        stop(markPaused: false)
        port = newPort
        start()
    }

    var hasActiveVideoClients: Bool {
        lock.lock()
        let ok = !videoClients.isEmpty
        lock.unlock()
        return ok
    }

    func start() {
        lock.lock()
        if running { lock.unlock(); return }
        paused = false
        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else {
            lock.unlock()
            WireDiagnostics.shared.log("SRV", "socket() failed errno=\(errno)")
            return
        }

        var reuse: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size))
        var noSigPipe: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noSigPipe, socklen_t(MemoryLayout<Int32>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = in_port_t(port).bigEndian
        addr.sin_addr = in_addr(s_addr: INADDR_ANY.bigEndian)

        let bindRes = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindRes == 0, Darwin.listen(fd, 16) == 0 else {
            let err = errno
            Darwin.close(fd)
            lock.unlock()
            WireDiagnostics.shared.log("SRV", "Bind/listen failed on :\(port) errno=\(err)")
            return
        }

        listenFd = fd
        running = true
        lock.unlock()

        WireDiagnostics.shared.log("SRV", "Listening on 0.0.0.0:\(port) (Wi-Fi + USB usbmuxd ready)")
        emitImmediateMetrics()
        startMetricsTimer()

        acceptQueue.async { [weak self] in
            while let self = self {
                self.lock.lock()
                let activeFd = self.listenFd
                let keepGoing = self.running && activeFd >= 0
                self.lock.unlock()
                if !keepGoing { break }

                var clientAddr = sockaddr_in()
                var clientLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let cfd = withUnsafeMutablePointer(to: &clientAddr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.accept(activeFd, $0, &clientLen)
                    }
                }
                if cfd < 0 { break }

                var ipBuf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                var addrCopy = clientAddr.sin_addr
                inet_ntop(AF_INET, &addrCopy, &ipBuf, socklen_t(INET_ADDRSTRLEN))
                let ip = String(cString: ipBuf)

                DispatchQueue.global(qos: .userInteractive).async { [weak self] in
                    self?.handleClient(fd: cfd, remoteIp: ip)
                }
            }
        }
    }

    /// Stops listener AND disconnects all active clients (used by End Live to block instant auto-reconnect).
    func stop(markPaused: Bool) {
        lock.lock()
        running = false
        paused = markPaused
        let fd = listenFd
        listenFd = -1
        let vids = videoClients
        let auds = audioClients
        videoClients.removeAll()
        audioClients.removeAll()
        framesWindow = 0
        bytesWindow = 0
        lock.unlock()

        metricsTimer?.cancel()
        metricsTimer = nil
        if fd >= 0 { Darwin.close(fd) }
        vids.forEach { $0.close() }
        auds.forEach { $0.close() }

        emitImmediateMetrics()
        onClientCountChanged?(0, 0, nil)
    }

    func publishVideo(data: Data, isKeyFrame: Bool, latencyMs: Int, configGen: Int64, configBytes: Data?) {
        lock.lock()
        guard !videoClients.isEmpty else { lock.unlock(); return }
        let clients = videoClients
        let pts = streamRelativePtsUsLocked()
        lastLatencyMs = max(latencyMs, 1)
        lock.unlock()

        let slot = PacketSlot(data: data, ptsUs: pts, isKeyFrame: isKeyFrame, configGen: configGen, configBytes: configBytes)
        for c in clients {
            c.queue.enqueue(slot)
        }
    }

    func publishAudio(data: Data) {
        lock.lock()
        guard !audioClients.isEmpty else { lock.unlock(); return }
        let clients = audioClients
        let pts = streamRelativePtsUsLocked()
        lock.unlock()

        let slot = PacketSlot(data: data, ptsUs: pts, isKeyFrame: true, configGen: 0, configBytes: nil)
        for c in clients {
            c.queue.enqueue(slot)
        }
    }

    private func streamRelativePtsUsLocked() -> Int64 {
        let nowUs = Int64(CFAbsoluteTimeGetCurrent() * 1_000_000.0)
        if streamStartUs < 0 { streamStartUs = nowUs }
        return max(nowUs - streamStartUs, 0)
    }

    private func handleClient(fd: Int32, remoteIp: String) {
        var one: Int32 = 1
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        var sendBuf: Int32 = 256 * 1024
        setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sendBuf, socklen_t(MemoryLayout<Int32>.size))
        var tv = timeval(tv_sec: 5, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        var buf = [UInt8](repeating: 0, count: 2048)
        let n = Darwin.recv(fd, &buf, buf.count, 0)
        guard n > 0 else {
            WireDiagnostics.shared.log("NET", "\(remoteIp) closed before request")
            Darwin.close(fd)
            return
        }

        let rawReq = String(bytes: buf.prefix(n), encoding: .utf8) ?? ""
        let firstLine = rawReq.replacingOccurrences(of: "\r", with: "").components(separatedBy: "\n").first?.trimmingCharacters(in: .whitespaces) ?? ""
        let parts = firstLine.components(separatedBy: " ")
        let target = parts.count > 1 ? parts[1] : "/"
        let path = target.components(separatedBy: "?").first ?? "/"
        let query = target.contains("?") ? (target.components(separatedBy: "?").dropFirst().joined(separator: "?")) : ""

        WireDiagnostics.shared.log("REQ", "\(remoteIp) \"\(firstLine)\"")

        if path.hasPrefix("/v2/audio") {
            streamAudio(fd: fd, remoteIp: remoteIp)
            return
        }

        if let regex = try? NSRegularExpression(pattern: "^/v[1-5]/video/", options: .caseInsensitive),
           regex.firstMatch(in: path, range: NSRange(path.startIndex..., in: path)) != nil {
            let segs = path.split(separator: "/").map(String.init)
            let fmt = segs.count >= 3 ? segs[2].lowercased() : "avc"
            let (rw, rh, rfps) = parseVideoParams(path)
            if fmt.hasPrefix("hevc") || fmt.hasPrefix("h265") {
                onStreamHint?(.hevc, rw, rh, rfps)
                streamEncodedVideo(fd: fd, remoteIp: remoteIp, kind: "hevc")
            } else if fmt.hasPrefix("jpg") || fmt.hasPrefix("mjpg") {
                onStreamHint?(.mjpeg, rw, rh, rfps)
                streamMjpegVideo(fd: fd, remoteIp: remoteIp)
            } else {
                onStreamHint?(.h264, rw, rh, rfps)
                streamEncodedVideo(fd: fd, remoteIp: remoteIp, kind: "avc")
            }
            return
        }

        if path == "/ping" || path.hasPrefix("/v1/tally") {
            writeAll(fd: fd, data: Data("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".utf8))
            Darwin.close(fd)
            return
        }

        if path.hasPrefix("/v1/camera") {
            let seg = path.split(separator: "/").map(String.init).dropFirst(2).first?.lowercased() ?? ""
            switch seg {
            case "led_toggle", "flash": _ = onRemoteControl?("flash", nil)
            case "autofocus", "active": _ = onRemoteControl?("af", nil)
            case "flip": _ = onRemoteControl?("flip", nil)
            default: break
            }
            writeAll(fd: fd, data: Data("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".utf8))
            Darwin.close(fd)
            return
        }

        if path == "/battery" {
            lock.lock(); let bat = batteryPercent; lock.unlock()
            writeSimpleHttp(fd: fd, status: "200 OK", contentType: "text/plain", body: "\(bat)")
            Darwin.close(fd)
            return
        }

        if path == "/status" {
            lock.lock(); let json = statusJson; lock.unlock()
            writeSimpleHttp(fd: fd, status: "200 OK", contentType: "application/json", body: json)
            Darwin.close(fd)
            return
        }

        if path == "/control" {
            let params = parseQuery(query)
            let act = params["action"]?.lowercased() ?? ""
            let ok = !act.isEmpty && (onRemoteControl?(act, params["value"]) ?? false)
            writeSimpleHttp(fd: fd, status: ok ? "200 OK" : "400 Bad Request", contentType: "application/json", body: "{\"ok\":\(ok)}")
            Darwin.close(fd)
            return
        }

        writeSimpleHttp(fd: fd, status: "404 Not Found", contentType: "text/plain", body: "Not Found")
        Darwin.close(fd)
    }

    private func streamEncodedVideo(fd: Int32, remoteIp: String, kind: String) {
        let client = StreamClient(fd: fd, ip: remoteIp, kind: kind, capacity: 32)
        let connectTime = CFAbsoluteTimeGetCurrent()
        lock.lock()
        if videoClients.isEmpty { streamStartUs = -1 }
        videoClients.append(client)
        lastClientIp = remoteIp
        let vc = videoClients.count
        let ac = audioClients.count
        lock.unlock()

        onClientCountChanged?(vc, ac, kind == "hevc" ? .hevc : .h264)
        emitImmediateMetrics()

        var reason = "loop exited"
        var sentGen: Int64 = -1
        var configSent = false
        var waitingKey = true
        var loggedFirst = false
        var lastKeyReq = connectTime

        defer {
            lock.lock()
            videoClients.removeAll { $0 === client }
            let nvc = videoClients.count
            let nac = audioClients.count
            if nvc == 0 {
                framesWindow = 0
                bytesWindow = 0
                lastClientIp = nil
            }
            lock.unlock()
            client.close()
            let elapsedMs = Int((CFAbsoluteTimeGetCurrent() - connectTime) * 1000.0)
            WireDiagnostics.shared.log("DISC", "\(remoteIp) \(kind.uppercased()) disconnected after \(elapsedMs)ms (\(reason))")
            onClientCountChanged?(nvc, nac, nil)
            emitImmediateMetrics()
        }

        // Wait up to 8s for initial VideoToolbox CSD (SPS/PPS or VPS/SPS/PPS)
        let deadline = connectTime + 8.0
        while CFAbsoluteTimeGetCurrent() < deadline {
            if let (cfg, gen) = getCodecConfig?(), let cfgData = cfg, !cfgData.isEmpty {
                guard writeStreamPacket(fd: fd, ptsUs: -1, payload: cfgData) else {
                    reason = "failed writing initial CSD"
                    return
                }
                sentGen = gen
                configSent = true
                onRequestKeyFrame?()
                WireDiagnostics.shared.log("TX", "\(remoteIp) sent \(kind.uppercased()) CSD gen=\(gen) (\(cfgData.count)B)")
                break
            }
            usleep(15_000)
        }
        guard configSent else {
            reason = "timeout waiting for \(kind.uppercased()) CSD (8s)"
            return
        }

        var idleCount = 0
        while true {
            guard let pkt = client.queue.dequeue(timeoutSec: 1.5) else {
                idleCount += 1
                onRequestKeyFrame?()
                lastKeyReq = CFAbsoluteTimeGetCurrent()
                if idleCount >= 6 {
                    reason = "encoder idle timeout (9s)"
                    break
                }
                continue
            }
            idleCount = 0

            // Resync fresh SPS/PPS/VPS on mid-session resolution/codec change (prevents grey screen!)
            if pkt.configGen > 0 && pkt.configGen != sentGen {
                if let cfg = pkt.configBytes, !cfg.isEmpty {
                    guard writeStreamPacket(fd: fd, ptsUs: -1, payload: cfg) else {
                        reason = "write failed on CSD resync"
                        break
                    }
                    sentGen = pkt.configGen
                    waitingKey = true
                    onRequestKeyFrame?()
                    lastKeyReq = CFAbsoluteTimeGetCurrent()
                    WireDiagnostics.shared.log("TX", "\(remoteIp) RESYNC \(kind.uppercased()) CSD gen=\(sentGen) (\(cfg.count)B)")
                }
                if !pkt.isKeyFrame { continue }
            }

            if waitingKey {
                if !pkt.isKeyFrame {
                    if CFAbsoluteTimeGetCurrent() - lastKeyReq >= 0.25 {
                        onRequestKeyFrame?()
                        lastKeyReq = CFAbsoluteTimeGetCurrent()
                    }
                    continue
                }
                waitingKey = false
            }

            guard writeStreamPacket(fd: fd, ptsUs: pkt.ptsUs, payload: pkt.data) else {
                reason = "socket write closed/errno=\(errno)"
                break
            }

            if !loggedFirst {
                loggedFirst = true
                let ms = Int((CFAbsoluteTimeGetCurrent() - connectTime) * 1000.0)
                WireDiagnostics.shared.log("TX", "\(remoteIp) FIRST \(kind.uppercased()) IDR (\(pkt.data.count)B, +\(ms)ms)")
            }
            lock.lock()
            framesWindow += 1
            bytesWindow += Int64(pkt.data.count)
            lock.unlock()
        }
    }

    private func streamMjpegVideo(fd: Int32, remoteIp: String) {
        let client = StreamClient(fd: fd, ip: remoteIp, kind: "mjpeg", capacity: 2)
        lock.lock()
        if videoClients.isEmpty { streamStartUs = -1 }
        videoClients.append(client)
        lastClientIp = remoteIp
        let vc = videoClients.count
        let ac = audioClients.count
        lock.unlock()

        onClientCountChanged?(vc, ac, .mjpeg)
        emitImmediateMetrics()

        defer {
            lock.lock()
            videoClients.removeAll { $0 === client }
            let nvc = videoClients.count
            let nac = audioClients.count
            lock.unlock()
            client.close()
            onClientCountChanged?(nvc, nac, nil)
            emitImmediateMetrics()
        }

        while true {
            guard let pkt = client.queue.dequeue(timeoutSec: 1.5) else { continue }
            guard writeStreamPacket(fd: fd, ptsUs: pkt.ptsUs, payload: pkt.data) else { break }
            lock.lock()
            framesWindow += 1
            bytesWindow += Int64(pkt.data.count)
            lock.unlock()
        }
    }

    private func streamAudio(fd: Int32, remoteIp: String) {
        let client = StreamClient(fd: fd, ip: remoteIp, kind: "audio", capacity: 16)
        lock.lock()
        audioClients.append(client)
        let vc = videoClients.count
        let ac = audioClients.count
        lock.unlock()
        onClientCountChanged?(vc, ac, nil)

        defer {
            lock.lock()
            audioClients.removeAll { $0 === client }
            let nvc = videoClients.count
            let nac = audioClients.count
            lock.unlock()
            client.close()
            onClientCountChanged?(nvc, nac, nil)
        }

        guard let cfg = getAudioConfig?() else { return }
        guard writeStreamPacket(fd: fd, ptsUs: -1, payload: cfg) else { return }
        while true {
            guard let pkt = client.queue.dequeue(timeoutSec: 1.0) else { continue }
            guard writeStreamPacket(fd: fd, ptsUs: pkt.ptsUs, payload: pkt.data) else { break }
        }
    }

    /// Exact 12-byte big-endian DroidCam/HandyCam packet framing: [8B ptsUs][4B len][payload].
    private func writeStreamPacket(fd: Int32, ptsUs: Int64, payload: Data) -> Bool {
        var header = [UInt8](repeating: 0, count: 12)
        let p = UInt64(bitPattern: ptsUs)
        let len = UInt32(payload.count)
        header[0] = UInt8((p >> 56) & 0xFF)
        header[1] = UInt8((p >> 48) & 0xFF)
        header[2] = UInt8((p >> 40) & 0xFF)
        header[3] = UInt8((p >> 32) & 0xFF)
        header[4] = UInt8((p >> 24) & 0xFF)
        header[5] = UInt8((p >> 16) & 0xFF)
        header[6] = UInt8((p >> 8) & 0xFF)
        header[7] = UInt8(p & 0xFF)
        header[8] = UInt8((len >> 24) & 0xFF)
        header[9] = UInt8((len >> 16) & 0xFF)
        header[10] = UInt8((len >> 8) & 0xFF)
        header[11] = UInt8(len & 0xFF)

        var combined = Data(capacity: 12 + payload.count)
        combined.append(contentsOf: header)
        combined.append(payload)
        return writeAll(fd: fd, data: combined)
    }

    @discardableResult
    private func writeAll(fd: Int32, data: Data) -> Bool {
        return data.withUnsafeBytes { rawBuf in
            guard let base = rawBuf.baseAddress else { return true }
            var sent = 0
            while sent < data.count {
                let res = Darwin.send(fd, base.advanced(by: sent), data.count - sent, 0)
                if res <= 0 { return false }
                sent += res
            }
            return true
        }
    }

    private func writeSimpleHttp(fd: Int32, status: String, contentType: String, body: String) {
        let b = Data(body.utf8)
        let hdr = "HTTP/1.1 \(status)\r\nCache-Control: no-store\r\nContent-Type: \(contentType)\r\nContent-Length: \(b.count)\r\nConnection: close\r\n\r\n"
        var d = Data(hdr.utf8)
        d.append(b)
        writeAll(fd: fd, data: d)
    }

    private func parseVideoParams(_ path: String) -> (Int?, Int?, Int?) {
        var rw: Int?; var rh: Int?; var rfps: Int?
        if let szRegex = try? NSRegularExpression(pattern: "(\\d{3,4})x(\\d{3,4})"),
           let m = szRegex.firstMatch(in: path, range: NSRange(path.startIndex..., in: path)),
           let r1 = Range(m.range(at: 1), in: path),
           let r2 = Range(m.range(at: 2), in: path),
           let a = Int(path[r1]), let b = Int(path[r2]) {
            let w = max(a, b); let h = min(a, b)
            if (320...3840).contains(w) && (240...2160).contains(h) {
                rw = w; rh = h
            }
        }
        if let fpsRegex = try? NSRegularExpression(pattern: "/(24|25|30|50|60|120|240)(?:/|$)"),
           let m = fpsRegex.firstMatch(in: path, range: NSRange(path.startIndex..., in: path)),
           let r1 = Range(m.range(at: 1), in: path) {
            rfps = Int(path[r1])
        }
        return (rw, rh, rfps)
    }

    private func parseQuery(_ query: String) -> [String: String] {
        var result: [String: String] = [:]
        for pair in query.split(separator: "&") {
            let kv = pair.split(separator: "=", maxSplits: 1)
            if kv.count == 2 {
                let k = String(kv[0]).removingPercentEncoding ?? String(kv[0])
                let v = String(kv[1]).removingPercentEncoding ?? String(kv[1])
                result[k] = v
            }
        }
        return result
    }

    private func startMetricsTimer() {
        metricsTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        timer.schedule(deadline: .now() + 1.0, repeating: 1.0)
        timer.setEventHandler { [weak self] in
            guard let self = self else { return }
            self.lock.lock()
            let vc = self.videoClients.count
            let ac = self.audioClients.count
            let frames = self.framesWindow; self.framesWindow = 0
            let bytes = self.bytesWindow; self.bytesWindow = 0
            let mbps = vc > 0 ? Float((Double(bytes) * 8.0 / 1_000_000.0 * 10.0).rounded() / 10.0) : 0
            let m = DroidCamServerMetrics(
                isRunning: self.running,
                isPaused: self.paused,
                connectedClients: vc,
                droidCamClients: vc,
                audioClients: ac,
                lastClientIp: vc > 0 || ac > 0 ? self.lastClientIp : nil,
                servedFps: vc > 0 ? frames : 0,
                bitrateMbps: mbps,
                latencyMs: vc > 0 ? self.lastLatencyMs : 0
            )
            self.lock.unlock()
            DispatchQueue.main.async { [weak self] in
                self?.onMetrics?(m)
            }
        }
        timer.resume()
        metricsTimer = timer
    }

    private func emitImmediateMetrics() {
        lock.lock()
        let vc = videoClients.count
        let ac = audioClients.count
        let m = DroidCamServerMetrics(
            isRunning: running,
            isPaused: paused,
            connectedClients: vc,
            droidCamClients: vc,
            audioClients: ac,
            lastClientIp: vc > 0 || ac > 0 ? lastClientIp : nil,
            servedFps: 0,
            bitrateMbps: 0,
            latencyMs: 0
        )
        lock.unlock()
        DispatchQueue.main.async { [weak self] in
            self?.onMetrics?(m)
        }
    }
}
