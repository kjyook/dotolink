import { SAVED_PLACE_CATEGORY_IMAGES } from './saved-place-category-images';
import { useEffect, useMemo, useRef, useState, type RefObject } from 'react';
import { Image } from 'react-native';
import {
  GeoJSONSource,
  Images,
  Layer,
  type CameraRef,
  type GeoJSONSourceRef,
} from '@maplibre/maplibre-react-native';
import type { SavedPlaceMapPreviewCollection } from '@pinpop/shared/saved-place-map-preview';
import { nativeLightTokens } from '@pinpop/design-system/native';
import {
  createSavedPlaceMarkerImages,
  SAVED_PLACE_MARKER_ASSET,
  SAVED_PLACE_MARKER_OFFSET,
} from './saved-place-marker-asset';

export const SAVED_PLACE_MAP_SOURCE_ID = 'pinpop-saved-place-map-preview';
export const SAVED_PLACE_MAP_CLUSTER_RADIUS = 56;
export const SAVED_PLACE_MAP_CLUSTER_MAX_ZOOM = 14;
export const SAVED_PLACE_MAP_PIN_MIN_ZOOM = 15;
export const SAVED_PLACE_MAP_LABEL_MIN_ZOOM = 17;
const EMPTY = { type: 'FeatureCollection', features: [] } as const;

export function savedPlaceLabelExpression(collection: SavedPlaceMapPreviewCollection | null) {
  // The iOS NSExpression bridge cannot round-trip nested literal dictionaries
  // inside formatted sections. Flat match arms retain the private lookup while
  // keeping names and categories out of the GeoJSON source on both platforms.
  const ids = collection?.mapPinCardIds ?? [];
  const name =
    ids.length === 0
      ? ''
      : [
          'match',
          ['get', 'cardId'],
          ...ids.flatMap((id) => [id, collection?.previewByCardId.get(id)?.displayName ?? '']),
          '',
        ];
  const icon =
    ids.length === 0
      ? 'saved-place-category-OTHER'
      : [
          'match',
          ['get', 'cardId'],
          ...ids.flatMap((id) => [
            id,
            `saved-place-category-${collection?.previewByCardId.get(id)?.libraryCategory ?? 'OTHER'}`,
          ]),
          'saved-place-category-OTHER',
        ];
  return ['format', ['image', icon], {}, ' ', {}, name, {}] as const;
}

