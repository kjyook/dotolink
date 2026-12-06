import image from '../../../assets/map-theme/pinpop-saved-place-acorn-round-badge.png';
import type { ImageSourcePropType } from 'react-native';

export const SAVED_PLACE_MARKER_ASSET = Object.freeze({
  logicalId: 'pinpop-saved-place-round-badge',
  width: 1254,
  height: 1254,
  encodedBytes: 908843,
  sha256: '61ce5e053c539cecd51ef94d6569b1d2993d437d8c09048c452ee2f78a1fdb8b',
  pixelRatio: 1254 / 80,
});
export const SAVED_PLACE_MARKER_MODULE = image;
export const SAVED_PLACE_MARKER_OFFSET: [number, number] = [0, 0];
export function createSavedPlaceMarkerImages(
  resolve: (asset: ImageSourcePropType) => { uri: string },
) {
  const { logicalId, width, height, pixelRatio } = SAVED_PLACE_MARKER_ASSET;
  return {
    [logicalId]: {
      source: { uri: resolve(image).uri, width, height, scale: pixelRatio },
      sdf: false,
    },
  };
}
