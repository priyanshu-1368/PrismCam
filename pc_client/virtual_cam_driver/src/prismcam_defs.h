#pragma once

#include <windows.h>
#include <cstdint>

namespace prismcam {

// {7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}
// Shared with pc_client/system_utils.py for registry status detection.
extern const GUID CLSID_PrismCamFilter;
constexpr wchar_t kPrismCamClsidStr[] = L"{7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}";
constexpr wchar_t kPrismCamFriendlyName[] = L"PrismCam Video";
constexpr wchar_t kPrismCamPinName[] = L"Output";

// Shared memory v2 IPC bridge (Low-Integrity / AppContainer safe)
constexpr wchar_t kSharedMemName[] = L"Local\\PrismCamVideoBuffer_v2";
constexpr wchar_t kSharedMemSddl[] = L"D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)";

constexpr uint32_t kShmMagic = 0x5052534Du; // "PRSM"
constexpr uint32_t kShmVersion = 2u;
constexpr uint32_t kMaxFrameWidth = 3840u;
constexpr uint32_t kMaxFrameHeight = 2160u;
constexpr uint32_t kMaxFrameBytes = kMaxFrameWidth * kMaxFrameHeight * 4u; // 4K BGRA32 max
constexpr uint64_t kStaleFrameTimeoutMs = 2500ULL;

#pragma pack(push, 1)
struct SharedMemHeaderV2 {
    uint32_t magic;            // 0  : 0x5052534D ("PRSM")
    uint32_t version;          // 4  : 2
    uint32_t width;            // 8  : source frame width (px)
    uint32_t height;           // 12 : source frame height (px)
    uint32_t stride;           // 16 : width * 4
    uint32_t active_flag;      // 20 : 1 = live/test pattern, 0 = standby
    uint32_t frame_counter;    // 24 : incremented by PC client writer per frame
    uint32_t reader_heartbeat; // 28 : incremented by C++ driver per frame delivered
    uint64_t timestamp_ms;     // 32 : Unix epoch milliseconds (matches Python time.time()*1000)
    uint8_t  reserved[24];     // 40 : pad to fixed 64-byte pixel payload offset
};
#pragma pack(pop)

static_assert(sizeof(SharedMemHeaderV2) == 64, "SharedMemHeaderV2 must be exactly 64 bytes");
constexpr size_t kSharedMemPixelOffset = 64u;
constexpr size_t kSharedMemTotalSize = kSharedMemPixelOffset + kMaxFrameBytes;

// Standby matte-dark #111413 with Electric Lime #A3E635 border & animated scan bar
constexpr uint8_t kStandbyBgB = 0x13u;
constexpr uint8_t kStandbyBgG = 0x14u;
constexpr uint8_t kStandbyBgR = 0x11u;

constexpr uint8_t kLimeB = 0x35u;
constexpr uint8_t kLimeG = 0xE6u;
constexpr uint8_t kLimeR = 0xA3u;

struct VideoPreset {
    int width;
    int height;
    int fps;
    int bitCount; // 32 (RGB32/BGRA primary) or 24 (RGB24 fallback)
};

constexpr VideoPreset kSupportedPresets[] = {
    {1280, 720, 60, 32},   // Default (index 0) - HD 60 RGB32
    {1920, 1080, 60, 32},  // Full HD 60 RGB32 (prioritized over 30 FPS)
    {1280, 720, 30, 32},   // HD 30 RGB32
    {1920, 1080, 30, 32},  // Full HD 30 RGB32
    {2560, 1440, 60, 32},  // 1440p 60 RGB32 (USB)
    {2560, 1440, 30, 32},  // 1440p 30 RGB32 (USB)
    {3840, 2160, 60, 32},  // 4K 60 RGB32 (USB)
    {3840, 2160, 30, 32},  // 4K 30 RGB32 (USB)
    {1280, 720, 30, 24},   // HD 30 RGB24 fallback
    {1920, 1080, 30, 24}   // Full HD 30 RGB24 fallback
};
constexpr int kNumSupportedPresets = sizeof(kSupportedPresets) / sizeof(kSupportedPresets[0]);

// DLL lifetime counters
extern HMODULE g_hModule;
extern long g_cObjects;
extern long g_cServerLocks;

void DllAddRef();
void DllRelease();

inline uint64_t GetUnixEpochMs() {
    FILETIME ft{};
    GetSystemTimeAsFileTime(&ft);
    ULARGE_INTEGER uli{};
    uli.LowPart = ft.dwLowDateTime;
    uli.HighPart = ft.dwHighDateTime;
    // Windows epoch (1601) -> Unix epoch (1970) offset in 100ns ticks
    constexpr uint64_t kEpochOffset = 116444736000000000ULL;
    if (uli.QuadPart < kEpochOffset) return 0ULL;
    return (uli.QuadPart - kEpochOffset) / 10000ULL;
}

} // namespace prismcam
