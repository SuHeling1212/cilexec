@echo off
cd /d "%TEMP%"
set "PATH=%~dp0jdk\bin;%PATH%"
copy /y "%~dp0app.jar" app.jar >nul
copy /y "%~dp0map.txt" map.txt >nul
start "CilExec Recovery Test" powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0test.ps1"
exit
