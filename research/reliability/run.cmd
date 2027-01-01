@echo off
setlocal
pushd "%~dp0..\.."
if exist "%USERPROFILE%\.jdks\jbr-21.0.11\bin\javac.exe" set "PATH=%USERPROFILE%\.jdks\jbr-21.0.11\bin;%PATH%"
set "out=.gradle\reliability"
javac -encoding UTF-8 -d "%out%" app\src\main\java\com\example\smartspend\firebase\BudgetThreshold.java research\SequenceStudy.java research\reliability\ReliabilityStudy.java || exit /b 1
java -cp "%out%" ReliabilityStudy > "%out%\results.csv" || exit /b 1
copy /y "%out%\results.csv" research\reliability\results.csv >nul
popd
