import {
  MAP_RENDER_SCENARIOS,
  MAP_SEMANTIC_STYLE,
  MISSING_BUILDING_GEOMETRY_MESSAGE,
  PINPOP_PROVISIONAL_MAP_THEME,
} from '@pinpop/shared';
import { describe, expect, it, vi } from 'vitest';
import type { Map as MapLibreMap } from 'maplibre-gl';

import {
  INITIAL_WEB_MAP_SCENARIO_STATE,
  WEB_MAP_LAYER_PAINT,
  WEB_MAP_MARKER_VISUAL_STYLE,
  WEB_MAP_SCENARIO_OPTIONS,
  createWebMapOptions,
  createWebMapMarkerVisualStyle,
  createWebMapPresentation,
  createWebMapRendererErrorPresentation,
  isWebMapScenarioDisabled,
  syncWebMapFootprints,
  transitionWebMapScenario,
} from './local-map-model';

describe('Web local map model', () => {
  it('maps every shared scenario to one Web control', () => {
    expect(WEB_MAP_SCENARIO_OPTIONS.map(({ id }) => id)).toEqual(MAP_RENDER_SCENARIOS);
  });

  it('builds three inline footprint features for the ready state', () => {
    const presentation = createWebMapPresentation('ready');

    expect(presentation.status).toBe('ready');
    expect(presentation.footprints.features).toHaveLength(3);
    expect(presentation.footprints.features.map(({ properties }) => properties.category)).toEqual([
      'cafe',
      'restaurant',
      'exhibition-popup',
    ]);
    expect(presentation.markers).toHaveLength(0);
    expect(JSON.stringify(presentation.footprints)).not.toMatch(/https?:|tiles?|glyphs?|sprite/i);
  });

  it('uses the shared marker fallback when geometry is missing', () => {
    const presentation = createWebMapPresentation('geometry-missing');

    expect(presentation.status).toBe('fallback');
    expect(presentation.footprints.features).toHaveLength(0);
    expect(presentation.markers).toHaveLength(1);
    expect(presentation.markers[0]).not.toHaveProperty('color');
    expect(presentation.markers[0]?.message).toBe(MISSING_BUILDING_GEOMETRY_MESSAGE);
  });

  it('binds every marker UI property to its exact Shared theme role', () => {
    const sentinels = {
      markerSurface: 'surface-sentinel',
      markerContent: 'content-sentinel',
      markerOutline: 'outline-sentinel',
    };

    expect(createWebMapMarkerVisualStyle(sentinels)).toEqual({
      background: sentinels.markerSurface,
      pointerBackground: sentinels.markerSurface,
      content: sentinels.markerContent,
      outline: sentinels.markerOutline,
    });
    expect(WEB_MAP_MARKER_VISUAL_STYLE).toEqual({
      background: PINPOP_PROVISIONAL_MAP_THEME.overlay.markerSurface,
      pointerBackground: PINPOP_PROVISIONAL_MAP_THEME.overlay.markerSurface,
      content: PINPOP_PROVISIONAL_MAP_THEME.overlay.markerContent,
      outline: PINPOP_PROVISIONAL_MAP_THEME.overlay.markerOutline,
    });
  });

  it('returns an empty presentation when the anchor is missing', () => {
    const presentation = createWebMapPresentation('anchor-missing');

    expect(presentation.status).toBe('empty');
    expect(presentation.footprints.features).toHaveLength(0);
    expect(presentation.markers).toHaveLength(0);
    expect(presentation.message).toContain('anchor');
  });

  it.each([
    ['loading', 'loading'],
    ['empty', 'empty'],
    ['error', 'error'],
  ] as const)('creates the %s presentation', (scenario, expectedStatus) => {
    const presentation = createWebMapPresentation(scenario);

    expect(presentation.status).toBe(expectedStatus);
    expect(presentation.footprints.features).toHaveLength(0);
    expect(presentation.markers).toHaveLength(0);
  });

  it('reinitializes the renderer and returns to ready on retry', () => {
    const failed = transitionWebMapScenario(INITIAL_WEB_MAP_SCENARIO_STATE, 'error');
    const retried = transitionWebMapScenario(failed, 'retry');

    expect(retried).toEqual({
      scenario: 'ready',
      rendererRevision: 1,
    });
  });

  it('allows only retry after an actual renderer failure', () => {
    for (const scenario of MAP_RENDER_SCENARIOS) {
      expect(isWebMapScenarioDisabled('WebGL context lost', scenario)).toBe(scenario !== 'retry');
      expect(isWebMapScenarioDisabled(null, scenario)).toBe(false);
    }
  });

  it('shows a normalized and bounded local renderer error detail', () => {
    const presentation = createWebMapRendererErrorPresentation(
      `  WebGL\ncontext lost ${'x'.repeat(300)}  `,
    );

    expect(presentation.status).toBe('error');
    expect(presentation.message).toContain('오류 세부 정보: WebGL context lost');
    expect(presentation.message).toMatch(/…$/);
    expect(presentation.message).not.toContain('\n');
    expect(presentation.message).not.toContain('x'.repeat(241));
  });

  it('uses the safe renderer error copy when no diagnostic detail exists', () => {
    expect(createWebMapRendererErrorPresentation('  \n  ')).toEqual(
      createWebMapPresentation('error'),
    );
  });

  it('locks the renderer to local style, zero bearing and zero pitch', () => {
    const container = {} as HTMLElement;
    const options = createWebMapOptions(container);

    expect(options).toMatchObject({
      container,
      attributionControl: false,
      bearing: 0,
      pitch: 0,
      dragRotate: false,
      pitchWithRotate: false,
      touchPitch: false,
      renderWorldCopies: false,
    });
    expect(JSON.stringify(options.style)).not.toMatch(/https?:|tiles?|glyphs?|sprite/i);
    expect(WEB_MAP_LAYER_PAINT).toEqual({
      fill: {
        'fill-color': MAP_SEMANTIC_STYLE.selectedFootprintFill,
        'fill-opacity': 1,
      },
      outline: {
        'line-color': MAP_SEMANTIC_STYLE.selectedFootprintOutline,
        'line-width': 3,
      },
    });
  });

  it('applies every rapid presentation update once the GeoJSON source exists', () => {
    const setData = vi.fn();
    const map = {
      getSource: () => ({ setData }),
      loaded: () => false,
    } as unknown as Pick<MapLibreMap, 'getSource'>;
    const ready = createWebMapPresentation('ready');
    const empty = createWebMapPresentation('empty');

    expect(syncWebMapFootprints(map, ready)).toBe(true);
    expect(syncWebMapFootprints(map, empty)).toBe(true);
    expect(setData).toHaveBeenNthCalledWith(1, ready.footprints);
    expect(setData).toHaveBeenNthCalledWith(2, empty.footprints);
  });

  it('defers presentation sync until the GeoJSON source is installed', () => {
    const map = {
      getSource: () => undefined,
    } as unknown as Pick<MapLibreMap, 'getSource'>;

    expect(syncWebMapFootprints(map, createWebMapPresentation('ready'))).toBe(false);
  });

  it('stops between source lookup and setData when the current-map runner closes', () => {
    let current = true;
    const setData = vi.fn();
    const map = {
      getSource: () => {
        current = false;
        return { setData };
      },
    } as unknown as Pick<MapLibreMap, 'getSource'>;
    const runMutation = (operation: () => void) => {
      if (!current) return false;
      operation();
      return current;
    };

    expect(
      syncWebMapFootprints(map, createWebMapPresentation('ready'), runMutation),
    ).toBe(false);
    expect(setData).not.toHaveBeenCalled();
  });

  it('reports a stale result when setData closes the current-map runner', () => {
    let current = true;
    const setData = vi.fn(() => {
      current = false;
    });
    const map = {
      getSource: () => ({ setData }),
    } as unknown as Pick<MapLibreMap, 'getSource'>;
    const runMutation = (operation: () => void) => {
      if (!current) return false;
      operation();
      return current;
    };

    expect(
      syncWebMapFootprints(map, createWebMapPresentation('ready'), runMutation),
    ).toBe(false);
    expect(setData).toHaveBeenCalledTimes(1);
  });
});
