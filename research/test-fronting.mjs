// Run node research/test-fronting.mjs. All values are synthetic.
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';
const html=readFileSync(new URL('./Fronting.html',import.meta.url),'utf8');
const scripts=[...html.matchAll(/<script[^>]*>([\s\S]*?)<\/script>/g)].map(x=>x[1]);
const el=()=>({set value(x){this.text=String(x)},get value(){return this.text},setAttribute(){},click(){this.onclick()},append(child){this.child=child}});
const fields=Array.from({length:5},el), buttons=Array.from({length:4},el), out=el(), tray=el();
const ctx=vm.createContext({document:{querySelectorAll:t=>t==='input'?fields:buttons,getElementById:id=>id==='out'?out:tray,createElement:el}});
scripts.forEach(code=>vm.runInContext(code,ctx));
assert.match(out.innerHTML,/Collect ₹400 first/);
tray.child.click();assert.match(out.innerHTML,/Reserve covered/);
buttons[1].click();assert.match(out.innerHTML,/Reserve covered/);
buttons[2].click();assert.match(out.innerHTML,/Reconsider your share/);
buttons[3].click();assert.match(out.innerHTML,/Collect ₹250 first/);
const {plan}=ctx;
for(const s of [[],[-1],[NaN],[0],Array(13).fill(20)])assert.equal(plan(2,1,1,s,0),null);
assert.equal(plan(2,1,1,[5],6),null);
let n=0,ok=0,collect=0,impossible=0;
for(let cash=0;cash<=20;cash++)for(let reserve=0;reserve<=cash;reserve++)
for(let own=1;own<=6;own++)for(let peers=1;peers<=8;peers++)for(let paid=0;paid<=peers;paid++){
 const m=plan(cash,reserve,own,[peers],paid);
 // Independently enumerate every possible additional contribution.
 let min=null;
 for(let k=0;k<=peers-paid;k++)if(cash+paid+k-own-peers>=reserve){min=k;break}
 assert.equal(m.short>0?null:m.gap,min);
 if(min===null)impossible++;else if(min===0)ok++;else collect++;
 n++;
}
console.log({n,ok,collect,impossible});
