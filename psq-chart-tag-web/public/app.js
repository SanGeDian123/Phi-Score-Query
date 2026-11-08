import { difficulties, constant, chartKey, effectiveCharts, filterSongs, chartRows, requestJson } from './core.mjs';
const $ = id => document.getElementById(id);
const state = { visitor: false, session: 0, mutation: 0, songs: [], catalog: null, summary: null, selected: null, items: [], query: '', remoteIds: [], status: 'all', difficulty: 'all', page: 0, loading: false, writing: false, refreshing: false, ready: true, connected: false };
let chartSequence = 0, searchSequence = 0, searchTimer, toastTimer;
function node(tag, className, text) { const e = document.createElement(tag); if (className) e.className = className; if (text != null) e.textContent = text; return e; }
function button(text, className, click) { const b = node('button', className, text); b.type = 'button'; b.addEventListener('click', click); return b; }
function toast(message) { clearTimeout(toastTimer); $('toast').textContent = message; $('toast').hidden = false; toastTimer = setTimeout(() => { $('toast').hidden = true; }, 2600); }
function error(message = '') { $('error-banner').textContent = message; $('error-banner').hidden = !message; }
function status(message, online = true) { $('sync-state').textContent = message; $('sync-state').className = online ? 'online' : 'offline'; }
async function api(path, payload, options = {}) {
  return requestJson('./api/' + path, { method: options.method || (payload ? 'PUT' : 'GET'), credentials: 'same-origin', headers: { ...(payload ? { 'Content-Type': 'application/json' } : {}) },
    ...(payload ? { body: JSON.stringify(payload) } : {}), cache: 'no-store', signal: options.signal });
}
function info(title, text) { $('info-title').textContent = title; $('info-text').textContent = text; $('info-dialog').showModal(); }
function selectedSong() { return state.songs.find(s => s.id === state.selected?.songId); }
function marked() { return effectiveCharts(state.summary, state.catalog); }
function matches() { return filterSongs(state.songs, { query: state.query, difficulty: state.difficulty, status: state.status, remoteIds: state.remoteIds, marked: marked() }); }
function chartMatches(song, d, m) { return constant(song, d) != null && (state.difficulty === 'all' || d === state.difficulty) && (state.status === 'all' || (state.status === 'marked') === m.has(chartKey(song.id, d))); }
function sequence() { const m = marked(); return matches().flatMap(s => difficulties.filter(d => chartMatches(s, d, m)).map(d => ({ songId: s.id, difficulty: d }))); }
function choice(song, d, marks = marked()) {
  const c = constant(song, d);
  if (c == null) { const absent = node('span', 'chart-choice absent', '—'); absent.setAttribute('aria-label', d + ' 无谱面'); return absent; }
  const b = button('', 'chart-choice ' + d, () => void openChart(song.id, d));
  b.append(node('small', '', d), node('span', '', c.toFixed(1)));
  b.setAttribute('aria-label', song.name + ' ' + d + ' ' + c.toFixed(1));
  const selected = state.selected?.songId === song.id && state.selected?.difficulty === d;
  b.classList.toggle('selected', selected); b.setAttribute('aria-pressed', String(selected));
  b.classList.toggle('marked', marks.has(chartKey(song.id, d)));
  return b;
}
function renderSongs() {
  if (!state.catalog) return;
  const songs = matches(), pages = Math.max(1, Math.ceil(songs.length / 24)); state.page = Math.max(0, Math.min(state.page, pages - 1));
  $('song-count').textContent = songs.length;
  const fragment = document.createDocumentFragment(), m = marked();
  for (const song of songs.slice(state.page * 24, state.page * 24 + 24)) {
    const row = node('div', 'song-row'), name = node('div');
    name.append(node('div', 'song-name', song.name), node('div', 'song-composer', song.composer || song.id)); row.append(name);
    for (const d of difficulties) { const b = choice(song, d, m); if (b.tagName === 'BUTTON' && !chartMatches(song, d, m)) b.disabled = true; row.append(b); }
    fragment.append(row);
  }
  if (!songs.length) fragment.append(node('div', 'empty', '没有符合条件的曲目'));
  $('song-list').replaceChildren(fragment); $('page-count').textContent = `${state.page + 1} / ${pages}`;
  $('previous-page').disabled = !state.page; $('next-page').disabled = state.page >= pages - 1;
  updateArrows();
}
function updateArrows() { const charts = sequence(), i = charts.findIndex(c => c.songId === state.selected?.songId && c.difficulty === state.selected?.difficulty); $('previous-chart').disabled = i <= 0; $('next-chart').disabled = charts.length === 0 || i >= charts.length - 1; }
function icon(kind) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg'); svg.setAttribute('viewBox', '0 0 24 24'); svg.setAttribute('fill', 'none'); svg.setAttribute('stroke', 'currentColor'); svg.setAttribute('stroke-width', '1.7'); svg.setAttribute('stroke-linecap', 'round'); svg.setAttribute('stroke-linejoin', 'round'); svg.setAttribute('aria-hidden', 'true');
  const p = document.createElementNS(svg.namespaceURI, 'path'); p.setAttribute('d', 'M7 10v11H3V10h4Zm0 0 5-8c2 0 2 2 1 7h6c2 0 3 1 2 3l-2 7c-.3 1.2-1 2-2 2H7'); svg.append(p); if (kind === 'down') svg.setAttribute('transform', 'rotate(180)'); return svg;
}
function renderTags() {
  if (!state.catalog || !state.selected) return;
  const q = $('tag-search').value.trim().toLowerCase(), dimension = $('dimension-filter').value;
  const tallies = new Map(state.items.map(t => [t.tagId, t])), tags = state.catalog.tags.filter(t => t.active && (!q || t.name.toLowerCase().includes(q)) && (dimension === 'all' || t.weights[dimension]));
  const fragment = document.createDocumentFragment();
  const disabled = state.loading || state.writing || !state.ready || !state.visitor || !navigator.onLine;
  $('new-tag').disabled = disabled;
  for (const tag of tags) {
    const tally = tallies.get(tag.id) || { agree: 0, disagree: 0, mine: 0 }, card = node('div', 'tag-row'), top = node('div', 'tag-top');
    card.classList.toggle('is-effective', tally.agree > tally.disagree);
    const name = button(tag.name, 'tag-name', () => void vote(tag, tally.mine === 1 ? 0 : 1)); name.disabled = disabled; name.title = '赞成 ' + tag.name;
    const definition = button('i', 'icon-button', () => info(tag.name, tag.description || '暂无定义')); definition.setAttribute('aria-label', tag.name + '定义'); top.append(name, definition);
    const votes = node('div', 'votes');
    for (const [kind, value, count, label] of [['up', 1, tally.agree, '赞成'], ['down', -1, tally.disagree, '反对']]) {
      const b = button('', 'vote ' + kind, () => void vote(tag, tally.mine === value ? 0 : value));
      b.append(icon(kind), node('span', '', count)); b.setAttribute('aria-label', label + ' ' + tag.name); b.setAttribute('aria-pressed', String(tally.mine === value)); b.title = tally.mine === value ? '撤回' + label : label; b.disabled = disabled; votes.append(b);
    }
    card.append(top, votes); fragment.append(card);
  }
  if (!tags.length) fragment.append(node('div', 'empty', '没有符合条件的标签'));
  $('tag-list').replaceChildren(fragment);
  const effective = state.catalog.tags.filter(t => t.active && (tallies.get(t.id)?.agree || 0) > (tallies.get(t.id)?.disagree || 0)).length;
  $('effective-count').textContent = state.loading ? '正在读取…' : `已标注 ${effective} 项`;
}
function renderDimensions() {
  const previous = $('dimension-filter').value;
  $('dimension-filter').replaceChildren(new Option('全部维度', 'all'), ...state.catalog.dimensions.map(d => new Option(d.name, d.id)));
  if ([...$('dimension-filter').options].some(o => o.value === previous)) $('dimension-filter').value = previous;
}
function renderChart() {
  const song = selectedSong(); $('chart-empty').hidden = !!song; $('chart-content').hidden = !song;
  if (!song) return;
  $('chart-title').textContent = song.name; $('chart-composer').textContent = song.composer || song.id;
  const marks = marked();
  $('chart-difficulties').replaceChildren(...difficulties.filter(d => constant(song, d) != null).map(d => choice(song, d, marks)));
  renderTags(); updateArrows();
}
async function openChart(songId, difficulty) {
  if (state.writing) return;
  state.selected = { songId, difficulty }; state.items = []; state.loading = true; $('workspace').classList.add('editing');
  renderSongs(); renderChart();
  await loadChart();
}
async function loadChart() {
  if (!state.selected) return;
  const selected = { ...state.selected }, seq = ++chartSequence, session = state.session;
  try {
    const data = await api('chart?' + new URLSearchParams({ song_id: selected.songId, difficulty: selected.difficulty }));
    if (seq !== chartSequence || session !== state.session) return;
    state.items = chartRows(data.items, selected.songId, selected.difficulty); state.ready = true; error(); status('已同步');
  } catch (e) { if (seq === chartSequence && session === state.session) { if ([401,404].includes(e.status)) state.ready = false; error(e.message); status('同步失败', false); } }
  finally { if (seq === chartSequence && session === state.session) { state.loading = false; renderTags(); } }
}
async function vote(tag, value) {
  if (state.writing || state.loading || !state.ready || !state.visitor || !navigator.onLine || !state.selected) return;
  const selected = { ...state.selected }, session = state.session; state.writing = true; state.mutation++; chartSequence++; renderTags();
  try {
    const data = await api('vote', { ...selected, tagId: tag.id, value });
    if (session !== state.session) return;
    state.items = chartRows(data.items, selected.songId, selected.difficulty);
    state.summary = { ...data, items: [...state.summary.items.filter(t => t.songId !== selected.songId), ...data.items.filter(t => t.agree > t.disagree)] };
    toast(value === 0 ? `已撤回「${tag.name}」的投票` : `已${value === 1 ? '赞成' : '反对'}「${tag.name}」`); error(); status('已同步');
    renderSongs(); renderChart();
  } catch (e) { if (session === state.session) { error(e.message); status('提交失败', false); } }
  finally { if (session === state.session) { state.writing = false; renderTags(); } }
}
async function refresh(library = false) {
  if (!state.connected || state.refreshing || state.writing || !navigator.onLine) return;
  const session = state.session, mutation = state.mutation; state.refreshing = true; $('refresh').disabled = true;
  try {
    const [tax, summary, songs] = await Promise.all([api('catalog'), api('summary'), library ? api('library') : null]);
    if (session !== state.session || mutation !== state.mutation || state.writing) return;
    if (tax.catalog.version !== summary.version) return;
    state.catalog = tax.catalog; state.summary = summary; if (songs) state.songs = songs.items;
    renderDimensions(); renderSongs(); renderChart();
    if (state.selected && !state.writing) await loadChart();
    else { error(); status('已同步'); }
  } catch (e) { if (session === state.session) { error(e.message); status('同步失败', false); } }
  finally { if (session === state.session) { state.refreshing = false; $('refresh').disabled = false; } }
}
async function start() {
  const session = ++state.session; $('retry-start').hidden = true; $('startup-message').textContent = '正在读取曲库…'; status('正在读取…');
  try {
    const [tax, library, summary] = await Promise.all([api('catalog'), api('library'), api('summary')]);
    if (session !== state.session) return;
    if (tax.catalog.version !== summary.version) throw new Error('词库正在更新，请重试');
    Object.assign(state, { connected: true, songs: library.items, catalog: tax.catalog, summary });
    $('workspace').hidden = false; $('startup').hidden = true; renderDimensions(); renderSongs(); renderChart();
    try { await api('session'); state.visitor = true; state.ready = true; error(); status('已同步'); if (state.selected) { state.loading = true; await loadChart(); } }
    catch (e) { state.visitor = false; error(e.message); status('仅浏览', false); }
    renderTags();
  } catch (e) { error(e.message); status('读取失败', false); $('retry-start').hidden = false; $('startup-message').textContent = '曲库读取失败'; }
}
$('retry-start').addEventListener('click', () => void start());
let proposalChart = null;
$('new-tag').addEventListener('click', () => {
  if (!state.selected || !state.visitor || !state.ready || state.writing || state.loading || !navigator.onLine) return;
  proposalChart = { ...state.selected };
  $('proposal-chart').textContent = selectedSong().name + ' · ' + proposalChart.difficulty;
  $('proposal-name').value = ''; $('proposal-error').textContent = '';
  $('proposal-dimension').replaceChildren(new Option('请选择维度', ''), ...state.catalog.dimensions.map(d => new Option(d.name, d.id)));
  $('proposal-dialog').showModal(); $('proposal-name').focus();
});
$('proposal-form').addEventListener('submit', async e => {
  e.preventDefault(); if (!proposalChart || state.writing || !state.visitor || !navigator.onLine) return;
  const name = $('proposal-name').value.trim(), dimensionId = $('proposal-dimension').value;
  if (!name || !dimensionId) return;
  state.writing = true; state.mutation++; chartSequence++; renderTags();
  $('proposal-submit').disabled = true; $('proposal-submit').textContent = '提交中…'; $('proposal-error').textContent = '';
  try {
    const result = await api('proposals', { ...proposalChart, name, dimensionId }, { method: 'POST' });
    if (result.status !== 'pending') throw new Error('申请状态异常，请重试');
    $('proposal-dialog').close(); toast('标签申请已提交，等待审核');
  } catch (e) { $('proposal-error').textContent = e.message; }
  finally { state.writing = false; $('proposal-submit').disabled = false; $('proposal-submit').textContent = '提交审核'; renderTags(); }
});
document.querySelectorAll('.close-dialog').forEach(b => b.addEventListener('click', () => b.closest('dialog').close()));
$('method').addEventListener('click', () => info('标注规则', '点击标签名称可快速赞成，再次点击已选投票可撤回。赞成数大于反对数的标签生效。\n\n投票标识保存在当前浏览器，清除 Cookie 或更换浏览器会视为另一位访客。撤回仅影响自己的票。\n\n新增标签须经后台审核，审核通过后计入你对目标谱面的赞成票。'));
$('refresh').addEventListener('click', async () => { if (!state.visitor) { try { await api('session'); state.visitor = true; state.ready = true; } catch (e) { error(e.message); } } await refresh(true); });
$('song-search').addEventListener('input', () => {
  state.query = $('song-search').value; state.remoteIds = []; state.page = 0; renderSongs(); clearTimeout(searchTimer); const q = state.query.trim(), seq = ++searchSequence, session = state.session;
  if (!q) return;
  searchTimer = setTimeout(async () => {
    try { let offset = 0, ids = []; do { const page = await api('search?' + new URLSearchParams({ q, offset })); if (seq !== searchSequence || session !== state.session) return; ids.push(...page.items.map(s => s.id)); if (!page.hasMore || !page.items.length) break; offset += page.items.length; } while (offset < state.songs.length); state.remoteIds = ids; renderSongs(); } catch (e) { if (seq === searchSequence && session === state.session) error(e.message); }
  }, 350);
});
$('difficulty-filter').addEventListener('change', () => { state.difficulty = $('difficulty-filter').value; state.page = 0; renderSongs(); });
$('status-filter').addEventListener('click', e => { const b = e.target.closest('button[data-status]'); if (!b) return; state.status = b.dataset.status; state.page = 0; $('status-filter').querySelectorAll('button').forEach(v => v.setAttribute('aria-pressed', String(v === b))); renderSongs(); });
$('tag-search').addEventListener('input', renderTags); $('dimension-filter').addEventListener('change', renderTags);
for (const [id, delta] of [['previous-page', -1], ['next-page', 1]]) $(id).addEventListener('click', () => { state.page += delta; renderSongs(); $('song-list').scrollTop = 0; });
for (const [id, delta] of [['previous-chart', -1], ['next-chart', 1]]) $(id).addEventListener('click', () => { if (state.writing) return; const charts = sequence(), i = charts.findIndex(c => c.songId === state.selected?.songId && c.difficulty === state.selected?.difficulty), next = charts[i + delta]; if (next) void openChart(next.songId, next.difficulty); });
$('back-to-songs').addEventListener('click', () => $('workspace').classList.remove('editing'));
window.addEventListener('offline', () => { status('离线', false); renderTags(); }); window.addEventListener('online', () => void refresh());
document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible') void refresh(); });
setInterval(() => { if (document.visibilityState === 'visible') void refresh(); }, 10000);

void start();
