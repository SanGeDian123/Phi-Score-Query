import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Image as ImageIcon, Info, Plus, RefreshCw, Search, ThumbsDown, ThumbsUp } from 'lucide-react';
import { api, binaryRequest } from './api';
import { usePSQ } from './state';
import { readCache, writeCache } from './storage';
import { Empty, ImageViewer, Loading, Modal, PageHeader, Tabs } from './components';
import { fmt } from './core';
import './chart-tags.css';

export type Dimension = { id: string; name: string };
export type ChartTag = { id: string; name: string; description: string; weights: Record<string, number>; active: boolean };
export type TagCatalog = { version: number; dataVersion: number; dimensions: Dimension[]; tags: ChartTag[] };
export type Tally = { songId: string; difficulty: string; tagId: string; agree: number; disagree: number; mine: number };
export type TagSummary = { version: number; dataVersion: number; items: Tally[] };
import { axisCharts, analysisImageKey, identifiedTags, rankedTags, tagEmptyMessage, radarScale, type Analysis, type AnalysisAxis, type AnalysisChart } from './analysis-model';
import { useContentMotion } from './motion';
export type { Analysis, AnalysisAxis } from './analysis-model';
const Context = createContext<{ catalog: TagCatalog | null; summary: TagSummary | null; available: boolean; refresh: () => Promise<void> }>({ catalog: null, summary: null, available: true, refresh: async () => {} });
export const useTags = () => useContext(Context);
export function ChartTagProvider({ children }: { children: ReactNode }) {
  const { account, timeRewind } = usePSQ();
  const [catalog, setCatalog] = useState<TagCatalog | null>(null), [summary, setSummary] = useState<TagSummary | null>(null), [available, setAvailable] = useState(true);
  const owner = useRef(account); owner.current = account;
  const refresh = useCallback(async () => {
    if (!account || timeRewind || !navigator.onLine) return;
    const results = await Promise.allSettled([api<TagCatalog>('chart-tags/catalog'), api<TagSummary>('chart-tags/summary')]);
    if (owner.current !== account) return;
    if (results[0].status === 'fulfilled' && results[1].status === 'fulfilled') {
      const c = results[0].value, s = results[1].value;
      if (c.version !== s.version) return; // Retry next refresh rather than combine different taxonomy snapshots.
      setCatalog(c); setSummary(s); setAvailable(true);
      await Promise.all([writeCache('tag-catalog:' + account, c), writeCache('tag-summary:' + account, s)]);
    } else if (results.some(r => r.status === 'rejected' && r.reason?.status === 404)) setAvailable(false);
  }, [account, timeRewind]);
  useEffect(() => {
    let cancelled = false; setCatalog(null); setSummary(null); setAvailable(true);
    if (account) Promise.all([readCache<TagCatalog>('tag-catalog:' + account), readCache<TagSummary>('tag-summary:' + account)]).then(async ([c, s]) => {
      if (cancelled) return; if (c && s && c.version === s.version) { setCatalog(c); setSummary(s); } await refresh();
    });
    const visible = () => { if (document.visibilityState === 'visible') void refresh(); };
    window.addEventListener('online', visible); document.addEventListener('visibilitychange', visible);
    return () => { cancelled = true; window.removeEventListener('online', visible); document.removeEventListener('visibilitychange', visible); };
  }, [account, refresh]);
  return <Context.Provider value={{ catalog, summary, available, refresh }}>{children}</Context.Provider>;
}

