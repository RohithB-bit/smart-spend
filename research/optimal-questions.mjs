// Exact offline benchmark for SequenceStudy.java, using an independent alert rule.
// Run with node research/optimal-questions.mjs. No network or account data.
import assert from 'node:assert/strict';
const values = [2,6,12,20];
const bit = i => 1 << i;
const band = sum => sum >= 100 ? 100 : sum >= 80 ? 80 : 0;
// Online comparator: optimal expected questions for this arrival alone.
// Stable tie-break by largest amount, then oldest. No lookahead.
function immediate(low,ids,v,p,sent) {
  const high=ids.reduce((s,i)=>s+v[i],low);
  if(Math.max(sent,band(low))===Math.max(sent,band(high))) return {cost:0};
  let best={cost:Infinity};
  for(const i of [...ids].sort((a,b)=>v[b]-v[a])){
    const rest=ids.filter(j=>j!==i);
    const cost=1+p[i]*immediate(low+v[i],rest,v,p,sent).cost+
      (1-p[i])*immediate(low,rest,v,p,sent).cost;
    if(cost<best.cost-1e-9) best={cost,i};
  }
  return best;
}
// Only already arrived candidates can be queried. Hidden labels are independent.
// The oracle can see future confirmed amounts, never future or unqueried labels.
// For a fixed amount vector, minimize expected questions for every timely, exact
// decision. Positive costs and persistent information allow early queries to
// be postponed until the first disputed decision without loss.
function solve(start, amounts, probabilities, policy, estimates=probabilities) {
  const memo = new Map();
  function cost(step, low, open, sent) {
    if (step===7 || sent===100) return 0;
    const key = (((step*256+low)*8+open)*3)+(sent===80?1:0);
    if (memo.has(key)) return memo.get(key);
    let high=low, choices=[];
    for(let i=0;i<3;i++) if(open & bit(i)){
      high+=amounts[i]; choices.push(i);
    }
    const action = n => band(n)>sent ? band(n) : 0;
    let result;
    if(action(low)===action(high)){
      const next=step+1, i=next>>1;
      result=next===7 ? 0 : cost(next,low+(next%2?0:amounts[i]),
        next%2 ? open|bit(i) : open,action(low)||sent);
    }else{
      if(policy==='largest') choices.sort((a,b)=>amounts[b]-amounts[a]);
      if(policy==='online') choices=[immediate(low,choices,amounts,estimates,sent).i];
      if(policy!=='oracle') choices=choices.slice(0,1);
      result=Math.min(...choices.map(i=>{
        const p=probabilities[i], rest=open^bit(i);
        return 1+p*cost(step,low+amounts[i],rest,sent)+(1-p)*cost(step,low,rest,sent);
      }));
    }
    memo.set(key,result);
    return result;
  }
  return cost(0,start+amounts[0],0,0);
}
const settings=[[.5,.5,.5],[.1,.1,.1],[.9,.9,.9],[.1,.5,.9],[.9,.5,.1]];
if(process.argv.includes('--stress')){
  // Cross every data-generating distribution with every ordering estimate.
  // The *true* probabilities only weight the two reply branches.
  console.log('actual,estimated,histories,largest_mean,online_mean,percent_fewer_than_largest');
  for(const actual of settings){
    let n=0, base=0;
    const totals=settings.map(()=>0);
    for(let s=0;s<80;s++) for(const a of values) for(const b of values)
      for(const c of values) for(const d of values){
        const v=[a,b,c,d];
        base+=solve(s,v,actual,'largest');
        settings.forEach((estimated,j)=>totals[j]+=solve(s,v,actual,'online',estimated));
        n++;
      }
    assert.equal(n,20480);
    for(const [i,estimated] of settings.entries()){
      assert(totals[i]>=0 && totals[i]<=3*n);
      console.log([actual.join('/'),estimated.join('/'),n,(base/n).toFixed(8),
        (totals[i]/n).toFixed(8),(100*(1-totals[i]/base)).toFixed(4)].join(','));
    }
  }
} else {
console.log('p1,p2,p3,amount_histories,fifo_mean,largest_mean,oracle_mean,online_mean,largest_suboptimal_histories,online_suboptimal_histories');
for(const priors of settings){
  let n=0, worse=0, onlineWorse=0;
  const total=[0,0,0,0];
  for(let s=0;s<80;s++) for(const a of values) for(const b of values)
    for(const c of values) for(const d of values){
      const row=['fifo','largest','oracle','online'].map(p=>solve(s,[a,b,c,d],priors,p));
      assert(row[2]<=Math.min(row[0],row[1],row[3])+1e-9);
      if(row[3]-row[2]>1e-9) onlineWorse++;
      if(row[1]-row[2]>1e-9) worse++;
      row.forEach((v,i)=>total[i]+=v); n++;
    }
  assert.equal(n,20480);
  if(priors.every(p=>p===.5)){
    assert.equal(total[0]*8,276388);assert.equal(total[1]*8,234336);
  }
  console.log([...priors,n,...total.map(v=>(v/n).toFixed(8)),worse,onlineWorse].join(','));
}
}
