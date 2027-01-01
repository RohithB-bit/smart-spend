@echo off
setlocal
pushd "%~dp0"
set "PATH=%USERPROFILE%\.jdks\jbr-21.0.11\bin;%LOCALAPPDATA%\Android\Sdk\platform-tools;%PATH%"
set "NODE_PATH=%CD%\.gradle\privacy-tools\node_modules"
if "%1"=="check" goto check
echo Connect ONE authorized USB debugging phone. Only the test app will be installed.
adb get-state || goto failed
adb reverse --no-rebind tcp:19099 tcp:19099 || goto failed
adb reverse --no-rebind tcp:15001 tcp:15001 || goto clearAuth
adb install -r research\parent\build\SmartSpendParent-USB.apk || goto clearBoth
echo Wait for USB preview ready before signing in.
node firebase\roles\session.cjs .gradle\firestore-emulator-1.19.8.jar --serve 2>.gradle\roles-usb.log
if errorlevel 1 echo Check .gradle\roles-usb.log for errors.
:clearBoth
adb reverse --remove tcp:15001
:clearAuth
adb reverse --remove tcp:19099
goto done
:failed
echo Check USB debugging, accept the phone prompt and retry.
:done
pause
popd
exit /b
:check
node firebase\roles\session.cjs .gradle\firestore-emulator-1.19.8.jar 2>.gradle\roles-usb.log
exit /b %errorlevel%
