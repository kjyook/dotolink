import { describe, expect, it, vi } from 'vitest';

/**
 * Test-only substitutions so the real consumer tree can be rendered in the
 * repository's existing Node test environment (R31). `react-native-web` is the
 * app's own dependency and provides the same primitives; the MapLibre module is
 * the renderer double R31 asks for; the Safe Area module is replaced by fixed
 * insets so the Safe Area placement is deterministic. No new runner, jsdom or
 * rendering library is introduced.
 */
vi.mock('react-native', async () => await import('react-native-web'));

/** Injected Safe Area insets, including a horizontal inset for landscape. */
const SAFE_AREA_INSETS = { top: 47, bottom: 34, left: 44, right: 21 } as const;

vi.mock('react-native-safe-area-context', async () => {
  const React = await import('react');

  return {
    SafeAreaProvider: ({ children }: { readonly children?: React.ReactNode }) =>
      React.createElement(React.Fragment, null, children),
    useSafeAreaInsets: () => ({ top: 47, bottom: 34, left: 44, right: 21 }),
  };
});

/**
 * The fake provider inputs live only in this Vitest module. Production imports
 * the ordinary environment and state factory, while the test runner replaces
 * those module boundaries before importing the real screen.
 */
const nativeMapTestRuntime = vi.hoisted(() => ({
  resolution: {
    kind: 'local',
    mode: 'local',
    lifecycle: 'local',
  } as unknown,
  style: null as unknown,
  initialProviderState: null as unknown,
}));

vi.mock('./basemap-env', () => ({
  readNativeBasemapConfig: () => nativeMapTestRuntime.resolution,
  readNativeMapTilerApiKey: () => 'seam-only',
}));

vi.mock('./native-provider-style', () => ({
  useNativeProviderStyle: ({ providerRevision }: { readonly providerRevision: number }) => ({
    resource:
      nativeMapTestRuntime.style == null
        ? null
        : {
            providerRevision,
            style: nativeMapTestRuntime.style,
          },
    terminateAttempt: () => {},
    completeAttempt: () => {},
  }),
}));

vi.mock('./provider-map-model', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./provider-map-model')>();

  return {
    ...actual,
    createInitialNativeProviderState: (
      resolution: Parameters<typeof actual.createInitialNativeProviderState>[0],
    ) =>
      (nativeMapTestRuntime.initialProviderState as ReturnType<
        typeof actual.createInitialNativeProviderState
      > | null) ?? actual.createInitialNativeProviderState(resolution),
  };
});

interface RendererDoubleProps {
  readonly mapStyle?: unknown;
  readonly onDidFinishLoadingMap?: () => void;
  readonly onDidFinishRenderingMapFully?: () => void;
  readonly onDidFailLoadingMap?: () => void;
  readonly onDidFinishLoadingStyle?: () => void;
  readonly children?: unknown;
}

const rendererProps = vi.hoisted(() => [] as Record<string, unknown>[]);
const savedPlaceLayerProps = vi.hoisted(
  () =>
    [] as {
      readonly onFailure: () => void;
      readonly showText: boolean;
    }[],
);

vi.mock('./saved-place-map-layers', () => ({
  SAVED_PLACE_MAP_PIN_MIN_ZOOM: 15,
  SAVED_PLACE_MAP_LABEL_MIN_ZOOM: 17,
  SavedPlaceMapLayers: (props: (typeof savedPlaceLayerProps)[number]) => {
    savedPlaceLayerProps.push(props);
    return null;
  },
}));

vi.mock('@maplibre/maplibre-react-native', async () => {
  const React = await import('react');
  const passthrough = (name: string) =>
    function MapLibreDouble(props: { readonly children?: React.ReactNode }) {
      return React.createElement('div', { 'data-mlrn': name }, props.children);
    };

  return {
    Camera: passthrough('camera'),
    GeoJSONSource: passthrough('source'),
    Layer: passthrough('layer'),
    Marker: passthrough('marker'),
    Map: function MapDouble(props: Record<string, unknown>) {
      rendererProps.push(props);
      return React.createElement('div', { 'data-mlrn': 'map' }, props.children as React.ReactNode);
    },
  };
});

