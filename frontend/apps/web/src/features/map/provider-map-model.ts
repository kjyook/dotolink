import {
  MAP_BASEMAP_LIFECYCLE_COPY,
  MAP_BASEMAP_PROVIDER_SAFE_COPY,
  MAX_PROVIDER_RETRIES_PER_SESSION,
  sanitizeMapBasemapDiagnostic,
  type MapBasemapConfigResolution,
  type MapBasemapDiagnostic,
  type MapBasemapLifecycle,
  type MapRenderScenario,
} from '@pinpop/shared';

import type {
  WebMapPresentation,
  WebMapPresentationStatus,
  WebMapScenarioOption,
  WebMapScenarioState,
} from './local-map-model';

/**
 * Renderer-event failures reachable on Web. Per R25 the initial style failure
 * maps to `STYLE_LOAD_FAILED` and the post-load failure to `RENDERER_FAILURE`;
 * `ATTEMPT_TIMEOUT` is emitted by the PinPop-owned bound, not by MapLibre.
 */
export type WebProviderRendererFailure = 'STYLE_LOAD_FAILED' | 'RENDERER_FAILURE';

export interface WebProviderState {
  readonly lifecycle: MapBasemapLifecycle;
  readonly diagnostic: MapBasemapDiagnostic | null;
  readonly retriesUsed: number;
  /**
   * Identifies the live provider attempt. `0` means no provider renderer is or
   * was mounted. Renderer callbacks echo the revision they were mounted with so
   * callbacks arriving after a terminal transition or a retry are discarded.
   */
  readonly providerRevision: number;
}

export type WebProviderEvent =
  | { readonly type: 'renderer-ready'; readonly providerRevision: number }
  | {
      readonly type: 'renderer-failed';
      readonly providerRevision: number;
      readonly reason: WebProviderRendererFailure;
    }
  | { readonly type: 'attempt-timeout'; readonly providerRevision: number }
  | { readonly type: 'provider-retry' }
  | { readonly type: 'use-local' };

export type WebStatusPresentationOwner =
  | 'local-scenario'
  | 'provider-loading'
  | 'provider-ready'
  | 'provider-safe-scenario'
  | 'provider-terminal';

export interface WebComposedPresentation {
  readonly owner: WebStatusPresentationOwner;
  readonly status: WebMapPresentationStatus;
  readonly title: string;
  readonly message: string | null;
  readonly footprints: WebMapPresentation['footprints'];
  readonly markers: WebMapPresentation['markers'];
}

const LOCAL_ONLY_EMPTY_MESSAGE = '현재 local validation scenario에는 표시할 POI가 없습니다.';

/** The scenarios R29 allows to change the overlay while the provider is ready. */
const PROVIDER_SAFE_SCENARIOS: ReadonlySet<MapRenderScenario> = new Set([
  'empty',
  'geometry-missing',
  'anchor-missing',
]);

export function createInitialWebProviderState(
  resolution: MapBasemapConfigResolution,
): WebProviderState {
  if (resolution.kind === 'provider') {
    return {
      lifecycle: 'loading',
      diagnostic: null,
      retriesUsed: 0,
      providerRevision: 1,
    };
  }

  if (resolution.kind === 'failure') {
    return {
      lifecycle: 'unconfigured',
      diagnostic: sanitizeMapBasemapDiagnostic(resolution.reason, null),
      retriesUsed: 0,
      providerRevision: 0,
    };
  }

  return {
    lifecycle: 'local',
    diagnostic: null,
    retriesUsed: 0,
    providerRevision: 0,
  };
}

/**
 * True while a remote MapTiler renderer is mounted and visible. Every
 * visibility-gated rule — attribution, provider-safe copy and the synthetic
 * `loading` control — keys off this rather than the configured mode, because a
 * `maptiler` mode whose remote canvas is gone must not show provider copy.
 */
export function isRemoteBasemapVisible(state: WebProviderState): boolean {
  return state.lifecycle === 'loading' || state.lifecycle === 'ready';
}

export function isProviderSession(state: WebProviderState): boolean {
  return state.providerRevision > 0;
}

export function canRetryProvider(state: WebProviderState): boolean {
  return (
    isProviderSession(state) &&
    state.retriesUsed < MAX_PROVIDER_RETRIES_PER_SESSION &&
    (state.lifecycle === 'error' || state.lifecycle === 'local-fallback')
  );
}

export function canUseLocalFallback(state: WebProviderState): boolean {
  return isProviderSession(state) && isRemoteBasemapVisible(state);
}

/**
 * R20/R29 retry focus for the provider path. Activating a provider retry
 * disables the control that had focus, so focus must move to the status surface
 * once the retry reaches its next terminal state — never while it is still
 * loading, and exactly once per activation.
 */
export function shouldRestoreProviderRetryFocus(
  retryFocusPending: boolean,
  state: WebProviderState,
): boolean {
  return retryFocusPending && isProviderSession(state) && state.lifecycle !== 'loading';
}

