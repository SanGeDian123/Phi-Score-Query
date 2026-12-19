import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { readFile, readdir, writeFile } from 'node:fs/promises';
import { resolve, join } from 'node:path';
import release from './release.config.json';
import access from './access.config.json';
const beta = process.env.PSQ_TEST_PWA === '1';
const prefix = beta ? '/test' : '';
const version = beta ? 'Pre-0.9.8.3' : release.productVersion;
const buildId = process.env.PSQ_WEB_BUILD || version + '-web.' + release.webRevision + '+' + new Date().toISOString().replace(/[-:.]/g, '');
if (!/^[A-Za-z0-9+_.-]+$/.test(buildId)) throw new Error('Invalid PSQ_WEB_BUILD identifier');
const output = resolve(process.env.PSQ_BUILD_DIR || 'dist');
async function files(dir: string, prefix = ''): Promise<string[]> {
  const result: string[] = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) { const path = prefix + '/' + entry.name; if (entry.isDirectory()) result.push(...await files(join(dir, entry.name), path)); else result.push(path); }
  return result;
}
export default defineConfig({
  base: prefix + '/',
  plugins: [react(), { name: 'psq-pwa-release', async closeBundle() {
    const shell = (await files(output)).filter(p => !['/sw.js', '/release.json'].includes(p));
    let template = await readFile('server/sw-template.js', 'utf8');
    if (beta) {
      const manifest = JSON.parse(await readFile('public/manifest.webmanifest', 'utf8'));
      Object.assign(manifest, { id: '/test/', scope: '/test/', start_url: '/test/', name: 'Phi Score Query 测试版', short_name: 'PSQ 测试版' });
      for (const icon of manifest.icons) icon.src = prefix + icon.src;
      await writeFile(join(output,'manifest.webmanifest'), JSON.stringify(manifest));
      template = template.replaceAll('psq-shell-', 'psq-test-shell-').replaceAll('psq-art-v1','psq-test-art-v1')
        .replaceAll("'/index.html'", "'/test/index.html'").replace("if (url.origin !== self.location.origin) continue;", "if (url.origin !== self.location.origin || !url.pathname.startsWith('/test/')) continue;")
        .replace("if (req.mode === 'navigate')", "if (req.mode === 'navigate' && url.pathname.startsWith('/test/'))");
    }
    await writeFile(join(output, 'sw.js'), template.replace('__BUILD_ID__', buildId).replace('__PRECACHE__', JSON.stringify(shell.map(path => prefix + path))).replace('__AUTO_ACTIVATE__', JSON.stringify(!access.newWebLogins || access.openAfterCountdown)));
    await writeFile(join(output, 'release.json'), JSON.stringify({ productVersion: version, webBuild: buildId, apiVersion: release.apiVersion, builtAt: new Date().toISOString() }));
  } }],
  define: { __PSQ_BUILD_ID__: JSON.stringify(buildId) },
  build: { outDir: process.env.PSQ_BUILD_DIR || 'dist', emptyOutDir: true, target: 'es2022' },
});
