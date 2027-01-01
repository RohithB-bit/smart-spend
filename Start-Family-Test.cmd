@echo off
setlocal
pushd "%~dp0"
set "PATH=%USERPROFILE%\.jdks\jbr-21.0.11\bin;%LOCALAPPDATA%\Android\Sdk\platform-tools;%PATH%"
set "NODE_PATH=%CD%\.gradle\privacy-tools\node_modules"
node firebase\roles\phones.cjs
popd
pause
