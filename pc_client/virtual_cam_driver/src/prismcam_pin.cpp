#include "prismcam_pin.h"
#include "prismcam_filter.h"
#include "prismcam_enums.h"
#include "prismcam_defs.h"
#include "media_type_utils.h"
#include <mmsystem.h>
#include <chrono>
#include <cstring>
#include <new>
#include <vector>

#ifndef KSPROPERTY_SUPPORT_GET
#define KSPROPERTY_SUPPORT_GET 1
#endif

namespace prismcam {

PrismCamOutputPin::PrismCamOutputPin(PrismCamFilter* pFilter)
    : m_pFilter(pFilter) {
    InitVideoMediaType(&m_mediaType, m_width, m_height, m_fps, m_bitCount);
    m_hasMediaType = true;
}

PrismCamOutputPin::~PrismCamOutputPin() {
    StopStreaming();
    std::lock_guard<std::mutex> lock(m_mutex);
    ClearConnectionLocked();
    if (m_hasMediaType) {
        FreeMediaTypeFields(m_mediaType);
        m_hasMediaType = false;
    }
    m_shmReader.Close();
}

// ---------------------------------------------------------------------------
// IUnknown
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamOutputPin::QueryInterface(REFIID riid, void** ppv) {
    if (!ppv) return E_POINTER;
    if (riid == IID_IUnknown || riid == IID_IPin) {
        *ppv = static_cast<IPin*>(this);
        AddRef();
        return S_OK;
    }
    if (riid == IID_IAMStreamConfig) {
        *ppv = static_cast<IAMStreamConfig*>(this);
        AddRef();
        return S_OK;
    }
    if (riid == IID_IKsPropertySet) {
        *ppv = static_cast<IKsPropertySet*>(this);
        AddRef();
        return S_OK;
    }
    if (riid == IID_IQualityControl) {
        *ppv = static_cast<IQualityControl*>(this);
        AddRef();
        return S_OK;
    }
    *ppv = nullptr;
    return E_NOINTERFACE;
}

STDMETHODIMP_(ULONG) PrismCamOutputPin::AddRef() {
    return m_pFilter->AddRef();
}

STDMETHODIMP_(ULONG) PrismCamOutputPin::Release() {
    return m_pFilter->Release();
}

// ---------------------------------------------------------------------------
// Connection helpers
// ---------------------------------------------------------------------------

bool PrismCamOutputPin::IsConnected() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_pConnectedPin != nullptr;
}

void PrismCamOutputPin::ClearConnectionLocked() {
    if (m_pAllocator) {
        m_pAllocator->Decommit();
        m_pAllocator->Release();
        m_pAllocator = nullptr;
    }
    if (m_pMemInputPin) {
        m_pMemInputPin->Release();
        m_pMemInputPin = nullptr;
    }
    if (m_pConnectedPin) {
        m_pConnectedPin->Release();
        m_pConnectedPin = nullptr;
    }
}

HRESULT PrismCamOutputPin::NegotiateAllocator(IMemInputPin* pMemInputPin, const AM_MEDIA_TYPE& mt) {
    if (!pMemInputPin) return E_POINTER;

    IMemAllocator* pAlloc = nullptr;
    HRESULT hr = pMemInputPin->GetAllocator(&pAlloc);
    if (FAILED(hr) || !pAlloc) {
        hr = CoCreateInstance(
            CLSID_MemoryAllocator,
            nullptr,
            CLSCTX_INPROC_SERVER,
            IID_IMemAllocator,
            reinterpret_cast<void**>(&pAlloc)
        );
        if (FAILED(hr) || !pAlloc) {
            return FAILED(hr) ? hr : E_OUTOFMEMORY;
        }
    }

    ALLOCATOR_PROPERTIES requested{};
    requested.cBuffers = 2;
    requested.cbBuffer = static_cast<long>(mt.lSampleSize);
    requested.cbAlign = 1;
    requested.cbPrefix = 0;

    ALLOCATOR_PROPERTIES actual{};
    hr = pAlloc->SetProperties(&requested, &actual);
    if (FAILED(hr) || actual.cbBuffer < requested.cbBuffer) {
        pAlloc->Release();
        return FAILED(hr) ? hr : VFW_E_SIZENOTSET;
    }

    hr = pMemInputPin->NotifyAllocator(pAlloc, FALSE);
    if (FAILED(hr)) {
        pAlloc->Release();
        return hr;
    }

    m_pAllocator = pAlloc;
    return S_OK;
}

