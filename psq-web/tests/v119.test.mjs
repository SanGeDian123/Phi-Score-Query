import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import ts from 'typescript';
import { allowedRoute } from '../server/proxy-policy.mjs';
const dir=await mkdtemp(join(process.env.PSQ_TEST_DIR||process.env.TEMP,'psq-v119-'));
for(const name of ['core','analysis-model','timeout']) {
  const source=await readFile(new URL('../src/'+name+'.ts',import.meta.url),'utf8');
  await writeFile(join(dir,name+'.mjs'),ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2022}}).outputText);
}
const model=await import(pathToFileURL(join(dir,'analysis-model.mjs'))),core=await import(pathToFileURL(join(dir,'core.mjs'))),{requestTimeout}=await import(pathToFileURL(join(dir,'timeout.mjs')));
test('legacy fine-tag rankings cannot promote sparse, unmatched, or same-direction samples',()=>{
  const data={
    tagStats:[
      {id:'a',score:16.5,preliminary:false,difficultyMatched:true,rankingScore:0.05},
      {id:'b',score:16,preliminary:false,difficultyMatched:true,rankingScore:0.18},
      {id:'c',score:16.2,preliminary:true,difficultyMatched:true,rankingScore:-0.3},
      {id:'d',score:16.7,preliminary:false,difficultyMatched:false,rankingScore:-0.2},
    ],
    strongestTags:['a','a'],weakestTags:['b','c','d','a'],
  };
  assert.deepEqual(model.rankedTags(data,true).map(t=>t.id),['a']);
  assert.deepEqual(model.rankedTags(data,false),[]);
  assert.deepEqual(model.identifiedTags(data).map(t=>t.id),['a','b','c','d']);
  assert.equal(model.tagEmptyMessage('single'),'暂无其他词条可比较');assert.equal(model.tagEmptyMessage('tied'),'表现接近');assert.match(model.tagEmptyMessage(),/升级服务器/);
});
test('radar exposes small differences without inventing missing values',()=>{
  const axes=[16.5,16.3,16.6,16.1,16.2,null].map(score=>({score}));
  const trend=model.radarScale(axes,true,19),absolute=model.radarScale(axes,false,19);
  assert.ok(trend.ratio(16.6)-trend.ratio(16.1)>.45);assert.equal(absolute.ratio(0),0);assert.equal(absolute.ratio(19),1);
  assert.equal(model.radarScale([{score:null}],true,19).relative,false);
});
test('all contributors remain available and picture caches change with algorithm/save/votes',()=>{
  const full=[{songId:'a'},{songId:'b'},{songId:'c'},{songId:'d'}];assert.equal(model.axisCharts({contributors:full,representatives:full.slice(0,3)}).length,4);
  const data={algorithmVersion:'v4',version:1,dataVersion:2,saveUpdatedAt:'save1'},key=model.analysisImageKey('owner',data);
  for(const patch of [{algorithmVersion:'v5'},{version:2},{dataVersion:3},{saveUpdatedAt:'save2'}])assert.notEqual(key,model.analysisImageKey('owner',{...data,...patch}));
  assert.notEqual(key,model.analysisImageKey('another',data));
});
test('web challenge rank reads save body before stale summary, including zero',()=>{
  const response={save:{game_record:{},game_progress:{challenge_mode_rank:551},summaryParsed:{challenge_mode_rank:421}},rks:{totalRks:0,b30Charts:[]}};
  assert.equal(core.makeSnapshot(response,[]).challengeModeRank,551);response.save.game_progress.challenge_mode_rank=0;assert.equal(core.makeSnapshot(response,[]).challengeModeRank,0);
  delete response.save.game_progress;assert.equal(core.makeSnapshot(response,[]).challengeModeRank,421);
});
test('binary analysis and game routes stay scoped to user actions and validated ids',()=>{
  for(const [route,method] of [['analysis/comprehensive/image','GET'],['games/music','POST'],['games/music/join/123456','POST'],['games/music/room-1/action','POST'],['games/music/room-1/artwork','GET']])assert.equal(allowedRoute(route,method),true);
  for(const [route,method] of [['games/music/join/abc','POST'],['games/music/../admin','GET'],['admin/chart-tags','POST'],['analysis/comprehensive/image','DELETE']])assert.equal(allowedRoute(route,method),false);
});
test('timeouts work without AbortSignal.timeout and can be disposed',async()=>{
  const timeout=requestTimeout(10);await new Promise(resolve=>setTimeout(resolve,25));assert.equal(timeout.signal.aborted,true);timeout.dispose();
  const disposed=requestTimeout(10);disposed.dispose();await new Promise(resolve=>setTimeout(resolve,25));assert.equal(disposed.signal.aborted,false);
});
test('Leave All Behind AT metadata is packaged',async()=>{
  const metadata=JSON.parse(await readFile(new URL('../public/data/song-metadata.json',import.meta.url),'utf8'));
  assert.deepEqual(metadata['LeaveAllBehind.rider'].charts.AT,{charter:'WinterPT & Rikko',notes:808});
});
