// Run against a local build with PUPPETEER_MODULE and PUPPETEER_EXECUTABLE_PATH.
import { before, after, test } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdir, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { accountKey, sealSession } from '../server/session.mjs';
import { createMockBackend } from './mock-backend.mjs';

let browser, child, backend, base;
const session = { sessionToken: 'psq-local-test-game-recovery', accessToken: 'mock-access', accessExpiresAt: Date.now() + 3600000, expiresAt: Date.now() + 3600000 };
const secret = 'isolated-music-game-recovery-test';
const cookie = sealSession(session, createHash('sha256').update(secret).digest());
const savedKey = kind => 'psq:music-game:' + accountKey(session) + ':' + kind;
const finished = (kind = 'guess') => ({ gameId: 'recovery-test', kind, mode: 'single', phase: 'finished', round: 5, totalRounds: 5, revision: 2, players: [], puzzles: [], serverNowEpochMs: Date.now() });
const expired = { status: 422, body: { detail: '参数校验错误: 对局不存在或已过期' } };
const picture = await readFile(new URL('../public/icons/icon-512.png', import.meta.url));

test('simultaneous-answer conflict synchronizes the result and keeps next round usable', async t => {
  let answered = false;
  const playing = { ...finished(), phase: 'playing', mode: 'room', isHost: true, round: 1, revision: 1, puzzles: [{ slot: 1, masked: '******' }] };
  const result = { ...playing, phase: 'round_result', revision: 3, puzzles: [{ slot: 1, answer: 'Reimei', solvedBy: '对手' }] };
  const { page, requests, text, click, errors } = await openGame(t, { handle: call => {
    if (call.path.endsWith('/artwork')) return { contentType: 'image/png', body: picture };
    if (call.data?.action === 'answer') { answered = true; return { status: 409, body: { detail: '资源冲突: 当前状态无法执行此操作' } }; }
    return { body: answered ? result : playing };
  } });
  await text('提交答案'); await page.type('input[aria-label="曲名或别名"]', 'Reimei'); await click('提交答案');
  await text('下一回合');
  assert.equal(await page.$eval('.music-game button.button.primary', button => button.disabled), false);
  assert.equal(requests.find(call => call.data?.action === 'answer')?.data.expectedRound, 1);
  assert.equal(await page.$('.music-game > [role="alert"]'), null);
  assert.deepEqual(errors, []);
});

test('stalled answer times out, preserves editable input and allows another submission', async t => {
  let stalled = true;
  const playing = { ...finished(), phase: 'playing', mode: 'room', isHost: true, round: 1, revision: 1 };
  const { page, requests, text, click } = await openGame(t, { handle: call => {
    if (call.path.endsWith('/artwork')) return { contentType: 'image/png', body: picture };
    if (call.data?.action === 'answer') return stalled ? null : { body: { ...playing, phase: 'round_result', revision: 2 } };
    return { body: playing };
  } });
  await text('提交答案'); await page.type('input[aria-label="曲名或别名"]', 'Reimei'); await click('提交答案');
  await page.waitForFunction(() => document.querySelector('.music-game button.button.primary')?.disabled);
  await page.type('input[aria-label="曲名或别名"]', ' edited');
  assert.equal(await page.$eval('input[aria-label="曲名或别名"]', input => input.value), 'Reimei edited');
  await text('连接超时，请重试');
  assert.equal(await page.$eval('.music-game button.button.primary', button => button.disabled), false);
  assert.equal(requests.filter(call => call.data?.action === 'answer').length, 1);
  stalled = false; await click('提交答案'); await text('下一回合');
  assert.equal(requests.filter(call => call.data?.action === 'answer').length, 2);
});

