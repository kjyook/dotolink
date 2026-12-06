import type { NativeUserApprovedThemeLayer as Layer } from '../native-user-approved-theme-style';
import { applyRoadCollageStyle } from './collage-style';
import {
  DETAIL_SOURCE_ID,
  REGIONAL_IMAGES as I,
  REGIONAL_PALETTE as P,
  REGIONAL_BUDGET,
} from './model';

export type RegionalMode = 'baseline' | 'enhanced' | 'geometry' | 'illustrated';
export interface RegionalBinding {
  readonly sourceId: string;
  readonly sourceLayers: readonly string[];
}
export function zoomFade(start: number, end: number, opacity = 1): unknown[] {
  return ['interpolate', ['linear'], ['zoom'], start, 0, end, opacity];
}
export function regionalLod(
  zoom: number,
): 'overview' | 'blocks' | 'materials' | 'neighborhood' | 'detail' {
  return zoom < 13
    ? 'overview'
    : zoom < 15
      ? 'blocks'
      : zoom < 16.5
        ? 'materials'
        : zoom < 18
          ? 'neighborhood'
          : 'detail';
}
/** A schema layer name alone grants no property type or ID stability. */
export const BUILDING_COLOUR_EXPRESSION = [
  'case',
  ['==', ['typeof', ['get', 'class']], 'string'],
  ['match', ['get', 'class'], ['industrial', 'warehouse', 'commercial'], P.clay, P.cream],
  P.cream,
];

function common(layer: Layer, textured: boolean): Layer {
  const id = layer.id;
  const paint = { ...layer.paint };
  let minzoom = layer.minzoom;
  if (id === 'pinpop-theme-background-base') paint['background-color'] = P.ground;
  if (id === 'pinpop-theme-background-pattern') {
    // The style document owns this layer. A React Native Layer with the same
    // ID cannot reliably replace it after image registration, so keep it
    // dormant and insert a distinct bitmap layer only after the ACK.
    delete paint['background-pattern'];
    paint['background-opacity'] = 0;
    minzoom = 15;
  }
  if (id === 'pinpop-theme-water-base') paint['fill-color'] = P.water;
  if (id === 'pinpop-theme-water-pattern') {
    delete paint['fill-pattern'];
    paint['fill-opacity'] = 0;
    minzoom = 15;
  }
  if (id === 'pinpop-theme-water-outline') {
    paint['line-color'] = '#7F9F91';
    paint['line-width'] = 0.7;
    paint['line-opacity'] = 0.45;
  }
  if (id === 'pinpop-theme-waterway') paint['line-color'] = P.water;
  if (id === 'pinpop-theme-building-roof') {
    paint['fill-color'] = BUILDING_COLOUR_EXPRESSION;
    minzoom = 13;
  }
  if (id === 'pinpop-theme-building-shadow') {
    paint['fill-color'] = P.ink;
    paint['fill-opacity'] = zoomFade(15, 17, 0.28);
    paint['fill-translate'] = [2.1, 2.8];
    paint['fill-translate-anchor'] = 'map';
    minzoom = 15;
  }
  if (id === 'pinpop-theme-building-outline') {
    paint['line-color'] = P.ink;
    paint['line-opacity'] = zoomFade(13, 17, 0.72);
    paint['line-width'] = ['interpolate', ['linear'], ['zoom'], 13, 0.25, 17, 1.0, 20, 1.9];
    minzoom = 13;
  }
  if (/^pinpop-theme-road-/.test(id)) {
    if (id.endsWith('-surface')) paint['line-color'] = P.road;
    if (id.endsWith('-casing')) paint['line-color'] = '#C8B795';
    // Keep geometry, class filters, widths and bridge/tunnel order. The old
    // road bitmap is deliberately quiet under the new common palette.
    if (id.endsWith('-pattern')) paint['line-opacity'] = 0;
    if (id.endsWith('-highlight')) paint['line-opacity'] = 0.1;
  }
  const requiresOptionalImage =
    id === 'pinpop-theme-background-pattern' || id === 'pinpop-theme-water-pattern';
  return {
    ...layer,
    minzoom,
    paint,
    ...(requiresOptionalImage ? { layout: { ...layer.layout, visibility: 'none' } } : {}),
  };
}

