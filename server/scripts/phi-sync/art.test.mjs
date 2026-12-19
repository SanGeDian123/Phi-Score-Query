import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import {syncArt,validatePng} from './art.mjs'

const base=fs.mkdtempSync(path.join(os.tmpdir(),'phi-art-'))
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')
assert.throws(()=>validatePng(png.subarray(0,30)))
try {
  const log=path.join(base,'backups','1')
  fs.mkdirSync(log,{recursive:true})
  const id='PierrotFixer.ルゼ'
  fs.writeFileSync(path.join(log,'changes.json'),JSON.stringify({changes:[{id,newSong:true},{id:'../escape',newSong:true},{id:'old',newSong:false}]}))
  for(const v of ['ill','illLow','illBlur']) fs.mkdirSync(path.join(base,v))
  const first=await syncArt(base,base,async (_,v)=>{ if(v==='ill') throw Error('404'); return png })
  assert.equal(first.saved.length,2)
  assert.equal(first.pending,1)
  const retry=await syncArt(base,base,async()=>png)
  assert.equal(retry.saved.length,1)
  assert.equal(retry.pending,0)
  assert.deepEqual(await syncArt(base,base,async()=>{throw Error('unexpected')}),{saved:[],failed:[],pending:0})
  console.log('Art retry and deduplication passed')
} finally { fs.rmSync(base,{recursive:true}) }
