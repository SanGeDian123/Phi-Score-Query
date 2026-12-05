import { useEffect, useRef, useState } from 'react';
import { SponsorNickname } from '../Support';
import { CalendarCheck, ChevronLeft, ChevronRight, Download, Share2, Trophy } from 'lucide-react';
import { api } from '../api';
import { Empty, ImageViewer, Loading, PageHeader, Tabs, saveBlob, useBlobUrl } from '../components';
import { beijingDate } from '../core';
import { luckText, renderCheckin } from '../renderers';
import { usePSQ } from '../state';
import { readCache, writeCache } from '../storage';
import { useContentMotion } from '../motion';

const totalRankTab = '累计签到';
const timeRankTab = '签到时间';

export function Checkin({ go }: { go: (page: string) => void }) {
  const { account, checkin, setCheckin, notify } = usePSQ();
  const [month, setMonth] = useState(checkin?.month || beijingDate().slice(0, 7)), [busy, setBusy] = useState(false), [error, setError] = useState(''), [image, setImage] = useState<Blob | null>(null), [generating, setGenerating] = useState(false), [artError, setArtError] = useState(false), [viewer, setViewer] = useState(false), [retry, setRetry] = useState(0);
  const [rankTab, setRankTab] = useState('');
  const date = useBeijingDate();
  const seq = useRef(0), signOnMonthChange = useRef(false), url = useBlobUrl(image);
  const today = checkin?.serverDate === date ? checkin?.today : null;
  const contentMotion = useContentMotion<HTMLElement>(month, '.calendar-grid');
  const load = async (sign = false, selected = month) => {
    const id = ++seq.current; setBusy(true); setError('');
    try {
      const data = await api('checkin?month=' + selected, sign ? {} : undefined);
      if (id === seq.current) { setCheckin(data); await writeCache('checkin:' + account, data); if (sign) notify('签到成功 · Coin + ' + data.today.coin); }
    } catch (e) { if (id === seq.current) setError((e as Error).message); } finally { if (id === seq.current) setBusy(false); }
  };
  useEffect(() => { const sign = signOnMonthChange.current; signOnMonthChange.current = false; load(sign); }, [month, date]);
  useEffect(() => { const timer = setInterval(() => { if (document.visibilityState === 'visible' && navigator.onLine) load(); }, 60000); return () => clearInterval(timer); }, [month]);
  useEffect(() => {
    let stopped = false; setImage(null); setArtError(false);
    if (!today) return;
    (async () => {
      setGenerating(true);
      try {
        const key = 'checkin-card-watermark-url-v1:' + account, cached = retry === 0 ? await readCache<any>(key) : null;
        const result = cached?.date === today.date ? cached : await renderCheckin(today);
        if (!stopped) { setImage(result.blob); setArtError(!!result.artworkMissing); }
        if (!result.artworkMissing) await writeCache(key, { ...result, date: today.date });
      } catch (e) { if (!stopped) notify((e as Error).message); } finally { if (!stopped) setGenerating(false); }
    })();
    return () => { stopped = true; };
  }, [today?.date, retry, account]);
  const shift = (n: number) => { const [y, m] = month.split('-').map(Number), date = new Date(Date.UTC(y, m - 1 + n, 1)); setMonth(date.toISOString().slice(0, 7)); };
  const [year, monthNumber] = month.split('-').map(Number), offset = (new Date(Date.UTC(year, monthNumber - 1, 1)).getUTCDay() + 6) % 7, days = new Date(Date.UTC(year, monthNumber, 0)).getUTCDate();
  const signed = new Set(checkin?.month === month ? checkin.dates : []);
  const save = async (share = false) => { if (image) try { await saveBlob(image, 'Phi-Checkin-' + today.date + '.png', share); } catch (e) { if ((e as Error).name !== 'AbortError') notify('保存失败，请重试'); } };
  const sign = () => {
    const current = date.slice(0, 7);
    if (month === current) load(true, current);
    else { signOnMonthChange.current = true; setMonth(current); }
  };
  return <section ref={contentMotion} className="page readable"><PageHeader title="每日签到" onBack={() => go('more')} refresh={() => load()} loading={busy} /><div className="card stack checkin-summary"><h2>{today ? '今日已签到' : '今日签到'}</h2><div className="checkin-totals"><div><strong>{checkin?.totalCoin?.toLocaleString('zh-CN') ?? '—'}</strong><span className="muted small">Coin</span></div><div><strong>{checkin?.totalDays ?? '—'} <small>天</small></strong><span className="muted small">累计签到</span></div></div><p className="muted small">每日获得 15–50 Coin · 北京时间 00:00 重置</p>{today && <>{checkin.dailyOrder != null && <strong>你是今天第 {checkin.dailyOrder} 个签到的</strong>}<strong>Coin + {today.coin} · 今日幸运值 {today.luck}</strong><p className={today.luck >= 85 ? 'luck-high' : today.luck < 50 ? 'muted' : ''}>{luckText(today.luck)}</p></>}<button className="button primary full" disabled={busy || !!today} onClick={sign}><CalendarCheck size={19} />{busy ? '正在加载…' : today ? '已领取今日奖励' : '立即签到'}</button>{error && <p className="error-message" role="alert">{error}</p>}</div>
    {today && <section className="stack"><h2>今日签到卡</h2>{generating && <Loading text="正在生成签到卡…" />}{url && <><button className="image-preview-button landscape" onClick={() => setViewer(true)}><img src={url} alt="每日签到图片，点击放大" /></button><div className="button-row equal"><button className="button outline" onClick={() => save()}><Download size={18} />保存图片</button><button className="button outline" onClick={() => save(true)}><Share2 size={18} />分享</button></div></>}{artError && <p className="muted small">曲绘暂时不可用，可重试补全</p>}{(artError || (!image && !generating)) && <button className="text-button" onClick={() => setRetry(v => v + 1)}>重新生成图片</button>}</section>}
    <section className="card calendar"><div className="section-heading"><button className="icon-button" aria-label="上月" disabled={busy || month <= '2020-01'} onClick={() => shift(-1)}><ChevronLeft /></button><h2>{year} 年 {monthNumber} 月</h2><button className="icon-button" aria-label="下月" disabled={busy || month >= (checkin?.serverDate || beijingDate()).slice(0, 7)} onClick={() => shift(1)}><ChevronRight /></button></div><div className="calendar-grid">{['一', '二', '三', '四', '五', '六', '日'].map(d => <span className="calendar-weekday muted" key={d}>{d}</span>)}{Array.from({ length: Math.ceil((offset + days) / 7) * 7 }, (_, i) => { const n = i - offset + 1, date = month + '-' + String(n).padStart(2, '0'), valid = n > 0 && n <= days, checked = signed.has(date); return <div className={'calendar-day ' + (checked ? 'checked ' : '') + (date === checkin?.serverDate ? 'today' : '')} key={i}>{valid && <><strong>{n}</strong>{checked && <small>已签</small>}</>}</div>; })}</div><p className="muted small">本月已签到 {signed.size} 天</p></section>
    <button className="button outline" aria-expanded={!!rankTab} onClick={() => setRankTab(rankTab ? '' : totalRankTab)}><Trophy size={18} />{rankTab ? '收起签到排行榜' : '签到排行榜'}</button>
    {rankTab && <section className="stack" aria-label="签到排行榜">
      <Tabs values={[totalRankTab, timeRankTab]} value={rankTab} onChange={setRankTab} />
      {rankTab === timeRankTab ? <CheckinTimeRanks date={date} signedToday={!!today} /> : <CheckinTotalRanks />}
    </section>}
    {viewer && image && <ImageViewer blob={image} title="每日签到" onClose={() => setViewer(false)} />}
  </section>;
}

