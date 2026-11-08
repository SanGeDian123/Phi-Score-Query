import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';
async function moduleUrl(path, imports = {}) {
  let source = await readFile(new URL(path, import.meta.url), 'utf8');
  for (const [specifier, url] of Object.entries(imports)) source = source.replace(`'${specifier}'`, `'${url}'`);
  return 'data:text/javascript;base64,' + Buffer.from(ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 } }).outputText).toString('base64');
}
const route = await import(await moduleUrl('../app/api/chart-tags/[[...path]]/route.ts', {'@/lib/psq-server': await moduleUrl('../lib/psq-server.ts')}));
const request = (path='', method='GET', body) => new Request('http://localhost/api/chart-tags'+path, {method, headers: {'X-Admin-Token':'fixture-admin-only','Content-Type':'application/json'}, ...(body ? {body:JSON.stringify(body)} : {})});
test('taxonomy proxy requires admin token and restricts paths and verbs', async t => {
  t.mock.method(globalThis, 'fetch', () => { throw new Error('must not reach upstream'); });
  assert.equal((await route.GET(new Request('http://localhost/api/chart-tags'))).status,401);
  assert.equal((await route.POST(request('', 'POST', {}))).status,404);
  assert.equal((await route.GET(request('/other'))).status,404);
});
test('taxonomy writes preserve JSON and admin credentials without replay', async t => {
  let calls=0;
  const body={version:2,dimensions:[{id:'reading',name:'读谱'}]};
  t.mock.method(globalThis,'fetch',async (url,init)=>{
    calls++;assert.equal(new URL(url).pathname,'/api/v2/admin/chart-tags');assert.equal(init.headers.get('X-Admin-Token'),'fixture-admin-only');assert.equal(init.method,'PUT');assert.deepEqual(JSON.parse(init.body),body);return Response.json(body);
  });
  const result=await route.PUT(request('', 'PUT', body));assert.equal(result.status,200);assert.equal(result.headers.get('Cache-Control'),'no-store');assert.deepEqual(await result.json(),body);assert.equal(calls,1);
});
test('review actions forward only to the action endpoint and propagate upstream errors', async t=>{
  t.mock.method(globalThis,'fetch',async(url,init)=>{
    assert.equal(new URL(url).pathname,'/api/v2/admin/chart-tags/actions');assert.equal(JSON.parse(init.body).action,'merge');return Response.json({detail:'词库已更新'},{status:400});
  });
  const result=await route.POST(request('/actions','POST',{action:'merge',id:'a',targetId:'b'}));assert.equal(result.status,400);assert.equal((await result.json()).error,'词库已更新');
});
