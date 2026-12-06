import type { NativeUserApprovedThemeLayer as Layer } from '../native-user-approved-theme-style';
import { REGIONAL_IMAGES } from './model';
import { FOREST_SOURCE as source, FOREST_IMAGES as I } from './forest-pack';
import { zoomFade } from './recipe';

/** The v2 source is clipped offline and conservatively provider-covered on idle.
 * Four v2 assets and four retained v1 assets keep the bitmap union at eight.
 */
export function forestLayers(): readonly { layer: Layer; beforeId: string }[] {
  const result: { layer: Layer; beforeId: string }[] = [];
  const add = (layer: Layer, beforeId: string) => result.push({ layer, beforeId });
  const green = ['==', ['get', 'kind'], 'green'];
  const lawn = ['==', ['get', 'kind'], 'lawn'];
  const water = ['==', ['get', 'kind'], 'water'];
  add(
    {
      id: 'dotolink-forest-ground',
      type: 'fill',
      source,
      minzoom: 14,
      filter: lawn,
      paint: { 'fill-color': '#A5AD77', 'fill-opacity': zoomFade(14, 16, 1) },
    },
    'pinpop-theme-water-base',
  );
  add(
    {
      id: 'dotolink-forest-grass-grain',
      type: 'fill',
      source,
      minzoom: 16,
      filter: lawn,
      paint: { 'fill-pattern': I.grass, 'fill-opacity': zoomFade(16, 17, 0.9) },
    },
    'pinpop-theme-water-base',
  );
  add(
    {
      id: 'dotolink-forest-grove-tone',
      type: 'fill',
      source,
      minzoom: 14,
      filter: green,
      paint: {
        'fill-color': ['match', ['get', 'tone'], 0, '#7F925D', 1, '#B6BC82', '#829768'],
        'fill-opacity': zoomFade(14, 16, 0.13),
      },
    },
    'pinpop-theme-water-base',
  );
  add(
    {
      id: 'dotolink-forest-water-shallows',
      type: 'fill',
      source,
      minzoom: 16,
      filter: water,
      paint: {
        'fill-color': '#C1D0B6',
        'fill-outline-color': '#E3DFC0',
        'fill-opacity': zoomFade(16, 18, 0.38),
      },
    },
    'pinpop-theme-water-outline',
  );
  add(
    {
      id: 'dotolink-forest-roof-planes',
      type: 'fill',
      source,
      minzoom: 16.5,
      filter: ['==', ['get', 'kind'], 'roofplane'],
      paint: { 'fill-color': ['get', 'colour'], 'fill-opacity': zoomFade(16.5, 17.1, 1) },
    },
    'pinpop-theme-building-outline',
  );
  add(
    {
      id: 'dotolink-forest-roof-surface',
      type: 'fill',
      source,
      minzoom: 16.5,
      filter: ['==', ['get', 'kind'], 'roofplane'],
      paint: {
        'fill-pattern': REGIONAL_IMAGES.roof,
        'fill-opacity': zoomFade(16.5, 17.1, 0.16),
      },
    },
    'pinpop-theme-building-outline',
  );
  add(
    {
      id: 'dotolink-forest-canopy',
      type: 'symbol',
      source,
      minzoom: 16,
      filter: ['==', ['get', 'kind'], 'plant'],
      layout: {
        'icon-image': [
          'match',
          ['get', 'variant'],
          0,
          REGIONAL_IMAGES.tree,
          1,
          I.light,
          2,
          I.dark,
          I.shrub,
        ],
        'icon-anchor': 'center',
        'icon-rotation-alignment': 'map',
        'icon-pitch-alignment': 'map',
        'icon-rotate': 0,
        // At latitude 37.55 a 64pt sprite's square diagonal is inside the
        // generated radius. Scale is world-sized, capped at the same zoom 22.
        'icon-size': [
          'interpolate',
          ['exponential', 2],
          ['zoom'],
          16,
          ['*', ['get', 'radius'], 0.022],
          22,
          ['*', ['get', 'radius'], 1.408],
        ],
        'icon-allow-overlap': true,
        'icon-ignore-placement': true,
        'icon-padding': 0,
        'symbol-sort-key': ['get', 'variant'],
      },
      paint: {
        'icon-opacity': [
          'interpolate',
          ['linear'],
          ['zoom'],
          16,
          0,
          16.35,
          ['case', ['get', 'sparse'], 1, 0],
          17.5,
          ['case', ['get', 'sparse'], 1, 0],
          17.7,
          1,
        ],
      },
    },
    'pinpop-theme-railway-shadow',
  );
  add(
    {
      id: 'dotolink-forest-roof-lines',
      type: 'line',
      source,
      minzoom: 16.5,
      filter: ['in', ['get', 'kind'], ['literal', ['roofedge', 'roofgrain']]],
      layout: { 'line-join': 'round', 'line-cap': 'round' },
      paint: {
        'line-color': '#624938',
        'line-width': [
          'interpolate',
          ['linear'],
          ['zoom'],
          16.5,
          ['case', ['==', ['get', 'kind'], 'roofedge'], 0.45, 0.18],
          19,
          ['case', ['==', ['get', 'kind'], 'roofedge'], 1.15, 0.4],
        ],
        'line-opacity': [
          'interpolate',
          ['linear'],
          ['zoom'],
          16.5,
          0,
          17.2,
          ['case', ['==', ['get', 'kind'], 'roofedge'], 0.85, 0.48],
        ],
      },
    },
    'pinpop-theme-building-outline',
  );
  return result;
}
