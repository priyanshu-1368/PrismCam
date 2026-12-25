#pragma once

#include <windows.h>
#include <dshow.h>
#include <atomic>
#include <mutex>

namespace prismcam {

class PrismCamOutputPin;

class PrismCamFilter final : public IBaseFilter,
                             public IAMFilterMiscFlags {
public:
    PrismCamFilter();
    ~PrismCamFilter();

    // IUnknown
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override;
    STDMETHODIMP_(ULONG) AddRef() override;
    STDMETHODIMP_(ULONG) Release() override;

    // IPersist
    STDMETHODIMP GetClassID(CLSID* pClsID) override;

    // IMediaFilter
    STDMETHODIMP Stop() override;
    STDMETHODIMP Pause() override;
    STDMETHODIMP Run(REFERENCE_TIME tStart) override;
    STDMETHODIMP GetState(DWORD dwMilliSecsTimeout, FILTER_STATE* State) override;
    STDMETHODIMP SetSyncSource(IReferenceClock* pClock) override;
    STDMETHODIMP GetSyncSource(IReferenceClock** pClock) override;

    // IBaseFilter
    STDMETHODIMP EnumPins(IEnumPins** ppEnum) override;
    STDMETHODIMP FindPin(LPCWSTR Id, IPin** ppPin) override;
    STDMETHODIMP QueryFilterInfo(FILTER_INFO* pInfo) override;
    STDMETHODIMP JoinFilterGraph(IFilterGraph* pGraph, LPCWSTR pName) override;
    STDMETHODIMP QueryVendorInfo(LPWSTR* pVendorInfo) override;

    // IAMFilterMiscFlags
    STDMETHODIMP_(ULONG) GetMiscFlags() override;

private:
    std::atomic<ULONG> m_refCount{1};
    std::mutex m_mutex;

    FILTER_STATE m_state = State_Stopped;
    IReferenceClock* m_pClock = nullptr;
    IFilterGraph* m_pGraph = nullptr;
    wchar_t m_name[MAX_FILTER_NAME]{};
    PrismCamOutputPin* m_pPin = nullptr;
};

} // namespace prismcam
