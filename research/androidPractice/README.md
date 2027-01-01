# SmartSpend Practice

This standalone Android project shares the SmartSpend lab and money-formatting helpers with the repository. The production Gradle project does not include it. Its package is com.example.smartsspend.adaptivepractice. It has no account, Firebase, internet or SMS integration. The previous duplicate lab is a separate simulation with its original rules.

The engine directory is the unedited Java source snapshot from SmartSpend_Java17_FinalEvaluation.zip. Only the runtime subset listed in build.gradle is compiled. The generated copy replaces Java 16 Stream.toList with a collector for Android. The practice minimum is Android 8 (API 26). The app uses in-memory simulated dates and explicit steps instead of wall-clock timers. The two-stage policy optimizes provisional spending estimates. The alert preview uses ledger notices only.

## Checks

1. At ₹750, open Two pending payments. Confirm travel and food. Estimated spend is ₹880. There is no confirmed alert. Select Only food posted. Verified spend is ₹810 with an 80% warning.
2. Start at ₹930. The 80% warning already applies. Both payments posted gives ₹1,060 and the 100% alert. Only food posted gives ₹990.
3. Bank update expected starts with WAIT. Simulate 30 seconds without an update to see a question about food. A bank update can also settle the sample directly.
4. Unreliable answers starts with SKIP. No student prompt is needed.
5. In Two pending payments, simulate no reply to the first question. Finish the next prompt if shown, then enter a late reply. Only the estimate can change until bank records arrive.
6. Duplicate and SMS examples opens the previous offline practice tools. Returning to All examples discards the active adaptive example.

All 18 host tests passed. The standalone Android SDK build of version 1.0-practice passed APK signature and alignment checks. Device testing is still outstanding.
