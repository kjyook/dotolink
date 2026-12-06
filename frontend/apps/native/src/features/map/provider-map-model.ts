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
  NativeMapPresentation,
  NativeMapPresentationStatus,
  NativeMapScenarioOption,
  NativeMapScenarioState,
} from './native-map-model';

/**
 * R25/D11: MLRN 11.3.6 exposes `onDidFailLoadingMap` as the only renderer
 * failure event and has no post-load renderer-failure event, so the Native
 * renderer path emits exactly one code. `RENDERER_FAILURE` is web-only and
 * `ATTEMPT_TIMEOUT` comes from the PinPop-owned bound, not from MapLibre.
 */
export type NativeProviderRendererFailure = 'STYLE_LOAD_FAILED';

/**
 * Which overlay was on screen when a visible remote basemap was removed, kept
 * so the terminal state can carry it over (R17/AC6). It is scoped to the
 * scenario it was captured under: once the user picks a different scenario the
 * local scenario semantics R29 preserves take over again.
 */
export interface PreservedCanvas {
  readonly scenario: Exclude<MapRenderScenario, 'retry'>;
  readonly kind: 'provider-ready' | 'scenario';
}

export interface NativeProviderState {
  readonly lifecycle: MapBasemapLifecycle;
  readonly diagnostic: MapBasemapDiagnostic | null;
  readonly retriesUsed: number;
  /**
   * Identifies the live provider attempt. `0` means no provider renderer is or
   * was mounted. Renderer callbacks echo the revision they were mounted with so
   * callbacks arriving after a terminal transition or a retry are discarded.
   */
  readonly providerRevision: number;
  readonly preservedCanvas: PreservedCanvas | null;
}

/**
 * Every event that can remove a visible remote basemap carries the scenario in
 * effect at that moment, because the overlay to preserve depends on it and the
 * reducer has no other way to know what was rendered.
 */
export type NativeProviderEvent =
  | { readonly type: 'renderer-ready'; readonly providerRevision: number }
  | {
      readonly type: 'renderer-failed';
      readonly providerRevision: number;
      readonly reason: NativeProviderRendererFailure;
      readonly scenario: Exclude<MapRenderScenario, 'retry'>;
    }
  | {
      readonly type: 'attempt-timeout';
      readonly providerRevision: number;
      readonly scenario: Exclude<MapRenderScenario, 'retry'>;
    }
  | { readonly type: 'provider-retry' }
  | { readonly type: 'use-local'; readonly scenario: Exclude<MapRenderScenario, 'retry'> };

export type NativeStatusPresentationOwner =
  | 'local-scenario'
  | 'provider-loading'
  | 'provider-ready'
  | 'provider-safe-scenario'
  | 'provider-terminal';

export interface NativeComposedPresentation {
  readonly owner: NativeStatusPresentationOwner;
  readonly status: NativeMapPresentationStatus;
  readonly title: string;
  readonly message: string | null;
  readonly footprints: NativeMapPresentation['footprints'];
  readonly markers: NativeMapPresentation['markers'];
}

const LOCAL_ONLY_EMPTY_MESSAGE = '현재 local validation scenario에는 표시할 POI가 없습니다.';

export const NATIVE_LOCAL_CHROME_SUBTITLE =
  'Local validation only · 실제 basemap이 아닌 repository-owned canvas와 synthetic fixture입니다.';

const LOCAL_ONLY_ERROR_CONTROL_DESCRIPTION = '로컬 렌더러 오류와 재시도를 확인합니다.';

/** The scenarios R29 allows to change the overlay while the provider is ready. */
const PROVIDER_SAFE_SCENARIOS: ReadonlySet<MapRenderScenario> = new Set([
  'empty',
  'geometry-missing',
  'anchor-missing',
]);

export function createInitialNativeProviderState(
  resolution: MapBasemapConfigResolution,
): NativeProviderState {
  if (resolution.kind === 'provider') {
    return {
      lifecycle: 'loading',
      diagnostic: null,
      retriesUsed: 0,
      providerRevision: 1,
      preservedCanvas: null,
    };
  }

  if (resolution.kind === 'failure') {
    return {
      lifecycle: 'unconfigured',
      diagnostic: sanitizeMapBasemapDiagnostic(resolution.reason, null),
      retriesUsed: 0,
      providerRevision: 0,
      preservedCanvas: null,
    };
  }

  return {
    lifecycle: 'local',
    diagnostic: null,
    retriesUsed: 0,
    providerRevision: 0,
    preservedCanvas: null,
  };
}

/**
 * Captures the overlay the user could actually see at the moment the remote
 * basemap is removed. `ready` swaps in the provider overlay for scenarios R29
 * does not allow to change it, while `loading` always renders the scenario
 * overlay, so the capture has to follow whichever branch was rendering.
 */
