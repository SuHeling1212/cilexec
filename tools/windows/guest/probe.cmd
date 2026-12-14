@echo off
cd /d "%TEMP%"
echo DESKTOP>COM1
ver
set "PATH=%~dp0jdk\bin;%PATH%"
copy /y "%~dp0app.jar" app.jar >nul
echo KEY_WAIT>COM1
java --enable-native-access=ALL-UNNAMED -cp "%~dp0classes" com.follarce.app.ChineseProbe
if errorlevel 1 (echo KEY_FAIL>COM1) else (echo KEY_OK>COM1)
powershell -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0test.ps1"
if errorlevel 1 (echo PROBE_ERROR>COM1) else (echo PROBE_OK>COM1)
timeout /t 60
