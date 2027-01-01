"use strict";
// Test process only. Restrict outbound TCP before loading any SDK.
const net=require("node:net"),http=require("node:http"),path=require("node:path");
const {spawn}=require("node:child_process"),assert=require("node:assert/strict");
const host="127.0.0.1",projectId="demo-smartspend-roles";
const original=net.Socket.prototype.connect;
net.Socket.prototype.connect=function(...args){
  const opt=Array.isArray(args[0])?args[0][0]:args[0];
  const target=typeof opt==="object"?opt.host:args[1];
  if(target!==host && target!=="::ffff:127.0.0.1")throw Error("Only numeric loopback allowed");
  return original.apply(this,args);
};
Object.assign(process.env,{GCLOUD_PROJECT:projectId,GOOGLE_CLOUD_PROJECT:projectId,
  FIREBASE_CONFIG:JSON.stringify({projectId}),FIREBASE_AUTH_EMULATOR_HOST:host+":19099",
  FIRESTORE_EMULATOR_HOST:host+":18080",GCE_METADATA_HOST:host+":1",METADATA_SERVER_DETECTION:"none",
  NO_PROXY:host,GOOGLE_APPLICATION_CREDENTIALS:""});
const {createApp}=require("firebase-tools/lib/emulator/auth/server");
const {initializeApp,deleteApp}=require("firebase-admin/app");
const {Firestore}=require("@google-cloud/firestore");
const {getAuth}=require("firebase-admin/auth");
const app=initializeApp({projectId,credential:{getAccessToken:async()=>({access_token:"owner",expires_in:3600})}});
const db=new Firestore({projectId,host:"127.0.0.1:18080",ssl:false}),auth=getAuth(app);
const {onCall,HttpsError}=require("firebase-functions/v2/https");
const {overview}=require("./service");
const parentOverview=onCall(request=>overview(request,db,HttpsError));
const servers=[];
async function listen(handler,port){
  const srv=http.createServer(handler);
  await new Promise((ok,bad)=>srv.once("error",bad).listen(port,host,ok));
  servers.push(srv);
}
async function post(url,data,status=200,token){
  const r=await fetch("http://"+host+":"+url,{method:"POST",redirect:"error",
    headers:{"Content-Type":"application/json",...(token?{Authorization:"Bearer "+token}:{})},body:JSON.stringify(data)});
  const value=await r.json();
  assert.equal(r.status,status,JSON.stringify(value.error));
  return value;
}
const password="Sample-Only-7521";
const login=(uid,secret=password,status=200)=>post("19099/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-key",
  {email:uid+"@example.test",password:secret,returnSecureToken:true},status).then(x=>x.idToken);
