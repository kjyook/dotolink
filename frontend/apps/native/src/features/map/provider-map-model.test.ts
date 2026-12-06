import {
  MAP_BASEMAP_FAILURE_CATEGORY,
  MAP_BASEMAP_FAILURE_COPY,
  MAP_BASEMAP_LIFECYCLE_COPY,
  MAP_BASEMAP_PROVIDER_SAFE_COPY,
  MAPTILER_BASEMAP_DEFINITION,
  MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
  MAX_PROVIDER_RETRIES_PER_SESSION,
  type MapBasemapConfigResolution,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import { shouldAnnounceTransition } from './map-validation-accessibility';

import {
  NATIVE_MAP_SCENARIO_OPTIONS,
  createNativeMapPresentation,
  type NativeMapPresentation,
} from './native-map-model';
import {
  NATIVE_LOCAL_CHROME_SUBTITLE,
  canRetryProvider,
  canConsumeNativeFavoriteReturnFocus,
  canUseLocalFallback,
  composeNativeMapPresentation,
  createInitialNativeProviderState,
  isRemoteBasemapVisible,
  isScenarioRetryDisabled,
  isSyntheticLoadingDisabled,
  normalizeScenarioForProviderRetry,
  reduceNativeProviderState,
  scheduleAttemptBound,
  selectAnnouncementScenarioKey,
  selectNativeChromeSubtitle,
  shouldInjectSyntheticProviderFailure,
  shouldRestoreProviderRetryFocus,
  shouldRouteRetryToProvider,
  toProviderSafeMessage,
  toProviderSafeScenarioOptions,
  type NativeProviderState,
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

const UNCONFIGURED_RESOLUTION: MapBasemapConfigResolution = {
  kind: 'failure',
  mode: 'maptiler',
  lifecycle: 'unconfigured',
  reason: 'UNCONFIGURED',
};

const loading = createInitialNativeProviderState(PROVIDER_RESOLUTION);
const ready = reduceNativeProviderState(loading, {
  type: 'renderer-ready',
  providerRevision: 1,
});
const failed = reduceNativeProviderState(ready, {
  type: 'renderer-failed',
  providerRevision: 1,
  reason: 'STYLE_LOAD_FAILED',
  scenario: 'ready',
});

const readyPresentation = createNativeMapPresentation('ready');

function compose(state: NativeProviderState, scenario: NativeMapPresentation) {
  return composeNativeMapPresentation(state, scenario, readyPresentation);
}

describe('Native provider state seeding (AC3 / AC6)', () => {
  it('keeps favorite return focus pending through provider acquisition', () => {
    const local = createInitialNativeProviderState(LOCAL_RESOLUTION);
    const unconfigured = createInitialNativeProviderState(UNCONFIGURED_RESOLUTION);

    expect(canConsumeNativeFavoriteReturnFocus(loading)).toBe(false);
    expect(canConsumeNativeFavoriteReturnFocus(ready)).toBe(true);
    expect(canConsumeNativeFavoriteReturnFocus(failed)).toBe(true);
    expect(canConsumeNativeFavoriteReturnFocus(local)).toBe(true);
    expect(canConsumeNativeFavoriteReturnFocus(unconfigured)).toBe(true);
  });

  it('starts a provider session only for a provider resolution', () => {
    expect(loading).toEqual({
      lifecycle: 'loading',
      diagnostic: null,
      retriesUsed: 0,
      providerRevision: 1,
      preservedCanvas: null,
    });
    expect(createInitialNativeProviderState(LOCAL_RESOLUTION)).toMatchObject({
      lifecycle: 'local',
      providerRevision: 0,
    });
  });

  it('carries the stable failure category next to the reason for a closed config', () => {
    const state = createInitialNativeProviderState(UNCONFIGURED_RESOLUTION);

    expect(state).toMatchObject({ lifecycle: 'unconfigured', providerRevision: 0 });
    expect(state.diagnostic).toEqual({
      category: MAP_BASEMAP_FAILURE_CATEGORY.UNCONFIGURED,
      reason: 'UNCONFIGURED',
      message: MAP_BASEMAP_FAILURE_COPY.UNCONFIGURED,
    });
  });
});

describe('Native renderer failure code (R25 / D11 / AC6)', () => {
  it('emits STYLE_LOAD_FAILED with the RESOURCE category and never RENDERER_FAILURE', () => {
    expect(failed.diagnostic).toEqual({
      category: 'RESOURCE',
      reason: 'STYLE_LOAD_FAILED',
      message: MAP_BASEMAP_FAILURE_COPY.STYLE_LOAD_FAILED,
    });
    expect(failed.lifecycle).toBe('error');
  });

  it('drops renderer events from a stale revision', () => {
    const retried = reduceNativeProviderState(failed, { type: 'provider-retry' });

    expect(retried.providerRevision).toBe(2);
    expect(
      reduceNativeProviderState(retried, { type: 'renderer-ready', providerRevision: 1 }),
    ).toBe(retried);
  });

  it('reflects ready once per renderer revision (R33)', () => {
    const again = reduceNativeProviderState(ready, {
      type: 'renderer-ready',
      providerRevision: 1,
    });

    expect(again).toBe(ready);
  });
});

describe('Native session retry budget (R18 / AC15)', () => {
  it('spends exactly one retry per session and keeps the control disabled afterwards', () => {
    expect(MAX_PROVIDER_RETRIES_PER_SESSION).toBe(1);
    expect(canRetryProvider(loading)).toBe(false);
    expect(canRetryProvider(failed)).toBe(true);

    const retried = reduceNativeProviderState(failed, { type: 'provider-retry' });

    expect(retried).toMatchObject({ lifecycle: 'loading', retriesUsed: 1, providerRevision: 2 });

    const exhausted = reduceNativeProviderState(retried, {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'ready',
    });

    expect(canRetryProvider(exhausted)).toBe(false);

    // A repeated activation or a duplicated event replay must not create a
    // third revision, which is what would issue an unbudgeted provider request.
    const replayed = reduceNativeProviderState(exhausted, { type: 'provider-retry' });

    expect(replayed).toBe(exhausted);
    expect(replayed.providerRevision).toBe(2);
  });

  it('does not refill the budget on ready, failure, fallback or revision change', () => {
    const retried = reduceNativeProviderState(failed, { type: 'provider-retry' });
    const recovered = reduceNativeProviderState(retried, {
      type: 'renderer-ready',
      providerRevision: 2,
    });
    const fellBack = reduceNativeProviderState(recovered, { type: 'use-local', scenario: 'ready' });

    expect(recovered.retriesUsed).toBe(1);
    expect(fellBack.retriesUsed).toBe(1);
    expect(canRetryProvider(fellBack)).toBe(false);
  });

  it('resets the budget only on a new valid-provider mount', () => {
    expect(createInitialNativeProviderState(PROVIDER_RESOLUTION)).toMatchObject({
      retriesUsed: 0,
      providerRevision: 1,
    });
  });

  it('offers the manual local fallback while the remote basemap is visible', () => {
    expect(canUseLocalFallback(loading)).toBe(true);
    expect(canUseLocalFallback(ready)).toBe(true);
    expect(canUseLocalFallback(failed)).toBe(false);
    expect(reduceNativeProviderState(failed, { type: 'use-local', scenario: 'ready' })).toBe(
      failed,
    );
  });

  it('moves provider retry focus only once the retry reaches a terminal state', () => {
    const retried = reduceNativeProviderState(failed, { type: 'provider-retry' });

    expect(shouldRestoreProviderRetryFocus(true, retried)).toBe(false);
    expect(
      shouldRestoreProviderRetryFocus(
        true,
        reduceNativeProviderState(retried, { type: 'renderer-ready', providerRevision: 2 }),
      ),
    ).toBe(true);
    expect(shouldRestoreProviderRetryFocus(false, failed)).toBe(false);
  });
});

describe('Native attempt bound (R32 / AC15)', () => {
  it('uses the shared production constant', () => {
    expect(MAP_BASEMAP_ATTEMPT_TIMEOUT_MS).toBe(15000);
  });

  it('arms only while loading and releases on every terminal transition', () => {
    const scheduled: number[] = [];
    let release = 0;
    const schedule = (_callback: () => void, delayMs: number) => {
      scheduled.push(delayMs);
      return () => {
        release += 1;
      };
    };

    const dispose = scheduleAttemptBound(
      loading,
      () => 'ready',
      25,
      schedule,
      () => {},
    );

    expect(scheduled).toEqual([25]);
    expect(
      scheduleAttemptBound(
        ready,
        () => 'ready',
        25,
        schedule,
        () => {},
      ),
    ).toBeNull();
    expect(
      scheduleAttemptBound(
        failed,
        () => 'ready',
        25,
        schedule,
        () => {},
      ),
    ).toBeNull();
    expect(
      scheduleAttemptBound(
        createInitialNativeProviderState(LOCAL_RESOLUTION),
        () => 'ready',
        25,
        schedule,
        () => {},
      ),
    ).toBeNull();

    dispose?.();
    expect(release).toBe(1);
  });

  it('transitions to ATTEMPT_TIMEOUT without waiting real time and ignores stale bounds', () => {
    const armed: Array<() => void> = [];
    let state = loading;
    let scenario: 'ready' | 'empty' = 'ready';
    const dispose = scheduleAttemptBound(
      state,
      () => scenario,
      25,
      (callback) => {
        armed.push(callback);
        return () => {};
      },
      (event) => {
        state = reduceNativeProviderState(state, event);
      },
    );
    const fire = () => armed[0]?.();

    expect(dispose).not.toBeNull();
    // Scenario changes belong to the same provider attempt. The existing bound
    // reads the latest overlay at expiry instead of being cancelled and rearmed.
    scenario = 'empty';
    fire();

    expect(state.lifecycle).toBe('error');
    expect(state.preservedCanvas).toEqual({ scenario: 'empty', kind: 'scenario' });
    expect(state.diagnostic).toEqual({
      category: 'RESOURCE',
      reason: 'ATTEMPT_TIMEOUT',
      message: MAP_BASEMAP_FAILURE_COPY.ATTEMPT_TIMEOUT,
    });

    // A bound that fires after its attempt already ended is discarded.
    const before = state;
    fire();
    expect(state).toBe(before);
  });
});

describe('Native provider retry scenario normalization (R29 / AC6)', () => {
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
});

describe('Native status surface arbitration (R29 / AC6 / AC13)', () => {
  it('keeps the existing local scenario presentation in local mode', () => {
    const local = createInitialNativeProviderState(LOCAL_RESOLUTION);
    const scenario = createNativeMapPresentation('empty');

    expect(compose(local, scenario)).toMatchObject({
      owner: 'local-scenario',
      status: 'empty',
      title: scenario.title,
      message: '현재 local validation scenario에는 표시할 POI가 없습니다.',
    });
  });

  it('lets provider loading own the surface while the scenario keeps the overlay', () => {
    const scenario = createNativeMapPresentation('geometry-missing');
    const composed = compose(loading, scenario);

    expect(composed).toMatchObject({
      owner: 'provider-loading',
      status: 'loading',
      title: MAP_BASEMAP_LIFECYCLE_COPY.loading,
      message: null,
    });
    expect(composed.markers).toEqual(scenario.markers);
  });

  it('uses the provider ready copy and the ready overlay for scenario ready', () => {
    const composed = compose(ready, createNativeMapPresentation('ready'));

    expect(composed).toMatchObject({
      owner: 'provider-ready',
      status: 'ready',
      title: MAP_BASEMAP_LIFECYCLE_COPY.ready,
      message: null,
    });
    expect(composed.footprints.features).toHaveLength(3);
  });

  it.each(['empty', 'geometry-missing', 'anchor-missing'] as const)(
    'keeps the %s scenario copy provider-safe while ready',
    (scenario) => {
      const composed = compose(ready, createNativeMapPresentation(scenario));

      expect(composed.owner).toBe('provider-safe-scenario');
      expect(composed.message).not.toBe(
        '현재 local validation scenario에는 표시할 POI가 없습니다.',
      );
    },
  );

  it('replaces only the local-only empty message', () => {
    expect(toProviderSafeMessage('현재 local validation scenario에는 표시할 POI가 없습니다.')).toBe(
      MAP_BASEMAP_PROVIDER_SAFE_COPY.scenarioEmpty,
    );
    expect(toProviderSafeMessage('POI anchor가 없어 지도에 표시하지 않았습니다.')).toBe(
      'POI anchor가 없어 지도에 표시하지 않았습니다.',
    );
  });

  it('falls back to the provider ready copy for a stale non-safe scenario', () => {
    const composed = compose(ready, createNativeMapPresentation('loading'));

    expect(composed.owner).toBe('provider-ready');
    expect(composed.footprints.features).toHaveLength(3);
  });

  it.each([
    ['unconfigured', createInitialNativeProviderState(UNCONFIGURED_RESOLUTION), 'fallback'],
    ['error', failed, 'error'],
  ] as const)('lets the provider terminal presentation own %s', (_label, state, status) => {
    expect(compose(state, createNativeMapPresentation('ready'))).toMatchObject({
      owner: 'provider-terminal',
      status,
      message: null,
    });
  });

  it('shows the retry-exhausted fallback copy once the budget is spent', () => {
    const retried = reduceNativeProviderState(failed, { type: 'provider-retry' });
    const readyAgain = reduceNativeProviderState(retried, {
      type: 'renderer-ready',
      providerRevision: 2,
    });
    const exhaustedFallback = reduceNativeProviderState(readyAgain, {
      type: 'use-local',
      scenario: 'ready',
    });
    const spareFallback = reduceNativeProviderState(ready, {
      type: 'use-local',
      scenario: 'ready',
    });

    expect(compose(spareFallback, createNativeMapPresentation('ready')).title).toBe(
      MAP_BASEMAP_LIFECYCLE_COPY['local-fallback'],
    );
    expect(compose(exhaustedFallback, createNativeMapPresentation('ready')).title).toBe(
      MAP_BASEMAP_LIFECYCLE_COPY['local-fallback-retry-exhausted'],
    );
  });
});

describe('Native terminal overlay continuity (R17 / AC6)', () => {
  /**
   * The reachable path the review identified: a stale non-provider-safe
   * scenario is replaced by the provider-ready overlay while `ready`, so the
   * terminal transition must carry that overlay over instead of falling back to
   * the stale scenario's empty canvas.
   */
  function reachStaleReady() {
    const fellBack = reduceNativeProviderState(ready, { type: 'use-local', scenario: 'ready' });
    const retried = reduceNativeProviderState(fellBack, { type: 'provider-retry' });

    return reduceNativeProviderState(retried, { type: 'renderer-ready', providerRevision: 2 });
  }

  it('keeps the displayed overlay when a synthetic failure removes the remote map', () => {
    const readyAgain = reachStaleReady();
    const staleScenario = createNativeMapPresentation('loading');

    expect(compose(readyAgain, staleScenario).footprints.features).toHaveLength(3);

    const injected = reduceNativeProviderState(readyAgain, {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'loading',
    });
    const composed = compose(injected, staleScenario);

    expect(composed.owner).toBe('provider-terminal');
    expect(composed.footprints.features).toHaveLength(3);
  });

  it('keeps the displayed overlay across an explicit local fallback', () => {
    const fellBack = reduceNativeProviderState(reachStaleReady(), {
      type: 'use-local',
      scenario: 'loading',
    });
    const composed = compose(fellBack, createNativeMapPresentation('loading'));

    expect(composed.owner).toBe('provider-terminal');
    expect(composed.footprints.features).toHaveLength(3);
  });

  it('keeps the displayed overlay when the attempt bound expires', () => {
    // The bound only arms while `loading`, and that branch renders the scenario
    // overlay, so the preserved canvas is the scenario one.
    const timedOut = reduceNativeProviderState(loading, {
      type: 'attempt-timeout',
      providerRevision: 1,
      scenario: 'ready',
    });
    const composed = compose(timedOut, createNativeMapPresentation('ready'));

    expect(composed.owner).toBe('provider-terminal');
    expect(composed.status).toBe('error');
    expect(composed.footprints.features).toHaveLength(3);
  });

  it('hands the overlay back to the scenario once the user picks a different one', () => {
    const injected = reduceNativeProviderState(reachStaleReady(), {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'loading',
    });

    // R29 keeps the existing local scenario semantics once only the local
    // canvas is visible, so a later scenario press must not stay pinned to the
    // preserved provider overlay.
    expect(
      compose(injected, createNativeMapPresentation('empty')).footprints.features,
    ).toHaveLength(0);
    expect(compose(injected, createNativeMapPresentation('geometry-missing')).markers).toHaveLength(
      1,
    );
  });

  it('preserves the scenario overlay when it already owned the canvas', () => {
    const injected = reduceNativeProviderState(ready, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'empty',
    });

    expect(injected.preservedCanvas).toEqual({ scenario: 'empty', kind: 'scenario' });
    expect(
      compose(injected, createNativeMapPresentation('empty')).footprints.features,
    ).toHaveLength(0);
  });

  it('captures the loading overlay rather than the ready one when loading fails', () => {
    // From `loading` the scenario always owns the canvas, so a failure there
    // must not promote the provider-ready overlay the user never saw.
    const injected = reduceNativeProviderState(loading, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'loading',
    });

    expect(injected.preservedCanvas).toEqual({ scenario: 'loading', kind: 'scenario' });
    expect(
      compose(injected, createNativeMapPresentation('loading')).footprints.features,
    ).toHaveLength(0);
  });

  it('clears the preserved overlay when a retry starts a new attempt', () => {
    expect(failed.preservedCanvas).not.toBeNull();
    expect(
      reduceNativeProviderState(failed, { type: 'provider-retry' }).preservedCanvas,
    ).toBeNull();
  });
});

