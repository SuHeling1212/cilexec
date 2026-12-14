@echo off
cd /d "%TEMP%"
echo DESKTOP>COM1
ver
"%~dp0jdk\bin\java.exe" --enable-native-access=ALL-UNNAMED -cp "%~dp0classes" com.follarce.app.ChineseProbe
if errorlevel 1 (echo PROBE_ERROR>COM1) else (echo PROBE_OK>COM1)
timeout /t 60
