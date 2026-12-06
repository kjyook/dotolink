import { readFileSync } from 'node:fs';
import { describe, expect, it, vi } from 'vitest';

vi.mock('expo/fetch', () => ({ fetch: vi.fn() }));

import {
  createNativeProviderAttemptLease,
  startNativeProviderStyleAttempt,
  type NativeProviderAttemptScheduler,
} from './native-provider-style';
import type { NativeStyleFetch } from './native-style-resource';
import acquisitionSource from './native-style-resource.ts?raw';
import canvasSource from './local-map-canvas.tsx?raw';
import hookSource from './native-provider-style.ts?raw';
import screenSource from './map-validation-screen.tsx?raw';

const expoFetchSource = readFileSync(
  new URL('../../../node_modules/expo/src/winter/fetch/fetch.ts', import.meta.url),
  'utf8',
);
const expoFetchTypes = readFileSync(
  new URL('../../../node_modules/expo/src/winter/fetch/fetch.types.ts', import.meta.url),
  'utf8',
);
const expoNativeRequestTypes = readFileSync(
  new URL('../../../node_modules/expo/src/winter/fetch/NativeRequest.ts', import.meta.url),
  'utf8',
);

describe('Native provider attempt ownership (R17 / AC5)', () => {
  it('aborts and invalidates an attempt idempotently', () => {
    const lease = createNativeProviderAttemptLease();

    expect(lease.isCurrent()).toBe(true);
    expect(lease.signal.aborted).toBe(false);

    lease.terminate();

    expect(lease.signal.aborted).toBe(true);
    expect(lease.isCurrent()).toBe(false);

    lease.terminate();
    expect(lease.isCurrent()).toBe(false);
  });

  it('releases request ownership on successful renderer acknowledgement without owning canvas state', () => {
    const lease = createNativeProviderAttemptLease();

    lease.complete();

    expect(lease.signal.aborted).toBe(true);
    expect(lease.isCurrent()).toBe(false);
    expect(lease).not.toHaveProperty('style');
    expect(lease).not.toHaveProperty('url');
    expect(lease).not.toHaveProperty('key');
  });

  it('drops late acquisition completion and clears current-canvas style on terminal cleanup', () => {
    expect(hookSource).toContain('useLayoutEffect(() => {');
    expect(hookSource).toContain('attemptRef.current?.terminate();');
    expect(hookSource).toMatch(
      /attemptRef\.current\?\.terminate\(\);\s*attemptRef\.current = null;\s*if \(releaseStyle\) \{\s*setResource\(null\);/,
    );
    expect(hookSource).toMatch(/controller\.abort\(\);\s*current = false;/);
  });

  it('arms the attempt bound before transport starts and aborts on timeout', () => {
    const events: string[] = [];
    const boundControl: { fire?: () => void } = {};
    const request: { signal?: AbortSignal } = {};
    const schedule: NativeProviderAttemptScheduler = (callback, delayMs) => {
      events.push(`bound:${delayMs}`);
      boundControl.fire = callback;

      return () => {
        events.push('release-bound');
      };
    };
    const transport: NativeStyleFetch = (_url, init) => {
      events.push('fetch');
      request.signal = init.signal;
      init.signal.addEventListener('abort', () => {
        events.push('abort');
      });

      return new Promise(() => undefined);
    };
    const onAttemptTimeout = vi.fn(() => {
      events.push('timeout');
    });
    const onStyleReady = vi.fn();
    const onStyleFailure = vi.fn();

    startNativeProviderStyleAttempt({
      apiKey: 'synthetic-current-attempt-key',
      boundMs: 15_000,
      schedule,
      transport,
      onStyleReady,
      onStyleFailure,
      onAttemptTimeout,
    });

    expect(events).toEqual(['bound:15000', 'fetch']);
    expect(request.signal?.aborted).toBe(false);

    if (boundControl.fire == null) {
      throw new Error('attempt bound was not armed');
    }

    boundControl.fire();

    expect(request.signal?.aborted).toBe(true);
    expect(events).toEqual(['bound:15000', 'fetch', 'abort', 'release-bound', 'timeout']);
    expect(onAttemptTimeout).toHaveBeenCalledTimes(1);
    expect(onStyleReady).not.toHaveBeenCalled();
    expect(onStyleFailure).not.toHaveBeenCalled();
  });

  it('preserves a sanitized compatibility reason at the loader/attempt boundary only', async () => {
    const onStyleFailure = vi.fn();
    const transport: NativeStyleFetch = async (url) => ({
      status: 200,
      url,
      headers: { get: () => 'application/json' },
      text: async () => JSON.stringify({ version: 8, sources: {}, layers: [] }),
    });

    startNativeProviderStyleAttempt({
      apiKey: 'synthetic-current-attempt-key',
      boundMs: 15_000,
      schedule: () => () => undefined,
      transport,
      onStyleReady: vi.fn(),
      onStyleFailure,
      onAttemptTimeout: vi.fn(),
    });

    await vi.waitFor(() => {
      expect(onStyleFailure).toHaveBeenCalledWith('SOURCE_CAPABILITY_MISSING');
    });
    expect(screenSource).toContain('void compatibilityReason;');
    expect(screenSource).toContain("reason: 'STYLE_LOAD_FAILED'");
  });

  it('terminates ownership before every app-owned terminal/retry transition', () => {
    expect(screenSource).toMatch(
      /terminateAttempt\(\);[\s\S]{0,160}?dispatchProvider\(\{ type: 'provider-retry' \}\);/,
    );
    expect(screenSource).toMatch(
      /const handleProviderFailure = useCallback\(\(\) => \{\s*entryLocationFocus\?\.cancel\(\);\s*terminateAttempt\(\);\s*dispatchProvider\(/,
    );
    expect(screenSource).toMatch(
      /const handleProviderReady = useCallback\(\(\) => \{\s*completeAttempt\(\);\s*setRendererStatus\('ready'\);\s*dispatchProvider\(/,
    );
    expect(screenSource).toMatch(
      /onPress=\{\(\) => \{\s*terminateAttempt\(\);\s*dispatchProvider\(\{ type: 'use-local'/,
    );
  });

  it('keeps one timer across same-revision local-to-remote remount', () => {
    expect(hookSource).toMatch(/releaseBound = schedule\([\s\S]+?void loadNativeMapVisualStyle\(/);
    expect(hookSource).toContain(
      '}, [invalidateAttempt, providerRevision, resolution, terminateAttempt]);',
    );
    expect(screenSource).toContain("providerVisible ? 'remote' : 'local'");
    expect(screenSource).toContain(
      'providerStyleResource?.providerRevision === providerState.providerRevision',
    );
    expect(hookSource).not.toMatch(
      /\[[^\]]*(resource|providerStyleResource|currentRemoteStyle|providerVisible)[^\]]*\]\s*\);/,
    );
  });
});

describe('Native object-style production wiring (R12-R18 / AC5-AC7)', () => {
  it('uses explicit Expo fetch and never supplies the keyed URL to MapLibre', () => {
    expect(acquisitionSource).toContain("import { fetch as expoFetch } from 'expo/fetch';");
    expect(acquisitionSource).toContain('buildMapTilerStyleUrl(normalizedApiKey)');
    expect(canvasSource).toContain('readonly remoteStyle?: MapVisualStyleDocument | null;');
    expect(canvasSource).toContain('{...createNativeMapViewProps(regionalStyle.style)}');
    expect(canvasSource).not.toContain('remoteStyleUrl');
    expect(screenSource).toContain('remoteStyle={providerVisible ? currentRemoteStyle : null}');
  });

  it('pins raw parsing to the repository helper without runtime URL normalization', () => {
    expect(acquisitionSource).not.toContain('new URL(');
    expect(acquisitionSource).not.toMatch(/\bnew\s+URLSearchParams\s*\(/);
    expect(acquisitionSource).not.toMatch(/\.trim\(\).*isAllowedNativeStyleResourceUrl/);
    expect(acquisitionSource).toContain('containsForbiddenRawUrlCharacter(value)');
  });

  it('keeps key, URL, response and operations out of React state', () => {
    expect(hookSource).toContain('useState<NativeProviderStyleResource | null>(null)');
    expect(hookSource).not.toMatch(/useState[^\n]*(apiKey|url|response|operations)/i);
    expect(acquisitionSource).toContain(
      "{ kind: 'loaded', style: guardedTheme, activeAssets: activeAssets.entries }",
    );
    expect(acquisitionSource).not.toMatch(
      /kind: 'loaded'[^}]+(operations|requestedUrl|normalizedApiKey)/,
    );
  });

  it('passes only the post-theme guarded object through the renderer prop boundary', () => {
    expect(acquisitionSource).toContain(
      ": { kind: 'loaded', style: guardedTheme, activeAssets: activeAssets.entries };",
    );
    expect(canvasSource).toContain('{...createNativeMapViewProps(regionalStyle.style)}');
  });

  it('keeps the exact guard, projection, schema binding, mapping and second-guard order', () => {
    const firstGuard = acquisitionSource.indexOf(
      'const guardedProviderStyle = guardNativeStyleResources(',
    );
    const projection = acquisitionSource.indexOf('const projection = projectMapThemeRuntimeStyle(');
    const binding = acquisitionSource.indexOf(
      'const runtimeInput = createNativeMapTilerRuntimeStyleInput(',
    );
    const mapping = acquisitionSource.indexOf(
      'const themeResult = mapMentorDemoUrbanRailwayRuntimeStyleTheme(',
    );
    const application = acquisitionSource.indexOf('const themed = applyNativeUserApprovedTheme(');
    const secondGuard = acquisitionSource.indexOf(
      'const guardedTheme = guardNativeStyleResources(',
    );

    expect([firstGuard, projection, binding, mapping, application, secondGuard]).toEqual(
      [...[firstGuard, projection, binding, mapping, application, secondGuard]].sort(
        (left, right) => left - right,
      ),
    );
    expect(firstGuard).toBeGreaterThan(-1);
  });
});

describe('Pinned Expo fetch boundary audit (R18 / AC5)', () => {
  it('forwards explicit credentials and redirect to NativeRequest', () => {
    expect(expoFetchSource).toContain("credentials: credentials ?? 'include'");
    expect(expoFetchSource).toContain("redirect: redirect ?? 'follow'");
    expect(expoFetchSource).toContain(
      'await request.start(`${url}`, nativeRequestInit, requestBody)',
    );
    expect(expoNativeRequestTypes).toContain('credentials?: RequestCredentials');
    expect(expoNativeRequestTypes).toContain('redirect?: RequestRedirect');
  });

  it('exposes no request-level cache option, without claiming OS cache deletion', () => {
    expect(expoFetchTypes).not.toMatch(/^\s*cache\??:/m);
    expect(expoNativeRequestTypes).not.toMatch(/^\s*cache\??:/m);
    expect(acquisitionSource).not.toMatch(/\bcache\s*:/);
  });
});
