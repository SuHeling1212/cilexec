@echo off
setlocal
set "SRC=%~dp0"
set "RUN=%LOCALAPPDATA%\CilExec\runtime-%RANDOM%-%RANDOM%"
if not exist "%SRC%jdk-26.0.2.1\bin\java.exe" goto fail
if not exist "%SRC%cilexec-app.jar" goto fail
mkdir "%RUN%" || goto fail
echo Preparing local Java and CilExec...
robocopy "%SRC%jdk-26.0.2.1" "%RUN%\jdk" /E /R:1 /W:1 /NFL /NDL /NJH /NJS /NP
if errorlevel 8 goto fail
copy /b "%SRC%cilexec-app.jar" "%RUN%\cilexec-app.jar" >nul || goto fail
cd /d "%RUN%" || goto fail
set "PATH=%RUN%\jdk\bin;%PATH%"
set "PGCTLTIMEOUT=120"
"%RUN%\jdk\bin\java.exe" --enable-native-access=ALL-UNNAMED "-Dcilexec.data=%SRC%cilexec-data" -jar "%RUN%\cilexec-app.jar"
set "RESULT=%ERRORLEVEL%"
cd /d "%LOCALAPPDATA%\CilExec" || goto fail
if "%RESULT%"=="0" rmdir /s /q "%RUN%"
if not "%RESULT%"=="0" pause
exit /b %RESULT%
:fail
echo Cannot prepare CilExec. Check the JDK directory, JAR and free disk space.
pause
exit /b 1
