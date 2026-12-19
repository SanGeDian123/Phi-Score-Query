import { useEffect, useState } from 'react';
import { Bell, ChevronRight, Download, ExternalLink, History, Image as ImageIcon, Info, KeyRound, LogOut, MessageSquare, Moon, RefreshCw, ShieldAlert, Sun, Trash2 } from 'lucide-react';
import { api, request } from '../api';
import { Confirm, Empty, Loading, Modal, PageHeader, StyleSetting, Switch, Tabs } from '../components';
import { rankingImageStyles } from '../core';
import { releaseNotes } from '../release-features';
import { supportUrl } from '../sponsors';
import { PRODUCT_VERSION, WEB_BUILD, type usePWA } from '../pwa';
import { usePSQ } from '../state';
import { clearAccountCache, localRead, localWrite } from '../storage';
import { Attachments, chineseDate, fileDataUrl } from './Community';
import { IOSInstallSteps } from '../IOSInstallGuide';
import { isIOSDevice } from '../ios-install';
import { SupportDialog } from '../Support';
type SponsorSettings = { isSponsor: boolean; showGoldNickname: boolean };
type PWAState = ReturnType<typeof usePWA>;
export function AnnouncementBody({ item }: { item: any }) { return <div className="stack"><p className="pre-wrap announcement-body">{item.body}</p>{item.publishedAt && <p className="muted tiny">{chineseDate(item.publishedAt)}</p>}</div>; }
export function Settings({ go, pwa }: { go: (page: string) => void; pwa: PWAState }) {
  const { preferences: p, setPreference, notify, logout, account, setImages, setAnnouncements, announcements, feedbackCount, moderation, timeRewind, setTimeRewind, offline } = usePSQ();
  const [dialog, setDialog] = useState(''), [token, setToken] = useState(''), [selected, setSelected] = useState<any>(null), [busy, setBusy] = useState(false), [updateInfo, setUpdateInfo] = useState<any>(null);
  const [sponsor, setSponsor] = useState<SponsorSettings | null>(null);
  const [sponsorLoading, setSponsorLoading] = useState(true);
  const [sponsorSaving, setSponsorSaving] = useState(false);
  useEffect(() => {
    if (!account || offline) {
      setSponsorLoading(false);
      return;
    }
    const controller = new AbortController();
    setSponsorLoading(true);
    void api<SponsorSettings>('app/sponsors/me', undefined, 'GET', controller.signal)
      .then(value => { if (!controller.signal.aborted) setSponsor(value); })
      .catch(() => {})
      .finally(() => { if (!controller.signal.aborted) setSponsorLoading(false); });
    return () => controller.abort();
  }, [account, offline]);

  async function setSponsorHighlight(showGoldNickname: boolean) {
    if (sponsorLoading || sponsorSaving) return;
    if (!sponsor?.isSponsor) {
      setDialog('support');
      return;
    }
    if (offline) return;
    setSponsorSaving(true);
    try {
      setSponsor(await api<SponsorSettings>('app/sponsors/me', { showGoldNickname }, 'PUT'));
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setSponsorSaving(false);
    }
  }

  useEffect(() => { if (!token) return; const timer = setTimeout(() => { setToken(''); setDialog(''); }, 60000); const hide = () => { if (document.hidden) { setToken(''); setDialog(''); } }; document.addEventListener('visibilitychange', hide); return () => { clearTimeout(timer); document.removeEventListener('visibilitychange', hide); }; }, [token]);
  const row = (title: string, detail: string | null, Icon: any, action: () => void, unread = 0) => <button className="feature-row" key={title} onClick={action}><span className="feature-icon"><Icon size={20} /></span><span><strong>{title}</strong>{detail && <small>{detail}</small>}</span>{unread > 0 && <b className="badge">{unread}</b>}<ChevronRight size={18} /></button>;
  const refreshAnnouncements = async () => { setDialog('announcements'); setBusy(true); try { const data = await request('/api/announcements'); setAnnouncements((data.items || []).filter((a: any) => a.id && a.title && a.body)); } catch (e) { notify((e as Error).message); } finally { setBusy(false); } };
  const check = async () => {
    try { const info = await pwa.checkUpdate(); setUpdateInfo(info); if (pwa.development) notify('当前为本地开发预览'); else if (info.webBuild === WEB_BUILD && !pwa.updateReady) notify('当前已是最新版本'); else notify('正在准备新版本，请稍候'); }
    catch (e) { notify((e as Error).message); }
  };
  const clear = async () => { await clearAccountCache(account); setImages({}); if ('caches' in window) await caches.delete(import.meta.env.BASE_URL === '/test/' ? 'psq-test-art-v1' : 'psq-art-v1'); navigator.serviceWorker?.controller?.postMessage({ type: 'CLEAR_ART' }); notify('缓存已清除'); };
  const reveal = async () => { try { const data = await request('/api/auth/token', {}); setToken(data.sessionToken); setDialog('token'); } catch (e) { notify((e as Error).message); } };
  return <section className="page readable settings-page"><PageHeader title="设置" subtitle={PRODUCT_VERSION} />
    <section className="stack"><h2 className="section-label">外观</h2><div className="card settings-list"><div className="compact-setting"><strong>页面风格</strong><div className="theme-choices"><button className={'theme-choice ' + (!p.dark ? 'selected' : '')} aria-pressed={!p.dark} onClick={() => setPreference('dark', false)}><Sun size={17} />白日</button><button className={'theme-choice ' + (p.dark ? 'selected' : '')} aria-pressed={p.dark} onClick={() => setPreference('dark', true)}><Moon size={17} />黑夜</button></div></div><StyleSetting label="成绩图片样式" value={p.imageStyle} choices={rankingImageStyles} onChange={v => setPreference('imageStyle', v)} /><div className="compact-setting"><strong>单曲图片</strong><div className="theme-choices"><button className={'theme-choice ' + (p.songStyle === 'default' ? 'selected' : '')} aria-pressed={p.songStyle === 'default'} onClick={() => setPreference('songStyle', 'default')}><ImageIcon size={17} />默认</button><button className={'theme-choice ' + (p.songStyle === 'legacy' ? 'selected' : '')} aria-pressed={p.songStyle === 'legacy'} onClick={() => setPreference('songStyle', 'legacy')}><History size={17} />Legacy</button></div></div><Switch label="显示金色昵称" checked={sponsor?.isSponsor === true && sponsor.showGoldNickname} onChange={value => void setSponsorHighlight(value)} disabled={sponsorLoading || sponsorSaving || (sponsor?.isSponsor === true && offline)} /></div></section>
    <section className="stack"><h2 className="section-label">应用</h2><div className="card settings-list"><Switch label="左右滑动切换页面" checked={p.swipeNavigation} onChange={v => setPreference('swipeNavigation', v)} /><Switch label="显示导航手柄" checked={p.navigationHandle} onChange={v => setPreference('navigationHandle', v)} /><Switch label="启动时自动刷新成绩" checked={p.autoRefresh} onChange={v => setPreference('autoRefresh', v)} /><Switch label="自动检查更新" checked={p.autoUpdate} onChange={v => setPreference('autoUpdate', v)} /><Switch label="求助新回复提醒" checked={p.notifications} onChange={v => setPreference('notifications', v)} />{row('检查更新', pwa.updateReady ? '新版本已准备好' : WEB_BUILD, RefreshCw, check)}{row(pwa.installed ? '已添加到主屏幕' : '添加到主屏幕', '以独立窗口打开 PSQ', Download, () => setDialog('install'))}</div></section>
    <section className="stack"><h2 className="section-label">反馈</h2><div className="card feature-list">{row('提交反馈', '问题与建议', MessageSquare, () => go('feedback/new'))}{row('我的反馈', '查看处理状态与管理员回复', History, () => go('feedback'), feedbackCount)}</div></section>
    <section className="stack"><h2 className="section-label">账户与信息</h2><div className="card feature-list">{row('获取 SessionToken', '加密保存', KeyRound, () => setDialog('reveal'))}{row('更新日志', null, History, () => setDialog('changelog'))}{row('公告', '查看全部历史公告', Bell, refreshAnnouncements)}{moderation?.publicHidden && row('公开展示状态', moderation.publicReason || '查看限制与申诉', ShieldAlert, () => go('moderation'))}{row('关于', '开源许可与项目源码', Info, () => setDialog('about'))}{row('体验问卷', null, MessageSquare, () => setDialog('survey'))}</div></section>
    <button className="button outline full" onClick={() => { if (timeRewind) { setTimeRewind(false); go('home'); } else setDialog('rewind'); }}><History size={18} />{timeRewind ? '退出时间回溯' : '时间回溯'}</button>
    {dialog === 'support' && <SupportDialog onClose={() => setDialog('')} />}
    {dialog === 'rewind' && <Confirm title="时间回溯" body="你将携带当前存档回到2025年2月14日，是否确定？" onClose={() => setDialog('')} onConfirm={() => { setTimeRewind(true); setDialog(''); go('home'); }} />}
    <button className="button outline full" onClick={() => setDialog('clear')}><Trash2 size={18} />清除缓存</button><button className="button danger full" onClick={() => setDialog('logout')}><LogOut size={18} />退出登录</button><p className="muted tiny center">本项目为非官方玩家项目，与南京鸽游网络有限公司及《Phigros》官方不存在授权、合作或运营关系。</p>
    {dialog === 'logout' && <Confirm title="确认退出登录？" body="本机保存的安全会话、B30 数据和图片缓存都会被删除。" danger onClose={() => setDialog('')} onConfirm={logout} />}{dialog === 'clear' && <Confirm title="清除缓存？" body="清除已保存的成绩、图片与曲绘缓存。登录状态和设置将保留。" onClose={() => setDialog('')} onConfirm={clear} />}
    {dialog === 'reveal' && <Modal title="确认显示 SessionToken？" onClose={() => setDialog('')}><div className="stack"><p className="error-message">SessionToken 相当于账号登录凭证，任何获得者都可能读取你的存档。</p><p>不可向任何人泄露、不可截图分享，也不要在录屏或公共场合中显示。</p><button className="button danger" onClick={reveal}>我已了解风险，继续显示</button></div></Modal>}
    {dialog === 'token' && <Modal title="SessionToken" onClose={() => { setToken(''); setDialog(''); }}><div className="stack"><p className="error-message">严禁向外泄露。</p><div className="token-value">{token}</div><p className="muted tiny">页面进入后台或 60 秒后自动隐藏。</p><button className="button primary" onClick={() => { setToken(''); setDialog(''); }}>关闭</button></div></Modal>}
    {dialog === 'announcements' && <Modal title="公告" wide onClose={() => setDialog('')}><div className="stack">{busy ? <Loading /> : announcements.length ? announcements.map((item: any, i: number) => <button className="card announcement-item" key={item.id} onClick={() => { setSelected(item); localWrite('announcement-seen', announcements[0]?.id); }}><div className="section-heading"><h3>{item.title}</h3>{i === 0 && <span className="status-chip">最新</span>}</div><p className="muted small line-clamp">{item.body}</p><span className="muted tiny">{item.publishedAt ? chineseDate(item.publishedAt) : ''}</span></button>) : <Empty title="暂无公告" />}</div></Modal>}{selected && <Modal title={selected.title} wide onClose={() => setSelected(null)}><AnnouncementBody item={selected} /></Modal>}
    {dialog === 'changelog' && <Modal title="更新日志" wide onClose={() => setDialog('')}><div className="stack"><h3>{PRODUCT_VERSION}</h3><p className="pre-wrap">{releaseNotes.map(note => '· ' + note).join("\n")}</p>{updateInfo?.builtAt && <p className="muted tiny">构建时间 {chineseDate(updateInfo.builtAt)}</p>}</div></Modal>}
    {dialog === 'about' && <Modal title="关于 Phi Score Query" wide onClose={() => setDialog('')}><div className="stack"><div className="about-brand"><img src="/icons/icon-192.png" alt="PSQ" /><h2>Phi Score Query</h2><p className="muted small">{PRODUCT_VERSION} · PWA</p></div><a className="button outline" href={supportUrl} target="_blank" rel="noreferrer">支持我们<ExternalLink size={16} /></a><SponsorRoster /><p>客户端使用 Apache License 2.0。后端 Next Phi Backend 使用 AGPL-3.0。</p><a className="button outline" href="https://github.com/SanGeDian123/Phi-Score-Query" target="_blank" rel="noreferrer">项目源码<ExternalLink size={16} /></a><a className="button outline" href="https://github.com/Sczr0/Next-Phi-Backend" target="_blank" rel="noreferrer">后端源码<ExternalLink size={16} /></a><a className="text-button" href="/licenses.txt" target="_blank">开源许可</a><p className="muted small">曲目、曲绘及《Phigros》相关资源的权利归其各自权利人所有。</p></div></Modal>}
    {dialog === 'survey' && <Modal title="体验问卷" onClose={() => setDialog('')}><div className="stack"><p>Phi Score Query 使用体验调查问卷</p><a className="button primary" href="https://wj.qq.com/s2/27522729/6kti/" target="_blank" rel="noreferrer">填写问卷<ExternalLink size={18} /></a></div></Modal>}
    {dialog === 'install' && <InstallDialog pwa={pwa} onClose={() => setDialog('')} />}
  </section>;
}
function SponsorRoster() {
  const [names, setNames] = useState<string[] | null>(null);
  const [error, setError] = useState(false);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    setError(false);
    void api('app/sponsors', undefined, undefined, controller.signal).then((data: { names: string[] }) => {
      if (!controller.signal.aborted) setNames(data.names);
    }).catch(() => { if (!controller.signal.aborted) setError(true); });
    return () => controller.abort();
  }, [attempt]);
  return <section className="stack"><h3>赞助者</h3>{error ?
    <button className="text-button" onClick={() => setAttempt(n => n + 1)}>重试加载名单</button> : !names ? <Loading /> :
    names.length ? <div className="song-tag-filter">{names.map(name => <span className="status-chip" key={name}>{name}</span>)}</div> :
    <p className="muted small">暂无赞助者</p>}</section>;
}

