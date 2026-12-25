#pragma once

#include <windows.h>
#include <cstdint>
#include <vector>

namespace prismcam {

class SharedMemReader {
public:
    SharedMemReader() = default;
    ~SharedMemReader();

    SharedMemReader(const SharedMemReader&) = delete;
    SharedMemReader& operator=(const SharedMemReader&) = delete;

    // Reads latest BGRA32 frame from Local\PrismCamVideoBuffer_v2 (auto-scaling if needed)
    // and writes RGB32 (4 bpp) or RGB24 (3 bpp) into dst.
    // Falls back to visible animated #111413 + #A3E635 standby screen if inactive/stale.
    // Always increments reader_heartbeat when writable mapping is open.
    bool ReadFrame(uint8_t* dst, int dstWidth, int dstHeight, int dstBitCount, bool dstTopDown);
    void Close();

private:
    bool EnsureOpen();
    void BumpHeartbeat();
    void RenderStandbyFrame(uint8_t* dst, int width, int height, int bitCount, bool dstTopDown);
    void BlitBgraToOutput(
        const uint8_t* srcBgra,
        int srcW,
        int srcH,
        int srcStride,
        uint8_t* dst,
        int dstW,
        int dstH,
        int dstBitCount,
        bool dstTopDown
    );

    HANDLE m_hMapping = nullptr;
    uint8_t* m_pView = nullptr;
    bool m_isWritable = false;
    ULONGLONG m_lastOpenAttemptMs = 0;
    uint64_t m_animTick = 0;
    std::vector<uint8_t> m_scratch;
    std::vector<int> m_xMap;
    int m_cachedSrcW = 0;
    int m_cachedDstW = 0;
};

} // namespace prismcam