import {
  MAPTILER_BASEMAP_DEFINITION,
  MAP_BASEMAP_ACTION_LABEL,
  MAP_BASEMAP_LIFECYCLE_COPY,
  MAP_BASEMAP_PROVIDER_SAFE_COPY,
} from '@pinpop/shared';
import { renderToStaticMarkup } from 'react-dom/server';

import { MapValidationScreen } from './map-validation-screen';
import { LocalMapCanvas } from './local-map-canvas';
import { createNativeMapPresentation } from './native-map-model';
import {
  NATIVE_LOCAL_CHROME_SUBTITLE,
  createInitialNativeProviderState,
  reduceNativeProviderState,
  type NativeProviderState,
} from './provider-map-model';
import { createNativeProviderRenderer } from './provider-renderer';
import appSource from '../../../App.tsx?raw';
import canvasSource from './local-map-canvas.tsx?raw';
import attributionSource from './provider-attribution.tsx?raw';
import screenSource from './map-validation-screen.tsx?raw';
import {
  ATTRIBUTION_BOUNDS_STYLE,
  ATTRIBUTION_EDGE_OFFSET,
  ATTRIBUTION_LINK_STYLE,
  ATTRIBUTION_LOGO_STYLE,
  MAPTILER_LOGO_ASSET,
  MAP_PROVIDER_ATTRIBUTION_TEST_ID,
  MAP_PROVIDER_LOGO_TEST_ID,
  openFixedAttributionUrl,
} from './provider-attribution';

function lastRendererProps(): RendererDoubleProps {
  return (rendererProps.at(-1) ?? {}) as RendererDoubleProps;
}

function renderSavedPlaceCanvas(remoteStyle: unknown) {
  savedPlaceLayerProps.length = 0;
  const onProviderFailure = vi.fn();
  const onRendererError = vi.fn();

  renderToStaticMarkup(
    <LocalMapCanvas
      product
      presentation={createNativeMapPresentation('ready')}
      rendererRevision={7}
      onReady={() => undefined}
      onRendererError={onRendererError}
      remoteStyle={remoteStyle as never}
      onProviderFailure={onProviderFailure}
    />,
  );

  return {
    layer: savedPlaceLayerProps.at(-1)!,
    onProviderFailure,
    onRendererError,
  };
}

const { attribution } = MAPTILER_BASEMAP_DEFINITION;

const PROVIDER_RESOLUTION = {
  kind: 'provider',
  mode: 'maptiler',
  lifecycle: 'loading',
  definition: MAPTILER_BASEMAP_DEFINITION,
} as const;

const SEAM_STYLE = {
  version: 8,
  sources: {},
  layers: [
    {
      id: 'synthetic-background',
      type: 'background',
      paint: { 'background-color': '#FFF4D6' },
    },
  ],
} as const;

/**
 * Vitest-only module replacements inject a fake valid-provider resolution into
 * the real screen. No injectable prop or fake provider path ships with it.
 */
function renderScreen(
  providerState: NativeProviderState,
  remoteStyle: unknown = providerState.lifecycle === 'loading' ||
  providerState.lifecycle === 'ready'
    ? SEAM_STYLE
    : null,
): string {
  rendererProps.length = 0;
  nativeMapTestRuntime.resolution = PROVIDER_RESOLUTION;
  nativeMapTestRuntime.style = remoteStyle;
  nativeMapTestRuntime.initialProviderState = providerState;

  try {
    return renderToStaticMarkup(<MapValidationScreen />);
  } finally {
    nativeMapTestRuntime.resolution = {
      kind: 'local',
      mode: 'local',
      lifecycle: 'local',
    };
    nativeMapTestRuntime.style = null;
    nativeMapTestRuntime.initialProviderState = null;
  }
}

/**
 * The renderer double drives the production `createNativeProviderRenderer`
 * binding — the same factory `LocalMapCanvas` mounts — and the production
 * reducer, so the transitions are produced rather than seeded.
 *
 * What this does NOT cover: `LocalMapCanvas`'s `providerMode` branch and the
 * screen's `handleProviderReady`/`handleProviderFailure` → reducer wiring are
 * bypassed, because `renderToStaticMarkup` runs no effects and no state
 * updates. That wiring is pinned structurally below instead, and the
 * end-to-end component transition stays a recorded gap rather than a claim.
 */
