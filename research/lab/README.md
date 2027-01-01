# SmartSpend Lab

This standalone Android project builds a local demonstration with seven synthetic
message pairs. It has a separate package, no permissions and no persistent ledger.
Default app builds exclude the Lab. The standalone build copies the experimental
parser and the existing budget and formatting helpers into a generated directory.

From the repository root with JDK 17 or 21, ANDROID_HOME and Android SDK 35 installed, run

    .\gradlew.bat -p research/lab testDebugUnitTest assembleDebug

The APK is in research/lab/build/outputs/apk/debug/.

## Optional practice integration

The standalone Lab's **Try a sample budget** accepts starting spend and limit
in rupees. Use 750 and 1000 to reproduce the first scenario.

To compile the dashboard integration from the root, run

    .\gradlew.bat -Prehearsal -PverificationPreview :app:testDebugUnitTest :app:assembleDebug

Use a separate test device for this build. Practice shares the demo package ID.
In the student dashboard menu select **Test duplicate payments**. The preview
uses a snapshot of the last calculated aggregate budget, excluding per-purchase
limits. It passes only spent and limit in paise. Leaving the preview discards
the simulation. The surrounding practice app retains its existing Firebase and
SMS behaviour. Only the standalone Lab is permission-free.

## Phone checks

1. In the first example, check that ₹900–₹1,050 shows only the certain 80% warning.
   Choose two payments to see the limit reached. Reveal the matching references.
   The total should return to ₹900. Reset and try one payment.
2. In the second example, choose one payment. Different references should correct
   ₹700 to ₹850 and trigger the warning preview.
3. In the third example, both totals are below 80%. No question should appear.
4. Check that repeated and distinct references yield ₹900 and ₹1,050 respectively.
   Conflicting amounts require review. The failed payment case should show ₹770.

## Research scope

Each example assumes one student, one day, a ₹1,000 limit and trusted simulated
references. Revealing references recomputes the pair. The preview shows only
the lower bound's budget band. It neither sends alerts nor enforces access control.
There is no bank connection, sender authentication or reconciliation across days.
The questions depend on thresholds, without a learned model. The examples are
functional checks and cannot establish real-world accuracy or publication novelty.
