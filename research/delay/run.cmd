@echo off
setlocal
pushd "%~dp0..\.."
if exist "%USERPROFILE%\.jdks\jbr-21.0.11\bin\javac.exe" set "PATH=%USERPROFILE%\.jdks\jbr-21.0.11\bin;%PATH%"
set "out=.gradle\delay"
javac -encoding UTF-8 -d "%out%" research\delay\DelayStudy.java || exit /b 1
java -Xmx384m -cp "%out%" DelayStudy "%out%\results.csv" || exit /b 1
copy /y "%out%\results.csv" research\delay\results.csv >nul
popd
