import { readFileSync } from 'node:fs';

import {
  MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
  MAP_BASEMAP_LIFECYCLE_COPY,
  MAP_BASEMAP_PROVIDER_SAFE_COPY,
  MAPTILER_BASEMAP_DEFINITION,
  MAX_PROVIDER_RETRIES_PER_SESSION,
  type MapBasemapConfigResolution,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  WEB_MAP_SCENARIO_OPTIONS,
  createWebMapPresentation,
  type WebMapPresentation,
  type WebMapScenarioState,
} from './local-map-model';
import {
  canRetryProvider,
  canUseLocalFallback,
  composeWebMapPresentation,
  createInitialWebProviderState,
  isRemoteBasemapVisible,
  isScenarioRetryDisabled,
  isSyntheticLoadingDisabled,
  normalizeScenarioForProviderRetry,
  reduceWebProviderState,
  scheduleAttemptBound,
  selectWebChromeCopy,
  shouldInjectSyntheticProviderFailure,
  shouldRestoreProviderRetryFocus,
  shouldRouteRetryToProvider,
  toProviderSafeScenarioOptions,
  type WebProviderEvent,
  type WebProviderState,
} from './provider-map-model';

const PROVIDER_RESOLUTION: MapBasemapConfigResolution = {
  kind: 'provider',
  mode: 'maptiler',
  lifecycle: 'loading',
  definition: MAPTILER_BASEMAP_DEFINITION,
};

const LOCAL_RESOLUTION: MapBasemapConfigResolution = {
  kind: 'local',
  mode: 'local',
  lifecycle: 'local',
};

const READY_PRESENTATION = createWebMapPresentation('ready');

/** All arbitration tests share the canonical ready canvas as the third argument. */
function compose(state: WebProviderState, scenario: WebMapPresentation) {
  return composeWebMapPresentation(state, scenario, READY_PRESENTATION);
}

function unconfigured(
  reason: 'UNCONFIGURED' | 'INVALID_CONFIG' | 'UNSAFE_RUNTIME',
): MapBasemapConfigResolution {
  return {
    kind: 'failure',
    mode: reason === 'INVALID_CONFIG' ? null : 'maptiler',
    lifecycle: 'unconfigured',
    reason,
  };
}

function loadedProvider(): WebProviderState {
  return reduceWebProviderState(createInitialWebProviderState(PROVIDER_RESOLUTION), {
    type: 'renderer-ready',
    providerRevision: 1,
  });
}

describe('Web provider state initialisation', () => {
  it('starts a bounded provider attempt only for a provider resolution', () => {
    expect(createInitialWebProviderState(PROVIDER_RESOLUTION)).toEqual({
      lifecycle: 'loading',
      diagnostic: null,
      retriesUsed: 0,
      providerRevision: 1,
    });
  });

  it('keeps local and every failure resolution on the local canvas', () => {
    expect(createInitialWebProviderState(LOCAL_RESOLUTION)).toEqual({
      lifecycle: 'local',
      diagnostic: null,
      retriesUsed: 0,
      providerRevision: 0,
    });

    for (const reason of ['UNCONFIGURED', 'INVALID_CONFIG', 'UNSAFE_RUNTIME'] as const) {
      const state = createInitialWebProviderState(unconfigured(reason));

      expect(state.lifecycle).toBe('unconfigured');
      expect(state.providerRevision).toBe(0);
      expect(state.diagnostic?.reason).toBe(reason);
      expect(isRemoteBasemapVisible(state)).toBe(false);
    }
  });
});

