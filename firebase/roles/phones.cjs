"use strict";
const {execFileSync,spawnSync}=require("node:child_process");
const {createInterface}=require("node:readline/promises");
const adb=(...args)=>execFileSync("adb",args,{encoding:"utf8"}).trim();
const undo=[];
function cleanup(){
  while(undo.length){try{undo.pop()();}catch{}}
}
async function run(){
  for(const port of [19099,15001,18080]){
    const active=await fetch("http://127.0.0.1:"+port+"/",{redirect:"manual"}).then(()=>true,()=>false);
    if(active)throw Error("Type quit in the previous test window before starting a new session.");
  }
  const devices=adb("devices","-l").split(/\r?\n/).filter(x=>/^\S+\s+device\s/.test(x));
  if(devices.length<1||devices.length>2)throw Error("Connect one or two authorized USB test phones.");
  let student=0;
  if(devices.length===2){
    devices.forEach((d,i)=>console.log(i+1,d.match(/model:\S+/)?.[0],d.split(/\s/)[0].slice(-4)));
    const rl=createInterface({input:process.stdin,output:process.stdout});
    const answer=await rl.question("Which phone is the student (1 or 2)? The other gets the parent app. ");
    rl.close();
    if(!["1","2"].includes(answer))throw Error("Cancelled");
    student=Number(answer)-1;
  }
  const connect=(i,ports,file)=>{
    const cmd=(...args)=>adb("-s",devices[i].split(/\s/)[0],...args);
    for(const port of ports){
      const tcp="tcp:"+port;
      const exists=cmd("reverse","--list").split(/\r?\n/).some(line=>line.endsWith(" "+tcp+" "+tcp));
      if(!exists)cmd("reverse","--no-rebind",tcp,tcp);
      undo.push(()=>cmd("reverse","--remove",tcp));
    }
    console.log(cmd("install","-r",file));
  };
  connect(student,[19099,18080],"app/buildPrivacy/outputs/apk/debug/app-debug.apk");
  connect(devices.length-1-student,devices.length===1?[15001]:[19099,15001],"research/parent/build/SmartSpendParent-USB.apk");
  const r=spawnSync(process.execPath,["firebase/roles/session.cjs",".gradle/firestore-emulator-1.19.8.jar","--serve"],{stdio:"inherit"});
  if(r.status!==0)throw Error("Session ended unexpectedly");
}
process.on("exit",cleanup);
run().catch(e=>{console.error(e.message);process.exitCode=1;}).finally(cleanup);

