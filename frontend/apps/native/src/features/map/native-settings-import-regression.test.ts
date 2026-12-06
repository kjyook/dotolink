import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';

const { fileURLToPath } = require('node:url') as { fileURLToPath(url: URL): string };

type TestRequire = { (name: string): any; resolve(name: string): string };
const { createRequire } = require('node:module') as {
  createRequire(filename: string | URL): TestRequire;
};
const { dirname, join } = require('node:path') as {
  dirname(filename: string): string;
  join(...paths: string[]): string;
};
const { createContext, runInContext } = require('node:vm') as {
  createContext(sandbox: Record<string, unknown>): Record<string, any>;
  runInContext(code: string, context: Record<string, any>, options?: { filename: string }): any;
};

// Use the installed, locked Metro transformer/loader and RN lazy export/emitter
// implementations. Only UI dependencies and native bridges are doubles; no OS,
// GPS, network, device installation or global error-handler changes are involved.
const appRequire = createRequire(new URL('../../../package.json', import.meta.url));
const presetRequire = createRequire(appRequire.resolve('babel-preset-expo'));
const expoRequire = createRequire(appRequire.resolve('expo/package.json'));
const metroRequire = createRequire(expoRequire.resolve('metro'));
const babel = presetRequire('@babel/core');
const generate = presetRequire('@babel/generator').default;
const importExportPlugin = expoRequire('metro-transform-plugins').importExportPlugin;
const collectDependencies = metroRequire(
  join(
    dirname(expoRequire.resolve('metro/package.json')),
    'src/ModuleGraph/worker/collectDependencies.js',
  ),
).default;
const rnRoot = dirname(appRequire.resolve('react-native/package.json'));
const rnRequire = createRequire(appRequire.resolve('react-native'));
const asyncPath = metroRequire.resolve('metro-runtime/src/modules/asyncRequire');
const loader = readFileSync(metroRequire.resolve('metro-runtime/src/polyfills/require.js'), 'utf8');
const realNativeFiles = new Set([
  join(rnRoot, 'index.js'),
  join(rnRoot, 'Libraries/PushNotificationIOS/PushNotificationIOS.js'),
  join(rnRoot, 'Libraries/PushNotificationIOS/NativePushNotificationManagerIOS.js'),
  join(rnRoot, 'src/private/specs_DEPRECATED/modules/NativePushNotificationManagerIOS.js'),
  join(rnRoot, 'Libraries/EventEmitter/NativeEventEmitter.js'),
]);
const transformed = new Map<string, { code: string; dependencies: string[] }>();

function compile(source: string, filename: string) {
  const key = filename + '\n' + source;
  const cached = transformed.get(key);
  if (cached) return cached;
  const parsed = babel.transformSync(source, {
    filename,
    configFile: false,
    babelrc: false,
    ast: true,
    code: false,
    presets: [
      [
        presetRequire.resolve('@react-native/babel-preset'),
        {
          disableImportExportTransform: true,
          enableBabelRuntime: false,
        },
      ],
    ],
  });
  const { ast } = babel.transformFromAstSync(parsed.ast, undefined, {
    configFile: false,
    babelrc: false,
    ast: true,
    code: false,
    plugins: [
      [
        importExportPlugin,
        {
          importDefault: 'metroImportDefault',
          importAll: 'metroImportAll',
        },
      ],
    ],
  });
  const result = collectDependencies(ast, {
    allowOptionalDependencies: false,
    asyncRequireModulePath: asyncPath,
    dependencyMapName: '_dependencyMap',
    dynamicRequires: 'reject',
    inlineableCalls: ['metroImportDefault', 'metroImportAll'],
    keepRequireNames: true,
    unstable_allowRequireContext: false,
  });
  const compiled = {
    code: generate(ast).code,
    dependencies: result.dependencies.map((dependency: { name: string }) => dependency.name),
  };
  transformed.set(key, compiled);
  return compiled;
}

