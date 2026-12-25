#pragma once

#include <windows.h>
#include <dshow.h>
#include <atomic>
#include <mutex>
#include <thread>
#include "shm_reader.h"

namespace prismcam {

class PrismCamFilter;

class PrismCamOutputPin final : public IPin,
                                public IAMStreamConfig,
                                public IKsPropertySet,
                                public IQualityControl {
public:
    explicit PrismCamOutputPin(PrismCamFilter* pFilter);
    ~PrismCamOutputPin();

    // Lifetime delegated to owning filter (standard DirectShow aggregate pattern)
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override;
    STDMETHODIMP_(ULONG) AddRef() override;
    STDMETHODIMP_(ULONG) Release() override;

    // IPin
    STDMETHODIMP Connect(IPin* pReceivePin, const AM_MEDIA_TYPE* pmt) override;
    STDMETHODIMP ReceiveConnection(IPin* pConnector, const AM_MEDIA_TYPE* pmt) override;
    STDMETHODIMP Disconnect() override;
    STDMETHODIMP ConnectedTo(IPin** pPin) override;
    STDMETHODIMP ConnectionMediaType(AM_MEDIA_TYPE* pmt) override;
    STDMETHODIMP QueryPinInfo(PIN_INFO* pInfo) override;
    STDMETHODIMP QueryDirection(PIN_DIRECTION* pPinDir) override;
    STDMETHODIMP QueryId(LPWSTR* Id) override;
    STDMETHODIMP QueryAccept(const AM_MEDIA_TYPE* pmt) override;
    STDMETHODIMP EnumMediaTypes(IEnumMediaTypes** ppEnum) override;
    STDMETHODIMP QueryInternalConnections(IPin** apPin, ULONG* nPin) override;
    STDMETHODIMP EndOfStream() override;
    STDMETHODIMP BeginFlush() override;
    STDMETHODIMP EndFlush() override;
    STDMETHODIMP NewSegment(REFERENCE_TIME tStart, REFERENCE_TIME tStop, double dRate) override;

    // IAMStreamConfig
    STDMETHODIMP SetFormat(AM_MEDIA_TYPE* pmt) override;
    STDMETHODIMP GetFormat(AM_MEDIA_TYPE** ppmt) override;
    STDMETHODIMP GetNumberOfCapabilities(int* piCount, int* piSize) override;
    STDMETHODIMP GetStreamCaps(int iIndex, AM_MEDIA_TYPE** ppmt, BYTE* pSCC) override;

    // IKsPropertySet (returns PIN_CATEGORY_CAPTURE for OBS / Chromium / Zoom compatibility)
    STDMETHODIMP Set(
        REFGUID guidPropSet,
        DWORD dwPropID,
        LPVOID pInstanceData,
        DWORD cbInstanceData,
        LPVOID pPropData,
        DWORD cbPropData
    ) override;
    STDMETHODIMP Get(
        REFGUID guidPropSet,
        DWORD dwPropID,
        LPVOID pInstanceData,
        DWORD cbInstanceData,
        LPVOID pPropData,
        DWORD cbPropData,
        DWORD* pcbReturned
    ) override;
    STDMETHODIMP QuerySupported(
        REFGUID guidPropSet,
        DWORD dwPropID,
        DWORD* pTypeSupport
    ) override;

    // IQualityControl
    STDMETHODIMP Notify(IBaseFilter* pSelf, Quality q) override;
    STDMETHODIMP SetSink(IQualityControl* piqc) override;

    // Filter state notifications
    void StartStreaming();
    void StopStreaming();
    bool IsConnected() const;

private:
    HRESULT NegotiateAllocator(IMemInputPin* pMemInputPin, const AM_MEDIA_TYPE& mt);
    void StreamThreadProc();
    void ClearConnectionLocked();

    PrismCamFilter* m_pFilter = nullptr;
    mutable std::mutex m_mutex;

    IPin* m_pConnectedPin = nullptr;
    IMemInputPin* m_pMemInputPin = nullptr;
    IMemAllocator* m_pAllocator = nullptr;
    AM_MEDIA_TYPE m_mediaType{};
    bool m_hasMediaType = false;

    // Current preferred / negotiated stream format
    int m_width = 1280;
    int m_height = 720;
    int m_fps = 30;
    bool m_topDown = false;

    std::atomic<bool> m_streaming{false};
    std::thread m_streamThread;
    SharedMemReader m_shmReader;
};

} // namespace prismcam
