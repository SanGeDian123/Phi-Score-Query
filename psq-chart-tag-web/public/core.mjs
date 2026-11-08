export const difficulties = ['EZ', 'HD', 'IN', 'AT'];
// Keep the deadline active while reading JSON; older WebKit has no AbortSignal.timeout.
export async function requestJson(url, init = {}, timeoutMs = 25000) {
  const controller = new AbortController(), external = init.signal;
  const cancel = () => controller.abort();
  if (external?.aborted) cancel();
  else external?.addEventListener('abort', cancel, { once: true });
  let timedOut = false;
  const timer = setTimeout(() => { timedOut = true; controller.abort(); }, timeoutMs);
  try {
    const response = await fetch(url, { ...init, signal: controller.signal });
    const result = await response.json();
    if (!response.ok) throw Object.assign(new Error(result.error || '请求失败'), { status: response.status });
    return result;
  } catch (error) {
    if (timedOut) throw new Error('请求超时，请重试');
    throw error;
  } finally {
    clearTimeout(timer);
    external?.removeEventListener('abort', cancel);
  }
}
export function constant(song, difficulty) { const c = song?.chartConstants?.[difficulty.toLowerCase()]; return Number.isFinite(c) && c > 0 ? c : null; }
export function chartKey(id, difficulty) { return JSON.stringify([id, difficulty]); }
export function effectiveCharts(summary, catalog) {
  const active = new Set(catalog.tags.filter(t => t.active).map(t => t.id)), result = new Set();
  for (const tally of summary?.items || []) if (active.has(tally.tagId) && tally.agree > tally.disagree) result.add(chartKey(tally.songId, tally.difficulty));
  return result;
}
export function filterSongs(songs, { query = '', difficulty = 'all', status = 'all', remoteIds = [], marked = new Set() } = {}) {
  const q = query.trim().toLowerCase(), aliases = new Set(remoteIds);
  return songs.filter(song => (!q || aliases.has(song.id) || [song.name, song.composer, song.id].some(v => String(v || '').toLowerCase().includes(q))) &&
    difficulties.some(d => constant(song, d) != null && (difficulty === 'all' || difficulty === d) && (status === 'all' || (status === 'marked') === marked.has(chartKey(song.id, d)))));
}
export function chartRows(items, songId, difficulty) { return items.filter(t => t.songId === songId && t.difficulty === difficulty); }