function captureDisplayedCanvas(
  state: NativeProviderState,
  scenario: Exclude<MapRenderScenario, 'retry'>,
): PreservedCanvas {
  return {
    scenario,
    kind:
      state.lifecycle === 'ready' && !PROVIDER_SAFE_SCENARIOS.has(scenario)
        ? 'provider-ready'
        : 'scenario',
  };
}

/**
 * True while a remote MapTiler renderer is mounted and visible. Every
 * visibility-gated rule — attribution, provider-safe copy and the synthetic
 * `loading` control — keys off this rather than the configured mode, because a
 * `maptiler` mode whose remote canvas is gone must not show provider copy.
 */
export function isRemoteBasemapVisible(state: NativeProviderState): boolean {
  return state.lifecycle === 'loading' || state.lifecycle === 'ready';
}

export function isProviderSession(state: NativeProviderState): boolean {
  return state.providerRevision > 0;
}

/**
 * A newly remounted provider session first exposes a temporary local canvas
 * while its guarded style is loading. Return focus must remain pending until
 * that attempt either reveals the acknowledged provider or becomes terminal.
 */
export function canConsumeNativeFavoriteReturnFocus(state: NativeProviderState): boolean {
  return state.lifecycle !== 'loading';
}

export function canRetryProvider(state: NativeProviderState): boolean {
  return (
    isProviderSession(state) &&
    state.retriesUsed < MAX_PROVIDER_RETRIES_PER_SESSION &&
    (state.lifecycle === 'error' || state.lifecycle === 'local-fallback')
  );
}

export function canUseLocalFallback(state: NativeProviderState): boolean {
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
  state: NativeProviderState,
): boolean {
  return retryFocusPending && isProviderSession(state) && state.lifecycle !== 'loading';
}

/**
 * R29 keeps `loading` as a synthetic local scenario. It can be selected after
 * an explicit local fallback, but it must not survive a provider retry and
 * become the selected scenario once the remote basemap reaches `ready`.
 */
export function normalizeScenarioForProviderRetry(
  state: NativeMapScenarioState,
): NativeMapScenarioState {
  return state.scenario === 'loading' ? { ...state, scenario: 'ready' } : state;
}

export function reduceNativeProviderState(
  state: NativeProviderState,
  event: NativeProviderEvent,
): NativeProviderState {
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
      preservedCanvas: null,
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
      preservedCanvas: captureDisplayedCanvas(state, event.scenario),
    };
  }

  if (event.providerRevision !== state.providerRevision || !isProviderSession(state)) {
    return state;
  }

  if (event.type === 'renderer-ready') {
    // R33: ready is reflected once per renderer revision, so a repeated
    // validated renderer-ready signal for the same attempt changes nothing.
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
      preservedCanvas: captureDisplayedCanvas(state, event.scenario),
    };
  }

  if (!isRemoteBasemapVisible(state)) {
    return state;
  }

  return {
    ...state,
    lifecycle: 'error',
    diagnostic: sanitizeMapBasemapDiagnostic(event.reason, null),
    preservedCanvas: captureDisplayedCanvas(state, event.scenario),
  };
}

export type AttemptBoundScheduler = (callback: () => void, delayMs: number) => () => void;
export type AttemptBoundScenarioReader = () => Exclude<MapRenderScenario, 'retry'>;

/**
 * R32 attempt bound, expressed as a pure decision so the bound can be injected
 * and the terminal transition verified without waiting real time. The bound is
 * armed only while a provider revision is loading and the returned disposer
 * releases it on ready, any terminal transition, retry or unmount. The revision
 * is captured at arm time, so a timeout that fires after the attempt ended is
 * discarded by the reducer as a stale callback.
 */
export function scheduleAttemptBound(
  state: NativeProviderState,
  readScenario: AttemptBoundScenarioReader,
  boundMs: number,
  schedule: AttemptBoundScheduler,
  dispatch: (event: NativeProviderEvent) => void,
): (() => void) | null {
  if (state.lifecycle !== 'loading' || !isProviderSession(state)) {
    return null;
  }

  const boundedRevision = state.providerRevision;

  return schedule(() => {
    dispatch({
      type: 'attempt-timeout',
      providerRevision: boundedRevision,
      scenario: readScenario(),
    });
  }, boundMs);
}