function driveProviderRenderer() {
  let state = createInitialNativeProviderState(PROVIDER_RESOLUTION);

  const binding = createNativeProviderRenderer({
    onProviderReady: () => {
      state = reduceNativeProviderState(state, {
        type: 'renderer-ready',
        providerRevision: state.providerRevision,
      });
    },
    onProviderFailure: (reason) => {
      state = reduceNativeProviderState(state, {
        type: 'renderer-failed',
        providerRevision: state.providerRevision,
        reason,
        scenario: 'ready',
      });
    },
  });

  return {
    finishLoading: () => binding.onProviderRendererReady(),
    failLoading: () => binding.onDidFailLoadingMap(),
    dispose: () => binding.dispose(),
    markup: () => renderScreen(state),
    state: () => state,
  };
}

const loadingState = createInitialNativeProviderState(PROVIDER_RESOLUTION);
const readyState = reduceNativeProviderState(loadingState, {
  type: 'renderer-ready',
  providerRevision: 1,
});

/** Anchors an assertion to the attribution block rather than the whole page. */
function attributionBlock(markup: string): string {
  const start = markup.indexOf('data-testid="map-provider-attribution"');

  if (start < 0) {
    return '';
  }

  return markup.slice(markup.lastIndexOf('<', start), start + 1600);
}

describe('Native provider renderer-driven transition (R31 / AC14)', () => {
  it('drives loading -> ready while keeping provider attribution absent', () => {
    const driver = driveProviderRenderer();

    expect(driver.state().lifecycle).toBe('loading');
    expect(driver.markup()).not.toContain('data-testid="map-provider-attribution"');
    expect(driver.markup()).toContain(MAP_BASEMAP_LIFECYCLE_COPY.loading);

    driver.finishLoading();

    expect(driver.state().lifecycle).toBe('ready');

    const readyMarkup = driver.markup();

    expect(readyMarkup).not.toContain('data-testid="map-provider-attribution"');
    expect(readyMarkup).not.toContain(attribution.provider.text);
    expect(readyMarkup).not.toContain(attribution.data.text);
    expect(readyMarkup).toContain(MAP_BASEMAP_LIFECYCLE_COPY.ready);
    expect(readyMarkup).toContain('Footprint 3개');
  });

  it('drives an initial load failure to STYLE_LOAD_FAILED with attribution removed', () => {
    const driver = driveProviderRenderer();

    driver.failLoading();

    expect(driver.state().diagnostic?.reason).toBe('STYLE_LOAD_FAILED');

    const markup = driver.markup();

    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).toContain('지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.');
    expect(markup).toContain(NATIVE_LOCAL_CHROME_SUBTITLE);
  });

  it('ignores renderer events emitted after disposal', () => {
    const driver = driveProviderRenderer();

    driver.dispose();
    driver.finishLoading();

    expect(driver.state().lifecycle).toBe('loading');
  });

  it('hands the guard-approved object to the renderer only while the remote is visible', () => {
    renderScreen(readyState);
    expect(lastRendererProps().mapStyle).toBe(SEAM_STYLE);

    renderScreen(reduceNativeProviderState(readyState, { type: 'use-local', scenario: 'ready' }));
    expect(lastRendererProps().mapStyle).not.toBe(SEAM_STYLE);
    expect(String(lastRendererProps().mapStyle ?? '')).not.toContain('key=');
  });

  it('keeps the local canvas/copy and hides provider attribution during app-owned prefetch', () => {
    const markup = renderScreen(loadingState, null);

    expect(lastRendererProps().mapStyle).not.toBe(SEAM_STYLE);
    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).not.toContain(MAP_BASEMAP_LIFECYCLE_COPY.loading);
    expect(markup).not.toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.nativeChromeSubtitle);
    expect(markup).toContain('로컬 지도 준비 완료');
    expect(isControlDisabled(markup, MAP_BASEMAP_ACTION_LABEL.useLocal)).toBe(false);
  });

  it('remounts the canvas so a terminal transition removes the remote renderer (R17)', () => {
    // Keying only on the provider revision would leave the same MLRN view alive
    // and merely swap `mapStyle`, which is not the "newly mounted repository
    // local style" the composition table requires.
    expect(screenSource).toContain(
      'const canvasKey = `provider-revision-${providerState.providerRevision}-${',
    );
    expect(screenSource).toContain("providerVisible ? 'remote' : 'local'");
    expect(screenSource).toContain('key={canvasKey}');
  });

  it('opens the iOS announcement gate on provider ready (R20 / AC9)', () => {
    // The local canvas never reports ready while the remote owns it, so the
    // PP-40 gate is fed the provider lifecycle instead of staying shut.
    expect(screenSource).toContain(
      'const announcementRendererStatus: NativeRendererStatus = providerVisible',
    );
    expect(screenSource).toContain('rendererStatus: announcementRendererStatus,');
  });

  it('routes the renderer callbacks through the production binding in provider mode', () => {
    // The effect-driven path cannot run in this harness, so the wiring is
    // pinned at the source level: the canvas must hand the binding's own
    // methods to the renderer and must not report provider events through the
    // local renderer callbacks.
    expect(canvasSource).toContain('createNativeProviderRenderer({');
    expect(canvasSource).toContain('providerBinding.onProviderRendererReady();');
    expect(canvasSource).toContain('providerBinding.onDidFailLoadingMap();');
    expect(canvasSource).toContain('classifyNativeV3MissingImage(');
    expect(canvasSource).toContain('mountedV3RegistrationId,');
    expect(canvasSource).not.toContain("if (current?.kind === 'passed')");
    expect(canvasSource).toContain('useEffect(() => providerBinding.dispose, [providerBinding]);');
    expect(screenSource).toContain('onProviderReady={handleProviderReady}');
    expect(screenSource).toContain('onProviderFailure={handleProviderFailure}');
  });

  it('waits for the full-render event and never uses the style-load event as ready (R33)', () => {
    renderScreen(loadingState);

    const props = lastRendererProps();

    expect(typeof props?.onDidFinishLoadingMap).toBe('function');
    expect(typeof props?.onDidFinishRenderingMapFully).toBe('function');
    expect(typeof props?.onDidFailLoadingMap).toBe('function');
    expect(props?.onDidFinishLoadingStyle).toBeUndefined();
  });
});

