@echo off
setlocal EnableExtensions

title PrismCam Video Driver Installer

:: Check for Administrator privileges
net session >nul 2>&1
if %errorLevel% neq 0 (
    echo [PrismCam] Requesting Administrator privileges...
    powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
    exit /b 0
)

set "SCRIPT_DIR=%~dp0"
set "DLL_X64=%SCRIPT_DIR%PrismCamDriver_x64.dll"
set "DLL_X86=%SCRIPT_DIR%PrismCamDriver_x86.dll"

echo ========================================================
echo   PrismCam Video - Virtual Camera Driver Installer
echo ========================================================
echo.

if not exist "%DLL_X64%" (
    echo [ERROR] Missing PrismCamDriver_x64.dll in:
    echo         %SCRIPT_DIR%
    pause
    exit /b 1
)

if not exist "%DLL_X86%" (
    echo [ERROR] Missing PrismCamDriver_x86.dll in:
    echo         %SCRIPT_DIR%
    pause
    exit /b 1
)

echo [1/2] Registering 64-bit driver (PrismCamDriver_x64.dll)...
"%SystemRoot%\System32\regsvr32.exe" /s "%DLL_X64%"
set "RC64=%errorLevel%"
if not "%RC64%"=="0" (
    echo [ERROR] 64-bit registration failed with code %RC64%.
    pause
    exit /b %RC64%
)
echo       OK

echo [2/2] Registering 32-bit driver (PrismCamDriver_x86.dll)...
if exist "%SystemRoot%\SysWOW64\regsvr32.exe" (
    "%SystemRoot%\SysWOW64\regsvr32.exe" /s "%DLL_X86%"
    set "RC86=%errorLevel%"
    if not "%RC86%"=="0" (
        echo [WARNING] 32-bit registration returned code %RC86%.
    ) else (
        echo       OK
    )
) else (
    echo       Skipped (32-bit subsystem not present)
)

echo.
echo ========================================================
echo   SUCCESS! "PrismCam Video" is now registered!
echo.
echo   Next steps:
echo   1. Restart OBS Studio, Zoom, Discord, or your browser.
echo   2. Select "PrismCam Video" as your camera device.
echo   3. Launch PrismCam-Client.exe and click Start.
echo ========================================================
echo.
pause
exit /b 0
