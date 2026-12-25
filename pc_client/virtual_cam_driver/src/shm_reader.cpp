#include "shm_reader.h"
#include "prismcam_defs.h"
#include <cstdlib>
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
    m_isWritable = false;
}

bool SharedMemReader::EnsureOpen() {
    if (m_pView != nullptr) return true;

    const ULONGLONG now = GetTickCount64();
    if (m_lastOpenAttemptMs != 0 && (now - m_lastOpenAttemptMs) < 250) {
        return false;
    }
    m_lastOpenAttemptMs = now;

    // First try read/write so we can increment reader_heartbeat for live OBS diagnostics.
    HANDLE hMap = OpenFileMappingW(FILE_MAP_READ | FILE_MAP_WRITE, FALSE, kSharedMemName);
    bool writable = (hMap != nullptr);
    if (!hMap) {
        // Fallback to read-only for strict AppContainer/sandboxed processes (Chrome/Edge/Discord).
        hMap = OpenFileMappingW(FILE_MAP_READ, FALSE, kSharedMemName);
        writable = false;
    }
    if (!hMap) {
        return false;
    }

    const DWORD access = writable ? (FILE_MAP_READ | FILE_MAP_WRITE) : FILE_MAP_READ;
    void* pView = MapViewOfFile(hMap, access, 0, 0, kSharedMemTotalSize);
    if (!pView) {
        CloseHandle(hMap);
        return false;
    }

    m_hMapping = hMap;
    m_pView = static_cast<uint8_t*>(pView);
    m_isWritable = writable;
    return true;
}

void SharedMemReader::BumpHeartbeat() {
    if (!m_isWritable || m_pView == nullptr) return;
    auto* header = reinterpret_cast<SharedMemHeaderV2*>(m_pView);
    InterlockedIncrement(reinterpret_cast<LONG*>(&header->reader_heartbeat));
}

bool SharedMemReader::ReadFrame(
    uint8_t* dst,
    int dstWidth,
    int dstHeight,
    int dstBitCount,
    bool dstTopDown
) {
    if (!dst || dstWidth <= 0 || dstHeight <= 0) return false;

    if (!EnsureOpen()) {
        RenderStandbyFrame(dst, dstWidth, dstHeight, dstBitCount, dstTopDown);
        return false;
    }

    // Increment reader heartbeat on every frame delivered to OBS / Zoom / Discord
    BumpHeartbeat();

    const auto* header = reinterpret_cast<const SharedMemHeaderV2*>(m_pView);
    const uint32_t magic = header->magic;
    const uint32_t version = header->version;
    const uint32_t active = header->active_flag;
    const uint32_t srcW = header->width;
    const uint32_t srcH = header->height;
    const uint32_t srcStride = header->stride;
    const uint64_t tsMs = header->timestamp_ms;
    const uint64_t nowMs = GetUnixEpochMs();

    const bool isStale = (tsMs == 0) || (nowMs > tsMs && (nowMs - tsMs) > kStaleFrameTimeoutMs);
    if (magic != kShmMagic ||
        version != kShmVersion ||
        active == 0 ||
        isStale ||
        srcW == 0 || srcH == 0 ||
        srcW > kMaxFrameWidth || srcH > kMaxFrameHeight) {
        RenderStandbyFrame(dst, dstWidth, dstHeight, dstBitCount, dstTopDown);
        return false;
    }

    const int expectedStride = static_cast<int>(srcW) * 4;
    const int effectiveStride = (srcStride >= static_cast<uint32_t>(expectedStride))
        ? static_cast<int>(srcStride)
        : expectedStride;
    const size_t srcBytes = static_cast<size_t>(effectiveStride) * static_cast<size_t>(srcH);
    if (srcBytes > kMaxFrameBytes) {
        RenderStandbyFrame(dst, dstWidth, dstHeight, dstBitCount, dstTopDown);
        return false;
    }

    const uint8_t* srcPixels = m_pView + kSharedMemPixelOffset;
    const uint32_t counterBefore = header->frame_counter;

    if (static_cast<int>(srcW) == dstWidth &&
        static_cast<int>(srcH) == dstHeight &&
        effectiveStride == dstWidth * 4 &&
        dstBitCount == 32 &&
        !dstTopDown) {
        // Fastest zero-conversion path: direct bottom-up BGRA32 memcpy
        std::memcpy(dst, srcPixels, srcBytes);
    } else {
        if (m_scratch.size() < srcBytes) {
            m_scratch.resize(srcBytes);
        }
        std::memcpy(m_scratch.data(), srcPixels, srcBytes);
        BlitBgraToOutput(
            m_scratch.data(),
            static_cast<int>(srcW),
            static_cast<int>(srcH),
            effectiveStride,
            dst,
            dstWidth,
            dstHeight,
            dstBitCount,
            dstTopDown
        );
    }

    // Retry once immediately if writer overlapped mid-copy
    if (header->frame_counter != counterBefore && header->active_flag != 0) {
        if (header->width == srcW && header->height == srcH) {
            if (static_cast<int>(srcW) == dstWidth &&
                static_cast<int>(srcH) == dstHeight &&
                effectiveStride == dstWidth * 4 &&
                dstBitCount == 32 &&
                !dstTopDown) {
                std::memcpy(dst, srcPixels, srcBytes);
            } else {
                std::memcpy(m_scratch.data(), srcPixels, srcBytes);
                BlitBgraToOutput(
                    m_scratch.data(),
                    static_cast<int>(srcW),
                    static_cast<int>(srcH),
                    effectiveStride,
                    dst,
                    dstWidth,
                    dstHeight,
                    dstBitCount,
                    dstTopDown
                );
            }
        }
    }

    return true;
}