describe('Web provider renderer events', () => {
  it('advances loading to ready exactly once per revision', () => {
    const ready = loadedProvider();

    expect(ready.lifecycle).toBe('ready');
    expect(
      reduceWebProviderState(ready, { type: 'renderer-ready', providerRevision: 1 }),
    ).toBe(ready);
  });

  it('maps the initial style failure and the post-load renderer failure separately', () => {
    const initial = createInitialWebProviderState(PROVIDER_RESOLUTION);
    const styleFailed = reduceWebProviderState(initial, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
    });
    const postLoad = reduceWebProviderState(loadedProvider(), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'RENDERER_FAILURE',
    });

    expect(styleFailed.lifecycle).toBe('error');
    expect(styleFailed.diagnostic).toEqual({
      category: 'RESOURCE',
      reason: 'STYLE_LOAD_FAILED',
      message: '지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.',
    });
    expect(postLoad.lifecycle).toBe('error');
    expect(postLoad.diagnostic?.reason).toBe('RENDERER_FAILURE');
  });

  it('ignores stale renderer callbacks from a superseded revision', () => {
    const failed = reduceWebProviderState(createInitialWebProviderState(PROVIDER_RESOLUTION), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
    });
    const retried = reduceWebProviderState(failed, { type: 'provider-retry' });

    expect(retried.providerRevision).toBe(2);
    expect(reduceWebProviderState(retried, { type: 'renderer-ready', providerRevision: 1 })).toBe(
      retried,
    );
    expect(
      reduceWebProviderState(retried, { type: 'attempt-timeout', providerRevision: 1 }),
    ).toBe(retried);
    expect(
      reduceWebProviderState(retried, {
        type: 'renderer-failed',
        providerRevision: 1,
        reason: 'RENDERER_FAILURE',
      }),
    ).toBe(retried);
  });

  it('emits ATTEMPT_TIMEOUT only while the bound is still running', () => {
    const timedOut = reduceWebProviderState(createInitialWebProviderState(PROVIDER_RESOLUTION), {
      type: 'attempt-timeout',
      providerRevision: 1,
    });

    expect(timedOut.lifecycle).toBe('error');
    expect(timedOut.diagnostic?.reason).toBe('ATTEMPT_TIMEOUT');
    expect(timedOut.diagnostic?.category).toBe('RESOURCE');

    const ready = loadedProvider();

    expect(reduceWebProviderState(ready, { type: 'attempt-timeout', providerRevision: 1 })).toBe(
      ready,
    );
  });

  it('never reacts to renderer events outside a provider session', () => {
    const local = createInitialWebProviderState(LOCAL_RESOLUTION);

    expect(reduceWebProviderState(local, { type: 'renderer-ready', providerRevision: 0 })).toBe(
      local,
    );
    expect(
      reduceWebProviderState(local, {
        type: 'renderer-failed',
        providerRevision: 0,
        reason: 'RENDERER_FAILURE',
      }),
    ).toBe(local);
  });
});

describe('Web provider session retry budget', () => {
  it('grants exactly one manual retry that the initial attempt does not consume', () => {
    expect(MAX_PROVIDER_RETRIES_PER_SESSION).toBe(1);

    const failed = reduceWebProviderState(createInitialWebProviderState(PROVIDER_RESOLUTION), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
    });

    expect(failed.retriesUsed).toBe(0);
    expect(canRetryProvider(failed)).toBe(true);

    const retried = reduceWebProviderState(failed, { type: 'provider-retry' });

    expect(retried).toEqual({
      lifecycle: 'loading',
      diagnostic: null,
      retriesUsed: 1,
      providerRevision: 2,
    });
    expect(canRetryProvider(retried)).toBe(false);
  });

  it('makes repeated activation a no-op with no new revision after the budget is spent', () => {
    let state = reduceWebProviderState(createInitialWebProviderState(PROVIDER_RESOLUTION), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
    });
    state = reduceWebProviderState(state, { type: 'provider-retry' });
    state = reduceWebProviderState(state, {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
    });

    const exhausted = state;

    for (let activation = 0; activation < 5; activation += 1) {
      state = reduceWebProviderState(state, { type: 'provider-retry' });
    }

    expect(state).toBe(exhausted);
    expect(state.providerRevision).toBe(2);
    expect(state.retriesUsed).toBe(1);
  });

  it('does not reset the budget on ready, failure, local fallback or revision change', () => {
    let state = reduceWebProviderState(createInitialWebProviderState(PROVIDER_RESOLUTION), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
    });
    state = reduceWebProviderState(state, { type: 'provider-retry' });
    state = reduceWebProviderState(state, { type: 'renderer-ready', providerRevision: 2 });

    expect(state.retriesUsed).toBe(1);

    state = reduceWebProviderState(state, { type: 'use-local' });

    expect(state.lifecycle).toBe('local-fallback');
    expect(state.retriesUsed).toBe(1);
    expect(canRetryProvider(state)).toBe(false);
  });

  it('resets the budget only on a fresh valid-provider mount', () => {
    expect(createInitialWebProviderState(PROVIDER_RESOLUTION).retriesUsed).toBe(0);
  });

  it('offers the explicit local fallback only while the remote basemap is visible', () => {
    expect(canUseLocalFallback(loadedProvider())).toBe(true);
    expect(canUseLocalFallback(createInitialWebProviderState(PROVIDER_RESOLUTION))).toBe(true);
    expect(canUseLocalFallback(createInitialWebProviderState(LOCAL_RESOLUTION))).toBe(false);

    const errored = reduceWebProviderState(loadedProvider(), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'RENDERER_FAILURE',
    });

    expect(canUseLocalFallback(errored)).toBe(false);
    expect(reduceWebProviderState(errored, { type: 'use-local' })).toBe(errored);
  });
});

