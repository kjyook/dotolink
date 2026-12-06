import type { CameraRef } from '@maplibre/maplibre-react-native';
import type { SavedPlaceMapPreviewCollection } from '@pinpop/shared/saved-place-map-preview';

/** Public intent contains identity and layout only; coordinates stay in this adapter. */
export interface NativeSavedPlaceListFocusIntent {
  readonly id: number;
  readonly cardId: string;
  readonly principalEpoch: number;
  readonly traversalGeneration: number;
}
export interface NativeSavedPlaceListFocusPresentation {
  readonly intent: NativeSavedPlaceListFocusIntent | null;
  readonly summaryHeight: number | null;
  readonly presentationReady?: boolean;
  readonly isCurrent: (intent: NativeSavedPlaceListFocusIntent) => boolean;
}
export type NativeSavedPlaceMapContentInset = Readonly<{
  top: number;
  right: number;
  bottom: number;
  left: number;
}>;
interface FocusInput {
  readonly presentation?: NativeSavedPlaceListFocusPresentation;
  readonly collection: SavedPlaceMapPreviewCollection | null;
  readonly camera: Pick<CameraRef, 'flyTo'> | null;
  readonly viewport: Readonly<{ width: number; height: number }>;
  readonly active: boolean;
  readonly ready: boolean;
  readonly routePadding: NativeSavedPlaceMapContentInset | null;
  readonly routeCameraOwnsInset: boolean;
  readonly onCameraMoved?: () => void;
  readonly currentZoom: number;
  readonly minimumZoom: number;
  readonly reduceMotion: boolean;
}
export const EMPTY_NATIVE_SAVED_PLACE_MAP_INSET: NativeSavedPlaceMapContentInset = {
  top: 0,
  right: 0,
  bottom: 0,
  left: 0,
};

/** The list inset is shared by the map or, during a route, its camera command. */
export function getNativeSavedPlaceListFocusContentInset(
  input: FocusInput,
): NativeSavedPlaceMapContentInset | null {
  const presentation = input.presentation;
  const intent = presentation?.intent;
  const height = presentation?.summaryHeight;
  if (
    !intent ||
    !input.active ||
    !input.ready ||
    !presentation.isCurrent(intent) ||
    input.collection?.dispositionByCardId.get(intent.cardId) !== 'MAP_PIN' ||
    !input.collection.previewByCardId.has(intent.cardId) ||
    height == null ||
    !Number.isFinite(height) ||
    height <= 0
  )
    return null;
  const padding = {
    top: Math.max(16, input.routePadding?.top ?? 0),
    right: Math.max(16, input.routePadding?.right ?? 0),
    bottom: Math.max(height + 16, input.routePadding?.bottom ?? 0),
    left: Math.max(16, input.routePadding?.left ?? 0),
  };
  if (
    !Number.isFinite(input.viewport.width) ||
    !Number.isFinite(input.viewport.height) ||
    input.viewport.width <= padding.left + padding.right ||
    input.viewport.height <= padding.top + padding.bottom
  )
    return null;
  return padding;
}

/** One adapter per mounted renderer. Mount consumes the old intent, never replays it. */
export function createNativeSavedPlaceListFocusAdapter(initialIntentId: number) {
  let latest = initialIntentId;
  let consumed = initialIntentId;
  let disposed = false;
  return {
    update(input: FocusInput): void {
      if (disposed) return;
      const intent = input.presentation?.intent;
      if (!intent) {
        consumed = Math.max(consumed, latest);
        return;
      }
      if (intent.id < latest) return;
      latest = intent.id;
      if (!input.active || !input.presentation?.isCurrent(intent)) {
        consumed = Math.max(consumed, intent.id);
        return;
      }
      if (consumed >= intent.id || input.presentation.presentationReady === false) return;
      const collection = input.collection;
      const point = collection?.geoJson.features.find(
        (feature) => feature.properties.cardId === intent.cardId,
      );
      if (
        collection?.dispositionByCardId.get(intent.cardId) !== 'MAP_PIN' ||
        !collection.previewByCardId.has(intent.cardId) ||
        !point
      ) {
        consumed = intent.id;
        return;
      }
      const [longitude, latitude] = point.geometry.coordinates;
      if (
        !Number.isFinite(longitude) ||
        !Number.isFinite(latitude) ||
        Math.abs(longitude) > 180 ||
        Math.abs(latitude) > 90 ||
        !Number.isFinite(input.currentZoom)
      ) {
        consumed = intent.id;
        return;
      }
      const inset = getNativeSavedPlaceListFocusContentInset(input);
      if (!inset || !input.camera) return;
      if (!input.presentation.isCurrent(intent)) {
        consumed = intent.id;
        return;
      }
      consumed = intent.id;
      input.camera.flyTo({
        center: [longitude, latitude],
        zoom: Math.max(input.currentZoom, input.minimumZoom),
        // Route framing leaves Map.contentInset empty; otherwise the native
        // bridge adds the live list inset to this camera command.
        padding: input.routeCameraOwnsInset ? inset : EMPTY_NATIVE_SAVED_PLACE_MAP_INSET,
        duration: input.reduceMotion ? 0 : 850,
      });
      input.onCameraMoved?.();
    },
    dispose(): void {
      disposed = true;
    },
  };
}