describe('Native announcement dedupe key (R29 / AC6)', () => {
  it('uses the scenario only while a scenario owns the presentation', () => {
    expect(selectAnnouncementScenarioKey('local-scenario', 'empty')).toBe('empty');
    expect(selectAnnouncementScenarioKey('provider-safe-scenario', 'empty')).toBe('empty');
  });

  it('uses the presentation owner while the provider owns the surface', () => {
    // Otherwise pressing scenario buttons in a provider terminal state would
    // re-announce a byte-identical sentence, because the terminal copy does not
    // mention the scenario at all.
    for (const owner of ['provider-terminal', 'provider-loading', 'provider-ready'] as const) {
      expect(selectAnnouncementScenarioKey(owner, 'empty')).toBe(owner);
      expect(selectAnnouncementScenarioKey(owner, 'geometry-missing')).toBe(owner);
    }
  });

  it('dedupes repeated scenario presses against an unchanged terminal presentation', () => {
    const unconfigured = createInitialNativeProviderState(UNCONFIGURED_RESOLUTION);
    const announcements = (['empty', 'geometry-missing', 'anchor-missing'] as const).map(
      (scenario) => {
        const composed = compose(unconfigured, createNativeMapPresentation(scenario));

        return {
          message: composed.message ?? composed.title,
          scenario: selectAnnouncementScenarioKey(composed.owner, scenario),
          status: composed.status,
        };
      },
    );

    const first = announcements[0] ?? null;

    expect(first).not.toBeNull();
    for (const next of announcements) {
      expect(shouldAnnounceTransition(first, next)).toBe(false);
    }
  });
});

