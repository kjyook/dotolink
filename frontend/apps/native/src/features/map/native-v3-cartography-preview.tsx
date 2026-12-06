import {
  Camera,
  GeoJSONSource,
  Images,
  Layer,
  Map as MapLibreMap,
  Marker,
  type CameraRef,
  type LayerProps,
} from '@maplibre/maplibre-react-native';
import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  mapMentorDemoUrbanRailwayRuntimeStyleTheme,
  projectMapThemeRuntimeStyle,
  type MapVisualStyleDocument,
} from '@pinpop/shared';
import { useEffect, useMemo, useRef, useState, type RefObject } from 'react';
import { Image, ScrollView, StyleSheet, View } from 'react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Button, Surface, Text } from '../../components/ui';
import {
  createNativeUserApprovedThemeImages,
  selectNativeUserApprovedThemeAssets,
} from './native-user-approved-theme-assets';
import {
  applyNativeUserApprovedTheme,
  type NativeUserApprovedThemeLayer,
  type NativeUserApprovedThemeLayerPlan,
} from './native-user-approved-theme-style';
import {
  NATIVE_MAPTILER_PLANET_V4_PROVENANCE,
  NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS,
} from './native-maptiler-runtime-style-capabilities';
import {
  createNativeV3ImageRegistrationGate,
  createNativeV3RegistrationId,
} from './native-v3-image-registration';
import { FavoriteMarkerControl, LocalMapCanvas } from './local-map-canvas';
import { NATIVE_MENTOR_DEMO_PINS } from './mentor-demo-presentation';
import {
  createNativeMapInitialViewState,
  createNativeMapPresentation,
  createNativeMapViewProps,
} from './native-map-model';
import {
  NATIVE_USER_LOCATION_SQUIRREL_LAYER_ID,
  NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT,
  NATIVE_USER_LOCATION_SQUIRREL_MANIFEST,
  createNativeUserLocationImageRegistrationGate,
  createNativeUserLocationRegistrationId,
  createNativeUserLocationSquirrelImages,
  hasNativeUserLocationSquirrelImage,
} from './native-user-location-asset';
import { NativeUserLocationPresentation } from './native-user-location-presentation';
import type {
  NativeUserLocationPhase,
  NativeUserLocationSnapshot,
} from './native-user-location-session';

const V3_PREVIEW_SOURCE_ID = 'pinpop-native-v3-preview-fixture';
const PREVIEW_SELECTED_FAVORITE_PIN_ID = 'synthetic-seoul-cafe-01';

const PREVIEW_LAYER_IDS = Object.freeze({
  background: 'pinpop-native-v3-preview-background',
  water: 'pinpop-native-v3-preview-water',
  vegetation: 'pinpop-native-v3-preview-vegetation',
  building: 'pinpop-native-v3-preview-building',
  road: 'pinpop-native-v3-preview-road',
  pathway: 'pinpop-native-v3-preview-pathway',
  waterway: 'pinpop-native-v3-preview-waterway',
  poi: 'pinpop-native-v3-preview-poi',
  transitSymbol: 'pinpop-native-v3-preview-transit-symbol',
  transitLine: 'pinpop-native-v3-preview-transit-line',
  providerLabel: 'pinpop-native-v3-preview-provider-label',
});

const PREVIEW_SYNTHETIC_SOURCE_ID = 'repository-synthetic-maptiler-planet-v4';

/**
 * A provider-blocked MapTiler Planet v4-shaped style. It exists only to drive
 * the Shared semantic mapper and production Native operation interpreter; the
 * preview renders repository GeoJSON below and never mounts this vector URL.
 */
