import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import bootstrapSource from './basemap-bootstrap.ts?raw';
import rootSource from '../../../index.ts?raw';
import canvasSource from './local-map-canvas.tsx?raw';
import screenSource from './map-validation-screen.tsx?raw';
import rootOwnerSource from './basemap-root.tsx?raw';

const addHeader = vi.fn(() => 'pinpop-maptiler-user-agent');
const removeHeader = vi.fn();
const addUrlSearchParam = vi.fn();
const addUrlTransform = vi.fn();
const removeUrlTransform = vi.fn();
const clear = vi.fn();
const onLog = vi.fn();
const setLogLevel = vi.fn();

vi.mock('@maplibre/maplibre-react-native', () => ({
  LogManager: { onLog, setLogLevel },
  TransformRequestManager: {
    addHeader,
    addUrlSearchParam,
    addUrlTransform,
    clear,
    removeHeader,
    removeUrlTransform,
  },
}));

const SENTINEL_KEY = 'pinpop-native-sentinel-key';

interface RuntimeGlobal {
  __DEV__?: boolean;
}

function configure({
  dev,
  key,
  mode,
}: {
  readonly dev: boolean;
  readonly key?: string;
  readonly mode?: string;
}): void {
  (globalThis as RuntimeGlobal).__DEV__ = dev;

  if (mode === undefined) {
    delete process.env.EXPO_PUBLIC_PINPOP_BASEMAP;
  } else {
    process.env.EXPO_PUBLIC_PINPOP_BASEMAP = mode;
  }

  if (key === undefined) {
    delete process.env.EXPO_PUBLIC_MAPTILER_API_KEY;
  } else {
    process.env.EXPO_PUBLIC_MAPTILER_API_KEY = key;
  }
}

async function loadBootstrap() {
  vi.resetModules();
  return import('./basemap-bootstrap');
}

beforeEach(() => {
  vi.clearAllMocks();
});

afterEach(() => {
  delete (globalThis as RuntimeGlobal).__DEV__;
  delete process.env.EXPO_PUBLIC_PINPOP_BASEMAP;
  delete process.env.EXPO_PUBLIC_MAPTILER_API_KEY;
});

describe('MapLibre log guard (R12 / AC5)', () => {
  it('installs itself through LogManager.onLog and never raises the log level', async () => {
    const bootstrap = await loadBootstrap();

    bootstrap.installMapLibreLogGuard();

    expect(onLog).toHaveBeenCalledTimes(1);
    expect(setLogLevel).not.toHaveBeenCalled();
  });

  it.each([
    ['TransformRequest', 'iOS request-transform diagnostics'],
    ['TransformRequestInterceptor', 'Android request-transform diagnostics'],
  ])('suppresses %s debug events (%s)', async (tag) => {
    const { shouldSuppressMapLibreLog } = await loadBootstrap();

    expect(
      shouldSuppressMapLibreLog({
        level: 'debug',
        tag,
        message: "  Header [pinpop-maptiler-user-agent]: APPLIED 'User-Agent: PinPopNativeMap/1'",
      }),
    ).toBe(true);
  });

  it('suppresses any event whose message could echo the keyed style URL', async () => {
    const { shouldSuppressMapLibreLog } = await loadBootstrap();

    expect(
      shouldSuppressMapLibreLog({
        level: 'error',
        tag: 'Mbgl-HttpRequest',
        message: `Request failed: https://api.maptiler.com/maps/streets-v4/style.json?key=${SENTINEL_KEY}`,
      }),
    ).toBe(true);
    expect(
      shouldSuppressMapLibreLog({
        level: 'warn',
        tag: 'Mbgl',
        message: `resource load failed for key=${SENTINEL_KEY}`,
      }),
    ).toBe(true);
  });

  it('passes unrelated MapLibre events through unchanged', async () => {
    const { shouldSuppressMapLibreLog } = await loadBootstrap();

    for (const event of [
      { level: 'error', tag: 'Mbgl-Style', message: 'Failed to parse local style layer' },
      { level: 'warn', tag: 'Mbgl', message: 'Unsupported layer type' },
      { level: 'debug', tag: 'Mbgl-HttpRequest', message: 'Request finished' },
    ] as const) {
      expect(shouldSuppressMapLibreLog(event)).toBe(false);
    }
  });
});

