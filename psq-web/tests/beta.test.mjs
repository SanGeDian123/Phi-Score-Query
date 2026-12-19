import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFile,mkdtemp,writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {pathToFileURL} from 'node:url';
import ts from 'typescript';
import {allowedRoute} from '../server/proxy-policy.mjs';
const dir=await mkdtemp(join(process.env.PSQ_TEST_DIR||process.env.TEMP,'beta-'));
for(const file of ['core','beta/plan','beta/bp']){
 const source=await readFile(new URL('../src/'+file+'.ts',import.meta.url),'utf8');
 const out=ts.transpileModule(source.replace("from '../core'","from './core.mjs'"),{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ESNext}});
 await writeFile(join(dir,file.split('/').at(-1)+'.mjs'),out.outputText);
}
const {advice,catalog}=await import(pathToFileURL(join(dir,'plan.mjs')));
const {start,move,available}=await import(pathToFileURL(join(dir,'bp.mjs')));
const songs=Array.from({length:38},(_,i)=>({id:'s'+i,name:'song'+i,chartConstants:{in:15}}));
test('joint Best27/AP3 gain and exclusions',()=>{
 const records=songs.slice(0,35).map((s,i)=>({songId:s.id,score:i<2?1000000:980000,accuracy:i<2?100:98,difficulty:'IN'}));
 const result=advice(records,songs,13.95,['s2:IN']);
 assert.ok(result.plans.length);
 for(const plan of result.plans){
  assert.ok(!plan.some(s=>s.row.id==='s2'));
  assert.equal(plan.length,new Set(plan.map(s=>s.row.id)).size);
  assert.ok(plan.at(-1).after>=13.945);
  assert.ok(plan.some(s=>s.target===100));
 }
});
test('BP reserves draw slots, enforces quotas and confirmations',()=>{
 const rules={levels:['IN'],players:2,picks:1,bans:1,randomCount:2,randomLevels:['IN'],minConstant:0,maxConstant:18,sample:6,confirm:true};
 let room=start(rules,catalog(songs),['A','B']);
 for(const seat of [1,2,1,2])room=move(room,seat,available(room)[0]);
 assert.equal(room.phase,'confirm');assert.equal(new Set(room.moves.map(m=>m.slot)).size,6);
 room=move(room,1);assert.throws(()=>move(room,1));assert.equal(move(room,2).phase,'done');
});
test('room proxy permits only exact authenticated route shapes',()=>{
 for(const [path,method] of [['','POST'],['/123456','GET'],['/123456/join','POST'],['/123456/action','POST']])assert.ok(allowedRoute('bp/rooms'+path,method));
 for(const path of ['bp/rooms/123456/delete','bp/rooms/12345/join','bp/rooms/../join'])assert.ok(!allowedRoute(path,'POST'));
});
