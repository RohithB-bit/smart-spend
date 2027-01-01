# Parent privacy preview

This is a separate, read-only prototype. The existing app, sign-in, budgets, notifications and Firebase deployment are unchanged. Never give the parent the student PIN for a privacy test.

## Local check

Run from the repository root with Java 21, Node 22 and the official Firestore emulator JAR.

    npm install --prefix firebase/roles --ignore-scripts
    node firebase/roles/check.cjs .gradle/firestore-emulator-1.19.8.jar

Keep loopback port 18080 free. The test starts a temporary emulator with the repository rules and uses two synthetic families. Expected denied writes generate permission warnings. It uses simulated authentication contexts and a client adapter for reads. It does not exercise token verification, deployed functions or production transaction consistency.

## Android

Build research/parent as a standalone Android project. The default build displays an offline fixture. No phone numbers, student credentials or Firebase setup are needed. The sample combines a ₹100 debit, ₹25 repayment, ₹50 additional income and one pending ₹550 credit.

For a separate staging project named smartspend-staging-* only, supply Gradle properties preview_project_id, preview_google_app_id and preview_google_api_key for the parent Android registration. The staged flow requires email/password sign-in, verified email, a server-assigned smartSpendRole claim of parent, a private roleLinks/{parentUid} document containing parentUid, childUid and active=true, and the parentOverview callable in us-central1. Provision after independent family verification. No client can create a link under the tested rules. Disable a link to deny subsequent requests.

## Limits

Summary periods use India time and Monday weeks. Per Transaction is unavailable to avoid returning an individual payment. A single expense or changes between summaries may still reveal amounts. The prototype reads all student transactions on each refresh. Measure read cost before scaling. The existing student account retains its original write privileges. Test real authentication, linking, sign-out, revocation, and two-device totals on staging before considering migration.

## USB sign-in test on the development laptop

Build with -PlocalRoles=true and copy the debug APK to research/parent/build/SmartSpendParent-USB.apk before rebuilding the offline variant. The local variant has a separate package ID ending in .local and uses loopback HTTP only for the emulators. The launcher expects the existing local JDK, SDK, emulator JAR and installed dependencies.

Run Start-Parent-Test.cmd check for the local session tests without a phone. Run Start-Parent-Test.cmd without arguments with one USB debugging device attached to install the test app and forward local Auth and callable ports. Use synthetic accounts only. The server prints credentials when ready. Sign in with parent1@example.test, type add in the terminal, refresh, then type revoke and refresh. Type restore to allow login again. Type quit to stop and remove the USB mappings. Test sessions use disposable emulator data and a simulated student client. No live Firebase changes.