describe('Native saved-place overlay recovery (R21 / AC5)', () => {
  it('routes a remote image-registration failure to provider recovery exactly once', () => {
    const subject = renderSavedPlaceCanvas(SEAM_STYLE);

    subject.layer.onFailure();
    subject.layer.onFailure();

    expect(subject.onProviderFailure).toHaveBeenCalledExactlyOnceWith('STYLE_LOAD_FAILED');
    expect(subject.onRendererError).not.toHaveBeenCalled();
  });

  it('keeps local image-registration failures on the renderer recovery path', () => {
    const subject = renderSavedPlaceCanvas(null);

    subject.layer.onFailure();

    expect(subject.onRendererError).toHaveBeenCalledExactlyOnceWith(
      '저장 장소 표시를 준비하지 못했습니다.',
    );
    expect(subject.onProviderFailure).not.toHaveBeenCalled();
  });
});

describe('Native provider attribution removal (R21)', () => {
  it.each([
    ['loading', loadingState],
    ['ready', readyState],
  ] as const)('keeps graphical logo and provider/OSM links out of %s trees', (_label, state) => {
    const markup = renderScreen(state);
    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).not.toContain('data-testid="map-provider-logo"');
    expect(markup).not.toContain(attribution.provider.text);
    expect(markup).not.toContain(attribution.data.text);
    expect(screenSource).not.toContain('<MapProviderAttribution');
  });

  it('preserves the tracked official logo asset and provider overlay recovery', () => {
    expect(String(MAPTILER_LOGO_ASSET)).toContain('maptiler-logo.png');
    expect(ATTRIBUTION_LOGO_STYLE.width / ATTRIBUTION_LOGO_STYLE.height).toBeCloseTo(
      attribution.logo.pixelWidth / attribution.logo.pixelHeight,
      2,
    );
    expect(screenSource).toContain('<View pointerEvents="box-none" style={styles.overlay}>');
  });

  it.each([
    [
      'local',
      createInitialNativeProviderState({ kind: 'local', mode: 'local', lifecycle: 'local' }),
    ],
    [
      'unconfigured',
      createInitialNativeProviderState({
        kind: 'failure',
        mode: 'maptiler',
        lifecycle: 'unconfigured',
        reason: 'UNSAFE_RUNTIME',
      }),
    ],
    [
      'error',
      reduceNativeProviderState(readyState, {
        type: 'renderer-failed',
        providerRevision: 1,
        reason: 'STYLE_LOAD_FAILED',
        scenario: 'ready',
      }),
    ],
    [
      'local-fallback',
      reduceNativeProviderState(readyState, { type: 'use-local', scenario: 'ready' }),
    ],
  ] as const)('hides the provider attribution in %s', (_label, state) => {
    const markup = renderScreen(state);

    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).not.toContain(attribution.provider.text);
    expect(markup).not.toContain(attribution.data.text);
    expect(markup).not.toContain('maptiler-logo.png');
  });

  it('opens exactly the fixed provider URL through the injected opener', () => {
    const openUrl = vi.fn();

    for (const url of [attribution.logo.href, attribution.provider.href, attribution.data.href]) {
      openFixedAttributionUrl(url, openUrl);
    }

    expect(openUrl.mock.calls).toEqual([
      ['https://www.maptiler.com/'],
      ['https://www.maptiler.com/copyright/'],
      ['https://www.openstreetmap.org/copyright'],
    ]);
  });
});

