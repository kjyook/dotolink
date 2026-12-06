import { describe, expect, it } from 'vitest';
import {
  LOCAL_MAP_STYLE,
  MAP_RENDER_SCENARIOS,
  MISSING_BUILDING_GEOMETRY_MESSAGE,
  MOCK_POI_BUILDING_RENDER_INPUTS,
  PINPOP_PROVISIONAL_MAP_THEME,
  SEOUL_MAP_VIEWPORT,
} from '@pinpop/shared';

import {
  INITIAL_NATIVE_MAP_SCENARIO_STATE,
  NATIVE_MAP_LAYER_PAINT,
  NATIVE_MAP_MARKER_STYLES,
  NATIVE_MAP_SCENARIO_OPTIONS,
  createNativeMapInitialViewState,
  createNativeMapMarkerStyles,
  createNativeMapPresentation,
  createNativeMapRendererErrorPresentation,
  createNativeMapViewProps,
  isNativeMapScenarioDisabled,
  transitionNativeMapScenario,
} from './native-map-model';

describe('native map scenario options', () => {
  it('maps every shared scenario to one Native control', () => {
    expect(NATIVE_MAP_SCENARIO_OPTIONS.map((option) => option.id)).toEqual([
      ...MAP_RENDER_SCENARIOS,
    ]);
  });
});

describe('createNativeMapPresentation', () => {
  it('builds three inline footprint features for the ready state', () => {
    const presentation = createNativeMapPresentation('ready');

    expect(presentation.status).toBe('ready');
    expect(presentation.footprints.features).toHaveLength(3);
    expect(presentation.footprints.features.map((feature) => feature.properties.category)).toEqual([
      'cafe',
      'restaurant',
      'exhibition-popup',
    ]);
    expect(presentation.markers).toHaveLength(0);
  });

  it('uses the shared marker fallback when geometry is missing', () => {
    const presentation = createNativeMapPresentation('geometry-missing');

    expect(presentation.status).toBe('fallback');
    expect(presentation.footprints.features).toHaveLength(0);
    expect(presentation.markers).toHaveLength(1);
    expect(presentation.markers[0]?.message).toBe(MISSING_BUILDING_GEOMETRY_MESSAGE);
    expect(NATIVE_MAP_MARKER_STYLES.badge.backgroundColor).toBe(
      PINPOP_PROVISIONAL_MAP_THEME.overlay.markerSurface,
    );
  });

  it('returns an empty presentation when the anchor is missing', () => {
    const presentation = createNativeMapPresentation('anchor-missing');

    expect(presentation.status).toBe('empty');
    expect(presentation.footprints.features).toHaveLength(0);
    expect(presentation.markers).toHaveLength(0);
  });
});

describe('createNativeMapRendererErrorPresentation', () => {
  it('appends a bounded renderer error detail to the error presentation', () => {
    const presentation = createNativeMapRendererErrorPresentation(`  detail\n${'x'.repeat(500)}  `);

    expect(presentation.status).toBe('error');
    expect(presentation.message).toContain('오류 세부 정보: detail');
    expect(presentation.message.endsWith('…')).toBe(true);
    expect(presentation.message.length).toBeLessThan(400);
  });

  it('falls back to the plain error presentation for blank renderer errors', () => {
    expect(createNativeMapRendererErrorPresentation('   ')).toEqual(
      createNativeMapPresentation('error'),
    );
  });
});

describe('renderer error scenario gating', () => {
  it('keeps only retry enabled while a real renderer error exists', () => {
    for (const scenario of MAP_RENDER_SCENARIOS) {
      expect(isNativeMapScenarioDisabled('boom', scenario)).toBe(scenario !== 'retry');
    }
  });

  it('keeps every scenario enabled without a renderer error', () => {
    for (const scenario of MAP_RENDER_SCENARIOS) {
      expect(isNativeMapScenarioDisabled(null, scenario)).toBe(false);
    }
  });
});

describe('transitionNativeMapScenario', () => {
  it('reinitializes the renderer and returns to ready on retry', () => {
    const errored = transitionNativeMapScenario(INITIAL_NATIVE_MAP_SCENARIO_STATE, 'error');
    const retried = transitionNativeMapScenario(errored, 'retry');

    expect(errored.scenario).toBe('error');
    expect(errored.rendererRevision).toBe(0);
    expect(retried.scenario).toBe('ready');
    expect(retried.rendererRevision).toBe(1);
  });
});

describe('native renderer contract locks', () => {
  it('binds marker background/pointer, content and outline to distinct Shared roles', () => {
    const styles = createNativeMapMarkerStyles({
      markerSurface: 'surface-sentinel',
      markerContent: 'content-sentinel',
      markerOutline: 'outline-sentinel',
    });

    expect(styles.badge).toEqual({
      backgroundColor: 'surface-sentinel',
      borderColor: 'outline-sentinel',
    });
    expect(styles.content).toEqual({ color: 'content-sentinel' });
    expect(styles.pointer).toEqual({ backgroundColor: 'surface-sentinel' });
  });

  it('locks the renderer to local style, zero bearing and zero pitch', () => {
    const viewProps = createNativeMapViewProps();
    const initialViewState = createNativeMapInitialViewState();

    expect(viewProps.mapStyle).toBe(LOCAL_MAP_STYLE);
    expect(viewProps.dragPan).toBe(true);
    expect(viewProps.touchZoom).toBe(true);
    expect(viewProps.touchRotate).toBe(false);
    expect(viewProps.touchPitch).toBe(false);
    expect(viewProps.attribution).toBe(false);
    expect(viewProps.logo).toBe(false);
    expect(viewProps.compass).toBe(false);

    expect(initialViewState).toEqual({
      center: SEOUL_MAP_VIEWPORT.center,
      zoom: SEOUL_MAP_VIEWPORT.zoom,
      bearing: 0,
      pitch: 0,
    });
  });

  it('passes the guard-approved object reference through without serialization or cloning', () => {
    const remoteStyle = {
      version: 8,
      sources: {},
      layers: [{ id: 'synthetic-background', type: 'background' }],
    } as const;

    expect(createNativeMapViewProps(remoteStyle).mapStyle).toBe(remoteStyle);
  });

  it('keeps the local contract free of external resource references', () => {
    const serialized = JSON.stringify({
      style: createNativeMapViewProps().mapStyle,
      paint: NATIVE_MAP_LAYER_PAINT,
      ready: createNativeMapPresentation('ready'),
    });

    expect(serialized).not.toMatch(/https?:|tiles?|glyphs|sprite/);
  });
});