const PREVIEW_SYNTHETIC_STYLE: MapVisualStyleDocument = {
  version: 8,
  sources: {
    [PREVIEW_SYNTHETIC_SOURCE_ID]: {
      type: 'vector',
      tiles: ['https://provider-blocked.invalid/{z}/{x}/{y}.pbf'],
    },
  },
  layers: [
    {
      id: PREVIEW_LAYER_IDS.background,
      type: 'background',
      paint: { 'background-opacity': 1 },
    },
    {
      id: PREVIEW_LAYER_IDS.water,
      type: 'fill',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'water',
      filter: ['all', ['==', '$type', 'Polygon'], ['in', 'class', 'lake', 'pond']],
      paint: { 'fill-opacity': 1 },
    },
    {
      id: PREVIEW_LAYER_IDS.vegetation,
      type: 'fill',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'grass',
      paint: { 'fill-opacity': 1 },
    },
    {
      id: PREVIEW_LAYER_IDS.pathway,
      type: 'line',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'pathway',
      paint: { 'line-width': 3 },
    },
    {
      id: PREVIEW_LAYER_IDS.building,
      type: 'fill',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'building',
      paint: { 'fill-opacity': 1 },
    },
    {
      id: PREVIEW_LAYER_IDS.road,
      type: 'line',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'road',
      filter: ['all', ['==', '$type', 'LineString'], ['in', 'class', 'primary', 'secondary']],
      paint: { 'line-width': 10 },
    },
    {
      id: PREVIEW_LAYER_IDS.waterway,
      type: 'line',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'waterway',
      filter: ['all', ['==', '$type', 'LineString'], ['in', 'class', 'river', 'stream']],
      paint: { 'line-width': 7 },
    },
    {
      id: PREVIEW_LAYER_IDS.poi,
      type: 'symbol',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'poi_tourism',
      layout: {
        'text-field': ['get', 'name'],
        'text-size': 12,
        'icon-size': 0.9,
      },
    },
    {
      id: PREVIEW_LAYER_IDS.transitSymbol,
      type: 'symbol',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'poi_station',
      layout: { 'text-field': ['get', 'name'], 'text-size': 12, 'icon-size': 0.7 },
    },
    {
      id: PREVIEW_LAYER_IDS.transitLine,
      type: 'line',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'subway',
      filter: ['all', ['==', '$type', 'LineString'], ['in', 'class', 'rail', 'tram']],
      paint: { 'line-width': 8 },
    },
    {
      id: PREVIEW_LAYER_IDS.providerLabel,
      type: 'symbol',
      source: PREVIEW_SYNTHETIC_SOURCE_ID,
      'source-layer': 'water_label',
      layout: { 'text-field': ['get', 'name'], 'text-size': 11 },
    },
  ],
};

type PreviewLayer = MapVisualStyleDocument['layers'][number];

type PreviewPreparation =
  | {
      readonly kind: 'resolved';
      readonly layers: Readonly<Record<string, PreviewLayer>>;
      readonly assets: ReturnType<typeof selectNativeUserApprovedThemeAssets> & {
        readonly kind: 'resolved';
      };
      readonly themeLayers: readonly NativeUserApprovedThemeLayer[];
      readonly plan: NativeUserApprovedThemeLayerPlan;
    }
  | { readonly kind: 'rejected' };

function preparePreview(): PreviewPreparation {
  const projection = projectMapThemeRuntimeStyle(PREVIEW_SYNTHETIC_STYLE);

  if (projection.kind !== 'projected') {
    return { kind: 'rejected' };
  }

  const mapped = mapMentorDemoUrbanRailwayRuntimeStyleTheme({
    styleProjection: projection.styleProjection,
    vectorSourceCapabilities: [
      {
        sourceId: PREVIEW_SYNTHETIC_SOURCE_ID,
        sourceType: 'vector',
        status: 'COMPLETE',
        sourceLayers: NATIVE_MAPTILER_PLANET_V4_SOURCE_LAYERS,
        provenance: NATIVE_MAPTILER_PLANET_V4_PROVENANCE,
      },
    ],
  });

  if (mapped.kind !== 'mapped') {
    return { kind: 'rejected' };
  }

  const applied = applyNativeUserApprovedTheme(PREVIEW_SYNTHETIC_STYLE, mapped);
  const assets = selectNativeUserApprovedThemeAssets(mapped.activeCartographyAssets);

  if (applied.kind !== 'applied' || assets.kind !== 'resolved') {
    return { kind: 'rejected' };
  }

  const layers = Object.fromEntries(applied.style.layers.map((layer) => [layer.id, layer]));

  if (
    Object.values(PREVIEW_LAYER_IDS).some((layerId) => layers[layerId] === undefined) ||
    applied.plan.layers.length === 0
  ) {
    return { kind: 'rejected' };
  }

  return {
    kind: 'resolved',
    layers: Object.freeze(layers),
    assets,
    themeLayers: applied.plan.layers,
    plan: applied.plan,
  };
}

