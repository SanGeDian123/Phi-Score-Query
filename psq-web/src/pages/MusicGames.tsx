import { useEffect, useRef, useState } from 'react';
import { api, binaryRequest } from '../api';
import { Avatar, Loading, PageHeader, Tabs } from '../components';
import { usePSQ } from '../state';
import { localRead, localWrite } from '../storage';
import './music-games.css';

export function MusicGames({ kind, go }: { kind: 'guess' | 'letter'; go: (page: string) => void }) {
  const { account, offline } = usePSQ(), storageKey = 'music-game:' + account + ':' + kind;
  const [id, setId] = useState<string | null>(() => localRead(storageKey, null)), [game, setGame] = useState<any>(null);
  const [mode, setMode] = useState('单人'), [code, setCode] = useState(''), [count, setCount] = useState(10), [maxPlayers, setMaxPlayers] = useState(8);
  const [error, setError] = useState(''), [busy, setBusy] = useState(false), [answer, setAnswer] = useState(''), [symbol, setSymbol] = useState(''), [slot, setSlot] = useState(1), [tick, setTick] = useState(Date.now());
  const [prepared, setPrepared] = useState(''), [artRetry, setArtRetry] = useState(0), [artError, setArtError] = useState('');
  const current = useRef(game), owner = useRef(account), mounted = useRef(true), locked = useRef(false), poll = useRef<AbortController | null>(null), offset = useRef(0);
  const source = useRef<{ key: string; image: HTMLImageElement } | null>(null), canvas = useRef<HTMLCanvasElement>(null);
  current.current = game; owner.current = account;
  useEffect(() => { mounted.current = true; const timer = setInterval(() => setTick(Date.now()), 500); return () => { mounted.current = false; clearInterval(timer); poll.current?.abort(); }; }, []);
  const accept = (next: any) => {
    if (!next?.gameId) return;
    offset.current = (next.serverNowEpochMs || Date.now()) - Date.now();
    setGame((old: any) => old?.gameId === next.gameId && old.revision > next.revision ? old : next);
    setId(next.gameId); localWrite(storageKey, next.gameId);
  };
  const perform = async (path: string, data?: unknown) => {
    if (locked.current || offline) return null;
    const requestOwner = account; locked.current = true; setBusy(true); setError(''); poll.current?.abort();
    try { const next = await api(path, data); if (mounted.current && owner.current === requestOwner) accept(next); return next; }
    catch (e) { if (mounted.current && owner.current === requestOwner) setError((e as Error).message); return null; }
    finally { locked.current = false; if (mounted.current) setBusy(false); }
  };
  const action = (name: string, text = '', selected?: number) => id ? perform('games/music/' + encodeURIComponent(id) + '/action', { action: name, text, ...(selected == null ? {} : { slot: selected }) }) : Promise.resolve(null);
  const actions = useRef(action); actions.current = action;
  useEffect(() => {
    if (!id || offline || !/^[A-Za-z0-9_-]{1,160}$/.test(id)) return;
    let active = true, polling = false;
    const load = async () => {
      if (polling || locked.current || current.current?.phase === 'finished') return;
      polling = true;
      const controller = new AbortController(); poll.current = controller;
      try { const next = await api('games/music/' + id, undefined, 'GET', controller.signal); if (active) accept(next); }
      catch (e) { if (active && (e as Error).name !== 'AbortError') { setError((e as Error).message); if ((e as any).status === 404) { setId(null); setGame(null); localWrite(storageKey, null); } } }
      finally { polling = false; }
    };
    void load(); const timer = setInterval(() => { if (!document.hidden) void load(); }, 1200);
    return () => { active = false; clearInterval(timer); poll.current?.abort(); };
  }, [id, account, offline]);
  const artKey = game?.kind === 'guess' && game.round > 0 && !['waiting', 'lobby'].includes(game.phase) ? game.gameId + '/' + game.round : '';
  useEffect(() => {
    setPrepared(''); setArtError(''); source.current = null;
    if (!artKey) return;
    let active = true, url = ''; const controller = new AbortController();
    (async () => {
      try {
        const blob = await binaryRequest('games/music/' + encodeURIComponent(game.gameId) + '/artwork?source=full&round=' + game.round, controller.signal);
        url = URL.createObjectURL(blob); const image = new Image();
        await new Promise<void>((resolve, reject) => { image.onload = () => resolve(); image.onerror = () => reject(new Error('曲绘加载失败，请重试')); image.src = url; });
        if (active) { source.current = { key: artKey, image }; setPrepared(artKey); }
      } catch (e) { if (active && (e as Error).name !== 'AbortError') setArtError((e as Error).message); }
      finally { if (url) URL.revokeObjectURL(url); }
    })();
    return () => { active = false; controller.abort(); if (url) URL.revokeObjectURL(url); };
  }, [artKey, artRetry]);
  useEffect(() => {
    if (!prepared || prepared !== artKey || game?.phase !== 'loading' || game.artworkReady) return;
    const ready = () => { if (!locked.current) void actions.current('artwork_ready', '', game.round); };
    ready(); const timer = setInterval(ready, 1800); return () => clearInterval(timer);
  }, [prepared, artKey, game?.phase, game?.artworkReady]);
  const hidden = game?.phase === 'loading' && game.mode !== 'single';
  useEffect(() => {
    const asset = source.current, target = canvas.current;
    if (!target || !asset || asset.key !== artKey || prepared !== artKey || hidden) return;
    const ctx = target.getContext('2d'); if (!ctx) return;
    const image = asset.image, clue = ['playing', 'loading'].includes(game.phase), stage = Math.min(12, Math.max(0, game.stage || 0));
    const ratio = clue ? Math.min(.92, .14 + stage * .065) : 1, width = Math.max(1, Math.floor(image.naturalWidth * ratio)), height = Math.max(1, Math.floor(image.naturalHeight * ratio));
    const x = Math.floor((image.naturalWidth - width) * (game.artworkSource?.cropX ?? .5)), y = Math.floor((image.naturalHeight - height) * (game.artworkSource?.cropY ?? .5));
    ctx.clearRect(0, 0, 720, 405); ctx.filter = clue && stage < 4 ? 'blur(' + (4 - stage) * 1.3 + 'px)' : 'none';
    ctx.drawImage(image, x, y, width, height, 0, 0, 720, 405);
  }, [prepared, artKey, game?.stage, game?.phase, hidden]);
  useEffect(() => { setAnswer(''); setSlot(1); }, [game?.gameId, game?.round]);
  const create = () => perform('games/music', { kind, mode: ({ 单人: 'single', 公开匹配: 'public', 多人房间: 'room' } as Record<string, string>)[mode], songCount: count, maxPlayers, waitForArtwork: true });
  const reset = () => { setGame(null); setId(null); source.current = null; localWrite(storageKey, null); setError(''); };
  const seconds = Math.max(0, Math.ceil(((game?.deadlineAtEpochMs || tick + offset.current) - tick - offset.current) / 1000));
  const title = kind === 'guess' ? '猜曲绘' : '开字母';
  return <section className="page music-game"><PageHeader title={title} onBack={() => go('more')} />{error && <p role="alert" className="error">{error}</p>}
    {!id ? <><Tabs values={['单人', '公开匹配', '多人房间']} value={mode} onChange={setMode} />{mode === '多人房间' && <section className="card"><form className="music-answer" onSubmit={e => { e.preventDefault(); void perform('games/music/join/' + code, { waitForArtwork: true }); }}><input aria-label="房间号" placeholder="6 位房间号" value={code} inputMode="numeric" maxLength={6} onChange={e => setCode(e.target.value.replace(/\D/g, ''))} /><button className="button outline" disabled={busy || offline || !/^\d{6}$/.test(code)}>加入房间</button></form></section>}{kind === 'letter' && mode !== '公开匹配' && <label className="field"><span>曲目数量</span><select value={count} onChange={e => setCount(Number(e.target.value))}>{[10, 15, 20].map(v => <option key={v}>{v}</option>)}</select></label>}{mode === '多人房间' && <label className="field"><span>人数上限</span><select value={maxPlayers} onChange={e => setMaxPlayers(Number(e.target.value))}>{[2, 4, 8].map(v => <option key={v}>{v}</option>)}</select></label>}<button className="button primary" disabled={busy || offline} onClick={create}>{busy ? '正在准备…' : mode === '多人房间' ? '创建房间' : mode === '公开匹配' ? '开始匹配' : '开始游戏'}</button></> : !game ? <Loading /> : <>
      <div className="section-heading"><strong>{game.roomCode ? '房间 ' + game.roomCode : game.phase === 'waiting' ? '正在匹配' : '第 ' + game.round + ' / ' + game.totalRounds + ' 回合'}</strong>{game.deadlineAtEpochMs && <strong className="accent">{seconds}s</strong>}</div>
      <div className="music-players">{game.players?.map((p: any) => <div className="card" key={p.seat}><Avatar avatar={p.avatar} name={p.nickname} /><span>{p.nickname}{p.isMe ? ' · 我' : ''}{!p.active ? ' · 已退出' : ''}</span><strong className="accent">{p.score}</strong></div>)}</div>
      {game.phase === 'waiting' ? <Loading text="正在寻找另一位玩家…" /> : game.phase === 'lobby' ? game.isHost ? <button className="button primary" disabled={busy || game.players.length < 2} onClick={() => action('start')}>开始游戏</button> : <p>等待房主开始</p> : <>
        {kind === 'guess' && game.phase !== 'finished' && <div className="card music-art">{artError ? <><p role="alert">{artError}</p><button className="text-button" onClick={() => setArtRetry(v => v + 1)}>重试曲绘</button></> : prepared !== artKey || hidden ? <Loading text={game.artworkReady ? '等待其他玩家加载曲绘' : '正在加载曲绘'} /> : <canvas ref={canvas} width="720" height="405" role="img" aria-label={game.phase === 'playing' || game.phase === 'loading' ? '本轮曲绘局部线索' : '本轮完整曲绘'} />}</div>}
        {kind === 'letter' && <div className="music-puzzles">{game.puzzles?.map((p: any) => <button className={'card ' + (p.slot === slot ? 'selected' : '')} key={p.slot} disabled={game.phase !== 'playing' || p.answer != null} onClick={() => setSlot(p.slot)}><span className="muted">{p.slot}</span><strong>{p.answer || p.masked}</strong>{p.solvedBy && <small>{p.solvedBy}</small>}</button>)}</div>}
        {game.phase === 'playing' && kind === 'letter' && <form className="music-answer" onSubmit={e => { e.preventDefault(); void action('reveal', symbol).then(r => { if (r) setSymbol(''); }); }}><input aria-label="翻开字符" placeholder="字母、数字、汉字或符号" value={symbol} onChange={e => setSymbol(e.target.value)} /><button className="button outline" disabled={busy || [...symbol.trim()].length !== 1}>翻开</button><button type="button" className="text-button" disabled={busy} onClick={() => action('hint')}>提示</button></form>}
        {game.phase === 'playing' && <form className="music-answer" onSubmit={e => { e.preventDefault(); void action('answer', answer, kind === 'letter' ? slot : undefined).then(r => { if (r?.feedback?.startsWith('答对了')) setAnswer(''); }); }}><input aria-label="曲名或别名" placeholder={kind === 'letter' ? '第 ' + slot + ' 题 · 曲名或别名' : '曲名或别名'} value={answer} maxLength={200} onChange={e => setAnswer(e.target.value)} /><button className="button primary" disabled={busy || !answer.trim()}>提交答案</button></form>}
        {game.feedback && <p role="status">{game.feedback}</p>}
        {game.phase === 'round_result' && <section className="card"><h2>{game.puzzles?.[game.round - 1]?.answer || '本轮结束'}</h2>{(game.mode !== 'room' || game.isHost) ? <button className="button primary" disabled={busy || game.myRoundReady} onClick={() => action('next')}>{game.myRoundReady ? '等待其他玩家确认' : '下一回合'}</button> : <p>等待房主进入下一回合</p>}</section>}
        {game.phase === 'finished' && <section className="card"><h2>游戏结束</h2>{kind === 'guess' && game.puzzles?.map((p: any) => <p key={p.slot}>{p.slot} · {p.answer || '未揭晓'}</p>)}<button className="button primary" onClick={reset}>再来一局</button></section>}
      </>}{game.phase !== 'finished' && <button className="text-button" disabled={busy || offline} onClick={async () => { if (await action('leave')) { reset(); go('more'); } }}>退出游戏</button>}
    </>}
  </section>;
}
