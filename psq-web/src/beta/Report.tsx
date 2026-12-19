import {useMemo,useState} from 'react';
import {api} from '../api';
import {challengeLabel,fmt} from '../core';
import {Modal} from '../components';

const clean=(s:string)=>String(s??'').replace(/[\p{Cc}\p{Zl}\p{Zp}\u202a-\u202e\u2066-\u2069]/gu,' ').trim().slice(0,128);
const reasons=['RKS 异常增长','课题模式成绩异常','其他异常'];
export function Report({entry,close}:{entry:any;close:()=>void}){
 const [reason,setReason]=useState(''),[note,setNote]=useState(''),[busy,setBusy]=useState(false),[sent,setSent]=useState(false),[error,setError]=useState('');
 const id=useMemo(()=>crypto.randomUUID(),[reason,note.trim()]);
 const name=clean(entry.nickname)||clean(entry.alias)||'Phigros Player';
 async function submit(){
   const body=['公开标识：'+clean(entry.user),'玩家：'+name,'排名：#'+entry.rank+' · RKS '+fmt(entry.score),'成绩更新时间：'+(clean(entry.updatedAt)||'未知'),
    reason===reasons[1]?'课题模式：'+(entry.challengeModeRank?challengeLabel(entry.challengeModeRank):'榜单未显示'):'',
    '原因：'+reason,note.trim()?'补充说明：'+note.trim():''].filter(Boolean).join('\n');
   setBusy(true);setError('');
   try{await api('feedback',{id,title:'【排行榜举报】'+reason,body,images:[]},undefined,AbortSignal.timeout(12000));setSent(true)}
   catch(e){setError((e as Error).message)}finally{setBusy(false)}
 }
 return <Modal title={sent?'举报已提交':'举报异常成绩'} dismissDisabled={busy} onClose={close}><div className="stack">
 <strong>#{entry.rank}　{name} · {fmt(entry.score)} RKS</strong>
 {sent?<><p>可在「设置 → 我的反馈」查看处理进度。</p><button className="button primary" onClick={close}>完成</button></>:<>
 {reasons.map(r=><label key={r}><input type="radio" name="reason" disabled={busy} checked={r===reason} onChange={()=>setReason(r)}/> {r}</label>)}
 <label className="field">补充说明{reason===reasons[2]?'（必填）':''}<textarea rows={3} maxLength={500} value={note} disabled={busy} onChange={e=>setNote(e.target.value)}/></label>
 {error&&<p role="alert">{error}</p>}
 <button className="button primary" disabled={busy||!reason||(reason===reasons[2]&&!note.trim())} onClick={submit}>{busy?'提交中…':'提交给管理员核查'}</button></>}
 </div></Modal>
}
