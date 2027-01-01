@echo off
setlocal
pushd "%~dp0"
if exist "%USERPROFILE%\.jdks\jbr-21.0.11\bin\javac.exe" set "PATH=%USERPROFILE%\.jdks\jbr-21.0.11\bin;%PATH%"
set "app=..\..\app\src\main\java\com\example\smartspend"
set "lab=..\lab\src\main\java\com\example\smartspend\lab"
set "old=..\..\.gradle\evalRound2"
if not exist "%old%" mkdir "%old%"
copy /y round2\PracticePayment.java.txt "%old%\PracticePayment.java" >nul || exit /b 1
javac -encoding UTF-8 -d "%old%" Evaluation.java PaymentStreamExperiment.java ..\DebitEvidence.java "%old%\PracticePayment.java" "%app%\notifications\ReviewPolicy.java" "%app%\firebase\BudgetThreshold.java" "%app%\firebase\Repayments.java" "%lab%\PaymentStream.java" "%lab%\Verification.java" || exit /b 1
copy /y variants.txt "%old%\variants.txt" >nul || exit /b 1
pushd "%old%"
java -cp . com.example.smartspend.notifications.Evaluation variants > variants-results.txt || exit /b 1
popd
copy /y "%old%\variants.csv" round2\variants.csv >nul
type "%old%\variants-results.txt"
java -cp ..\..\.gradle\eval com.example.smartspend.notifications.Evaluation variants > variants-results.txt || exit /b 1
type variants-results.txt
popd
