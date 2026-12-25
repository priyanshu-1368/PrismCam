#include <windows.h>
#include <dshow.h>
#include <olectl.h>
#include <atomic>
#include <new>
#include <string>
#include "prismcam_defs.h"
#include "prismcam_filter.h"

namespace prismcam {

// {7B4D9C2E-3E8A-4F61-9A2D-5C8E1B4F7A90}
const GUID CLSID_PrismCamFilter = {
    0x7b4d9c2e, 0x3e8a, 0x4f61,
    {0x9a, 0x2d, 0x5c, 0x8e, 0x1b, 0x4f, 0x7a, 0x90}
};

HMODULE g_hModule = nullptr;
long g_cObjects = 0;
long g_cServerLocks = 0;

void DllAddRef() {
    InterlockedIncrement(&g_cObjects);
}

void DllRelease() {
    InterlockedDecrement(&g_cObjects);
}

class PrismCamClassFactory final : public IClassFactory {
public:
    PrismCamClassFactory() { DllAddRef(); }
    ~PrismCamClassFactory() { DllRelease(); }

    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == IID_IClassFactory) {
            *ppv = static_cast<IClassFactory*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }

    STDMETHODIMP_(ULONG) AddRef() override {
        return ++m_refCount;
    }

    STDMETHODIMP_(ULONG) Release() override {
        const ULONG c = --m_refCount;
        if (c == 0) {
            delete this;
        }
        return c;
    }

    STDMETHODIMP CreateInstance(IUnknown* pUnkOuter, REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (pUnkOuter != nullptr) {
            return CLASS_E_NOAGGREGATION;
        }
        auto* pFilter = new (std::nothrow) PrismCamFilter();
        if (!pFilter) {
            return E_OUTOFMEMORY;
        }
        const HRESULT hr = pFilter->QueryInterface(riid, ppv);
        pFilter->Release();
        return hr;
    }

    STDMETHODIMP LockServer(BOOL fLock) override {
        if (fLock) {
            InterlockedIncrement(&g_cServerLocks);
        } else {
            InterlockedDecrement(&g_cServerLocks);
        }
        return S_OK;
    }

private:
    std::atomic<ULONG> m_refCount{1};
};