describe('Native provider chrome composition (R19 / R30 / AC13)', () => {
  it('replaces only the subtitle while the remote basemap is visible', () => {
    const markup = renderScreen(readyState);

    expect(markup).toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.nativeChromeSubtitle);
    expect(markup).not.toContain(NATIVE_LOCAL_CHROME_SUBTITLE);
    // The app title and the untouched scenario labels stay exactly as they are.
    expect(markup).toContain('PinPop Map Lab');
    expect(markup).toContain('건물 영역 없음');
  });

  it('keeps the existing local subtitle once only the local canvas is visible', () => {
    const markup = renderScreen(
      reduceNativeProviderState(readyState, { type: 'use-local', scenario: 'ready' }),
    );

    expect(markup).toContain(NATIVE_LOCAL_CHROME_SUBTITLE);
    expect(markup).not.toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.nativeChromeSubtitle);
    expect(markup).toContain(MAP_BASEMAP_LIFECYCLE_COPY['local-fallback']);
  });

  it('renders both provider controls with the shared labels and no local retry clash', () => {
    const markup = renderScreen(readyState);

    expect(markup).toContain(MAP_BASEMAP_ACTION_LABEL.providerRetry);
    expect(markup).toContain(MAP_BASEMAP_ACTION_LABEL.useLocal);
    expect(markup).not.toContain('렌더러 다시 시작');
  });

  it('disables the provider retry control until terminal and after the budget is spent', () => {
    const failedState = reduceNativeProviderState(readyState, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'ready',
    });
    const retried = reduceNativeProviderState(failedState, { type: 'provider-retry' });
    const exhausted = reduceNativeProviderState(retried, {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'ready',
    });

    expect(
      isControlDisabled(renderScreen(readyState), MAP_BASEMAP_ACTION_LABEL.providerRetry),
    ).toBe(true);
    expect(
      isControlDisabled(renderScreen(failedState), MAP_BASEMAP_ACTION_LABEL.providerRetry),
    ).toBe(false);
    expect(isControlDisabled(renderScreen(exhausted), MAP_BASEMAP_ACTION_LABEL.providerRetry)).toBe(
      true,
    );
  });

  it('shows the retry-exhausted fallback copy once the budget is spent', () => {
    const failedState = reduceNativeProviderState(readyState, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'STYLE_LOAD_FAILED',
      scenario: 'ready',
    });
    const retried = reduceNativeProviderState(failedState, { type: 'provider-retry' });
    const readyAgain = reduceNativeProviderState(retried, {
      type: 'renderer-ready',
      providerRevision: 2,
    });

    expect(
      renderScreen(reduceNativeProviderState(readyAgain, { type: 'use-local', scenario: 'ready' })),
    ).toContain(MAP_BASEMAP_LIFECYCLE_COPY['local-fallback-retry-exhausted']);
    expect(
      renderScreen(reduceNativeProviderState(readyState, { type: 'use-local', scenario: 'ready' })),
    ).toContain(MAP_BASEMAP_LIFECYCLE_COPY['local-fallback']);
  });

  it('disables the synthetic loading control only while the remote basemap is visible', () => {
    expect(isControlDisabled(renderScreen(readyState), '로딩')).toBe(true);
    expect(isControlDisabled(renderScreen(loadingState), '로딩')).toBe(true);
    expect(
      isControlDisabled(
        renderScreen(
          reduceNativeProviderState(readyState, { type: 'use-local', scenario: 'ready' }),
        ),
        '로딩',
      ),
    ).toBe(false);
    // Every other scenario control stays available over the remote basemap.
    expect(isControlDisabled(renderScreen(readyState), '빈 상태')).toBe(false);
  });

  it('keeps one attempt bound while scenario controls change and reads the latest scenario', () => {
    expect(screenSource).toContain('const scenarioRef = useRef(scenarioState.scenario);');
    expect(screenSource).toContain('scenarioRef.current = scenarioState.scenario;');
    expect(screenSource).toMatch(
      /const handleProviderAttemptTimeout = useCallback\([\s\S]+?type: 'attempt-timeout',[\s\S]+?providerRevision,[\s\S]+?scenario: scenarioRef\.current,/,
    );
    expect(screenSource).toContain('onAttemptTimeout: handleProviderAttemptTimeout');
    expect(screenSource).not.toContain('setTimeout(');
  });

  it('normalizes a stale loading scenario before dispatching provider retry', () => {
    expect(screenSource).toMatch(
      /setScenarioState\(normalizeScenarioForProviderRetry\);\s*dispatchProvider\(\{ type: 'provider-retry' \}\);/,
    );
  });

  it('never renders provider copy when only the local canvas is visible', () => {
    const markup = renderScreen(
      createInitialNativeProviderState({
        kind: 'failure',
        mode: 'maptiler',
        lifecycle: 'unconfigured',
        reason: 'UNSAFE_RUNTIME',
      }),
    );

    expect(markup).toContain(
      'Native 실제 지도는 승인된 비디버그 Preview에서만 확인할 수 있습니다.',
    );
    expect(markup).not.toContain(MAP_BASEMAP_LIFECYCLE_COPY.loading);
    expect(markup).not.toContain(MAP_BASEMAP_LIFECYCLE_COPY.ready);
    expect(markup).not.toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.nativeChromeSubtitle);
  });
});

