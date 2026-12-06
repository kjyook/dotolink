import { createRequire } from 'node:module';
import { dirname } from 'node:path';

import { MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE } from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  createMappedRuntimeThemeFixture,
  createUserApprovedProviderStyle,
  SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
} from './provider-test-fixture';
import { createProviderThemeLayerPlan } from './provider-theme-plan';

const requireFromTest = createRequire(import.meta.url);

interface StyleSpecValidationError {
  readonly message: string;
}

function validateWithMapLibreStyleSpec(style: unknown): readonly StyleSpecValidationError[] {
  const maplibrePackagePath = requireFromTest.resolve('maplibre-gl/package.json');
  const styleSpecPath = requireFromTest.resolve('@maplibre/maplibre-gl-style-spec', {
    paths: [dirname(maplibrePackagePath)],
  });
  const styleSpec = requireFromTest(styleSpecPath) as {
    readonly validateStyleMin: (candidate: unknown) => readonly StyleSpecValidationError[];
  };

  return styleSpec.validateStyleMin(style);
}

const SELECTED_LABEL_SOURCE_LAYERS = [
  'poi_food',
  'poi_shopping',
  'poi_public',
  'poi_healthcare',
  'poi_education',
  'state_label',
  'city_label',
  'town_label',
  'place_label',
  'road_label',
  'pathway_label',
  'pedestrian_label',
  'bridge_label',
  'water_label',
  'water_centroid',
];

function mappedTheme() {
  return createMappedRuntimeThemeFixture();
}

function layer(plan: ReturnType<typeof createProviderThemeLayerPlan>, id: string) {
  const result = plan.layers.find((candidate) => candidate.id === id);
  if (result === undefined) throw new Error(`Missing layer: ${id}`);
  return result;
}

