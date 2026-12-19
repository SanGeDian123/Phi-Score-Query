import {useEffect,useMemo,useState} from 'react';
import {usePSQ} from '../state';
import {Art,PageHeader} from '../components';
import {fmt} from '../core';
import {api} from '../api';
import {advice,type Step} from './plan';


function Reference({step}:{step:Step}){
 const [text,setText]=useState('');
 useEffect(()=>{
  const abort=new AbortController();
  const {id,level}=step.row;
  api('songs/achievement-rates?song_id='+encodeURIComponent(id)+'&difficulty='+level,undefined,'GET',abort.signal).then(d=>{
    const ap=d.rates?.find((v:any)=>v.grade==='AP');
    if(ap&&d.total)setText('全站 AP '+fmt(ap.rate*100,2)+'% · '+d.total+' 份');
  }).catch(()=>{});
  return ()=>abort.abort();
 },[step]);
 return text?<small>{text}</small>:null;
}
export function Advice({go}:{go:(p:string)=>void}){
 const {snapshot,songs,offline,loading,refreshScores}=usePSQ();
 const [excluded,exclude]=useState<string[]>([]);
 const [input,setInput]=useState(((Math.round((snapshot?.totalRks||0)*100)+1)/100).toFixed(2));
 const [target,setTarget]=useState(Number(input));
 const result=useMemo(()=>snapshot?advice(snapshot.records,songs,target,excluded):null,[snapshot,songs,target,excluded]);
 const valid=/^\d{1,2}(\.\d{1,2})?$/.test(input)&&Number(input)>0;
 const row=(s:Step)=><div key={s.row.id+s.row.level} className="beta-chart">
  <Art songId={s.row.id}/><div><button className="beta-song" onClick={()=>go('song/'+encodeURIComponent(s.row.id)+'?difficulty='+s.row.level)}>{s.row.name}</button><small>{s.row.level} {fmt(s.row.constant,1)}{s.row.acc?' · '+fmt(s.row.acc,4)+'%':''}</small>
  {!offline&&s.target===100&&<Reference step={s}/>}</div><div className="beta-target"><strong className="accent">{s.target===100?'AP':s.target.toFixed(4)+'%'}</strong><button className="text-button small" onClick={()=>exclude([...excluded,s.row.id+':'+s.row.level])}>换一张</button></div></div>;
 const complete=result&&snapshot.records.length&&Math.abs(result.current-snapshot.totalRks)<=.0001;
 return <section className="page readable beta-page"><PageHeader title="推分建议" onBack={()=>go('more')}/>
 <form className="card stack" onSubmit={e=>{e.preventDefault();if(valid)setTarget(Number(input))}}>
 <span>当前 RKS　<strong className="accent">{fmt(snapshot?.totalRks)}</strong></span>
 <label className="field">目标 RKS<input inputMode="decimal" value={input} onChange={e=>setInput(e.target.value)}/></label>
 <div className="beta-line">{[1,5,10].map(d=><button type="button" className="button outline" key={d} onClick={()=>setInput(((Math.round((snapshot?.totalRks||0)*100)+d)/100).toFixed(2))}>+{(d/100).toFixed(2)}</button>)}</div>
 <button className="button primary" disabled={!valid}>生成方案</button></form>
 {!!excluded.length&&<button className="text-button" onClick={()=>exclude([])}>恢复已换谱面</button>}
 {!complete||!result?<button className="button outline" disabled={loading} onClick={()=>refreshScores()}>同步成绩</button>:result.reached?<p>已达到目标 {target.toFixed(2)}</p>:<>
 <h2>目标 {target.toFixed(2)}</h2>
 {!result.plans.length&&<p>未找到四张熟谱以内的方案。试试更近的目标。</p>}
  {result.milestone&&<section className="card stack"><h3>阶段目标 · {fmt(result.milestone.after)} RKS</h3>{row(result.milestone)}</section>}
 {result.plans.slice(0,3).map((plan,i)=><section className="card stack" key={i}><div className="section-heading"><h3>{i?'备选':'推荐'} · {plan.length} 张熟谱</h3><strong>{fmt(plan.at(-1)!.after)} RKS</strong></div>{plan.map(row)}</section>)}
 {!!result.explore.length&&<section className="card stack"><h3>探新谱 · 任选一张</h3>{result.explore.map(row)}</section>}
 </>}</section>
}