describe('Native provider test-harness containment (R31 / AC14)', () => {
  it('keeps the production entry point and screen free of an injectable seam', () => {
    expect(appSource).toContain('<MapValidationScreen />');
    expect(appSource).not.toContain('seam');
    expect(screenSource).not.toContain('seam');
    expect(screenSource).toMatch(/export function MapValidationScreen\(\{\s*renderDetail,\s*onExpandedChange,/);
  });

  it('keeps production reads on the ordinary environment and provider-state boundaries', () => {
    expect(screenSource).toContain(
      'const resolution = useMemo(() => readNativeBasemapConfig(), []);',
    );
    expect(screenSource).toContain('useNativeProviderStyle({');
    expect(screenSource).toContain('providerRevision: providerState.providerRevision,');
    expect(screenSource).toMatch(/\(\) =>\s*createInitialNativeProviderState\(resolution\)/);
  });

  it('renders no provider markup and no keyed URL after the test replacements reset', () => {
    rendererProps.length = 0;

    const markup = renderToStaticMarkup(<MapValidationScreen />);

    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).not.toContain('api.maptiler.com');
    expect(markup).not.toMatch(/key=/);
    expect(markup).toContain(NATIVE_LOCAL_CHROME_SUBTITLE);
    expect(String(lastRendererProps().mapStyle ?? '')).not.toContain('api.maptiler.com');
  });
});

/**
 * Reads the merged `disabled` accessibility state PP-40's `Button` sets on the
 * nearest enclosing pressable for the given visible label.
 */
function isControlDisabled(markup: string, label: string): boolean {
  const labelIndex = markup.indexOf(`>${label}<`);

  expect(labelIndex).toBeGreaterThan(-1);

  const before = markup.slice(0, labelIndex);
  const roleIndex = before.lastIndexOf('role="button"');

  expect(roleIndex).toBeGreaterThan(-1);

  const openingTag = before.slice(before.lastIndexOf('<', roleIndex), before.length);

  return openingTag.includes('aria-disabled="true"');
}
