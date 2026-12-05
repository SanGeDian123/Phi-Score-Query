import { useEffect, useRef, useState } from 'react';
import { SponsorNickname } from '../Support';
import { api, ApiError, binaryRequest } from '../api';
import { Avatar, Confirm, Loading, Modal, PageHeader, Tabs } from '../components';
import { usePSQ } from '../state';
import { localRead, localWrite } from '../storage';
import './music-games.css';

function expiredGame(error: unknown) {
  return error instanceof ApiError && ([404, 410].includes(error.status) ||
    [400, 422].includes(error.status) && /对局不存在或已过期|对局已过期/.test(error.message));
}

type MusicScope = { id: string; isMain: boolean; songCount: number };
const songCounts = Array.from({ length: 20 }, (_, index) => index + 1);
const labelScope = (id: string) => id === 'Legacy' ? '过去的章节' : id.startsWith('Chapter ') ? '第 ' + id.slice(8) + ' 章' : id;

export function MusicGames({ kind, go }: { kind: 'guess' | 'letter'; go: (page: string) => void }) {
  const { account, offline } = usePSQ(), storageKey = 'music-game:' + account + ':' + kind;
  const [id, setId] = useState<string | null>(() => {
    const saved = localRead<unknown>(storageKey, null);
    if (typeof saved === 'string' && /^[A-Za-z0-9_-]{1,160}$/.test(saved)) return saved;
    localWrite(storageKey, null); return null;
  }), [game, setGame] = useState<any>(null), [reload, setReload] = useState(0);
  const defaultCountKey = 'music-letter-default-count';
  const [mode, setMode] = useState('单人'), [code, setCode] = useState(''), [maxPlayers, setMaxPlayers] = useState(8);
  const [count, setCount] = useState(() => {
    const saved = localRead(defaultCountKey, 10);
    return songCounts.includes(saved) ? saved : 10;
  });
  const [defaultDraft, setDefaultDraft] = useState<number | null>(null);
  const [selectedScopes, setSelectedScopes] = useState<string[]>([]);
  const [scopeDraft, setScopeDraft] = useState<string[] | null>(null);
  const [scopeList, setScopeList] = useState<MusicScope[] | null>(null);
  const [scopeError, setScopeError] = useState('');
  const [scopeAttempt, setScopeAttempt] = useState(0);
  const [confirmLeave, setConfirmLeave] = useState(false);
  const choosingScopes = scopeDraft !== null;
  const [error, setError] = useState(''), [busy, setBusy] = useState(false), [answer, setAnswer] = useState(''), [symbol, setSymbol] = useState(''), [slot, setSlot] = useState(1), [tick, setTick] = useState(Date.now());
  const [prepared, setPrepared] = useState(''), [artRetry, setArtRetry] = useState(0), [artError, setArtError] = useState('');
  const current = useRef(game), owner = useRef(account), mounted = useRef(true), locked = useRef(false), poll = useRef<AbortController | null>(null), offset = useRef(0);
  const generation = useRef(0);
  const operation = useRef<AbortController | null>(null);
  const source = useRef<{ key: string; image: HTMLImageElement } | null>(null), canvas = useRef<HTMLCanvasElement>(null);
  current.current = game; owner.current = account;
  useEffect(() => { mounted.current = true; const timer = setInterval(() => setTick(Date.now()), 500); return () => { mounted.current = false; clearInterval(timer); poll.current?.abort(); operation.current?.abort(); }; }, []);
  useEffect(() => {
    if (!choosingScopes || scopeList || offline) return;
    const controller = new AbortController();
    setScopeError('');
    void api('games/music/scopes', undefined, undefined, controller.signal).then((scopes: MusicScope[]) => {
      if (!controller.signal.aborted) setScopeList(scopes);
    }).catch((e: Error) => { if (!controller.signal.aborted) setScopeError(e.message); });
    return () => controller.abort();
  }, [choosingScopes, scopeList, scopeAttempt, offline]);
  const reset = () => {
    generation.current++; poll.current?.abort(); operation.current?.abort(); locked.current = false; current.current = null; source.current = null;
    setGame(null); setId(null); setBusy(false); setError(''); localWrite(storageKey, null);
  };
  const recoverExpired = (error: unknown) => {
    if (!expiredGame(error)) return false;
    reset(); setError('对局已结束或过期，请重新开始'); return true;
  };
  const accept = (next: any) => {
    if (!next?.gameId) return;
    if (current.current?.gameId === next.gameId) {
      const previousMatch = current.current.matchNumber ?? 1, nextMatch = next.matchNumber ?? 1;
      if (previousMatch > nextMatch || (previousMatch === nextMatch && current.current.revision > next.revision)) return;
    }
    offset.current = (next.serverNowEpochMs || Date.now()) - Date.now();
    current.current = next; setGame(next);
    setId(next.gameId); localWrite(storageKey, next.gameId);
  };
  const perform = async (path: string, data?: unknown, background = false) => {
    if (locked.current || offline) return null;
    const requestOwner = account, epoch = generation.current, gameId = current.current?.gameId;
    const controller = new AbortController(); operation.current = controller;
    let timedOut = false;
    const timeout = setTimeout(() => { timedOut = true; controller.abort(); }, 10000);
    locked.current = true; setBusy(!background); setError(''); poll.current?.abort();
    try {
      let next;
      try { next = await api(path, data, undefined, controller.signal); }
      catch (error) {
        if (!(error instanceof ApiError) || error.status !== 409 || !gameId || controller.signal.aborted) throw error;
        next = await api('games/music/' + encodeURIComponent(gameId), undefined, 'GET', controller.signal);
      }
      if (!mounted.current || owner.current !== requestOwner || epoch !== generation.current || controller.signal.aborted) return null;
      accept(next); return next;
    }
    catch (e) { if (mounted.current && owner.current === requestOwner && epoch === generation.current && (timedOut || !controller.signal.aborted) && !(id && recoverExpired(e))) setError(timedOut ? '连接超时，请重试' : (e as Error).message); return null; }
    finally { clearTimeout(timeout); if (operation.current === controller) { operation.current = null; locked.current = false; if (mounted.current && epoch === generation.current) setBusy(false); } }
  };
  const action = (name: string, text = '', selected?: number) => {
    if (!id) return Promise.resolve(null);
    const defaultCount = localRead<number | null>(defaultCountKey, null);
    return perform('games/music/' + encodeURIComponent(id) + '/action', {
      action: name, text, expectedRound: current.current?.round, expectedMatch: current.current?.matchNumber ?? 1,
      ...(selected == null ? {} : { slot: selected }),
      ...(name === 'rematch' && kind === 'letter' && defaultCount != null ? { songCount: defaultCount } : {}),
    }, name === 'artwork_ready');
  };
  const actions = useRef(action); actions.current = action;
  useEffect(() => {
    if (!id || offline || !/^[A-Za-z0-9_-]{1,160}$/.test(id)) return;
    let active = true, polling = false; const epoch = generation.current;
    const load = async () => {
      if (!active || epoch !== generation.current || polling || locked.current || (current.current?.phase === 'finished' && !current.current.rematchEnabled)) return;
      polling = true;
      const controller = new AbortController(); poll.current = controller;
      let timedOut = false;
      const timeout = setTimeout(() => { timedOut = true; controller.abort(); }, 15000);
      try { const next = await api('games/music/' + id, undefined, 'GET', controller.signal); if (active && epoch === generation.current && !controller.signal.aborted) { accept(next); setError(''); } }
      catch (e) { if (active && epoch === generation.current && (timedOut || !controller.signal.aborted) && !recoverExpired(e)) setError(timedOut ? '连接超时，请重试' : (e as Error).message); }
      finally { clearTimeout(timeout); polling = false; }
    };
    const resume = () => { if (!document.hidden) void load(); };
    void load(); const timer = setInterval(() => { if (!document.hidden) void load(); }, 1200);
    document.addEventListener('visibilitychange', resume);
    return () => { active = false; clearInterval(timer); document.removeEventListener('visibilitychange', resume); poll.current?.abort(); };
  }, [id, account, offline, reload]);
  const artKey = game?.kind === 'guess' && game.round > 0 && !['waiting', 'lobby', 'finished'].includes(game.phase) ? game.gameId + '/' + (game.matchNumber ?? 1) + '/' + game.round : '';
  useEffect(() => {
    setPrepared(''); setArtError(''); source.current = null;
    if (!artKey) return;
    let active = true, url = ''; const epoch = generation.current, controller = new AbortController();
    (async () => {
      try {
        const blob = await binaryRequest('games/music/' + encodeURIComponent(game.gameId) + '/artwork?source=full&round=' + game.round + '&expectedMatch=' + (game.matchNumber ?? 1), controller.signal);
        url = URL.createObjectURL(blob); const image = new Image();
        await new Promise<void>((resolve, reject) => { image.onload = () => resolve(); image.onerror = () => reject(new Error('曲绘加载失败，请重试')); image.src = url; });
        if (active && epoch === generation.current) { source.current = { key: artKey, image }; setPrepared(artKey); }
      } catch (e) { if (active && epoch === generation.current && (e as Error).name !== 'AbortError' && !recoverExpired(e)) setArtError((e as Error).message); }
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
  useEffect(() => { setAnswer(''); setSymbol(''); setSlot(1); }, [game?.gameId, game?.matchNumber, game?.round]);
  useEffect(() => setConfirmLeave(false), [game?.gameId, game?.matchNumber]);
  const create = () => perform('games/music', {
    kind, mode: ({ 单人: 'single', 公开匹配: 'public', 多人房间: 'room' } as Record<string, string>)[mode],
    songCount: kind === 'guess' ? 5 : mode === '公开匹配' ? 10 : count, maxPlayers, waitForArtwork: true,
    ...(kind === 'guess' ? { scopes: selectedScopes } : {}),
    ...(mode === '多人房间' ? { rematchEnabled: true } : {}),
  });
  const canLeave = !!game && (game.phase !== 'finished' || game.rematchEnabled);
  const back = () => {
    if (canLeave) setConfirmLeave(true);
    else { if (game?.phase === 'finished') reset(); go('more'); }
  };
  const leave = async () => {
    setConfirmLeave(false);
    const response = await action('leave');
    if (!response) return;
    if (['loading', 'playing', 'round_result'].includes(game.phase) && response.phase === 'finished') {
      const result = { ...response, rematchEnabled: false, leftByViewer: true };
      current.current = result;
      setGame(result);
      localWrite(storageKey, null);
    } else reset();
  };
  const seconds = Math.max(0, Math.ceil(((game?.deadlineAtEpochMs || tick + offset.current) - tick - offset.current) / 1000));
  const title = kind === 'guess' ? '猜曲绘' : '开字母';
  return <section className="page music-game"><PageHeader title={title} onBack={back} />{error && <p role="alert" className="error">{error}</p>}
    {!id ? <>
      <Tabs values={['单人', '公开匹配', '多人房间']} value={mode} onChange={setMode} />
      {mode === '多人房间' && <section className="card"><form className="music-answer" onSubmit={e => { e.preventDefault(); if (/^\d{6}$/.test(code)) void perform('games/music/join/' + code, { waitForArtwork: true, rematchEnabled: true }); }}>
        <input aria-label="房间号" placeholder="6 位房间号" value={code} inputMode="numeric" maxLength={6} onChange={e => setCode(e.target.value.replace(/\D/g, ''))} />
        <button className="button outline" disabled={busy || offline || !/^\d{6}$/.test(code)}>加入房间</button>
      </form></section>}
      {kind === 'guess' && <button className="button outline" onClick={() => setScopeDraft(selectedScopes)}>选曲范围 · {selectedScopes.length ? '已选 ' + selectedScopes.length + ' 项' : '不限'}</button>}
      {kind === 'letter' && <div className="stack">
        {mode !== '公开匹配' && <label className="field"><span>曲目数量</span><select value={count} onChange={e => setCount(Number(e.target.value))}>{songCounts.map(n => <option key={n}>{n}</option>)}</select></label>}
        <button className="text-button" onClick={() => {
          const saved = localRead(defaultCountKey, 10);
          setDefaultDraft(songCounts.includes(saved) ? saved : 10);
        }}>设置默认曲目数</button>
      </div>}
      {mode === '多人房间' && <label className="field"><span>人数上限</span><select value={maxPlayers} onChange={e => setMaxPlayers(Number(e.target.value))}>{[2, 3, 4, 5, 6, 7, 8].map(n => <option key={n}>{n}</option>)}</select></label>}
      <button className="button primary" disabled={busy || offline} onClick={create}>{busy ? '正在准备…' : mode === '多人房间' ? '创建房间' : mode === '公开匹配' ? '开始匹配' : '开始游戏'}</button>
    </> : !game ? error || offline ? <section className="card"><button className="button primary" disabled={offline} onClick={() => { setError(''); setReload(v => v + 1); }}>重试</button><button className="text-button" onClick={reset}>返回大厅</button></section> : <Loading /> : <>
      <div className="section-heading"><strong>{game.roomCode ? '房间 ' + game.roomCode : game.phase === 'waiting' ? '正在匹配' : '第 ' + game.round + ' / ' + game.totalRounds + ' 回合'}</strong>{game.deadlineAtEpochMs && <strong className="accent">{seconds}s</strong>}</div>
      <div className="music-players">{game.players?.map((p: any) => <div className="card" key={p.seat}><Avatar avatar={p.avatar} name={p.nickname} /><span><SponsorNickname name={p.nickname} sponsorHighlight={p.sponsorHighlight} />{p.isMe ? ' · 我' : ''}{!p.active ? ' · 已退出' : ''}</span><strong className="accent">{p.score}</strong></div>)}</div>
      {game.phase === 'waiting' ? <Loading text="正在寻找另一位玩家…" /> : game.phase === 'lobby' ? game.isHost ? <button className="button primary" disabled={busy || game.players.length < 2} onClick={() => action('start')}>开始游戏</button> : <p>等待房主开始</p> : <>
        {kind === 'guess' && game.phase !== 'finished' && <div className="card music-art">{artError ? <><p role="alert">{artError}</p><button className="text-button" onClick={() => setArtRetry(v => v + 1)}>重试曲绘</button></> : prepared !== artKey || hidden ? <Loading text={game.artworkReady ? '等待其他玩家加载曲绘' : '正在加载曲绘'} /> : <canvas ref={canvas} width="720" height="405" role="img" aria-label={game.phase === 'playing' || game.phase === 'loading' ? '本轮曲绘局部线索' : '本轮完整曲绘'} />}</div>}
        {kind === 'letter' && <div className="music-puzzles">{game.puzzles?.map((p: any) => <button className={'card ' + (p.slot === slot ? 'selected' : '')} key={p.slot} disabled={game.phase !== 'playing' || p.answer != null} onClick={() => setSlot(p.slot)}><span className="muted">{p.slot}</span><strong>{p.answer || p.masked}</strong>{p.solvedBy && <small><SponsorNickname name={p.solvedBy} sponsorHighlight={p.solverSponsorHighlight} /></small>}</button>)}</div>}
        {game.phase === 'playing' && kind === 'letter' && <form className="music-answer" onSubmit={e => { e.preventDefault(); void action('reveal', symbol).then(r => { if (r) setSymbol(''); }); }}><input aria-label="翻开字符" placeholder="字母、数字、汉字或符号" value={symbol} onChange={e => setSymbol(e.target.value)} /><button className="button outline" disabled={busy || [...symbol.trim()].length !== 1}>翻开</button><button type="button" className="text-button" disabled={busy} onClick={() => action('hint')}>提示</button></form>}
        {game.phase === 'playing' && <form className="music-answer" onSubmit={e => { e.preventDefault(); void action('answer', answer, kind === 'letter' ? slot : undefined).then(r => { if (r?.feedback?.startsWith('答对了')) setAnswer(''); }); }}><input aria-label="曲名或别名" placeholder={kind === 'letter' ? '第 ' + slot + ' 题 · 曲名或别名' : '曲名或别名'} value={answer} maxLength={200} onChange={e => setAnswer(e.target.value)} /><button className="button primary" disabled={busy || !answer.trim()}>提交答案</button></form>}
        {game.feedback && <p role="status">{game.feedback}</p>}
        {game.phase === 'round_result' && <section className="card"><h2>{game.puzzles?.[game.round - 1]?.answer || '本轮结束'}</h2>{(game.mode !== 'room' || game.isHost) ? <button className="button primary" disabled={busy || game.myRoundReady} onClick={() => action('next')}>{game.myRoundReady ? '等待其他玩家确认' : '下一回合'}</button> : <p>等待房主进入下一回合</p>}</section>}
        {game.phase === 'finished' && <section className="card stack"><h2>游戏结束</h2>{kind === 'guess' && game.puzzles?.map((p: any) => <p key={p.slot}>{p.slot} · {p.answer || '未揭晓'}</p>)}
          {game.rematchEnabled ? game.isHost ?
            <button className="button primary" disabled={busy || offline} onClick={() => void action('rematch')}>开始下一局</button> : <p>等待房主开始下一局</p> :
            <button className="button primary" onClick={reset}>{game.leftByViewer ? '返回大厅' : '再来一局'}</button>}
        </section>}
      </>}{canLeave && <button className="text-button" disabled={busy || offline} onClick={() => setConfirmLeave(true)}>退出游戏</button>}
    </>}
    {confirmLeave && <Confirm title="退出游戏？" body="退出后将离开当前对局，已提交的作答会保留。" onClose={() => setConfirmLeave(false)} onConfirm={() => void leave()} />}
    {defaultDraft != null && <Modal title="默认曲目数量" onClose={() => setDefaultDraft(null)}>
      <label className="field"><span>曲目数量</span><select value={defaultDraft} onChange={e => setDefaultDraft(Number(e.target.value))}>{songCounts.map(n => <option key={n}>{n}</option>)}</select></label>
      <div className="modal-actions"><button className="button primary" onClick={() => { localWrite(defaultCountKey, defaultDraft); setCount(defaultDraft); setDefaultDraft(null); }}>保存</button></div>
    </Modal>}
    {scopeDraft && <Modal title="选曲范围" onClose={() => setScopeDraft(null)} wide>
      <div className="stack">
        <button className={'chip ' + (!scopeDraft.length ? 'selected' : '')} aria-pressed={!scopeDraft.length} onClick={() => setScopeDraft([])}>不限</button>
        {scopeList ? [true, false].map(isMain => {
          const group = scopeList.filter(scope => scope.isMain === isMain);
          return group.length > 0 && <section key={String(isMain)}><h3>{isMain ? '主线章节' : '精选集'}</h3><div className="song-tag-filter">
            {group.map(scope => <button key={scope.id} className={'chip ' + (scopeDraft.includes(scope.id) ? 'selected' : '')} aria-pressed={scopeDraft.includes(scope.id)} onClick={() => setScopeDraft(scopeDraft.includes(scope.id) ? scopeDraft.filter(id => id !== scope.id) : [...scopeDraft, scope.id])}>{labelScope(scope.id)} · {scope.songCount}</button>)}
          </div></section>;
        }) : scopeError || offline ? <div role="status"><p>{scopeError || '联网后可加载选曲范围'}</p><button className="text-button" disabled={offline} onClick={() => setScopeAttempt(n => n + 1)}>重试</button></div> : <Loading />}
        {scopeDraft.length > 0 && <p className="muted small">限定范围的胜场不计入排行榜</p>}
      </div>
      <div className="modal-actions"><button className="button primary" onClick={() => { setSelectedScopes(scopeDraft); setScopeDraft(null); }}>应用</button></div>
    </Modal>}
  </section>;
}
