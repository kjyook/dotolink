import { readFileSync } from 'node:fs';

import {
  MAP_BASEMAP_ACTION_LABEL,
  MAP_BASEMAP_LIFECYCLE_COPY,
  MAP_BASEMAP_PROVIDER_SAFE_COPY,
  MAP_SEMANTIC_STYLE,
  MAPTILER_BASEMAP_DEFINITION,
  type MapBasemapConfigResolution,
} from '@pinpop/shared';
import { renderToStaticMarkup } from 'react-dom/server';
import type { Map as MapLibreMap } from 'maplibre-gl';
import { describe, expect, it } from 'vitest';

import {
  createInitialWebProviderState,
  reduceWebProviderState,
  type WebProviderState,
} from './provider-map-model';
import { attachProviderRenderer, type ProviderRendererMap } from './provider-renderer';
import {
  createUserApprovedProviderStyle,
  SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS,
  SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
} from './provider-test-fixture';
import type { ProviderThemeLayer } from './provider-theme-plan';

import { MapValidationScreen, type MapValidationScreenSeam } from './map-validation-screen';
import { MAPTILER_LOGO_SOURCE } from './provider-attribution';

const { attribution } = MAPTILER_BASEMAP_DEFINITION;
const SYNTHETIC_IMAGE = {} as Awaited<ReturnType<ProviderRendererMap['loadImage']>>['data'];

const PROVIDER_RESOLUTION: MapBasemapConfigResolution = {
  kind: 'provider',
  mode: 'maptiler',
  lifecycle: 'loading',
  definition: MAPTILER_BASEMAP_DEFINITION,
};

/**
 * Test-only seam per R31: a fake valid-provider resolution rendered into the
 * real consumer tree with no network involved. The style URL stays `null`
 * because the seam never mounts a renderer; the transition itself is produced
 * by the renderer double in `driveProviderRenderer` below.
 */
function renderScreen(providerState: WebProviderState): string {
  const seam: MapValidationScreenSeam = {
    resolution: PROVIDER_RESOLUTION,
    styleUrl: null,
    initialProviderState: providerState,
  };

  return renderToStaticMarkup(<MapValidationScreen seam={seam} />);
}

/**
 * The renderer double R31 asks for. It emits MapLibre `load`/`error` into the
 * production `attachProviderRenderer` adapter — the same function the
 * `LocalMapCanvas` effect calls — so the resulting provider state is produced
 * by the real renderer path rather than seeded. `renderToStaticMarkup` runs no
 * effects, so the re-render after each transition is performed here; that is a
 * harness detail, not an unverified production step.
 */
function driveProviderRenderer() {
  const listeners = new Map<string, Array<() => void>>();
  const images = new Set<string>();
  const sources = new Map<string, unknown>();
  const layers = new Map<string, ProviderThemeLayer>();
  let removed = 0;
  let state = createInitialWebProviderState(PROVIDER_RESOLUTION);

  const map = {
    on(type: 'load' | 'error', listener: () => void) {
      listeners.set(type, [...(listeners.get(type) ?? []), listener]);
      return this;
    },
    getStyle() {
      return createUserApprovedProviderStyle();
    },
    isSourceLoaded() {
      return true;
    },
    getSource(sourceId: string) {
      if (sourceId !== SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID) return sources.get(sourceId);
      return {
        type: 'vector',
        vectorLayerIds: [...SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS],
      };
    },
    hasImage(id: string) {
      return images.has(id);
    },
    async loadImage() {
      return { data: SYNTHETIC_IMAGE };
    },
    addImage(id: string) {
      images.add(id);
      return this;
    },
    removeImage(id: string) {
      images.delete(id);
    },
    setLayoutProperty() {
      return this;
    },
    addSource(id: string, source: Parameters<MapLibreMap['addSource']>[1]) {
      sources.set(id, source);
      return this;
    },
    removeSource(id: string) {
      sources.delete(id);
    },
    addLayer(rawLayer: Parameters<MapLibreMap['addLayer']>[0]) {
      const layer = rawLayer as ProviderThemeLayer;
      layers.set(layer.id, layer);
      return this;
    },
    removeLayer(id: string) {
      layers.delete(id);
    },
    getLayer(id: string) {
      return layers.get(id);
    },
    remove() {
      removed += 1;
    },
  };

  const handle = attachProviderRenderer(
    map,
    {
      onStyleLoaded: () => {},
      onProviderReveal: () => {},
      onProviderReady: () => {
        state = reduceWebProviderState(state, {
          type: 'renderer-ready',
          providerRevision: state.providerRevision,
        });
      },
      onProviderFailure: (reason) => {
        state = reduceWebProviderState(state, {
          type: 'renderer-failed',
          providerRevision: state.providerRevision,
          reason,
        });
      },
    },
    () => '5.24.0',
  );

  return {
    emit: async (type: 'load' | 'error') => {
      for (const listener of listeners.get(type) ?? []) {
        listener();
      }
      await Promise.resolve();
      await Promise.resolve();
      await new Promise<void>((resolve) => setImmediate(resolve));
    },
    dispose: () => handle.dispose(),
    removeCount: () => removed,
    markup: () => renderScreen(state),
    state: () => state,
  };
}

