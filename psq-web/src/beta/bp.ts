import type {Chart} from './plan';
export type Scope={levels:string[];minConstant:number;maxConstant:number;minVersion?:string;maxVersion?:string;songIds?:string[]};
export type Rules=Scope & {players:number;bans:number;picks:number;pickFirst:boolean;confirm:boolean;sample?:number;randomCount:number;randomLevels:string[];randomScope?:Scope};
export type Room={rules:Rules;code:string;playerNames:string[];members:number;charts:Chart[];revision:number;seat:number;phase:string;confirmed:number[];moves:{kind:string;seat:number;slot:number}[];starts?:number;ends?:number;hostRole?:string};
const compare=(a:string,b:string)=>a.localeCompare(b,'en',{numeric:true});
export function accepts(s:Scope,c:Chart){
 return (!s.songIds||s.songIds.includes(c.id))&&s.levels.includes(c.level)&&c.constant>=s.minConstant&&c.constant<=s.maxConstant&&
 (!s.minVersion||!!c.version&&compare(c.version,s.minVersion)>=0)&&(!s.maxVersion||!!c.version&&compare(c.version,s.maxVersion)<=0);
}
const draw=(r:Rules,c:Chart)=>r.randomScope?accepts(r.randomScope,c):r.randomLevels.includes(c.level);
function shuffle<T>(items:T[]){
 for(let i=items.length-1;i>0;i--){const j=Math.floor(Math.random()*(i+1));[items[i],items[j]]=[items[j],items[i]]}
 return items;
}
export function start(r:Rules,all:Chart[],names:string[]):Room{
 const bp=shuffle(all.filter(c=>accepts(r,c))),count=r.sample??bp.length,needed=r.players*(r.bans+r.picks);
 if(!needed||count<needed||count>bp.length||(!r.randomScope&&count<needed+r.randomCount))throw Error('请检查禁选数量和候选池大小');
 const extra=r.randomScope?all.filter(c=>!accepts(r,c)&&draw(r,c)):[];
 const eligible=bp.filter(c=>draw(r,c));
 if(bp.length+extra.length<needed+r.randomCount||eligible.length+extra.length<r.randomCount)throw Error('抽曲池可用谱面不足');
 const reserve=r.randomScope?bp.filter(c=>!draw(r,c)).slice(0,Math.max(0,needed+r.randomCount-eligible.length-extra.length)):eligible.slice(0,r.randomCount);
 const chosen=new Set(reserve);
 for(const c of bp)if(chosen.size<count)chosen.add(c);
 const charts=[...chosen];
 if(r.randomScope)charts.push(...[...extra,...eligible].filter(c=>!chosen.has(c)).map(c=>({...c,drawOnly:true})));
 charts.sort((a,b)=>a.name.localeCompare(b.name)||a.constant-b.constant);
 return {code:'',charts,rules:r,playerNames:names,members:r.players,seat:1,phase:r.pickFirst&&r.picks||!r.bans?'pick':'ban',moves:[],confirmed:[],revision:0};
}
export function canAct(room:Room,seat:number){
 if(seat<1||seat>room.members)return false;
 const {phase,rules}=room;
 if(phase==='confirm')return !room.confirmed.includes(seat);
 return (phase==='pick'||phase==='ban')&&room.moves.filter(m=>m.kind===phase&&m.seat===seat).length<(phase==='pick'?rules.picks:rules.bans);
}
export function available(room:Room){
 const used=new Set(room.moves.map(m=>m.slot)),rest=room.charts.map((_,i)=>i).filter(i=>!used.has(i));
 const reserved=rest.filter(i=>draw(room.rules,room.charts[i])).length<=room.rules.randomCount;
 return rest.filter(i=>!room.charts[i].drawOnly&&!(reserved&&draw(room.rules,room.charts[i])));
}
export function move(room:Room,seat:number,slot?:number):Room{
 if(room.code||!canAct(room,seat))throw Error('当前选手无法操作');
 const {phase,rules:r}=room,next={...room,revision:room.revision+1};
 if(phase==='confirm'){
  next.confirmed=[...room.confirmed,seat];
  if(next.confirmed.length===r.players)next.phase='done';
  return next;
 }
 if(slot==null||!available(room).includes(slot))throw Error('谱面不可用');
 next.moves=[...room.moves,{seat,slot,kind:phase}];
 if(next.moves.filter(m=>m.kind===phase).length===r.players*(phase==='ban'?r.bans:r.picks)){
  if(next.moves.length<r.players*(r.bans+r.picks))next.phase=phase==='ban'?'pick':'ban';
  else{
   const rest=room.charts.map((_,i)=>i).filter(i=>!next.moves.some(m=>m.slot===i)&&draw(r,room.charts[i]));
   for(const i of shuffle(rest).slice(0,r.randomCount))next.moves.push({seat:0,slot:i,kind:'random'});
   next.phase=r.confirm?'confirm':'done';
  }
 }
 return next;
}