describe('Web provider attempt bound', () => {
  function captureBound(state: WebProviderState, boundMs: number) {
    const events: WebProviderEvent[] = [];
    let fire: (() => void) | null = null;
    let released = false;
    let requestedDelay: number | null = null;

    const dispose = scheduleAttemptBound(
      state,
      boundMs,
      (callback, delayMs) => {
        fire = callback;
        requestedDelay = delayMs;
        return () => {
          released = true;
        };
      },
      (event) => events.push(event),
    );

    return {
      dispose,
      events,
      requestedDelay,
      isReleased: () => released,
      fire: () => fire?.(),
    };
  }

  it('arms the injected bound only while a provider revision is loading', () => {
    const armed = captureBound(createInitialWebProviderState(PROVIDER_RESOLUTION), 25);

    expect(armed.dispose).toBeTypeOf('function');
    expect(armed.requestedDelay).toBe(25);

    for (const state of [
      createInitialWebProviderState(LOCAL_RESOLUTION),
      createInitialWebProviderState(unconfigured('UNCONFIGURED')),
      loadedProvider(),
      reduceWebProviderState(loadedProvider(), { type: 'use-local' }),
    ]) {
      expect(captureBound(state, 25).dispose).toBeNull();
    }
  });

  it('reaches ATTEMPT_TIMEOUT through the injected bound without waiting', () => {
    const loading = createInitialWebProviderState(PROVIDER_RESOLUTION);
    const armed = captureBound(loading, 1);

    armed.fire();

    expect(armed.events).toEqual([{ type: 'attempt-timeout', providerRevision: 1 }]);

    const timedOut = armed.events.reduce(reduceWebProviderState, loading);

    expect(timedOut.lifecycle).toBe('error');
    expect(timedOut.diagnostic?.reason).toBe('ATTEMPT_TIMEOUT');
  });

  it('discards a bound that fires after its attempt already ended', () => {
    const loading = createInitialWebProviderState(PROVIDER_RESOLUTION);
    const armed = captureBound(loading, 1);
    const ready = reduceWebProviderState(loading, {
      type: 'renderer-ready',
      providerRevision: 1,
    });

    armed.dispose?.();
    armed.fire();

    expect(armed.isReleased()).toBe(true);
    expect(armed.events.reduce(reduceWebProviderState, ready)).toBe(ready);
  });

  it('binds a retry attempt to its own revision so the previous bound cannot end it', () => {
    let state = reduceWebProviderState(createInitialWebProviderState(PROVIDER_RESOLUTION), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
    });
    state = reduceWebProviderState(state, { type: 'provider-retry' });

    const retriedBound = captureBound(state, 1);

    retriedBound.fire();

    expect(retriedBound.events).toEqual([{ type: 'attempt-timeout', providerRevision: 2 }]);
    expect(
      reduceWebProviderState(state, { type: 'attempt-timeout', providerRevision: 1 }),
    ).toBe(state);
    expect(retriedBound.events.reduce(reduceWebProviderState, state).lifecycle).toBe('error');
  });

  it('preserves state identity for every no-op dispatched while loading', () => {
    // The bound effect depends on the whole `providerState` object, so a reducer
    // that returned a fresh object for a loading-state no-op would silently
    // re-arm and reset an elapsed bound. This locks the invariant it relies on.
    const loading = createInitialWebProviderState(PROVIDER_RESOLUTION);
    const noOps: WebProviderEvent[] = [
      { type: 'provider-retry' },
      { type: 'renderer-ready', providerRevision: 99 },
      { type: 'attempt-timeout', providerRevision: 99 },
      { type: 'renderer-failed', providerRevision: 99, reason: 'RENDERER_FAILURE' },
    ];

    for (const event of noOps) {
      expect(reduceWebProviderState(loading, event)).toBe(loading);
    }
  });

  it('uses the shared constant as the production bound', () => {
    expect(captureBound(createInitialWebProviderState(PROVIDER_RESOLUTION), MAP_BASEMAP_ATTEMPT_TIMEOUT_MS)
      .requestedDelay).toBe(15000);
  });
});

