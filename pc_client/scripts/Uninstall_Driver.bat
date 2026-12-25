@echo off
setlocal EnableExtensions

title PrismCam Video Driver Uninstaller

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
echo   PrismCam Video - Virtual Camera Driver Uninstaller
echo ========================================================
echo.

if exist "%DLL_X64%" (
    echo [1/2] Unregistering 64-bit driver...
    "%SystemRoot%\System32\regsvr32.exe" /u /s "%DLL_X64%"
    echo       Done
) else (
    echo [1/2] PrismCamDriver_x64.dll not found, skipping.
)

if exist "%DLL_X86%" (
    if exist "%SystemRoot%\SysWOW64\regsvr32.exe" (
        echo [2/2] Unregistering 32-bit driver...
        "%SystemRoot%\SysWOW64\regsvr32.exe" /u /s "%DLL_X86%"
        echo       Done
    )
) else (
    echo [2/2] PrismCamDriver_x86.dll not found, skipping.
)

echo.
echo "PrismCam Video" has been unregistered.
echo Restart OBS Studio, Zoom, Discord, or your browser to finish removal.
echo.
pause
exit /b 0
