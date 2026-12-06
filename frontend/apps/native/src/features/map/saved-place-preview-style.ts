import { LOCAL_MAP_STYLE, type MapVisualStyleDocument } from '@pinpop/shared';
import { createProviderPlaceLabelLayers } from './provider-place-labels';

// Synthetic data only. Keep the production layout/filter/zoom recipes and
// replace each vector source layer with an equivalent inline GeoJSON source.
const samples = [
  ['poi_food', '민트 식당', -0.0009, 0.00055],
  ['poi_shopping', '작은 가게', 0.0009, 0.00055],
  ['poi_public', '주민 센터', -0.0009, 0.00005],
  ['poi_healthcare', '안심 병원', 0.0009, 0.00005],
  ['poi_education', '초록 학교', -0.0009, -0.00045],
  ['road_label', '산책길', 0.0009, -0.00045],
  ['place_label', '동네', 0, 0.001],
  ['water_centroid', '호수', 0, -0.001],
] as const;

export function createSavedPlacePreviewStyle() {
  const layers = createProviderPlaceLabelLayers(
    'preview',
    samples.map(([layer]) => layer),
  );
  return {
    ...LOCAL_MAP_STYLE,
    // Run serve-saved-place-preview-glyphs.mjs locally, and reverse port 8083
    // for Android. This endpoint only serves the repository font subset.
    glyphs: 'http://127.0.0.1:8083/glyphs/{fontstack}/{range}.pbf',
    sources: Object.fromEntries(
      samples.map(([id, name, x, y]) => [
        id,
        {
          type: 'geojson',
          data: {
            type: 'FeatureCollection',
            features: [
              {
                type: 'Feature',
                properties: {
                  'name:ko': name,
                  class: id === 'water_centroid' ? 'lake' : 'fixture',
                },
                geometry:
                  id === 'road_label'
                    ? {
                        type: 'LineString',
                        coordinates: [
                          [126.978 + x - 0.00055, 37.5665 + y],
                          [126.978 + x + 0.00055, 37.5665 + y],
                        ],
                      }
                    : { type: 'Point', coordinates: [126.978 + x, 37.5665 + y] },
              },
            ],
          },
        },
      ]),
    ),
    layers: [
      ...LOCAL_MAP_STYLE.layers,
      ...layers.map(({ 'source-layer': sourceLayer, ...layer }) => ({
        ...layer,
        source: sourceLayer!,
      })),
    ],
  } satisfies MapVisualStyleDocument;
}