test('letter rematch stays in the same room and sends the current match number', async t => {
  const result = { ...finished('letter'), mode: 'room', roomCode: '123456', isHost: true, rematchEnabled: true, matchNumber: 1 };
  const replayed = { ...result, phase: 'playing', matchNumber: 2, revision: 3, round: 1 };
  let replay = false;
  const { requests, text, click } = await openGame(t, { kind: 'letter', handle: call => {
    if (call.data?.action === 'rematch') replay = true;
    return { body: replay ? replayed : result };
  } });
  await text('开始下一局'); await click('开始下一局'); await text('提交答案');
  assert.equal(requests.find(call => call.data?.action === 'rematch')?.data.expectedMatch, 1);
  await text('房间 123456');
});

test('guess range selection sends all selected scopes when creating a game', async t => {
  const scopes = [{ id: 'Chapter 1', isMain: true, songCount: 6 }, { id: 'TAKUMI³', isMain: false, songCount: 5 }];
  const { page, requests, text, click } = await openGame(t, { saved: null, handle: call => {
    if (call.path.endsWith('/scopes')) return { body: scopes };
    return { body: finished() };
  } });
  const clickDialog = value => page.evaluate(value => {
    const button = [...document.querySelectorAll('[role="dialog"] button')].find(node => node.textContent.trim() === value);
    if (!button) throw new Error('Missing dialog button: ' + value);
    button.click();
  }, value);
  await text('选曲范围'); await click('选曲范围 · 不限');
  await page.waitForFunction(() => document.querySelector('[role="dialog"]')?.textContent.includes('TAKUMI³'));
  await clickDialog('第 1 章 · 6'); await clickDialog('TAKUMI³ · 5'); await clickDialog('应用');
  await click('开始游戏');
  await text('游戏结束');
  assert.deepEqual(requests.find(call => call.method === 'POST')?.data.scopes, ['Chapter 1', 'TAKUMI³']);
});

before(async () => {
  backend = createMockBackend().server;
  await new Promise(resolve => backend.listen(0, '127.0.0.1', resolve));
  child = spawn(process.execPath, ['server/index.mjs'], { cwd: new URL('..', import.meta.url), env: {
    ...process.env, PSQ_PORT: '0', PSQ_HOST: '127.0.0.1', PSQ_PUBLIC_ORIGIN: '', PSQ_LOCAL_HTTP: '1',
    PSQ_COOKIE_SECRET: secret, PSQ_API_ORIGIN: 'http://127.0.0.1:' + backend.address().port,
  }, stdio: ['ignore', 'pipe', 'pipe'] });
  base = await new Promise((resolve, reject) => {
    child.stdout.on('data', bytes => { const url = String(bytes).match(/ready: (http:\/\/\S+)/)?.[1]; if (url) resolve(url); });
    child.once('exit', code => reject(new Error('Web server exited: ' + code)));
    child.stderr.on('data', bytes => reject(new Error(String(bytes))));
  });
  const puppeteer = (await import(process.env.PUPPETEER_MODULE || 'puppeteer-core')).default;
  browser = await puppeteer.launch({ executablePath: process.env.PUPPETEER_EXECUTABLE_PATH, headless: true, args: ['--no-sandbox'] });
});

after(async () => {
  await browser?.close(); child?.kill(); backend?.closeAllConnections();
  if (backend?.listening) await new Promise(resolve => backend.close(resolve));
});