export function ChartTags({ songId, difficulty }: { songId: string; difficulty: string }) {
  const { account, offline, timeRewind, notify } = usePSQ(), { catalog, summary, available, refresh } = useTags();
  const [items, setItems] = useState<Tally[]>([]), [open, setOpen] = useState(false), [search, setSearch] = useState(''), [busy, setBusy] = useState(false), [error, setError] = useState(''), [proposal, setProposal] = useState(false), [name, setName] = useState(''), [dimension, setDimension] = useState(''), [definition, setDefinition] = useState<ChartTag | null>(null);
  const owner = useRef(account); owner.current = account;
  useEffect(() => { setItems([]); setOpen(false); setError(''); }, [songId, difficulty, account, timeRewind]);
  useEffect(() => {
    let cancelled = false; const key = 'chart-votes:' + songId + ':' + difficulty + ':' + account;
    if (!timeRewind && account) readCache<Tally[]>(key).then(async cached => {
      if (cancelled) return; if (cached) setItems(cached);
      try { const data = await api<TagSummary>('chart-tags/chart?song_id=' + encodeURIComponent(songId) + '&difficulty=' + difficulty); if (!cancelled) { setItems(data.items); await writeCache(key, data.items); } }
      catch (e) { if (!cancelled && (e as any).status !== 404) setError((e as Error).message); }
    });
    return () => { cancelled = true; };
  }, [songId, difficulty, account, timeRewind, summary?.dataVersion]);
  const visibleItems = items.length ? items : summary?.items.filter(t => t.songId === songId && t.difficulty === difficulty) || [];
  const byId = new Map(visibleItems.map(t => [t.tagId, t]));
  const active = catalog?.tags.filter(t => t.active) || [];
  const vote = async (tagId: string, value: number) => {
    setBusy(true); setError('');
    try {
      const data = await api<TagSummary>('chart-tags/vote', { songId, difficulty, tagId, value }, 'PUT');
      if (owner.current !== account) return;
      setItems(data.items.filter(t => t.difficulty === difficulty));
      await writeCache('chart-votes:' + songId + ':' + difficulty + ':' + account, data.items.filter(t => t.difficulty === difficulty));
      await refresh();
    } catch (e) { setError((e as Error).message); } finally { setBusy(false); }
  };
  const submit = async () => {
    setBusy(true); setError('');
    try { await api('chart-tags/proposals', { songId, difficulty, name: name.trim(), dimensionId: dimension || catalog?.dimensions[0]?.id }); setProposal(false); setName(''); notify('标签已提交审核'); }
    catch (e) { setError((e as Error).message); } finally { setBusy(false); }
  };
  if (timeRewind || !available) return null;
  return <div className="chart-tag-section"><div className="chart-tag-chips">{active.filter(t => (byId.get(t.id)?.agree || 0) > (byId.get(t.id)?.disagree || 0)).map(t => <button className="chip" title={t.description} key={t.id} onClick={() => setOpen(true)}>{t.name}<span className="muted">{byId.get(t.id)!.agree - byId.get(t.id)!.disagree}</span></button>)}<button className="text-button" disabled={!catalog} onClick={() => setOpen(true)} aria-label={'补充 ' + difficulty + ' 谱面标签'}><Plus size={16} />谱面标签</button></div>
    {open && !proposal && !definition && catalog && <Modal title={difficulty + ' 谱面标签'} dismissDisabled={busy} onClose={() => { if (!busy) setOpen(false); }} wide><div className="search-field"><Search size={18} /><input aria-label="搜索标签" value={search} onChange={e => setSearch(e.target.value)} /></div>{offline && <p role="status">离线查看</p>}{error && <p className="error" role="alert">{error}</p>}
      <div className="tag-vote-list">{catalog.dimensions.map(d => { const tags = active.filter(t => t.weights[d.id] && t.name.includes(search)); return !!tags.length && <section key={d.id}><h3>{d.name}</h3>{tags.map(t => { const tally = byId.get(t.id), mine = tally?.mine || 0; return <div className="tag-vote-row" key={t.id}><span><strong>{t.name}</strong><button className="icon-button" title={t.description} onClick={() => setDefinition(t)} aria-label={t.name + '定义'}><Info size={14} /></button></span><div><button aria-label={'赞成 ' + t.name} aria-pressed={mine === 1} className={'chip ' + (mine === 1 ? 'selected' : '')} disabled={busy || offline} onClick={() => vote(t.id, mine === 1 ? 0 : 1)}><ThumbsUp size={15} />{tally?.agree || 0}</button><button aria-label={'反对 ' + t.name} aria-pressed={mine === -1} className={'chip ' + (mine === -1 ? 'selected' : '')} disabled={busy || offline} onClick={() => vote(t.id, mine === -1 ? 0 : -1)}><ThumbsDown size={15} />{tally?.disagree || 0}</button></div></div>; })}</section>; })}</div>
      <button className="button outline" disabled={busy || offline} onClick={() => setProposal(true)}><Plus size={16} />新增标签</button>
    </Modal>}
    {proposal && catalog && <Modal title="新增标签" dismissDisabled={busy} onClose={() => { if (!busy) setProposal(false); }}><label className="field"><span>标签名称</span><input maxLength={24} value={name} onChange={e => setName(e.target.value)} /></label><label className="field"><span>建议归属</span><select value={dimension || catalog.dimensions[0]?.id} onChange={e => setDimension(e.target.value)}>{catalog.dimensions.map(d => <option key={d.id} value={d.id}>{d.name}</option>)}</select></label>{error && <p role="alert" className="error">{error}</p>}<div className="modal-actions"><button className="button primary" disabled={busy || offline || !name.trim()} onClick={submit}>提交审核</button></div></Modal>}
    {definition && <Modal title={definition.name} onClose={() => setDefinition(null)}><p>{definition.description}</p></Modal>}
  </div>;
}

