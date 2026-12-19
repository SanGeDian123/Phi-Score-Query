import {merge} from './sync.mjs'
import assert from 'node:assert/strict'
import fs from 'node:fs'
const read = file=>fs.readFileSync(file,'utf8')
const original = ['difficulty.csv','info.csv'].map(n=>read(process.argv[2]+'/'+n))
const source = read(process.argv[3])
console.log('Actual delta',merge(original,source).changes)
const old = original.map(s=>s.split(/\r?\n/).filter(l=>!l.includes('STARGAZERS.proxime') && !l.includes('OMG.DopamnevszEnsEn')).map(l=>l.includes('InvertedWorld.') ? l.replace(/"?16\.5"?$/,'') : l.includes('Glaciaxion.SunsetRay') ? l.replace('12.6','12.5') : l).join('\n'))
const {files, changes} = merge(old,source)
assert(changes.some(c=>c.id==='STARGAZERS.proxime' && c.newSong && c.added.at===17.3))
assert(changes.some(c=>c.id==='OMG.DopamnevszEnsEn' && c.newSong))
assert(changes.some(c=>c.id.startsWith('InvertedWorld.') && !c.newSong && c.added.at===16.5))
assert(files.every(s=>s.split('\n').find(l=>l.includes('Glaciaxion.SunsetRay')).includes('12.5')))
assert.deepEqual(merge(files,source).changes,[])
assert.throws(()=>merge(old,source.slice(0,500)))
assert.throws(()=>merge(old,source.replace('17.3','77.3')))
assert.throws(()=>merge(old,source+'\n'+source.split('\n')[1]))
console.log('Replay OK')