const PREVIEW_PREPARATION = preparePreview();

function previewFilter(layer: NativeUserApprovedThemeLayer): unknown {
  const sourceLayer = layer['source-layer'];
  if (sourceLayer === undefined) return layer.filter;
  const fixtureSourceLayer = ['==', ['get', 'previewSourceLayer'], sourceLayer];
  return layer.filter === undefined
    ? fixtureSourceLayer
    : ['all', fixtureSourceLayer, layer.filter];
}

function previewLayout(
  layer: NativeUserApprovedThemeLayer,
): Readonly<Record<string, unknown>> | undefined {
  if (layer.type !== 'symbol' || layer.layout === undefined) return layer.layout;

  // The zero-network fixture has no glyph endpoint. It preserves the exact
  // production station icon properties and strips only glyph-backed text keys.
  // Dynamic MLRN layers require uniform icon padding as four explicit sides on
  // Android, while the full production style correctly keeps the scalar recipe.
  return Object.freeze(
    Object.fromEntries(
      Object.entries(layer.layout)
        .filter(([property]) => !property.startsWith('text-'))
        .map(([property, value]) =>
          property === 'icon-padding' && typeof value === 'number'
            ? [property, [value, value, value, value]]
            : [property, value],
        ),
    ),
  );
}

function previewLayerProps(
  layer: NativeUserApprovedThemeLayer,
  previousLayer: NativeUserApprovedThemeLayer | undefined,
): LayerProps {
  // W3's renderer guard deliberately targets these two exact layer IDs.
  // The offline preview must exercise the same branch as the product map.
  const previewId = (id: string) =>
    id === 'pinpop-theme-subway-track' || id === 'pinpop-theme-railway-track'
      ? id
      : `preview-${id}`;
  return {
    id: previewId(layer.id),
    type: layer.type,
    afterId: previousLayer === undefined ? undefined : previewId(previousLayer.id),
    minzoom: layer.minzoom,
    filter: previewFilter(layer),
    layout: previewLayout(layer),
    paint: layer.paint,
  } as LayerProps;
}

const previewStyles = StyleSheet.create({
  fallbackBanner: {
    left: nativeLightTokens.spacing.lg,
    position: 'absolute',
    right: nativeLightTokens.spacing.lg,
    top: nativeLightTokens.spacing.lg,
  },
  fallbackCard: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.sm,
    padding: nativeLightTokens.spacing.lg,
  },
  header: {
    borderBottomColor: nativeLightTokens.color.borderSubtle,
    borderBottomWidth: 1,
    gap: nativeLightTokens.spacing.sm,
    padding: nativeLightTokens.spacing.lg,
  },
  map: {
    flex: 1,
    minHeight: 480,
    overflow: 'hidden',
  },
  previewControls: {
    flexDirection: 'row',
    gap: nativeLightTokens.spacing.sm,
    paddingRight: nativeLightTokens.spacing.lg,
  },
  previewControlScroller: { flexGrow: 0 },
  root: {
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
  },
  status: {
    left: nativeLightTokens.spacing.lg,
    position: 'absolute',
    top: nativeLightTokens.spacing.lg,
  },
  statusPill: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 1,
    paddingHorizontal: nativeLightTokens.spacing.md,
    paddingVertical: nativeLightTokens.spacing.xs,
  },
});

function syntheticUserLocationSnapshot(phase: NativeUserLocationPhase): NativeUserLocationSnapshot {
  const permission =
    phase === 'visible' || phase === 'granted-waiting-fix'
      ? 'granted'
      : phase === 'denied-settings-required'
        ? 'denied-settings-required'
        : phase === 'restricted-settings-required'
          ? 'restricted-settings-required'
          : phase === 'service-unavailable'
            ? 'service-unavailable'
            : phase === 'unknown' || phase === 'background' || phase === 'unmounted'
              ? 'unknown'
              : 'requestable';

  return Object.freeze({
    focusRequestId: 0,
    entryEpoch: 1,
    phase,
    permission,
    shouldMountUserLocation: permission === 'granted',
    shouldRenderSquirrel: phase === 'visible',
  });
}