export function SavedPlaceMapLayers({
  collection,
  camera,
  generation,
  showText,
  zoom,
  onSelect,
  onFailure,
}: {
  readonly collection: SavedPlaceMapPreviewCollection | null;
  readonly camera: RefObject<CameraRef | null>;
  readonly generation: number;
  readonly zoom: RefObject<number>;
  readonly showText: boolean;
  readonly onSelect?: (cardId: string) => void;
  readonly onFailure: () => void;
}) {
  const source = useRef<GeoJSONSourceRef>(null);
  const identity = useRef({ collection, generation });
  identity.current = { collection, generation };
  useEffect(
    () => () => {
      identity.current = { collection: null, generation: -1 };
    },
    [],
  );
  const images = useMemo(() => createSavedPlaceMarkerImages(Image.resolveAssetSource), []);
  const registration = `saved-place-marker-${generation}`;
  const labelRegistration = `${registration}-categories`;
  const categoryImages = useMemo(
    () =>
      Object.fromEntries(
        Object.entries(SAVED_PLACE_CATEGORY_IMAGES).map(([category, uri]) => [
          `saved-place-category-${category}`,
          { source: { uri, width: 40, height: 40, scale: 2 }, sdf: false },
        ]),
      ),
    [],
  );
  const [readyLabels, setReadyLabels] = useState<string | null>(null);
  const [readyRegistration, setReadyRegistration] = useState<string | null>(null);
  const data = useMemo(() => collection?.geoJson ?? EMPTY, [collection]);
  const textField = useMemo(() => savedPlaceLabelExpression(collection), [collection]);
  return (
    <>
      <Images
        images={images}
        registrationId={registration}
        onImageRegistration={({ nativeEvent }) => {
          if (
            nativeEvent.registrationId !== registration ||
            identity.current.generation !== generation
          )
            return;
          if (nativeEvent.status === 'ready' && nativeEvent.requestedImageCount === 1)
            setReadyRegistration(registration);
          else onFailure();
        }}
      />
      {showText ? (
        <Images
          images={categoryImages}
          registrationId={labelRegistration}
          onImageRegistration={({ nativeEvent }) => {
            if (
              nativeEvent.registrationId !== labelRegistration ||
              identity.current.generation !== generation
            )
              return;
            if (nativeEvent.status === 'ready' && nativeEvent.requestedImageCount === 5)
              setReadyLabels(labelRegistration);
            else onFailure();
          }}
        />
      ) : null}
      <GeoJSONSource
        ref={source}
        id={SAVED_PLACE_MAP_SOURCE_ID}
        data={data as unknown as GeoJSON.FeatureCollection}
        cluster
        clusterRadius={SAVED_PLACE_MAP_CLUSTER_RADIUS}
        clusterMaxZoom={SAVED_PLACE_MAP_CLUSTER_MAX_ZOOM}
        hitbox={{ top: 28, bottom: 28, left: 28, right: 28 }}
        onPress={async (event) => {
          event.stopPropagation();
          const feature = event.nativeEvent.features[0];
          if (feature?.geometry.type !== 'Point') return;
          const owner = identity.current;
          const clusterId = feature.properties?.cluster_id;
          if (typeof clusterId === 'number') {
            try {
              const zoom = await source.current?.getClusterExpansionZoom(clusterId);
              if (zoom === undefined || identity.current !== owner) return;
              camera.current?.easeTo({
                center: feature.geometry.coordinates as [number, number],
                zoom,
                duration: 0,
              });
            } catch {
              /* A replaced style or cleared collection owns no camera action. */
            }
            return;
          }
          if (zoom.current < 15) {
            camera.current?.easeTo({
              center: feature.geometry.coordinates as [number, number],
              zoom: 15,
              duration: 0,
            });
            return;
          }
          const cardId = feature.properties?.cardId;
          if (typeof cardId === 'string' && owner.collection?.previewByCardId.has(cardId))
            onSelect?.(cardId);
        }}
      >
        <Layer
          key="pinpop-saved-place-cluster"
          id="pinpop-saved-place-cluster"
          type="circle"
          maxzoom={15}
          paint={{
            'circle-radius': ['step', ['coalesce', ['get', 'point_count'], 1], 22, 10, 25, 50, 28],
            'circle-color': nativeLightTokens.color.categoryCafeFill,
            'circle-opacity': 0.9,
            'circle-stroke-color': nativeLightTokens.color.categoryCafeInk,
            'circle-stroke-width': 2,
          }}
        />
        {showText ? (
          <Layer
            key="pinpop-saved-place-count"
            id="pinpop-saved-place-count"
            type="symbol"
            maxzoom={15}
            layout={{
              'text-field': [
                'case',
                ['has', 'point_count'],
                ['to-string', ['get', 'point_count_abbreviated']],
                '1',
              ],
              'text-font': ['Noto Sans Bold'],
              'text-size': 16,
              'text-allow-overlap': true,
              'text-ignore-placement': true,
            }}
            paint={{ 'text-color': nativeLightTokens.color.categoryCafeInk }}
          />
        ) : null}
        <Layer
          key="pinpop-saved-place-hit"
          id="pinpop-saved-place-hit"
          type="circle"
          minzoom={15}
          paint={{
            'circle-radius': 28,
            'circle-translate': [0, -12],
            'circle-translate-anchor': 'viewport',
            'circle-opacity': 0.01,
          }}
        />
        {readyRegistration === registration ? (
          <Layer
            key="pinpop-saved-place-symbol"
            id="pinpop-saved-place-symbol"
            type="symbol"
            minzoom={15}
            layout={{
              'icon-image': SAVED_PLACE_MARKER_ASSET.logicalId,
              'icon-size': 0.48,
              'icon-anchor': 'center',
              'icon-offset': SAVED_PLACE_MARKER_OFFSET,
              'icon-allow-overlap': true,
              'icon-ignore-placement': true,
            }}
          />
        ) : null}
        {showText && readyLabels === labelRegistration ? (
          <Layer
            key="pinpop-saved-place-label"
            id="pinpop-saved-place-label"
            type="symbol"
            minzoom={17}
            layout={{
              'text-field': textField as never,
              'text-font': ['Noto Sans Bold'],
              'text-size': 13,
              'text-anchor': 'center',
              'text-offset': [0, -3.45],
              'text-max-width': 14,
              'text-line-height': 1.1,
              'text-padding': 3,
              'text-allow-overlap': false,
            }}
            paint={{
              'text-color': nativeLightTokens.color.headerContent,
              'text-halo-color': nativeLightTokens.color.surface,
              'text-halo-width': 2,
            }}
          />
        ) : null}
      </GeoJSONSource>
    </>
  );
}
