// Standalone public-site build. It never writes to the web app's dist or PWA metadata.
import { build } from 'vite';
import react from '@vitejs/plugin-react';
import { createHash } from 'node:crypto';
import { readdir, readFile, writeFile, mkdir, copyFile } from 'node:fs/promises';
import { resolve, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const stage = resolve(root, '.runtime/homepage-build');
const {productVersion} = JSON.parse(await readFile(join(root,'release.config.json')));
const hash = data => createHash('sha256').update(data).digest('hex');
const id = 'psq-home-' + new Date().toISOString().replace(/\D/g,'').slice(0,17);

await build({
  configFile: false, root, publicDir: false, base: '/assets/' + id + '/',
  define: { __PSQ_BUILD_ID__: JSON.stringify('homepage') },
  plugins: [{
    name: 'homepage-only', enforce: 'pre',
    transform(code, file) {
      if (file.endsWith('/src/main.tsx')) {
        // Keep the existing launch policy, preview route and legacy #scores / standalone redirect.
        const webRoute = code.indexOf('const Entry =');
        const landingRoute = code.indexOf('isWebsitePreview(location.pathname', webRoute);
        if (webRoute < 0 || landingRoute < 0) throw Error('Unexpected entry format');
        const source = code.slice(0, webRoute) + 'const Entry = ' + code.slice(landingRoute);
        const stripped = source.replace(/^const App = lazy.*$/m, '').replace('{Entry === App ? <StartupReady><App /></StartupReady> : <Entry />}','<Entry />');
        if (/\bApp\b/.test(stripped)) throw Error('App import must not be packaged');
        return stripped;
      }
      if (file.endsWith('/src/landing.css')) return code.replace('/fonts/psq-landing.woff2','../public/fonts/psq-landing.woff2');
    }
  },react()],
  build: { outDir:stage, emptyOutDir:true, target:'es2022', assetsDir:'', assetsInlineLimit:0,
    rolldownOptions:{input:join(root,'src/main.tsx'),output:{codeSplitting:false}} }
});
const files = await readdir(stage);
if (!files.every(f=>/^(?:[\w-]+\.(js|css|woff2)|psq-qq-group-[\w-]+\.jpg)$/.test(f)) || files.some(f=>/^App-/.test(f))) throw Error('Unexpected website assets');
const entry = files.filter(f=>f.endsWith('.js'));
const css = files.filter(f=>f.endsWith('.css'));
if (entry.length!==1 || css.length!==1 || !files.some(f=>f.startsWith('psq-landing-'))) throw Error('Missing standalone assets');
const html = (await readFile(join(root,'index.html'),'utf8'))
  .replace('    <script type="module" src="/src/main.tsx"></script>', '')
  .replace('</head>', '<link rel="stylesheet" href="/assets/'+id+'/'+css[0]+'">\n    <script type="module" src="/assets/'+id+'/'+entry[0]+'"></script>\n  </head>');
if (html.includes('/src/main.tsx')) throw Error('Unexpected HTML entry');
await writeFile(join(stage,'index.html'),html);
const out = join(root,'packages',id);
const folder = join(out,id);
await mkdir(folder,{recursive:true});
const hashes = {};
for(const name of [...files,'index.html']){
  const content = await readFile(join(stage,name));
  hashes[name] = hash(content);
  await writeFile(join(folder,name),content);
}
await writeFile(join(out,'homepage.json'),JSON.stringify({id,productVersion,hashes},null,2));
await copyFile(join(root,'deploy/Deploy-Homepage.ps1'),join(out,'Deploy-Homepage.ps1'));
for(const action of ['Install','Rollback']) {
  const command = [
    '@echo off',
    'powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Deploy-Homepage.ps1"' + (action === 'Rollback' ? ' -Rollback' : ''),
    'set "status=%ERRORLEVEL%"',
    'if not "%status%"=="0" echo Failed. Review the messages above.',
    'pause',
    'exit /b %status%',
    ''
  ];
  await writeFile(join(out,action+'-Homepage.cmd'),command.join('\r\n'));
}
console.log('Homepage only:',out);
