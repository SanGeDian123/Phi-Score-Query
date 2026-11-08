import { randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
export function createFixture() {
  const history = [], votes = new Map(), visitors = new Set(), proposals = new Map(); let version = 1;
  const catalog = { version: 1, dataVersion: version, dimensions: ['读谱','底力','协调','多指','定位'].map((name,i) => ({id:'d'+i,name})), tags: ['变速','判定线干扰','音符遮挡','交互','纵连','爆发','耐力','换手','交叉手','双手异构','Hold 占手','三押','四押','多指交互','大跨度','跳跃定位','双押位移','用于检查自然换行的长标签名称'].map((name,i) => ({id:'t'+i,name,description:'本地测试：' + name + '的简短定义',active:true,weights:{['d'+i%5]:1}})) };
  catalog.tags.push({id:'inactive',name:'已停用测试标签',active:false,description:'',weights:{d0:1}});
  const names = ['Desultory Signals','Rrhar’il','望影の方舟Six','Verrückt','Jumping Steps','长曲名与屏幕比例适配测试'];
  const songs = names.map((name,i) => ({id:'song-'+i,name,composer:'本地测试曲师 '+(i+1),chartConstants:{ez: i===4 ? .5 : 5+i,hd:9+i,in:15.3+i*.2,at:i===0?18.2:null}}));
  votes.set('song-0:IN:t0:other',1);
  function rows(mine = '') { const result=new Map(); for(const [key,value] of votes){const [songId,difficulty,tagId,who]=key.split(':');const id=songId+':'+difficulty+':'+tagId;const t=result.get(id)||{songId,difficulty,tagId,agree:0,disagree:0,mine:0};if(value===1)t.agree++;if(value===-1)t.disagree++;if(who===mine)t.mine=value;result.set(id,t)} return [...result.values()]; }
  const state = { missing:false, fail:false, catalog, songs };
  const server = createServer(async(req,res)=>{
    const url=new URL(req.url,'http://localhost'), chunks=[];for await(const c of req)chunks.push(c);const body=chunks.length?JSON.parse(Buffer.concat(chunks)):null;
    history.push({path:url.pathname,query:url.searchParams,method:req.method,adminToken:req.headers['x-admin-token'],visitor:req.headers['x-chart-tag-visitor'],body});
    const send=(status,data)=>{res.writeHead(status,{'Content-Type':'application/json'});res.end(JSON.stringify(data))};

    if(state.fail){state.fail=false;return send(503,{detail:'测试失败'})}
    catalog.dataVersion=version;
    if(url.pathname==='/api/v2/chart-tags/catalog')return send(200,catalog);
    const visitor=req.headers['x-chart-tag-visitor'];
    if(url.pathname==='/api/v2/chart-tags/community/session'){if(state.missing)return send(404,{detail:'not found'});const token=visitors.has(visitor)?visitor:randomUUID();visitors.add(token);return send(200,{token,expiresIn:31536000})}
    if(url.pathname==='/api/v2/songs/catalog')return send(200,{version:'fixture',items:songs});
    if(url.pathname==='/api/v2/songs/search')return send(200,{items:url.searchParams.get('q')==='别名验证'?[songs[0]]:[],hasMore:false});
    if(url.pathname==='/api/v2/chart-tags/summary')return send(200,{version:catalog.version,dataVersion:version,items:rows().filter(t=>t.agree>t.disagree).map(t=>({...t,mine:0}))});
    if(url.pathname==='/api/v2/chart-tags/community/proposals'){
      if(!visitors.has(visitor))return send(401,{detail:'匿名投票标识无效'});
      const key=JSON.stringify([visitor,body.songId,body.difficulty,body.name]);let id=proposals.get(key);if(!id){id=randomUUID();proposals.set(key,id)}return send(200,{id,status:'pending'});
    }
    if(url.pathname==='/api/v2/chart-tags/community/chart'){
      if(!visitors.has(visitor))return send(401,{detail:'匿名投票标识无效'});
      if(state.missing)return send(404,{detail:'not found'});
      if(req.method==='PUT'){const key=body.songId+':'+body.difficulty+':'+body.tagId+':'+visitor;if((votes.get(key)||0)!==body.value){if(body.value)votes.set(key,body.value);else votes.delete(key);version++}return send(200,{version:catalog.version,dataVersion:version,items:rows(visitor).filter(t=>t.songId===body.songId)})}
      return send(200,{version:catalog.version,dataVersion:version,items:rows(visitor).filter(t=>t.songId===url.searchParams.get('song_id')&&t.difficulty===url.searchParams.get('difficulty'))});
    }
    send(404,{detail:'not found'});
  });
  return {server,state,history};
}