describe('Web provider retry focus (R20 / R29 / AC9)', () => {
  it('holds focus while the retry is still loading and releases it at the next terminal state', () => {
    const loading = createInitialWebProviderState(PROVIDER_RESOLUTION);

    expect(shouldRestoreProviderRetryFocus(true, loading)).toBe(false);

    for (const terminal of [
      reduceWebProviderState(loading, { type: 'renderer-ready', providerRevision: 1 }),
      reduceWebProviderState(loading, {
        type: 'renderer-failed',
        providerRevision: 1,
        reason: 'STYLE_LOAD_FAILED',
      }),
      reduceWebProviderState(loading, { type: 'attempt-timeout', providerRevision: 1 }),
      reduceWebProviderState(loadedProvider(), { type: 'use-local' }),
    ]) {
      expect(shouldRestoreProviderRetryFocus(true, terminal)).toBe(true);
    }
  });

  it('never moves focus without a pending retry or outside a provider session', () => {
    expect(shouldRestoreProviderRetryFocus(false, loadedProvider())).toBe(false);
    expect(
      shouldRestoreProviderRetryFocus(true, createInitialWebProviderState(LOCAL_RESOLUTION)),
    ).toBe(false);
  });

  it('wires both provider retry controls through the focus-aware activator', () => {
    const screenSource = readFileSync(
      new URL('./map-validation-screen.tsx', import.meta.url),
      'utf8',
    );

    // The scenario retry routed to the provider and the dedicated provider
    // retry button must both set the pending flag, not dispatch directly.
    expect(screenSource).toMatch(
      /if \(\s*shouldRouteRetryToProvider\(\s*providerState,\s*option\.id,\s*hasLocalRendererError,?\s*\)\s*\) \{\s*activateProviderRetry\(\);\s*return;\s*\}/,
    );
    expect(screenSource).toContain('onClick={activateProviderRetry}');
    // The single provider-retry dispatch lives inside the activator, which is
    // what sets the focus flag; no control may dispatch it directly.
    expect(screenSource.match(/dispatchProvider\(\{ type: 'provider-retry' \}\)/g)).toHaveLength(
      1,
    );
    expect(screenSource).toMatch(
      /const activateProviderRetry = useCallback\(\(\) => \{\s*if \(!canRetryProvider\(providerState\)\) \{\s*return;\s*\}\s*providerRetryFocusPendingRef\.current = true;\s*setScenarioState\(normalizeScenarioForProviderRetry\);\s*dispatchProvider\(\{ type: 'provider-retry' \}\);/,
    );
    // The provider flag is separate: a provider terminal state remounts the
    // local canvas and sets `rendererStatus` to `ready`, so a shared flag would
    // let the PP-40 effect consume the retry while it is still loading.
    expect(screenSource).toContain('providerRetryFocusPendingRef.current = true;');
    expect(screenSource).toContain(
      'shouldRestoreProviderRetryFocus(providerRetryFocusPendingRef.current, providerState)',
    );
    expect(screenSource).not.toContain(
      'shouldRestoreProviderRetryFocus(retryFocusPendingRef.current',
    );
    // The renderer and the status surface must read the same arbitrated canvas.
    expect(screenSource).toContain('presentation={canvasPresentation}');
    expect(screenSource).toMatch(
      /const canvasPresentation = useMemo<WebMapPresentation>\(\s*\(\) => \(\{\s*\.\.\.selectedPresentation,\s*footprints: presentation\.footprints,\s*markers: presentation\.markers,/,
    );
    expect(screenSource).not.toContain('presentation={selectedPresentation}');
    // The local PP-40 retry focus contract is untouched.
    expect(screenSource).toContain(
      'shouldRestoreRetryFocus(retryFocusPendingRef.current, rendererStatus)',
    );
  });
});

describe('Web provider retry scenario normalization (R29 / AC6)', () => {
  it('normalizes only the stale synthetic loading scenario before provider retry', () => {
    const staleLoading = {
      scenario: 'loading',
      rendererRevision: 4,
    } as const;

    expect(normalizeScenarioForProviderRetry(staleLoading)).toEqual({
      scenario: 'ready',
      rendererRevision: 4,
    });
  });

  it.each(['ready', 'empty', 'geometry-missing', 'anchor-missing', 'error'] as const)(
    'preserves the %s scenario and its renderer revision',
    (scenario) => {
      const current = { scenario, rendererRevision: 7 };

      expect(normalizeScenarioForProviderRetry(current)).toBe(current);
    },
  );

  it('makes provider ready plus selected loading unreachable after the retry path', () => {
    let providerState = reduceWebProviderState(loadedProvider(), { type: 'use-local' });
    let scenarioState: WebMapScenarioState = {
      scenario: 'loading',
      rendererRevision: 5,
    };

    expect(isSyntheticLoadingDisabled(providerState, scenarioState.scenario)).toBe(false);

    scenarioState = normalizeScenarioForProviderRetry(scenarioState);
    providerState = reduceWebProviderState(providerState, { type: 'provider-retry' });
    providerState = reduceWebProviderState(providerState, {
      type: 'renderer-ready',
      providerRevision: 2,
    });

    expect(scenarioState).toEqual({ scenario: 'ready', rendererRevision: 5 });
    expect(providerState.lifecycle).toBe('ready');
    expect(isSyntheticLoadingDisabled(providerState, 'loading')).toBe(true);
    expect(isSyntheticLoadingDisabled(providerState, scenarioState.scenario)).toBe(false);
    expect(compose(providerState, createWebMapPresentation(scenarioState.scenario))).toMatchObject({
      owner: 'provider-ready',
      status: 'ready',
      title: MAP_BASEMAP_LIFECYCLE_COPY.ready,
    });
  });
});

describe('Web status surface arbitration', () => {
  it('keeps the existing local scenario presentation for a local resolution', () => {
    const local = createInitialWebProviderState(LOCAL_RESOLUTION);
    const scenario = createWebMapPresentation('ready');
    const composed = compose(local, scenario);

    expect(composed.owner).toBe('local-scenario');
    expect(composed.title).toBe(scenario.title);
    expect(composed.message).toBe(scenario.message);
  });

  it('gives the provider terminal presentation to unconfigured, error and local-fallback', () => {
    const unconfiguredState = createInitialWebProviderState(unconfigured('UNCONFIGURED'));
    const composedUnconfigured = compose(
      unconfiguredState,
      createWebMapPresentation('ready'),
    );

    expect(composedUnconfigured.owner).toBe('provider-terminal');
    expect(composedUnconfigured.title).toBe('MapTiler 설정이 없어 로컬 지도를 표시합니다.');
    expect(composedUnconfigured.status).toBe('fallback');

    const errored = reduceWebProviderState(loadedProvider(), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'RENDERER_FAILURE',
    });
    const composedError = compose(errored, createWebMapPresentation('ready'));

    expect(composedError.owner).toBe('provider-terminal');
    expect(composedError.status).toBe('error');
    expect(composedError.title).toBe(
      '지도 렌더러를 다시 시작하거나 로컬 지도를 사용할 수 있습니다.',
    );
  });

  it('switches the local-fallback copy once the retry budget is exhausted', () => {
    const withBudget = reduceWebProviderState(loadedProvider(), { type: 'use-local' });

    expect(compose(withBudget, createWebMapPresentation('ready')).title).toBe(
      MAP_BASEMAP_LIFECYCLE_COPY['local-fallback'],
    );

    let spent = reduceWebProviderState(loadedProvider(), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'RENDERER_FAILURE',
    });
    spent = reduceWebProviderState(spent, { type: 'provider-retry' });
    spent = reduceWebProviderState(spent, { type: 'renderer-ready', providerRevision: 2 });
    spent = reduceWebProviderState(spent, { type: 'use-local' });

    expect(compose(spent, createWebMapPresentation('ready')).title).toBe(
      MAP_BASEMAP_LIFECYCLE_COPY['local-fallback-retry-exhausted'],
    );
  });

  it('lets provider loading own the surface while the scenario still drives the overlay', () => {
    const loading = createInitialWebProviderState(PROVIDER_RESOLUTION);
    const scenario = createWebMapPresentation('geometry-missing');
    const composed = compose(loading, scenario);

    expect(composed.owner).toBe('provider-loading');
    expect(composed.status).toBe('loading');
    expect(composed.title).toBe(MAP_BASEMAP_LIFECYCLE_COPY.loading);
    expect(composed.markers).toBe(scenario.markers);
    expect(composed.footprints).toBe(scenario.footprints);
  });

  it('uses the provider ready copy for the ready scenario and provider-safe copy otherwise', () => {
    const ready = loadedProvider();

    expect(compose(ready, createWebMapPresentation('ready'))).toMatchObject({
      owner: 'provider-ready',
      status: 'ready',
      title: MAP_BASEMAP_LIFECYCLE_COPY.ready,
    });

    const empty = compose(ready, createWebMapPresentation('empty'));

    expect(empty.owner).toBe('provider-safe-scenario');
    expect(empty.message).toBe(MAP_BASEMAP_PROVIDER_SAFE_COPY.scenarioEmpty);
    expect(empty.message).not.toContain('local validation');

    const geometryMissing = compose(
      ready,
      createWebMapPresentation('geometry-missing'),
    );

    expect(geometryMissing.owner).toBe('provider-safe-scenario');
    expect(geometryMissing.message).toBe('건물 영역 정보 없음');

    const anchorMissing = compose(
      ready,
      createWebMapPresentation('anchor-missing'),
    );

    expect(anchorMissing.message).toBe('POI anchor가 없어 지도에 표시하지 않았습니다.');
  });
});

describe('Web provider-visible copy and control gating', () => {
  it('replaces the chrome copy only while the remote basemap is visible', () => {
    for (const state of [createInitialWebProviderState(PROVIDER_RESOLUTION), loadedProvider()]) {
      expect(selectWebChromeCopy(state)).toEqual({
        heading: MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeHeading,
        caption: MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeCaption,
        description: MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeDescription,
      });
    }

    const localOnly = [
      createInitialWebProviderState(LOCAL_RESOLUTION),
      createInitialWebProviderState(unconfigured('INVALID_CONFIG')),
      reduceWebProviderState(loadedProvider(), { type: 'use-local' }),
      reduceWebProviderState(loadedProvider(), {
        type: 'renderer-failed',
        providerRevision: 1,
        reason: 'RENDERER_FAILURE',
      }),
    ];

    for (const state of localOnly) {
      expect(selectWebChromeCopy(state)).toEqual({
        heading: '서울 POI 건물 로컬 캔버스',
        caption: 'Local validation only',
        description:
          '실제 basemap이 아닌 repository-owned 단색 캔버스입니다. 위치·외부 provider 요청은 사용하지 않습니다.',
      });
    }
  });

  it('disables the synthetic loading control only in loading and ready', () => {
    expect(
      isSyntheticLoadingDisabled(createInitialWebProviderState(PROVIDER_RESOLUTION), 'loading'),
    ).toBe(true);
    expect(isSyntheticLoadingDisabled(loadedProvider(), 'loading')).toBe(true);
    expect(isSyntheticLoadingDisabled(loadedProvider(), 'empty')).toBe(false);
    expect(
      isSyntheticLoadingDisabled(createInitialWebProviderState(LOCAL_RESOLUTION), 'loading'),
    ).toBe(false);
    expect(
      isSyntheticLoadingDisabled(
        reduceWebProviderState(loadedProvider(), { type: 'use-local' }),
        'loading',
      ),
    ).toBe(false);
  });

  it('injects a simulated RENDERER_FAILURE for the synthetic error control', () => {
    const ready = loadedProvider();

    expect(shouldInjectSyntheticProviderFailure(ready, 'error')).toBe(true);
    expect(shouldInjectSyntheticProviderFailure(ready, 'empty')).toBe(false);
    expect(
      shouldInjectSyntheticProviderFailure(
        createInitialWebProviderState(LOCAL_RESOLUTION),
        'error',
      ),
    ).toBe(false);

    const injected = reduceWebProviderState(ready, {
      type: 'renderer-failed',
      providerRevision: ready.providerRevision,
      reason: 'RENDERER_FAILURE',
    });

    expect(injected.lifecycle).toBe('error');
    expect(isRemoteBasemapVisible(injected)).toBe(false);
    expect(canRetryProvider(injected)).toBe(true);
    expect(injected.retriesUsed).toBe(0);
  });

  it('routes the existing retry control through the provider budget in a session', () => {
    const ready = loadedProvider();

    expect(shouldRouteRetryToProvider(ready, 'retry')).toBe(true);
    expect(shouldRouteRetryToProvider(ready, 'loading')).toBe(false);
    expect(
      shouldRouteRetryToProvider(createInitialWebProviderState(LOCAL_RESOLUTION), 'retry'),
    ).toBe(false);
    expect(
      shouldRouteRetryToProvider(createInitialWebProviderState(unconfigured('UNCONFIGURED')), 'retry'),
    ).toBe(false);
  });

  it('never lets the retry control mount an unbudgeted provider attempt', () => {
    // While the remote basemap is visible the budget is not yet spendable, so
    // the routed control is disabled and cannot remount the keyed renderer.
    const ready = loadedProvider();

    expect(isScenarioRetryDisabled(ready, 'retry')).toBe(true);
    expect(reduceWebProviderState(ready, { type: 'provider-retry' })).toBe(ready);

    const errored = reduceWebProviderState(ready, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'RENDERER_FAILURE',
    });

    expect(isScenarioRetryDisabled(errored, 'retry')).toBe(false);

    const retried = reduceWebProviderState(errored, { type: 'provider-retry' });

    expect(retried.providerRevision).toBe(2);
    expect(isScenarioRetryDisabled(retried, 'retry')).toBe(true);

    const exhausted = reduceWebProviderState(retried, {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
    });

    expect(isScenarioRetryDisabled(exhausted, 'retry')).toBe(true);
    expect(reduceWebProviderState(exhausted, { type: 'provider-retry' })).toBe(exhausted);
    expect(isScenarioRetryDisabled(createInitialWebProviderState(LOCAL_RESOLUTION), 'retry')).toBe(
      false,
    );
  });

  it('hands the retry control back to the local canvas once the local renderer fails', () => {
    // Otherwise a session with a spent budget would have every control disabled
    // and no way to restart a local fallback canvas that failed to initialise.
    let spent = reduceWebProviderState(loadedProvider(), {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'RENDERER_FAILURE',
    });
    spent = reduceWebProviderState(spent, { type: 'provider-retry' });
    spent = reduceWebProviderState(spent, {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
    });

    expect(isScenarioRetryDisabled(spent, 'retry')).toBe(true);
    expect(shouldRouteRetryToProvider(spent, 'retry', true)).toBe(false);
    expect(isScenarioRetryDisabled(spent, 'retry', true)).toBe(false);
  });

  it('keeps the retry control on the provider path while the remote basemap is visible', () => {
    // `rendererError` survives a provider retry, so the screen must qualify it
    // with visibility. Without that, a stale local error would reopen the local
    // path and remount the keyed renderer outside the budget and the bound.
    const screenSource = readFileSync(
      new URL('./map-validation-screen.tsx', import.meta.url),
      'utf8',
    );

    expect(screenSource).toContain(
      'const localRendererError = rendererError != null && !providerVisible ? rendererError : null;',
    );
    expect(screenSource).toContain('const hasLocalRendererError = localRendererError != null;');
    // The same qualification frees the rest of the scenario panel, which would
    // otherwise stay disabled for the remainder of the session.
    expect(screenSource).toContain(
      'createWebMapRendererErrorPresentation(localRendererError)',
    );
    expect(screenSource).toContain('isWebMapScenarioDisabled(localRendererError, option.id)');
    expect(screenSource).not.toContain('createWebMapRendererErrorPresentation(rendererError)');
    expect(screenSource).not.toContain('isWebMapScenarioDisabled(rendererError, option.id)');

    for (const visible of [createInitialWebProviderState(PROVIDER_RESOLUTION), loadedProvider()]) {
      const staleLocalError = false; // what the screen computes while remote is visible

      expect(shouldRouteRetryToProvider(visible, 'retry', staleLocalError)).toBe(true);
      expect(isScenarioRetryDisabled(visible, 'retry', staleLocalError)).toBe(true);
    }
  });

  it.each(['loading', 'error'] as const)(
    'never lets a stale %s scenario describe a visible remote basemap',
    (scenario) => {
      // Reachable path: ready -> use-local -> pick the scenario (enabled on the
      // local canvas, and no synthetic provider failure is injected there)
      // -> provider retry -> ready.
      let state = reduceWebProviderState(loadedProvider(), { type: 'use-local' });

      expect(isSyntheticLoadingDisabled(state, scenario)).toBe(false);
      expect(shouldInjectSyntheticProviderFailure(state, scenario)).toBe(false);

      state = reduceWebProviderState(state, { type: 'provider-retry' });
      state = reduceWebProviderState(state, { type: 'renderer-ready', providerRevision: 2 });

      const composed = compose(state, createWebMapPresentation(scenario));

      expect(composed.owner).toBe('provider-ready');
      expect(composed.status).toBe('ready');
      expect(composed.title).toBe(MAP_BASEMAP_LIFECYCLE_COPY.ready);
      expect(composed.message).toBeNull();
      expect(composed.title).not.toContain('로컬');
    },
  );

  it('keeps the PinPop overlay when a stale scenario is superseded by provider ready', () => {
    // ready -> use-local -> stale scenario -> provider retry -> ready. The
    // stale scenario's canvas is empty, so reusing it would leave the remote
    // basemap with no overlay (R16/AC4).
    for (const scenario of ['loading', 'error'] as const) {
      let state = reduceWebProviderState(loadedProvider(), { type: 'use-local' });
      state = reduceWebProviderState(state, { type: 'provider-retry' });
      state = reduceWebProviderState(state, { type: 'renderer-ready', providerRevision: 2 });

      const stale = createWebMapPresentation(scenario);

      expect(stale.footprints.features).toHaveLength(0);
      expect(stale.markers).toHaveLength(0);

      const composed = compose(state, stale);

      expect(composed.owner).toBe('provider-ready');
      expect(composed.footprints).toBe(READY_PRESENTATION.footprints);
      expect(composed.footprints.features).toHaveLength(3);
      expect(composed.markers).toBe(READY_PRESENTATION.markers);
    }
  });

  it('keeps the scenario canvas for the three provider-safe scenarios', () => {
    const ready = loadedProvider();

    for (const scenario of ['empty', 'geometry-missing', 'anchor-missing'] as const) {
      const scenarioPresentation = createWebMapPresentation(scenario);
      const composed = compose(ready, scenarioPresentation);

      expect(composed.owner).toBe('provider-safe-scenario');
      expect(composed.footprints).toBe(scenarioPresentation.footprints);
      expect(composed.markers).toBe(scenarioPresentation.markers);
    }
  });

  it('lets only the three R29 overlay scenarios describe a ready provider', () => {
    const ready = loadedProvider();
    const owners = new Map(
      (['ready', 'loading', 'empty', 'error', 'geometry-missing', 'anchor-missing'] as const).map(
        (scenario) => [
          scenario,
          compose(ready, createWebMapPresentation(scenario)).owner,
        ],
      ),
    );

    expect([...owners].filter(([, owner]) => owner === 'provider-safe-scenario').map(([id]) => id)).toEqual([
      'empty',
      'geometry-missing',
      'anchor-missing',
    ]);
    expect([...owners].filter(([, owner]) => owner === 'provider-ready').map(([id]) => id)).toEqual([
      'ready',
      'loading',
      'error',
    ]);
  });

  it('never raises a local renderer alert over a visible remote basemap', () => {
    let state = reduceWebProviderState(loadedProvider(), { type: 'use-local' });
    state = reduceWebProviderState(state, { type: 'provider-retry' });
    state = reduceWebProviderState(state, { type: 'renderer-ready', providerRevision: 2 });

    const composed = compose(state, createWebMapPresentation('error'));

    expect(composed.status).not.toBe('error');
    expect(composed.title).not.toBe('로컬 렌더러 오류');
    expect(composed.message).not.toBe('렌더러를 초기화한 뒤 다시 시도할 수 있습니다.');
  });

  it('rewrites only the synthetic error control description', () => {
    const providerOptions = toProviderSafeScenarioOptions(loadedProvider(), WEB_MAP_SCENARIO_OPTIONS);

    expect(providerOptions.find(({ id }) => id === 'error')?.description).toBe(
      MAP_BASEMAP_PROVIDER_SAFE_COPY.syntheticErrorControl,
    );
    expect(providerOptions.filter(({ id }) => id !== 'error')).toEqual(
      WEB_MAP_SCENARIO_OPTIONS.filter(({ id }) => id !== 'error'),
    );
    expect(
      toProviderSafeScenarioOptions(
        createInitialWebProviderState(LOCAL_RESOLUTION),
        WEB_MAP_SCENARIO_OPTIONS,
      ),
    ).toBe(WEB_MAP_SCENARIO_OPTIONS);
  });
});

describe('Web provider source boundaries', () => {
  const modelSource = readFileSync(new URL('./provider-map-model.ts', import.meta.url), 'utf8');
  const envSource = readFileSync(new URL('./basemap-env.ts', import.meta.url), 'utf8');
  const screenSource = readFileSync(
    new URL('./map-validation-screen.tsx', import.meta.url),
    'utf8',
  );
  const canvasSource = readFileSync(
    new URL('./local-map-canvas.tsx', import.meta.url),
    'utf8',
  );

  it('reads both public variables with static dot-access only', () => {
    expect(envSource).toContain('process.env.NEXT_PUBLIC_PINPOP_BASEMAP');
    expect(envSource).toContain('process.env.NEXT_PUBLIC_MAPTILER_API_KEY');
    expect(envSource).not.toMatch(/process\.env\[/);
    expect(envSource).not.toMatch(/const \{[^}]*\} = process\.env/);
    expect(envSource).not.toMatch(/\.\.\.process\.env/);
    expect(screenSource).not.toContain('process.env');
    expect(modelSource).not.toContain('process.env');
  });

  it('builds the keyed URL only after a provider resolution', () => {
    expect(envSource).toMatch(/if \(resolution\.kind !== 'provider'\) \{\s*return null;\s*\}/);
  });

  it('never logs or stores a raw renderer error in provider mode', () => {
    expect(canvasSource).toContain('if (providerMode) {');
    expect(canvasSource).not.toMatch(/console\.(log|warn|error|debug)/);
    expect(screenSource).not.toMatch(/console\.(log|warn|error|debug)/);
    expect(modelSource).not.toMatch(/console\./);
  });

  it('routes the retry control to the provider before the local renderer path', () => {
    // The local branch bumps `rendererRevision`, which the canvas effect depends
    // on; reaching it during a provider session would remount MapLibre with the
    // keyed style URL outside the R18 budget and the R32 bound.
    expect(screenSource).toMatch(
      /if \(\s*shouldRouteRetryToProvider\(\s*providerState,\s*option\.id,\s*hasLocalRendererError,?\s*\)\s*\) \{\s*activateProviderRetry\(\);\s*return;\s*\}\s*if \(option\.id === 'retry'\) \{\s*retryRenderer\(false\);/,
    );
    expect(screenSource).toContain('isScenarioRetryDisabled(providerState, option.id, hasLocalRendererError)');
  });

  it('keeps the shared attempt bound as the production default', () => {
    expect(screenSource).toContain('seam?.attemptTimeoutMs ?? MAP_BASEMAP_ATTEMPT_TIMEOUT_MS');
    expect(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS).toBe(15000);
  });

  it('adds no proxy, cache, prefetch, offline or location code', () => {
    for (const source of [modelSource, envSource, screenSource, canvasSource]) {
      expect(source).not.toMatch(
        /caches\b|serviceWorker|localStorage|sessionStorage|indexedDB|geolocation|navigator\.geo/,
      );
      expect(source).not.toMatch(/\bfetch\s*\(|XMLHttpRequest/);
    }
  });
});