export function InstallDialog({ pwa, onClose }: { pwa: PWAState; onClose: () => void }) {
  return <Modal title="添加到主屏幕" onClose={onClose}>{close => <div className="stack">{pwa.installed ? <p>PSQ 已在独立窗口中打开。</p> : <><IOSInstallSteps />{!isIOSDevice() && <p className="muted small">电脑 / Android：使用浏览器地址栏的安装入口，或浏览器菜单中的“安装应用”。</p>}{pwa.installAvailable && <button className="button primary" onClick={async () => { await pwa.install(); close(); }}>安装 PSQ</button>}</>}<button className="button primary full" onClick={close}>我知道了</button></div>}</Modal>;
}
export function Moderation({ go }: { go: (page: string) => void }) {
  const { moderation, setModeration, notify, logout } = usePSQ();
  const [type, setType] = useState(moderation?.accountSuspended ? 'account_suspended' : 'public_hidden'), [body, setBody] = useState(''), [files, setFiles] = useState<File[]>([]), [busy, setBusy] = useState(false);
  const account = type === 'account_suspended', status = moderation?.[account ? 'accountAppealStatus' : 'publicAppealStatus'], reply = moderation?.[account ? 'accountAppealReply' : 'publicAppealReply'];
  const refresh = async () => { try { setModeration(await request('/api/moderation')); } catch (e) { notify((e as Error).message); } };
  const submit = async (e: React.FormEvent) => { e.preventDefault(); setBusy(true); try { await request('/api/moderation/appeal', { restrictionType: type, body: body.trim(), images: await Promise.all(files.map(fileDataUrl)) }); setBody(''); setFiles([]); notify('申诉已提交'); await refresh(); } catch (e) { notify((e as Error).message); } finally { setBusy(false); } };
  return <section className="page readable moderation-page"><PageHeader title={moderation?.accountSuspended ? '账户暂停使用' : '公开展示状态'} onBack={!moderation?.accountSuspended ? () => go('settings') : undefined} refresh={refresh} /><section className="card stack"><ShieldAlert className="accent" size={30} /><h2>{account ? '账户暂停使用' : '公开展示已限制'}</h2><p>{moderation?.[account ? 'accountReason' : 'publicReason'] || '请查看账户状态并提交申诉。'}</p><p className="muted small">有效期至 {moderation?.[account ? 'accountExpiresAt' : 'publicExpiresAt'] ? chineseDate(moderation[account ? 'accountExpiresAt' : 'publicExpiresAt']) : '长期'}</p></section>{moderation?.accountSuspended && moderation?.publicHidden && <Tabs values={['账户暂停', '公开展示']} value={account ? '账户暂停' : '公开展示'} onChange={v => { setType(v === '账户暂停' ? 'account_suspended' : 'public_hidden'); setBody(''); setFiles([]); }} />}{['pending', 'reviewing'].includes(status) ? <div className="notice-banner">申诉已提交，正在等待处理</div> : <form className="card stack" onSubmit={submit}><label className="field"><span>申诉说明</span><textarea rows={5} value={body} maxLength={4000} onChange={e => setBody(e.target.value)} placeholder="请描述情况并说明需要核实的内容" /></label><Attachments files={files} setFiles={setFiles} /><button className="button primary" disabled={busy || !body.trim()}>{busy ? '正在提交…' : '提交申诉'}</button></form>}{reply && <div className="reply-card"><h3>处理说明</h3><p className="pre-wrap">{reply}</p></div>}{moderation?.accountSuspended && <button className="button outline" onClick={logout}>退出登录</button>}</section>;
}