export function AbilityRadar({ axes, max }: { axes: AnalysisAxis[]; max: number }) {
  const [mode, setMode] = useState('倾向'), scale = radarScale(axes, mode === '倾向', max);
  const n = axes.length, point = (i: number, ratio: number) => { const angle = -Math.PI / 2 + i * Math.PI * 2 / n; return [200 + Math.cos(angle) * 122 * ratio, 185 + Math.sin(angle) * 122 * ratio]; };
  if (n < 3 || n > 8) return null;
  const values = axes.map((a, i) => a.score != null && Number.isFinite(a.score) ? point(i, scale.ratio(a.score)) : null);
  return <><div className="section-heading"><h2>能力分布</h2><Tabs values={['倾向', '实力']} value={mode} onChange={setMode} /></div><svg className="ability-radar" viewBox="0 0 400 380" role="img" aria-label={axes.map(a => a.name + ' ' + (a.score == null ? '暂无数据' : fmt(a.score) + (a.preliminary ? ' 初步结果' : ''))).join('，')}>
    {[.25, .5, .75, 1].map(r => <polygon key={r} points={axes.map((_, i) => point(i, r).join(',')).join(' ')} className={'radar-grid' + (scale.relative && r === .5 ? ' radar-reference' : '')} />)}
    {axes.map((a, i) => { const p = point(i, 1), label = point(i, 1.29); const chunks = a.name.match(/.{1,4}/gu) || []; const lines = chunks.slice(0, 2).map((text, index) => index === 1 && chunks.length > 2 ? text.slice(0, 3) + '…' : text); return <g key={a.id}><title>{a.name}</title><line x1="200" y1="185" x2={p[0]} y2={p[1]} className="radar-grid" /><text x={label[0]} y={label[1] - 4} textAnchor="middle">{lines.map((text, j) => <tspan key={j} x={label[0]} dy={j === 0 ? -(lines.length - 1) * 15 : 15}>{text}</tspan>)}<tspan x={label[0]} dy="19" className="radar-number">{a.score == null ? '—' : fmt(a.score, 2)}</tspan></text></g>; })}
    {values.every(Boolean) ? <polygon points={values.map(p => p!.join(',')).join(' ')} className="radar-area" /> : values.map((p, i) => p && values[(i + 1) % n] ? <line key={i} x1={p[0]} y1={p[1]} x2={values[(i + 1) % n]![0]} y2={values[(i + 1) % n]![1]} className="radar-outline" /> : null)}
    {axes.map((a, i) => { const p = values[i]; return p && <circle key={a.id} cx={p[0]} cy={p[1]} r="4" className={'radar-point ' + (a.preliminary ? 'preliminary' : '')}><title>{a.name + ' ' + fmt(a.score)}</title></circle>; })}
  </svg></>;
}
function AnalysisTerms({ data, open }: { data: Analysis; open: (chart: AnalysisChart) => void }) {
  const samples = identifiedTags(data), strong = rankedTags(data, true), weak = rankedTags(data, false);
  const hasRankings = strong.length > 0 || weak.length > 0;
  const [showSamples, setShowSamples] = useState(false), [selectedId, setSelectedId] = useState<string | null>(null);
  const selected = samples.find(tag => tag.id === selectedId);

  return <section className="card">
    {hasRankings ? <div className="analysis-terms">
      {([{ title: '擅长词条', tags: strong }, { title: '薄弱词条', tags: weak }]).map(({ title, tags }) =>
        <div key={title}><h2>{title}</h2>
          {tags.map(tag => <button className="analysis-chart analysis-term" key={tag.id} onClick={() => setSelectedId(tag.id)}>
            <span><strong>{tag.name}</strong></span>
            <strong className="accent">{tag.rankingScore > 0 ? '+' : ''}{fmt(tag.rankingScore, 2)} RKS</strong>
          </button>)}
          {!tags.length && <p className="muted small">暂无符合条件的词条</p>}
        </div>)}
    </div> : <p>{data.tagStatus ? tagEmptyMessage(data.tagStatus) : samples.length ? '暂无可比较的词条' : tagEmptyMessage()}</p>}
    {data.tagStatus === 'no_tags' && data.tagSuggestions?.[0] &&
      <button className="text-button" onClick={() => open(data.tagSuggestions![0])}>添加谱面标签</button>}
    {hasRankings && <button className="text-button" aria-expanded={showSamples} onClick={() => setShowSamples(value => !value)}>
      {showSamples ? '收起样本词条' : '查看样本词条'}
    </button>}
    {samples.length > 0 && (!hasRankings || showSamples) &&
      <div className="chart-tag-chips">{samples.map(tag =>
        <button className="chip" key={tag.id} onClick={() => setSelectedId(tag.id)}>{tag.name}</button>)}</div>}
    {selected && <Modal title={selected.name} onClose={() => setSelectedId(null)}>
      <p>等效 RKS · {fmt(selected.score, 2)}</p>
      {selected.preliminary && <p className="muted small">证据不足</p>}
      {selected.representatives?.map(chart => <button className="analysis-chart" key={chart.songId + chart.difficulty}
        onClick={() => { setSelectedId(null); open(chart); }}>
        <span>{chart.songName}<b className={'difficulty-text ' + chart.difficulty}>{chart.difficulty}</b></span>
        <strong>{fmt(chart.rks, 2)} RKS</strong>
      </button>)}
    </Modal>}
  </section>;
}
function AxisCard({ axis, open }: { axis: AnalysisAxis; open: (chart: AnalysisChart) => void }) {
  const [expanded, setExpanded] = useState(false), charts = axisCharts(axis);
  const extra = charts.filter(chart => !axis.representatives.some(r => r.songId === chart.songId && r.difficulty === chart.difficulty));
  const visible = expanded ? [...axis.representatives, ...extra] : axis.representatives;
  return <section className="card"><div className="section-heading"><h3>{axis.name}</h3><strong className="accent">{fmt(axis.score)}</strong></div><p className="muted small">{axis.sampleCount} 张谱面{axis.preliminary && axis.score != null ? ' · 初步结果' : ''}</p>{!visible.length && <p className="muted small">暂无代表谱面</p>}{visible.map(r => <button className="analysis-chart" key={r.songId + r.difficulty} onClick={() => open(r)}><span>{r.songName}<b className={'difficulty-text ' + r.difficulty}>{r.difficulty}</b></span><strong>{fmt(r.rks)}</strong></button>)}{extra.length > 0 && <button className="text-button" aria-expanded={expanded} onClick={() => setExpanded(v => !v)}>{expanded ? '收起' : '展开全部（' + charts.length + '）'}</button>}</section>;
}
export function ComprehensiveAnalysis({ go }: { go: (route: string) => void }) {
  const { account, snapshot, offline } = usePSQ(), { catalog, summary, available } = useTags();
  const [data, setData] = useState<Analysis | null>(null), [loading, setLoading] = useState(false), [error, setError] = useState(''), [info, setInfo] = useState(false), [retry, setRetry] = useState(0), [cached, setCached] = useState(false);
  const [picture, setPicture] = useState<{ key: string; blob: Blob } | null>(null), [imageBusy, setImageBusy] = useState(false), [viewer, setViewer] = useState(false);
  const imageKey = analysisImageKey(account, data), imageOwner = useRef(imageKey), imageRequest = useRef<AbortController | null>(null); imageOwner.current = imageKey;
  const pictureBlob = picture?.key === imageKey ? picture.blob : null;
  useEffect(() => { setViewer(false); setImageBusy(false); setPicture(null); imageRequest.current?.abort(); let active = true; if (imageKey) readCache<Blob>('analysis-image:' + imageKey).then(blob => { if (active && blob) setPicture({ key: imageKey, blob }); }); return () => { active = false; imageRequest.current?.abort(); }; }, [imageKey]);
  useEffect(() => {
    let cancelled = false; setLoading(true); setError(''); setData(null); setCached(false);
    const key = 'comprehensive-analysis:' + account;
    readCache<Analysis>(key).then(async previous => {
      if (cancelled) return; if (previous) { setData(previous); setCached(true); }
      if (offline) { setLoading(false); if (!previous) setError('离线暂无分析缓存'); return; }
      try { const next = await api<Analysis>('analysis/comprehensive'); if (!cancelled) { setData(next); setCached(false); await writeCache(key, next); } }
      catch (e) { if (!cancelled) setError((e as any).status === 404 ? '请更新服务器以使用综合分析' : (e as Error).message); }
      finally { if (!cancelled) setLoading(false); }
    }); return () => { cancelled = true; };
  }, [account, snapshot?.cachedAt, catalog?.version, summary?.dataVersion, retry, offline]);
  const motion = useContentMotion<HTMLElement>(data ? imageKey : 'loading', '.analysis-section');
  const open = (r: AnalysisChart) => go('song/' + encodeURIComponent(r.songId) + '?difficulty=' + r.difficulty + '&from=analysis');
  const generate = async () => {
    if (pictureBlob) { setViewer(true); return; } if (!data || imageBusy) return;
    const key = imageKey; setImageBusy(true); setError(''); imageRequest.current = new AbortController();
    try {
      if (offline) throw new Error('离线暂无分析图片缓存');
      const query = new URLSearchParams({ format: 'png', width: '2048', version: String(data.version), data_version: String(data.dataVersion), algorithm_version: data.algorithmVersion });
      if (data.saveUpdatedAt) query.set('save_updated_at', data.saveUpdatedAt);
      const blob = await binaryRequest('analysis/comprehensive/image?' + query, imageRequest.current.signal);
      if (imageOwner.current === key) { setPicture({ key, blob }); setViewer(true); await writeCache('analysis-image:' + key, blob); }
    } catch (e) { if ((e as Error).name !== 'AbortError' && imageOwner.current === key) setError((e as Error).message); }
    finally { if (imageOwner.current === key) setImageBusy(false); }
  };
  const label = (ids: string[]) => data?.axes.filter(a => ids.includes(a.id)).map(a => a.name).join('、');
  return <section ref={motion} className="page"><PageHeader title="综合分析" onBack={() => go('more')} /><div className="section-heading"><span className="muted small">{data ? '已覆盖 ' + data.coveredCount + ' / ' + data.sampleCount + ' 张谱面' : ''}{cached ? ' · 缓存' : ''}</span><div className="button-row"><button className="icon-button" aria-label="分析方法" onClick={() => setInfo(true)}><Info size={19} /></button><button className="icon-button" aria-label="刷新分析" disabled={loading || offline} onClick={() => setRetry(v => v + 1)}><RefreshCw size={19} /></button></div></div>
    {loading && !data && <Loading />}{error && <p role="alert">{error}</p>}{!available && !data && !loading && <Empty title="综合分析尚未启用" />}
    {data && <><button className="button outline" onClick={generate} disabled={imageBusy}><ImageIcon size={18} />{imageBusy ? '正在生成…' : pictureBlob ? '查看图片' : '生成图片'}</button><div className="analysis-section card"><AbilityRadar axes={data.axes} max={data.axisMax} /></div><div className="analysis-section"><AnalysisTerms data={data} open={open} /></div>{!!data.strengths?.length && <p>相对优势 · {label(data.strengths)}</p>}{!!data.weaknesses?.length && <p>相对短板 · {label(data.weaknesses)}</p>}<div className="analysis-section analysis-axes">{data.axes.map(axis => <AxisCard key={axis.id} axis={axis} open={open} />)}</div></>}
    {viewer && pictureBlob && <ImageViewer blob={pictureBlob} title="Phigros 综合实力分析" onClose={() => setViewer(false)} />}
    {info && <Modal title="分析方法" onClose={() => setInfo(false)}><p>五维图使用当前存档最佳成绩中的不同谱面，按有效细分标签的可信度及维度映射累加贡献，再按该谱面的映射总量归一化。各维度仍为加权平均 RKS。参考谱面要求谱内占比至少 30%、达到主维权重的 60%，且该谱该维至少有两位不同支持者。主维谱优先，同档按单谱 RKS、谱内占比排序。可信度为（赞成－反对）÷（赞成＋反对＋2）。</p><p>细分词条从完整存档各取 RKS 最高的至多 5 张谱面，与本人定数差在 ±0.3 内的其他谱面比较，差值按可信度加权并向零收缩。每个词条至少需要 3 张样本、3 位不同支持者，且每张样本均有至少 3 张同难度对照。相对差值达到 +0.05 RKS 列入擅长，达到 −0.05 RKS 列入薄弱，各最多 3 项。点击词条可查看等效 RKS 和样本谱面。</p><p>倾向视图突出相对差异，实力视图从零起算。缺项不填零，不绘制完整填充多边形。结果来自最佳成绩记录。</p></Modal>}
  </section>;
}
