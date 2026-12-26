import Foundation
import Darwin
import Security

/// PIN-authenticated offline Web Control Server serving `Resources/web_control/` (OFF by default).
/// Matches Android v4.3 security: constant-time PIN compare, SecureRandom 32-byte tokens,
/// HttpOnly; SameSite=Strict cookie + Bearer, 401 on unauthenticated /api/, 5-try/60s IP lockout (429),
/// Revoke All sessions, and optional 127.0.0.1 localhost-only bind.
final class WebControlServer {
    private var port: Int = 8080
    private var localhostOnly: Bool = false
    private var listenFd: Int32 = -1
    private var running = false
    private let acceptQueue = DispatchQueue(label: "com.prismcam.ios.web.accept", qos: .utility)

    private let lock = NSLock()
    private var sessions: [String: TimeInterval] = [:]
    private var failedAttempts: [String: [TimeInterval]] = [:]
    private var blockedUntil: [String: TimeInterval] = [:]

    var getPin: (() -> String)?
    var getThemeName: (() -> String)?
    var getStateJson: (() -> String)?
    var onControl: ((String, String?) -> (Bool, String))?
    var onSessionsChanged: ((Int) -> Void)?

    private static let cookieName = "prismcam_session"
    private static let maxFailedAttempts = 5
    private static let lockoutSec: TimeInterval = 60
    private static let sessionTtlSec: TimeInterval = 86_400

    var isRunning: Bool {
        lock.lock(); let r = running; lock.unlock(); return r
    }

    func revokeAllSessions() {
        lock.lock()
        sessions.removeAll()
        failedAttempts.removeAll()
        blockedUntil.removeAll()
        lock.unlock()
        DispatchQueue.main.async { [weak self] in self?.onSessionsChanged?(0) }
        WireDiagnostics.shared.log("WEB", "All Web Control browser sessions revoked")
    }