const PREVIEW_FIXTURE = {
  type: 'FeatureCollection',
  features: [
    {
      type: 'Feature',
      properties: { previewSourceLayer: 'water', fixture: 'lake' },
      geometry: {
        type: 'Polygon',
        coordinates: [
          [
            [126.968, 37.5708],
            [126.9722, 37.5708],
            [126.9728, 37.5734],
            [126.9684, 37.5738],
            [126.968, 37.5708],
          ],
        ],
      },
    },
    {
      type: 'Feature',
      properties: { previewSourceLayer: 'grass', fixture: 'park-converged-to-land' },
      geometry: {
        type: 'Polygon',
        coordinates: [
          [
            [126.982, 37.5704],
            [126.987, 37.5704],
            [126.987, 37.574],
            [126.982, 37.574],
            [126.982, 37.5704],
          ],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'building',
        fixture: 'building-west',
        underground: false,
        layer: 0,
      },
      geometry: {
        type: 'Polygon',
        coordinates: [
          [
            [126.974, 37.567],
            [126.976, 37.567],
            [126.976, 37.5685],
            [126.974, 37.5685],
            [126.974, 37.567],
          ],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'building',
        fixture: 'building-east',
        underground: false,
        layer: 0,
      },
      geometry: {
        type: 'Polygon',
        coordinates: [
          [
            [126.979, 37.5666],
            [126.9815, 37.5666],
            [126.9815, 37.5684],
            [126.979, 37.5684],
            [126.979, 37.5666],
          ],
        ],
      },
    },
    {
      type: 'Feature',
      properties: { previewSourceLayer: 'road', fixture: 'straight', class: 'service', layer: 0 },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.967, 37.565],
          [126.988, 37.565],
        ],
      },
    },
    {
      type: 'Feature',
      properties: { previewSourceLayer: 'road', fixture: 'curve', class: 'minor', layer: 0 },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.969, 37.569],
          [126.973, 37.568],
          [126.977, 37.5692],
          [126.981, 37.5688],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'road',
        fixture: 't-junction',
        class: 'tertiary',
        layer: 0,
      },
      geometry: {
        type: 'MultiLineString',
        coordinates: [
          [
            [126.972, 37.5615],
            [126.972, 37.565],
          ],
          [
            [126.9695, 37.565],
            [126.9745, 37.565],
          ],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'road',
        fixture: 'cross-junction',
        class: 'primary',
        brunnel: 'tunnel',
        layer: 0,
      },
      geometry: {
        type: 'MultiLineString',
        coordinates: [
          [
            [126.982, 37.562],
            [126.982, 37.568],
          ],
          [
            [126.979, 37.565],
            [126.985, 37.565],
          ],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'road',
        fixture: 'roundabout',
        class: 'motorway',
        brunnel: 'bridge',
        layer: 0,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.986, 37.567],
          [126.9872, 37.5676],
          [126.9872, 37.5687],
          [126.986, 37.5693],
          [126.9848, 37.5687],
          [126.9848, 37.5676],
          [126.986, 37.567],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'pathway',
        fixture: 'footway',
        class: 'footway',
        layer: 0,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.968, 37.5635],
          [126.974, 37.5642],
          [126.979, 37.5636],
        ],
      },
    },
    {
      type: 'Feature',
      properties: { previewSourceLayer: 'waterway', fixture: 'stream' },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.9665, 37.5608],
          [126.972, 37.562],
          [126.977, 37.5612],
          [126.982, 37.5622],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'railway',
        fixture: 'railway',
        class: 'rail',
        routeKey: 'seoul-line-1',
        colour: '#004A85',
        priority: 10,
        offset: 0,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.967, 37.573],
          [126.988, 37.573],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'subway',
        fixture: 'rail',
        main: true,
        construction: false,
        service: '',
        colour: '#2F6BB2',
        offset: 1,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.967, 37.575],
          [126.988, 37.575],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'subway',
        fixture: 'subway-curve',
        main: true,
        construction: false,
        service: '',
        colour: '#2F6BB2',
        offset: 2,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.968, 37.5598],
          [126.971, 37.5608],
          [126.974, 37.5636],
          [126.976, 37.5673],
          [126.979, 37.5702],
          [126.984, 37.5715],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'subway',
        fixture: 'subway-cross-a',
        main: true,
        construction: false,
        service: '',
        colour: '#70A648',
        offset: 0,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.968, 37.568],
          [126.989, 37.568],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'subway',
        fixture: 'subway-cross-b',
        main: true,
        construction: false,
        service: '',
        colour: '#C87C20',
        offset: 3,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.977, 37.559],
          [126.977, 37.577],
        ],
      },
    },
    ...([0, 4] as const).map((offset) => ({
      type: 'Feature' as const,
      properties: {
        previewSourceLayer: 'subway',
        fixture: `subway-offset-${offset}`,
        main: true,
        construction: false,
        service: '',
        colour: '#2F6BB2',
        offset,
      },
      geometry: {
        type: 'LineString' as const,
        coordinates: [
          [126.968, 37.562],
          [126.988, 37.562],
        ],
      },
    })),
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'railway',
        fixture: 'railway-curve',
        class: 'rail',
        routeKey: 'seoul-line-3-ilsan',
        colour: '#ED6C00',
        priority: 20,
        offset: 3,
      },
      geometry: {
        type: 'LineString',
        coordinates: [
          [126.965, 37.57],
          [126.97, 37.5696],
          [126.975, 37.5705],
          [126.98, 37.5722],
          [126.987, 37.5727],
          [126.992, 37.572],
        ],
      },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'poi_tourism',
        fixture: 'suppressed-poi',
        name: 'PinPop 명소',
      },
      geometry: { type: 'Point', coordinates: [126.9775, 37.5715] },
    },
    {
      type: 'Feature',
      properties: {
        previewSourceLayer: 'poi_station',
        fixture: 'station',
        class: 'railway',
        subclass: 'subway',
        'name:ko': 'PinPop 역',
      },
      geometry: { type: 'Point', coordinates: [126.982, 37.575] },
    },
  ],
} as const as unknown as GeoJSON.FeatureCollection;

