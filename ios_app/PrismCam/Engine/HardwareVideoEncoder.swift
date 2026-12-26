import Foundation
import VideoToolbox
import CoreMedia
import CoreVideo
import CoreImage
import ImageIO

/// Zero-latency VideoToolbox hardware encoder (H.264 / AVC, HEVC / H.265 + optional HLG10 HDR)
/// with mandatory AVCC/HVCC -> Annex-B conversion and fresh parameter-set generation tracking,
/// plus fast GPU-backed CoreImage JPEG encoding for MJPEG fallback.
final class HardwareVideoEncoder {
    private let lock = NSLock()
    private var session: VTCompressionSession?
    private var configuredWidth: Int = 0
    private var configuredHeight: Int = 0
    private var configuredFps: Int = 60
    private var configuredCodec: VideoCodec = .h264
    private var configuredHdr: Bool = false
    private var currentBitrateBps: Int = 28_000_000
    private var forceNextKeyFrame: Bool = true
    private var configGenCounter: Int64 = 0

    private let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    private let srgbColorSpace = CGColorSpaceCreateDeviceRGB()

    private(set) var isHdrActive: Bool = false
    private(set) var codecConfig: Data?
    private(set) var currentConfigGen: Int64 = 0

    var onEncodedChunk: ((Data, Bool, Int, Int64, Data?) -> Void)?

    private static let startCode: [UInt8] = [0x00, 0x00, 0x00, 0x01]

    func encode(
        sampleBuffer: CMSampleBuffer,
        codec: VideoCodec,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        jpegQuality: Int,
        requestHdr: Bool
    ) {
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }

        if codec == .mjpeg {
            encodeMjpeg(pixelBuffer: pixelBuffer, quality: jpegQuality)
            return
        }

        let evenW = StreamResolution.alignToEven(width, min: 320, max: 3840)
        let evenH = StreamResolution.alignToEven(height, min: 240, max: 2160)
        let safeFps = min(max(fps, 15), 240)
        let safeBitrate = min(max(bitrateBps, 2_000_000), 65_000_000)

        lock.lock()
        let needRebuild = session == nil ||
            configuredCodec != codec ||
            configuredWidth != evenW ||
            configuredHeight != evenH ||
            configuredFps != safeFps ||
            configuredHdr != requestHdr

        if needRebuild {
            stopLocked()
            if !createSessionLocked(codec: codec, width: evenW, height: evenH, fps: safeFps, bitrateBps: safeBitrate, requestHdr: requestHdr) {
                lock.unlock()
                return
            }
        } else if safeBitrate != currentBitrateBps, let vt = session {
            updateBitrateLocked(vt, bitrateBps: safeBitrate)
        }

