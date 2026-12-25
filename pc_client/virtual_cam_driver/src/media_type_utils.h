#pragma once

#include <windows.h>
#include <dshow.h>
#include <amvideo.h>
#include <cstdint>
#include <cstring>

namespace prismcam {

inline void InitRgb24MediaType(AM_MEDIA_TYPE* pmt, int width, int height, int fps) {
    if (!pmt) return;
    ZeroMemory(pmt, sizeof(AM_MEDIA_TYPE));

    auto* pvi = static_cast<VIDEOINFOHEADER*>(CoTaskMemAlloc(sizeof(VIDEOINFOHEADER)));
    if (!pvi) return;
    ZeroMemory(pvi, sizeof(VIDEOINFOHEADER));

    const DWORD frameBytes = static_cast<DWORD>(width * height * 3);
    const REFERENCE_TIME avgTime = (fps > 0) ? (10000000LL / fps) : 333333LL;

    pvi->rcSource = {0, 0, width, height};
    pvi->rcTarget = {0, 0, width, height};
    pvi->dwBitRate = frameBytes * 8u * static_cast<DWORD>(fps > 0 ? fps : 30);
    pvi->dwBitErrorRate = 0;
    pvi->AvgTimePerFrame = avgTime;

    pvi->bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    pvi->bmiHeader.biWidth = width;
    pvi->bmiHeader.biHeight = height; // Positive = bottom-up DIB (standard RGB24)
    pvi->bmiHeader.biPlanes = 1;
    pvi->bmiHeader.biBitCount = 24;
    pvi->bmiHeader.biCompression = BI_RGB;
    pvi->bmiHeader.biSizeImage = frameBytes;
    pvi->bmiHeader.biXPelsPerMeter = 0;
    pvi->bmiHeader.biYPelsPerMeter = 0;
    pvi->bmiHeader.biClrUsed = 0;
    pvi->bmiHeader.biClrImportant = 0;

    pmt->majortype = MEDIATYPE_Video;
    pmt->subtype = MEDIASUBTYPE_RGB24;
    pmt->bFixedSizeSamples = TRUE;
    pmt->bTemporalCompression = FALSE;
    pmt->lSampleSize = frameBytes;
    pmt->formattype = FORMAT_VideoInfo;
    pmt->pUnk = nullptr;
    pmt->cbFormat = sizeof(VIDEOINFOHEADER);
    pmt->pbFormat = reinterpret_cast<BYTE*>(pvi);
}

inline void FreeMediaTypeFields(AM_MEDIA_TYPE& mt) {
    if (mt.cbFormat != 0 && mt.pbFormat != nullptr) {
        CoTaskMemFree(mt.pbFormat);
        mt.cbFormat = 0;
        mt.pbFormat = nullptr;
    }
    if (mt.pUnk != nullptr) {
        mt.pUnk->Release();
        mt.pUnk = nullptr;
    }
}

inline void DeleteMediaTypePtr(AM_MEDIA_TYPE* pmt) {
    if (!pmt) return;
    FreeMediaTypeFields(*pmt);
    CoTaskMemFree(pmt);
}

inline HRESULT CopyMediaTypeFields(AM_MEDIA_TYPE* pDst, const AM_MEDIA_TYPE* pSrc) {
    if (!pDst || !pSrc) return E_POINTER;
    *pDst = *pSrc;
    pDst->pUnk = nullptr;
    pDst->pbFormat = nullptr;
    if (pSrc->cbFormat > 0 && pSrc->pbFormat != nullptr) {
        pDst->pbFormat = static_cast<BYTE*>(CoTaskMemAlloc(pSrc->cbFormat));
        if (!pDst->pbFormat) {
            pDst->cbFormat = 0;
            return E_OUTOFMEMORY;
        }
        std::memcpy(pDst->pbFormat, pSrc->pbFormat, pSrc->cbFormat);
    } else {
        pDst->cbFormat = 0;
    }
    if (pSrc->pUnk != nullptr) {
        pDst->pUnk = pSrc->pUnk;
        pDst->pUnk->AddRef();
    }
    return S_OK;
}

inline AM_MEDIA_TYPE* CloneMediaTypePtr(const AM_MEDIA_TYPE* pSrc) {
    if (!pSrc) return nullptr;
    auto* pDst = static_cast<AM_MEDIA_TYPE*>(CoTaskMemAlloc(sizeof(AM_MEDIA_TYPE)));
    if (!pDst) return nullptr;
    if (FAILED(CopyMediaTypeFields(pDst, pSrc))) {
        CoTaskMemFree(pDst);
        return nullptr;
    }
    return pDst;
}

inline bool ExtractVideoInfo(const AM_MEDIA_TYPE* pmt, int& outWidth, int& outHeight, int& outFps) {
    if (!pmt) return false;
    if (pmt->majortype != MEDIATYPE_Video) return false;
    if (pmt->subtype != MEDIASUBTYPE_RGB24) return false;
    if (pmt->formattype != FORMAT_VideoInfo) return false;
    if (!pmt->pbFormat || pmt->cbFormat < sizeof(VIDEOINFOHEADER)) return false;

    const auto* pvi = reinterpret_cast<const VIDEOINFOHEADER*>(pmt->pbFormat);
    if (pvi->bmiHeader.biBitCount != 24 || pvi->bmiHeader.biCompression != BI_RGB) return false;
    const int w = pvi->bmiHeader.biWidth;
    const int h = pvi->bmiHeader.biHeight > 0 ? pvi->bmiHeader.biHeight : -pvi->bmiHeader.biHeight;
    if (w < 160 || w > 1920 || h < 120 || h > 1080) return false;

    outWidth = w;
    outHeight = h;
    if (pvi->AvgTimePerFrame > 0) {
        const int fps = static_cast<int>(10000000LL / pvi->AvgTimePerFrame);
        outFps = (fps >= 10 && fps <= 60) ? fps : 30;
    } else {
        outFps = 30;
    }
    return true;
}

inline void FillStreamConfigCaps(VIDEO_STREAM_CONFIG_CAPS* pCaps, int width, int height, int fps) {
    if (!pCaps) return;
    ZeroMemory(pCaps, sizeof(VIDEO_STREAM_CONFIG_CAPS));
    const REFERENCE_TIME frameTime = (fps > 0) ? (10000000LL / fps) : 333333LL;

    pCaps->guid = FORMAT_VideoInfo;
    pCaps->VideoStandard = 0;
    pCaps->InputSize = {width, height};
    pCaps->MinCroppingSize = {width, height};
    pCaps->MaxCroppingSize = {width, height};
    pCaps->CropGranularityX = 1;
    pCaps->CropGranularityY = 1;
    pCaps->CropAlignX = 1;
    pCaps->CropAlignY = 1;
    pCaps->MinOutputSize = {width, height};
    pCaps->MaxOutputSize = {width, height};
    pCaps->OutputGranularityX = 1;
    pCaps->OutputGranularityY = 1;
    pCaps->StretchTapsX = 0;
    pCaps->StretchTapsY = 0;
    pCaps->ShrinkTapsX = 0;
    pCaps->ShrinkTapsY = 0;
    pCaps->MinFrameInterval = frameTime;
    pCaps->MaxFrameInterval = 10000000LL / 15;
    pCaps->MinBitsPerSecond = width * height * 3 * 8 * 15;
    pCaps->MaxBitsPerSecond = width * height * 3 * 8 * (fps > 0 ? fps : 30);
}

inline void FillStandbyRgb24(uint8_t* dst, int width, int height) {
    if (!dst) return;
    const size_t pixelCount = static_cast<size_t>(width) * static_cast<size_t>(height);
    uint8_t* p = dst;
    for (size_t i = 0; i < pixelCount; ++i) {
        p[0] = kStandbyB;
        p[1] = kStandbyG;
        p[2] = kStandbyR;
        p += 3;
    }
}

} // namespace prismcam
