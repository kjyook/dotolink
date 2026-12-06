import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
const require = createRequire(import.meta.url);
const fromVitest = createRequire(require.resolve('vitest/package.json'));
const { build } = await import(fromVitest.resolve('vite'));
const result = await build({
  configFile: false,
  logLevel: 'error',
  define: { 'process.env.NODE_ENV': '"production"' },
  build: {
    write: false,
    minify: false,
    lib: {
      entry: fileURLToPath(new URL('./sheet-host.tsx', import.meta.url)),
      formats: ['iife'],
      name: 'SheetRegression',
    },
  },
});
const bundle = Array.isArray(result) ? result[0] : result;
const chunk = bundle.output.find((item) => item.type === 'chunk' && item.isEntry);
if (!chunk) throw new Error('Missing actual ProductSheet test bundle');
process.stdout.write(chunk.code);
