import type { WebV3CartographyAssetRegistryEntry } from './web-v3-cartography-assets';
import type { SavedPlaceMapPreviewLibraryCategory } from '@pinpop/shared/saved-place-map-preview';

/** Owner-selected #27 Sage Forest, separate from the historical theme manifest. */
export const SAVED_PLACE_MARKER_ASSET: WebV3CartographyAssetRegistryEntry = Object.freeze({
  logicalId: 'pinpop-saved-place-sage-forest',
  role: 'favorite-marker',
  filename: 'sage-forest.png',
  url: '/map-markers/sage-forest.png',
  width: 1254,
  height: 1254,
  encodedBytes: 1237036,
  sha256: '6f8b04a5af16f4bb34f865b9173dc6d99a5931798d4a7ee30d02220c6ef797cb',
  // An 80px logical canvas gives 34px visible art at the current 0.48 scale.
  pixelRatio: 1254 / 80,
});

// Align the painted tip at (627, 1171), not the bitmap edge, with the coordinate.
export const SAVED_PLACE_MARKER_OFFSET: [number, number] = [
  0,
  (1254 - 1171) / SAVED_PLACE_MARKER_ASSET.pixelRatio,
];

interface SavedPlaceCategoryMarker {
  readonly asset: WebV3CartographyAssetRegistryEntry;
  readonly offset: [number, number];
}

const savedPlaceMarker: SavedPlaceCategoryMarker = Object.freeze({
  asset: SAVED_PLACE_MARKER_ASSET,
  offset: SAVED_PLACE_MARKER_OFFSET,
});

/** All place categories share #27 Sage Forest; category metadata stays intact. */
export const SAVED_PLACE_CATEGORY_MARKERS: Readonly<
  Record<SavedPlaceMapPreviewLibraryCategory, SavedPlaceCategoryMarker>
> = Object.freeze({
  CAFE: savedPlaceMarker,
  FOOD: savedPlaceMarker,
  EXHIBITION: savedPlaceMarker,
  POPUP: savedPlaceMarker,
  OTHER: savedPlaceMarker,
});

export const SAVED_PLACE_MARKER_ASSETS: readonly WebV3CartographyAssetRegistryEntry[] =
  Object.freeze([SAVED_PLACE_MARKER_ASSET]);

export function resolveSavedPlaceCategoryMarker(
  category: string | undefined,
): SavedPlaceCategoryMarker {
  switch (category) {
    case 'CAFE':
    case 'FOOD':
    case 'EXHIBITION':
    case 'POPUP':
      return SAVED_PLACE_CATEGORY_MARKERS[category];
    default:
      return SAVED_PLACE_CATEGORY_MARKERS.OTHER;
  }
}
