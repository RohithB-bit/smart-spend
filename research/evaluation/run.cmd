@echo off
setlocal
pushd "%~dp0"
if exist "%USERPROFILE%\.jdks\jbr-21.0.11\bin\javac.exe" set "PATH=%USERPROFILE%\.jdks\jbr-21.0.11\bin;%PATH%"
set "app=..\..\app\src\main\java\com\example\smartspend"
set "lab=..\lab\src\main\java\com\example\smartspend\lab"
set "out=..\..\.gradle\eval"
javac -encoding UTF-8 -d "%out%" Evaluation.java PaymentStreamExperiment.java ..\DebitEvidence.java ..\SequenceStudy.java "%app%\notifications\PracticePayment.java" "%app%\notifications\ReviewPolicy.java" "%app%\firebase\BudgetThreshold.java" "%app%\firebase\Repayments.java" "%lab%\PaymentStream.java" "%lab%\Verification.java" || exit /b 1
java -cp "%out%" com.example.smartspend.notifications.Evaluation > results.txt || exit /b 1
java -cp "%out%" com.example.smartspend.notifications.Evaluation challenge > challenge-results.txt || exit /b 1
java -cp "%out%" com.example.smartspend.notifications.Evaluation stress > stress-results.txt || exit /b 1
java -cp "%out%" SequenceStudy > sequences.csv || exit /b 1
type results.txt
popd