    func start(port: Int, localhostOnly: Bool) {
        stop()
        self.port = port
        self.localhostOnly = localhostOnly

        let fd = socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return }
        var reuse: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &reuse, socklen_t(MemoryLayout<Int32>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = in_port_t(port).bigEndian
        addr.sin_addr = in_addr(s_addr: (localhostOnly ? INADDR_LOOPBACK : INADDR_ANY).bigEndian)

        let bindRes = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindRes == 0, Darwin.listen(fd, 8) == 0 else {
            Darwin.close(fd)
            WireDiagnostics.shared.log("WEB", "Bind error on \(localhostOnly ? "127.0.0.1" : "0.0.0.0"):\(port)")
            return
        }

        lock.lock()
        listenFd = fd
        running = true
        lock.unlock()
        WireDiagnostics.shared.log("WEB", "Web Control Studio listening on \(localhostOnly ? "127.0.0.1" : "0.0.0.0"):\(port) (PIN auth)")

        acceptQueue.async { [weak self] in
            while let self = self {
                self.lock.lock()
                let afd = self.listenFd
                let keep = self.running && afd >= 0
                self.lock.unlock()
                if !keep { break }

                var caddr = sockaddr_in()
                var clen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let cfd = withUnsafeMutablePointer(to: &caddr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.accept(afd, $0, &clen)
                    }
                }
                if cfd < 0 { break }

                var ipBuf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                var addrCopy = caddr.sin_addr
                inet_ntop(AF_INET, &addrCopy, &ipBuf, socklen_t(INET_ADDRSTRLEN))
                let ip = String(cString: ipBuf)

                DispatchQueue.global(qos: .utility).async { [weak self] in
                    self?.handleClient(fd: cfd, remoteIp: ip)
                }
            }
        }
    }

    func stop() {
        lock.lock()
        running = false
        let fd = listenFd
        listenFd = -1
        sessions.removeAll()
        failedAttempts.removeAll()
        blockedUntil.removeAll()
        lock.unlock()
        if fd >= 0 { Darwin.close(fd) }
        DispatchQueue.main.async { [weak self] in self?.onSessionsChanged?(0) }
    }

    private func handleClient(fd: Int32, remoteIp: String) {
        defer { Darwin.close(fd) }
        var one: Int32 = 1
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        var tv = timeval(tv_sec: 4, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        var rawData = Data()
        var chunk = [UInt8](repeating: 0, count: 4096)
        let n = Darwin.recv(fd, &chunk, chunk.count, 0)
        guard n > 0 else { return }
        rawData.append(contentsOf: chunk.prefix(n))

        guard let text = String(data: rawData, encoding: .utf8) else { return }
        let sections = text.components(separatedBy: "\r\n\r\n")
        let headerLines = (sections.first ?? "").components(separatedBy: "\r\n")
        guard let reqLine = headerLines.first else { return }
        let parts = reqLine.components(separatedBy: " ")
        let method = parts.first?.uppercased() ?? "GET"
        let fullTarget = parts.count > 1 ? parts[1] : "/"
        let path = fullTarget.components(separatedBy: "?").first ?? "/"
        let body = sections.count > 1 ? sections.dropFirst().joined(separator: "\r\n\r\n") : ""

        var headers: [String: String] = [:]
        for line in headerLines.dropFirst() {
            guard let idx = line.firstIndex(of: ":") else { continue }
            let key = line[..<idx].trimmingCharacters(in: .whitespaces).lowercased()
            let val = line[line.index(after: idx)...].trimmingCharacters(in: .whitespaces)
            headers[key] = val
        }
        let token = extractToken(headers: headers)

        if path == "/api/auth/status" && method == "GET" {
            let authed = isTokenValid(token)
            let obj: [String: Any] = [
                "authenticated": authed,
                "theme": getThemeName?() ?? "Prism Lime",
                "localhostOnly": localhostOnly
            ]
            sendJson(fd: fd, status: "200 OK", object: obj)
            return
        }

        if path == "/api/auth/login" && method == "POST" {
            handleLogin(fd: fd, remoteIp: remoteIp, body: body)
            return
        }

        if path == "/api/auth/logout" && method == "POST" {
            if let t = token {
                lock.lock(); sessions.removeValue(forKey: t); let count = sessions.count; lock.unlock()
                DispatchQueue.main.async { [weak self] in self?.onSessionsChanged?(count) }
            }
            sendJson(
                fd: fd,
                status: "200 OK",
                object: ["ok": true],
                extraHeaders: ["Set-Cookie: \(Self.cookieName)=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0"]
            )
            return
        }

        if path.hasPrefix("/api/") {
            guard isTokenValid(token) else {
                sendJson(fd: fd, status: "401 Unauthorized", object: ["ok": false, "error": "Unauthorized"])
                return
            }
            if path == "/api/state" {
                let json = getStateJson?() ?? "{}"
                sendBytes(fd: fd, status: "200 OK", contentType: "application/json; charset=utf-8", body: Data(json.utf8))
                return
            }
            if path == "/api/control" {
                var action = ""
                var value: String? = nil
                if let d = body.data(using: .utf8),
                   let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any] {
                    action = (j["action"] as? String)?.lowercased() ?? ""
                    if let v = j["value"] {
                        value = "\(v)"
                    }
                }
                let (ok, msg) = onControl?(action, value) ?? (false, "Unavailable")
                sendJson(fd: fd, status: ok ? "200 OK" : "400 Bad Request", object: ["ok": ok, "action": action, "message": msg])
                return
            }
            sendJson(fd: fd, status: "404 Not Found", object: ["ok": false, "error": "Not Found"])
            return
        }

        serveAsset(fd: fd, rawPath: path)
    }

    private func handleLogin(fd: Int32, remoteIp: String, body: String) {
        let now = Date().timeIntervalSince1970
        lock.lock()
        if let until = blockedUntil[remoteIp] {
            if now < until {
                let secs = max(Int(until - now), 1)
                lock.unlock()
                sendJson(
                    fd: fd,
                    status: "429 Too Many Requests",
                    object: ["ok": false, "error": "Too many failed attempts. Try again in \(secs)s.", "retryAfter": secs],
                    extraHeaders: ["Retry-After: \(secs)"]
                )
                return
            } else {
                blockedUntil.removeValue(forKey: remoteIp)
                failedAttempts.removeValue(forKey: remoteIp)
            }
        }
        lock.unlock()

        var supplied = ""
        if let d = body.data(using: .utf8),
           let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
           let pin = j["pin"] as? String {
            supplied = pin.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let expected = (getPin?() ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let match = constantTimeEquals(expected, supplied)

        if !match {
            lock.lock()
            var list = (failedAttempts[remoteIp] ?? []).filter { now - $0 <= Self.lockoutSec }
            list.append(now)
            failedAttempts[remoteIp] = list
            if list.count >= Self.maxFailedAttempts {
                blockedUntil[remoteIp] = now + Self.lockoutSec
                lock.unlock()
                WireDiagnostics.shared.log("WEB", "Blocked \(remoteIp) for 60s after \(list.count) failed PINs")
                sendJson(
                    fd: fd,
                    status: "429 Too Many Requests",
                    object: ["ok": false, "error": "Too many failed attempts. Blocked for 60s.", "retryAfter": 60],
                    extraHeaders: ["Retry-After: 60"]
                )
            } else {
                let left = max(Self.maxFailedAttempts - list.count, 0)
                lock.unlock()
                sendJson(fd: fd, status: "401 Unauthorized", object: ["ok": false, "error": "Incorrect PIN (\(left) attempts left)"])
            }
            return
        }

        var tokenBytes = [UInt8](repeating: 0, count: 32)
        _ = SecRandomCopyBytes(kSecRandomDefault, 32, &tokenBytes)
        let token = tokenBytes.map { String(format: "%02x", $0) }.joined()

        lock.lock()
        failedAttempts.removeValue(forKey: remoteIp)
        blockedUntil.removeValue(forKey: remoteIp)
        sessions[token] = now
        let count = sessions.count
        lock.unlock()

        DispatchQueue.main.async { [weak self] in self?.onSessionsChanged?(count) }
        WireDiagnostics.shared.log("WEB", "Authenticated browser session from \(remoteIp) (active=\(count))")
        sendJson(
            fd: fd,
            status: "200 OK",
            object: ["ok": true, "token": token],
            extraHeaders: ["Set-Cookie: \(Self.cookieName)=\(token); Path=/; HttpOnly; SameSite=Strict"]
        )
    }

    private func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let ab = Array(a.utf8)
        let bb = Array(b.utf8)
        guard !ab.isEmpty && ab.count == bb.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<ab.count {
            diff |= (ab[i] ^ bb[i])
        }
        return diff == 0
    }

    private func extractToken(headers: [String: String]) -> String? {
        if let auth = headers["authorization"], auth.lowercased().hasPrefix("bearer ") {
            let t = String(auth.dropFirst(7)).trimmingCharacters(in: .whitespaces)
            if !t.isEmpty { return t }
        }
        guard let cookie = headers["cookie"] else { return nil }
        for part in cookie.components(separatedBy: ";") {
            let trimmed = part.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("\(Self.cookieName)=") {
                let val = String(trimmed.dropFirst(Self.cookieName.count + 1))
                if !val.isEmpty { return val }
            }
        }
        return nil
    }

    private func isTokenValid(_ token: String?) -> Bool {
        guard let t = token, !t.isEmpty else { return false }
        let now = Date().timeIntervalSince1970
        lock.lock()
        defer { lock.unlock() }
        guard let created = sessions[t] else { return false }
        if now - created > Self.sessionTtlSec {
            sessions.removeValue(forKey: t)
            let c = sessions.count
            DispatchQueue.main.async { [weak self] in self?.onSessionsChanged?(c) }
            return false
        }
        return true
    }

    private func serveAsset(fd: Int32, rawPath: String) {
        let clean = (rawPath == "/" || rawPath.isEmpty) ? "index.html" : rawPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if clean.contains("..") || clean.contains("\\") {
            sendBytes(fd: fd, status: "403 Forbidden", contentType: "text/plain", body: Data("Forbidden".utf8))
            return
        }
        guard let root = Bundle.main.resourceURL?.appendingPathComponent("web_control") else {
            sendBytes(fd: fd, status: "404 Not Found", contentType: "text/plain", body: Data("Assets Missing".utf8))
            return
        }
        let fileURL = root.appendingPathComponent(clean)
        guard let data = try? Data(contentsOf: fileURL) else {
            sendBytes(fd: fd, status: "404 Not Found", contentType: "text/plain", body: Data("Not Found".utf8))
            return
        }
        let ct: String = {
            if clean.hasSuffix(".html") { return "text/html; charset=utf-8" }
            if clean.hasSuffix(".css") { return "text/css; charset=utf-8" }
            if clean.hasSuffix(".js") { return "application/javascript; charset=utf-8" }
            if clean.hasSuffix(".json") { return "application/json; charset=utf-8" }
            if clean.hasSuffix(".svg") { return "image/svg+xml" }
            if clean.hasSuffix(".png") { return "image/png" }
            return "application/octet-stream"
        }()
        let cache = clean.hasPrefix("icons/") || clean.hasSuffix(".png") ? "public, max-age=86400" : "no-store"
        sendBytes(fd: fd, status: "200 OK", contentType: ct, body: data, cacheControl: cache)
    }

    private func sendJson(fd: Int32, status: String, object: [String: Any], extraHeaders: [String] = []) {
        let data = (try? JSONSerialization.data(withJSONObject: object)) ?? Data("{}".utf8)
        sendBytes(fd: fd, status: status, contentType: "application/json; charset=utf-8", body: data, extraHeaders: extraHeaders)
    }

    private func sendBytes(fd: Int32, status: String, contentType: String, body: Data, cacheControl: String = "no-store", extraHeaders: [String] = []) {
        var hdr = "HTTP/1.1 \(status)\r\nCache-Control: \(cacheControl)\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n"
        for h in extraHeaders { hdr += "\(h)\r\n" }
        hdr += "Content-Type: \(contentType)\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        var out = Data(hdr.utf8)
        out.append(body)
        _ = out.withUnsafeBytes { rawBuf in
            guard let base = rawBuf.baseAddress else { return 0 }
            var sent = 0
            while sent < out.count {
                let r = Darwin.send(fd, base.advanced(by: sent), out.count - sent, 0)
                if r <= 0 { break }
                sent += r
            }
            return sent
        }
    }
}