const PREVIEW_USER_LOCATION_SOURCE_ID = 'pinpop-native-current-location-synthetic-fixture';
const PREVIEW_USER_LOCATION_FIXTURE = Object.freeze({
  type: 'FeatureCollection',
  features: [
    {
      type: 'Feature',
      properties: {},
      geometry: { type: 'Point', coordinates: [126.9769, 37.5672] },
    },
  ],
}) as unknown as GeoJSON.FeatureCollection;

interface NativeV3CartographyPreviewProps {
  readonly onExit: () => void;
  readonly showSyntheticUserLocation?: boolean;
}

interface NativeV3PreviewMapProps {
  readonly cameraRef: RefObject<CameraRef | null>;
  readonly failureFixture: boolean;
  readonly onFailure: () => void;
  readonly onFavoriteActivate: (pinId: string) => void;
  readonly selectedFavoritePinId: string | null;
  readonly showSyntheticUserLocation: boolean;
}

const DEVELOPMENT_INVALID_IMAGE_SOURCE = Object.freeze({
  source: Object.freeze({
    uri: 'data:image/png;base64,cGlucG9wLWludGVudGlvbmFsbHktaW52YWxpZA==',
  }),
});

export function requestNativeV3PreviewZoom16(camera: Pick<CameraRef, 'zoomTo'> | null): void {
  camera?.zoomTo(16, { duration: 0 });
}