type CheckinTotalRow = { rank: number; nickname: string; totalDays: number; sponsorHighlight?: boolean };

function CheckinTotalRanks() {
  const { notify } = usePSQ();
  const [ranks, setRanks] = useState<CheckinTotalRow[] | null>(null);
  useEffect(() => {
    const request = new AbortController();
    void api('checkin/leaderboard', undefined, undefined, request.signal)
      .then(data => { if (!request.signal.aborted) setRanks(data.items || []); })
      .catch((error: Error) => {
        if (!request.signal.aborted) { setRanks([]); notify(error.message); }
      });
    return () => request.abort();
  }, []);
  return <>
    <p className="muted small">累计天数前 100 名 · 同天数按达成日期排序</p>
    {ranks == null ? <Loading /> : ranks.length ? <div className="rank-list" role="list">{ranks.map(row => <div className="rank-row" role="listitem" key={row.rank}>
      <strong className="rank-number">{row.rank}</strong><span className="rank-name"><SponsorNickname name={row.nickname} sponsorHighlight={row.sponsorHighlight} /></span><strong>{row.totalDays} 天</strong>
    </div>)}</div> : <Empty title="暂无排行数据" />}
  </>;
}

const beijingOffsetMs = 8 * 60 * 60 * 1000;
const dayMs = 24 * 60 * 60 * 1000;

