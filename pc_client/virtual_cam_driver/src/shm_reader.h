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

    // Copies the latest frame (or matte #0B0D0C standby frame) into dst as bottom-up RGB24 (BGR byte order).
    // Returns true if a live frame was read from shared memory, false if standby frame was written.
    bool ReadFrame(uint8_t* dst, int dstWidth, int dstHeight, bool dstTopDown);
    void Close();

private:
    bool EnsureOpen();
    void ScaleBgr24(
        const uint8_t* src,
        int srcW,
        int srcH,
        uint8_t* dst,
        int dstW,
        int dstH,
        bool flipVertical
    );

    HANDLE m_hMapping = nullptr;
    const uint8_t* m_pView = nullptr;
    ULONGLONG m_lastOpenAttemptMs = 0;
    std::vector<uint8_t> m_scratch;
};

} // namespace prismcam