async function openGame(t, { kind = 'guess', saved = 'recovery-test', width = 390, handle }) {
  const context = await browser.createBrowserContext(); t.after(() => context.close());
  await context.setCookie({ name: 'psq_session', value: cookie, url: base, httpOnly: true, sameSite: 'Strict' });
  const page = await context.newPage(), requests = [], errors = [];
  await page.setViewport({ width, height: 900 }); await page.setBypassServiceWorker(true);
  page.on('pageerror', error => errors.push(error.message));
  await page.evaluateOnNewDocument((key, value) => {
    localStorage.setItem(key, JSON.stringify(value));
    localStorage.setItem('psq:preferences', JSON.stringify({ dark: true, autoRefresh: false, autoUpdate: false }));
    localStorage.setItem('psq:ios-install-guide-seen', 'true');
  }, savedKey(kind), saved);
  await page.setRequestInterception(true);
  page.on('request', request => {
    const path = new URL(request.url()).pathname;
    if (!path.startsWith('/api/backend/games/music')) { void request.continue().catch(() => {}); return; }
    const call = { path, method: request.method(), data: request.postData() ? JSON.parse(request.postData()) : null }; requests.push(call);
    const response = handle(call, requests.length, request);
    if (response === null) return; // An intentionally stalled request.
    void request.respond({ status: response?.status || 200, contentType: response?.contentType || 'application/json', body: response?.contentType ? response.body : JSON.stringify(response?.body || finished(kind)) }).catch(() => {});
  });
  await page.goto(base + '/app/#music-' + kind);
  const text = value => page.waitForFunction(value => document.querySelector('.music-game')?.textContent.includes(value), {}, value);
  const click = value => page.evaluate(value => {
    const button = [...document.querySelectorAll('.music-game button')].find(node => node.textContent === value);
    if (!button) throw new Error('Missing button: ' + value); button.click();
  }, value);
  return { page, requests, errors, text, click };
}

for (const [kind, width, status] of [['guess', 390, 422], ['guess', 820, 404], ['letter', 1440, 422]]) {
  test(`${kind}: expired restore returns to lobby at ${width}px (${status})`, async t => {
    const { page, requests, errors, text } = await openGame(t, { kind, width, handle: () => ({ ...expired, status }) });
    await text('对局已结束或过期，请重新开始'); await text('开始游戏');
    assert.equal(await page.evaluate(key => localStorage.getItem(key), savedKey(kind)), 'null');
    assert.equal(await page.$('.music-game .loading'), null);
    const count = requests.length; await delay(1500); assert.equal(requests.length, count); assert.equal(count, 1);
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth), false);
    assert.deepEqual(errors, []);
    if (process.env.PSQ_BROWSER_OUTPUT) {
      await mkdir(process.env.PSQ_BROWSER_OUTPUT, { recursive: true });
      await page.screenshot({ path: join(process.env.PSQ_BROWSER_OUTPUT, `expired-${kind}-${width}.png`), fullPage: true });
    }
  });
}

test('finished restore shows results without artwork or further polling', async t => {
  const { requests, text } = await openGame(t, { handle: () => ({ body: finished() }) });
  await text('游戏结束'); await text('再来一局'); await delay(1500);
  assert.equal(requests.length, 1); assert.ok(!requests.some(call => call.path.endsWith('/artwork')));
});

test('temporary restore failure keeps the saved game and offers retry', async t => {
  let failing = true;
  const { page, text, click } = await openGame(t, { handle: () => failing ? { status: 503, body: { detail: '暂时无法连接服务器' } } : { body: finished() } });
  await text('暂时无法连接服务器'); await text('重试'); await text('返回大厅');
  assert.equal(await page.evaluate(key => localStorage.getItem(key), savedKey('guess')), '"recovery-test"');
  failing = false; await click('重试'); await text('游戏结束');
});

test('stalled restore times out and can be abandoned', async t => {
  const { text, click, page } = await openGame(t, { handle: () => null });
  await text('连接超时，请重试'); await text('返回大厅');
  await click('返回大厅'); await text('开始游戏');
  assert.equal(await page.evaluate(key => localStorage.getItem(key), savedKey('guess')), 'null');
});

test('invalid cached game id opens the lobby without a request', async t => {
  const { text, requests } = await openGame(t, { saved: { invalid: true }, handle: () => expired });
  await text('开始游戏'); assert.equal(requests.length, 0);
});

test('foreground resume immediately checks and clears an expired game', async t => {
  let expiredNow = false;
  const game = { ...finished('letter'), phase: 'playing', round: 1 };
  const { text, page, requests } = await openGame(t, { kind: 'letter', handle: () => expiredNow ? expired : { body: game } });
  await text('提交答案');
  await page.evaluate(() => Object.defineProperty(document, 'hidden', { value: true, configurable: true }));
  expiredNow = true; const count = requests.length; await delay(1400); assert.equal(requests.length, count);
  await page.evaluate(() => { Object.defineProperty(document, 'hidden', { value: false, configurable: true }); document.dispatchEvent(new Event('visibilitychange')); });
  await text('对局已结束或过期，请重新开始'); await text('开始游戏');
});

