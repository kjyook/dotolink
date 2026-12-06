import type { LineLayerSpecification, Map, SymbolLayerSpecification } from 'maplibre-gl';

import type { ProviderOverlayMutationRunner } from './provider-renderer';

export const WALKING_ROUTE_PATTERN_ID = 'pinpop-walking-route-footprints';
export const WALKING_ROUTE_PATTERN_URL = '/map-routes/walking-footprints.png';
export const WALKING_ROUTE_PATTERN_PIXEL_RATIO = 2;

export const WALKING_ROUTE_GROUND_PAINT: LineLayerSpecification['paint'] = {
  'line-color': '#CFB897',
  'line-opacity': 1,
  'line-width': ['interpolate', ['linear'], ['zoom'], 10, 8, 16, 14],
};

// Place rigid icons along the line instead of warping a texture around joins
// and end caps. Each footprint keeps its original proportions.
export const WALKING_ROUTE_FOOTPRINT_LAYOUT: SymbolLayerSpecification['layout'] = {
  'symbol-placement': 'line',
  'symbol-spacing': ['interpolate', ['linear'], ['zoom'], 10, 16, 16, 32],
  'icon-image': WALKING_ROUTE_PATTERN_ID,
  'icon-size': ['interpolate', ['linear'], ['zoom'], 10, 0.5, 16, 1],
  'icon-rotation-alignment': 'map',
  'icon-pitch-alignment': 'viewport',
  'icon-keep-upright': false,
  'icon-allow-overlap': true,
  'icon-ignore-placement': true,
};

export const WALKING_ROUTE_FOOTPRINT_PAINT: SymbolLayerSpecification['paint'] = {
  'icon-opacity': 1,
};

/** Static artwork belongs to the map, not to a private route or its generation.
 * Completion re-syncs current state so clearing/replacing a route during a load
 * cannot revive old geometry. Cached bytes also survive a style replacement.
 * A failed load blocks only the generation that observed it; a later explicit
 * route may try again without creating an automatic retry loop.
 */
export function createWebWalkingRoutePattern(options: {
  readonly map: Pick<Map, 'loadImage' | 'hasImage' | 'addImage'>;
  readonly isCurrent: () => boolean;
  readonly onChange: () => void;
}) {
  let image: Awaited<ReturnType<Map['loadImage']>>['data'] | null = null;
  let loading = false;
  let generation: number | null = null;
  let failedGeneration: number | null = null;

  return {
    prepare: (mutate: ProviderOverlayMutationRunner, routeGeneration: number): boolean => {
      if (!options.isCurrent()) return false;
      generation = routeGeneration;
      if (failedGeneration === generation) throw new Error('Walking route artwork unavailable');
      failedGeneration = null;
      if (options.map.hasImage(WALKING_ROUTE_PATTERN_ID)) return true;
      if (image !== null) {
        const loadedImage = image;
        return mutate(() =>
          options.map.addImage(WALKING_ROUTE_PATTERN_ID, loadedImage, {
            pixelRatio: WALKING_ROUTE_PATTERN_PIXEL_RATIO,
          }),
        );
      }
      if (!loading) {
        loading = true;
        void options.map.loadImage(WALKING_ROUTE_PATTERN_URL).then(
          (result) => {
            if (!options.isCurrent()) return;
            image = result.data;
            loading = false;
            options.onChange();
          },
          () => {
            if (!options.isCurrent()) return;
            failedGeneration = generation;
            loading = false;
            options.onChange();
          },
        );
      }
      return false;
    },
  };
}
