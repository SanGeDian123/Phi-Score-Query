import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';

// Execute the application modules without starting Vinext or contacting PSQ.
async function moduleUrl(path, imports = {}) {
  let source = await readFile(new URL(path, import.meta.url), 'utf8');
  for (const [specifier, url] of Object.entries(imports)) {
    source = source.replace(`'${specifier}'`, `'${url}'`);
  }
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
  });
  return `data:text/javascript;base64,${Buffer.from(outputText).toString('base64')}`;
}

const serverUrl = await moduleUrl('../lib/psq-server.ts');
const server = await import(serverUrl);
const dashboard = await import(await moduleUrl('../app/api/dashboard/route.ts', {
  '@/lib/psq-server': serverUrl,
}));
const announcements = await import(await moduleUrl('../app/api/announcements/route.ts', {
  '@/lib/psq-server': serverUrl,
}));
const token = 'test-admin-token';
const request = () => new Request('http://localhost/api/dashboard', {
  headers: { 'X-Admin-Token': token },
});
const timeout = () => new DOMException('The operation was aborted due to timeout', 'TimeoutError');
const json = (value, status = 200) => Response.json(value, { status });

test('request timeout is 30 seconds and caller cancellation is preserved', async (t) => {
  const timeouts = [];
  const realTimeout = AbortSignal.timeout.bind(AbortSignal);
  t.mock.method(AbortSignal, 'timeout', (ms) => {
    timeouts.push(ms);
    return realTimeout(ms);
  });
  const controller = new AbortController();
  t.mock.method(globalThis, 'fetch', async (_url, init) => {
    assert.equal(init.cache, 'no-store');
    assert.equal(init.headers.get('X-Admin-Token'), token);
    controller.abort();
    assert.equal(init.signal.aborted, true);
    return json({ ok: true });
  });
  await server.fetchPsq('/api/v2/admin/dashboard', token, { signal: controller.signal });
  assert.deepEqual(timeouts, [30_000]);
});

test('a transient timeout is retried once with a fresh signal', async (t) => {
  const signals = [];
  t.mock.method(globalThis, 'fetch', async (_url, init) => {
    signals.push(init.signal);
    if (signals.length === 1) throw timeout();
    return json({ totalUsers: 42 });
  });
  assert.deepEqual(await server.fetchPsqJson('/api/v2/admin/dashboard', token), { totalUsers: 42 });
  assert.equal(signals.length, 2);
  assert.notEqual(signals[0], signals[1]);
});

test('timeouts while reading the body are also retried', async (t) => {
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async () => {
    calls += 1;
    return calls === 1
      ? new Response(new ReadableStream({ start(controller) { controller.error(timeout()); } }))
      : json({ items: [] });
  });
  assert.deepEqual(await server.fetchPsqJson('/api/v2/admin/announcements', token), { items: [] });
  assert.equal(calls, 2);
});

test('network errors and temporary gateway failures recover on retry', async (t) => {
  for (const failure of [new TypeError('fetch failed'), 408, 502, 503, 504]) {
    await t.test(String(failure), async (subtest) => {
      let calls = 0;
      subtest.mock.method(globalThis, 'fetch', async () => {
        calls += 1;
        if (calls > 1) return json({ ok: true });
        if (failure instanceof Error) throw failure;
        return new Response('temporary upstream failure', { status: failure });
      });
      assert.deepEqual(await server.fetchPsqJson('/api/v2/admin/dashboard', token), { ok: true });
      assert.equal(calls, 2);
    });
  }
});

test('repeated timeout stops after two attempts and returns a Chinese 504', async (t) => {
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async () => { calls += 1; throw timeout(); });
  const response = await dashboard.GET(request());
  assert.equal(calls, 2);
  assert.equal(response.status, 504);
  assert.equal(response.headers.get('Cache-Control'), 'no-store');
  assert.deepEqual(await response.json(), { error: '连接 PSQ 服务器超时，请稍后重试' });
});

test('authentication failures are not retried', async (t) => {
  for (const status of [401, 403]) {
    await t.test(String(status), async (subtest) => {
      let calls = 0;
      subtest.mock.method(globalThis, 'fetch', async () => {
        calls += 1;
        return json({ detail: '管理员令牌无效' }, status);
      });
      const response = await dashboard.GET(request());
      assert.equal(calls, 1);
      assert.equal(response.status, 401);
      assert.deepEqual(await response.json(), { error: '管理员令牌无效' });
    });
  }
});

test('invalid JSON is not retried', async (t) => {
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async () => { calls += 1; return new Response('{'); });
  await assert.rejects(server.fetchPsqJson('/api/v2/admin/dashboard', token), SyntaxError);
  assert.equal(calls, 1);
});

test('caller abort does not trigger a retry', async (t) => {
  const controller = new AbortController();
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async () => {
    calls += 1;
    controller.abort();
    throw timeout();
  });
  await assert.rejects(server.fetchPsqJson('/api/v2/admin/dashboard', token, controller.signal));
  assert.equal(calls, 1);
});

test('write requests are never automatically replayed', async (t) => {
  for (const method of ['POST', 'PUT', 'DELETE']) {
    await t.test(method, async (subtest) => {
      let calls = 0;
      subtest.mock.method(globalThis, 'fetch', async (_url, init) => {
        calls += 1;
        assert.equal(init.method, method);
        throw timeout();
      });
      await assert.rejects(server.fetchPsq('/api/v2/admin/announcements', token, {
        method, body: JSON.stringify({ title: 'test' }),
      }));
      assert.equal(calls, 1);
    });
  }
});

test('dashboard connects without depending on the legacy announcement endpoint', async (t) => {
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async (url) => {
    calls += 1;
    const parsed = new URL(url);
    assert.equal(parsed.pathname, '/api/v2/admin/dashboard');
    assert.equal(parsed.searchParams.get('timezone'), 'Asia/Shanghai');
    const today = parsed.searchParams.get('end');
    return json({
      timezone: 'Asia/Shanghai', totalUsers: 100,
      checkinTrend: [{ date: today, count: 5 }],
      userCountTrend: [{ date: today, totalUsers: 100 }],
      dau: [{ date: today, activeUsers: 20, activeIps: 15 }],
      httpTotals: [{ date: today, total: 80, serverErrorRate: 0.05 }],
    });
  });
  const response = await dashboard.GET(request());
  const data = await response.json();
  assert.equal(response.status, 200);
  assert.equal(calls, 1);
  assert.equal(data.totalUsers, 100);
  assert.equal(data.todayDau, 20);
  assert.equal(data.dailyActiveCheckinRate, 25);
  assert.equal(data.requestSuccessRate, 95);
});

test('announcement list independently recovers from timeout', async (t) => {
  let calls = 0;
  t.mock.method(globalThis, 'fetch', async (url) => {
    assert.equal(new URL(url).pathname, '/api/v2/admin/announcements');
    calls += 1;
    if (calls === 1) throw timeout();
    return json({ items: [] });
  });
  const response = await announcements.GET(request());
  assert.equal(response.status, 200);
  assert.deepEqual(await response.json(), { items: [] });
  assert.equal(calls, 2);
});

test('transport errors have a readable Chinese message', async () => {
  const response = server.apiError(new TypeError('fetch failed'));
  assert.equal(response.status, 502);
  assert.deepEqual(await response.json(), { error: '暂时无法连接 PSQ 服务器，请检查网络后重试' });
});