for (const action of ['answer', 'leave', 'artwork', 'artwork_ready']) {
  test(`expired ${action} returns to lobby`, async t => {
    const kind = action.startsWith('artwork') ? 'guess' : 'letter';
    const game = { ...finished(kind), phase: action.startsWith('artwork') ? 'loading' : 'playing', round: 1 };
    const { text, click, page, requests } = await openGame(t, { kind, handle: call => {
      if (call.path.endsWith('/artwork') && action === 'artwork_ready') return { contentType: 'image/png', body: picture };
      return call.path.endsWith('/action') || call.path.endsWith('/artwork') ? expired : { body: game };
    } });
    if (action === 'answer') {
      await text('提交答案'); await page.type('input[aria-label="曲名或别名"]', 'Reimei'); await click('提交答案');
    } else if (action === 'leave') {
      await text('退出游戏'); await click('退出游戏');
      await text('退出游戏？'); await click('确认');
    }
    await text('对局已结束或过期，请重新开始'); await text('开始游戏');
    if (action === 'artwork_ready') assert.ok(requests.some(call => call.data?.action === 'artwork_ready'));
  });
}

test('a new game can start immediately after expired recovery', async t => {
  const { text, click, requests } = await openGame(t, { handle: call => call.method === 'POST' ? { body: finished() } : expired });
  await text('对局已结束或过期，请重新开始'); await click('开始游戏'); await text('游戏结束');
  assert.ok(requests.some(call => call.path === '/api/backend/games/music' && call.data.kind === 'guess'));
});

test('an old action response cannot replace a new game after recovery', async t => {
  let artworkRequest, actionRequest, actionSent;
  const pendingAction = new Promise(resolve => { actionSent = resolve; });
  const game = { ...finished(), phase: 'playing', round: 1 };
  const fresh = { ...finished(), gameId: 'fresh-test' };
  const { text, click, page } = await openGame(t, { handle: (call, _count, request) => {
    if (call.path.endsWith('/artwork')) { artworkRequest = request; return null; }
    if (call.path.endsWith('/action')) { actionRequest = request; actionSent(); return null; }
    return { body: call.method === 'POST' || call.path.endsWith('/fresh-test') ? fresh : game };
  } });
  await text('提交答案'); await page.type('input[aria-label="曲名或别名"]', 'Reimei'); await click('提交答案'); await pendingAction;
  assert.ok(artworkRequest);
  await artworkRequest.respond({ status: 422, contentType: 'application/json', body: JSON.stringify(expired.body) });
  await text('对局已结束或过期，请重新开始'); await click('开始游戏'); await text('游戏结束');
  await actionRequest.respond({ status: 200, contentType: 'application/json', body: JSON.stringify(game) });
  await delay(200); await text('游戏结束');
  assert.equal(await page.evaluate(key => localStorage.getItem(key), savedKey('guess')), '"fresh-test"');
});

test('other validation errors preserve the active game', async t => {
  const game = { ...finished('letter'), phase: 'playing', round: 1 };
  const { text, click, page } = await openGame(t, { kind: 'letter', handle: call => call.path.endsWith('/action')
    ? { status: 422, body: { detail: '参数校验错误: 答案格式无效' } } : { body: game } });
  await text('提交答案'); await page.type('input[aria-label="曲名或别名"]', 'Reimei'); await click('提交答案');
  await text('答案格式无效');
  assert.equal(await page.evaluate(key => localStorage.getItem(key), savedKey('letter')), '"recovery-test"');
  assert.equal(await page.$eval('input[aria-label="曲名或别名"]', input => input.value), 'Reimei');
});
