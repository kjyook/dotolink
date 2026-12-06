import {
  MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
  projectMapThemeRuntimeStyle,
} from '@pinpop/shared';

export const SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID = 'requestLocalVector';
export const SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS = Object.freeze([
  ...MAP_THEME_URBAN_RAILWAY_REQUIRED_SOURCE_LAYERS,
  'pathway',
] as const);

export function createUserApprovedProviderStyle(): Record<string, unknown> {
  return {
    version: 8,
    glyphs: 'https://example.invalid/fonts/{fontstack}/{range}.pbf',
    sources: {
      [SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID]: { type: 'vector' },
      rasterOverlay: { type: 'raster' },
      terrain: { type: 'raster-dem' },
      geojsonOverlay: { type: 'geojson', data: { type: 'FeatureCollection', features: [] } },
    },
    layers: [
      { id: 'provider-background', type: 'background' },
      {
        id: 'provider-water',
        type: 'fill',
        source: 'requestLocalVector',
        'source-layer': 'water',
      },
      {
        id: 'provider-grass',
        type: 'fill',
        source: 'requestLocalVector',
        'source-layer': 'grass',
      },
      {
        id: 'provider-waterway',
        type: 'line',
        source: 'requestLocalVector',
        'source-layer': 'waterway',
      },
      {
        id: 'provider-road',
        type: 'line',
        source: 'requestLocalVector',
        'source-layer': 'road',
      },
      {
        id: 'provider-pathway',
        type: 'line',
        source: 'requestLocalVector',
        'source-layer': 'pathway',
      },
      {
        id: 'provider-building',
        type: 'fill',
        source: 'requestLocalVector',
        'source-layer': 'building',
      },
      {
        id: 'provider-station',
        type: 'symbol',
        source: 'requestLocalVector',
        'source-layer': 'poi_station',
        layout: { 'icon-image': 'provider-station' },
      },
      {
        id: 'provider-poi',
        type: 'symbol',
        source: 'requestLocalVector',
        'source-layer': 'poi_food',
        layout: { 'icon-image': { type: 'identity', property: 'icon' } },
      },
      { id: 'provider-raster', type: 'raster', source: 'rasterOverlay' },
      { id: 'provider-hillshade', type: 'hillshade', source: 'terrain' },
      { id: 'provider-geojson', type: 'line', source: 'geojsonOverlay' },
    ],
  };
}

export function createMappedRuntimeThemeFixture() {
  const projection = projectMapThemeRuntimeStyle(createUserApprovedProviderStyle());

  if (projection.kind !== 'projected') {
    throw new Error('Synthetic provider style must project.');
  }

  const result = mapMentorDemoUrbanRailwayRuntimeStyleTheme({
    styleProjection: projection.styleProjection,
    vectorSourceCapabilities: [
      {
        sourceId: SYNTHETIC_RUNTIME_VECTOR_SOURCE_ID,
        sourceType: 'vector',
        status: 'COMPLETE',
        sourceLayers: SYNTHETIC_RUNTIME_VECTOR_LAYER_IDS,
        provenance: {
          kind: 'RUNTIME_METADATA',
          authority: 'maplibre-gl.Source.vectorLayerIds',
          sdkName: 'maplibre-gl',
          sdkVersion: '5.24.0',
          adapterRevision: 'vector-layer-ids-v1',
        },
      },
    ],
  });

  if (result.kind !== 'mapped') {
    throw new Error('Synthetic provider runtime input must map.');
  }

  return result;
}

export function providerLayerIds(style: Record<string, unknown>): string[] {
  return (style.layers as Array<{ readonly id: string }>).map((layer) => layer.id);
}
