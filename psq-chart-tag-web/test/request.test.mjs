import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { after, before, test } from 'node:test';
import { requestJson } from '../public/core.mjs';

let server, origin, writes = 0;
before(async () => {
  server = createServer((req, res) => {
    if (req.method === 'PUT') writes++;
    if (req.url === '/headers') return;
    if (req.url === '/body') { res.writeHead(200, { 'Content-Type': 'application/json' }); res.write('{'); return; }
    res.writeHead(req.url === '/error' ? 503 : 200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(req.url === '/error' ? { error: '服务暂时不可用' } : { ok: true }));
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  origin = `http://127.0.0.1:${server.address().port}`;
});
after(async () => { server.closeAllConnections(); await new Promise(r => server.close(r)); });

test('request succeeds when AbortSignal.timeout is missing', async () => {
  const timeout = AbortSignal.timeout;
  try { AbortSignal.timeout = undefined; assert.deepEqual(await requestJson(origin + '/ok'), { ok: true }); }
  finally { AbortSignal.timeout = timeout; }
});
test('deadline covers delayed headers', async () => {
  await assert.rejects(requestJson(origin + '/headers', {}, 50), /请求超时，请重试/);
});
test('deadline covers a stalled response body without replaying writes', async () => {
  const previous = writes;
  await assert.rejects(requestJson(origin + '/body', { method: 'PUT' }, 80), /请求超时，请重试/);
  assert.equal(writes, previous + 1);
});
test('external cancellation is preserved', async () => {
  const controller = new AbortController(); controller.abort();
  await assert.rejects(requestJson(origin + '/ok', { signal: controller.signal }), { name: 'AbortError' });
});
test('HTTP error message and status stay available to the page', async () => {
  await assert.rejects(requestJson(origin + '/error'), e => e.status === 503 && e.message === '服务暂时不可用');
});
