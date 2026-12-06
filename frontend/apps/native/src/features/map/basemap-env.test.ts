import { afterEach, describe, expect, it } from 'vitest';

import {
  isReleaseSafeRuntime,
  readNativeBasemapConfig,
  readNativeMapTilerApiKey,
} from './basemap-env';
import envSource from './basemap-env.ts?raw';
import envExample from '../../../.env.example?raw';

const SENTINEL_KEY = 'pinpop-native-sentinel-key';

interface RuntimeGlobal {
  __DEV__?: boolean;
}

function setRuntime(dev: boolean | undefined): void {
  if (dev === undefined) {
    delete (globalThis as RuntimeGlobal).__DEV__;
    return;
  }

  (globalThis as RuntimeGlobal).__DEV__ = dev;
}

function setEnv(mode: string | undefined, key: string | undefined): void {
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

afterEach(() => {
  setEnv(undefined, undefined);
  setRuntime(undefined);
});

describe('Native runtime safety gate (R10)', () => {
  it('treats only an explicit non-debug runtime as release-safe', () => {
    setRuntime(false);
    expect(isReleaseSafeRuntime()).toBe(true);

    setRuntime(true);
    expect(isReleaseSafeRuntime()).toBe(false);

    // An environment that does not define `__DEV__` cannot be proven
    // release-like, so it fails closed rather than open.
    setRuntime(undefined);
    expect(isReleaseSafeRuntime()).toBe(false);
  });
});

describe('Native basemap env adapter (AC2 / AC3)', () => {
  it.each([
    ['absent mode', undefined, undefined],
    ['blank mode', '   ', SENTINEL_KEY],
    ['explicit local mode', 'local', SENTINEL_KEY],
  ])('resolves %s to the repository local default', (_label, mode, key) => {
    setRuntime(false);
    setEnv(mode, key);

    expect(readNativeBasemapConfig()).toEqual({
      kind: 'local',
      mode: 'local',
      lifecycle: 'local',
    });
  });

  it.each([
    ['missing key', undefined, 'UNCONFIGURED'],
    ['blank key', '  ', 'UNCONFIGURED'],
  ] as const)('closes maptiler mode with a %s', (_label, key, reason) => {
    setRuntime(false);
    setEnv('maptiler', key);

    const resolution = readNativeBasemapConfig();

    expect(resolution).toMatchObject({ kind: 'failure', lifecycle: 'unconfigured', reason });
    expect(readNativeMapTilerApiKey(resolution)).toBeNull();
  });

  it('rejects an unsupported mode with INVALID_CONFIG', () => {
    setRuntime(false);
    setEnv('MapTiler', SENTINEL_KEY);

    const resolution = readNativeBasemapConfig();

    expect(resolution).toMatchObject({ kind: 'failure', reason: 'INVALID_CONFIG', mode: null });
    expect(readNativeMapTilerApiKey(resolution)).toBeNull();
  });

  it('closes a debug runtime with UNSAFE_RUNTIME even with a valid key', () => {
    setRuntime(true);
    setEnv('maptiler', SENTINEL_KEY);

    const resolution = readNativeBasemapConfig();

    expect(resolution).toMatchObject({ kind: 'failure', reason: 'UNSAFE_RUNTIME' });
    expect(readNativeMapTilerApiKey(resolution)).toBeNull();
  });

  it('returns the trimmed attempt key only from a release-safe provider resolution', () => {
    setRuntime(false);
    setEnv('maptiler', `  ${SENTINEL_KEY}  `);

    const resolution = readNativeBasemapConfig();

    expect(resolution.kind).toBe('provider');
    expect(readNativeMapTilerApiKey(resolution)).toBe(SENTINEL_KEY);
  });

  it('never returns the key through the resolution itself', () => {
    setRuntime(false);
    setEnv('maptiler', SENTINEL_KEY);

    expect(JSON.stringify(readNativeBasemapConfig())).not.toContain(SENTINEL_KEY);
  });
});

describe('Native env source audit (R4 / D15)', () => {
  it('reads both public variables with static dot-access only', () => {
    expect(envSource).toContain('process.env.EXPO_PUBLIC_PINPOP_BASEMAP');
    expect(envSource).toContain('process.env.EXPO_PUBLIC_MAPTILER_API_KEY');
    // Bracket access, a variable key, destructuring or a generic lookup helper
    // would survive this test suite and still inline to `undefined` in the
    // Metro bundle, so the shapes are forbidden outright.
    expect(envSource).not.toMatch(/process\.env\s*\[/);
    expect(envSource).not.toMatch(/(const|let|var)\s*\{[^}]*\}\s*=\s*process\.env/);
    expect(envSource).not.toMatch(/\.\.\.process\.env/);
  });

  it('keeps the tracked example on the local default with a blank key', () => {
    expect(envExample).toContain('EXPO_PUBLIC_PINPOP_BASEMAP=local');
    expect(envExample).toMatch(/EXPO_PUBLIC_MAPTILER_API_KEY=\s*$/m);
  });
});
