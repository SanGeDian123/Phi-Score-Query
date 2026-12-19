import {build} from 'vite';
import {execFileSync} from 'node:child_process';
process.env.PSQ_TEST_PWA='1';
process.env.PSQ_BUILD_DIR ||= 'dist/test';
execFileSync(process.execPath,['node_modules/typescript/bin/tsc','--noEmit'],{stdio:'inherit'});
await build();