// ---------------------------------------------------------------------------
// IPin
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamOutputPin::Connect(IPin* pReceivePin, const AM_MEDIA_TYPE* pmt) {
    if (!pReceivePin) return E_POINTER;

    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_pConnectedPin != nullptr) {
        return VFW_E_ALREADY_CONNECTED;
    }

    std::vector<AM_MEDIA_TYPE> candidates;
    auto pushCandidate = [&](int w, int h, int fps, int bpp) {
        AM_MEDIA_TYPE mt{};
        InitVideoMediaType(&mt, w, h, fps, bpp);
        if (mt.pbFormat) {
            candidates.push_back(mt);
        }
    };

    if (pmt && pmt->majortype != GUID_NULL) {
        int w = 0, h = 0, fps = 30, bpp = 32;
        bool topDown = false;
        if (ExtractVideoInfo(pmt, w, h, fps, bpp, topDown)) {
            AM_MEDIA_TYPE copy{};
            if (SUCCEEDED(CopyMediaTypeFields(&copy, pmt))) {
                candidates.push_back(copy);
            }
        } else if (pmt->majortype == MEDIATYPE_Video) {
            if (pmt->subtype == MEDIASUBTYPE_RGB32 || pmt->subtype == GUID_NULL) {
                pushCandidate(m_width, m_height, m_fps, 32);
            }
            if (pmt->subtype == MEDIASUBTYPE_RGB24 || pmt->subtype == GUID_NULL) {
                pushCandidate(m_width, m_height, m_fps, 24);
            }
        }
    } else {
        pushCandidate(m_width, m_height, m_fps, m_bitCount);
        for (int i = 0; i < kNumSupportedPresets; ++i) {
            const auto& preset = kSupportedPresets[i];
            if (preset.width == m_width &&
                preset.height == m_height &&
                preset.fps == m_fps &&
                preset.bitCount == m_bitCount) {
                continue;
            }
            pushCandidate(preset.width, preset.height, preset.fps, preset.bitCount);
        }
    }

    HRESULT finalHr = VFW_E_NO_ACCEPTABLE_TYPES;
    for (const auto& candidate : candidates) {
        HRESULT hr = pReceivePin->ReceiveConnection(this, &candidate);
        if (SUCCEEDED(hr)) {
            IMemInputPin* pMemInput = nullptr;
            hr = pReceivePin->QueryInterface(IID_IMemInputPin, reinterpret_cast<void**>(&pMemInput));
            if (SUCCEEDED(hr) && pMemInput) {
                hr = NegotiateAllocator(pMemInput, candidate);
                if (SUCCEEDED(hr)) {
                    int w = m_width, h = m_height, fps = m_fps, bpp = m_bitCount;
                    bool topDown = false;
                    ExtractVideoInfo(&candidate, w, h, fps, bpp, topDown);
                    m_width = w;
                    m_height = h;
                    m_fps = fps;
                    m_bitCount = bpp;
                    m_topDown = topDown;

                    if (m_hasMediaType) {
                        FreeMediaTypeFields(m_mediaType);
                    }
                    CopyMediaTypeFields(&m_mediaType, &candidate);
                    m_hasMediaType = true;

                    m_pConnectedPin = pReceivePin;
                    m_pConnectedPin->AddRef();
                    m_pMemInputPin = pMemInput;
                    finalHr = S_OK;
                    break;
                }
                pMemInput->Release();
            }
            pReceivePin->Disconnect();
        }
    }

    for (auto& candidate : candidates) {
        FreeMediaTypeFields(candidate);
    }
    return finalHr;
}

STDMETHODIMP PrismCamOutputPin::ReceiveConnection(IPin*, const AM_MEDIA_TYPE*) {
    return E_UNEXPECTED;
}

