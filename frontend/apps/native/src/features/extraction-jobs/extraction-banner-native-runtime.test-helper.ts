import { readFileSync } from 'node:fs';

// Native's tsconfig intentionally omits Node globals; keep these test-only APIs local.
type TestRequire = { (id: string): any; resolve(id: string): string };
const { createRequire } = require('node:module') as {
  createRequire(filename: string): TestRequire;
};
const { dirname } = require('node:path') as { dirname(filename: string): string };
const { runInNewContext } = require('node:vm') as {
  runInNewContext(code: string, context: object, options: { filename: string }): Function;
};

// Exercise installed NativeWind with synthetic native host metrics for this banner.
// Only native host APIs are stubbed; React, JSX interop and style resolution are real.
export function createExtractionBannerStyleProbe({
  platform, width, fontScale,
}: { readonly platform: 'ios' | 'android'; readonly width: number; readonly fontScale: number }) {
  const require = createRequire(import.meta.url);
  const React = require('react') as typeof import('react');
  const { renderToStaticMarkup } = require('react-dom/server') as typeof import('react-dom/server');
  const runtime = dirname(require.resolve('react-native-css-interop/package.json'));
  const cache = new Map<string, { exports: any }>();
  const isolatedGlobal = {};
  const subscription = () => ({ remove() {} });
  const native = {
    Platform: { OS: platform, select: (values: any) => values[platform] ?? values.native ?? values.default },
    Appearance: { getColorScheme: () => 'light', addChangeListener: subscription },
    AppState: { currentState: 'active', addEventListener: subscription },
    AccessibilityInfo: {
      isReduceMotionEnabled: () => Promise.resolve(false),
      addEventListener: subscription,
    },
    Dimensions: { get: () => ({ width, height: 844, fontScale, scale: 3 }), addEventListener: subscription },
    PixelRatio: { get: () => 3, getFontScale: () => fontScale },
    I18nManager: { isRTL: false },
    StyleSheet: { hairlineWidth: 1 / 3, create: (value: unknown) => value },
  };

  function load(filename: string): any {
    // Match Metro's native module resolution instead of Node's web/default entry.
    if (filename === `${runtime}/dist/runtime/api.js`)
      filename = `${runtime}/dist/runtime/api.native.js`;
    const existing = cache.get(filename);
    if (existing) return existing.exports;
    const module = { exports: {} };
    cache.set(filename, module);
    const localRequire = createRequire(filename);
    const wrapper = runInNewContext(
      `(function(require, module, exports) {${readFileSync(filename, 'utf8')}\n})`,
      {
        global: isolatedGlobal,
        process: { env: { NODE_ENV: 'test' } },
        console,
      },
      { filename },
    );
    wrapper(
      (id: string) => {
        if (id === 'react-native') return native;
        if (id.startsWith('.')) return load(localRequire.resolve(id));
        return localRequire(id);
      },
      module,
      module.exports,
    );
    return module.exports;
  }

  const { cssInterop } = load(`${runtime}/dist/runtime/native/api.js`);
  const wrapJSX = load(`${runtime}/dist/runtime/wrap-jsx.js`).default;
  let captured: Record<string, any> = {};
  let pressed = false;
  function NativePressable(props: Record<string, any>) {
    captured = {
      ...props,
      style: typeof props.style === 'function' ? props.style({ pressed }) : props.style,
    };
    return null;
  }
  cssInterop(NativePressable, { className: 'style' });
  const jsx = wrapJSX(React.createElement);

  return (props: Record<string, any>, isPressed = false): Record<string, any> => {
    pressed = isPressed;
    renderToStaticMarkup(jsx(NativePressable, { ...props, children: null }));
    return {
      ...captured,
      style: Object.assign({}, ...[captured.style].flat(Infinity).filter(Boolean)),
    };
  };
}
