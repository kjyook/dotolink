const fs = require('node:fs');
const path = require('node:path');
const {pathToFileURL} = require('node:url');
const native = path.resolve(__dirname, '../../../..');
const root = path.resolve(native, '../../..');
const output = process.argv[2], nonce = process.argv[3];
if (process.argv.length !== 4 || !path.isAbsolute(output) || !/^[a-f0-9-]{36}$/.test(nonce ?? '')) throw new Error('One private bundle output required');
(async () => {
 const vitest = require.resolve('vitest/package.json', {paths: [root]});
 const {build} = await import(pathToFileURL(require.resolve('vite', {paths: [path.dirname(vitest)]})).href);
 const result = await build({configFile: false, envDir: false, root: native, publicDir: false, logLevel: 'error',
  plugins: [{name: 'native-preview-declaration-erasure', enforce: 'pre', load(id) {
   if (!id.endsWith('/expo-modules-core/src/ts-declarations/global.ts')) return;
   const text = fs.readFileSync(id, 'utf8');
   if (!text.includes('declare namespace ExpoGlobal') || !text.includes('declare global')) throw new Error('Expo declaration shape changed');
   return 'export {};'; // Metro/TypeScript erase this declaration-only installed module.
  }}],
  resolve: {alias: [{find: /^react-native$/, replacement: path.join(__dirname, 'react-native-web.mjs')}],
   extensions: ['.web.tsx', '.web.ts', '.web.jsx', '.web.js', '.tsx', '.ts', '.jsx', '.js', '.json'],
   mainFields: ['browser', 'module', 'main'], conditions: ['browser', 'module', 'import', 'default']},
  define: {'global': 'globalThis', 'process.env.NODE_ENV': '"production"', 'process.env': '{}', 'process.platform': '"web"', '__DEV__': 'false'},
  build: {commonjsOptions: {include: [/node_modules/, /live-enrichment-preview\/.*\.cjs$/]}, write: false, target: 'es2022', minify: false, assetsInlineLimit: 16777216,
   lib: {entry: path.join(__dirname, 'main.tsx'), formats: ['es'], fileName: 'preview'}, emptyOutDir: false},
 });
 const chunks = (Array.isArray(result) ? result : [result]).flatMap(value => value.output ?? []);
 if (chunks.length !== 1 || chunks[0].type !== 'chunk' || !chunks[0].isEntry) throw new Error('One self-contained preview bundle required');
 fs.writeFileSync(output, chunks[0].code, {flag: 'wx', mode: 0o600});
 // Vite's non-watch build has awaited bundle.close and worker shutdown before returning.
 fs.writeFileSync(path.join(path.dirname(output), '.bundle-cleanup-' + nonce), 'BUNDLE_CLOSED ' + nonce + ' ' + process.pid + '\n', {flag: 'wx', mode: 0o600});
})().catch(error => {console.error('Native preview bundle failed:', error.message); process.exitCode = 1;});
