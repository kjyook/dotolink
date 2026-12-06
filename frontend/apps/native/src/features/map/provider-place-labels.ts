import type { NativeUserApprovedThemeLayer as ProviderThemeLayer } from './native-user-approved-theme-style';

interface PlaceLabelRecipe {
  readonly sourceLayer: string;
  readonly minzoom: number;
  readonly maxzoom?: number;
  readonly kind: 'place' | 'road' | 'water' | 'poi';
  readonly line?: boolean;
  readonly color: string;
}

// The six selected groups use existing Planet v4 data, without provider sprites
// or extra sources. Only layers reported by the validated basemap are installed.
// https://docs.maptiler.com/schema/planet-v4/
const PLACE_LABEL_RECIPES: readonly PlaceLabelRecipe[] = [
  { sourceLayer: 'state_label', minzoom: 5, maxzoom: 10, kind: 'place', color: '#655342' },
  { sourceLayer: 'city_label', minzoom: 7, maxzoom: 14, kind: 'place', color: '#655342' },
  { sourceLayer: 'town_label', minzoom: 10, maxzoom: 15, kind: 'place', color: '#655342' },
  { sourceLayer: 'place_label', minzoom: 12, maxzoom: 17, kind: 'place', color: '#655342' },
  { sourceLayer: 'water_centroid', minzoom: 10, kind: 'water', color: '#426D78' },
  { sourceLayer: 'water_label', minzoom: 12, kind: 'water', line: true, color: '#426D78' },
  { sourceLayer: 'road_label', minzoom: 14, kind: 'road', line: true, color: '#75614D' },
  { sourceLayer: 'pathway_label', minzoom: 16, kind: 'road', line: true, color: '#75614D' },
  { sourceLayer: 'pedestrian_label', minzoom: 16, kind: 'road', line: true, color: '#75614D' },
  { sourceLayer: 'bridge_label', minzoom: 14, kind: 'road', color: '#75614D' },
  { sourceLayer: 'poi_public', minzoom: 14, kind: 'poi', color: '#596B54' },
  { sourceLayer: 'poi_education', minzoom: 14, kind: 'poi', color: '#786445' },
  { sourceLayer: 'poi_healthcare', minzoom: 14, kind: 'poi', color: '#A04F54' },
  { sourceLayer: 'poi_shopping', minzoom: 15, kind: 'poi', color: '#796080' },
  { sourceLayer: 'poi_food', minzoom: 15, kind: 'poi', color: '#96603D' },
];

function localizedName(): unknown[] {
  return [
    'case',
    ...['name:ko', 'name_ko', 'name', 'name:en', 'name_en'].flatMap((property) => {
      const value = ['string', ['get', property], ''];
      return [['!=', value, ''], value];
    }),
    '',
  ];
}

export function createProviderPlaceLabelLayers(
  sourceId: string,
  availableSourceLayers: readonly string[],
): ProviderThemeLayer[] {
  const available = new Set(availableSourceLayers);
  return PLACE_LABEL_RECIPES.filter((recipe) => available.has(recipe.sourceLayer)).map((recipe) => {
    const name = localizedName();
    const filter: unknown[] = [
      'all',
      ['==', ['geometry-type'], recipe.line ? 'LineString' : 'Point'],
      ['!=', name, ''],
    ];

    // Use line labels for narrow waterways and centroids for lakes/seas;
    // rendering both representations would repeat the same water name.
    if (recipe.kind === 'water') {
      const waterway = [
        'in',
        ['get', 'class'],
        ['literal', ['river', 'stream', 'canal', 'ditch', 'drain']],
      ];
      filter.push(recipe.line ? waterway : ['!', waterway]);
      filter.push(['!=', ['get', 'worldview:kr'], 'unrecognized']);
    }

    const baseSize = recipe.kind === 'place' ? 13 : 11;
    return {
      id: `pinpop-place-label-${recipe.sourceLayer}`,
      type: 'symbol',
      source: sourceId,
      'source-layer': recipe.sourceLayer,
      minzoom: recipe.minzoom,
      ...(recipe.maxzoom === undefined ? {} : { maxzoom: recipe.maxzoom }),
      filter,
      layout: {
        'symbol-placement': recipe.line ? 'line' : 'point',
        'symbol-sort-key': ['coalesce', ['to-number', ['get', 'rank']], 100],
        ...(recipe.line ? { 'symbol-spacing': 320, 'text-max-angle': 30 } : {}),
        'text-field': name,
        'text-font': ['Noto Sans Bold'],
        'text-size': [
          'interpolate',
          ['linear'],
          ['zoom'],
          recipe.minzoom,
          baseSize,
          20,
          baseSize + 2,
        ],
        'text-anchor': 'center',
        'text-max-width': recipe.kind === 'poi' ? 8 : 12,
        'text-padding': recipe.kind === 'place' ? 12 : 5,
        'text-letter-spacing': 0.01,
        'text-allow-overlap': false,
        'text-ignore-placement': false,
      },
      paint: {
        'text-color': recipe.color,
        'text-halo-color': 'rgba(255,248,225,.98)',
        'text-halo-width': 1.5,
        'text-halo-blur': 0.35,
      },
    };
  });
}
