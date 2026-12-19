import fs from 'node:fs'
import path from 'node:path'
import {execFile} from 'node:child_process'
import {promisify} from 'node:util'
import {fileURLToPath} from 'node:url'
import {crc32} from 'node:zlib'

const here = path.dirname(fileURLToPath(import.meta.url))
const root = path.resolve(here,'../current/backend/resources/ill')
const variants = ['illLow','ill','illBlur']
const execute = promisify(execFile)
export function validatePng(data) {
  if (data.length < 100 || data.toString('hex',0,8)!=='89504e470d0a1a0a' ||
      data.toString('ascii',12,16)!=='IHDR' || data.readUInt32BE(8)!==13) throw Error('Invalid PNG')
  const w=data.readUInt32BE(16), h=data.readUInt32BE(20)
  if (!w || !h || w*h>32000000) throw Error('Invalid image dimensions')
  let pixels=false
  for(let i=8;i+12<=data.length;) {
    const end=i+8+data.readUInt32BE(i)
    if(end+4>data.length || crc32(data.subarray(i+4,end))!==data.readUInt32BE(end)) throw Error('Corrupt PNG')
    const type=data.toString('ascii',i+4,i+8)
    if(type==='IDAT') pixels=true
    i=end+4
    if(type==='IEND' && pixels && i===data.length) return
  }
  throw Error('Incomplete PNG')
}

async function fetchArt(id,variant) {
  const url='https://raw.githubusercontent.com/Catrong/phi-plugin-ill/main/'+variant+'/'+encodeURIComponent(id)+'.png'
  const {stdout}=await execute('C:/Windows/System32/curl.exe',['-q','-gfsS','--max-time','16',url],
      {encoding:'buffer',maxBuffer:16777216,windowsHide:true,timeout:18000})
  validatePng(stdout)
  return stdout
}

export async function syncArt(base=here, target=root, download=fetchArt) {
  const ids=new Set()
  const backups=path.join(base,'backups')
  if(fs.existsSync(backups)) for(const entry of fs.readdirSync(backups).sort().reverse()) {
    const file=path.join(backups,entry,'changes.json')
    if(!fs.existsSync(file)) continue
    for(const {newSong,id} of JSON.parse(fs.readFileSync(file,'utf8')).changes) {
      if(newSong && typeof id==='string' && /^[^\\/:*?"<>|\x00-\x1f]{1,240}$/.test(id)) ids.add(id)
    }
  }
  const jobs=[]
  for(const variant of variants) for(const id of ids) {
    const dest=path.join(target,variant,id+'.png')
    if(!fs.existsSync(dest)) jobs.push({id,variant,dest})
  }
  const report={saved:[],failed:[],pending:jobs.length}
  const queue=jobs.slice(0,12)
  async function worker(){
    while(queue.length){
      const {id,variant,dest}=queue.shift()
      const tmp=dest+'.'+process.pid+'.part'
      try{
        const data=await download(id,variant)
        fs.writeFileSync(tmp,data,{flag:'wx'})
        try { fs.linkSync(tmp,dest) } finally { fs.unlinkSync(tmp) }
        report.saved.push({id,variant,bytes:data.length})
        report.pending--
      } catch(e) { report.failed.push({id,variant,error:e.message.slice(-240)}) }
    }
  }
  if(queue.length) await Promise.all(Array.from({length:4},worker))
  return report
}
if(process.argv[1] && path.resolve(process.argv[1])===fileURLToPath(import.meta.url)) console.log(JSON.stringify(await syncArt()))