const loadingState = createInitialWebProviderState(PROVIDER_RESOLUTION);
const readyState = reduceWebProviderState(loadingState, {
  type: 'renderer-ready',
  providerRevision: 1,
});

describe('Web provider renderer-driven transition (R31 / AC14)', () => {
  it('drives loading -> ready through the production adapter without attribution consumers', async () => {
    const driver = driveProviderRenderer();

    expect(driver.state().lifecycle).toBe('loading');
    const loadingMarkup = driver.markup();

    expect(loadingMarkup).not.toContain('data-testid="map-provider-attribution"');
    expect(loadingMarkup).toContain(MAP_BASEMAP_LIFECYCLE_COPY.loading);

    await driver.emit('load');

    expect(driver.state().lifecycle).toBe('ready');
    const readyMarkup = driver.markup();

    expect(readyMarkup).not.toContain('data-testid="map-provider-attribution"');
    expect(readyMarkup).not.toContain(attribution.provider.text);
    expect(readyMarkup).not.toContain(attribution.data.text);
    expect(readyMarkup).not.toContain(`src="${MAPTILER_LOGO_SOURCE}"`);
    expect(readyMarkup).toContain(MAP_BASEMAP_LIFECYCLE_COPY.ready);
    // The overlay is present over the remote basemap on the normal ready path.
    // The stale-scenario path cannot be reached through this seam because the
    // scenario state is internal, so it is covered by the arbitration tests and
    // the source audit that pins the canvas to the arbitrated presentation.
    expect(readyMarkup).toContain('3 footprints');
  });

  it('drives an initial style failure to the local canvas with attribution hidden', async () => {
    const driver = driveProviderRenderer();

    await driver.emit('error');

    expect(driver.state().lifecycle).toBe('error');
    expect(driver.state().diagnostic?.reason).toBe('STYLE_LOAD_FAILED');

    const markup = driver.markup();

    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).toContain('지도 배경을 불러오지 못해 로컬 지도로 전환했습니다.');
    expect(markup).toContain('서울 POI 건물 로컬 캔버스');
  });

  it('drives a post-load failure to RENDERER_FAILURE and removes the remote map', async () => {
    const driver = driveProviderRenderer();

    await driver.emit('load');
    await driver.emit('error');

    expect(driver.state().diagnostic?.reason).toBe('RENDERER_FAILURE');
    expect(driver.markup()).not.toContain('data-testid="map-provider-attribution"');

    driver.dispose();

    expect(driver.removeCount()).toBe(1);
  });

  it('ignores renderer events emitted after disposal', async () => {
    const driver = driveProviderRenderer();

    driver.dispose();
    await driver.emit('load');

    expect(driver.state().lifecycle).toBe('loading');
    expect(driver.markup()).toContain(MAP_BASEMAP_LIFECYCLE_COPY.loading);
  });
});

describe('Web provider attribution consumer removal (PP-156 R16-R18)', () => {
  it.each([
    ['loading', loadingState],
    ['ready', readyState],
  ] as const)('renders no attribution while the remote basemap is %s', (_label, state) => {
    const markup = renderScreen(state);

    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).not.toContain(attribution.provider.text);
    expect(markup).not.toContain(attribution.data.text);
    expect(markup).not.toContain(`href="${attribution.provider.href}"`);
    expect(markup).not.toContain(`href="${attribution.data.href}"`);
    expect(markup).not.toContain(`href="${attribution.logo.href}"`);
    expect(markup).not.toContain(`src="${MAPTILER_LOGO_SOURCE}"`);
  });

  it.each([
    ['local', createInitialWebProviderState({ kind: 'local', mode: 'local', lifecycle: 'local' })],
    [
      'unconfigured',
      createInitialWebProviderState({
        kind: 'failure',
        mode: 'maptiler',
        lifecycle: 'unconfigured',
        reason: 'UNCONFIGURED',
      }),
    ],
    [
      'error',
      reduceWebProviderState(readyState, {
        type: 'renderer-failed',
        providerRevision: 1,
        reason: 'RENDERER_FAILURE',
      }),
    ],
    ['local-fallback', reduceWebProviderState(readyState, { type: 'use-local' })],
  ] as const)('hides the provider attribution in %s', (_label, state) => {
    const markup = renderScreen(state);

    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).not.toContain(attribution.provider.text);
    expect(markup).not.toContain(attribution.data.text);
    expect(markup).not.toContain(MAPTILER_LOGO_SOURCE);
  });

  it('keeps the graphical logo and both provider/data links out of the full render tree', () => {
    for (const state of [loadingState, readyState]) {
      const markup = renderScreen(state);
      expect(markup).not.toContain('<img');
      expect(markup).not.toContain(attribution.logo.href);
      expect(markup).not.toContain(attribution.provider.href);
      expect(markup).not.toContain(attribution.data.href);
    }
  });
});