describe('MapTiler User-Agent transform (R11 / R13 / AC5)', () => {
  it('registers the exact stable header once for a release-safe provider config', async () => {
    configure({ dev: false, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();
    bootstrap.configureMapTilerUserAgentIfReleaseSafe();

    expect(addHeader).toHaveBeenCalledTimes(1);
    expect(addHeader).toHaveBeenCalledWith({
      id: 'pinpop-maptiler-user-agent',
      match: '^https://api\\.maptiler\\.com/',
      name: 'User-Agent',
      value: 'PinPopNativeMap/1',
    });
    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(true);
  });

  it.each([
    ['debug runtime with a valid key', { dev: true, key: SENTINEL_KEY, mode: 'maptiler' }],
    ['missing key', { dev: false, key: undefined, mode: 'maptiler' }],
    ['invalid mode', { dev: false, key: SENTINEL_KEY, mode: 'MAPTILER' }],
    ['local default', { dev: false, key: SENTINEL_KEY, mode: undefined }],
  ] as const)('registers nothing for a %s', async (_label, options) => {
    configure(options);

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();

    expect(addHeader).not.toHaveBeenCalled();
    expect(addUrlSearchParam).not.toHaveBeenCalled();
    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(false);
  });

  it('never passes the public key to any transform', async () => {
    configure({ dev: false, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();

    expect(JSON.stringify(addHeader.mock.calls)).not.toContain(SENTINEL_KEY);
    expect(addUrlSearchParam).not.toHaveBeenCalled();
    expect(addUrlTransform).not.toHaveBeenCalled();
    expect(clear).not.toHaveBeenCalled();
  });
});

describe('Native V3 validation default-style redirect (R10)', () => {
  it('uses the bootstrap transport owner and removes the exact transform once', async () => {
    const bootstrap = await loadBootstrap();
    const result = bootstrap.acquireNativeV3PreviewDefaultStyleRedirect();

    expect(result.kind).toBe('started');
    expect(addUrlTransform).toHaveBeenCalledExactlyOnceWith({
      id: 'pinpop-native-v3-default-style-redirect',
      match: '^https://demotiles\\.maplibre\\.org/style\\.json$',
      find: '^https://demotiles\\.maplibre\\.org/style\\.json$',
      replace:
        'data:application/json,%7B%22version%22%3A8%2C%22sources%22%3A%7B%7D%2C%22layers%22%3A%5B%5D%7D',
    });

    if (result.kind !== 'started') {
      return;
    }

    result.session.release();
    result.session.release();
    expect(removeUrlTransform).toHaveBeenCalledExactlyOnceWith(
      'pinpop-native-v3-default-style-redirect',
    );
  });
});

describe('Bootstrap disposer (R34)', () => {
  it('removes the exact stable id and is idempotent', async () => {
    configure({ dev: false, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();
    bootstrap.disposeMapTilerBootstrap();
    bootstrap.disposeMapTilerBootstrap();

    expect(removeHeader).toHaveBeenCalledTimes(1);
    expect(removeHeader).toHaveBeenCalledWith('pinpop-maptiler-user-agent');
    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(false);
  });

  it('is a no-op when nothing was registered', async () => {
    configure({ dev: true, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();
    bootstrap.disposeMapTilerBootstrap();

    expect(removeHeader).not.toHaveBeenCalled();
  });
});

describe('Root ownership of the transform (R34 / AC5)', () => {
  it('leaves the pre-root registration unowned so the first root can release it', async () => {
    configure({ dev: false, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();

    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(true);
    expect(bootstrap.getActiveRootOwnerCount()).toBe(0);

    const release = bootstrap.acquireMapTilerBootstrap();

    // Already registered before the root existed, so acquiring adds no header.
    expect(addHeader).toHaveBeenCalledTimes(1);
    expect(bootstrap.getActiveRootOwnerCount()).toBe(1);

    release();

    expect(removeHeader).toHaveBeenCalledExactlyOnceWith('pinpop-maptiler-user-agent');
    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(false);
    expect(bootstrap.getActiveRootOwnerCount()).toBe(0);
  });

  it('re-registers on a remount inside the same JS runtime', async () => {
    configure({ dev: false, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();
    bootstrap.acquireMapTilerBootstrap()();

    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(false);

    // `index.ts` is not re-evaluated when the native surface restarts, so the
    // new root has to bring the transform back itself.
    const release = bootstrap.acquireMapTilerBootstrap();

    expect(addHeader).toHaveBeenCalledTimes(2);
    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(true);

    release();
  });

  it('keeps the transform while two root lifetimes overlap', async () => {
    configure({ dev: false, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    bootstrap.configureMapTilerUserAgentIfReleaseSafe();

    const releaseOld = bootstrap.acquireMapTilerBootstrap();
    const releaseNew = bootstrap.acquireMapTilerBootstrap();

    expect(bootstrap.getActiveRootOwnerCount()).toBe(2);

    // A late cleanup from the outgoing root must not remove a transform the
    // incoming root is already relying on.
    releaseOld();

    expect(removeHeader).not.toHaveBeenCalled();
    expect(bootstrap.isMapTilerUserAgentRegistered()).toBe(true);

    releaseNew();

    expect(removeHeader).toHaveBeenCalledTimes(1);
  });

  it('makes a repeated release a no-op', async () => {
    configure({ dev: false, key: SENTINEL_KEY, mode: 'maptiler' });

    const bootstrap = await loadBootstrap();

    const release = bootstrap.acquireMapTilerBootstrap();

    release();
    release();
    release();

    expect(removeHeader).toHaveBeenCalledTimes(1);
    expect(bootstrap.getActiveRootOwnerCount()).toBe(0);
  });

  it.each([
    ['local default', { dev: false, key: SENTINEL_KEY, mode: undefined }],
    ['debug runtime', { dev: true, key: SENTINEL_KEY, mode: 'maptiler' }],
    ['unconfigured', { dev: false, key: undefined, mode: 'maptiler' }],
  ] as const)('takes ownership without registering anything in %s', async (_label, options) => {
    configure(options);

    const bootstrap = await loadBootstrap();
    const release = bootstrap.acquireMapTilerBootstrap();

    // The gate that mounts the app is not conditional on the provider config,
    // so the repository default must still acquire, release and register zero
    // headers.
    expect(bootstrap.getActiveRootOwnerCount()).toBe(1);
    expect(addHeader).not.toHaveBeenCalled();

    release();

    expect(removeHeader).not.toHaveBeenCalled();
    expect(bootstrap.getActiveRootOwnerCount()).toBe(0);
  });
});

describe('Root owner wiring (R34 / AC5)', () => {
  it('keeps the factory pure and gates the app behind a layout effect', () => {
    // A React render must not run native side effects, so ownership is taken in
    // `useLayoutEffect` and the app is withheld until that has run. Registering
    // while already rendering the app would let the MapLibre `Map` mount before
    // the transform is back on a remount.
    expect(rootOwnerSource).toContain('useLayoutEffect(() => {');
    expect(rootOwnerSource).toContain('const release = acquireMapTilerBootstrap();');
    expect(rootOwnerSource).toContain('return release;');
    expect(rootOwnerSource).toContain('return transportOwned ? <BaseApp /> : null;');
    expect(rootOwnerSource).not.toMatch(/useMemo\(|useState\([^)]*acquireMapTilerBootstrap/);
  });

  it('registers the owning root and keeps the approved bootstrap order', () => {
    expect(rootSource).toContain('const Root = createBasemapRoot(App);');
    expect(rootSource).toContain('registerRootComponent(Root);');
  });

  it('leaves the disposer callable only through the bootstrap owner', () => {
    expect(rootOwnerSource).not.toContain('disposeMapTilerBootstrap');
    expect(canvasSource).not.toContain('acquireMapTilerBootstrap');
    expect(screenSource).not.toContain('acquireMapTilerBootstrap');
  });
});

describe('Bootstrap source and ownership audit (R11 / R12 / R13 / AC8)', () => {
  it('orders the guard, the transform and the root registration', () => {
    const guardIndex = rootSource.indexOf('installMapLibreLogGuard();');
    const transformIndex = rootSource.indexOf('configureMapTilerUserAgentIfReleaseSafe();');
    const rootIndex = rootSource.indexOf('registerRootComponent(Root);');

    expect(guardIndex).toBeGreaterThan(-1);
    expect(transformIndex).toBeGreaterThan(guardIndex);
    expect(rootIndex).toBeGreaterThan(transformIndex);
  });

  it('keeps the bootstrap module the only owner of onLog and the transport calls', () => {
    expect(bootstrapSource).toContain('LogManager.onLog(');
    expect(bootstrapSource).toContain('TransformRequestManager.addHeader({');
    expect(bootstrapSource).toContain('TransformRequestManager.removeHeader(');
    expect(bootstrapSource).toContain('beginNativeV3DefaultStyleRedirect(TransformRequestManager)');

    for (const source of [canvasSource, screenSource, rootSource, rootOwnerSource]) {
      expect(source).not.toContain('LogManager');
      expect(source).not.toContain('TransformRequestManager');
      expect(source).not.toContain('removeHeader');
    }
  });

  it('forbids key-bearing transports, custom key headers and debug log levels', () => {
    for (const source of [
      bootstrapSource,
      canvasSource,
      screenSource,
      rootSource,
      rootOwnerSource,
    ]) {
      expect(source).not.toMatch(/addUrlSearchParam\s*\(/);
      expect(source).not.toContain('X-API-Key');
      expect(source).not.toMatch(/setLogLevel\(\s*["'](debug|verbose)["']\s*\)/);
      expect(source).not.toContain('EXPO_PUBLIC_MAPTILER_API_KEY');
    }
  });

  it('never logs a raw renderer cause from the map surfaces', () => {
    for (const source of [canvasSource, screenSource]) {
      expect(source).not.toMatch(/console\.(log|info|warn|error|debug)\s*\(/);
    }
  });
});
