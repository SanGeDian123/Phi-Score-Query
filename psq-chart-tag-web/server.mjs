import { createServer } from 'node:http';
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = dirname(fileURLToPath(import.meta.url));
const files = new Map([
  ['', ['index.html', 'text/html; charset=utf-8']], ['app.js', ['app.js', 'text/javascript; charset=utf-8']],
  ['core.mjs', ['core.mjs', 'text/javascript; charset=utf-8']], ['style.css', ['style.css', 'text/css; charset=utf-8']],
  ['fonts/psq-hybrid.woff2', ['fonts/psq-hybrid.woff2', 'font/woff2']],
  ['fonts/psq-hybrid-latin.woff2', ['fonts/psq-hybrid-latin.woff2', 'font/woff2']],
]);
const defaults = { host: '127.0.0.1', port: 4177, basePath: '/internal/chart-tags-4f9e6a12b83d', upstream: 'https://api.plc-liangpi-cup.xyz' };
function problem(status, message) { return Object.assign(new Error(message), { status }); }
function json(res, status, value) { res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' }); res.end(JSON.stringify(value)); }
async function body(req) {
  if (!(req.headers['content-type'] || '').startsWith('application/json')) throw problem(415, '请求格式必须为 JSON');
  const chunks = []; let size = 0;
  for await (const chunk of req) { size += chunk.length; if (size > 16384) throw problem(413, '请求内容过大'); chunks.push(chunk); }
  try { return JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch { throw problem(400, '请求内容不是有效 JSON'); }
}
export function createTagServer(options = {}) {
  const config = { ...defaults, ...options };
  const upstream = new URL(config.upstream);
  if (!['http:', 'https:'].includes(upstream.protocol) || upstream.username || upstream.password || upstream.pathname !== '/' || upstream.search || upstream.hash) throw new Error('upstream 必须为 HTTP(S) 源站');
  const base = config.basePath.replace(/\/$/, '');
  if (!/^\/[a-zA-Z0-9/_-]+$/.test(base) || base.includes('//')) throw new Error('basePath 无效');
  if (!Number.isInteger(config.port) || config.port < 0 || config.port > 65535) throw new Error('port 无效');
  const visitorCookie = 'psq_chart_tag_visitor';
  const visitor = req => String(req.headers.cookie || '').split(';').map(v => v.trim()).find(v => v.startsWith(visitorCookie + '='))?.slice(visitorCookie.length + 1) || '';
  const writes = new Map();
  function limit(token) {
    const now = Date.now(), key = createHash('sha256').update(token).digest('hex');
    if (writes.size > 4096) for (const [k, v] of writes) if (v.until < now) writes.delete(k);
    const bucket = writes.get(key);
    if (bucket && bucket.until > now) { if (++bucket.count > 120) throw problem(429, '操作较频繁，请稍后再试'); }
    else { if (writes.size >= 10000) throw problem(503, '服务繁忙，请稍后再试'); writes.set(key, { until: now + 60000, count: 1 }); }
  }
  return createServer(async (req, res) => {
    res.setHeader('X-Content-Type-Options', 'nosniff'); res.setHeader('X-Robots-Tag', 'noindex, nofollow, noarchive');
    res.setHeader('Referrer-Policy', 'no-referrer'); res.setHeader('X-Frame-Options', 'DENY');
    res.setHeader('Content-Security-Policy', "default-src 'self'; script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'; img-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
    try {
      const url = new URL(req.url, 'http://localhost');
      if (["/health", base + '/api/health'].includes(url.pathname) && req.method === 'GET') return json(res, 200, { ok: true, service: 'psq-chart-tag-web', version: '1.1.0', public: true });
      if ((url.pathname === '/' || url.pathname === base) && req.method === 'GET') { res.writeHead(302, { Location: base + '/', 'Cache-Control': 'no-store' }); return res.end(); }
      if (!url.pathname.startsWith(base + '/')) throw problem(404, '页面不存在');
      const path = url.pathname.slice(base.length + 1);
      if (!path.startsWith('api/')) {
        if (!['GET', 'HEAD'].includes(req.method) || !files.has(path)) throw problem(404, '页面不存在');
        const [name, type] = files.get(path), bytes = await readFile(join(root, 'public', name));
        res.writeHead(200, { 'Content-Type': type, 'Cache-Control': name.startsWith('fonts/') ? 'public, max-age=2592000' : 'no-store' });
        return res.end(req.method === 'HEAD' ? undefined : bytes);
      }
      const token = visitor(req);
      if (token.length > 2048 || (token && !/^[A-Za-z0-9_.-]+$/.test(token))) throw problem(400, '匿名投票标识无效，请清除此站点 Cookie 后重试');
      const origin = req.headers.origin;
      const localOrigin = `http://${req.headers.host}`;
      if (origin && origin !== (config.origin || localOrigin)) throw problem(403, '请求来源不匹配');
      let route, payload, method = req.method;
      if (path === 'api/catalog' && req.method === 'GET') route = '/api/v2/chart-tags/catalog';
      else if (path === 'api/session' && req.method === 'GET') { route = '/api/v2/chart-tags/community/session'; method = 'POST'; }
      else if (path === 'api/library' && req.method === 'GET') route = '/api/v2/songs/catalog';
      else if (path === 'api/summary' && req.method === 'GET') route = '/api/v2/chart-tags/summary';
      else if (path === 'api/search' && req.method === 'GET') {
        const q = (url.searchParams.get('q') || '').trim(), offset = Number(url.searchParams.get('offset') || 0);
        if (!q || q.length > 128 || !Number.isInteger(offset) || offset < 0 || offset > 20000) throw problem(400, '搜索参数无效');
        route = '/api/v2/songs/search?' + new URLSearchParams({ q, limit: '100', offset: String(offset) });
      } else if (path === 'api/chart' && req.method === 'GET') {
        const songId = url.searchParams.get('song_id'), difficulty = url.searchParams.get('difficulty');
        if (!songId || songId.length > 256 || !['EZ', 'HD', 'IN', 'AT'].includes(difficulty)) throw problem(400, '请选择谱面');
        route = '/api/v2/chart-tags/community/chart?' + new URLSearchParams({ song_id: songId, difficulty });
      } else if (path === 'api/vote' && req.method === 'PUT') {
        payload = await body(req);
        if (!payload || typeof payload !== 'object' || Array.isArray(payload) || Object.keys(payload).some(k => !['songId', 'difficulty', 'tagId', 'value'].includes(k)) ||
          typeof payload.songId !== 'string' || !payload.songId || payload.songId.length > 256 || typeof payload.tagId !== 'string' || !payload.tagId || payload.tagId.length > 128 ||
          !['EZ', 'HD', 'IN', 'AT'].includes(payload.difficulty) || ![-1, 0, 1].includes(payload.value)) throw problem(400, '投票参数无效');
        route = '/api/v2/chart-tags/community/chart';
      } else if (path === 'api/proposals' && req.method === 'POST') {
        payload = await body(req);
        if (!payload || typeof payload !== 'object' || Array.isArray(payload) || Object.keys(payload).some(k => !['songId','difficulty','name','dimensionId'].includes(k)) ||
          typeof payload.songId !== 'string' || !payload.songId || payload.songId.length > 256 || !['EZ','HD','IN','AT'].includes(payload.difficulty) ||
          typeof payload.name !== 'string' || !payload.name.trim() || payload.name.length > 64 || typeof payload.dimensionId !== 'string' || !payload.dimensionId || payload.dimensionId.length > 128) throw problem(400, '标签申请参数无效');
        route = '/api/v2/chart-tags/community/proposals';
      } else throw problem(404, '接口不存在');
      if (['api/vote','api/chart','api/proposals'].includes(path)) {
        if (!token) throw problem(401, '浏览器未保存匿名投票标识，请允许此站点 Cookie 后刷新');
        if (payload) limit(token);
      }
      let response;
      try {
        response = await fetch(new URL(route, upstream), { method, headers: { ...(token ? { 'X-Chart-Tag-Visitor': token } : {}), Accept: 'application/json', ...(payload ? { 'Content-Type': 'application/json' } : {}) },
          ...(payload ? { body: JSON.stringify(payload) } : {}), signal: AbortSignal.timeout(20000), redirect: 'error', cache: 'no-store' });
        const data = await response.json();
        if (!response.ok) {
          const message = response.status === 404 && ['api/session','api/chart','api/vote','api/proposals'].includes(path) ? '请先升级配套后端，再使用匿名标注与标签申请' : data.detail || data.error || data.title || '服务请求失败';
          return json(res, response.status, { error: message });
        }
        if (path === 'api/session') {
          if (typeof data.token !== 'string' || data.token.length > 2048 || !/^[A-Za-z0-9_.-]+$/.test(data.token) || !Number.isInteger(data.expiresIn) || data.expiresIn <= 0 || data.expiresIn > 31622400) throw problem(502, '匿名投票服务返回异常');
          res.setHeader('Set-Cookie', `${visitorCookie}=${data.token}; Path=${base}/; Max-Age=${data.expiresIn}; HttpOnly; SameSite=Strict${config.origin?.startsWith('https:') ? '; Secure' : ''}`);
          return json(res, 200, { ready: true });
        }
        return json(res, 200, path === 'api/catalog' ? { catalog: data } : data);
      } catch { throw problem(502, '暂时无法连接 PSQ 服务，请重试'); }
    } catch (error) { if (!res.headersSent) json(res, error.status || 500, { error: error.status ? error.message : '服务暂时不可用' }); else res.end(); }
  });
}
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const at = process.argv.indexOf('--config');
  const config = at >= 0 ? JSON.parse(await readFile(resolve(process.argv[at + 1]), 'utf8')) : {};
  const settings = { ...defaults, ...config };
  const server = createTagServer(settings);
  server.listen(settings.port, settings.host, () => console.log(`PSQ 谱面标签: http://${settings.host}:${settings.port}${settings.basePath}/`));
}
