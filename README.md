# SmartSpend

SmartSpend is a native Android expense tracker for students and parents. It records spending against an agreed allowance. It does not transfer funds or block bank or UPI payments.

## Demo workflow

1. Use the same build mode on both phones. Set up a parent with a reachable mobile number, verify the setup code and choose a budget.
2. Register the linked student. Sign in on the student phone with the parent number, student username and PIN.
3. Use the parent sign-in flow and the parent login code on the second phone. Both screens use the linked Firebase identity in this prototype.
4. Set a daily limit of ₹100 in a fresh test period. Add ₹80, then ₹10 and another ₹10. Expect an 80% warning, no repeat at 90%, then a 100% alert. Check alert history and actual SMS receipt separately.
5. Request an increase on the student phone. Review the request and enter the corresponding code on the parent phone. An approval changes the tracked allowance for the active period.

## Features and limits

- Manual expenses and rule-based capture from supported incoming debit SMS messages. Carrier wording and permissions affect capture.
- Per-transaction, daily, weekly and monthly budgets. A direct jump past both thresholds selects only the 100% alert.
- Expense filters, category totals, month, year and all-time reports, and a shareable summary.
- The student device sends budget SMS messages through Android. A database alert record alone does not prove delivery. Use test data and consenting phone owners. SMS charges may apply.

## Build and test

Open the repository root in Android Studio with JDK 17 and Android SDK 35. Minimum Android API level is 23. The Firebase Android application ID is com.example.smartsspend. Use the authorised project configuration in app/google-services.json, Firebase Authentication and Cloud Firestore. Review firebase/firestore.rules before deploying to a separate environment. A Git push does not deploy Firestore rules.

From PowerShell at the repository root:

    .\gradlew.bat testDebugUnitTest
    .\gradlew.bat assembleDebug
    .\gradlew.bat -Prehearsal assembleDebug

The default debug build is Demo. The rehearsal flag selects Practice. They use the same Android application ID and different account namespaces. Installing one over the other can change which credentials work. The output for either build is app/build/outputs/apk/debug/app-debug.apk.

The local unit tests cover currency formatting, balance and threshold boundaries. Test real SMS, OTP and synchronisation on two physical devices before a live demonstration. Any experiments under research/ are separate from the installed app.
