const fs=require('fs');
const csv=process.argv[2], S=process.argv[3];
const lab=new Map(JSON.parse(fs.readFileSync(S+'/merged-labels.json','utf8')));
const REV='claude-model-labeler-not-human', DATE='2026-11-20';
const t=fs.readFileSync(csv,'utf8');
if(t.includes('\r')) throw new Error('CR in csv');
const lines=t.split('\n'); const trailing=lines[lines.length-1]==='';
if(trailing) lines.pop();
let n=0;
const out=lines.map((l,i)=>{
  if(i===0) return l;
  if(!l.endsWith(',,,')) throw new Error('line '+i+' does not end with three empty cells');
  const id=l.split(',',1)[0];
  const v=lab.get(id); if(!v) throw new Error('no label for '+id);
  n++;
  return l.slice(0,-3)+','+v+','+REV+','+DATE;
});
fs.writeFileSync(csv,out.join('\n')+(trailing?'\n':''));
console.log('labeled rows',n);
