#pragma once

#include <windows.h>
#include <cstdint>

namespace prismcam {

// {7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}
// Shared with pc_webcam.py for registry status detection.
extern const GUID CLSID_PrismCamFilter;
constexpr wchar_t kPrismCamClsidStr[] = L"{7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}";
constexpr wchar_t kPrismCamFriendlyName[] = L"PrismCam Video";
constexpr wchar_t kPrismCamPinName[] = L"Output";

// Shared memory IPC bridge (Low-Integrity / AppContainer safe)
constexpr wchar_t kSharedMemName[] = L"Local\\PrismCamVideoBuffer";
constexpr wchar_t kSharedMemSddl[] = L"D:(A;;GA;;;WD)(A;;GA;;;AC)S:(ML;;NW;;;LW)";

constexpr uint32_t kShmMagic = 0x50524953u; // "PRIS"
constexpr uint32_t kShmVersion = 1u;
constexpr uint32_t kMaxFrameWidth = 1920u;
constexpr uint32_t kMaxFrameHeight = 1080u;
constexpr uint32_t kMaxFrameBytes = kMaxFrameWidth * kMaxFrameHeight * 3u;

#pragma pack(push, 1)
struct SharedMemHeader {
    uint32_t magic;
    uint32_t version;
    uint32_t width;
    uint32_t height;
    uint32_t active_flag;
    uint32_t reserved;
    uint64_t frame_counter;
    uint64_t timestamp_us;
};
#pragma pack(pop)

constexpr size_t kSharedMemTotalSize = sizeof(SharedMemHeader) + kMaxFrameBytes;

// Standby matte-dark color #0B0D0C in DirectShow RGB24 (BGR byte order)
constexpr uint8_t kStandbyB = 0x0Cu;
constexpr uint8_t kStandbyG = 0x0Du;
constexpr uint8_t kStandbyR = 0x0Bu;

struct VideoPreset {
    int width;
    int height;
    int fps;
};

constexpr VideoPreset kSupportedPresets[] = {
    {1280, 720, 30},   // Default (index 0)
    {1920, 1080, 30},  // Full HD (index 1)
    {640, 480, 30}     // VGA (index 2)
};
constexpr int kNumSupportedPresets = sizeof(kSupportedPresets) / sizeof(kSupportedPresets[0]);

// DLL lifetime counters
extern HMODULE g_hModule;
extern long g_cObjects;
extern long g_cServerLocks;

void DllAddRef();
void DllRelease();

} // namespace prismcam
