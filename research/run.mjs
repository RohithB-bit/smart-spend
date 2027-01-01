// Local replay only. No Android, network, Firebase, SMS permissions or user data.
import {readFileSync, writeFileSync, mkdtempSync, rmSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {fileURLToPath} from 'node:url';
const here = fileURLToPath(new URL('.', import.meta.url));
const root = join(here, '../app/src/main/java/com/example/smartspend');
const src = readFileSync(join(root,'notifications/UpiSmsReceiver.java'),'utf8');
function section(a,b) {
  const i=src.indexOf(a), j=src.indexOf(b,i+1);
  if(i<0 || j<0) throw Error('Review parser adapter after source change: '+a);
  return src.slice(i,j);
}
// Extract the actual amount pattern, filters and amount method. Model each
// accepted SMS as a fresh write, as in FirebaseHelper.saveTransaction.
const filters=section('String lower = smsText.', '// 4. Verify')
  .replace(/Log\.d\([^\n]+/g,'').replaceAll('return;', 'return 0;');
const java = 'import java.util.*; import java.util.regex.*; class Current {\n'
  +section('private static final Pattern AMOUNT_PATTERN','@Override')
  +'double parse(String smsText) {\n'+filters+'return amount; }\n'
  +section('private double extractAmount','private String detectCategory')+'}';
const dir=mkdtempSync(join(tmpdir(),'smartspend-'));
const run=(tool,args)=>execFileSync(process.env.JAVA_HOME ? join(process.env.JAVA_HOME,'bin',tool) : tool,
  args,{stdio:'inherit'});
try {
  const bridge=join(dir,'Current.java');
  writeFileSync(bridge,java);
  const evidence=process.argv.includes('--evidence');
  const extra=evidence?['DebitEvidence.java','EvidenceReplay.java'].map(f=>join(here,f)):[];
  run('javac',['-encoding','UTF-8','-d',dir,bridge,join(root,'firebase/BudgetThreshold.java'),join(here,'Replay.java'),...extra]);
  run('java',['-cp',dir,evidence?'EvidenceReplay':'Replay',join(here,'cases.tsv')]);
} finally { rmSync(dir,{recursive:true,force:true}); }
