#include "shm_reader.h"
#include "prismcam_defs.h"
#include "media_type_utils.h"
#include <cstring>

namespace prismcam {

SharedMemReader::~SharedMemReader() {
    Close();
}

void SharedMemReader::Close() {
    if (m_pView != nullptr) {
        UnmapViewOfFile(m_pView);
        m_pView = nullptr;
    }
    if (m_hMapping != nullptr) {
        CloseHandle(m_hMapping);
        m_hMapping = nullptr;
    }
}

bool SharedMemReader::EnsureOpen() {
    if (m_pView != nullptr) return true;

    const ULONGLONG now = GetTickCount64();
    if (m_lastOpenAttemptMs != 0 && (now - m_lastOpenAttemptMs) < 500) {
        return false;
    }
    m_lastOpenAttemptMs = now;

    // Open read-only so sandboxed / Low-Integrity hosts (Chrome, Edge, Discord) succeed cleanly.
    HANDLE hMap = OpenFileMappingW(FILE_MAP_READ, FALSE, kSharedMemName);
    if (!hMap) {
        return false;
    }

    const void* pView = MapViewOfFile(hMap, FILE_MAP_READ, 0, 0, kSharedMemTotalSize);
    if (!pView) {
        CloseHandle(hMap);
        return false;
    }

    m_hMapping = hMap;
    m_pView = static_cast<const uint8_t*>(pView);
    return true;
}

bool SharedMemReader::ReadFrame(uint8_t* dst, int dstWidth, int dstHeight, bool dstTopDown) {
    if (!dst || dstWidth <= 0 || dstHeight <= 0) return false;

    if (!EnsureOpen()) {
        FillStandbyRgb24(dst, dstWidth, dstHeight);
        return false;
    }

    const auto* header = reinterpret_cast<const SharedMemHeader*>(m_pView);
    const uint32_t magic = header->magic;
    const uint32_t version = header->version;
    const uint32_t active = header->active_flag;
    const uint32_t srcW = header->width;
    const uint32_t srcH = header->height;

    if (magic != kShmMagic ||
        version != kShmVersion ||
        active == 0 ||
        srcW == 0 || srcH == 0 ||
        srcW > kMaxFrameWidth || srcH > kMaxFrameHeight) {
        FillStandbyRgb24(dst, dstWidth, dstHeight);
        return false;
    }

    const size_t srcBytes = static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * 3u;
    if (srcBytes > kMaxFrameBytes) {
        FillStandbyRgb24(dst, dstWidth, dstHeight);
        return false;
    }

    const uint8_t* srcPixels = m_pView + sizeof(SharedMemHeader);

    // Copy snapshot with quick counter check to minimize tearing
    const uint64_t counterBefore = header->frame_counter;
    const size_t dstBytes = static_cast<size_t>(dstWidth) * static_cast<size_t>(dstHeight) * 3u;

    if (static_cast<int>(srcW) == dstWidth && static_cast<int>(srcH) == dstHeight && !dstTopDown) {
        std::memcpy(dst, srcPixels, dstBytes);
    } else {
        if (m_scratch.size() < srcBytes) {
            m_scratch.resize(srcBytes);
        }
        std::memcpy(m_scratch.data(), srcPixels, srcBytes);
        ScaleBgr24(
            m_scratch.data(),
            static_cast<int>(srcW),
            static_cast<int>(srcH),
            dst,
            dstWidth,
            dstHeight,
            dstTopDown
        );
    }

    // If a write overlapped mid-copy, retry once immediately
    if (header->frame_counter != counterBefore && header->active_flag != 0) {
        const uint32_t retryW = header->width;
        const uint32_t retryH = header->height;
        if (retryW == srcW && retryH == srcH) {
            if (static_cast<int>(retryW) == dstWidth && static_cast<int>(retryH) == dstHeight && !dstTopDown) {
                std::memcpy(dst, srcPixels, dstBytes);
            } else {
                std::memcpy(m_scratch.data(), srcPixels, srcBytes);
                ScaleBgr24(
                    m_scratch.data(),
                    static_cast<int>(retryW),
                    static_cast<int>(retryH),
                    dst,
                    dstWidth,
                    dstHeight,
                    dstTopDown
                );
            }
        }
    }

    return true;
}

void SharedMemReader::ScaleBgr24(
    const uint8_t* src,
    int srcW,
    int srcH,
    uint8_t* dst,
    int dstW,
    int dstH,
    bool flipVertical
) {
    const int srcStride = srcW * 3;
    const int dstStride = dstW * 3;

    // Fast nearest-neighbor row/col mapping (very low CPU overhead at 30 FPS)
    for (int y = 0; y < dstH; ++y) {
        const int sampleY = (y * srcH) / dstH;
        const int mappedSrcY = flipVertical ? (srcH - 1 - sampleY) : sampleY;
        const uint8_t* srcRow = src + (mappedSrcY * srcStride);
        uint8_t* dstRow = dst + (y * dstStride);

        if (srcW == dstW) {
            std::memcpy(dstRow, srcRow, static_cast<size_t>(dstStride));
        } else {
            for (int x = 0; x < dstW; ++x) {
                const int srcX = ((x * srcW) / dstW) * 3;
                const int dstX = x * 3;
                dstRow[dstX] = srcRow[srcX];
                dstRow[dstX + 1] = srcRow[srcX + 1];
                dstRow[dstX + 2] = srcRow[srcX + 2];
            }
        }
    }
}

} // namespace prismcam