describe('Web provider chrome composition', () => {
  it('renders the map frame and footprint legend from the Shared compatibility view', () => {
    const markup = renderScreen(readyState);

    expect(markup).toContain(`style="background:${MAP_SEMANTIC_STYLE.localCanvasBackground}"`);
    expect(markup).toContain(`background:${MAP_SEMANTIC_STYLE.selectedFootprintFill}`);
    expect(markup).toContain(`border-color:${MAP_SEMANTIC_STYLE.selectedFootprintOutline}`);
  });

  it('shows provider-safe chrome copy and the fixed lifecycle copy while remote is visible', () => {
    const markup = renderScreen(readyState);

    expect(markup).toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeHeading);
    expect(markup).toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeCaption);
    expect(markup).toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeDescription);
    expect(markup).toContain(MAP_BASEMAP_LIFECYCLE_COPY.ready);
    expect(markup).not.toContain('서울 POI 건물 로컬 캔버스');
    expect(markup).not.toContain('Local validation only');
  });

  it('keeps the existing local chrome copy when only the local canvas is visible', () => {
    const markup = renderScreen(reduceWebProviderState(readyState, { type: 'use-local' }));

    expect(markup).toContain('서울 POI 건물 로컬 캔버스');
    expect(markup).toContain('Local validation only');
    expect(markup).not.toContain(MAP_BASEMAP_PROVIDER_SAFE_COPY.webChromeHeading);
    expect(markup).toContain(MAP_BASEMAP_LIFECYCLE_COPY['local-fallback']);
  });

  it('renders both provider controls with the shared labels and no local retry label clash', () => {
    const markup = renderScreen(readyState);

    expect(markup).toContain(MAP_BASEMAP_ACTION_LABEL.providerRetry);
    expect(markup).toContain(MAP_BASEMAP_ACTION_LABEL.useLocal);
    expect(markup).not.toContain('렌더러 다시 시작');
  });

  it('disables the provider retry control until a terminal state and after the budget is spent', () => {
    const errored = reduceWebProviderState(readyState, {
      type: 'renderer-failed',
      providerRevision: 1,
      reason: 'RENDERER_FAILURE',
    });
    const retried = reduceWebProviderState(errored, { type: 'provider-retry' });
    const exhausted = reduceWebProviderState(retried, {
      type: 'renderer-failed',
      providerRevision: 2,
      reason: 'STYLE_LOAD_FAILED',
    });

    expect(renderScreen(errored)).toContain('data-pp-button-state="default"');
    expect(renderScreen(exhausted)).toContain('data-pp-button-state="disabled"');
  });

  it('disables the synthetic loading control only while the remote basemap is visible', () => {
    const providerMarkup = renderScreen(readyState);
    const localMarkup = renderScreen(reduceWebProviderState(readyState, { type: 'use-local' }));

    expect(providerMarkup).toMatch(/title="로컬 렌더러 준비 상태를 재현합니다\."[^>]*disabled=""/);
    expect(localMarkup).not.toMatch(/title="로컬 렌더러 준비 상태를 재현합니다\."[^>]*disabled=""/);
  });

  it('describes the synthetic error control as a simulation while remote is visible', () => {
    expect(renderScreen(readyState)).toContain(
      MAP_BASEMAP_PROVIDER_SAFE_COPY.syntheticErrorControl,
    );
    expect(renderScreen(loadingState)).not.toContain('로컬 렌더러 오류와 재시도를 확인합니다.');
  });
});

describe('Web provider seam containment', () => {
  const pageSource = readFileSync(new URL('../../app/page.tsx', import.meta.url), 'utf8');
  const screenSource = readFileSync(
    new URL('./map-validation-screen.tsx', import.meta.url),
    'utf8',
  );

  it('never activates the seam from the production entry point', () => {
    expect(pageSource).toContain('<SavedPlaceMapHome />');
    expect(pageSource).not.toContain('seam');
  });

  it('leaves the seam optional so the shipped screen reads the real environment', () => {
    expect(screenSource).toContain('seam?.resolution ?? readWebBasemapConfig()');
    expect(screenSource).toContain(
      'seam == null ? readWebMapTilerStyleUrl(resolution) : seam.styleUrl',
    );
  });

  it('renders no provider markup and no keyed URL when the seam is absent', () => {
    const markup = renderToStaticMarkup(<MapValidationScreen />);

    expect(markup).not.toContain('data-testid="map-provider-attribution"');
    expect(markup).not.toContain('api.maptiler.com');
    expect(markup).not.toMatch(/key=/);
    expect(markup).toContain('서울 POI 건물 로컬 캔버스');
  });
});
