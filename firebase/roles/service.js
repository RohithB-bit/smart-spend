"use strict";
const IST = 330*60000;
// A single transaction amount would defeat the purpose of this aggregate preview.
const periods = ["Daily","Weekly","Monthly"];
function periodStart(period, now) {
  const d = new Date(now+IST);
  d.setUTCHours(0,0,0,0);
  if (period==="Monthly") d.setUTCDate(1);
  if (period==="Weekly") d.setUTCDate(d.getUTCDate()-(d.getUTCDay()+6)%7);
  return d.getTime()-IST;
}
function paise(n) {
  if (!Number.isSafeInteger(n) || n<0) throw new RangeError("Invalid amount");
  return n;
}
function summary(user,limit,expenses,now,HttpsError) {
  const period = limit.limitPeriod;
  if (!periods.includes(period)) throw new HttpsError("failed-precondition","Unknown budget period");
  const start=periodStart(period,now);
  const budgetPaise=paise(Math.round(100*(limit.limitAmount+
    (limit.extraPeriodStart===start ? limit.extraAmount || 0 : 0))));
  const offsets=new Map();
  const credits=user.practiceRepayments || {};
  let incomePaise=0,pendingPaise=0,pendingCount=0;
  for (const entry of Object.values(credits)) {
    if (entry.debit) offsets.set(entry.debit,(offsets.get(entry.debit)||0)+paise(entry.paise));
    if (entry.received>=start && entry.received<=now) incomePaise+=paise(entry.income??0);
  }
  for (const [id,entry] of Object.entries(user.practicePendingCredits||{})) {
    if (Object.hasOwn(credits,id)) continue;
    pendingPaise+=paise(entry.amount);
    pendingCount++;
  }
  let spentPaise=0;
  for (const doc of expenses) {
    const row=doc.data();
    const time=row.transactionDate??row.timestamp??row.createdAt??row.date;
    if (!Number.isSafeInteger(time) || time<start || time>now) continue;
    const gross=paise(Math.round(row.amount*100));
    spentPaise+=Math.max(0,gross-(offsets.get(doc.id)||0));
  }
  // Explicit output allowlist. Never forward snapshots, profile fields or transaction rows.
  return {period,budgetPaise,spentPaise:paise(spentPaise),incomePaise:paise(incomePaise),
    pendingPaise:paise(pendingPaise),pendingCount};
}

exports.overview=async (request,db,HttpsError,now=Date.now())=>{
  if (!request.auth) throw new HttpsError("unauthenticated","Sign in first");
  const uid=request.auth.uid;
  const deny=()=>{throw new HttpsError("permission-denied","No active parent link")};
  if (request.auth.token.smartSpendRole!=="parent" || request.auth.token.email_verified!==true) deny();
  if (!request.data || request.data.action!=="overview" || Object.keys(request.data).length!==1)
    throw new HttpsError("invalid-argument","Expected overview only");
  return db.runTransaction(async tx=>{
    // Provisioned by the trusted admin only. No client-supplied child identifiers.
    const link=(await tx.get(db.doc("roleLinks/"+uid))).data();
    if (!link || link.active!==true || link.parentUid!==uid || link.childUid===uid ||
        typeof link.childUid!=="string" || !/^[A-Za-z0-9_-]{1,128}$/.test(link.childUid)) deny();
    const child=link.childUid;
    const user=(await tx.get(db.doc("users/"+child))).data();
    const limit=(await tx.get(db.doc("spendingLimits/"+child))).data();
    if (!user || user.uid!==child || !limit || limit.childId!==child) deny();
    const rows=await tx.get(db.collection("transactions").where("childId","==",child));
    return summary(user,limit,rows.docs,now,HttpsError);
  });
};
