import fs from 'node:fs';
import assert from 'node:assert/strict';
process.chdir(import.meta.dirname);
const [header,...lines]=fs.readFileSync('results.csv','utf8').trim().split(/\r?\n/);
const keys=header.split(',');
const rows=lines.map(l=>Object.fromEntries(l.split(',').map((v,i)=>[keys[i],isNaN(+v)?v:+v])));
const metrics=keys.slice(7);
const out=[['grid','mode','budget','policy',...metrics].join(',')];
for(const grid of [0,1])for(const mode of ['NOW','ONE','TWO','MIXED','SILENT']){
 const all=rows.filter(x=>x.grid===grid&&x.mode===mode);
 for(const budget of [81920,122880,163840,'all']){
  const group=all.filter(x=>x.budget===budget);
  if(budget===163840&&group.length!==12)continue;
  assert.equal(group.length,12);
  for(const r of group){
   if(budget!=='all')assert.equal(r.prompts,budget);
   assert.equal(r.events,r.on_time+r.missed);
   assert.equal(r.error_sum,r.missed+r.unmatched);
   if(mode==='SILENT')assert.equal(r.on_time,group[0].on_time);
   if(mode==='NOW'&&r.policy==='EARLY'){
    const b=group.find(x=>x.policy==='THRESHOLD'&&x.seed===r.seed);
    for(const k of metrics)assert.equal(r[k],b[k]);
   }
  }
  for(const policy of ['THRESHOLD','DEADLINE','EARLY','EAGER']){
   const block=group.filter(x=>x.policy===policy);
   assert.equal(new Set(block.map(r=>r.seed)).size,3);
   const means=metrics.map(k=>(block.reduce((a,b)=>a+b[k],0)/3).toFixed(2));
   out.push([grid,mode,budget,policy,...means].join(','));
   if((budget===122880||budget===163840)&&!['SILENT','NOW'].includes(mode))
      console.log(grid,mode,budget,policy,Math.round(means[1]),Math.round(means[3]),Math.round(means[4]));
  }
 }
}
fs.writeFileSync('means.csv',out.join('\n')+'\n');
console.log(lines.length+' raw, '+(out.length-1)+' aggregate rows');