function NativeV3PreviewMap({
  cameraRef,
  failureFixture,
  onFailure,
  onFavoriteActivate,
  selectedFavoritePinId,
  showSyntheticUserLocation,
}: NativeV3PreviewMapProps) {
  const [ready, setReady] = useState(false);
  const [currentZoom, setCurrentZoom] = useState(13.5);
  const [squirrelReady, setSquirrelReady] = useState(false);
  const updateZoom = (event: { readonly nativeEvent: { readonly zoom: number } }) => {
    const next = event.nativeEvent.zoom;
    if (Number.isFinite(next))
      setCurrentZoom((previous) => (Math.abs(previous - next) >= 0.01 ? next : previous));
  };
  const registrationId = createNativeV3RegistrationId(failureFixture ? 1 : 0);
  const images = useMemo(() => {
    if (PREVIEW_PREPARATION.kind !== 'resolved') {
      return {};
    }

    const resolved = createNativeUserApprovedThemeImages(
      PREVIEW_PREPARATION.assets.entries,
      Image.resolveAssetSource,
    );

    if (!failureFixture) {
      return resolved;
    }

    const firstImageId = Object.keys(resolved)[0];
    return firstImageId === undefined
      ? resolved
      : Object.freeze({ ...resolved, [firstImageId]: DEVELOPMENT_INVALID_IMAGE_SOURCE });
  }, [failureFixture]);
  const gate = useMemo(
    () =>
      registrationId == null
        ? null
        : createNativeV3ImageRegistrationGate({
            registrationId,
            requestedImageCount: Object.keys(images).length,
            isCurrent: () => true,
            onReady: () => setReady(true),
            onFailure,
          }),
    [images, onFailure, registrationId],
  );
  const squirrelImages = useMemo(
    () => createNativeUserLocationSquirrelImages(Image.resolveAssetSource),
    [],
  );
  const squirrelRegistrationId =
    showSyntheticUserLocation && hasNativeUserLocationSquirrelImage(squirrelImages)
      ? createNativeUserLocationRegistrationId(0)
      : null;
  const squirrelGate = useMemo(
    () =>
      squirrelRegistrationId === null
        ? null
        : createNativeUserLocationImageRegistrationGate({
            imageId: NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
            registrationId: squirrelRegistrationId,
            isCurrent: () => true,
            onReady: () => setSquirrelReady(true),
            onFailure: () => setSquirrelReady(false),
          }),
    [squirrelRegistrationId],
  );

  useEffect(() => {
    if (PREVIEW_PREPARATION.kind !== 'resolved' || gate == null) {
      onFailure();
    }
    return () => gate?.dispose();
  }, [gate, onFailure]);

  useEffect(() => {
    if (squirrelGate === null) {
      setSquirrelReady(false);
      return undefined;
    }

    return squirrelGate.dispose;
  }, [squirrelGate]);

  if (PREVIEW_PREPARATION.kind !== 'resolved' || gate == null || registrationId == null) {
    return null;
  }

  return (
    <View style={previewStyles.map}>
      <MapLibreMap
        {...createNativeMapViewProps()}
        style={{ flex: 1 }}
        onDidFailLoadingMap={onFailure}
        // MapLibre Android's provider-free object style reports style load and
        // rendered frames, but not the provider map-load/full-map events. The
        // shared gate still requires the native acknowledgement first, then a
        // later frame, so a placeholder-only frame can never make this ready.
        onDidFinishLoadingStyle={gate.onMapLoaded}
        onDidFinishRenderingFrame={gate.onMapFullyRendered}
        onDidFinishRenderingFrameFully={gate.onMapFullyRendered}
        onRegionIsChanging={updateZoom}
        onRegionDidChange={updateZoom}
      >
        <Camera
          ref={cameraRef}
          initialViewState={{ ...createNativeMapInitialViewState(), zoom: 13.5 }}
        />
        <Images
          images={images}
          registrationId={registrationId}
          onImageRegistration={(event: { readonly nativeEvent: unknown }) =>
            gate.onNativeRegistration(event.nativeEvent)
          }
          onImageMissing={onFailure}
        />
        {squirrelRegistrationId === null || squirrelGate === null ? null : (
          <Images
            images={squirrelImages}
            registrationId={squirrelRegistrationId}
            onImageRegistration={(event: { readonly nativeEvent: unknown }) =>
              squirrelGate.onNativeRegistration(event.nativeEvent)
            }
            onImageMissing={(event) => squirrelGate.onImageMissing(event.nativeEvent.image)}
          />
        )}
        {PREVIEW_PREPARATION.themeLayers
          .filter((layer) => layer.type === 'background')
          .map((layer) => (
            <Layer
              key={layer.id}
              {...previewLayerProps(
                layer,
                PREVIEW_PREPARATION.themeLayers[PREVIEW_PREPARATION.themeLayers.indexOf(layer) - 1],
              )}
            />
          ))}
        <GeoJSONSource id={V3_PREVIEW_SOURCE_ID} data={PREVIEW_FIXTURE}>
          {PREVIEW_PREPARATION.themeLayers
            .filter((layer) => layer.type !== 'background')
            .map((layer) => (
              <Layer
                key={layer.id}
                {...previewLayerProps(
                  layer,
                  PREVIEW_PREPARATION.themeLayers[
                    PREVIEW_PREPARATION.themeLayers.indexOf(layer) - 1
                  ],
                )}
              />
            ))}
        </GeoJSONSource>
        {/* Keep the production primitive split: native favorite annotations above the
            map-style synthetic current-location layer when the two overlap. */}
        {NATIVE_MENTOR_DEMO_PINS.map((pin) => (
          <Marker
            key={pin.pinId}
            lngLat={pin.anchor}
            anchor={MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.anchor}
          >
            <FavoriteMarkerControl
              pin={pin}
              selected={selectedFavoritePinId === pin.pinId}
              onActivate={() => onFavoriteActivate(pin.pinId)}
            />
          </Marker>
        ))}
        {showSyntheticUserLocation && squirrelReady ? (
          <GeoJSONSource id={PREVIEW_USER_LOCATION_SOURCE_ID} data={PREVIEW_USER_LOCATION_FIXTURE}>
            <Layer
              id={NATIVE_USER_LOCATION_SQUIRREL_LAYER_ID}
              type="symbol"
              layout={NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT}
            />
          </GeoJSONSource>
        ) : null}
      </MapLibreMap>
      <View pointerEvents="none" style={previewStyles.status}>
        <Surface style={previewStyles.statusPill}>
          <Text color="contentSecondary" textRole="caption">
            {`Zoom ${currentZoom.toFixed(2)} · `}
            {ready
              ? `${PREVIEW_PREPARATION.plan.diagnostics.candidateId} · ${PREVIEW_PREPARATION.plan.diagnostics.roadPatterns} · ${PREVIEW_PREPARATION.plan.diagnostics.subwayTrackPattern} · pan / zoom 가능`
              : '사용자 승인 지도 renderer 준비 중'}
          </Text>
        </Surface>
      </View>
    </View>
  );
}