function useBeijingDate() {
  const [date, setDate] = useState(beijingDate);
  useEffect(() => {
    let timer: ReturnType<typeof setTimeout>;
    const refresh = () => {
      clearTimeout(timer);
      setDate(beijingDate());
      timer = setTimeout(refresh, dayMs - (Date.now() + beijingOffsetMs) % dayMs);
    };
    refresh();
    document.addEventListener('visibilitychange', refresh);
    return () => { clearTimeout(timer); document.removeEventListener('visibilitychange', refresh); };
  }, []);
  return date;
}

type CheckinTimeRow = { rank: number; nickname: string; checkedInAt: number; sponsorHighlight?: boolean };
type CheckinTimeBoard = { serverDate: string; items: CheckinTimeRow[] };
const beijingTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});

function CheckinTimeRanks({ date, signedToday }: { date: string; signedToday: boolean }) {
  const { offline } = usePSQ();
  const [board, setBoard] = useState<CheckinTimeBoard | null>(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);
  const [limit, setLimit] = useState(100);
  useEffect(() => {
    setLimit(100);
  }, [date]);
  useEffect(() => {
    setError('');
    if (offline) return;
    let controller: AbortController | undefined;
    const load = () => {
      if (document.hidden) return;
      controller?.abort();
      setError('');
      const request = new AbortController();
      controller = request;
      void api('checkin/leaderboard?sort=time', undefined, undefined, request.signal).then((data: CheckinTimeBoard) => {
        if (!request.signal.aborted) {
          if (!data.serverDate) throw new Error('签到时间榜暂不可用');
          setBoard(data);
        }
      }).catch((e: Error) => { if (!request.signal.aborted) setError(e.message); });
    };
    load();
    document.addEventListener('visibilitychange', load);
    return () => { controller?.abort(); document.removeEventListener('visibilitychange', load); };
  }, [date, signedToday, attempt, offline]);
  const current = board?.serverDate === date ? board : null;
  return <section className="stack">
    <div className="section-heading"><h2 className="section-label">签到时间 · {date}</h2><button className="text-button" disabled={offline} onClick={() => setAttempt(n => n + 1)}>刷新</button></div>
    {(error || offline) && <p className="muted" role="status">{error || '联网后查看今日签到时间榜'}</p>}
    {current ? current.items.length ? <>
      <div className="rank-list" role="list">{current.items.slice(0, limit).map(row => <div className="rank-row" role="listitem" key={row.rank}>
        <strong className="rank-number">#{row.rank}</strong><span className="rank-name"><SponsorNickname name={row.nickname} sponsorHighlight={row.sponsorHighlight} /></span>
        <time className="accent" dateTime={new Date(row.checkedInAt * 1000).toISOString()}>{beijingTime.format(row.checkedInAt * 1000)}</time>
      </div>)}</div>
      {current.items.length > limit && <button className="text-button" onClick={() => setLimit(n => n + 100)}>加载更多</button>}
    </> : <Empty title="今天暂无签到记录" /> : !error && !offline && <Loading />}
  </section>;
}
