# SmartSpend — Android Mobile Application

> **Tagline:** Manage spending. Build better money habits.

SmartSpend is a native Android application designed to help parents monitor their children's financial activity and receive automatic SMS alerts whenever a child exceeds a parent-approved spending limit.

---

## Key Features & Architecture

### Two-Role Architecture
1. **Parent Portal (Setup Only):**
   - No recurring login, dashboard, or parent password required.
   - Enter contact details (Name, Mobile, Email).
   - Verify mobile number via OTP.
   - Configure custom spending limit and limit period (**Per Transaction**, **Daily**, **Weekly**, or **Monthly**).
2. **Student Portal (Child Account):**
   - Register account linked to verified parent mobile number.
   - Secure login via Parent Phone + Username + PIN.
   - Visual dashboard with real-time budget progress bar, spending summary, and recent transactions.
   - Record transactions with categories (Food, Shopping, Travel, Education, Entertainment, Other).
   - Filterable transaction history and dedicated Spending Alerts log.

### Real-Time Spending Limit & Automatic Parent SMS Alert
- Whenever a transaction is saved, the app queries Cloud Firestore for the approved limit and period boundaries.
- If spending exceeds the limit, an alert is recorded in Firestore and Firebase Cloud Function sends an SMS to the parent:
  ```text
  SMARTSPEND ALERT!

  Your child has exceeded the approved spending limit.

  Child: Rahul
  Spending limit: ₹1,000.00
  Actual spending: ₹1,150.00
  Excess amount: ₹150.00

  Please check your child's spending activity.

  — SmartSpend
  ```
- Duplicate alert detection prevents repeated SMS notifications for the same event window.

---

## Project Structure

```text
SmartSpend/
├── app/
│   ├── src/main/
│   │   ├── AndroidManifest.xml
│   │   ├── java/com/example/smartspend/
│   │   │   ├── SmartSpendApplication.java
│   │   │   ├── activities/
│   │   │   │   ├── MainActivity.java
│   │   │   │   ├── ParentSetupActivity.java
│   │   │   │   ├── ParentOtpActivity.java
│   │   │   │   ├── ParentConfirmationActivity.java
│   │   │   │   ├── ChildRegistrationActivity.java
│   │   │   │   ├── ChildLoginActivity.java
│   │   │   │   ├── ChildDashboardActivity.java
│   │   │   │   ├── AddTransactionActivity.java
│   │   │   │   ├── TransactionHistoryActivity.java
│   │   │   │   └── SpendingAlertActivity.java
│   │   │   ├── adapters/
│   │   │   │   ├── TransactionAdapter.java
│   │   │   │   ├── CategoryAdapter.java
│   │   │   │   └── AlertAdapter.java
│   │   │   ├── firebase/
│   │   │   │   ├── FirebaseHelper.java
│   │   │   │   └── SpendingCalculator.java
│   │   │   ├── models/
│   │   │   │   ├── User.java
│   │   │   │   ├── Parent.java
│   │   │   │   ├── SpendingLimit.java
│   │   │   │   ├── SpendTransaction.java
│   │   │   │   ├── Alert.java
│   │   │   │   └── Category.java
│   │   │   └── utils/
│   │   │       ├── Constants.java
│   │   │       ├── DateUtils.java
│   │   │       ├── ValidationUtils.java
│   │   │       └── PreferenceManager.java
│   │   └── res/
│   │       ├── drawable/
│   │       ├── layout/
│   │       ├── menu/
│   │       └── values/
├── firebase/
│   ├── firestore.rules
│   ├── firestore.indexes.json
│   ├── firebase.json
│   └── functions/
│       ├── index.js
│       └── package.json
├── settings.gradle
├── build.gradle
└── gradle.properties
```

---

## Setup & Running in Android Studio

1. **Open Project**:
   - Open Android Studio.
   - Click **File > Open** and select:
     `C:\Users\bljra\.gemini\antigravity\scratch\SmartSpend`
2. **Add Firebase Configuration**:
   - Create a project on [Firebase Console](https://console.firebase.google.com/).
   - Add an Android app with package name `com.example.smartspend`.
   - Download `google-services.json` and place it in the `SmartSpend/app/` folder.
   - In Firebase Console, enable:
     - **Authentication**: Email/Password and Phone providers.
     - **Cloud Firestore**: Start in production mode with provided `firestore.rules`.
3. **Run App**:
   - Select an Android Virtual Device (AVD Emulator) or connected physical device.
   - Click the green **Run (▶)** button (`Shift + F10`).