void SharedMemReader::BlitBgraToOutput(
    const uint8_t* srcBgra,
    int srcW,
    int srcH,
    int srcStride,
    uint8_t* dst,
    int dstW,
    int dstH,
    int dstBitCount,
    bool dstTopDown
) {
    const int dstBpp = (dstBitCount == 24) ? 3 : 4;
    const int dstStride = dstW * dstBpp;

    // Precompute horizontal column map once per (srcW, dstW) change to eliminate inner-loop division
    if (srcW != m_cachedSrcW || dstW != m_cachedDstW || static_cast<int>(m_xMap.size()) != dstW) {
        m_xMap.resize(static_cast<size_t>(dstW));
        for (int x = 0; x < dstW; ++x) {
            m_xMap[static_cast<size_t>(x)] = ((x * srcW) / dstW) * 4;
        }
        m_cachedSrcW = srcW;
        m_cachedDstW = dstW;
    }
    const int* xMap = m_xMap.data();

    for (int y = 0; y < dstH; ++y) {
        const int sampleY = (y * srcH) / dstH;
        const int mappedSrcY = dstTopDown ? (srcH - 1 - sampleY) : sampleY;
        const uint8_t* srcRow = srcBgra + mappedSrcY * srcStride;
        uint8_t* dstRow = dst + y * dstStride;

        if (dstBpp == 4 && srcW == dstW) {
            std::memcpy(dstRow, srcRow, static_cast<size_t>(dstStride));
        } else if (dstBpp == 4) {
            for (int x = 0; x < dstW; ++x) {
                const int sx = xMap[x];
                const int dx = x * 4;
                dstRow[dx] = srcRow[sx];
                dstRow[dx + 1] = srcRow[sx + 1];
                dstRow[dx + 2] = srcRow[sx + 2];
                dstRow[dx + 3] = 0xFF;
            }
        } else {
            for (int x = 0; x < dstW; ++x) {
                const int sx = xMap[x];
                const int dx = x * 3;
                dstRow[dx] = srcRow[sx];
                dstRow[dx + 1] = srcRow[sx + 1];
                dstRow[dx + 2] = srcRow[sx + 2];
            }
        }
    }
}

void SharedMemReader::RenderStandbyFrame(
    uint8_t* dst,
    int width,
    int height,
    int bitCount,
    bool /*dstTopDown*/
) {
    const int bpp = (bitCount == 24) ? 3 : 4;
    const int border = (width >= 1280) ? 6 : 4;
    const int barHalfH = (height >= 720) ? 6 : 4;
    const int cycle = (height > 20) ? (height - 20) : 1;
    const int scanY = 10 + static_cast<int>((m_animTick * 6) % static_cast<uint64_t>(cycle));
    ++m_animTick;

    // Subtle center lens-ring cue so OBS clearly shows PrismCam standby canvas
    const int cx = width / 2;
    const int cy = height / 2;
    const int ringR = (height / 5);
    const int ringR2Outer = (ringR + 4) * (ringR + 4);
    const int ringR2Inner = (ringR - 4) * (ringR - 4);

    for (int y = 0; y < height; ++y) {
        const bool isBorderY = (y < border || y >= height - border);
        const bool isScanBar = (y >= scanY - barHalfH && y <= scanY + barHalfH);
        uint8_t* row = dst + y * width * bpp;

        for (int x = 0; x < width; ++x) {
            const bool isBorderX = (x < border || x >= width - border);
            const int dx = x - cx;
            const int dy = y - cy;
            const int d2 = dx * dx + dy * dy;
            const bool isRing = (d2 <= ringR2Outer && d2 >= ringR2Inner);
            const bool isPrism = (abs(dx) * 3 + abs(dy) * 2) < (ringR * 2);

            uint8_t b = kStandbyBgB;
            uint8_t g = kStandbyBgG;
            uint8_t r = kStandbyBgR;

            if (isBorderX || isBorderY) {
                b = kLimeB;
                g = kLimeG;
                r = kLimeR;
            } else if (isScanBar) {
                b = 0x2Bu;
                g = 0x9Eu;
                r = 0x6Eu;
            } else if (isRing) {
                b = 0x4Cu;
                g = 0x52u;
                r = 0x46u;
            } else if (isPrism) {
                b = 0x22u;
                g = 0x3Eu;
                r = 0x2Au;
            }

            const int idx = x * bpp;
            row[idx] = b;
            row[idx + 1] = g;
            row[idx + 2] = r;
            if (bpp == 4) {
                row[idx + 3] = 0xFF;
            }
        }
    }
}

} // namespace prismcam
