const fs=require('fs');
const parse=t=>{const rows=[];let row=[],f='',q=false;for(let i=0;i<t.length;i++){const c=t[i];if(q){if(c=='"'){if(t[i+1]=='"'){f+='"';i++;}else q=false;}else f+=c;}else if(c=='"')q=true;else if(c==','){row.push(f);f='';}else if(c=='\n'){row.push(f);rows.push(row);row=[];f='';}else f+=c;}return rows;};
const A=fs.readFileSync(process.argv[2],'utf8'), B=fs.readFileSync(process.argv[3],'utf8');
const la=A.split('\n'), lb=B.split('\n');
let prefixSame=0, bad=0;
for(let i=1;i<la.length-1;i++){ if(lb[i].startsWith(la[i].slice(0,-3))&&la[i].endsWith(',,,')) prefixSame++; else bad++; }
console.log('lines',la.length-1,lb.length-1,'header same',la[0]===lb[0],'rows whose first 24 columns are byte-identical',prefixSame,'not identical',bad);
const R=parse(B), h=R[0], idx=n=>h.indexOf(n);
const rows=R.slice(1).filter(r=>r.length>1);
console.log('parsed rows',rows.length,'cols',h.length,'all 27 cols',rows.every(r=>r.length===27));
const L=rows.map(r=>r[idx('human_label')]), W=rows.map(r=>r[idx('human_reviewer')]), D=rows.map(r=>r[idx('reviewed_on')]);
console.log('labels ok',L.every(x=>['same','different','unsure'].includes(x)),'reviewer set',[...new Set(W)],'date set',[...new Set(D)],'date format ok',D.every(d=>/^\d{4}-\d{2}-\d{2}$/.test(d)));
const m={};for(const r of rows){const k=r[idx('assistant_suggestion')]+' -> '+r[idx('human_label')];m[k]=(m[k]||0)+1;}
console.log('suggestion -> label'); for(const k of Object.keys(m).sort())console.log(' ',k,m[k]);
let both=0,ag=0,exact=0;for(const r of rows){const s=r[idx('assistant_suggestion')],l=r[idx('human_label')];if(s===l)exact++;if(s!=='unsure'&&l!=='unsure'){both++;if(s===l)ag++;}}
console.log('exact agreement',exact+'/'+rows.length,'; agreement when both decided',ag+'/'+both);
const byKind={};for(const r of rows){const k=r[idx('pair_kind')]+':'+r[idx('human_label')];byKind[k]=(byKind[k]||0)+1;}console.log(byKind);