describe('Native provider control arbitration (R19 / AC13)', () => {
  it('keeps the current local presentation and controls during app-owned prefetch', () => {
    const scenario = createNativeMapPresentation('loading');
    const composed = composeNativeMapPresentation(loading, scenario, readyPresentation, false);

    expect(composed).toMatchObject({
      owner: 'local-scenario',
      status: 'loading',
      title: scenario.title,
      message: scenario.message,
    });
    expect(isSyntheticLoadingDisabled(loading, 'loading', false)).toBe(false);
    expect(shouldInjectSyntheticProviderFailure(loading, 'error', false)).toBe(false);
    expect(selectNativeChromeSubtitle(loading, false)).toBe(NATIVE_LOCAL_CHROME_SUBTITLE);
    expect(toProviderSafeScenarioOptions(loading, NATIVE_MAP_SCENARIO_OPTIONS, false)).toBe(
      NATIVE_MAP_SCENARIO_OPTIONS,
    );
    expect(canUseLocalFallback(loading)).toBe(true);
  });

  it('disables the synthetic loading control only while the remote basemap is visible', () => {
    expect(isSyntheticLoadingDisabled(loading, 'loading')).toBe(true);
    expect(isSyntheticLoadingDisabled(ready, 'loading')).toBe(true);
    expect(isSyntheticLoadingDisabled(failed, 'loading')).toBe(false);
    expect(
      isSyntheticLoadingDisabled(createInitialNativeProviderState(LOCAL_RESOLUTION), 'loading'),
    ).toBe(false);
    expect(isSyntheticLoadingDisabled(ready, 'empty')).toBe(false);
  });

  it('routes the scenario retry through the provider budget inside a session', () => {
    expect(shouldRouteRetryToProvider(failed, 'retry')).toBe(true);
    expect(isScenarioRetryDisabled(failed, 'retry')).toBe(false);
    expect(isScenarioRetryDisabled(loading, 'retry')).toBe(true);
    // A failed local fallback canvas must stay recoverable through the local
    // renderer restart even when the provider budget is spent.
    expect(shouldRouteRetryToProvider(failed, 'retry', true)).toBe(false);
    expect(
      shouldRouteRetryToProvider(createInitialNativeProviderState(LOCAL_RESOLUTION), 'retry'),
    ).toBe(false);
  });

  it('injects the simulated STYLE_LOAD_FAILED only while remote is visible (D13)', () => {
    expect(shouldInjectSyntheticProviderFailure(ready, 'error')).toBe(true);
    expect(shouldInjectSyntheticProviderFailure(loading, 'error')).toBe(true);
    expect(shouldInjectSyntheticProviderFailure(failed, 'error')).toBe(false);
    expect(shouldInjectSyntheticProviderFailure(ready, 'empty')).toBe(false);

    const injected = reduceNativeProviderState(ready, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'ready',
    });

    expect(injected.lifecycle).toBe('error');
    expect(isRemoteBasemapVisible(injected)).toBe(false);
    expect(canRetryProvider(injected)).toBe(true);
  });

  it('describes the synthetic error control as a simulation only while remote is visible', () => {
    const providerOptions = toProviderSafeScenarioOptions(ready, NATIVE_MAP_SCENARIO_OPTIONS);
    const localOptions = toProviderSafeScenarioOptions(failed, NATIVE_MAP_SCENARIO_OPTIONS);

    expect(providerOptions.find((option) => option.id === 'error')?.description).toBe(
      MAP_BASEMAP_PROVIDER_SAFE_COPY.syntheticErrorControl,
    );
    expect(localOptions.find((option) => option.id === 'error')?.description).toBe(
      '로컬 렌더러 오류와 재시도를 확인합니다.',
    );
    expect(providerOptions.find((option) => option.id === 'retry')?.description).toBe(
      '렌더러를 초기화하고 준비 상태로 복귀합니다.',
    );
  });
});

describe('Native chrome copy (R30 / AC13)', () => {
  it('replaces only the subtitle and only while the remote basemap is visible', () => {
    expect(selectNativeChromeSubtitle(loading)).toBe(
      MAP_BASEMAP_PROVIDER_SAFE_COPY.nativeChromeSubtitle,
    );
    expect(selectNativeChromeSubtitle(ready)).toBe(
      MAP_BASEMAP_PROVIDER_SAFE_COPY.nativeChromeSubtitle,
    );

    for (const state of [
      createInitialNativeProviderState(LOCAL_RESOLUTION),
      createInitialNativeProviderState(UNCONFIGURED_RESOLUTION),
      failed,
      reduceNativeProviderState(ready, { type: 'use-local', scenario: 'ready' }),
    ]) {
      expect(selectNativeChromeSubtitle(state)).toBe(NATIVE_LOCAL_CHROME_SUBTITLE);
    }
  });
});
