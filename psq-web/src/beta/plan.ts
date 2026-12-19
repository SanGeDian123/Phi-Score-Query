import {chartRks,difficulties,type Song,type Score} from '../core';
export type Chart={id:string;name:string;level:string;constant:number;version?:string;drawOnly?:boolean};
export function catalog(songs:Song[]):Chart[]{
 return songs.flatMap(s=>difficulties.flatMap(level=>{
  const constant=s.chartConstants[level.toLowerCase() as Lowercase<typeof level>];
  return constant && constant>0?[{id:s.id,name:s.name,level,constant,version:s.release?.addedCharts?.[level]||s.release?.version}]:[];
 }));
}
type Row=Chart & {acc:number;ap:boolean;rks:number};
export type Step={row:Row;target:number;after:number;cost:number};
const desc=(a:Row,b:Row)=>b.rks-a.rks;
function total(rows:Row[]){
 const sum=(a:Row[])=>a.reduce((s,x)=>s+x.rks,0);
 return (sum(rows.slice(0,27))+sum(rows.filter(r=>r.ap).slice(0,3)))/30;
}
const improve=(r:Row,acc:number)=>({...r,acc,ap:acc===100,rks:chartRks(Math.fround(r.constant),Math.fround(acc))});
export function advice(records:Score[],songs:Song[],goal:number,excluded:string[]=[]){
 const scores=new Map(records.filter(s=>s.score>0).map(s=>[s.songId+':'+s.difficulty,s]));
 const rows:Row[]=catalog(songs).map(c=>{
  const s=scores.get(c.id+':'+c.level),acc=s?.accuracy||0;
  return {...c,acc,ap:acc===100,rks:chartRks(Math.fround(c.constant),Math.fround(acc))};
 }).sort(desc);
 const current=total(rows),line=goal-.005;
 const active=rows.filter(r=>r.acc>0);
 // At most four changed charts can displace the previous cutoff.
 const shortlist=(base:Row[])=>Array.from(new Set([...base.slice(0,31),...base.filter(r=>r.ap).slice(0,7)]));
 function candidates(base:Row[],pool:Row[],target:number){
  const top=shortlist(base),before=total(top);
  return pool.flatMap(row=>{
   if(excluded.includes(row.id+":"+row.level)||row.ap||row.constant<Math.min(top[26]?.rks??0,top.filter(r=>r.ap)[2]?.rks??0))return [];
   const rest=top.filter(r=>r!==row);
   const test=(v:number)=>total([...rest,improve(row,v)].sort(desc));
   if(test(100)+1e-10<target)return [];
   let lo=Math.floor(row.acc*10000)+1,hi=1000000;
   while(lo<hi){const mid=Math.floor((lo+hi)/2);if(test(mid/10000)>=target)hi=mid;else lo=mid+1}
   const acc=hi/10000,after=test(acc);
   if(after<=before||after+1e-10<target)return [];
   const cost=(acc-row.acc)/Math.max(.25,100-row.acc)+(acc===100 ? .35 : 0)+Math.max(0,acc-99)*.12;
   return [{row,target:acc,after,cost}];
  }).sort((a,b)=>a.cost-b.cost||a.target-b.target||a.row.constant-b.row.constant);
 }
 const plans:Step[][]=[];
 if(current<line&&active.length){
  const singles=candidates(active,active,line);
  plans.push(...singles.slice(0,2).map(s=>[s]));
  for(let count=2;count<=4;count++){
   let base=active;const steps:Step[]=[];
   for(let i=0;i<count && total(base)<line;i++){
    const now=total(base),aim=i===count-1?line:now+(line-now)/(count-i);
    const [next]=candidates(base,active.filter(r=>!steps.some(s=>s.row===r)),aim);
    if(!next)break;
    steps.push(next);base=[...base.filter(r=>r!==next.row),improve(next.row,next.target)].sort(desc);
   }
   if(steps.length>1&&total(base)>=line)plans.push(steps);
  }
 }
 const burden=(p:Step[])=>Math.max(...p.map(s=>s.cost))+.15*p.reduce((n,s)=>n+s.cost,0);
 plans.sort((a,b)=>burden(a)-burden(b));
 const explore=current<line?candidates(active,rows.filter(r=>!scores.has(r.id+':'+r.level)),line).slice(0,4):[];
 const milestone=!plans.length&&current<line?candidates(active,active,current+.005)[0]:undefined;
 return {current,plans,explore,milestone,reached:current>=line};
}
