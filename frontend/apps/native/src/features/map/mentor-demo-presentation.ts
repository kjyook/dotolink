import {
  MENTOR_DEMO_MAP_ASSET_PROVENANCE,
  MENTOR_DEMO_MAP_METADATA_PROFILE,
  MENTOR_DEMO_MAP_RASTER_FORMAT,
  MOCK_POI_BUILDING_FIXTURES,
  type MentorDemoMapAssetManifest,
  type MentorDemoMapPinPresentation,
  type MentorDemoMapSelectionState,
} from '@pinpop/shared';

import favoriteAcorn from '../../../assets/map-theme/pinpop-favorite-acorn-painted-v3.png';
import defaultPlaceholder from '../../../assets/map-theme/default-placeholder.png';

export const NATIVE_MENTOR_DEMO_SELECTED_THUMBNAIL_ID = 'mentor-demo-selected-acorn';
export const NATIVE_MENTOR_DEMO_PLACEHOLDER_ID = 'mentor-demo-default-placeholder';
export const NATIVE_MENTOR_DEMO_FAVORITE_FILENAME = 'pinpop-favorite-acorn-painted-v3.png';
export const NATIVE_MENTOR_DEMO_PLACEHOLDER_FILENAME = 'default-placeholder.png';

export const NATIVE_MENTOR_DEMO_FAVORITE_MODULE = favoriteAcorn;
export const NATIVE_MENTOR_DEMO_PLACEHOLDER_MODULE = defaultPlaceholder;

export const NATIVE_MENTOR_DEMO_MAP_ASSET_MANIFEST: MentorDemoMapAssetManifest = {
  schemaVersion: 1,
  provenance: MENTOR_DEMO_MAP_ASSET_PROVENANCE,
  ownerGenerationAttested: true,
  metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
  assets: [
    {
      schemaVersion: 1,
      assetId: NATIVE_MENTOR_DEMO_SELECTED_THUMBNAIL_ID,
      role: 'selected-place-thumbnail',
      provenance: MENTOR_DEMO_MAP_ASSET_PROVENANCE,
      repositoryPath: `map-theme/${NATIVE_MENTOR_DEMO_FAVORITE_FILENAME}`,
      format: MENTOR_DEMO_MAP_RASTER_FORMAT,
      metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
      decorative: true,
    },
    {
      schemaVersion: 1,
      assetId: NATIVE_MENTOR_DEMO_PLACEHOLDER_ID,
      role: 'shared-placeholder',
      provenance: MENTOR_DEMO_MAP_ASSET_PROVENANCE,
      repositoryPath: `map-theme/${NATIVE_MENTOR_DEMO_PLACEHOLDER_FILENAME}`,
      format: MENTOR_DEMO_MAP_RASTER_FORMAT,
      metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
      decorative: true,
    },
  ],
};

export const NATIVE_MENTOR_DEMO_PINS: readonly MentorDemoMapPinPresentation[] =
  MOCK_POI_BUILDING_FIXTURES.map((fixture) => ({
    schemaVersion: 1,
    pinId: fixture.id,
    displayName: fixture.name,
    origin: 'repository-synthetic',
    markerKind: 'platform-primitive',
    anchor: fixture.anchor,
    thumbnailAssetId: NATIVE_MENTOR_DEMO_SELECTED_THUMBNAIL_ID,
  }));

export const INITIAL_NATIVE_MENTOR_DEMO_SELECTION: MentorDemoMapSelectionState = {
  kind: 'map',
  selectedPinId: null,
  returnFocusPinId: null,
};

export function findNativeMentorDemoPin(pinId: string): MentorDemoMapPinPresentation | null {
  return NATIVE_MENTOR_DEMO_PINS.find((pin) => pin.pinId === pinId) ?? null;
}

export function selectNativeMentorDemoPin(
  pinId: string,
): Extract<MentorDemoMapSelectionState, { readonly kind: 'candidate' }> {
  const pin = findNativeMentorDemoPin(pinId);
  if (pin === null) throw new Error('Unknown mentor demo pin.');
  return { kind: 'candidate', selectedPinId: pin.pinId, returnFocusPinId: pin.pinId };
}

export function returnNativeMentorDemoSelectionToMap(
  state: MentorDemoMapSelectionState,
): Extract<MentorDemoMapSelectionState, { readonly kind: 'map' }> {
  if (state.kind !== 'candidate') return state;
  return {
    kind: 'map',
    selectedPinId: state.selectedPinId,
    returnFocusPinId: state.returnFocusPinId,
  };
}

export function consumeNativeMentorDemoReturnFocus(
  state: MentorDemoMapSelectionState,
): MentorDemoMapSelectionState {
  return state.kind === 'map' && state.returnFocusPinId !== null
    ? { ...state, returnFocusPinId: null }
    : state;
}
