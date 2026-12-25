#include "prismcam_filter.h"
#include "prismcam_pin.h"
#include "prismcam_enums.h"
#include "prismcam_defs.h"
#include <cstring>
#include <new>

namespace prismcam {

PrismCamFilter::PrismCamFilter() {
    DllAddRef();
    wcscpy_s(m_name, kPrismCamFriendlyName);
    m_pPin = new PrismCamOutputPin(this);
}

PrismCamFilter::~PrismCamFilter() {
    if (m_pPin) {
        m_pPin->StopStreaming();
        delete m_pPin;
        m_pPin = nullptr;
    }
    if (m_pClock) {
        m_pClock->Release();
        m_pClock = nullptr;
    }
    DllRelease();
}

// ---------------------------------------------------------------------------
// IUnknown
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamFilter::QueryInterface(REFIID riid, void** ppv) {
    if (!ppv) return E_POINTER;
    if (riid == IID_IUnknown ||
        riid == IID_IPersist ||
        riid == IID_IMediaFilter ||
        riid == IID_IBaseFilter) {
        *ppv = static_cast<IBaseFilter*>(this);
        AddRef();
        return S_OK;
    }
    if (riid == IID_IAMFilterMiscFlags) {
        *ppv = static_cast<IAMFilterMiscFlags*>(this);
        AddRef();
        return S_OK;
    }
    *ppv = nullptr;
    return E_NOINTERFACE;
}

STDMETHODIMP_(ULONG) PrismCamFilter::AddRef() {
    return ++m_refCount;
}

STDMETHODIMP_(ULONG) PrismCamFilter::Release() {
    const ULONG c = --m_refCount;
    if (c == 0) {
        delete this;
    }
    return c;
}

// ---------------------------------------------------------------------------
// IPersist
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamFilter::GetClassID(CLSID* pClsID) {
    if (!pClsID) return E_POINTER;
    *pClsID = CLSID_PrismCamFilter;
    return S_OK;
}

// ---------------------------------------------------------------------------
// IMediaFilter
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamFilter::Stop() {
    if (m_pPin) {
        m_pPin->StopStreaming();
    }
    std::lock_guard<std::mutex> lock(m_mutex);
    m_state = State_Stopped;
    return S_OK;
}

STDMETHODIMP PrismCamFilter::Pause() {
    if (m_pPin && m_pPin->IsConnected()) {
        m_pPin->CommitAllocator();
    }
    std::lock_guard<std::mutex> lock(m_mutex);
    m_state = State_Paused;
    return S_OK;
}

STDMETHODIMP PrismCamFilter::Run(REFERENCE_TIME) {
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        m_state = State_Running;
    }
    if (m_pPin && m_pPin->IsConnected()) {
        m_pPin->StartStreaming();
    }
    return S_OK;
}

STDMETHODIMP PrismCamFilter::GetState(DWORD, FILTER_STATE* State) {
    if (!State) return E_POINTER;
    std::lock_guard<std::mutex> lock(m_mutex);
    *State = m_state;
    // Standard return value for live capture sources so hosts never block waiting for preroll
    if (m_state == State_Paused) {
        return VFW_S_CANT_CUE;
    }
    return S_OK;
}

STDMETHODIMP PrismCamFilter::SetSyncSource(IReferenceClock* pClock) {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_pClock) {
        m_pClock->Release();
    }
    m_pClock = pClock;
    if (m_pClock) {
        m_pClock->AddRef();
    }
    return S_OK;
}

STDMETHODIMP PrismCamFilter::GetSyncSource(IReferenceClock** pClock) {
    if (!pClock) return E_POINTER;
    std::lock_guard<std::mutex> lock(m_mutex);
    *pClock = m_pClock;
    if (m_pClock) {
        m_pClock->AddRef();
    }
    return S_OK;
}

// ---------------------------------------------------------------------------
// IBaseFilter
// ---------------------------------------------------------------------------

STDMETHODIMP PrismCamFilter::EnumPins(IEnumPins** ppEnum) {
    if (!ppEnum) return E_POINTER;
    auto* enumPins = new (std::nothrow) PrismCamEnumPins(static_cast<IPin*>(m_pPin), 0);
    if (!enumPins) return E_OUTOFMEMORY;
    *ppEnum = enumPins;
    return S_OK;
}

STDMETHODIMP PrismCamFilter::FindPin(LPCWSTR Id, IPin** ppPin) {
    if (!Id || !ppPin) return E_POINTER;
    if (wcscmp(Id, kPrismCamPinName) == 0 && m_pPin != nullptr) {
        *ppPin = static_cast<IPin*>(m_pPin);
        m_pPin->AddRef();
        return S_OK;
    }
    *ppPin = nullptr;
    return VFW_E_NOT_FOUND;
}

STDMETHODIMP PrismCamFilter::QueryFilterInfo(FILTER_INFO* pInfo) {
    if (!pInfo) return E_POINTER;
    std::lock_guard<std::mutex> lock(m_mutex);
    wcscpy_s(pInfo->achName, m_name);
    pInfo->pGraph = m_pGraph;
    if (m_pGraph) {
        m_pGraph->AddRef();
    }
    return S_OK;
}

STDMETHODIMP PrismCamFilter::JoinFilterGraph(IFilterGraph* pGraph, LPCWSTR pName) {
    std::lock_guard<std::mutex> lock(m_mutex);
    // Do NOT AddRef pGraph (prevents circular reference cycle per DirectShow spec)
    m_pGraph = pGraph;
    if (pName && pName[0] != L'\0') {
        wcscpy_s(m_name, pName);
    } else {
        wcscpy_s(m_name, kPrismCamFriendlyName);
    }
    return S_OK;
}

STDMETHODIMP PrismCamFilter::QueryVendorInfo(LPWSTR* pVendorInfo) {
    if (!pVendorInfo) return E_POINTER;
    constexpr wchar_t kVendor[] = L"PrismCam";
    const size_t bytes = sizeof(kVendor);
    auto* buf = static_cast<LPWSTR>(CoTaskMemAlloc(bytes));
    if (!buf) return E_OUTOFMEMORY;
    std::memcpy(buf, kVendor, bytes);
    *pVendorInfo = buf;
    return S_OK;
}

// ---------------------------------------------------------------------------
// IAMFilterMiscFlags
// ---------------------------------------------------------------------------

STDMETHODIMP_(ULONG) PrismCamFilter::GetMiscFlags() {
    return AM_FILTER_MISC_FLAGS_IS_SOURCE;
}

} // namespace prismcam
