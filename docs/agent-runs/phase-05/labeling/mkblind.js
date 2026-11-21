const fs=require('fs');
const src=process.argv[2], out=process.argv[3];
const t=fs.readFileSync(src,'utf8');
// RFC4180 parse
const rows=[];let row=[],f='',q=false;
for(let i=0;i<t.length;i++){const c=t[i];
 if(q){ if(c=='"'){ if(t[i+1]=='"'){f+='"';i++;} else q=false;} else f+=c; }
 else if(c=='"') q=true; else if(c==','){row.push(f);f='';}
 else if(c=='\n'){row.push(f);rows.push(row);row=[];f='';}
 else if(c=='\r'){} else f+=c;}
if(f.length||row.length){row.push(f);rows.push(row);}
const h=rows[0];const drop=new Set(['assistant_suggestion','assistant_rationale','human_label','human_reviewer','reviewed_on']);
const keep=h.map((x,i)=>drop.has(x)?-1:i).filter(i=>i>=0);
const blocks=rows.slice(1).map(r=>keep.map(i=>h[i]+': '+(r[i]||'')).join('\n'));
fs.writeFileSync(out,blocks.join('\n\n=====\n\n')+'\n');
console.log('rows',rows.length-1,'cols',h.length,'kept',keep.length);