function providerTerminalPresentation(state: NativeProviderState): {
  readonly status: NativeMapPresentationStatus;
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
export function composeNativeMapPresentation(
  state: NativeProviderState,
  scenarioPresentation: NativeMapPresentation,
  providerReadyPresentation: NativeMapPresentation,
  remoteVisible = isRemoteBasemapVisible(state),
): NativeComposedPresentation {
  const canvas = {
    footprints: scenarioPresentation.footprints,
    markers: scenarioPresentation.markers,
  };

  if (state.lifecycle === 'local' || (state.lifecycle === 'loading' && !remoteVisible)) {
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
      // remote basemap with the PinPop overlay missing. R16/AC5 require the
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
  const preserved = state.preservedCanvas;
  // R17/AC6: removing the remote cartography must not also remove the PinPop
  // overlay that was on screen. The capture is scoped to the scenario it was
  // taken under, so a later scenario press falls back to the local scenario
  // overlay exactly as R29 requires for a local-only canvas.
  const terminalCanvas =
    preserved != null &&
    preserved.kind === 'provider-ready' &&
    preserved.scenario === scenarioPresentation.scenario
      ? {
          footprints: providerReadyPresentation.footprints,
          markers: providerReadyPresentation.markers,
        }
      : canvas;

  return {
    owner: 'provider-terminal',
    status: terminal.status,
    title: terminal.title,
    message: null,
    ...terminalCanvas,
  };
}

/**
 * R29 dedupes announcements on the arbitrated presentation, not on the raw
 * scenario. While the provider owns the surface the scenario is not part of
 * what the user hears, so folding it into the key would re-announce a
 * byte-identical sentence on every scenario press. When a scenario owns the
 * presentation the scenario is the identity, which keeps the PP-40 R17
 * `(scenario, status, message)` dedupe shape intact.
 */
export function selectAnnouncementScenarioKey(
  owner: NativeStatusPresentationOwner,
  scenario: MapRenderScenario,
): string {
  return owner === 'local-scenario' || owner === 'provider-safe-scenario' ? scenario : owner;
}

/**
 * Only the exact local-only strings from the R30 table are replaced. Copy that
 * does not become false over a remote basemap — the `geometry-missing` and
 * `anchor-missing` messages — is kept so the PP-40 pinned assertions do not
 * churn.
 */
export function toProviderSafeMessage(message: string): string {
  return message === LOCAL_ONLY_EMPTY_MESSAGE
    ? MAP_BASEMAP_PROVIDER_SAFE_COPY.scenarioEmpty
    : message;
}

export function isSyntheticLoadingDisabled(
  state: NativeProviderState,
  scenario: MapRenderScenario,
  remoteVisible = isRemoteBasemapVisible(state),
): boolean {
  return scenario === 'loading' && remoteVisible;
}

/**
 * Inside a provider session the existing `retry` scenario control is the R18
 * non-stable action, so it must go through the session retry budget instead of
 * bumping the local renderer revision. Otherwise it could start an unbudgeted
 * app-owned Style JSON request and remote object-style mount.
 */
export function shouldRouteRetryToProvider(
  state: NativeProviderState,
  scenario: MapRenderScenario,
  hasLocalRendererError = false,
): boolean {
  // Once the local fallback canvas itself has failed it is the local renderer,
  // not the provider, that needs restarting; otherwise a session with a spent
  // budget would have no reachable way to recover the canvas.
  return scenario === 'retry' && isProviderSession(state) && !hasLocalRendererError;
}

export function isScenarioRetryDisabled(
  state: NativeProviderState,
  scenario: MapRenderScenario,
  hasLocalRendererError = false,
): boolean {
  return (
    shouldRouteRetryToProvider(state, scenario, hasLocalRendererError) && !canRetryProvider(state)
  );
}

/**
 * Per D13 the synthetic `error` control simulates a provider failure once a
 * remote basemap is visible, instead of the local renderer error. Native injects
 * `STYLE_LOAD_FAILED` (R25); the injected failure is never recorded as actual
 * provider failure evidence.
 */
export function shouldInjectSyntheticProviderFailure(
  state: NativeProviderState,
  scenario: MapRenderScenario,
  remoteVisible = isRemoteBasemapVisible(state),
): boolean {
  return scenario === 'error' && remoteVisible;
}

/**
 * While the remote basemap is visible the synthetic `error` control simulates a
 * provider failure, so its description says so rather than claiming a local
 * renderer error. Every other control description is left untouched.
 */
export function toProviderSafeScenarioOptions(
  state: NativeProviderState,
  options: readonly NativeMapScenarioOption[],
  remoteVisible = isRemoteBasemapVisible(state),
): readonly NativeMapScenarioOption[] {
  if (!remoteVisible) {
    return options;
  }

  return options.map((option) =>
    option.description === LOCAL_ONLY_ERROR_CONTROL_DESCRIPTION
      ? { ...option, description: MAP_BASEMAP_PROVIDER_SAFE_COPY.syntheticErrorControl }
      : option,
  );
}

/**
 * R30 chrome replacement. The Native chrome heading `PinPop Map Lab` is the app
 * title and stays; only the subtitle asserts a local-only canvas, so only it is
 * replaced, and only while the remote basemap is visible.
 */
export function selectNativeChromeSubtitle(
  state: NativeProviderState,
  remoteVisible = isRemoteBasemapVisible(state),
): string {
  return remoteVisible
    ? MAP_BASEMAP_PROVIDER_SAFE_COPY.nativeChromeSubtitle
    : NATIVE_LOCAL_CHROME_SUBTITLE;
}
