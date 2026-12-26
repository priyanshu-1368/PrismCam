import Foundation
import AVFoundation

/// Optional AAC-LC 44.1 kHz mono microphone engine for DroidCam `/v2/audio`.
/// Strictly OFF by default on every app launch.
final class AudioEngine {
    private let audioEngine = AVAudioEngine()
    private var converter: AVAudioConverter?
    private var targetFormat: AVAudioFormat?
    private var isRunning = false

    /// Standard 2-byte AudioSpecificConfig for AAC-LC, 44.1 kHz, Mono (0x12, 0x08).
    let audioConfig = Data([0x12, 0x08])
    var onEncodedAudio: ((Data) -> Void)?

    func start() {
        guard !isRunning else { return }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .videoRecording, options: [.defaultToSpeaker, .allowBluetooth])
            try session.setActive(true)

            let input = audioEngine.inputNode
            let inputFmt = input.outputFormat(forBus: 0)
            guard inputFmt.sampleRate > 0 else { return }

            let settings: [String: Any] = [
                AVFormatIDKey: kAudioFormatMPEG4AAC,
                AVSampleRateKey: 44_100,
                AVNumberOfChannelsKey: 1,
                AVEncoderBitRateKey: 96_000
            ]
            guard let outFmt = AVAudioFormat(settings: settings),
                  let conv = AVAudioConverter(from: inputFmt, to: outFmt) else {
                return
            }
            targetFormat = outFmt
            converter = conv

            input.installTap(onBus: 0, bufferSize: 1024, format: inputFmt) { [weak self] pcmBuf, _ in
                self?.encodePCM(pcmBuf)
            }
            audioEngine.prepare()
            try audioEngine.start()
            isRunning = true
            WireDiagnostics.shared.log("AUD", "Microphone AAC-LC 44.1 kHz started")
        } catch {
            WireDiagnostics.shared.log("AUD", "AudioEngine start failed: \(error.localizedDescription)")
            stop()
        }
    }

    func stop() {
        guard isRunning else { return }
        audioEngine.inputNode.removeTap(onBus: 0)
        audioEngine.stop()
        converter = nil
        targetFormat = nil
        isRunning = false
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
        WireDiagnostics.shared.log("AUD", "Microphone stopped")
    }

    private func encodePCM(_ pcmBuffer: AVAudioPCMBuffer) {
        guard let conv = converter, let outFmt = targetFormat else { return }
        let compressed = AVAudioCompressedBuffer(format: outFmt, packetCapacity: 4, maximumPacketSize: 1536)
        var consumed = false
        var err: NSError?
        let status = conv.convert(to: compressed, error: &err) { _, outStatus in
            if consumed {
                outStatus.pointee = .noDataNow
                return nil
            }
            consumed = true
            outStatus.pointee = .haveData
            return pcmBuffer
        }
        if status == .haveData || status == .inputRanDry, compressed.byteLength > 0 {
            let data = Data(bytes: compressed.data, count: Int(compressed.byteLength))
            onEncodedAudio?(data)
        }
    }
}
