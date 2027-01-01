"use strict";
const assert=require("node:assert/strict");
const {spawn}=require("node:child_process");
const path=require("node:path");
const {initializeTestEnvironment,assertFails}=require("@firebase/rules-unit-testing");
const {overview:service}=require("./service");
const projectId="demo-smartspend-roles",host="127.0.0.1",port=18080;
const now=Date.UTC(2026,11,30,6);
class TestError extends Error { constructor(code,message){super(message);this.code=code;} }
const account=(uid,smartSpendRole="parent",email_verified=true)=>({uid,token:{smartSpendRole,email_verified}});
async function check(env,context){
  const raw=context.firestore();
  // The JS client lacks admin transaction queries. Use a fixed, read-only fixture during each call.
  const db={doc:x=>raw.doc(x),collection:x=>raw.collection(x),runTransaction:fn=>fn({get:ref=>ref.get()})};
  async function overview(auth,status,data={action:"overview"}){
    const result=service({auth,data},db,TestError,now);
    if(status===200)return result;
    await assert.rejects(result,{code:({400:"invalid-argument",401:"unauthenticated",403:"permission-denied"})[status]});
  }
  async function direct(auth,key,status,write=false){
    const ref=env.authenticatedContext(auth.uid,auth.token).firestore().doc(key);
    const result=write?ref.set({active:true}):ref.get();
    if(status===403) await assertFails(result);
    else assert.ok((await result).exists);
  }
  const p=account("parent1"),q=account("parent2"),s=account("child1","student");
  const unlinked=account("unlinked"),unverified=account("parent1","parent",false);
  for(const i of [1,2]){
    const childUid="child"+i,parentUid="parent"+i;
    await db.doc("roleLinks/"+parentUid).set({childUid,parentUid,active:true});
    await db.doc("users/"+childUid).set({uid:childUid,parentPhone:"hidden",loginHash:"hidden",
      practiceRepayments:{r:{debit:"tx"+i,paise:2500,received:now,income:5000}},
      practicePendingCredits:{pending:{amount:55000},r:{amount:7500}}});
    await db.doc("spendingLimits/"+childUid).set({childId:childUid,limitPeriod:"Daily",limitAmount:1000});
    await db.doc("transactions/tx"+i).set({childId:childUid,amount:i*100,description:"hidden",transactionDate:now});
  }
  await db.doc("transactions/old").set({childId:"child1",amount:999,transactionDate:now-2*86400000});
  const expected={period:"Daily",budgetPaise:100000,spentPaise:7500,incomePaise:5000,pendingPaise:55000,pendingCount:1};
  assert.deepEqual(await overview(p,200),expected);
  assert.deepEqual(await overview(q,200),{...expected,spentPaise:17500});
  console.log("PASS two linked parents, distinct aggregate totals and exact response fields");
  await overview(null,401);
  for(const token of [unlinked,s,unverified]) await overview(token,403);
  await overview(p,400,{action:"overview",childUid:"child2"});
  await overview(p,400,{action:"transactions"});
  console.log("PASS authentication, role, link and input checks");
  await direct(s,"transactions/tx1",200);
  await direct(s,"transactions/tx2",403);
  for(const doc of ["transactions/tx1","transactions/tx2","roleLinks/parent1","users/child1","spendingLimits/child1"])
    await direct(p,doc,403);
  await direct(s,"roleLinks/parent1",403,true);
  await direct(p,"roleLinks/parent1",403,true);
  console.log("PASS Firestore document access and link write checks");
  await db.doc("spendingLimits/child1").update({limitPeriod:"Per Transaction"});
  await assert.rejects(service({auth:p,data:{action:"overview"}},db,TestError,now),
    {code:"failed-precondition"});
  console.log("PASS no individual spending amount in per-transaction mode");
  await db.doc("roleLinks/parent1").update({active:false});
  await overview(p,403);
  console.log("PASS revocation with an existing session");

}
async function main(){
  const emulator=spawn("java",["-jar",process.argv[2],"--host",host,"--port",String(port),
    "--project_id",projectId,"--rules",path.resolve(__dirname,"../firestore.rules")],{windowsHide:true,stdio:"inherit"});
  let env;
  try{
    for(let i=0;i<60;i++){
      if(emulator.exitCode!==null)throw Error("Emulator stopped");
      try{await fetch("http://127.0.0.1:18080/");break;}catch{await new Promise(r=>setTimeout(r,250));}
    }
    env=await initializeTestEnvironment({projectId,firestore:{host,port}});
    await env.withSecurityRulesDisabled(ctx=>check(env,ctx));
  }finally{try{await env?.cleanup();}finally{emulator.kill();}}
}
main().catch(e=>{console.error(e);process.exitCode=1});