export function NativeV3CartographyPreview({
  onExit,
  showSyntheticUserLocation = false,
}: NativeV3CartographyPreviewProps) {
  const cameraRef = useRef<CameraRef>(null);
  const [failed, setFailed] = useState(false);
  const [failureFixture, setFailureFixture] = useState(false);
  const [selectedFavoritePinId, setSelectedFavoritePinId] = useState<string | null>(null);
  const [syntheticSquirrelFailed, setSyntheticSquirrelFailed] = useState(false);
  const [syntheticLocationPhase, setSyntheticLocationPhase] =
    useState<NativeUserLocationPhase>('visible');
  const fallbackPresentation = useMemo(() => createNativeMapPresentation('ready'), []);
  const syntheticLocationSnapshot = useMemo(
    () => syntheticUserLocationSnapshot(syntheticLocationPhase),
    [syntheticLocationPhase],
  );

  return (
    <View style={previewStyles.root} testID="native-v3-cartography-preview">
      <Surface style={previewStyles.header}>
        <Text accessibilityRole="header" textRole="title">
          {showSyntheticUserLocation ? '현재 위치 다람쥐 미리보기' : '사용자 승인 지도 미리보기'}
        </Text>
        <Text color="contentSecondary" textRole="caption">
          로컬 fixture와 bundled asset만 사용합니다. Provider 요청과 실제 위치 요청은 만들지
          않습니다.
        </Text>
        <Button label="Map Lab으로 돌아가기" onPress={onExit} variant="secondary" />
        {(globalThis as { __DEV__?: boolean }).__DEV__ === true && !failed ? (
          <ScrollView
            horizontal
            contentContainerStyle={previewStyles.previewControls}
            showsHorizontalScrollIndicator={false}
            style={previewStyles.previewControlScroller}
          >
            <Button
              accessibilityState={{ selected: selectedFavoritePinId === null }}
              label="기본 fixture"
              onPress={() => setSelectedFavoritePinId(null)}
              variant="secondary"
            />
            <Button
              accessibilityState={{
                selected: selectedFavoritePinId === PREVIEW_SELECTED_FAVORITE_PIN_ID,
              }}
              label="선택 fixture"
              onPress={() => setSelectedFavoritePinId(PREVIEW_SELECTED_FAVORITE_PIN_ID)}
              variant="secondary"
            />
            <Button
              label="Zoom 16"
              onPress={() => requestNativeV3PreviewZoom16(cameraRef.current)}
              variant="secondary"
            />
          </ScrollView>
        ) : null}
        {showSyntheticUserLocation ? (
          <ScrollView
            horizontal
            contentContainerStyle={previewStyles.previewControls}
            showsHorizontalScrollIndicator={false}
            style={previewStyles.previewControlScroller}
          >
            <Button
              label="진입 안내 fixture"
              onPress={() => setSyntheticLocationPhase('entry-solicitation-visible')}
              variant="secondary"
            />
            <Button
              label="허용 · fix fixture"
              onPress={() => {
                setSyntheticSquirrelFailed(false);
                setSyntheticLocationPhase('visible');
              }}
              variant="secondary"
            />
            <Button
              label="허용 · no-fix fixture"
              onPress={() => setSyntheticLocationPhase('granted-waiting-fix')}
              variant="secondary"
            />
            <Button
              label="설정 필요 fixture"
              onPress={() => setSyntheticLocationPhase('denied-settings-required')}
              variant="secondary"
            />
            <Button
              label="위치 서비스 없음 fixture"
              onPress={() => setSyntheticLocationPhase('service-unavailable')}
              variant="secondary"
            />
            <Button
              label="다람쥐 asset 실패 fixture"
              onPress={() => {
                setSyntheticSquirrelFailed(true);
                setSyntheticLocationPhase('visible');
              }}
              variant="secondary"
            />
          </ScrollView>
        ) : null}
        {showSyntheticUserLocation && syntheticSquirrelFailed ? (
          <Text color="contentSecondary" textRole="caption">
            다람쥐 장식만 OFF · 지도와 찜한 장소 유지
          </Text>
        ) : null}
        {(globalThis as { __DEV__?: boolean }).__DEV__ === true && !failed ? (
          <Button
            label="이미지 실패 fallback 확인"
            onPress={() => setFailureFixture(true)}
            variant="secondary"
          />
        ) : null}
      </Surface>

      {failed ? (
        <View style={previewStyles.map}>
          <LocalMapCanvas
            presentation={fallbackPresentation}
            rendererRevision={0}
            onReady={() => undefined}
            onRendererError={() => undefined}
          />
          <View style={previewStyles.fallbackBanner}>
            <Surface style={previewStyles.fallbackCard}>
              <Text textRole="label">Local fallback</Text>
              <Text color="contentSecondary" textRole="caption">
                사용자 승인 이미지 또는 renderer를 확인하지 못해 기존 local 지도로 닫았습니다.
              </Text>
            </Surface>
          </View>
        </View>
      ) : (
        <NativeV3PreviewMap
          key={failureFixture ? 'failure-fixture' : 'success-fixture'}
          cameraRef={cameraRef}
          failureFixture={failureFixture}
          selectedFavoritePinId={selectedFavoritePinId}
          showSyntheticUserLocation={
            showSyntheticUserLocation &&
            syntheticLocationSnapshot.shouldRenderSquirrel &&
            !syntheticSquirrelFailed
          }
          onFavoriteActivate={setSelectedFavoritePinId}
          onFailure={() => setFailed(true)}
        />
      )}
      {showSyntheticUserLocation && !failed ? (
        <NativeUserLocationPresentation
          snapshot={syntheticLocationSnapshot}
          onDismiss={() => setSyntheticLocationPhase('entry-solicitation-dismissed')}
          onPrimaryAction={() => {
            if (syntheticLocationPhase === 'entry-solicitation-visible') {
              setSyntheticLocationPhase('requesting');
            }
          }}
        />
      ) : null}
    </View>
  );
}