describe('approved provider theme layer plan', () => {
  it('adds only the six selected label groups with valid text styles below stations', () => {
    const mapped = mappedTheme();
    const plan = createProviderThemeLayerPlan(mapped, {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
      labelSourceLayers: [
        ...SELECTED_LABEL_SOURCE_LAYERS,
        'poi_station',
        'poi_tourism',
        'poi_sport',
      ],
    });
    const labels = plan.layers.filter((candidate) =>
      candidate.id.startsWith('pinpop-place-label-'),
    );
    expect(labels.map((candidate) => candidate['source-layer']).sort()).toEqual(
      [...SELECTED_LABEL_SOURCE_LAYERS].sort(),
    );
    for (const label of labels) {
      expect(label.source).toBe(SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID);
      expect(label.layout?.['icon-image']).toBeUndefined();
      expect(label.layout?.['text-allow-overlap']).toBe(false);
      expect(label.layout?.['text-ignore-placement']).toBe(false);
    }
    expect(layer(plan, 'pinpop-place-label-poi_food').minzoom).toBe(15);
    expect(layer(plan, 'pinpop-place-label-poi_shopping').minzoom).toBe(15);
    expect(layer(plan, 'pinpop-place-label-poi_healthcare').minzoom).toBe(14);
    const ids = plan.layers.map((candidate) => candidate.id);
    expect(ids.indexOf('pinpop-theme-railway-track') + 1).toBe(
      ids.indexOf('pinpop-theme-subway-shadow'),
    );
    expect(ids.indexOf(labels[0]!.id)).toBeGreaterThan(ids.indexOf('pinpop-theme-subway-track'));
    expect(ids.at(-1)).toBe('pinpop-theme-subway-station');
    expect(
      plan.applicationGroups
        .at(-1)
        ?.applications.every(({ beforeId }) => beforeId === 'pinpop-theme-subway-station'),
    ).toBe(true);
    const { id, ...source } = mapped.urbanRailwayPresentation.source;
    const provider = createUserApprovedProviderStyle();
    expect(
      validateWithMapLibreStyleSpec({
        ...provider,
        sources: { ...(provider.sources as object), [id]: source },
        layers: plan.layers,
      }),
    ).toEqual([]);
  });

  it('omits unavailable categories without losing the base theme', () => {
    const plan = createProviderThemeLayerPlan(mappedTheme(), {
      roadPatternsReady: false,
      subwayTrackPatternReady: false,
      labelSourceLayers: ['poi_food', 'poi_food', 'poi_tourism'],
    });
    expect(
      plan.layers
        .filter((candidate) => candidate.id.startsWith('pinpop-place-label-'))
        .map((candidate) => candidate['source-layer']),
    ).toEqual(['poi_food']);
    expect(plan.layers.at(-1)?.id).toBe('pinpop-theme-subway-station');
  });

  it('uses Korean names first, skips empty translations and hides unnamed places', () => {
    const maplibrePackagePath = requireFromTest.resolve('maplibre-gl/package.json');
    const styleSpec = requireFromTest(
      requireFromTest.resolve('@maplibre/maplibre-gl-style-spec', {
        paths: [dirname(maplibrePackagePath)],
      }),
    ) as {
      createExpression: (expression: unknown) => {
        result: string;
        value: { evaluate: (globals: object, feature: object) => unknown };
      };
    };
    const plan = createProviderThemeLayerPlan(mappedTheme(), {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
      labelSourceLayers: ['poi_food'],
    });
    const label = layer(plan, 'pinpop-place-label-poi_food');
    const text = styleSpec.createExpression(label.layout?.['text-field']);
    const filter = styleSpec.createExpression(label.filter);
    expect(text.result).toBe('success');
    expect(filter.result).toBe('success');
    const evaluate = (properties: object) => text.value.evaluate({}, { type: 1, properties });
    expect(evaluate({ 'name:ko': '도토리 카페', name: 'Acorn Cafe' })).toBe('도토리 카페');
    expect(evaluate({ 'name:ko': '', name: '동네 식당' })).toBe('동네 식당');
    expect(evaluate({ 'name:en': 'Cafe' })).toBe('Cafe');
    expect(evaluate({})).toBe('');
    expect(filter.value.evaluate({}, { type: 1, properties: {} })).toBe(false);
    expect(filter.value.evaluate({}, { type: 1, properties: { name: '카페' } })).toBe(true);
  });

  it('emits layers accepted by the exact MapLibre runtime style specification', () => {
    const providerStyle = createUserApprovedProviderStyle();
    const mapped = mappedTheme();
    const plan = createProviderThemeLayerPlan(mapped, {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
    });
    const { id: supplementSourceId, ...supplementSource } = mapped.urbanRailwayPresentation.source;
    const errors = validateWithMapLibreStyleSpec({
      ...providerStyle,
      sources: {
        ...(providerStyle.sources as Record<string, unknown>),
        [supplementSourceId]: supplementSource,
      },
      layers: plan.layers,
    });

    expect(errors.map((error) => error.message)).toEqual([]);
  });

  it('preserves the frozen base order and places railway immediately before subway', () => {
    const plan = createProviderThemeLayerPlan(mappedTheme(), {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
    });
    const ids = plan.layers.map((candidate) => candidate.id);

    expect(ids.slice(0, 6)).toEqual([
      'pinpop-theme-background-base',
      'pinpop-theme-background-pattern',
      'pinpop-theme-water-base',
      'pinpop-theme-water-pattern',
      'pinpop-theme-water-outline',
      'pinpop-theme-waterway',
    ]);
    expect(ids.indexOf('pinpop-theme-road-tunnel-motorway-surface')).toBeLessThan(
      ids.indexOf('pinpop-theme-building-shadow'),
    );
    expect(ids.indexOf('pinpop-theme-building-outline')).toBeLessThan(
      ids.indexOf('pinpop-theme-road-ground-service-casing'),
    );
    expect(ids.indexOf('pinpop-theme-road-ground-motorway-highlight')).toBeLessThan(
      ids.indexOf('pinpop-theme-road-bridge-service-casing'),
    );
    expect(ids.indexOf('pinpop-theme-road-bridge-motorway-highlight')).toBeLessThan(
      ids.indexOf('pinpop-theme-railway-shadow'),
    );
    expect(ids.indexOf('pinpop-theme-railway-track') + 1).toBe(
      ids.indexOf('pinpop-theme-subway-shadow'),
    );
    expect(ids.at(-1)).toBe('pinpop-theme-subway-station');
    expect(ids.some((id) => id.includes('managed'))).toBe(false);

    expect(plan.applicationGroups.map((group) => group.kind)).toEqual([
      'supplement-theme',
      'subway-theme',
      'remaining-theme',
    ]);
    expect(plan.applicationGroups[0]?.applications.map(({ layer }) => layer.id)).toEqual(
      ids.filter((id) => id.startsWith('pinpop-theme-railway-')),
    );
    expect(plan.applicationGroups[1]?.applications.map(({ layer }) => layer.id)).toEqual(
      ids.filter((id) => id.startsWith('pinpop-theme-subway-')),
    );
    expect(
      plan.applicationGroups[2]?.applications.every(
        ({ layer, beforeId }) =>
          !layer.id.startsWith('pinpop-theme-railway-') &&
          !layer.id.startsWith('pinpop-theme-subway-') &&
          beforeId === 'pinpop-theme-railway-shadow',
      ),
    ).toBe(true);
  });

  it('uses canonical shoreline displacement and building zoom/detail recipe', () => {
    const plan = createProviderThemeLayerPlan(mappedTheme(), {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
    });
    const outline = layer(plan, 'pinpop-theme-water-outline');
    const shadow = layer(plan, 'pinpop-theme-building-shadow');
    const roof = layer(plan, 'pinpop-theme-building-roof');

    expect(outline.paint?.['line-offset']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      8,
      0.05,
      13,
      0.2,
      17,
      0.6,
      19,
      0.8,
    ]);
    expect(roof.minzoom).toBe(13);
    expect(shadow.minzoom).toBe(16);
    expect(shadow.paint?.['fill-translate']).toEqual([3, 3]);
    expect(roof.filter).toContainEqual(['!=', ['get', 'underground'], true]);
  });

  it('groups walkway/carriageway patterns, keeps tunnel solid and preserves pathway geometry', () => {
    const plan = createProviderThemeLayerPlan(mappedTheme(), {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
    });

    expect(layer(plan, 'pinpop-theme-road-ground-service-pattern').paint?.['line-pattern']).toBe(
      'pinpop-v3-road-walkway-biscuit-01',
    );
    expect(layer(plan, 'pinpop-theme-road-ground-tertiary-pattern').paint?.['line-pattern']).toBe(
      'pinpop-v3-road-walkway-biscuit-01',
    );
    expect(layer(plan, 'pinpop-theme-road-ground-secondary-pattern').paint?.['line-pattern']).toBe(
      'pinpop-v3-road-carriageway-honey-clay-01',
    );
    expect(
      plan.layers.some(
        (candidate) =>
          candidate.id.startsWith('pinpop-theme-road-tunnel-') && candidate.id.endsWith('-pattern'),
      ),
    ).toBe(false);
    expect(layer(plan, 'pinpop-theme-pathway-pattern')['source-layer']).toBe('pathway');
    expect(layer(plan, 'pinpop-theme-pathway-pattern').paint).not.toHaveProperty('line-dasharray');
    expect(layer(plan, 'pinpop-theme-road-ground-secondary-surface').minzoom).toBe(12);
  });

  it('keeps exact subway filter/offset/shadow and couples Korean-first station text to S3', () => {
    const plan = createProviderThemeLayerPlan(mappedTheme(), {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
    });
    const shadow = layer(plan, 'pinpop-theme-subway-shadow');
    const track = layer(plan, 'pinpop-theme-subway-track');
    const station = layer(plan, 'pinpop-theme-subway-station');

    expect(shadow.paint?.['line-translate']).toEqual([0, 1]);
    expect(track.minzoom).toBe(12.5);
    expect(track.paint?.['line-width']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      12.5,
      8.1,
      14,
      9.8,
      16,
      13.2,
      19,
      17.8,
    ]);
    expect(track.paint?.['line-offset']).toEqual([
      'interpolate',
      ['linear'],
      ['zoom'],
      10,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 0.45],
      13,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 0.75],
      16,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 1.15],
      19,
      ['*', ['coalesce', ['to-number', ['get', 'offset']], 0], 1.5],
    ]);
    expect(String(JSON.stringify(track.filter))).not.toMatch(/construction.*true/);
    expect(station.layout?.['icon-image']).toBe(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.find(
        (asset) => asset.role === 'subway-station',
      )?.logicalId,
    );
    expect(station.layout?.['text-field']).toEqual([
      'coalesce',
      ['get', 'name:ko'],
      ['get', 'name_ko'],
      ['get', 'name'],
      ['get', 'name_en'],
      '',
    ]);
    expect(station.layout?.['text-anchor']).toBe('top');
    expect(station.layout?.['text-offset']).toEqual([0, 1.75]);
    expect(station.paint).toMatchObject({
      'text-color': '#4B382B',
      'text-halo-color': 'rgba(255,248,225,.98)',
      'text-halo-width': 2,
      'text-halo-blur': 0.35,
    });
  });

  it('renders only the W8 urban-railway allowlist from one local source immediately below subway', () => {
    const mapped = mappedTheme();
    const plan = createProviderThemeLayerPlan(mapped, {
      roadPatternsReady: true,
      subwayTrackPatternReady: true,
    });
    const subwayLayers = plan.layers.filter(
      (candidate) =>
        candidate.id.startsWith('pinpop-theme-subway-') &&
        candidate.id !== 'pinpop-theme-subway-station',
    );
    const railwayLayers = plan.layers.filter((candidate) =>
      candidate.id.startsWith('pinpop-theme-railway-'),
    );

    const presentation = mapped.urbanRailwayPresentation;
    const routeKeys = presentation.routes.map((route) => route.routeKey);

    expect(mapped.semanticSourceRecipes).toEqual({
      subway: { sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID, sourceLayer: 'subway' },
    });
    expect(mapped.semanticSourceRecipes).not.toHaveProperty('railway');
    expect(mapped.semanticSourceRecipes.subway).not.toHaveProperty('filter');
    expect(mapped).not.toHaveProperty('railwayPresentation');
    expect(presentation).toMatchObject({
      revision: 'kr-capital-urban-railway-route-relation-v2',
      geometry: 'line',
      visualRecipeRole: 'subway-route',
      order: 'before-subway',
      source: {
        id: 'pinpop-urban-railway-routes-v2',
        type: 'geojson',
      },
    });
    expect(routeKeys).toEqual([
      'seoul-line-1',
      'seoul-line-3-ilsan',
      'seoul-line-4-korail',
      'gyeongui-jungang',
      'gyeongchun',
      'suin-bundang',
      'shinbundang',
      'gyeonggang',
      'seohae',
      'arex',
      'gtx-a',
    ]);
    expect(railwayLayers.map((candidate) => candidate.id)).toEqual([
      'pinpop-theme-railway-shadow',
      'pinpop-theme-railway-casing',
      'pinpop-theme-railway-route-color',
      'pinpop-theme-railway-track',
    ]);
    expect(railwayLayers.every((candidate) => candidate.source === presentation.source.id)).toBe(
      true,
    );
    expect(railwayLayers.every((candidate) => !('source-layer' in candidate))).toBe(true);
    expect(railwayLayers.every((candidate) => candidate.filter === railwayLayers[0]?.filter)).toBe(
      true,
    );
    expect(railwayLayers[0]?.filter).toEqual([
      'all',
      ['==', ['geometry-type'], 'LineString'],
      ['in', ['get', 'routeKey'], ['literal', routeKeys]],
    ]);
    expect(
      railwayLayers.every(
        (candidate) => JSON.stringify(candidate.layout?.['line-sort-key']) === '["get","priority"]',
      ),
    ).toBe(true);
    expect(layer(plan, 'pinpop-theme-railway-route-color').paint?.['line-color']).toEqual([
      'get',
      'colour',
    ]);
    expect(JSON.stringify(railwayLayers)).not.toMatch(
      /#159BC6|acceptedClasses|\"class\"|physical|bbox|within/,
    );
    expect(subwayLayers.length).toBeGreaterThan(0);
    expect(
      plan.layers
        .filter(
          (candidate) =>
            candidate.source !== undefined && !candidate.id.startsWith('pinpop-theme-railway-'),
        )
        .every((candidate) => candidate.source === SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID),
    ).toBe(true);
    expect(subwayLayers.every((candidate) => candidate['source-layer'] === 'subway')).toBe(true);
    expect(JSON.stringify(subwayLayers)).not.toMatch(/railway|alias/);
    for (const suffix of ['shadow', 'casing', 'route-color', 'track']) {
      const railway = layer(plan, `pinpop-theme-railway-${suffix}`);
      const subway = layer(plan, `pinpop-theme-subway-${suffix}`);
      expect(railway.type).toBe(subway.type);
      expect(railway.minzoom).toEqual(subway.minzoom);
      expect(railway.layout).toMatchObject({
        'line-cap': subway.layout?.['line-cap'],
        'line-join': subway.layout?.['line-join'],
        'line-sort-key': ['get', 'priority'],
      });
    }
  });

  it('omits only optional pattern overlays when registration falls back to solids', () => {
    const plan = createProviderThemeLayerPlan(mappedTheme(), {
      roadPatternsReady: false,
      subwayTrackPatternReady: false,
    });
    const ids = plan.layers.map((candidate) => candidate.id);

    expect(ids.some((id) => id.endsWith('-pattern') && id.includes('road'))).toBe(false);
    expect(ids).not.toContain('pinpop-theme-pathway-pattern');
    expect(ids).not.toContain('pinpop-theme-subway-track');
    expect(ids).not.toContain('pinpop-theme-railway-track');
    expect(ids).toContain('pinpop-theme-road-ground-primary-surface');
    expect(ids).toContain('pinpop-theme-subway-route-color');
    expect(ids).toContain('pinpop-theme-railway-route-color');
    expect(ids.indexOf('pinpop-theme-railway-route-color') + 1).toBe(
      ids.indexOf('pinpop-theme-subway-shadow'),
    );
    expect(plan.diagnostics).toMatchObject({
      roadPatterns: '도로 단색 fallback',
      subwayTrackPattern: '지하철 선로 단색 fallback',
    });
  });
});
