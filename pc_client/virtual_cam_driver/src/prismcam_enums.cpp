#include "prismcam_enums.h"
#include "prismcam_defs.h"
#include "media_type_utils.h"
#include <new>

namespace prismcam {

// ---------------------------------------------------------------------------
// PrismCamEnumPins
// ---------------------------------------------------------------------------

PrismCamEnumPins::PrismCamEnumPins(IPin* pPin, ULONG index)
    : m_pPin(pPin), m_index(index) {
    DllAddRef();
    if (m_pPin) {
        m_pPin->AddRef();
    }
}

PrismCamEnumPins::~PrismCamEnumPins() {
    if (m_pPin) {
        m_pPin->Release();
        m_pPin = nullptr;
    }
    DllRelease();
}

STDMETHODIMP PrismCamEnumPins::QueryInterface(REFIID riid, void** ppv) {
    if (!ppv) return E_POINTER;
    if (riid == IID_IUnknown || riid == IID_IEnumPins) {
        *ppv = static_cast<IEnumPins*>(this);
        AddRef();
        return S_OK;
    }
    *ppv = nullptr;
    return E_NOINTERFACE;
}

STDMETHODIMP_(ULONG) PrismCamEnumPins::AddRef() {
    return ++m_refCount;
}

STDMETHODIMP_(ULONG) PrismCamEnumPins::Release() {
    const ULONG c = --m_refCount;
    if (c == 0) {
        delete this;
    }
    return c;
}

STDMETHODIMP PrismCamEnumPins::Next(ULONG cPins, IPin** ppPins, ULONG* pcFetched) {
    if (!ppPins) return E_POINTER;
    if (cPins != 1 && !pcFetched) return E_POINTER;

    ULONG fetched = 0;
    while (fetched < cPins && m_index < 1 && m_pPin != nullptr) {
        ppPins[fetched] = m_pPin;
        m_pPin->AddRef();
        ++m_index;
        ++fetched;
    }

    if (pcFetched) {
        *pcFetched = fetched;
    }
    return (fetched == cPins) ? S_OK : S_FALSE;
}

STDMETHODIMP PrismCamEnumPins::Skip(ULONG cPins) {
    const ULONG next = m_index + cPins;
    if (next > 1) {
        m_index = 1;
        return S_FALSE;
    }
    m_index = next;
    return S_OK;
}

STDMETHODIMP PrismCamEnumPins::Reset() {
    m_index = 0;
    return S_OK;
}

STDMETHODIMP PrismCamEnumPins::Clone(IEnumPins** ppEnum) {
    if (!ppEnum) return E_POINTER;
    auto* clone = new (std::nothrow) PrismCamEnumPins(m_pPin, m_index);
    if (!clone) return E_OUTOFMEMORY;
    *ppEnum = clone;
    return S_OK;
}

// ---------------------------------------------------------------------------
// PrismCamEnumMediaTypes
// ---------------------------------------------------------------------------

PrismCamEnumMediaTypes::PrismCamEnumMediaTypes(
    const std::vector<AM_MEDIA_TYPE>& types,
    ULONG index
) : m_index(index) {
    DllAddRef();
    m_types.reserve(types.size());
    for (const auto& mt : types) {
        AM_MEDIA_TYPE copy{};
        if (SUCCEEDED(CopyMediaTypeFields(&copy, &mt))) {
            m_types.push_back(copy);
        }
    }
}

PrismCamEnumMediaTypes::~PrismCamEnumMediaTypes() {
    for (auto& mt : m_types) {
        FreeMediaTypeFields(mt);
    }
    m_types.clear();
    DllRelease();
}

STDMETHODIMP PrismCamEnumMediaTypes::QueryInterface(REFIID riid, void** ppv) {
    if (!ppv) return E_POINTER;
    if (riid == IID_IUnknown || riid == IID_IEnumMediaTypes) {
        *ppv = static_cast<IEnumMediaTypes*>(this);
        AddRef();
        return S_OK;
    }
    *ppv = nullptr;
    return E_NOINTERFACE;
}

STDMETHODIMP_(ULONG) PrismCamEnumMediaTypes::AddRef() {
    return ++m_refCount;
}

STDMETHODIMP_(ULONG) PrismCamEnumMediaTypes::Release() {
    const ULONG c = --m_refCount;
    if (c == 0) {
        delete this;
    }
    return c;
}

STDMETHODIMP PrismCamEnumMediaTypes::Next(
    ULONG cMediaTypes,
    AM_MEDIA_TYPE** ppMediaTypes,
    ULONG* pcFetched
) {
    if (!ppMediaTypes) return E_POINTER;
    if (cMediaTypes != 1 && !pcFetched) return E_POINTER;

    ULONG fetched = 0;
    while (fetched < cMediaTypes && m_index < m_types.size()) {
        AM_MEDIA_TYPE* clone = CloneMediaTypePtr(&m_types[m_index]);
        if (!clone) {
            for (ULONG i = 0; i < fetched; ++i) {
                DeleteMediaTypePtr(ppMediaTypes[i]);
                ppMediaTypes[i] = nullptr;
            }
            if (pcFetched) *pcFetched = 0;
            return E_OUTOFMEMORY;
        }
        ppMediaTypes[fetched] = clone;
        ++m_index;
        ++fetched;
    }

    if (pcFetched) {
        *pcFetched = fetched;
    }
    return (fetched == cMediaTypes) ? S_OK : S_FALSE;
}

STDMETHODIMP PrismCamEnumMediaTypes::Skip(ULONG cMediaTypes) {
    const size_t total = m_types.size();
    if (static_cast<size_t>(m_index) + cMediaTypes > total) {
        m_index = static_cast<ULONG>(total);
        return S_FALSE;
    }
    m_index += cMediaTypes;
    return S_OK;
}

STDMETHODIMP PrismCamEnumMediaTypes::Reset() {
    m_index = 0;
    return S_OK;
}

STDMETHODIMP PrismCamEnumMediaTypes::Clone(IEnumMediaTypes** ppEnum) {
    if (!ppEnum) return E_POINTER;
    auto* clone = new (std::nothrow) PrismCamEnumMediaTypes(m_types, m_index);
    if (!clone) return E_OUTOFMEMORY;
    *ppEnum = clone;
    return S_OK;
}

} // namespace prismcam