STDMETHODIMP PrismCamOutputPin::Disconnect() {
    StopStreaming();
    std::lock_guard<std::mutex> lock(m_mutex);
    if (!m_pConnectedPin) {
        return S_FALSE;
    }
    ClearConnectionLocked();
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::ConnectedTo(IPin** pPin) {
    if (!pPin) return E_POINTER;
    std::lock_guard<std::mutex> lock(m_mutex);
    if (!m_pConnectedPin) {
        *pPin = nullptr;
        return VFW_E_NOT_CONNECTED;
    }
    *pPin = m_pConnectedPin;
    m_pConnectedPin->AddRef();
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::ConnectionMediaType(AM_MEDIA_TYPE* pmt) {
    if (!pmt) return E_POINTER;
    std::lock_guard<std::mutex> lock(m_mutex);
    if (!m_pConnectedPin || !m_hasMediaType) {
        ZeroMemory(pmt, sizeof(AM_MEDIA_TYPE));
        return VFW_E_NOT_CONNECTED;
    }
    return CopyMediaTypeFields(pmt, &m_mediaType);
}

STDMETHODIMP PrismCamOutputPin::QueryPinInfo(PIN_INFO* pInfo) {
    if (!pInfo) return E_POINTER;
    pInfo->pFilter = m_pFilter;
    if (pInfo->pFilter) {
        pInfo->pFilter->AddRef();
    }
    pInfo->dir = PINDIR_OUTPUT;
    wcscpy_s(pInfo->achName, kPrismCamPinName);
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::QueryDirection(PIN_DIRECTION* pPinDir) {
    if (!pPinDir) return E_POINTER;
    *pPinDir = PINDIR_OUTPUT;
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::QueryId(LPWSTR* Id) {
    if (!Id) return E_POINTER;
    const size_t bytes = (wcslen(kPrismCamPinName) + 1) * sizeof(wchar_t);
    auto* buf = static_cast<LPWSTR>(CoTaskMemAlloc(bytes));
    if (!buf) return E_OUTOFMEMORY;
    std::memcpy(buf, kPrismCamPinName, bytes);
    *Id = buf;
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::QueryAccept(const AM_MEDIA_TYPE* pmt) {
    int w = 0, h = 0, fps = 30, bpp = 32;
    bool topDown = false;
    return ExtractVideoInfo(pmt, w, h, fps, bpp, topDown) ? S_OK : S_FALSE;
}

STDMETHODIMP PrismCamOutputPin::EnumMediaTypes(IEnumMediaTypes** ppEnum) {
    if (!ppEnum) return E_POINTER;

    std::vector<AM_MEDIA_TYPE> types;
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        AM_MEDIA_TYPE pref{};
        InitVideoMediaType(&pref, m_width, m_height, m_fps, m_bitCount);
        types.push_back(pref);

        for (int i = 0; i < kNumSupportedPresets; ++i) {
            const auto& preset = kSupportedPresets[i];
            if (preset.width == m_width &&
                preset.height == m_height &&
                preset.fps == m_fps &&
                preset.bitCount == m_bitCount) {
                continue;
            }
            AM_MEDIA_TYPE mt{};
            InitVideoMediaType(&mt, preset.width, preset.height, preset.fps, preset.bitCount);
            types.push_back(mt);
        }
    }

    auto* enumMt = new (std::nothrow) PrismCamEnumMediaTypes(types, 0);
    for (auto& mt : types) {
        FreeMediaTypeFields(mt);
    }
    if (!enumMt) return E_OUTOFMEMORY;
    *ppEnum = enumMt;
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::QueryInternalConnections(IPin**, ULONG*) {
    return E_NOTIMPL;
}

STDMETHODIMP PrismCamOutputPin::EndOfStream() {
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::BeginFlush() {
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::EndFlush() {
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::NewSegment(REFERENCE_TIME, REFERENCE_TIME, double) {
    return S_OK;
}

// ---------------------------------------------------------------------------
// IAMStreamConfig
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamOutputPin::SetFormat(AM_MEDIA_TYPE* pmt) {
    if (!pmt) return E_POINTER;
    int w = 0, h = 0, fps = 30, bpp = 32;
    bool topDown = false;
    if (!ExtractVideoInfo(pmt, w, h, fps, bpp, topDown)) {
        return VFW_E_TYPE_NOT_ACCEPTED;
    }

    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_pConnectedPin != nullptr) {
        return VFW_E_ALREADY_CONNECTED;
    }

    m_width = w;
    m_height = h;
    m_fps = fps;
    m_bitCount = bpp;
    m_topDown = topDown;

    if (m_hasMediaType) {
        FreeMediaTypeFields(m_mediaType);
    }
    InitVideoMediaType(&m_mediaType, m_width, m_height, m_fps, m_bitCount);
    m_hasMediaType = true;
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::GetFormat(AM_MEDIA_TYPE** ppmt) {
    if (!ppmt) return E_POINTER;
    std::lock_guard<std::mutex> lock(m_mutex);

    auto* pmt = static_cast<AM_MEDIA_TYPE*>(CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE)));
    if (!pmt) return E_OUTOFMEMORY;
    InitVideoMediaType(pmt, m_width, m_height, m_fps, m_bitCount);
    if (!pmt->pbFormat) {
        CoTaskMemFree(pmt);
        return E_OUTOFMEMORY;
    }
    *ppmt = pmt;
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::GetNumberOfCapabilities(int* piCount, int* piSize) {
    if (!piCount || !piSize) return E_POINTER;
    *piCount = kNumSupportedPresets;
    *piSize = sizeof(VIDEO_STREAM_CONFIG_CAPS);
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::GetStreamCaps(int iIndex, AM_MEDIA_TYPE** ppmt, BYTE* pSCC) {
    if (!ppmt || !pSCC) return E_POINTER;
    if (iIndex < 0) return E_INVALIDARG;
    if (iIndex >= kNumSupportedPresets) return S_FALSE;

    const auto& preset = kSupportedPresets[iIndex];
    auto* pmt = static_cast<AM_MEDIA_TYPE*>(CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE)));
    if (!pmt) return E_OUTOFMEMORY;
    InitVideoMediaType(pmt, preset.width, preset.height, preset.fps, preset.bitCount);
    if (!pmt->pbFormat) {
        CoTaskMemFree(pmt);
        return E_OUTOFMEMORY;
    }

    auto* pCaps = reinterpret_cast<VIDEO_STREAM_CONFIG_CAPS*>(pSCC);
    FillStreamConfigCaps(pCaps, preset.width, preset.height, preset.fps, preset.bitCount);
    *ppmt = pmt;
    return S_OK;
}

// ---------------------------------------------------------------------------
// IKsPropertySet
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamOutputPin::Set(REFGUID, DWORD, LPVOID, DWORD, LPVOID, DWORD) {
    return E_NOTIMPL;
}

STDMETHODIMP PrismCamOutputPin::Get(
    REFGUID guidPropSet,
    DWORD dwPropID,
    LPVOID,
    DWORD,
    LPVOID pPropData,
    DWORD cbPropData,
    DWORD* pcbReturned
) {
    if (guidPropSet != AMPROPSETID_Pin) {
        return E_PROP_SET_UNSUPPORTED;
    }
    if (dwPropID != AMPROPERTY_PIN_CATEGORY) {
        return E_PROP_ID_UNSUPPORTED;
    }
    if (pPropData == nullptr && pcbReturned == nullptr) {
        return E_POINTER;
    }
    if (pcbReturned != nullptr) {
        *pcbReturned = sizeof(GUID);
    }
    if (pPropData == nullptr) {
        return S_OK;
    }
    if (cbPropData < sizeof(GUID)) {
        return E_UNEXPECTED;
    }
    *reinterpret_cast<GUID*>(pPropData) = PIN_CATEGORY_CAPTURE;
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::QuerySupported(
    REFGUID guidPropSet,
    DWORD dwPropID,
    DWORD* pTypeSupport
) {
    if (guidPropSet != AMPROPSETID_Pin) {
        return E_PROP_SET_UNSUPPORTED;
    }
    if (dwPropID != AMPROPERTY_PIN_CATEGORY) {
        return E_PROP_ID_UNSUPPORTED;
    }
    if (pTypeSupport) {
        *pTypeSupport = KSPROPERTY_SUPPORT_GET;
    }
    return S_OK;
}

// ---------------------------------------------------------------------------
// IQualityControl
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamOutputPin::Notify(IBaseFilter*, Quality) {
    return S_OK;
}

STDMETHODIMP PrismCamOutputPin::SetSink(IQualityControl*) {
    return S_OK;
}

// ---------------------------------------------------------------------------
// Streaming loop
// ---------------------------------------------------------------------------

void PrismCamOutputPin::CommitAllocator() {
    IMemAllocator* pAlloc = nullptr;
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        if (m_pAllocator) {
            pAlloc = m_pAllocator;
            pAlloc->AddRef();
        }
    }
    if (pAlloc) {
        pAlloc->Commit();
        pAlloc->Release();
    }
}

void PrismCamOutputPin::StartStreaming() {
    if (m_streaming.exchange(true)) {
        return;
    }

    IMemAllocator* pAlloc = nullptr;
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        if (!m_pConnectedPin || !m_pMemInputPin || !m_pAllocator) {
            m_streaming = false;
            return;
        }
        pAlloc = m_pAllocator;
        pAlloc->AddRef();
    }

    pAlloc->Commit();
    pAlloc->Release();

    m_streamThread = std::thread(&PrismCamOutputPin::StreamThreadProc, this);
}

void PrismCamOutputPin::StopStreaming() {
    if (!m_streaming.exchange(false)) {
        return;
    }

    IMemAllocator* pAlloc = nullptr;
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        if (m_pAllocator) {
            pAlloc = m_pAllocator;
            pAlloc->AddRef();
        }
    }
    if (pAlloc) {
        pAlloc->Decommit();
        pAlloc->Release();
    }

    if (m_streamThread.joinable()) {
        m_streamThread.join();
    }
}

void PrismCamOutputPin::StreamThreadProc() {
    const HRESULT comHr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);

    IMemInputPin* pMemInput = nullptr;
    IMemAllocator* pAlloc = nullptr;
    int width = 1280;
    int height = 720;
    int fps = 30;
    int bitCount = 32;
    bool topDown = false;

    {
        std::lock_guard<std::mutex> lock(m_mutex);
        pMemInput = m_pMemInputPin;
        pAlloc = m_pAllocator;
        if (pMemInput) pMemInput->AddRef();
        if (pAlloc) pAlloc->AddRef();
        width = m_width;
        height = m_height;
        fps = m_fps > 0 ? m_fps : 30;
        bitCount = m_bitCount;
        topDown = m_topDown;
    }

    if (pMemInput && pAlloc) {
        const int bpp = (bitCount == 24) ? 3 : 4;
        const long frameBytes = static_cast<long>(width * height * bpp);
        const REFERENCE_TIME frameDurationRt = (fps == 60) ? 166667LL : (10000000LL / fps);
        const auto frameInterval = (fps == 60)
            ? std::chrono::microseconds(16667)
            : std::chrono::microseconds(1000000 / fps);
        auto nextFrameTime = std::chrono::steady_clock::now();
        REFERENCE_TIME sampleStart = 0;
        bool firstFrame = true;

        // Ultra-low-CPU (<0.3%) high-resolution waitable timer + 1ms multimedia timer tick
        timeBeginPeriod(1);
#ifndef CREATE_WAITABLE_TIMER_HIGH_RESOLUTION
#define CREATE_WAITABLE_TIMER_HIGH_RESOLUTION 0x00000002
#endif
        HANDLE hTimer = CreateWaitableTimerExW(
            nullptr, nullptr, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS
        );
        if (hTimer == nullptr) {
            hTimer = CreateWaitableTimerW(nullptr, FALSE, nullptr);
        }

        while (m_streaming.load(std::memory_order_acquire)) {
            IMediaSample* pSample = nullptr;
            const HRESULT hrBuf = pAlloc->GetBuffer(&pSample, nullptr, nullptr, 0);
            if (FAILED(hrBuf) || !pSample) {
                if (!m_streaming.load(std::memory_order_acquire)) break;
                Sleep(5);
                continue;
            }

            BYTE* pData = nullptr;
            if (SUCCEEDED(pSample->GetPointer(&pData)) && pData != nullptr) {
                const long bufSize = pSample->GetSize();
                if (bufSize >= frameBytes) {
                    m_shmReader.ReadFrame(pData, width, height, bitCount, topDown);
                    pSample->SetActualDataLength(frameBytes);

                    REFERENCE_TIME sampleEnd = sampleStart + frameDurationRt;
                    pSample->SetTime(&sampleStart, &sampleEnd);
                    pSample->SetSyncPoint(TRUE);
                    pSample->SetDiscontinuity(firstFrame ? TRUE : FALSE);
                    firstFrame = false;
                    sampleStart = sampleEnd;

                    if (m_streaming.load(std::memory_order_acquire)) {
                        const HRESULT hrRecv = pMemInput->Receive(pSample);
                        if (hrRecv == S_FALSE || FAILED(hrRecv)) {
                            pSample->Release();
                            Sleep(10);
                            continue;
                        }
                    }
                }
            }

            pSample->Release();

            nextFrameTime += frameInterval;
            const auto now = std::chrono::steady_clock::now();
            if (nextFrameTime > now) {
                const auto waitUs = std::chrono::duration_cast<std::chrono::microseconds>(nextFrameTime - now).count();
                if (hTimer != nullptr && waitUs > 1000) {
                    LARGE_INTEGER due{};
                    due.QuadPart = -(waitUs * 10LL); // relative 100ns intervals
                    SetWaitableTimer(hTimer, &due, 0, nullptr, nullptr, FALSE);
                    WaitForSingleObject(hTimer, static_cast<DWORD>((waitUs / 1000) + 5));
                } else if (waitUs > 1000) {
                    Sleep(static_cast<DWORD>(waitUs / 1000));
                }
            } else {
                nextFrameTime = now;
            }
        }

        if (hTimer != nullptr) {
            CloseHandle(hTimer);
        }
        timeEndPeriod(1);
    }

    if (pAlloc) pAlloc->Release();
    if (pMemInput) pMemInput->Release();
    if (SUCCEEDED(comHr)) {
        CoUninitialize();
    }
}

} // namespace prismcam