/** App-local successor; it neither changes source coordinates nor adds fetches. */
export function createRegionalRecipe(
  original: readonly Layer[],
  binding: RegionalBinding,
  mode: RegionalMode,
  imagesReady: boolean,
  detailsReady: boolean,
): readonly Layer[] {
  if (mode === 'baseline') return original;
  if (
    !binding.sourceId ||
    !['building', 'water', 'road'].every((v) => binding.sourceLayers.includes(v))
  )
    throw new Error('CAPABILITY_MISSING');
  const textured = mode === 'enhanced' && imagesReady;
  const polygon = ['==', ['geometry-type'], 'Polygon'];
  const waterBase = original.find((l) => l.id === 'pinpop-theme-water-base');
  const textureLayers: Layer[] = textured
    ? [
        {
          id: 'dotolink-regional-background-texture',
          type: 'background',
          minzoom: 15,
          paint: {
            'background-pattern': I.paper,
            'background-opacity': zoomFade(15, 16.5, 1),
          },
        },
        ...(waterBase
          ? [
              {
                ...waterBase,
                id: 'dotolink-regional-water-texture',
                minzoom: 15,
                paint: { 'fill-pattern': I.water, 'fill-opacity': zoomFade(15, 16.5, 0.24) },
              } as Layer,
            ]
          : []),
      ]
    : [];
  const green: Layer[] = [];
  for (const sourceLayer of ['grass', 'forest', 'wood', 'vegetation', 'landuse', 'landcover']) {
    if (!binding.sourceLayers.includes(sourceLayer)) continue;
    const filter =
      sourceLayer === 'landuse' || sourceLayer === 'landcover'
        ? [
            'all',
            polygon,
            ['==', ['typeof', ['get', 'class']], 'string'],
            [
              'in',
              ['get', 'class'],
              ['literal', ['grass', 'forest', 'wood', 'park', 'garden', 'meadow', 'scrub']],
            ],
          ]
        : polygon;
    const base: Layer = {
      id: `dotolink-regional-${sourceLayer}`,
      type: 'fill',
      source: binding.sourceId,
      'source-layer': sourceLayer,
      filter,
      paint: {
        'fill-color': ['forest', 'wood'].includes(sourceLayer) ? P.forest : P.green,
        'fill-opacity': 0.78,
      },
    };
    green.push(base);
    if (textured && ['forest', 'wood'].includes(sourceLayer))
      green.push({
        ...base,
        id: base.id + '-grain',
        minzoom: 15,
        paint: { 'fill-pattern': I.paper, 'fill-opacity': zoomFade(15, 17, 0.16) },
      });
  }
  const roof = original.find((l) => l.id === 'pinpop-theme-building-roof');
  const roofFill: Layer[] =
    roof && textured
      ? [
          {
            ...roof,
            id: 'dotolink-regional-roof-grain',
            minzoom: 15,
            paint: { 'fill-pattern': I.roof, 'fill-opacity': zoomFade(15, 17, 0.32) },
          },
        ]
      : [];
  const roofLine: Layer[] = [];
  const trees: Layer[] = [];
  if (detailsReady && textured) {
    const source = DETAIL_SOURCE_ID;
    roofFill.unshift({
      id: 'dotolink-regional-roof-face',
      type: 'fill',
      source,
      minzoom: 16.5,
      filter: ['==', ['get', 'kind'], 'roof'],
      paint: {
        'fill-color': ['get', 'colour'],
        'fill-opacity': [
          'interpolate',
          ['linear'],
          ['zoom'],
          16.5,
          0,
          17.2,
          ['case', ['==', ['get', 'quality'], true], 1, 0.86],
        ],
      },
    });
    roofLine.push(
      {
        id: 'dotolink-regional-parapet',
        type: 'line',
        source,
        minzoom: 16.5,
        filter: ['all', ['==', ['get', 'kind'], 'roof'], ['!=', ['get', 'illustrated'], true]],
        layout: { 'line-join': 'round' },
        paint: {
          'line-color': '#795C46',
          'line-width': [
            'interpolate',
            ['linear'],
            ['zoom'],
            16.5,
            0.5,
            18.5,
            ['case', ['==', ['get', 'quality'], true], 1.1, 1.3],
          ],
          'line-opacity': zoomFade(16.5, 17.2, 0.85),
        },
      },
      {
        id: 'dotolink-regional-ridge',
        type: 'line',
        source,
        minzoom: 18,
        filter: ['==', ['get', 'kind'], 'ridge'],
        layout: { 'line-join': 'round', 'line-cap': 'round' },
        paint: {
          'line-color': P.ink,
          'line-width': ['interpolate', ['linear'], ['zoom'], 18, 0.55, 19, 1.3],
          'line-opacity': zoomFade(18, 18.25, 0.72),
        },
      },
    );
    for (const sparse of [true, false])
      trees.push({
        id: `dotolink-regional-tree-${sparse ? 'sparse' : 'dense'}`,
        type: 'symbol',
        source,
        minzoom: sparse ? 16.5 : 18,
        filter: ['all', ['==', ['get', 'kind'], 'tree'], ['==', ['get', 'sparse'], sparse]],
        layout: {
          'icon-image': I.tree,
          'icon-anchor': 'center',
          'icon-rotate': ['get', 'rotation'],
          'icon-rotation-alignment': 'map',
          'icon-pitch-alignment': 'map',
          // 64 logical pixels at ratio 4; circumscribed radius stays <=4.8m.
          'icon-size': ['interpolate', ['exponential', 2], ['zoom'], 16, 0.079, 22, 5.056],
          'icon-allow-overlap': false,
          'icon-ignore-placement': true,
          'icon-padding': 1,
          'symbol-sort-key': ['get', 'priority'],
        },
        paint: { 'icon-opacity': zoomFade(sparse ? 16.5 : 18, sparse ? 17 : 18.5, 0.9) },
      });
  }
  const additions =
    textureLayers.length + green.length + roofFill.length + roofLine.length + trees.length;
  if (additions > REGIONAL_BUDGET.layers) throw new Error('DETAIL_INVALID');
  const ids = new Set(original.map((l) => l.id));
  for (const layer of [...textureLayers, ...green, ...roofFill, ...roofLine, ...trees])
    if (ids.has(layer.id)) throw new Error('NAMESPACE_COLLISION');
  const layers: Layer[] = [];
  for (const layer of original) {
    if (layer.id === 'pinpop-theme-water-base') {
      if (textureLayers[0]) layers.push(textureLayers[0]);
      layers.push(...green);
    }
    layers.push(common(layer, textured));
    if (layer.id === 'pinpop-theme-water-base' && textureLayers[1]) layers.push(textureLayers[1]);
    if (layer.id === 'pinpop-theme-building-roof') layers.push(...roofFill);
    if (layer.id === 'pinpop-theme-building-outline') layers.push(...roofLine);
    // Supplement precedes provider subway and all labels.
    if (layer.id === 'pinpop-theme-railway-shadow') layers.splice(layers.length - 1, 0, ...trees);
  }
  // Both user-facing modes use this same base, even when artwork is absent,
  // below its minimum zoom, loading or unavailable.
  return mode === 'geometry' || mode === 'illustrated' ? applyRoadCollageStyle(layers) : layers;
}