        guard let vt = session else {
            lock.unlock()
            return
        }
        let shouldForceKey = forceNextKeyFrame
        if shouldForceKey { forceNextKeyFrame = false }
        lock.unlock()

        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        let dur = CMSampleBufferGetDuration(sampleBuffer)
        var frameProps: [CFString: Any] = [:]
        if shouldForceKey {
            frameProps[kVTEncodeFrameOptionKey_ForceKeyFrame] = kCFBooleanTrue
        }
        var flags = VTEncodeInfoFlags()
        let refCon = Unmanaged.passUnretained(self).toOpaque()
        let status = VTCompressionSessionEncodeFrame(
            vt,
            imageBuffer: pixelBuffer,
            presentationTimeStamp: pts,
            duration: dur,
            frameProperties: frameProps.isEmpty ? nil : (frameProps as CFDictionary),
            sourceFrameRefcon: refCon,
            infoFlagsOut: &flags
        )
        if status != noErr {
            WireDiagnostics.shared.log("ENC", "VTCompressionSessionEncodeFrame failed status=\(status)")
        }
    }

    func requestKeyFrame() {
        lock.lock()
        forceNextKeyFrame = true
        lock.unlock()
    }

    func setBitrate(_ bps: Int) {
        let safe = min(max(bps, 2_000_000), 65_000_000)
        lock.lock()
        if let vt = session {
            updateBitrateLocked(vt, bitrateBps: safe)
        }
        lock.unlock()
    }

    func stop() {
        lock.lock()
        stopLocked()
        lock.unlock()
    }

    private func stopLocked() {
        if let vt = session {
            VTCompressionSessionCompleteFrames(vt, untilPresentationTimeStamp: .invalid)
            VTCompressionSessionInvalidate(vt)
            session = nil
        }
        codecConfig = nil
        configuredWidth = 0
        configuredHeight = 0
        configuredHdr = false
        isHdrActive = false
        forceNextKeyFrame = true
        WireDiagnostics.shared.setActiveEncoderInfo("Idle (stopped)")
    }

    private func updateBitrateLocked(_ vt: VTCompressionSession, bitrateBps: Int) {
        VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_AverageBitRate, value: bitrateBps as CFNumber)
        let bytesPerSec = Double(bitrateBps) / 8.0 * 1.5
        let limits = [bytesPerSec, 1.0] as CFArray
        VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_DataRateLimits, value: limits)
        currentBitrateBps = bitrateBps
    }

    private func createSessionLocked(
        codec: VideoCodec,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        requestHdr: Bool
    ) -> Bool {
        let cmCodec: CMVideoCodecType = codec == .hevc ? kCMVideoCodecType_HEVC : kCMVideoCodecType_H264
        var created: VTCompressionSession?

        let callback: VTCompressionOutputCallback = { refCon, _, status, _, sampleBuffer in
            guard status == noErr, let refCon = refCon, let sampleBuffer = sampleBuffer else { return }
            let encoder = Unmanaged<HardwareVideoEncoder>.fromOpaque(refCon).takeUnretainedValue()
            encoder.handleEncodedSample(sampleBuffer)
        }

        let selfPtr = Unmanaged.passUnretained(self).toOpaque()
        let createStatus = VTCompressionSessionCreate(
            allocator: kCFAllocatorDefault,
            width: Int32(width),
            height: Int32(height),
            codecType: cmCodec,
            encoderSpecification: nil,
            imageBufferAttributes: nil,
            compressedDataAllocator: nil,
            outputCallback: callback,
            refcon: selfPtr,
            compressionSessionOut: &created
        )

        guard createStatus == noErr, let vt = created else {
            WireDiagnostics.shared.log("ENC", "VTCompressionSessionCreate failed (\(codec.shortLabel) \(width)x\(height)) status=\(createStatus)")
            WireDiagnostics.shared.setActiveEncoderInfo("ERROR: VT create failed (\(createStatus))")
            return false
        }

        VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: fps as CFNumber)
        VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: 1.0 as CFNumber)
        VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_MaxKeyFrameInterval, value: fps as CFNumber)

        var hdrApplied = false
        if codec == .hevc {
            if requestHdr {
                let s1 = VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_HEVC_Main10_AutoLevel)
                let s2 = VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_ColorPrimaries, value: kCVImageBufferColorPrimaries_ITU_R_2020)
                let s3 = VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_TransferFunction, value: kCVImageBufferTransferFunction_ITU_R_2100_HLG)
                let s4 = VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_YCbCrMatrix, value: kCVImageBufferYCbCrMatrix_ITU_R_2020)
                hdrApplied = (s1 == noErr && s2 == noErr && s3 == noErr && s4 == noErr)
                if !hdrApplied {
                    WireDiagnostics.shared.log("ENC", "HEVC HLG10 HDR rejected; falling back to Main SDR")
                    VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_HEVC_Main_AutoLevel)
                }
            } else {
                VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_HEVC_Main_AutoLevel)
            }
        } else {
            VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
            VTSessionSetProperty(vt, key: kVTCompressionPropertyKey_H264EntropyMode, value: kVTH264EntropyMode_CABAC)
        }

        updateBitrateLocked(vt, bitrateBps: bitrateBps)
        VTCompressionSessionPrepareToEncodeFrames(vt)

        session = vt
        configuredCodec = codec
        configuredWidth = width
        configuredHeight = height
        configuredFps = fps
        configuredHdr = hdrApplied
        isHdrActive = hdrApplied
        forceNextKeyFrame = true
        codecConfig = nil

        let info = "\(codec.shortLabel) VideoToolbox \(width)×\(height)@\(fps)fps hdr=\(hdrApplied) \(bitrateBps / 1_000_000)Mbps"
        WireDiagnostics.shared.setActiveEncoderInfo(info)
        WireDiagnostics.shared.log("ENC", "Started \(info)")
        return true
    }

    private func handleEncodedSample(_ sampleBuffer: CMSampleBuffer) {
        guard CMSampleBufferDataIsReady(sampleBuffer) else { return }

        let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[CFString: Any]]
        let notSync = attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool ?? false
        let isKeyFrame = !notSync

        var freshConfig: Data?
        var activeGen: Int64 = 0
        let codec: VideoCodec
        lock.lock()
        codec = configuredCodec
        lock.unlock()

        if isKeyFrame, let formatDesc = CMSampleBufferGetFormatDescription(sampleBuffer) {
            if let paramData = extractParameterSetsAnnexB(formatDesc: formatDesc, codec: codec) {
                lock.lock()
                let changed = (codecConfig != paramData)
                if changed {
                    codecConfig = paramData
                    configGenCounter += 1
                    currentConfigGen = configGenCounter
                    WireDiagnostics.shared.log("ENC", "Captured \(codec.shortLabel) CSD gen=\(currentConfigGen) (\(paramData.count)B) \(configuredWidth)×\(configuredHeight)")
                }
                freshConfig = codecConfig
                activeGen = currentConfigGen
                lock.unlock()
            }
        } else {
            lock.lock()
            freshConfig = codecConfig
            activeGen = currentConfigGen
            lock.unlock()
        }

        guard let dataBuffer = CMSampleBufferGetDataBuffer(sampleBuffer) else { return }
        guard let annexBBody = convertLengthPrefixedToAnnexB(dataBuffer: dataBuffer) else { return }

        var payload: Data
        if isKeyFrame, let cfg = freshConfig, !cfg.isEmpty {
            payload = Data(capacity: cfg.count + annexBBody.count)
            payload.append(cfg)
            payload.append(annexBBody)
        } else {
            payload = annexBBody
        }

        onEncodedChunk?(payload, isKeyFrame, 4, activeGen, freshConfig)
    }

    private func extractParameterSetsAnnexB(formatDesc: CMFormatDescription, codec: VideoCodec) -> Data? {
        var count: Int = 0
        var nalHeaderLen: Int32 = 0
        let firstStatus: OSStatus
        if codec == .hevc {
            firstStatus = CMVideoFormatDescriptionGetHEVCParameterSetAtIndex(
                formatDesc,
                parameterSetIndex: 0,
                parameterSetPointerOut: nil,
                parameterSetSizeOut: nil,
                parameterSetCountOut: &count,
                nalUnitHeaderLengthOut: &nalHeaderLen
            )
        } else {
            firstStatus = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
                formatDesc,
                parameterSetIndex: 0,
                parameterSetPointerOut: nil,
                parameterSetSizeOut: nil,
                parameterSetCountOut: &count,
                nalUnitHeaderLengthOut: &nalHeaderLen
            )
        }
        guard firstStatus == noErr, count > 0 else { return nil }

        var out = Data()
        for idx in 0..<count {
            var ptr: UnsafePointer<UInt8>?
            var size: Int = 0
            let s: OSStatus
            if codec == .hevc {
                s = CMVideoFormatDescriptionGetHEVCParameterSetAtIndex(
                    formatDesc,
                    parameterSetIndex: idx,
                    parameterSetPointerOut: &ptr,
                    parameterSetSizeOut: &size,
                    parameterSetCountOut: nil,
                    nalUnitHeaderLengthOut: nil
                )
            } else {
                s = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
                    formatDesc,
                    parameterSetIndex: idx,
                    parameterSetPointerOut: &ptr,
                    parameterSetSizeOut: &size,
                    parameterSetCountOut: nil,
                    nalUnitHeaderLengthOut: nil
                )
            }
            if s == noErr, let p = ptr, size > 0 {
                out.append(contentsOf: Self.startCode)
                out.append(p, count: size)
            }
        }
        return out.isEmpty ? nil : out
    }

    private func convertLengthPrefixedToAnnexB(dataBuffer: CMBlockBuffer) -> Data? {
        var totalLength: Int = 0
        var dataPointer: UnsafeMutablePointer<CChar>?
        let status = CMBlockBufferGetDataPointer(
            dataBuffer,
            atOffset: 0,
            lengthAtOffsetOut: nil,
            totalLengthOut: &totalLength,
            dataPointerOut: &dataPointer
        )
        guard status == kCMBlockBufferNoErr, let basePtr = dataPointer, totalLength > 4 else { return nil }

        var out = Data(capacity: totalLength + 32)
        var offset = 0
        let rawBytes = UnsafeRawPointer(basePtr).assumingMemoryBound(to: UInt8.self)

        while offset + 4 <= totalLength {
            let b0 = UInt32(rawBytes[offset])
            let b1 = UInt32(rawBytes[offset + 1])
            let b2 = UInt32(rawBytes[offset + 2])
            let b3 = UInt32(rawBytes[offset + 3])
            let nalLength = Int((b0 << 24) | (b1 << 16) | (b2 << 8) | b3)
            offset += 4
            guard nalLength > 0, offset + nalLength <= totalLength else { break }
            out.append(contentsOf: Self.startCode)
            out.append(rawBytes.advanced(by: offset), count: nalLength)
            offset += nalLength
        }
        return out.isEmpty ? nil : out
    }

    private func encodeMjpeg(pixelBuffer: CVPixelBuffer, quality: Int) {
        let start = CFAbsoluteTimeGetCurrent()
        let ciImage = CIImage(cvPixelBuffer: pixelBuffer)
        let q = CGFloat(min(max(quality, 50), 100)) / 100.0
        guard let jpeg = ciContext.jpegRepresentation(
            of: ciImage,
            colorSpace: srgbColorSpace,
            options: [kCGImageDestinationLossyCompressionQuality as CIImageRepresentationOption: q]
        ) else { return }
        let latencyMs = max(Int((CFAbsoluteTimeGetCurrent() - start) * 1000.0), 1)
        onEncodedChunk?(jpeg, true, latencyMs, 0, nil)
    }
}
