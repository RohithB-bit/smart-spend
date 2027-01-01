# SmartSpend project handoff

## Before the UI redesign

This checkpoint includes the student and parent flows, SMS and manual expenses, budgets, alerts, credit and repayment tracking, payment review, privacy tooling and research work. The Android app uses Java and XML layouts. Keep existing local changes and preserve demo and practice separation.

The adaptive practice build uses selected Java engine sources from `research/androidPractice/engine` with the advisor in `app/src/adaptive`. The standalone practice app and research evaluations remain separate. Practice estimates must never record an expense, change confirmed spending or trigger parental alerts. Explicit payment review is separate. External income never raises the approved budget.

The project owner reported 55 passing local tests and successful phone checks for adaptive estimates, matching and conflicting payment references, and temporary estimate isolation. These were not rerun for this Git checkpoint.

## Build and test

From the repository root in PowerShell with Android SDK 35 and a compatible JDK configured, run these commands separately.

```powershell
./gradlew.bat :app:assembleDebug
./gradlew.bat -Prehearsal -PverificationPreview -PadaptiveReview :app:testDebugUnitTest
./gradlew.bat -Prehearsal -PverificationPreview -PadaptiveReview :app:assembleDebug
```

The first command builds the demo. The next two test and build adaptive practice. Both builds can use the same debug APK output path. Label copies separately before switching variants.

## Next work

- Await the owner's design choice. Frosted Pearl, Smoked Graphite and Emerald Glass were previewed outside the Android project. Keep the original confident Finn, light and dark modes, readable amounts and restrained motion.
- Verify the practice baseline before changes. Work one screen at a time and provide short phone checks with expected results. Preserve authentication, transaction logic, financial calculations, Firebase rules, research logic and build configuration.
- The owner reports a synthetic evaluation across 60 scenarios, two objectives, five strategies and 1,000 trajectories per cell. The overall advantage over greedy EVSI is statistically inconclusive. Verify original results before publication claims.
- Obtain permission before future pushes or Firebase deployments. Keep credentials and local review exports out of this document.
