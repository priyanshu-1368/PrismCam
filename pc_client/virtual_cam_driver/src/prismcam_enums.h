#pragma once

#include <windows.h>
#include <dshow.h>
#include <atomic>
#include <vector>

namespace prismcam {

class PrismCamEnumPins final : public IEnumPins {
public:
    PrismCamEnumPins(IPin* pPin, ULONG index = 0);
    ~PrismCamEnumPins();

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override;
    STDMETHODIMP_(ULONG) AddRef() override;
    STDMETHODIMP_(ULONG) Release() override;

    // IEnumPins
    STDMETHODIMP Next(ULONG cPins, IPin** ppPins, ULONG* pcFetched) override;
    STDMETHODIMP Skip(ULONG cPins) override;
    STDMETHODIMP Reset() override;
    STDMETHODIMP Clone(IEnumPins** ppEnum) override;

private:
    std::atomic<ULONG> m_refCount{1};
    IPin* m_pPin = nullptr;
    ULONG m_index = 0;
};

class PrismCamEnumMediaTypes final : public IEnumMediaTypes {
public:
    explicit PrismCamEnumMediaTypes(const std::vector<AM_MEDIA_TYPE>& types, ULONG index = 0);
    ~PrismCamEnumMediaTypes();

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override;
    STDMETHODIMP_(ULONG) AddRef() override;
    STDMETHODIMP_(ULONG) Release() override;

    // IEnumMediaTypes
    STDMETHODIMP Next(ULONG cMediaTypes, AM_MEDIA_TYPE** ppMediaTypes, ULONG* pcFetched) override;
    STDMETHODIMP Skip(ULONG cMediaTypes) override;
    STDMETHODIMP Reset() override;
    STDMETHODIMP Clone(IEnumMediaTypes** ppEnum) override;

private:
    std::atomic<ULONG> m_refCount{1};
    std::vector<AM_MEDIA_TYPE> m_types;
    ULONG m_index = 0;
};

} // namespace prismcam