/**
 * R29 keeps `loading` as a synthetic local scenario. It can be selected after
 * an explicit local fallback, but it must not survive a provider retry and
 * become the selected scenario once the remote basemap reaches `ready`.
 */
export function normalizeScenarioForProviderRetry(
  state: WebMapScenarioState,
): WebMapScenarioState {
  return state.scenario === 'loading' ? { ...state, scenario: 'ready' } : state;
}

export function reduceWebProviderState(
  state: WebProviderState,
  event: WebProviderEvent,
): WebProviderState {
  if (event.type === 'provider-retry') {
    if (!canRetryProvider(state)) {
      return state;
    }

    // The budget is consumed before the new revision exists, so a duplicated
    // activation cannot create a second renderer revision or provider request.
    return {
      lifecycle: 'loading',
      diagnostic: null,
      retriesUsed: state.retriesUsed + 1,
      providerRevision: state.providerRevision + 1,
    };
  }

  if (event.type === 'use-local') {
    if (!canUseLocalFallback(state)) {
      return state;
    }

    return {
      ...state,
      lifecycle: 'local-fallback',
      diagnostic: null,
    };
  }

  if (event.providerRevision !== state.providerRevision || !isProviderSession(state)) {
    return state;
  }

  if (event.type === 'renderer-ready') {
    if (state.lifecycle !== 'loading') {
      return state;
    }

    return { ...state, lifecycle: 'ready', diagnostic: null };
  }

  if (event.type === 'attempt-timeout') {
    if (state.lifecycle !== 'loading') {
      return state;
    }

    return {
      ...state,
      lifecycle: 'error',
      diagnostic: sanitizeMapBasemapDiagnostic('ATTEMPT_TIMEOUT', null),
    };
  }

  if (!isRemoteBasemapVisible(state)) {
    return state;
  }

  return {
    ...state,
    lifecycle: 'error',
    diagnostic: sanitizeMapBasemapDiagnostic(event.reason, null),
  };
}

export type AttemptBoundScheduler = (
  callback: () => void,
  delayMs: number,
) => () => void;

/**
 * R32 attempt bound, expressed as a pure decision so the bound can be injected
 * and the terminal transition verified without waiting real time. The bound is
 * armed only while a provider revision is loading and the returned disposer
 * releases it on ready, any terminal transition, retry or unmount. The revision
 * is captured at arm time, so a timeout that fires after the attempt ended is
 * discarded by the reducer as a stale callback.
 */
export function scheduleAttemptBound(
  state: WebProviderState,
  boundMs: number,
  schedule: AttemptBoundScheduler,
  dispatch: (event: WebProviderEvent) => void,
): (() => void) | null {
  if (state.lifecycle !== 'loading' || !isProviderSession(state)) {
    return null;
  }

  const boundedRevision = state.providerRevision;

  return schedule(() => {
    dispatch({ type: 'attempt-timeout', providerRevision: boundedRevision });
  }, boundMs);
}

function providerTerminalPresentation(state: WebProviderState): {
  readonly status: WebMapPresentationStatus;
  readonly title: string;
} {
  if (state.lifecycle === 'error') {
    return {
      status: 'error',
      title: state.diagnostic?.message ?? MAP_BASEMAP_LIFECYCLE_COPY['local-fallback'],
    };
  }

  if (state.lifecycle === 'local-fallback') {
    return {
      status: 'fallback',
      title: canRetryProvider(state)
        ? MAP_BASEMAP_LIFECYCLE_COPY['local-fallback']
        : MAP_BASEMAP_LIFECYCLE_COPY['local-fallback-retry-exhausted'],
    };
  }

  return {
    status: 'fallback',
    title: state.diagnostic?.message ?? MAP_BASEMAP_LIFECYCLE_COPY['local-fallback'],
  };
}

/**
 * R29 arbitration. The provider owns the single persistent status surface in
 * every lifecycle except `local`; while the provider is `ready` the existing
 * overlay scenarios still change the canvas but their local-only copy is
 * replaced so a provider-backed map is never described as a local canvas.
 */
