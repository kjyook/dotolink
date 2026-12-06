import type { NativeMapSearchSnapshot } from './map-search-controller';
import { SAVED_PLACE_MARKER_MODULE } from './saved-place-marker-asset';
import { SavedPlaceMapLayers, SAVED_PLACE_MAP_LABEL_MIN_ZOOM } from './saved-place-map-layers';
import {
  createNativeSavedPlaceListFocusAdapter,
  getNativeSavedPlaceListFocusContentInset,
  EMPTY_NATIVE_SAVED_PLACE_MAP_INSET,
  type NativeSavedPlaceListFocusPresentation,
} from './native-saved-place-list-focus';
import type { SavedPlaceMapPreviewCollection } from '@pinpop/shared/saved-place-map-preview';
import type { SavedPlaceWalkingRouteState } from '@pinpop/shared/saved-place-walking-route';
import { prepareRegionalStyle, regionalBinding } from './regional-vector/binding';
import {
  RegionalSession,
  type RegionalFrame,
  type RegionalPilotInput,
} from './regional-vector/session';
import { RegionalArtDecoration } from './regional-vector/art-decoration';
import type { ArtStatus } from './regional-vector/raster-pack';
import type { ArtRegionId } from './regional-vector/regions';
import { RegionalDecoration, type RegionalIdleBridge } from './regional-vector/decoration';
import type { CameraRef, MapRef } from '@maplibre/maplibre-react-native';
import {
  Camera,
  GeoJSONSource,
  Images,
  Layer,
  Map as MapLibreMap,
  Marker,
  UserLocation,
} from '@maplibre/maplibre-react-native';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  AppState,
  Image,
  InteractionManager,
  Keyboard,
  Platform,
  Pressable,
  StyleSheet,
  Text,
  View,
  findNodeHandle,
} from 'react-native';
import { nativeLightTokens, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import {
  MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
  MENTOR_DEMO_MAP_OVERLAY_PLACEMENT,
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  type MentorDemoMapPinPresentation,
} from '@pinpop/shared';

import {
  NATIVE_MAP_FILL_LAYER_ID,
  NATIVE_MAP_LAYER_PAINT,
  NATIVE_MAP_MARKER_STYLES,
  NATIVE_MAP_OUTLINE_LAYER_ID,
  NATIVE_MAP_SOURCE_ID,
  createNativeMapInitialViewState,
  createNativeMapViewProps,
  type NativeMapPresentation,
} from './native-map-model';
import type { NativeProviderRendererFailure } from './provider-map-model';
import { createNativeProviderRenderer } from './provider-renderer';
import {
  NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
  createNativeUserApprovedThemeImages,
  type NativeUserApprovedThemeAssetRegistryEntry,
  type NativeUserApprovedThemeImageEntry,
} from './native-user-approved-theme-assets';
import type { MapVisualStyleDocument } from '@pinpop/shared';
import {
  classifyNativeV3MissingImage,
  createNativeV3CollisionProbe,
  recordNativeV3MissingImage,
  type NativeV3CollisionProbeState,
} from './native-v3-collision-probe';
import {
  NATIVE_V3_COLLISION_PROBE_SOURCE_ID,
  nativeV3ProbeLayerId,
} from './native-v3-cartography-style';
import {
  canRevealNativeV3ProviderMap,
  createNativeV3ImageRegistrationGate,
  createNativeV3RegistrationId,
} from './native-v3-image-registration';
import { NATIVE_MENTOR_DEMO_FAVORITE_MODULE } from './mentor-demo-presentation';
import {
  focusNativeUserLocationOnce,
  nativeMapEntryFocusDependencies,
} from './native-user-location-focus';
import type { NativeMapEntryLocationFocus } from './native-map-entry-location-focus';
import {
  NATIVE_USER_LOCATION_SQUIRREL_LAYER_ID,
  NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT,
  NATIVE_USER_LOCATION_SQUIRREL_MANIFEST,
} from './native-user-location-asset';
import { NativeUserLocationSprites } from './native-user-location-sprites';
import {
  NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT,
  NATIVE_WALKING_ROUTE_FOOTPRINT_PAINT,
  NATIVE_WALKING_ROUTE_GROUND_PAINT,
  NativeWalkingRouteSprite,
} from './native-walking-route-art';
import {
  NATIVE_SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID,
  NATIVE_SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID,
  NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID,
  NATIVE_SAVED_PLACE_WALKING_ROUTE_SQUIRREL_LAYER_ID,
  projectNativeSavedPlaceWalkingRouteGeoJson,
} from './saved-place-walking-route-renderer';
import {
  getNativeSavedPlaceWalkingRouteFrameKey,
  hasNativeSavedPlaceWalkingRouteCameraRoom,
  hasNativeSavedPlaceWalkingRouteFrameSpace,
  hasNativeSavedPlaceWalkingRouteVerticalFrameSpace,
} from './saved-place-walking-route-layout';
import { translateText } from '../../components/ui/localization';

const EMPTY_NATIVE_V3_IMAGES: Readonly<Record<string, NativeUserApprovedThemeImageEntry>> =
  Object.freeze({});

const styles = StyleSheet.create({
  canvas: {
    flex: 1,
    position: 'relative',
  },
  concealedProviderMap: {
    opacity: 0,
  },
  providerConcealment: {
    backgroundColor: nativeLightTokens.color.canvas,
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  favoriteControl: {
    alignItems: 'center',
    height: 56,
    justifyContent: 'flex-end',
    position: 'relative',
    width: 56,
  },
  favoriteImage: {
    height: 64,
    width: 64,
  },
  favoritePrimitive: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.primary,
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: 20,
    borderWidth: 2,
    height: 40,
    justifyContent: 'center',
    width: 40,
  },
});

const NATIVE_V3_COLLISION_PROBE_DATA = Object.freeze({
  type: 'FeatureCollection',
  features: Object.freeze([
    Object.freeze({
      type: 'Feature',
      properties: Object.freeze({}),
      geometry: Object.freeze({
        type: 'Point',
        coordinates: Object.freeze([126.978, 37.5665]),
      }),
    }),
  ]),
}) as unknown as GeoJSON.FeatureCollection;

export function FavoriteMarkerControl({
  pin,
  selected,
  controlRef,
  onActivate,
}: {
  readonly pin: MentorDemoMapPinPresentation;
  readonly selected: boolean;
  readonly controlRef?: (node: View | null) => void;
  readonly onActivate: () => void;
}) {
  const [imageFailed, setImageFailed] = useState(false);
  const scale = selected
    ? MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.selectedScale
    : MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.defaultScale;

  return (
    <Pressable
      ref={controlRef}
      accessibilityHint={translateText('장소 후보를 확인합니다.')}
      accessibilityLabel={`${pin.displayName} ${translateText('찜한 장소')}`}
      accessibilityRole="button"
      accessibilityState={{ selected }}
      style={styles.favoriteControl}
      testID={`mentor-demo-favorite-${pin.pinId}`}
      onPress={onActivate}
    >
      {imageFailed ? (
        <View aria-hidden style={styles.favoritePrimitive} testID="mentor-demo-favorite-primitive">
          <Text
            className="text-sm font-extrabold"
            style={{ color: nativeLightTokens.color.onPrimary }}
          >
            P
          </Text>
        </View>
      ) : (
        <Image
          accessible={false}
          resizeMode="contain"
          source={NATIVE_MENTOR_DEMO_FAVORITE_MODULE}
          style={[
            styles.favoriteImage,
            {
              left: MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.outerPosition.left,
              position: 'absolute',
              top: MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.outerPosition.top,
              transform: [{ scale }],
              transformOrigin: [
                MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.transformOrigin[0],
                MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.favorite.transformOrigin[1],
                0,
              ],
            },
          ]}
          testID="mentor-demo-favorite-image"
          onError={() => setImageFailed(true)}
        />
      )}
    </Pressable>
  );
}

interface LocalMapCanvasProps {
  readonly entryLocationFocus?: NativeMapEntryLocationFocus;
  readonly entryLocationEpoch?: number;
  readonly entryMapReady?: boolean;
  readonly onEntryLocationGranted?: () => boolean;
  readonly userLocationAvatar?:
    import('./native-user-location-asset').NativeUserLocationAvatar | null;
  readonly regionalPilot?: RegionalPilotInput;
  readonly validation?: { readonly style: MapVisualStyleDocument; readonly zoom: number };
  readonly product?: boolean;
  readonly savedPlaceCollection?: SavedPlaceMapPreviewCollection | null;
  readonly onSavedPlaceSelect?: (cardId: string) => void;
  readonly presentation: NativeMapPresentation;
  readonly rendererRevision: number;
  readonly onReady: () => void;
  readonly onRendererError: (message: string) => void;
  /**
   * Non-null only after acquisition, Shared patch and direct-resource guard.
   * While set, the renderer reports through the provider callbacks and the
   * empty MLRN failure payload is discarded.
   */
  readonly remoteStyle?: MapVisualStyleDocument | null;
  readonly remoteV3Assets?: readonly NativeUserApprovedThemeAssetRegistryEntry[] | null;
  readonly favoritePins?: readonly MentorDemoMapPinPresentation[];
  readonly selectedFavoritePinId?: string | null;
  readonly returnFocusPinId?: string | null;
  readonly returnFocusReady?: boolean;
  readonly onFavoriteActivate?: (pinId: string) => void;
  readonly onReturnFocusConsumed?: () => void;
  readonly userLocationEnabled?: boolean;
  readonly userLocationMounted?: boolean;
  readonly userLocationFocusRequestId?: number;
  readonly userLocationActive?: boolean;
  readonly userLocationContextKey?: string;
  readonly isUserLocationContextCurrent?: (requestId: number) => boolean;
  readonly searchSnapshot?: NativeMapSearchSnapshot;
  readonly savedPlaceListFocus?: NativeSavedPlaceListFocusPresentation;
  readonly savedPlaceListFocusActive?: boolean;
  readonly onMapTouchChange?: (touching: boolean) => void;
  readonly walkingRouteState?: SavedPlaceWalkingRouteState;
  readonly walkingRouteCameraPadding?: Readonly<{
    top: number;
    right: number;
    bottom: number;
    left: number;
  }> | null;
  readonly onWalkingRouteRenderFailure?: (generation: number) => void;
  readonly onWalkingRouteFrameSpaceUnavailable?: (generation: number) => boolean;
  readonly onProviderPreparing?: () => void;
  readonly onProviderReady?: () => void;
  readonly onProviderFailure?: (reason: NativeProviderRendererFailure) => void;
}

export function NativeUserLocationSquirrelLayer({
  mounted,
  imageId = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
  generic = false,
}: {
  readonly mounted: boolean;
  readonly imageId?: string;
  readonly generic?: boolean;
}) {
  if (!mounted) return null;

  return (
    <UserLocation animated={false} accuracy={false} heading={false} minDisplacement={0}>
      {generic ? (
        <Layer
          id={NATIVE_USER_LOCATION_SQUIRREL_LAYER_ID}
          type="circle"
          paint={{
            'circle-radius': 7,
            'circle-color': nativeLightTokens.color.primary,
            'circle-stroke-color': nativeLightTokens.color.onPrimary,
            'circle-stroke-width': 2,
          }}
        />
      ) : (
        <Layer
          id={NATIVE_USER_LOCATION_SQUIRREL_LAYER_ID}
          type="symbol"
          layout={{ ...NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT, 'icon-image': imageId }}
        />
      )}
    </UserLocation>
  );
}

export function LocalMapCanvas(props: LocalMapCanvasProps) {
  if (!props.regionalPilot) return <LocalMapCanvasRenderer {...props} />;
  return (
    <RegionalSession pilot={props.regionalPilot}>
      {(frame) => (
        <LocalMapCanvasRenderer
          key={frame.epoch}
          {...props}
          rendererRevision={frame.epoch}
          regionalFrame={frame}
        />
      )}
    </RegionalSession>
  );
}

function LocalMapCanvasRenderer({
  entryLocationFocus,
  entryLocationEpoch,
  entryMapReady = false,
  onEntryLocationGranted,
  regionalPilot,
  regionalFrame,
  validation,
  product = false,
  searchSnapshot,
  savedPlaceCollection = null,
  onSavedPlaceSelect,
  presentation,
  rendererRevision,
  onReady,
  onRendererError,
  remoteStyle = null,
  remoteV3Assets = null,
  favoritePins = [],
  selectedFavoritePinId = null,
  returnFocusPinId = null,
  returnFocusReady = true,
  onFavoriteActivate,
  onReturnFocusConsumed,
  userLocationEnabled = false,
  userLocationAvatar,
  userLocationMounted = false,
  userLocationFocusRequestId = 0,
  userLocationActive = false,
  userLocationContextKey = '',
  isUserLocationContextCurrent,
  savedPlaceListFocus,
  savedPlaceListFocusActive = false,
  onMapTouchChange,
  walkingRouteState,
  walkingRouteCameraPadding = null,
  onWalkingRouteRenderFailure,
  onWalkingRouteFrameSpaceUnavailable,
  onProviderPreparing,
  onProviderReady,
  onProviderFailure,
}: LocalMapCanvasProps & { readonly regionalFrame?: RegionalFrame }) {
  const activeValidation =
    typeof __DEV__ !== 'undefined' &&
    __DEV__ &&
    process.env.EXPO_PUBLIC_PINPOP_DEV_VALIDATION_SURFACE === 'MAP'
      ? validation
      : undefined;
  const camera = useRef<CameraRef>(null);
  const consumedSearch = useRef(0);
  const map = useRef<MapRef>(null);
  const activeRendererRevisionRef = useRef(rendererRevision);
  const cameraReadReady = useRef(false);
  const entryRenderer = useMemo(() => ({}), [rendererRevision]);
  const entryAdapter = useRef({ reduceMotion: true, onGranted: onEntryLocationGranted });
  entryAdapter.current.onGranted = onEntryLocationGranted;
  const [localFullyRendered, setLocalFullyRendered] = useState(false);
  useLayoutEffect(() => {
    if (!entryLocationFocus) return;
    return entryLocationFocus.attachRenderer(entryRenderer, (_id, isCurrent, onComplete) =>
      focusNativeUserLocationOnce({
        getCamera: () => camera.current,
        isActive: () => isCurrent() && AppState.currentState === 'active',
        reduceMotion: entryAdapter.current.reduceMotion,
        dependencies: nativeMapEntryFocusDependencies(),
        onPermissionGranted: () => isCurrent() && (entryAdapter.current.onGranted?.() ?? false),
        onComplete,
      }),
    );
  }, [entryLocationFocus, entryRenderer]);
  const regionalIdle = useRef<RegionalIdleBridge['current']>(null) as RegionalIdleBridge;
  const artIdle = useRef<RegionalIdleBridge['current']>(null) as RegionalIdleBridge;
  const artPresentation = useRef<{ status: ArtStatus; epoch: number; revision: number; region?: ArtRegionId }>({
    status: 'off',
    epoch: -1,
    revision: -1,
  });
  const regionalIdleSequence = useRef(0);
  const loadedStyle = useRef(false);
  const replacingStyle = useRef(false);
  const pendingRegionalView = useRef<import('@maplibre/maplibre-react-native').ViewState | null>(
    null,
  );
  // Missing-image probes must be inside the current viewport: MapLibre does
  // not lay out off-screen symbols. A regional scene or restored camera may
  // start kilometres away from the original City Hall fixture.
  const [regionalProbeCenter, setRegionalProbeCenter] = useState(
    () =>
      regionalFrame?.initialView?.center ??
      regionalPilot?.cameraIntent?.center ?? [126.978, 37.5665],
  );
  const regionalProbeData = useMemo<GeoJSON.FeatureCollection>(
    () => ({
      type: 'FeatureCollection',
      features: [
        {
          type: 'Feature',
          properties: {},
          geometry: { type: 'Point', coordinates: [...regionalProbeCenter] },
        },
      ],
    }),
    [regionalProbeCenter],
  );
  const queryRegionalBuildings = useCallback(
    () =>
      map.current?.queryRenderedFeatures({ layers: ['pinpop-theme-building-roof'] }) ??
      Promise.resolve([]),
    [],
  );
  const queryRegionalCoverage = useCallback(async () => {
    if (!map.current || !remoteStyle) return { buildings: [], green: [], water: [] };
    const binding = regionalBinding(remoteStyle);
    const greenLayers = ['grass', 'forest', 'wood', 'vegetation', 'landuse', 'landcover']
      .filter((name) => binding?.sourceLayers.includes(name))
      .map((name) => `dotolink-regional-${name}`);
    const [buildings, green, water] = await Promise.all([
      queryRegionalBuildings(),
      greenLayers.length
        ? map.current.queryRenderedFeatures({ layers: greenLayers })
        : Promise.resolve([]),
      map.current.queryRenderedFeatures({ layers: ['pinpop-theme-water-base'] }),
    ]);
    return { buildings, green, water };
  }, [remoteStyle, queryRegionalBuildings]);
  const regionalStyleMode =
    regionalFrame?.mode === 'illustrated' ? 'geometry' : regionalFrame?.mode;
  const regionalStyle = useMemo(
    () =>
      remoteStyle && regionalStyleMode
        ? prepareRegionalStyle(remoteStyle, regionalStyleMode)
        : { style: remoteStyle, failure: null },
    [remoteStyle, regionalStyleMode],
  );
  const readRegionalView = useCallback(() => {
    const currentMap = map.current;
    if (
      !cameraReadReady.current ||
      activeRendererRevisionRef.current !== rendererRevision ||
      AppState.currentState !== 'active' ||
      currentMap == null
    )
      return Promise.reject(new Error('native-camera-not-ready'));
    return currentMap.getViewState();
  }, [rendererRevision]);
  useEffect(() => {
    regionalFrame?.attachView(readRegionalView);
    return () => regionalFrame?.attachView(null);
  }, [readRegionalView, regionalFrame?.epoch]);
  useEffect(() => {
    if (regionalStyle.failure) {
      cameraReadReady.current = false;
      regionalFrame?.onFailure(regionalStyle.failure);
    }
  }, [regionalStyle.failure]);
  const consumedRegionalCamera = useRef(regionalFrame?.cameraIntentId ?? 0);
  useEffect(() => {
    const intent = regionalPilot?.cameraIntent;
    if (!intent || consumedRegionalCamera.current === intent.id || !camera.current) return;
    entryLocationFocus?.cancel(entryLocationEpoch);
    consumedRegionalCamera.current = intent.id;
    camera.current.easeTo({ center: intent.center, zoom: intent.zoom, duration: 0 });
    regionalFrame?.onCameraIntent(intent.id);
  }, [regionalPilot?.cameraIntent]);
  const zoom = useRef(
    regionalFrame?.initialView?.zoom ??
      regionalPilot?.cameraIntent?.zoom ??
      createNativeMapInitialViewState().zoom ??
      12,
  );
  const framedWalkingRoute = useRef<string | null>(null);
  const restoredRouteGeneration = useRef(
    regionalFrame?.initialView ? walkingRouteState?.generation : undefined,
  );
  const invalidateWalkingRouteFrame = useCallback(() => {
    framedWalkingRoute.current = null;
  }, []);
  const walkingRouteRenderFailure = useRef<string | null>(null);
  const [reduceMotion, setReduceMotion] = useState(true);
  entryAdapter.current.reduceMotion = reduceMotion;
  const [viewport, setViewport] = useState({ width: 0, height: 0 });
  // Each native map revision consumes the current intent on mount.
  const listFocusAdapter = useMemo(
    () => createNativeSavedPlaceListFocusAdapter(savedPlaceListFocus?.intent?.id ?? 0),
    [rendererRevision],
  );
  useEffect(() => () => listFocusAdapter.dispose(), [listFocusAdapter]);
  // Mount consumes the current value, so provider/style/object remounts cannot
  // replay a prior click. Only a subsequent numeric intent can move this camera.
  const consumedLocationIntent = useRef(userLocationFocusRequestId);
  useLayoutEffect(() => {
    if (consumedLocationIntent.current !== userLocationFocusRequestId)
      entryLocationFocus?.cancel(entryLocationEpoch);
  }, [entryLocationFocus, entryLocationEpoch, userLocationFocusRequestId]);
  const entryListIntent = useRef(savedPlaceListFocus?.intent?.id ?? 0);
  useLayoutEffect(() => {
    const id = savedPlaceListFocus?.intent?.id ?? 0;
    if (id !== entryListIntent.current && id > 0) entryLocationFocus?.cancel(entryLocationEpoch);
    entryListIntent.current = id;
    if (
      walkingRouteState?.phase === 'ACQUIRING' ||
      walkingRouteState?.phase === 'REQUESTING' ||
      walkingRouteState?.phase === 'READY'
    )
      entryLocationFocus?.cancel(entryLocationEpoch);
  }, [
    entryLocationFocus,
    entryLocationEpoch,
    savedPlaceListFocus?.intent?.id,
    walkingRouteState?.phase,
    walkingRouteState?.generation,
  ]);
  const locationContext = useRef({
    active: userLocationActive && userLocationMounted,
    key: userLocationContextKey,
    rendererRevision,
    isCurrent: isUserLocationContextCurrent,
  });
  locationContext.current = {
    active: userLocationActive && userLocationMounted,
    key: userLocationContextKey,
    rendererRevision,
    isCurrent: isUserLocationContextCurrent,
  };
  useEffect(() => {
    if (consumedLocationIntent.current === userLocationFocusRequestId) return;
    consumedLocationIntent.current = userLocationFocusRequestId;
    if (!locationContext.current.active) return;
    const key = userLocationContextKey;
    const requestId = userLocationFocusRequestId;
    return focusNativeUserLocationOnce({
      getCamera: () => camera.current,
      // This newly consumed session intent follows this button's current OS grant.
      permissionConfirmedForIntent: true,
      zoom: createNativeMapInitialViewState().zoom,
      isActive: () =>
        locationContext.current.active &&
        locationContext.current.key === key &&
        locationContext.current.rendererRevision === rendererRevision &&
        AppState.currentState === 'active' &&
        (locationContext.current.isCurrent?.(requestId) ?? true),
      reduceMotion,
      onComplete: (moved) => {
        if (!moved)
          AccessibilityInfo.announceForAccessibility(
            translateText('현재 위치를 확인할 수 없어요. 내 위치 버튼으로 다시 시도해 주세요.'),
          );
      },
    });
  }, [
    reduceMotion,
    rendererRevision,
    userLocationActive,
    userLocationContextKey,
    userLocationFocusRequestId,
    userLocationMounted,
  ]);
  const providerMode = remoteStyle != null;
  const walkingRouteProjection = useMemo(() => {
    if (walkingRouteState === undefined) return { data: null, failed: false } as const;
    try {
      return {
        data: projectNativeSavedPlaceWalkingRouteGeoJson(walkingRouteState),
        failed: false,
      } as const;
    } catch {
      return { data: null, failed: true } as const;
    }
  }, [walkingRouteState]);
  const routeSquirrelRequested =
    walkingRouteState?.squirrelVisible === true && walkingRouteState.origin !== null;
  const squirrelRequested = userLocationEnabled || routeSquirrelRequested;
  useEffect(() => {
    if (activeValidation)
      camera.current?.easeTo({
        center: [126.978, 37.5665],
        zoom: activeValidation.zoom,
        duration: 0,
      });
  }, [activeValidation?.zoom]);
  useEffect(() => {
    let mounted = true;
    if (typeof AccessibilityInfo.isReduceMotionEnabled !== 'function') return undefined;
    void AccessibilityInfo.isReduceMotionEnabled().then(
      (value) => {
        if (mounted) setReduceMotion(value);
      },
      () => {
        if (mounted) setReduceMotion(true);
      },
    );
    const subscription = AccessibilityInfo.addEventListener?.('reduceMotionChanged', (value) => {
      if (mounted) setReduceMotion(value);
    });
    return () => {
      mounted = false;
      subscription?.remove?.();
    };
  }, []);

  useEffect(() => {
    if (
      walkingRouteState?.phase !== 'READY' ||
      walkingRouteState.response === null ||
      walkingRouteState.origin === null ||
      walkingRouteCameraPadding === null
    ) {
      return;
    }
    if (viewport.width <= 0 || viewport.height <= 0) return;
    const frameKey = getNativeSavedPlaceWalkingRouteFrameKey(
      rendererRevision,
      walkingRouteState.generation,
      viewport,
      walkingRouteCameraPadding,
      savedPlaceListFocus?.intent?.id ?? null,
    );
    if (restoredRouteGeneration.current === walkingRouteState.generation) {
      restoredRouteGeneration.current = undefined;
      framedWalkingRoute.current = frameKey;
      return;
    }
    if (framedWalkingRoute.current === frameKey) return;
    const hasFrameSpace = hasNativeSavedPlaceWalkingRouteFrameSpace(
      viewport,
      walkingRouteCameraPadding,
    );
    if (
      !hasFrameSpace &&
      !hasNativeSavedPlaceWalkingRouteVerticalFrameSpace(viewport, walkingRouteCameraPadding) &&
      onWalkingRouteFrameSpaceUnavailable?.(walkingRouteState.generation)
    ) {
      framedWalkingRoute.current = null;
      return;
    }
    // A visible overlay must never be replaced with a smaller camera inset.
    // The panel scrolls within its viewport budget; an impossible frame keeps
    // the valid route without sending invalid bounds to the native camera.
    if (!hasNativeSavedPlaceWalkingRouteCameraRoom(viewport, walkingRouteCameraPadding)) return;
    const coordinates = [
      [walkingRouteState.origin.longitude, walkingRouteState.origin.latitude] as const,
      ...walkingRouteState.response.route.geometry.coordinates,
    ];
    let west = coordinates[0]![0];
    let east = west;
    let south = coordinates[0]![1];
    let north = south;
    for (const [longitude, latitude] of coordinates.slice(1)) {
      west = Math.min(west, longitude);
      east = Math.max(east, longitude);
      south = Math.min(south, latitude);
      north = Math.max(north, latitude);
    }
    const activeCamera = camera.current;
    if (activeCamera === null) return;
    activeCamera.fitBounds([west, south, east, north], {
      duration: reduceMotion ? 0 : 600,
      // Fit against the current overlays directly. Keeping the same inset on
      // MapLibreMap would apply it a second time on the native camera bridges.
      padding: walkingRouteCameraPadding,
    });
    framedWalkingRoute.current = frameKey;
  }, [
    onWalkingRouteFrameSpaceUnavailable,
    reduceMotion,
    rendererRevision,
    savedPlaceListFocus?.intent?.id,
    viewport,
    walkingRouteCameraPadding,
    walkingRouteState,
  ]);
  useEffect(() => {
    if (!walkingRouteProjection.failed || walkingRouteState?.phase !== 'READY') return;
    const identity = `${rendererRevision}:${walkingRouteState.generation}`;
    if (walkingRouteRenderFailure.current === identity) return;
    walkingRouteRenderFailure.current = identity;
    onWalkingRouteRenderFailure?.(walkingRouteState.generation);
  }, [
    onWalkingRouteRenderFailure,
    rendererRevision,
    walkingRouteProjection.failed,
    walkingRouteState,
  ]);
  const [collisionProbe, setCollisionProbe] = useState<NativeV3CollisionProbeState | null>(() =>
    providerMode
      ? createNativeV3CollisionProbe(
          (remoteV3Assets ?? []).map((entry) => entry.logicalId),
          NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
        )
      : null,
  );
  const [probeVisible, setProbeVisible] = useState(providerMode);
  const [revealedRegistrationId, setRevealedRegistrationId] = useState<string | null>(null);
  const onProviderReadyRef = useRef(onProviderReady);
  const onProviderFailureRef = useRef(onProviderFailure);
  const savedPlaceFailureRevisionRef = useRef<number | null>(null);
  const favoriteControlRefs = useRef(new Map<string, View | null>());
  const routePatternSprite = useMemo(
    () => new NativeWalkingRouteSprite(Image.resolveAssetSource, rendererRevision),
    [rendererRevision],
  );
  const [, setRoutePatternRevision] = useState(0);
  const routePatternEntry = routePatternSprite.snapshot();
  const routePatternPhase = routePatternEntry.phase;
  useEffect(() => {
    const unsubscribe = routePatternSprite.subscribe(() =>
      setRoutePatternRevision((revision) => revision + 1),
    );
    return () => {
      unsubscribe();
      routePatternSprite.dispose();
    };
  }, [routePatternSprite]);
  useEffect(() => {
    if (!walkingRouteState?.routeVisible) return;
    routePatternSprite.prepare(walkingRouteState.generation);
    return routePatternSprite.pause;
  }, [routePatternSprite, walkingRouteState?.generation, walkingRouteState?.routeVisible]);
  useEffect(() => {
    // prepare() above can re-arm an old failure before this new route is judged.
    if (routePatternSprite.snapshot().phase !== 'failed' || walkingRouteState?.phase !== 'READY')
      return;
    const identity = `${rendererRevision}:${walkingRouteState.generation}`;
    if (walkingRouteRenderFailure.current === identity) return;
    walkingRouteRenderFailure.current = identity;
    onWalkingRouteRenderFailure?.(walkingRouteState.generation);
  }, [
    onWalkingRouteRenderFailure,
    rendererRevision,
    routePatternPhase,
    routePatternSprite,
    walkingRouteState,
  ]);
  const squirrelSprites = useMemo(
    () => new NativeUserLocationSprites(Image.resolveAssetSource, rendererRevision),
    [rendererRevision],
  );
  const [squirrelEntries, setSquirrelEntries] = useState(squirrelSprites.snapshot);
  useEffect(() => {
    setSquirrelEntries(squirrelSprites.snapshot());
    const unsubscribe = squirrelSprites.subscribe(() =>
      setSquirrelEntries(squirrelSprites.snapshot()),
    );
    return () => {
      unsubscribe();
      squirrelSprites.dispose();
    };
  }, [squirrelSprites]);
  useEffect(() => {
    if (squirrelRequested) squirrelSprites.start();
  }, [squirrelSprites, squirrelRequested]);
  useEffect(() => {
    squirrelSprites.select(userLocationAvatar, userLocationContextKey);
  }, [squirrelSprites, userLocationAvatar, userLocationContextKey]);

  useEffect(() => {
    onProviderReadyRef.current = onProviderReady;
    onProviderFailureRef.current = onProviderFailure;
  }, [onProviderFailure, onProviderReady]);

  // One binding per mount. The screen remounts this canvas for every provider
  // revision, so the terminal/disposal guards inside the binding are scoped to
  // exactly one attempt.
  const providerBinding = useMemo(
    () =>
      createNativeProviderRenderer({
        onProviderReady: () => {
          cameraReadReady.current = true;
          onProviderReadyRef.current?.();
        },
        onProviderFailure: (reason) => {
          cameraReadReady.current = false;
          onProviderFailureRef.current?.(reason);
        },
      }),
    [],
  );

  const handleSavedPlaceLayerFailure = useCallback(() => {
    if (savedPlaceFailureRevisionRef.current === rendererRevision) return;
    savedPlaceFailureRevisionRef.current = rendererRevision;
    cameraReadReady.current = false;

    if (providerMode && onProviderFailureRef.current != null) {
      // Saved-place Images report their own registration result, including after
      // the provider renderer has reached ready. Stop that renderer revision and
      // hand the visible failure to the existing provider recovery presentation.
      providerBinding.dispose();
      onProviderFailureRef.current('STYLE_LOAD_FAILED');
      return;
    }

    onRendererError('저장 장소 표시를 준비하지 못했습니다.');
  }, [onRendererError, providerBinding, providerMode, rendererRevision]);

  useEffect(() => providerBinding.dispose, [providerBinding]);

  const registrationId = useMemo(
    () => (providerMode ? createNativeV3RegistrationId(rendererRevision) : null),
    [providerMode, rendererRevision],
  );

  const squirrelImageId = squirrelSprites.visible(userLocationAvatar, userLocationContextKey);
  const squirrelReady = squirrelImageId !== null;
  const genericAvatar =
    !squirrelReady &&
    (userLocationAvatar === null || typeof userLocationAvatar?.source === 'object');
  const squirrelFailed =
    !genericAvatar && !squirrelReady && squirrelEntries.every((entry) => entry.phase === 'failed');

  useEffect(() => {
    if (!routeSquirrelRequested || !squirrelFailed || walkingRouteState?.phase !== 'READY') return;
    const identity = `${rendererRevision}:${walkingRouteState.generation}`;
    if (walkingRouteRenderFailure.current === identity) return;
    walkingRouteRenderFailure.current = identity;
    onWalkingRouteRenderFailure?.(walkingRouteState.generation);
  }, [
    squirrelFailed,
    onWalkingRouteRenderFailure,
    rendererRevision,
    routeSquirrelRequested,
    walkingRouteState,
  ]);

  const registrationGate = useMemo(
    () =>
      registrationId == null
        ? null
        : createNativeV3ImageRegistrationGate({
            registrationId,
            requestedImageCount: remoteV3Assets?.length ?? 0,
            isCurrent: () => activeRendererRevisionRef.current === rendererRevision,
            onReady: () => {
              setRevealedRegistrationId(registrationId);
              setProbeVisible(false);
              providerBinding.onProviderRendererReady();
            },
            onFailure: providerBinding.onDidFailLoadingMap,
          }),
    [providerBinding, registrationId, remoteV3Assets?.length, rendererRevision],
  );

  const providerMapRevealed = canRevealNativeV3ProviderMap(
    providerMode,
    registrationId,
    revealedRegistrationId,
  );
  useLayoutEffect(() => {
    if (entryMapReady && (providerMode ? providerMapRevealed : localFullyRendered))
      entryLocationFocus?.rendererReady(entryRenderer);
    else entryLocationFocus?.rendererPreparing(entryRenderer);
  }, [
    entryLocationFocus,
    entryRenderer,
    entryMapReady,
    providerMode,
    providerMapRevealed,
    localFullyRendered,
  ]);

  useEffect(() => {
    if (providerMode) onProviderPreparing?.();
  }, [providerMode, rendererRevision, onProviderPreparing]);
  useEffect(() => {
    if (!providerMode || providerMapRevealed) return undefined;
    const timeout = setTimeout(
      () => providerBinding.onDidFailLoadingMap(),
      MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
    );
    return () => clearTimeout(timeout);
  }, [providerMode, providerMapRevealed, providerBinding, rendererRevision]);

  // A restored native camera may finish rendering without emitting a region-change
  // event. Sample once after the core gate so optional selectors get an initial
  // viewport too. A newer idle event or retired epoch always wins over this read.
  useEffect(() => {
    if (!providerMapRevealed || !regionalFrame) return;
    let retired = false;
    const sequence = regionalIdleSequence.current;
    const timeout = setTimeout(() => {
      retired = true;
    }, 3000);
    void Promise.resolve()
      .then(() => {
        if (retired || sequence !== regionalIdleSequence.current) return undefined;
        return readRegionalView();
      })
      .then((view) => {
        if (
          !view ||
          retired ||
          !cameraReadReady.current ||
          AppState.currentState !== 'active' ||
          sequence !== regionalIdleSequence.current ||
          activeRendererRevisionRef.current !== rendererRevision
        )
          return;
        clearTimeout(timeout);
        regionalFrame?.onIdle(view);
        regionalIdle.last = view;
        regionalIdle.current?.(view);
        artIdle.last = view;
        artIdle.current?.(view);
      })
      .catch(() => {
        /* Await the next actual idle; keep the vector map visible. */
      });
    return () => {
      retired = true;
      clearTimeout(timeout);
    };
  }, [providerMapRevealed, rendererRevision, readRegionalView]);

  useEffect(() => {
    activeRendererRevisionRef.current = rendererRevision;
    return () => {
      activeRendererRevisionRef.current = -1;
      cameraReadReady.current = false;
      registrationGate?.dispose();
    };
  }, [registrationGate, rendererRevision]);

  const activeImages = useMemo(
    () =>
      collisionProbe?.kind === 'passed' && remoteV3Assets != null
        ? createNativeUserApprovedThemeImages(remoteV3Assets, Image.resolveAssetSource)
        : EMPTY_NATIVE_V3_IMAGES,
    [collisionProbe?.kind, remoteV3Assets],
  );
  const hasCompleteActiveImageBatch =
    Object.keys(activeImages).length === NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.length;

  const mountedV3RegistrationId = collisionProbe?.kind === 'passed' ? registrationId : null;
  const expectedV3ImageIds =
    collisionProbe != null && collisionProbe.kind !== 'failed' ? collisionProbe.expectedIds : [];

  useEffect(() => {
    if (
      collisionProbe?.kind === 'failed' ||
      (providerMode && registrationGate == null) ||
      (providerMode && collisionProbe?.kind === 'passed' && !hasCompleteActiveImageBatch)
    ) {
      providerBinding.onDidFailLoadingMap();
    }
  }, [
    collisionProbe?.kind,
    hasCompleteActiveImageBatch,
    providerBinding,
    providerMode,
    registrationGate,
  ]);

  useEffect(() => {
    const r = searchSnapshot?.selected;
    if (
      !r ||
      r.longitude === null ||
      r.latitude === null ||
      !camera.current ||
      AppState.currentState !== 'active' ||
      !(providerMapRevealed || localFullyRendered) ||
      consumedSearch.current === (searchSnapshot?.selectionRevision ?? 0)
    )
      return;
    consumedSearch.current = searchSnapshot?.selectionRevision ?? 0;
    camera.current.easeTo({
      center: [r.longitude, r.latitude],
      zoom: 17,
      duration: reduceMotion ? 0 : 280,
      padding: { top: 100, bottom: 210, left: 24, right: 24 },
    });
  }, [
    searchSnapshot?.selected,
    searchSnapshot?.selectionRevision,
    providerMapRevealed,
    localFullyRendered,
    reduceMotion,
  ]);
  const routeCameraOwnsInset =
    walkingRouteState?.phase === 'ACQUIRING' ||
    walkingRouteState?.phase === 'REQUESTING' ||
    walkingRouteState?.phase === 'READY';
  const listFocusInput = {
    presentation: savedPlaceListFocus,
    collection: savedPlaceCollection ?? null,
    camera: camera.current,
    ready: providerMapRevealed,
    viewport,
    active: savedPlaceListFocusActive && AppState.currentState === 'active',
    routePadding: walkingRouteCameraPadding,
    routeCameraOwnsInset,
    onCameraMoved: invalidateWalkingRouteFrame,
    currentZoom: zoom.current,
    minimumZoom: SAVED_PLACE_MAP_LABEL_MIN_ZOOM,
    reduceMotion,
  };
  const mapContentInset = routeCameraOwnsInset
    ? EMPTY_NATIVE_SAVED_PLACE_MAP_INSET
    : (getNativeSavedPlaceListFocusContentInset(listFocusInput) ??
      walkingRouteCameraPadding ??
      EMPTY_NATIVE_SAVED_PLACE_MAP_INSET);
  useEffect(() => {
    if (returnFocusPinId === null || !returnFocusReady || !providerMapRevealed) return undefined;

    const task = InteractionManager.runAfterInteractions(() => {
      const target = findNodeHandle(favoriteControlRefs.current.get(returnFocusPinId) ?? null);
      if (target === null) return;
      AccessibilityInfo.setAccessibilityFocus(target);
      onReturnFocusConsumed?.();
    });

    return () => task.cancel();
  }, [onReturnFocusConsumed, providerMapRevealed, returnFocusPinId, returnFocusReady]);

  useEffect(() => {
    if (!listFocusInput.active || !savedPlaceListFocus?.intent) {
      listFocusAdapter.update(listFocusInput);
      return;
    }
    // Selecting a card also replaces the sheet, removes the footer and changes
    // Map.contentInset. An imperative stop in this commit can be cancelled by
    // the ensuing native layout. Let that layout commit before moving; a newer
    // layout/selection cancels these frames instead of consuming its intent.
    let frame = requestAnimationFrame(() => {
      frame = requestAnimationFrame(() => {
        listFocusAdapter.update({
          ...listFocusInput,
          active: listFocusInput.active && AppState.currentState === 'active',
        });
      });
    });
    return () => cancelAnimationFrame(frame);
  }, [
    listFocusAdapter,
    providerMapRevealed,
    reduceMotion,
    savedPlaceCollection,
    savedPlaceListFocus,
    savedPlaceListFocusActive,
    viewport,
    walkingRouteCameraPadding,
    walkingRouteState,
  ]);

  return (
    <View
      style={styles.canvas}
      onTouchStart={
        product
          ? () => {
              Keyboard.dismiss();
              onMapTouchChange?.(true);
            }
          : undefined
      }
      onTouchEnd={
        product
          ? (event) => {
              if (event.nativeEvent.touches.length === 0) onMapTouchChange?.(false);
            }
          : undefined
      }
      onTouchCancel={product ? () => onMapTouchChange?.(false) : undefined}
      onLayout={(event) => {
        const { width, height } = event.nativeEvent.layout;
        setViewport((current) =>
          current.width === width && current.height === height ? current : { width, height },
        );
      }}
    >
      <View
        accessibilityElementsHidden={!providerMapRevealed}
        importantForAccessibility={providerMapRevealed ? 'auto' : 'no-hide-descendants'}
        pointerEvents={providerMapRevealed ? 'auto' : 'none'}
        style={[styles.canvas, providerMapRevealed ? null : styles.concealedProviderMap]}
        testID="native-map-renderer-surface"
      >
        <MapLibreMap
          key={`pinpop-local-map-${rendererRevision}`}
          ref={map}
          {...createNativeMapViewProps(regionalStyle.style)}
          {...(activeValidation && !providerMode
            ? createNativeMapViewProps(activeValidation.style)
            : {})}
          style={styles.canvas}
          contentInset={mapContentInset}
          onRegionWillChange={(event) => {
            if (activeRendererRevisionRef.current !== rendererRevision) return;
            if (event.nativeEvent.userInteraction) {
              entryLocationFocus?.cancel(entryLocationEpoch);
              onMapTouchChange?.(true);
            }
          }}
          onRegionIsChanging={(event) => {
            if (activeRendererRevisionRef.current !== rendererRevision) return;
            if (event.nativeEvent.userInteraction) {
              entryLocationFocus?.cancel(entryLocationEpoch);
              onMapTouchChange?.(true);
            }
          }}
          onRegionDidChange={(event) => {
            if (activeRendererRevisionRef.current !== rendererRevision) return;
            regionalIdleSequence.current++;
            zoom.current = event.nativeEvent.zoom;
            if (regionalPilot && providerMode && probeVisible) {
              const center = event.nativeEvent.center;
              setRegionalProbeCenter((current) =>
                current[0] === center[0] && current[1] === center[1] ? current : center,
              );
            }
            regionalFrame?.onIdle(event.nativeEvent);
            pendingRegionalView.current = event.nativeEvent;
            // RegionDidChange is already the settled camera event. A full-render
            // callback may precede it, so raster demand must not wait for another.
            artIdle.last = event.nativeEvent;
            artIdle.current?.(event.nativeEvent);
          }}
          onWillStartLoadingMap={
            regionalFrame
              ? () => {
                  cameraReadReady.current = false;
                  if (!loadedStyle.current || replacingStyle.current) return;
                  replacingStyle.current = true;
                  setRevealedRegistrationId(null);
                  regionalFrame.onStyleReload();
                }
              : undefined
          }
          onDidFinishLoadingStyle={
            regionalFrame
              ? () => {
                  if (loadedStyle.current && !replacingStyle.current) {
                    cameraReadReady.current = false;
                    replacingStyle.current = true;
                    setRevealedRegistrationId(null);
                    regionalFrame.onStyleReload();
                  }
                  loadedStyle.current = true;
                }
              : undefined
          }
          onDidFinishLoadingMap={() => {
            if (activeRendererRevisionRef.current !== rendererRevision || replacingStyle.current)
              return;
            if (providerMode) {
              registrationGate?.onMapLoaded();
              return;
            }

            cameraReadReady.current = true;
            onReady();
          }}
          onDidFailLoadingMap={() => {
            if (providerMode) {
              // Optional raster errors after provider reveal cannot conceal or
              // recreate the usable geometry map. SDK has no per-source ACK.
              if (
                providerMapRevealed &&
                regionalFrame?.mode === 'illustrated' &&
                artPresentation.current.status === 'mounted' &&
                artPresentation.current.epoch === rendererRevision &&
                artPresentation.current.revision === regionalFrame.artRevision
              ) {
                artPresentation.current.status = 'fallback';
                regionalPilot?.onArtStatus?.('fallback');
                regionalFrame.onArtFailure?.(artPresentation.current.region);
                return;
              }
              providerBinding.onDidFailLoadingMap();
              return;
            }

            cameraReadReady.current = false;
            onRendererError('로컬 MapLibre 지도를 불러오지 못했습니다.');
          }}
          onDidFinishRenderingFrameFully={() => {
            if (providerMode) registrationGate?.onMapFullyRendered();
            else setLocalFullyRendered(true);
          }}
          onDidFinishRenderingMapFully={() => {
            if (pendingRegionalView.current) {
              const view = pendingRegionalView.current;
              pendingRegionalView.current = null;
              regionalIdle.last = view;
              regionalIdle.current?.(view);
            }
            if (providerMode) {
              registrationGate?.onMapFullyRendered();
            } else setLocalFullyRendered(true);
          }}
        >
          <Camera
            ref={camera}
            initialViewState={
              regionalFrame?.initialView ??
              (activeValidation
                ? { center: [126.978, 37.5665], zoom: activeValidation.zoom, bearing: 0, pitch: 0 }
                : regionalPilot?.cameraIntent
                  ? {
                      center: regionalPilot.cameraIntent.center,
                      zoom: regionalPilot.cameraIntent.zoom,
                      bearing: 0,
                      pitch: 0,
                    }
                  : createNativeMapInitialViewState())
            }
          />

          {providerMode && collisionProbe?.kind !== 'failed' ? (
            <Images
              key={
                collisionProbe?.kind === 'passed' ? 'pinpop-v3-active-images' : 'pinpop-v3-probe'
              }
              images={activeImages}
              registrationId={mountedV3RegistrationId ?? undefined}
              onImageRegistration={(event: { readonly nativeEvent: unknown }) =>
                registrationGate?.onNativeRegistration(event.nativeEvent)
              }
              onImageMissing={(event) => {
                const imageId = event.nativeEvent.image;
                const action = classifyNativeV3MissingImage(
                  mountedV3RegistrationId,
                  createNativeV3RegistrationId(activeRendererRevisionRef.current),
                  expectedV3ImageIds,
                  imageId,
                );

                if (action === 'fail-active') {
                  providerBinding.onDidFailLoadingMap();
                  return;
                }

                if (action === 'record-probe') {
                  setCollisionProbe((current) =>
                    current == null
                      ? { kind: 'failed' }
                      : recordNativeV3MissingImage(current, imageId),
                  );
                }
              }}
            />
          ) : null}

          {squirrelRequested
            ? squirrelEntries
                .filter((entry) => entry.phase !== 'failed')
                .map((entry) => (
                  <Images
                    key={entry.imageId}
                    images={entry.images}
                    registrationId={entry.registrationId}
                    onImageRegistration={(event: { readonly nativeEvent: unknown }) =>
                      entry.gate.onNativeRegistration(event.nativeEvent)
                    }
                    onImageMissing={(event) => entry.gate.onImageMissing(event.nativeEvent.image)}
                  />
                ))
            : null}

          {/* Reuse a successful sprite through route clear/restart. Failed
              attempts use a new image name to avoid retained native bitmaps. */}
          {Object.hasOwn(routePatternEntry.images, routePatternEntry.imageId) ? (
            <Images
              key={routePatternEntry.registrationId}
              images={routePatternEntry.images}
              registrationId={routePatternEntry.registrationId}
              onImageRegistration={(event: { readonly nativeEvent: unknown }) =>
                routePatternEntry.gate.onNativeRegistration(event.nativeEvent)
              }
              onImageMissing={(event) => routePatternSprite.onImageMissing(event.nativeEvent.image)}
            />
          ) : null}

          {providerMode && probeVisible && collisionProbe?.kind !== 'failed' ? (
            <GeoJSONSource
              id={NATIVE_V3_COLLISION_PROBE_SOURCE_ID}
              data={regionalPilot ? regionalProbeData : NATIVE_V3_COLLISION_PROBE_DATA}
            >
              {(remoteV3Assets ?? []).map((entry, index) => (
                <Layer
                  key={entry.logicalId}
                  id={nativeV3ProbeLayerId(index)}
                  type="symbol"
                  layout={{
                    'icon-image': entry.logicalId,
                    'icon-allow-overlap': true,
                    'icon-ignore-placement': true,
                    'icon-size': 0.001,
                  }}
                  paint={{ 'icon-opacity': 0.001 }}
                />
              ))}
            </GeoJSONSource>
          ) : null}

          {remoteStyle &&
          providerMapRevealed &&
          regionalFrame?.mode === 'enhanced' &&
          !regionalFrame.blocked &&
          !regionalStyle.failure ? (
            <RegionalDecoration
              original={remoteStyle}
              epoch={rendererRevision}
              idle={regionalIdle}
              queryBuildings={queryRegionalBuildings}
              queryCoverage={queryRegionalCoverage}
              onFailure={regionalFrame.onFailure}
              onStatus={regionalPilot?.onStatus}
            />
          ) : null}

          {remoteStyle &&
          providerMapRevealed &&
          regionalFrame?.mode === 'illustrated' &&
          !regionalFrame.blocked &&
          !regionalStyle.failure ? (
            <RegionalArtDecoration
              key={`art-${rendererRevision}-${regionalFrame.artRevision}`}
              original={remoteStyle}
              epoch={rendererRevision}
              idle={artIdle}
              history={regionalFrame.artHistory}
              blockedRegion={
                regionalFrame.artBlocked ? (regionalFrame.activeArtRegion ?? 'seongsu') : undefined
              }
              onStatus={(status, region) => {
                artPresentation.current = {
                  status,
                  epoch: rendererRevision,
                  revision: regionalFrame.artRevision,
                  region,
                };
                regionalPilot?.onArtStatus?.(status);
                regionalFrame.onArtStatus?.(status, region);
                if (status === 'fallback') regionalFrame.onArtFailure?.(region);
              }}
            />
          ) : null}

          {walkingRouteProjection.data === null ? null : (
            <GeoJSONSource
              id={NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID}
              data={walkingRouteProjection.data}
            >
              {routePatternPhase !== 'failed' ? (
                <Layer
                  id={NATIVE_SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID}
                  type="line"
                  filter={['==', ['geometry-type'], 'LineString']}
                  layout={{ 'line-cap': 'round', 'line-join': 'round' }}
                  paint={NATIVE_WALKING_ROUTE_GROUND_PAINT}
                />
              ) : null}
              {routePatternPhase === 'ready' ? (
                <Layer
                  id={NATIVE_SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID}
                  type="symbol"
                  filter={['==', ['geometry-type'], 'LineString']}
                  layout={{
                    ...NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT,
                    'icon-image': routePatternEntry.imageId,
                  }}
                  paint={NATIVE_WALKING_ROUTE_FOOTPRINT_PAINT}
                />
              ) : null}
            </GeoJSONSource>
          )}

          {product &&
            searchSnapshot?.selected &&
            searchSnapshot.selected.longitude !== null &&
            searchSnapshot.selected.latitude !== null && (
              <Marker
                testID="map-search-acorn-pin"
                lngLat={[searchSnapshot.selected.longitude, searchSnapshot.selected.latitude]}
                anchor="center"
              >
                <Image
                  source={SAVED_PLACE_MARKER_MODULE}
                  resizeMode="contain"
                  style={{ width: 56, height: 56 }}
                  accessible={false}
                />
              </Marker>
            )}
          {product ? (
            <SavedPlaceMapLayers
              collection={
                searchSnapshot?.selected != null &&
                searchSnapshot.selected.kind !== 'ADDRESS' &&
                searchSnapshot.savedCardId &&
                savedPlaceCollection
                  ? {
                      ...savedPlaceCollection,
                      geoJson: {
                        ...savedPlaceCollection.geoJson,
                        features: savedPlaceCollection.geoJson.features.filter(
                          (f) => f.properties.cardId !== searchSnapshot.savedCardId,
                        ),
                      },
                    }
                  : savedPlaceCollection
              }
              camera={camera}
              generation={rendererRevision}
              zoom={zoom}
              showText={providerMode || activeValidation !== undefined}
              onSelect={onSavedPlaceSelect}
              onFailure={handleSavedPlaceLayerFailure}
            />
          ) : (
            <>
              <GeoJSONSource
                id={NATIVE_MAP_SOURCE_ID}
                data={presentation.footprints as unknown as GeoJSON.FeatureCollection}
              >
                <Layer
                  id={NATIVE_MAP_FILL_LAYER_ID}
                  type="fill"
                  paint={NATIVE_MAP_LAYER_PAINT.fill}
                />
                <Layer
                  id={NATIVE_MAP_OUTLINE_LAYER_ID}
                  type="line"
                  paint={NATIVE_MAP_LAYER_PAINT.outline}
                />
              </GeoJSONSource>

              {presentation.markers.map((marker) => (
                <Marker key={marker.id} lngLat={marker.anchor} anchor="bottom">
                  <View className="items-center">
                    <View
                      accessibilityLabel={`${marker.name} · ${translateText(marker.message)}`}
                      className="rounded-full border-2 px-2 py-1"
                      style={NATIVE_MAP_MARKER_STYLES.badge}
                    >
                      <Text
                        className="text-[10px] font-extrabold"
                        style={[
                          NATIVE_MAP_MARKER_STYLES.content,
                          {
                            fontFamily: resolveNativeKakaoOtfFamily(
                              Platform.OS === 'ios' ? 'ios' : 'android',
                              '800',
                            ),
                          },
                        ]}
                      >
                        {translateText(marker.message)}
                      </Text>
                    </View>
                    <View
                      className="-mt-px h-2 w-2 rotate-45"
                      style={NATIVE_MAP_MARKER_STYLES.pointer}
                    />
                  </View>
                </Marker>
              ))}

              {/* Interactive favorite annotations intentionally stay above the style-layer
              location decoration when they overlap, so their 56dp controls remain reachable. */}
              {favoritePins.map((pin) => (
                <Marker
                  key={pin.pinId}
                  lngLat={pin.anchor}
                  anchor={MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.anchor}
                >
                  <FavoriteMarkerControl
                    pin={pin}
                    selected={selectedFavoritePinId === pin.pinId}
                    controlRef={(node) => favoriteControlRefs.current.set(pin.pinId, node)}
                    onActivate={() => {
                      entryLocationFocus?.cancel();
                      onFavoriteActivate?.(pin.pinId);
                    }}
                  />
                </Marker>
              ))}
            </>
          )}

          {product &&
          walkingRouteProjection.data !== null &&
          routeSquirrelRequested &&
          squirrelReady ? (
            <Layer
              id={NATIVE_SAVED_PLACE_WALKING_ROUTE_SQUIRREL_LAYER_ID}
              source={NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID}
              type="symbol"
              filter={['==', ['geometry-type'], 'Point']}
              layout={{
                ...NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT,
                'icon-image': squirrelImageId!,
              }}
            />
          ) : null}

          {product &&
          walkingRouteProjection.data !== null &&
          routeSquirrelRequested &&
          genericAvatar ? (
            <Layer
              id={NATIVE_SAVED_PLACE_WALKING_ROUTE_SQUIRREL_LAYER_ID}
              source={NATIVE_SAVED_PLACE_WALKING_ROUTE_SOURCE_ID}
              type="circle"
              filter={['==', ['geometry-type'], 'Point']}
              paint={{
                'circle-radius': 7,
                'circle-color': nativeLightTokens.color.primary,
                'circle-stroke-color': nativeLightTokens.color.onPrimary,
                'circle-stroke-width': 2,
              }}
            />
          ) : null}

          <NativeUserLocationSquirrelLayer
            mounted={userLocationMounted && (squirrelReady || genericAvatar)}
            generic={genericAvatar}
            imageId={squirrelImageId ?? undefined}
          />
        </MapLibreMap>
      </View>

      {providerMode && !providerMapRevealed ? (
        <View
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
          pointerEvents="auto"
          style={styles.providerConcealment}
          testID="native-v3-provider-concealment"
        />
      ) : null}
    </View>
  );
}