const call=(token,status=200,data={action:"overview"})=>post("15001/"+projectId+"/us-central1/parentOverview",{data},status,token).then(x=>x.result);
async function main(){
  await listen(await createApp(projectId),19099);
  const express=require("express");
  await listen(express().use(express.json()).post("/"+projectId+"/us-central1/parentOverview",parentOverview),15001);
  for(let i=0;i<60;i++){
    if(child.exitCode!==null)throw Error("Local Firestore failed to start");
    try{await fetch("http://127.0.0.1:18080/");break;}catch{await new Promise(r=>setTimeout(r,250));}
  }
  for(const uid of ["parent1","parent2","child1","child2","unlinked","unverified"]){
    await auth.createUser({uid,email:uid+"@example.test",emailVerified:uid!=="unverified",password});
    await auth.setCustomUserClaims(uid,{smartSpendRole:uid.startsWith("child")?"student":"parent"});
  }
  for(const i of [1,2]){
    const childUid="child"+i,parentUid="parent"+i;
    await db.doc("roleLinks/"+parentUid).set({active:true,childUid,parentUid});
    await db.doc("users/"+childUid).set({uid:childUid,practiceRepayments:{r:{debit:"tx"+i,paise:2500,income:5000,received:Date.now()}},practicePendingCredits:{p:{amount:55000}}});
    await db.doc("spendingLimits/"+childUid).set({childId:childUid,limitAmount:1000,limitPeriod:"Daily"});
    await db.doc("transactions/tx"+i).set({childId:childUid,transactionDate:Date.now(),amount:100*i,transactionId:"tx"+i,category:"Food",description:"Private"});
  }
  await db.doc("roleLinks/unverified").set({active:true,childUid:"child1",parentUid:"unverified"});
  await login("parent1","incorrect",400);
  const p=await login("parent1"),q=await login("parent2"),s=await login("child1");
  assert.ok(p&&q&&s);
  const expected={period:"Daily",budgetPaise:100000,spentPaise:7500,incomePaise:5000,pendingPaise:55000,pendingCount:1};
  assert.deepEqual(await call(p),expected);
  assert.deepEqual(await call(q),{...expected,spentPaise:17500});
  console.log("PASS password sign-in, wrong password rejection, two family summaries");
  await call(null,401);
  for(const t of [s,await login("unlinked"),await login("unverified")])await call(t,403);
  await call(p,400,{action:"overview",childUid:"child2"});
  console.log("PASS missing session, student, unlinked, unverified and switched child denied");
  const base="http://127.0.0.1:18080/v1/projects/"+projectId+"/databases/(default)/documents/transactions/";
  const api=(token,id,options={})=>fetch(base+id,{...options,headers:{Authorization:"Bearer "+token,"Content-Type":"application/json"}});
  assert.equal((await api(p,"tx1")).status,403);
  assert.equal((await api(s,"tx2")).status,403);
  assert.equal((await api(s,"tx1")).status,200);
  async function expense(id){
    const r=await api(s,id,{method:"PATCH",body:JSON.stringify({fields:{childId:{stringValue:"child1"},transactionId:{stringValue:id},category:{stringValue:"Food"},amount:{integerValue:"50"},transactionDate:{integerValue:String(Date.now())}}})});
    assert.equal(r.status,200);
  }
  await expense("extra");
  assert.deepEqual(await call(p),{...expected,spentPaise:12500});
  assert.equal((await call(q)).spentPaise,17500);
  console.log("PASS raw read isolation and student update reflected in correct family");
  const link=db.doc("roleLinks/parent1");
  await link.update({active:false});await call(p,403);
  await link.update({active:true});await db.doc("transactions/extra").delete();
  assert.deepEqual(await call(p),expected);
  console.log("PASS access revoked and restored in existing session");
  if(!process.argv.includes("--serve")){
    // Replay the persisted states of a credit. This checks the summary, not Android SMS delivery.
    const profile=db.doc("users/child1"),received=Date.now();
    const pending={"practicePendingCredits.sample85":{amount:8500,received}};
    for(let attempt=0;attempt<2;attempt++){
      await profile.update(pending);
      assert.deepEqual(await call(p),{...expected,pendingPaise:63500,pendingCount:2});
    }
    const classified={"practiceRepayments.sample85":{paise:0,income:8500,received}};
    await profile.update(classified);
    for(let attempt=0;attempt<2;attempt++){
      await profile.update({...pending,...classified});
      assert.deepEqual(await call(p),{...expected,incomePaise:13500});
    }
    assert.deepEqual(await call(q),{...expected,spentPaise:17500});
    console.log("PASS repeated pending and classified 85 credit counted once, spending and other family unchanged");
  }
  if(process.argv.includes("--serve")){
    console.log("USB preview ready. parent1@example.test or parent2@example.test / "+password);
    console.log("Enter add, revoke, restore or quit.");
    let n=0;
    for await(const command of require("node:readline").createInterface({input:process.stdin})){
      if(command==="quit")break;
      if(command==="add")await expense("extra"+(++n));
      if(command==="revoke"||command==="restore")await link.update({active:command==="restore"});
      console.log("Refresh the parent preview.");
    }
  }
}
const child=spawn("java",["-jar",process.argv[2],"--host",host,"--port","18080","--project_id",projectId,
  "--rules",path.resolve(__dirname,"../firestore.rules")],{windowsHide:true,stdio:"inherit"});
process.on("exit",()=>child.kill());
process.once("SIGINT",()=>process.exit(130));
main().catch(e=>{console.error(e);process.exitCode=1}).finally(async()=>{
  for(const srv of servers){srv.close();srv.closeAllConnections();}
  child.kill();await db.terminate();await deleteApp(app);
});



