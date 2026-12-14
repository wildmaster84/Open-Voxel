@echo off
REM Build the full reactor (engine + client compiled together from source --
REM no stale .m2 engine jar) and deploy the client as a LOCAL launcher
REM version. Local versions are never sha-checked or re-downloaded, so what
REM you build is always what Play runs.
cd /d %~dp0
call mvn -q package -DskipTests
if errorlevel 1 (
    echo BUILD FAILED
    exit /b 1
)
REM NOT 0.0.8-Dev: that id IS in the launcher manifest, so the launcher
REM treats the local jar as a stale install and re-downloads over it.
REM 0.0.8-Planets is absent from the manifest, so it is a local build and
REM is never sha-checked or replaced.
set "VDIR=%APPDATA%\OpenVoxel\OpenVoxel Launcher\game\versions\0.0.8-Planets"
if not exist "%VDIR%" mkdir "%VDIR%"
copy /y client\target\client-0.0.8-Debug.jar "%VDIR%\openvoxel-0.0.8-Planets.jar" >nul
echo Deployed 0.0.8-Planets -- pick "0.0.8-Planets (local build)" in the launcher version list.