namespace {

HRESULT SetRegKeyValue(HKEY hRoot, const wchar_t* subKey, const wchar_t* valueName, const wchar_t* data) {
    HKEY hKey = nullptr;
    const LONG rc = RegCreateKeyExW(
        hRoot,
        subKey,
        0,
        nullptr,
        REG_OPTION_NON_VOLATILE,
        KEY_WRITE,
        nullptr,
        &hKey,
        nullptr
    );
    if (rc != ERROR_SUCCESS) {
        return HRESULT_FROM_WIN32(rc);
    }
    const DWORD bytes = static_cast<DWORD>((wcslen(data) + 1) * sizeof(wchar_t));
    const LONG setRc = RegSetValueExW(
        hKey,
        valueName,
        0,
        REG_SZ,
        reinterpret_cast<const BYTE*>(data),
        bytes
    );
    RegCloseKey(hKey);
    return (setRc == ERROR_SUCCESS) ? S_OK : HRESULT_FROM_WIN32(setRc);
}

void DeleteRegTreeQuietly(HKEY hRoot, const wchar_t* subKey) {
    RegDeleteTreeW(hRoot, subKey);
}

HRESULT RegisterComServer() {
    wchar_t modulePath[MAX_PATH]{};
    const DWORD len = GetModuleFileNameW(g_hModule, modulePath, MAX_PATH);
    if (len == 0 || len >= MAX_PATH) {
        return E_FAIL;
    }

    const std::wstring clsidKey = std::wstring(L"CLSID\\") + kPrismCamClsidStr;
    const std::wstring inprocKey = clsidKey + L"\\InprocServer32";

    HRESULT hr = SetRegKeyValue(HKEY_CLASSES_ROOT, clsidKey.c_str(), nullptr, kPrismCamFriendlyName);
    if (FAILED(hr)) return hr;

    hr = SetRegKeyValue(HKEY_CLASSES_ROOT, inprocKey.c_str(), nullptr, modulePath);
    if (FAILED(hr)) return hr;

    hr = SetRegKeyValue(HKEY_CLASSES_ROOT, inprocKey.c_str(), L"ThreadingModel", L"Both");
    return hr;
}

HRESULT RegisterDirectShowFilter() {
    const HRESULT comHr = CoInitialize(nullptr);
    HRESULT hr = E_FAIL;

    IFilterMapper2* pMapper = nullptr;
    hr = CoCreateInstance(
        CLSID_FilterMapper2,
        nullptr,
        CLSCTX_INPROC_SERVER,
        IID_IFilterMapper2,
        reinterpret_cast<void**>(&pMapper)
    );
    if (SUCCEEDED(hr) && pMapper) {
        REGPINTYPES pinTypes[2]{};
        pinTypes[0].clsMajorType = &MEDIATYPE_Video;
        pinTypes[0].clsMinorType = &MEDIASUBTYPE_RGB32;
        pinTypes[1].clsMajorType = &MEDIATYPE_Video;
        pinTypes[1].clsMinorType = &MEDIASUBTYPE_RGB24;

        REGFILTERPINS2 regPin{};
        regPin.dwFlags = REG_PINFLAG_B_OUTPUT;
        regPin.cInstances = 1;
        regPin.nMediaTypes = 2;
        regPin.lpMediaType = pinTypes;
        regPin.nMediums = 0;
        regPin.lpMedium = nullptr;
        regPin.clsPinCategory = &PIN_CATEGORY_CAPTURE;

        REGFILTER2 rf2{};
        rf2.dwVersion = 2;
        rf2.dwMerit = MERIT_DO_NOT_USE;
        rf2.cPins2 = 1;
        rf2.rgPins2 = &regPin;

        hr = pMapper->RegisterFilter(
            CLSID_PrismCamFilter,
            kPrismCamFriendlyName,
            nullptr,
            &CLSID_VideoInputDeviceCategory,
            nullptr,
            &rf2
        );
        pMapper->Release();
    }

    if (SUCCEEDED(comHr)) {
        CoUninitialize();
    }
    return hr;
}

HRESULT UnregisterDirectShowFilter() {
    const HRESULT comHr = CoInitialize(nullptr);
    IFilterMapper2* pMapper = nullptr;
    HRESULT hr = CoCreateInstance(
        CLSID_FilterMapper2,
        nullptr,
        CLSCTX_INPROC_SERVER,
        IID_IFilterMapper2,
        reinterpret_cast<void**>(&pMapper)
    );
    if (SUCCEEDED(hr) && pMapper) {
        hr = pMapper->UnregisterFilter(&CLSID_VideoInputDeviceCategory, nullptr, CLSID_PrismCamFilter);
        pMapper->Release();
    }
    if (SUCCEEDED(comHr)) {
        CoUninitialize();
    }
    return S_OK;
}

} // namespace

} // namespace prismcam

extern "C" BOOL APIENTRY DllMain(HMODULE hModule, DWORD ulReason, LPVOID) {
    if (ulReason == DLL_PROCESS_ATTACH) {
        prismcam::g_hModule = hModule;
        DisableThreadLibraryCalls(hModule);
    }
    return TRUE;
}

STDAPI DllGetClassObject(REFCLSID rclsid, REFIID riid, LPVOID* ppv) {
    if (!ppv) return E_POINTER;
    *ppv = nullptr;
    if (rclsid != prismcam::CLSID_PrismCamFilter) {
        return CLASS_E_CLASSNOTAVAILABLE;
    }
    auto* factory = new (std::nothrow) prismcam::PrismCamClassFactory();
    if (!factory) {
        return E_OUTOFMEMORY;
    }
    const HRESULT hr = factory->QueryInterface(riid, ppv);
    factory->Release();
    return hr;
}

STDAPI DllCanUnloadNow() {
    return (prismcam::g_cObjects == 0 && prismcam::g_cServerLocks == 0) ? S_OK : S_FALSE;
}

STDAPI DllRegisterServer() {
    HRESULT hr = prismcam::RegisterComServer();
    if (FAILED(hr)) return hr;
    return prismcam::RegisterDirectShowFilter();
}

STDAPI DllUnregisterServer() {
    prismcam::UnregisterDirectShowFilter();
    const std::wstring clsidKey = std::wstring(L"CLSID\\") + prismcam::kPrismCamClsidStr;
    prismcam::DeleteRegTreeQuietly(HKEY_CLASSES_ROOT, clsidKey.c_str());
    return S_OK;
}
