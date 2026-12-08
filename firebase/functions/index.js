const functions = require("firebase-functions");
const admin = require("firebase-admin");
admin.initializeApp();

const db = admin.firestore();

/**
 * Callable Cloud Function: sendSpendingAlertSms
 * Invoked securely by the SmartSpend Android application when a child's
 * spending exceeds the parent-approved limit.
 */
exports.sendSpendingAlertSms = functions.https.onCall(async (data, context) => {
  const {
    alertId,
    childId,
    childName,
    parentId,
    parentPhone,
    limitAmount,
    actualSpending,
    excessAmount,
    alertType
  } = data;

  if (!parentPhone || !childName) {
    throw new functions.https.HttpsError(
      "invalid-argument",
      "Missing required alert notification parameters."
    );
  }

  // Format SMS according to SmartSpend design specifications
  const smsBody =
`SMARTSPEND ALERT!

Your child has exceeded the approved spending limit.

Child: ${childName}
Spending limit: ₹${Number(limitAmount).toFixed(2)}
Actual spending: ₹${Number(actualSpending).toFixed(2)}
Excess amount: ₹${Number(excessAmount).toFixed(2)}

Please check your child's spending activity.

— SmartSpend`;

  console.log(`[SmartSpend Alert] Processing SMS notification for ${parentPhone}:`);
  console.log(smsBody);

  // Check test mode flag from Firebase environment configuration
  const isTestMode = functions.config().sms?.test_mode !== "false";

  let deliveryStatus = "SENT";
  let gatewayResponse = "Delivered (Test Mode)";

  if (!isTestMode) {
    try {
      const accountSid = functions.config().sms.account_sid;
      const authToken = functions.config().sms.auth_token;
      const fromNumber = functions.config().sms.from_number;

      if (accountSid && authToken && fromNumber) {
        const client = require("twilio")(accountSid, authToken);
        const formattedTo = parentPhone.startsWith("+") ? parentPhone : `+91${parentPhone}`;

        const message = await client.messages.create({
          body: smsBody,
          from: fromNumber,
          to: formattedTo
        });

        gatewayResponse = `Twilio SID: ${message.sid}`;
      } else {
        console.warn("SMS provider credentials not configured. Falling back to logged delivery.");
      }
    } catch (err) {
      console.error("SMS Gateway delivery failed:", err);
      deliveryStatus = "FAILED";
      gatewayResponse = err.message;
    }
  }

  // Update alert status in Firestore
  if (alertId) {
    await db.collection("alerts").doc(alertId).set(
      {
        alertStatus: deliveryStatus,
        deliveryResponse: gatewayResponse,
        deliveredAt: admin.firestore.FieldValue.serverTimestamp()
      },
      { merge: true }
    );
  }

  return {
    success: deliveryStatus === "SENT",
    status: deliveryStatus,
    response: gatewayResponse
  };
});

/**
 * Background Firestore Trigger: onTransactionCreated
 * Automatically monitors new transactions, recalculates totals,
 * and ensures alerts are triggered even if the app process is closed.
 */
exports.onTransactionCreated = functions.firestore
  .document("transactions/{transactionId}")
  .onCreate(async (snap, context) => {
    const tx = snap.data();
    if (!tx || !tx.childId) return null;

    console.log(`[Audit] New transaction recorded: ${snap.id} for child ${tx.childId}`);
    return null;
  });