export function composeWebMapPresentation(
  state: WebProviderState,
  scenarioPresentation: WebMapPresentation,
  providerReadyPresentation: WebMapPresentation,
): WebComposedPresentation {
  const canvas = {
    footprints: scenarioPresentation.footprints,
    markers: scenarioPresentation.markers,
  };

  if (state.lifecycle === 'local') {
    return {
      owner: 'local-scenario',
      status: scenarioPresentation.status,
      title: scenarioPresentation.title,
      message: scenarioPresentation.message,
      ...canvas,
    };
  }

  if (state.lifecycle === 'loading') {
    return {
      owner: 'provider-loading',
      status: 'loading',
      title: MAP_BASEMAP_LIFECYCLE_COPY.loading,
      message: null,
      ...canvas,
    };
  }

  if (state.lifecycle === 'ready') {
    // Only the three overlay-only scenarios R29 names may describe a visible
    // remote basemap. Any other scenario — including one left behind by a
    // local-fallback detour and a later provider retry — falls to the provider
    // ready copy, because local-only copy over a loaded remote basemap is
    // exactly what R30 forbids. Opting in rather than enumerating the
    // exclusions keeps this closed if the scenario set ever grows.
    if (!PROVIDER_SAFE_SCENARIOS.has(scenarioPresentation.scenario)) {
      // The stale scenario's canvas is empty, so reusing it would show a ready
      // remote basemap with the PinPop overlay missing. R16/AC4 require the
      // overlay over the basemap, so the ready canvas owns this branch too.
      return {
        owner: 'provider-ready',
        status: 'ready',
        title: MAP_BASEMAP_LIFECYCLE_COPY.ready,
        message: null,
        footprints: providerReadyPresentation.footprints,
        markers: providerReadyPresentation.markers,
      };
    }

    return {
      owner: 'provider-safe-scenario',
      status: scenarioPresentation.status,
      title: scenarioPresentation.title,
      message: toProviderSafeMessage(scenarioPresentation.message),
      ...canvas,
    };
  }

  const terminal = providerTerminalPresentation(state);

  return {
    owner: 'provider-terminal',
    status: terminal.status,
    title: terminal.title,
    message: null,
    ...canvas,
  };
}

/**
 * Only the exact local-only strings from the R30 table are replaced. Copy that
 * does not become false over a remote basemap is kept so the PP-40 pinned
 * assertions do not churn.
 */
export function toProviderSafeMessage(message: string): string {
  return message === LOCAL_ONLY_EMPTY_MESSAGE
    ? MAP_BASEMAP_PROVIDER_SAFE_COPY.scenarioEmpty
    : message;
}

export function isSyntheticLoadingDisabled(
  state: WebProviderState,
  scenario: MapRenderScenario,
): boolean {
  return scenario === 'loading' && isRemoteBasemapVisible(state);
}

/**
 * Inside a provider session the existing `retry` scenario control is the R18
 * non-stable action, so it must go through the session retry budget instead of
 * bumping the local renderer revision. Otherwise it would remount MapLibre with
 * the keyed style URL and issue an unbudgeted, unbounded provider load.
 */
export function shouldRouteRetryToProvider(
  state: WebProviderState,
  scenario: MapRenderScenario,
  hasLocalRendererError = false,
): boolean {
  // Once the local fallback canvas itself has failed it is the local renderer,
  // not the provider, that needs restarting; otherwise a session with a spent
  // budget would have no reachable way to recover the canvas.
  return scenario === 'retry' && isProviderSession(state) && !hasLocalRendererError;
}

export function isScenarioRetryDisabled(
  state: WebProviderState,
  scenario: MapRenderScenario,
  hasLocalRendererError = false,
): boolean {
  return (
    shouldRouteRetryToProvider(state, scenario, hasLocalRendererError) && !canRetryProvider(state)
  );
}

/**
 * Per D13 the synthetic `error` control simulates a provider failure once a
 * provider session exists, instead of the local renderer error. Web injects
 * `RENDERER_FAILURE`; the injected failure is never recorded as actual
 * provider failure evidence.
 */
export function shouldInjectSyntheticProviderFailure(
  state: WebProviderState,
  scenario: MapRenderScenario,
): boolean {
  return scenario === 'error' && isRemoteBasemapVisible(state);
}

const LOCAL_ONLY_ERROR_CONTROL_DESCRIPTION = '로컬 렌더러 오류와 재시도를 확인합니다.';

/**
 * While the remote basemap is visible the synthetic `error` control simulates a
 * provider failure, so its description says so rather than claiming a local
 * renderer error. Every other control description is left untouched.
 */
export function toProviderSafeScenarioOptions(
  state: WebProviderState,
  options: readonly WebMapScenarioOption[],
): readonly WebMapScenarioOption[] {
  if (!isRemoteBasemapVisible(state)) {
    return options;
  }

  return options.map((option) =>
    option.description === LOCAL_ONLY_ERROR_CONTROL_DESCRIPTION
      ? { ...option, description: MAP_BASEMAP_PROVIDER_SAFE_COPY.syntheticErrorControl }
      : option,
  );
}

/**
 * R30 chrome replacements. Applied only while the remote basemap is visible so
 * a local-only canvas never carries provider copy and vice versa.
 */
export function selectWebChromeCopy(state: WebProviderState): {
  readonly heading: string;
  readonly caption: string;
  readonly description: string;
} {
  if (isRemoteBasemapVisible(state)) {
    return {
      heading: MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeHeading,
      caption: MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeCaption,
      description: MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeDescription,
    };
  }

  return {
    heading: '서울 POI 건물 로컬 캔버스',
    caption: 'Local validation only',
    description:
      '실제 basemap이 아닌 repository-owned 단색 캔버스입니다. 위치·외부 provider 요청은 사용하지 않습니다.',
  };
}