function runtime() {
  const settings = vi.fn(async () => undefined);
  const focus = vi.fn();
  const nativeModules: string[] = [];
  const fatals: Error[] = [];
  const interactions: (() => void)[] = [];
  const sandbox: any = createContext({
    __DEV__: false,
    __METRO_GLOBAL_PREFIX__: '',
    console,
    ErrorUtils: { reportFatalError: (error: Error) => fatals.push(error) },
  });
  sandbox.global = sandbox;
  runInContext(loader, sandbox);
  let nextId = 0;
  const ids = new Map<string, number>();
  const defineValue = (key: string, value: unknown): number => {
    const existing = ids.get(key);
    if (existing !== undefined) return existing;
    const id = nextId++;
    ids.set(key, id);
    sandbox.__d(
      (_global: unknown, _require: unknown, _default: unknown, _all: unknown, module: any) => {
        module.exports = value;
      },
      id,
      [],
    );
    return id;
  };
  const safeLeaves: Record<string, unknown> = {
    Linking: { openSettings: settings },
    AppState: { currentState: 'active' },
    AccessibilityInfo: { setAccessibilityFocus: focus },
    InteractionManager: {
      runAfterInteractions: (fn: () => void) => {
        interactions.push(fn);
        return { cancel: vi.fn() };
      },
    },
    Platform: { OS: 'ios' },
    warnOnce: () => undefined,
  };
  const defineSource = (key: string, source: string, filename: string): number => {
    const existing = ids.get(key);
    if (existing !== undefined) return existing;
    const id = nextId++;
    ids.set(key, id);
    const compiled = compile(source, filename);
    const dependencies = compiled.dependencies.map((name: string): number => {
      if (name === 'react-native') return defineNative(join(rnRoot, 'index.js'));
      if (name === asyncPath)
        return defineSource(asyncPath, readFileSync(asyncPath, 'utf8'), asyncPath);
      if (name === 'invariant') return defineValue(name, rnRequire('invariant'));
      if (!name.startsWith('.')) throw Error('Unexpected reproduction dependency: ' + name);
      const path = join(dirname(filename), name);
      return defineNative(path.endsWith('.js') ? path : path + '.js');
    });
    const factory = runInContext(
      '(function(global, require, metroImportDefault, metroImportAll, module, exports, _dependencyMap) {' +
        compiled.code +
        '\n})',
      sandbox,
      { filename },
    );
    sandbox.__d(factory, id, dependencies);
    return id;
  };
  const defineNative = (path: string): number => {
    if (realNativeFiles.has(path)) return defineSource(path, readFileSync(path, 'utf8'), path);
    if (path.endsWith('/TurboModuleRegistry.js'))
      return defineValue(path, {
        get: (name: string) => {
          nativeModules.push(name);
          return null; // The legacy notification manager is absent in this binary.
        },
      });
    if (path.endsWith('/ReactNative/RendererProxy.js')) {
      return defineValue(path, { findNodeHandle: () => 42 });
    }
    const leaf = path.split('/').pop()!.replace(/\.js$/, '');
    return defineValue(path, { __esModule: true, default: safeLeaves[leaf] ?? {} });
  };
  return {
    settings,
    focus,
    nativeModules,
    fatals,
    run(source: string, filename: string) {
      return sandbox.__r(defineSource('entry:' + filename, source, filename));
    },
    finishInteractions: () => interactions.splice(0).forEach((task) => task()),
  };
}

// Preserve the actual production function body and its RN imports. Full
// MapHome -> notice -> this opener is also exercised in the composition suite.
function productionOpener() {
  const filename = fileURLToPath(new URL('./map-validation-screen.tsx', import.meta.url));
  const ast = babel.parseSync(readFileSync(filename, 'utf8'), {
    filename,
    configFile: false,
    babelrc: false,
    parserOpts: { plugins: ['typescript', 'jsx'] },
  });
  let opener: any;
  babel.traverse(ast, {
    ObjectProperty(path: any) {
      if (path.node.key.name === 'openDeviceSettings') {
        if (opener) throw Error('Ambiguous production opener');
        opener = path.node.value;
      }
    },
  });
  if (!opener) throw Error('Production opener missing');
  const imports = ast.program.body
    .filter(
      (node: any) => node.type === 'ImportDeclaration' && node.source.value === 'react-native',
    )
    .map((node: any) => generate(node).code)
    .join('\n');
  return { filename, source: imports + '\nexport const open = ' + generate(opener).code + ';' };
}
const flush = async () => {
  for (let i = 0; i < 15; ++i) await Promise.resolve();
};

describe('locked RN/Metro Settings runtime import regression (#1302)', () => {
  it.each(['settings', 'back'] as const)(
    'reproduces the legacy notification fatal for unsafe namespace %s',
    async (path) => {
      const r = runtime();
      const body =
        path === 'settings'
          ? "export const open = () => import('react-native').then(({ Linking }) => Linking.openSettings());"
          : "export const open = () => import('react-native').then(({ InteractionManager }) => InteractionManager.runAfterInteractions(() => undefined)).catch(() => undefined);";
      const module = r.run(body, 'unsafe-' + path + '.ts');
      await Promise.resolve(module.open()).catch(() => undefined);
      await flush();
      expect(r.nativeModules).toContain('PushNotificationManager');
      expect(r.fatals.some((error) => error.message.includes('requires a non-null argument'))).toBe(
        true,
      );
      expect(r.settings).not.toHaveBeenCalled();
    },
  );
  it('runs the actual map opener without initializing the unrelated legacy native module', async () => {
    const r = runtime();
    const { source, filename } = productionOpener();
    const module = r.run(source, filename);
    await module.open();
    expect(r.settings).toHaveBeenCalledOnce();
    expect(r.focus).not.toHaveBeenCalled();
    expect(r.nativeModules).toEqual([]);
    expect(r.fatals).toEqual([]);
  });
  it('runs the actual Back helper with one deferred focus and no Settings/native notification access', async () => {
    const r = runtime();
    const filename = fileURLToPath(new URL('../../app/map-entry-epoch.ts', import.meta.url));
    const module = r.run(readFileSync(filename, 'utf8'), filename);
    module.deferNativeSettingsReturnFocus(() => ({}));
    await flush();
    r.finishInteractions();
    expect(r.focus).toHaveBeenCalledExactlyOnceWith(42);
    expect(r.settings).not.toHaveBeenCalled();
    expect(r.nativeModules).toEqual([]);
    expect(r.fatals).toEqual([]);
  });
});
