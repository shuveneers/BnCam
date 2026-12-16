@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Apply_BnCam_Delta_07.ps1"
if errorlevel 1 (
  echo Delta 07 niet volledig toegepast. Zie foutmelding hierboven.
  pause
  exit /b 1
)
echo Bouw de APK opnieuw via Gradle zodat de gewijzigde GLSL in SPIR-V wordt opgenomen.
pause
