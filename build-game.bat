@echo off
REM Build the full reactor (engine + client compiled together from source --
REM no stale .m2 engine jar) and deploy the client as a LOCAL launcher
REM version. Local versions are never sha-checked or re-downloaded, so what
REM you build is always what Play runs.
cd /d %~dp0
call mvn -q package -DskipTests -Dmaven.test.skip=true
if errorlevel 1 (
    echo BUILD FAILED
    exit /b 1
)
REM The version id must be ABSENT from the launcher manifest
REM (game\versions_manifest.json), or the launcher treats the local jar as a
REM stale install and re-downloads over it. 0.0.8-Debug and 0.0.8-Dev are both
REM in the manifest now -- do not deploy to either.
set "VDIR=%APPDATA%\OpenVoxel\OpenVoxel Launcher\game\versions\0.0.9-Debug.9"
if not exist "%VDIR%" mkdir "%VDIR%"
if not exist "client\target\client-0.0.9-Debug.jar" (
    echo BUILD FAILED - client\target\client-0.0.9-Debug.jar not found
    exit /b 1
)
copy /y client\target\client-0.0.9-Debug.jar "%VDIR%\openvoxel-0.0.9-Debug.9.jar" >nul
echo Deployed 0.0.9-Debug -- pick "0.0.9-Debug.9 (local build)" in the launcher version list.
