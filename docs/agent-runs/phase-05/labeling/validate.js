const fs=require('fs');
const ids=p=>fs.readFileSync(p,'utf8').split('\n\n=====\n\n').map(b=>(b.match(/^pair_id: (\S+)/m)||[])[1]);
let all=[];const lab=new Map();let bad=0;
for(const k of [1,2,3]){
  const inp=ids('part'+k+'.txt');
  const L=fs.readFileSync('labels-part'+k+'.tsv','utf8').split('\n').filter(x=>x.length);
  const got=L.map(l=>l.split('\t'));
  if(got.length!==inp.length){console.log('part',k,'count mismatch',got.length,inp.length);bad++;}
  got.forEach((g,i)=>{ if(g[0]!==inp[i]){console.log('part',k,'id mismatch at',i,g[0],inp[i]);bad++;} if(!['same','different','unsure'].includes(g[1])){console.log('bad label',g[0],g[1]);bad++;} if(g.length<3||/[,"]/.test(g[1])){} lab.set(g[0],g[1]);});
  all.push(...inp);
}
console.log('unique ids',new Set(all).size,'labels',lab.size,'problems',bad);
const c={};for(const v of lab.values())c[v]=(c[v]||0)+1;console.log(c);
// check40 agreement
const ck=fs.readFileSync('labels-check40.tsv','utf8').split('\n').filter(x=>x.length).map(l=>l.split('\t'));
let agree=0,exact=0,strictBoth=0,strictAgree=0;const dis=[];
for(const [id,l] of ck){const m=lab.get(id);if(m===l)agree++;else dis.push(id+' main='+m+' check='+l);
 if(m!=='unsure'&&l!=='unsure'){strictBoth++;if(m===l)strictAgree++;}}
console.log('check40 n',ck.length,'agree',agree,'agree on same/different when both decided',strictAgree+'/'+strictBoth);
console.log(dis.join('\n'));
fs.writeFileSync('merged-labels.json',JSON.stringify([...lab]));
