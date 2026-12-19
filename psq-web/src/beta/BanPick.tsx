import {useMemo,useEffect,useState,useRef} from 'react';
import {api} from '../api';
import {Art,Modal,PageHeader} from '../components';
import {difficulties,type Song} from '../core';
import {usePSQ} from '../state';
import {localRead,localWrite} from '../storage';
import {catalog,type Chart} from './plan';
import {available,canAct,move,start,accepts,type Room,type Rules,type Scope} from './bp';
const defaults:Scope={levels:difficulties,minConstant:0,maxConstant:18};
const phaseNames:Record<string,string>={waiting:'等待开始',ban:'禁用',pick:'选取',confirm:'确认结果',done:'已完成',expired:'已过期',random:'随机抽曲'};
const localTime=(t:number)=>new Date(t-new Date(t).getTimezoneOffset()*60000).toISOString().slice(0,16);
function Range({value:v,set,songs,all,title}:{value:Scope;set:(v:Scope)=>void;songs:Song[];all:Chart[];title:string}){
 const [query,search]=useState('');
 const versions=[...new Set(all.map(c=>c.version).filter(Boolean) as string[])].sort((a,b)=>a.localeCompare(b,'en',{numeric:true}));
 const ids=v.songIds||[];
 return <details className="card"><summary>{title} · {all.filter(c=>accepts(v,c)).length} 张</summary>
 <div className="stack"><div className="beta-line">{difficulties.map(d=><label key={d}><input type="checkbox" checked={v.levels.includes(d)} onChange={e=>set({...v,levels:e.target.checked?[...v.levels,d]:v.levels.filter(x=>x!==d)})}/>{d}</label>)}</div>
 <div className="bp-fields">{(['minConstant','maxConstant'] as const).map((key,i)=><label className="field" key={key}>{i?'最高定数':'最低定数'}<input type="number" step=".1" required min="0" max="100" value={v[key]} onChange={e=>set({...v,[key]:+e.target.value})}/></label>)}
 {(['minVersion','maxVersion'] as const).map((key,i)=><label className="field" key={key}>{i?'结束版本':'起始版本'}<select value={v[key]||''} onChange={e=>set({...v,[key]:e.target.value||undefined})}><option value="">不限</option>{versions.map(s=><option key={s}>{s}</option>)}</select></label>)}</div>
 <label className="field">指定曲目 · {ids.length||'不限'}<input type="search" placeholder="搜索曲名" value={query} onChange={e=>search(e.target.value)}/></label>
 {songs.filter(s=>query?s.name.toLowerCase().includes(query.toLowerCase()):ids.includes(s.id)).slice(0,60).map(s=><label key={s.id}><input type="checkbox" checked={ids.includes(s.id)} onChange={e=>{const list=e.target.checked?[...ids,s.id]:ids.filter(x=>x!==s.id);set({...v,songIds:list.length?list:undefined})}}/> {s.name}</label>)}
 {!!ids.length&&<button type="button" className="text-button" onClick={()=>set({...v,songIds:undefined})}>清除曲目限制</button>}</div></details>
}
export function BanPick({go}:{go:(p:string)=>void}){
 const {songs,account,notify}=usePSQ();
 const key='bp:'+account;
 const all=useMemo(()=>catalog(songs),[songs]);
 const [room,show]=useState<Room|null>(null),[mode,change]=useState('本地'),[busy,lock]=useState(false),[error,fail]=useState('');
 const [rules,set]=useState<Rules>({...defaults,players:2,bans:2,picks:1,pickFirst:false,confirm:true,randomCount:0,randomLevels:difficulties});
 const [names,rename]=useState<string[]>(Array(8).fill('')),[nickname,nick]=useState(''),[password,pass]=useState(''),[code,enter]=useState(''),[play,participate]=useState(true);
 const [from,begin]=useState(()=>localTime(Date.now())),[to,end]=useState(()=>localTime(Date.now()+3600000));
 const [seat,switchSeat]=useState(1),[query,search]=useState(''),[choice,choose]=useState<number|null>(null),[replace,ask]=useState(false);
 const [level,filter]=useState(''),[limit,more]=useState(36);
 const [saved,save]=useState(()=>localRead<Room|null>(key,null));
 const [previous,remember]=useState(()=>localRead<string>('bp:online:'+account,''));
 const requestId=useRef(crypto.randomUUID());
 const online=room?.code;
 const player=online?room!.seat:seat;
 const update=(next:Room)=>{
  if(next.code){remember(next.code);localWrite('bp:online:'+account,next.code)}
  else{save(next);localWrite(key,next)}
  show(next);choose(null);search('');more(36);fail('');
 };
 async function send(path:string,data?:unknown){
  if(busy)return;
  lock(true);fail('');
  try{
    const next=await api<Room>('bp/rooms'+path,data,undefined,AbortSignal.timeout(12000));
    if(!next.charts&&!room?.charts)throw Error('未读取到房间曲池');
    update({...next,charts:next.charts||room!.charts});
    requestId.current=crypto.randomUUID();pass('');
  }catch(e){fail((e as Error).message)}finally{lock(false)}
 }
 useEffect(()=>{
  if(!online||busy||room?.phase==='done'||room?.phase==='expired')return;
  let stopped=false,pending=false;
  const timer=setInterval(async()=>{
   if(document.hidden||pending)return;
   pending=true;
   try{
    const next=await api<Room>('bp/rooms/'+online,undefined,'GET',AbortSignal.timeout(9000));
    if(!stopped){if(next.phase!==room?.phase)choose(null);show(old=>old&&next.revision>=old.revision?{...next,charts:next.charts||old.charts}:old);fail(s=>s==='同步中断，正在重试'?'':s)}
   }catch{if(!stopped)fail('同步中断，正在重试')}finally{pending=false}
  },2500);
  return ()=>{stopped=true;clearInterval(timer)};
 },[online,busy,room?.phase]);
 function submit(){
  try{
   if(mode==='加入'){if(!/^\d{6}$/.test(code))throw Error('请输入六位房间号');return send('/'+code+'/join',{password,nickname})}
   const local=start(rules,all,names.slice(0,rules.players));
   if(mode==='本地'){
    if(saved&&saved.phase!=='done'&&!replace){ask(true);return}
    ask(false);switchSeat(1);update(local);return;
   }
   const starts=Date.parse(from),ends=Date.parse(to);
   if(!(ends>starts&&ends>Date.now()))throw Error('请检查房间起止时间');
   return send('',{rules,starts,ends,password,hostNickname:play?nickname:undefined,requestId:requestId.current});
  }catch(e){fail((e as Error).message)}
 }
 function act(slot?:number){
  if(!room)return;
  if(online)return send('/'+online+'/action',{revision:room.revision,kind:room.phase,slot});
  try{
   const next=move(room,seat,slot);update(next);
   if(!canAct(next,seat))switchSeat(names.map((_,i)=>i+1).find(i=>canAct(next,i))||1);
  }catch(e){fail((e as Error).message)}
 }
 const message=error&&<p className="error-message" role="alert">{error}</p>;
 if(!room)return <section className="page readable beta-page"><PageHeader title="Ban & Pick" onBack={()=>go('more')}/>
 <div className="beta-line">{saved&&<button className="button outline" onClick={()=>update(saved)}>上次本地对局</button>}{previous&&<button className="button outline" disabled={busy} onClick={()=>send('/'+previous+'?full=true')}>返回房间 {previous}</button>}</div>
 <div className="beta-line">{['本地','建房','加入'].map(m=><button disabled={busy} key={m} className={'button '+(mode===m?'primary':'outline')} onClick={()=>{change(m);fail('')}}>{m}</button>)}</div>
 <form className="stack" onChange={()=>requestId.current=crypto.randomUUID()} onSubmit={e=>{e.preventDefault();submit()}}>
 {mode==='加入'?<label className="field">房间号<input value={code} required inputMode="numeric" maxLength={6} onChange={e=>enter(e.target.value)}/></label>:<>
 <div className="card stack"><div className="bp-fields">{([['players','选手人数'],['bans','每人禁用'],['picks','每人选取'],['randomCount','随机抽曲'],['sample','候选池大小']] as const).map(([k,t])=><label className="field" key={k}>{t}<input type="number" required={k!=='sample'} min={k==='players'?2:k==='sample'?1:0} max={k==='players'?8:k==='sample'?all.length:32} placeholder="全部" value={rules[k]??''} onChange={e=>set({...rules,[k]:!e.target.value&&k==='sample'?undefined:+e.target.value,...(k==='randomCount'&&!+e.target.value?{randomScope:undefined}:{})})}/></label>)}</div>
 <div className="beta-line"><label><input type="checkbox" checked={rules.pickFirst} onChange={e=>set({...rules,pickFirst:e.target.checked})}/>先选后禁</label><label><input type="checkbox" checked={rules.confirm} onChange={e=>set({...rules,confirm:e.target.checked})}/>全员确认结果</label></div></div>
 <Range title="禁选范围" value={rules} set={v=>set({...rules,...v,randomLevels:v.levels})} songs={songs} all={all}/>
 {rules.randomCount>0&&<><label><input type="checkbox" checked={!!rules.randomScope} onChange={e=>set({...rules,randomScope:e.target.checked?defaults:undefined})}/> 独立抽曲范围</label>
 {rules.randomScope&&<Range title="抽曲范围" value={rules.randomScope} set={v=>set({...rules,randomScope:v})} songs={songs} all={all}/>}</>}
 {mode==='本地'?<div className="card bp-fields">{names.slice(0,rules.players).map((name,i)=><label className="field" key={i}>选手 {i+1}<input maxLength={24} placeholder="昵称（可选）" value={name} onChange={e=>rename(names.map((n,j)=>i===j?e.target.value:n))}/></label>)}</div>:<div className="card stack">
 <label><input type="checkbox" checked={play} onChange={e=>participate(e.target.checked)}/>房主参赛</label>
 <label className="field">开始时间<input type="datetime-local" required value={from} onChange={e=>begin(e.target.value)}/></label><label className="field">结束时间<input type="datetime-local" required value={to} onChange={e=>end(e.target.value)}/></label></div>}</>}
 {mode!=='本地'&&<div className="card stack">{(mode==='加入'||play)&&<label className="field">昵称<input maxLength={24} value={nickname} onChange={e=>nick(e.target.value)}/></label>}<label className="field">房间密码（可选）<input type="password" autoComplete="off" maxLength={32} value={password} onChange={e=>pass(e.target.value)}/></label></div>}
 {message}<button className="button primary" disabled={busy}>{mode==='本地'?'开始对局':mode==='建房'?'创建房间':'加入房间'}</button></form>
 {replace&&<Modal title="覆盖本地对局？" onClose={()=>ask(false)}><p>开始新对局后，未完成的本地记录将被替换。</p><button className="button primary" onClick={submit}>覆盖并开始</button></Modal>}</section>;
 const name=(s:number)=>room.playerNames[s-1]||'选手 '+s;
 const open=canAct(room,player);
 const slots=available(room).filter(i=>(!level||room.charts[i].level===level)&&room.charts[i].name.toLowerCase().includes(query.toLowerCase()));
 const chart=(c:Chart)=><><Art songId={c.id}/><div><strong>{c.name}</strong><small>{c.level} · {c.constant.toFixed(1)}</small></div></>;
 return <section className="page beta-page"><PageHeader title={'Ban & Pick · '+phaseNames[room.phase]} onBack={()=>{if(!busy){show(null);fail('');choose(null);filter('')}}}/>
 {online&&<div className="card stack"><button className="text-button" onClick={()=>navigator.clipboard.writeText(online).then(()=>notify('房间号已复制')).catch(()=>notify(online))}>房间号 {online} · 复制</button><span>{player?name(player):'观赛席'} · {room.members}/{room.rules.players} 人</span><small>{new Date(room.starts!).toLocaleString()} — {new Date(room.ends!).toLocaleString()}</small></div>}
 <div className="beta-line">{room.playerNames.map((_,i)=><button key={i} disabled={!!online||busy} className={'button '+(player===i+1?'primary':'outline')} onClick={()=>switchSeat(i+1)}>{name(i+1)} {room.confirmed.includes(i+1)?'✓':''}</button>)}</div>
 {message}
 {!!room.moves.length&&<div className="card stack">{room.moves.map(m=><div key={m.slot} className={'beta-chart bp-'+m.kind}>{chart(room.charts[m.slot])}<b>{m.seat?name(m.seat):''} {phaseNames[m.kind]}</b></div>)}</div>}
 {room.phase==='confirm'&&open&&<button className="button primary" disabled={busy} onClick={()=>act()}>确认结果</button>}
 {['ban','pick'].includes(room.phase)&&<><div className="beta-line"><strong>{open?name(player)+' · '+phaseNames[room.phase]:'等待其他选手'}</strong><span>剩余 {slots.length} 张</span></div>
 <div className="bp-fields"><input aria-label="搜索曲目" placeholder="搜索曲目" value={query} onChange={e=>search(e.target.value)}/><select aria-label="难度" value={level} onChange={e=>filter(e.target.value)}><option value="">全部难度</option>{difficulties.map(d=><option key={d}>{d}</option>)}</select></div>
 <div className="bp-grid">{slots.slice(0,limit).map(i=><button className="card beta-chart" key={i} disabled={!open||busy} onClick={()=>choose(i)}>{chart(room.charts[i])}</button>)}</div>
 {slots.length>limit&&<button className="button outline" onClick={()=>more(limit+60)}>加载更多</button>}</>}
 {choice!==null&&<Modal title={'确认'+phaseNames[room.phase]+'？'} onClose={()=>choose(null)} dismissDisabled={busy}><div className="stack"><div className="beta-chart">{chart(room.charts[choice])}</div>{message}<button className="button primary" disabled={busy||!open||!slots.includes(choice)} onClick={()=>act(choice)}>确认{phaseNames[room.phase]}</button></div></Modal>}
 </section>
}
