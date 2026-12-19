import fs from 'node:fs'
import path from 'node:path'
import {execFileSync} from 'node:child_process'
import {setTimeout as sleep} from 'node:timers/promises'
import {fileURLToPath} from 'node:url'

const levels = ['EZ','HD','IN','AT']
const meta = ['id','song','composer','illustrator']
const names = ['difficulty.csv','info.csv']
const here = path.dirname(fileURLToPath(import.meta.url))
const dir = path.resolve(here,'../current/backend/info')
const read = file => new TextDecoder('utf-8',{fatal:true}).decode(fs.readFileSync(file))
function check(ok, reason) { if (!ok) throw Error(reason) }

// PSQ has one record per line. Preserve the original lines of untouched songs.
function csv(line) {
  const fields = []
  const token = /(?:"((?:[^"]|"")*)"|((?!")[^,]*)),/y
  const input = line+','
  while (token.lastIndex < input.length) {
    const m = token.exec(input)
    check(m,'Invalid local CSV quoting '+line)
    fields.push(m[2] ?? m[1].replaceAll('""','"'))
  }
  return fields
}
const encode = row => row.map(v=>'"'+v.replaceAll('"','""')+'"').join(',')
function table(text, header, split) {
  const lines = text.replace(/^\uFEFF/,'').replace(/[\r\n]+$/,'').split(/\r?\n/)
  // A final empty AT column ends in a tab.
  const rows = new Map()
  check(split(lines.shift()).join('|')===header.join('|'),'Unexpected columns')
  for (const line of lines) {
    const values = split(line)
    const id = values[0]
    check(values.length===header.length && id && !rows.has(id),'Malformed or duplicate row '+id)
    rows.set(id,{values,line})
  }
  return rows
}

export function merge(local, upstream) {
  const tables = [[ 'id', ...levels ],[...meta,...levels]].map((h,i)=>table(local[i],h,csv))
  const source = table(upstream,[...meta,...levels.map(k=>k+'C'),...levels],line=>line.split('\t'))
  check(source.size>=300 && tables[0].size>=300,'Incomplete catalog')
  check(tables[0].size===tables[1].size && [...tables[0].keys()].every(id=>tables[1].has(id)),'Local ID mismatch')
  const changes = []
  let overlap = 0
  for (const [id,{values}] of source) {
    const charts = values.slice(8)
    check(!/[\\/:*?"<>|\x00-\x1f]/.test(id) && id.length<=240 &&
      values.slice(0,4).every(v=>v.trim() && v.length<=512 && !/[\x00-\x1f\ufffd]/.test(v)), 'Invalid metadata '+id)
    check(charts.every((v,i)=> (!v && i===3) || (/^\d{1,2}\.\d$/.test(v) && +v>0 && +v<=20)), 'Invalid constants '+id)
    const exists = tables[0].has(id)
    if (exists) overlap++
    const rows = tables.map((t,i)=>exists ? t.get(id).values : [...values.slice(0,i?4:1),'','','',''])
    const added = {}
    charts.forEach((v,i)=>{
      if (!v || rows[0][1+i] || rows[1][4+i]) return
      rows[0][1+i] = rows[1][4+i] = v
      added[levels[i].toLowerCase()] = +v
    })
    if (!Object.keys(added).length) continue
    changes.push({id, newSong:!exists, added})
    rows.forEach((values,i)=>tables[i].set(id,{values,line:encode(values)}))
  }
  check(overlap>=tables[0].size*0.9 && changes.length<=30,'Unexpected catalog delta')
  const files = tables.map((t,i)=>[local[i].split(/\r?\n/,1)[0], ...Array.from(t.values(),v=>v.line),''].join('\r\n'))
  return {changes,files}
}

function atomic(file,data) {
  fs.writeFileSync(file+'.next',data,{flush:true})
  fs.renameSync(file+'.next',file)
}
const current = names.map(n=>path.join(dir,n))
const journal = path.join(here,'pending.json')
function restore() {
  const {before,after} = JSON.parse(read(journal))
  const now = current.map(read)
  check(now.every((s,i)=>s===before[i] || s===after[i]),'Concurrent catalog edit, inspect pending.json')
  current.forEach((p,i)=>{if(now[i]!==before[i]) atomic(p,before[i])})
  fs.unlinkSync(journal)
}
async function catalog() {
  const res = await fetch('http://127.0.0.1:3939/api/v2/songs/catalog',{signal:AbortSignal.timeout(4000)})
  check(res.ok,'Backend unavailable')
  return new Map((await res.json()).items.map(s=>[s.id,s.chartConstants]))
}
function download() {
  const base = 'Catrong/phi-plugin'
  const file = 'resources/info/info.csv'
  const urls = ['https://raw.githubusercontent.com/'+base+'/main/'+file,
    'https://api.github.com/repos/'+base+'/contents/'+file+'?ref=main']
  for (const url of urls) {
    try {
      const data = execFileSync('C:/Windows/System32/curl.exe',['-fsS','--max-time','15','-H','Accept: application/vnd.github.raw+json',url],{maxBuffer:2097152,windowsHide:true})
      return new TextDecoder('utf-8',{fatal:true}).decode(data)
    } catch(e) { if(url===urls[1]) throw e }
  }
}
async function run(apply) {
  if (fs.existsSync(journal)) {
    check(apply,'Pending recovery')
    restore()
  }
  check(!/^\s*info_base_url\s*=\s*"[^"]+"/m.test(read(path.join(dir,'../config.toml'))),'Conflicting remote info source')
  const upstream = download()
  const before = current.map(read)
  const {changes,files} = merge(before,upstream)
  const result = {checked:new Date(),changes}
  if (!apply || !changes.length) return result
  check((await catalog()).size>=300,'Backend catalog unavailable')
  const backup = path.join(here,'backups',String(Date.now()))
  fs.mkdirSync(backup,{recursive:true})
  current.forEach((p,i)=>fs.copyFileSync(p,path.join(backup,names[i])))
  check(current.every((p,i)=>read(p)===before[i]),'Catalog changed while preparing update')
  atomic(journal,JSON.stringify({before,after:files}))
  try {
    current.forEach((p,i)=>atomic(p,files[i]))
    for(let n=0;n<6;n++) {
      await sleep(2500)
      const live = await catalog().catch(()=>new Map())
      if(changes.every(c=>Object.entries(c.added).every(([k,v])=>Math.abs(live.get(c.id)?.[k]-v)<0.001))) {
        fs.writeFileSync(path.join(backup,'changes.json'),JSON.stringify(result))
        fs.unlinkSync(journal)
        return {...result,backup}
      }
    }
    throw Error('Hot reload verification failed')
  } catch(e) { restore(); throw e }
}

if(process.argv[1] && path.resolve(process.argv[1])===fileURLToPath(import.meta.url)) {
  const apply = process.argv[2]==='--apply'
  let result
  try { result = await run(apply) }
  catch(e) { result={checked:new Date(),error:e.message}; process.exitCode=1 }
  // Retry missing assets even when the catalog is unchanged or its host is offline.
  if (apply) {
    try {
      const {syncArt} = await import('./art.mjs')
      result.art = await syncArt()
      if (result.art.failed.length) process.exitCode=1
    } catch(e) { result.art={error:e.message}; process.exitCode=1 }
  }
  console.log(JSON.stringify(result))
  if(apply) atomic(path.join(here,'status.json'),JSON.stringify(result))
}
