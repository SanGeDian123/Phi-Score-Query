import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const template = await readFile(new URL('../server/sw-template.js', import.meta.url), 'utf8');
async function activate(cacheNames, paths, status = {}) {
  let activation;
  const navigations = [], deleted = [], requests = [];
  const origin = 'https://psq.example';
  const clients = paths.map(path => ({
    url: origin + path,
    navigate: async url => { navigations.push([path, url]); },
  }));
  runInNewContext(template, {
    __PRECACHE__: [], __AUTO_ACTIVATE__: true, URL, AbortSignal,
    self: {
      location: { origin },
      clients: { claim: async () => {}, matchAll: async () => clients },
      addEventListener(type, handler) { if (type === 'activate') activation = handler; },
    },
    caches: { keys: async () => cacheNames, delete: async key => { deleted.push(key); } },
    fetch: async path => { requests.push(path); return { ok: true, json: async () => status }; },
  });
  let finished;
  activation({ waitUntil(work) { finished = work; } });
  await finished;
  return { navigations, deleted, requests };
}

test('first public visit keeps the current page and avoids a second access check', async () => {
  assert.deepEqual(await activate(['psq-shell-__BUILD_ID__', 'psq-art-v1'], ['/#faq']), {
    navigations: [], deleted: [], requests: [],
  });
});

test('a public shell upgrade refreshes the page and preserves its anchor', async () => {
  const result = await activate(['psq-shell-old', 'psq-shell-__BUILD_ID__'], ['/#news']);
  assert.deepEqual(result, { navigations: [['/#news', 'https://psq.example/#news']], deleted: ['psq-shell-old'], requests: [] });
});

test('activation still enforces app access without refreshing a new public tab', async () => {
  const result = await activate([], ['/', '/app/'], { loggedIn: false, loginEnabled: false });
  assert.deepEqual(result, { navigations: [['/app/', '/']], deleted: [], requests: ['/api/auth/status'] });
});
