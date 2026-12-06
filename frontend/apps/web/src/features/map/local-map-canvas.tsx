'use client';

import 'maplibre-gl/dist/maplibre-gl.css';
import { lightTokens } from '@pinpop/design-system/tokens';

import { useEffect, useRef } from 'react';
import type {
  ExpressionSpecification,
  GeoJSONSource,
  Map as MapLibreMap,
  MapLayerMouseEvent,
  Marker,
} from 'maplibre-gl';
import {
  MAP_SEMANTIC_STYLE,
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  type MapThemeCompatibilityReason,
} from '@pinpop/shared';
import type {
  SavedPlaceMapPreviewCollection,
  SavedPlaceMapPreviewLibraryCategory,
  SavedPlaceMapPreviewText,
} from '@pinpop/shared/saved-place-map-preview';
import {
  projectSavedPlaceWalkingRouteGeoJson,
  type SavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

import {
  WEB_MAP_FILL_LAYER_ID,
  WEB_MAP_LAYER_PAINT,
  WEB_MAP_MARKER_VISUAL_STYLE,
  WEB_MAP_OUTLINE_LAYER_ID,
  WEB_MAP_SOURCE_ID,
  createWebMapOptions,
  syncWebMapFootprints,
  type WebMapMarker,
  type WebMapPresentation,
} from './local-map-model';
import type { WebProviderRendererFailure } from './provider-map-model';
import {
  attachProviderRenderer,
  reportProviderBootstrapFailure,
  type ProviderOverlayMutationRunner,
  type ProviderRendererActivation,
  type ProviderRendererHandle,
} from './provider-renderer';
import {
  SAVED_PLACE_MARKER_ASSET,
  SAVED_PLACE_MARKER_ASSETS,
  SAVED_PLACE_MARKER_OFFSET,
} from './saved-place-marker-asset';
import currentLocationSquirrel from './assets/pinpop-current-location-squirrel-painted-v1.png';
import {
  createWebWalkingRoutePattern,
  WALKING_ROUTE_FOOTPRINT_LAYOUT,
  WALKING_ROUTE_FOOTPRINT_PAINT,
  WALKING_ROUTE_GROUND_PAINT,
} from './saved-place-walking-route-art';
import {
  resolveSavedPlaceWalkingRouteFrameCoordinates,
  shouldFrameSavedPlaceWalkingRoute,
  type SavedPlaceWalkingRouteFrameIdentity,
} from './saved-place-walking-route-frame';

interface LocalMapCanvasProps {
  readonly overlayMode: 'saved' | 'validation';
  readonly presentation: WebMapPresentation;
  readonly rendererRevision: number;
  readonly onReady: () => void;
  readonly onRendererError: (message: string) => void;
  /**
   * Non-null only after a valid MapTiler resolution. While set, the renderer
   * reports through the provider callbacks and raw MapLibre error objects are
   * discarded instead of being forwarded as local renderer copy.
   */
  readonly remoteStyleUrl?: string | null;
  readonly onProviderReady?: () => void;
  readonly onProviderFailure?: (
    reason: WebProviderRendererFailure,
    compatibilityReason?: MapThemeCompatibilityReason,
  ) => void;
  readonly savedPlaceCollection?: SavedPlaceMapPreviewCollection | null;
  readonly onSavedPlaceHover?: (cardId: string | null) => void;
  readonly onSavedPlaceActivate?: (cardId: string, returnFocus: HTMLElement) => void;
  readonly walkingRouteState?: SavedPlaceWalkingRouteState;
  readonly onWalkingRouteRenderFailure?: (generation: number) => void;
}

const FAVORITE_ASSET = SAVED_PLACE_MARKER_ASSET;
export const SAVED_PLACE_MAP_SOURCE_ID = 'pinpop-saved-place-map-preview';
export const SAVED_PLACE_MAP_HIT_LAYER_ID = 'pinpop-saved-place-map-preview-hit';
export const SAVED_PLACE_MAP_SYMBOL_LAYER_ID = 'pinpop-saved-place-map-preview-symbol';
export const SAVED_PLACE_MAP_CLUSTER_LAYER_ID = 'pinpop-saved-place-map-preview-cluster';
export const SAVED_PLACE_MAP_CLUSTER_COUNT_LAYER_ID =
  'pinpop-saved-place-map-preview-cluster-count';
export const SAVED_PLACE_MAP_LABEL_LAYER_ID = 'pinpop-saved-place-map-preview-label';
export const SAVED_PLACE_MAP_PIN_MIN_ZOOM = 15;
export const SAVED_PLACE_MAP_LABEL_MIN_ZOOM = 17;
export const SAVED_PLACE_MAP_CLUSTER_MAX_ZOOM = SAVED_PLACE_MAP_PIN_MIN_ZOOM - 1;
export const SAVED_PLACE_MAP_CLUSTER_RADIUS = 56;
export const SAVED_PLACE_WALKING_ROUTE_SOURCE_ID = 'pinpop-saved-place-walking-route';
export const SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID = 'pinpop-saved-place-walking-route-casing';
export const SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID = 'pinpop-saved-place-walking-route-main';

const CURRENT_LOCATION_SQUIRREL_URL = currentLocationSquirrel.src;

const SAVED_PLACE_MAP_CLUSTER_FILL = lightTokens.color.categoryCafeFill;
const SAVED_PLACE_MAP_CLUSTER_OUTLINE = lightTokens.color.categoryCafeInk;
const SAVED_PLACE_MAP_CLUSTER_TEXT = lightTokens.color.categoryCafeInk;

type SavedPlaceMapCategoryIcon = SavedPlaceMapPreviewLibraryCategory;

const SAVED_PLACE_MAP_CATEGORY_ICON_PIXEL_RATIO = 2;
const SAVED_PLACE_MAP_CATEGORIES = [
  'POPUP',
  'EXHIBITION',
  'CAFE',
  'FOOD',
  'OTHER',
] as const satisfies readonly SavedPlaceMapCategoryIcon[];
const SAVED_PLACE_MAP_CATEGORY_ICON_IDS: Readonly<Record<SavedPlaceMapCategoryIcon, string>> =
  Object.freeze({
    POPUP: 'pinpop-saved-place-category-popup',
    EXHIBITION: 'pinpop-saved-place-category-exhibition',
    CAFE: 'pinpop-saved-place-category-cafe',
    FOOD: 'pinpop-saved-place-category-food',
    OTHER: 'pinpop-saved-place-category-other',
  });
const SAVED_PLACE_MAP_CATEGORY_COLORS: Readonly<Record<SavedPlaceMapCategoryIcon, string>> =
  Object.freeze({
    POPUP: lightTokens.color.navigationSelected,
    EXHIBITION: MAP_SEMANTIC_STYLE.fallbackMarker,
    CAFE: lightTokens.color.categoryCafeInk,
    FOOD: lightTokens.color.categoryFoodInk,
    OTHER: lightTokens.color.navigationLabel,
  });

const EMPTY_SAVED_PLACE_COLLECTION = {
  type: 'FeatureCollection',
  features: [],
} as const;

export function resolveSavedPlaceMapCategoryIcon(
  preview: Pick<SavedPlaceMapPreviewText, 'libraryCategory' | 'displayCategoryLabel'>,
): SavedPlaceMapCategoryIcon {
  return preview.libraryCategory;
}

function createSavedPlaceCategoryIcon(category: SavedPlaceMapCategoryIcon): ImageData {
  const canvas = document.createElement('canvas');
  canvas.width = 40;
  canvas.height = 40;
  const context = canvas.getContext('2d', { willReadFrequently: true });

  if (context === null) {
    throw new Error('Saved-place category icon canvas is unavailable.');
  }

  context.scale(
    SAVED_PLACE_MAP_CATEGORY_ICON_PIXEL_RATIO,
    SAVED_PLACE_MAP_CATEGORY_ICON_PIXEL_RATIO,
  );
  context.lineCap = 'round';
  context.lineJoin = 'round';
  context.lineWidth = 1.4;
  context.fillStyle = lightTokens.color.surface;
  context.strokeStyle = SAVED_PLACE_MAP_CATEGORY_COLORS[category];
  context.beginPath();
  context.arc(10, 10, 8.6, 0, Math.PI * 2);
  context.fill();
  context.stroke();

  context.fillStyle = SAVED_PLACE_MAP_CATEGORY_COLORS[category];
  context.strokeStyle = SAVED_PLACE_MAP_CATEGORY_COLORS[category];
  context.lineWidth = 1.5;

  if (category === 'POPUP') {
    context.beginPath();
    context.moveTo(10, 4.4);
    context.lineTo(11.4, 8.6);
    context.lineTo(15.6, 10);
    context.lineTo(11.4, 11.4);
    context.lineTo(10, 15.6);
    context.lineTo(8.6, 11.4);
    context.lineTo(4.4, 10);
    context.lineTo(8.6, 8.6);
    context.closePath();
    context.fill();
  } else if (category === 'EXHIBITION') {
    context.strokeRect(5.1, 5.4, 9.8, 9.2);
    context.beginPath();
    context.arc(12.2, 8.1, 1, 0, Math.PI * 2);
    context.stroke();
    context.beginPath();
    context.moveTo(5.8, 13.2);
    context.lineTo(8.6, 10.3);
    context.lineTo(10.7, 12.2);
    context.lineTo(12.2, 10.8);
    context.lineTo(14.3, 13.1);
    context.stroke();
  } else if (category === 'CAFE') {
    context.beginPath();
    context.moveTo(5.6, 8.2);
    context.lineTo(12.6, 8.2);
    context.lineTo(12, 12.7);
    context.quadraticCurveTo(9.1, 14.2, 6.2, 12.7);
    context.closePath();
    context.stroke();
    context.beginPath();
    context.arc(12.7, 10.3, 2.1, -Math.PI / 2, Math.PI / 2);
    context.stroke();
    context.beginPath();
    context.moveTo(7.5, 6.5);
    context.quadraticCurveTo(6.7, 5.5, 7.6, 4.6);
    context.moveTo(10.2, 6.5);
    context.quadraticCurveTo(9.4, 5.5, 10.3, 4.6);
    context.stroke();
  } else if (category === 'FOOD') {
    context.beginPath();
    context.moveTo(5.7, 5.1);
    context.lineTo(5.7, 8.7);
    context.moveTo(7.3, 5.1);
    context.lineTo(7.3, 8.7);
    context.moveTo(8.9, 5.1);
    context.lineTo(8.9, 8.7);
    context.moveTo(5.7, 8.7);
    context.quadraticCurveTo(7.3, 10.1, 8.9, 8.7);
    context.moveTo(7.3, 9.4);
    context.lineTo(7.3, 15);
    context.moveTo(12.2, 5.1);
    context.quadraticCurveTo(15, 7.1, 13.8, 10.4);
    context.lineTo(13.8, 15);
    context.stroke();
  } else {
    context.beginPath();
    context.moveTo(10, 15.4);
    context.bezierCurveTo(8.4, 13.3, 6.3, 10.7, 6.3, 8.6);
    context.arc(10, 8.6, 3.7, Math.PI, 0);
    context.bezierCurveTo(13.7, 10.7, 11.6, 13.3, 10, 15.4);
    context.closePath();
    context.fill();
    context.fillStyle = lightTokens.color.surface;
    context.beginPath();
    context.arc(10, 8.5, 1.3, 0, Math.PI * 2);
    context.fill();
  }

  return context.getImageData(0, 0, canvas.width, canvas.height);
}

function ensureSavedPlaceCategoryIcons(map: MapLibreMap): void {
  for (const category of SAVED_PLACE_MAP_CATEGORIES) {
    const imageId = SAVED_PLACE_MAP_CATEGORY_ICON_IDS[category];
    if (map.hasImage(imageId)) continue;
    map.addImage(imageId, createSavedPlaceCategoryIcon(category), {
      pixelRatio: SAVED_PLACE_MAP_CATEGORY_ICON_PIXEL_RATIO,
    });
  }
}

export function createSavedPlaceOverlayData(collection: SavedPlaceMapPreviewCollection | null) {
  if (collection === null) return EMPTY_SAVED_PLACE_COLLECTION;
  return {
    type: 'FeatureCollection' as const,
    features: collection.geoJson.features.map((feature) => ({
      ...feature,
      properties: { cardId: feature.properties.cardId },
    })),
  };
}

/** Text remains in a private style lookup; the clustered GeoJSON contains identity/geometry only. */
export function createSavedPlaceLabelExpression(
  collection: SavedPlaceMapPreviewCollection | null,
): ExpressionSpecification {
  const labels = Object.fromEntries(
    (collection?.mapPinCardIds ?? []).flatMap((cardId) => {
      const preview = collection?.previewByCardId.get(cardId);
      return preview
        ? [
            [
              cardId,
              {
                name: preview.displayName,
                icon: SAVED_PLACE_MAP_CATEGORY_ICON_IDS[resolveSavedPlaceMapCategoryIcon(preview)],
              },
            ],
          ]
        : [];
    }),
  );
  const label: ExpressionSpecification = [
    'coalesce',
    ['get', ['get', 'cardId'], ['literal', labels]],
    ['literal', {}],
  ];
  return [
    'format',
    ['image', ['coalesce', ['get', 'icon', label], SAVED_PLACE_MAP_CATEGORY_ICON_IDS.OTHER]],
    {},
    ' ',
    {},
    ['coalesce', ['get', 'name', label], ''],
    {},
  ];
}

function createMarkerElement(marker: WebMapMarker): HTMLButtonElement {
  const element = document.createElement('button');
  const content = document.createElement('span');
  const pointer = document.createElement('span');

  element.type = 'button';
  element.title = `${marker.name}: ${marker.message}`;
  element.setAttribute('aria-label', element.title);
  content.textContent = 'P';
  pointer.setAttribute('aria-hidden', 'true');

  Object.assign(element.style, {
    alignItems: 'center',
    background: WEB_MAP_MARKER_VISUAL_STYLE.background,
    border: `3px solid ${WEB_MAP_MARKER_VISUAL_STYLE.outline}`,
    borderRadius: '15px',
    boxShadow: '0 8px 22px color-mix(in srgb, var(--pp-color-content-primary) 28%, transparent)',
    color: WEB_MAP_MARKER_VISUAL_STYLE.content,
    cursor: 'pointer',
    display: 'flex',
    fontFamily: 'var(--font-system-sans)',
    fontSize: '12px',
    fontWeight: '800',
    height: '38px',
    justifyContent: 'center',
    position: 'relative',
    width: '38px',
  });
  Object.assign(content.style, {
    position: 'relative',
    zIndex: '1',
  });
  Object.assign(pointer.style, {
    background: WEB_MAP_MARKER_VISUAL_STYLE.pointerBackground,
    borderBottom: `3px solid ${WEB_MAP_MARKER_VISUAL_STYLE.outline}`,
    borderRight: `3px solid ${WEB_MAP_MARKER_VISUAL_STYLE.outline}`,
    bottom: '-6px',
    height: '12px',
    left: '4px',
    position: 'absolute',
    transform: 'rotate(45deg)',
    width: '12px',
  });
  element.append(content, pointer);

  return element;
}

function createCurrentLocationSquirrelElement(): HTMLDivElement {
  const element = document.createElement('div');
  const image = document.createElement('img');
  element.setAttribute('role', 'img');
  element.setAttribute('aria-label', '현재 위치');
  Object.assign(element.style, {
    alignItems: 'center',
    background: lightTokens.color.surface,
    border: `3px solid ${lightTokens.color.primary}`,
    borderRadius: '999px',
    boxShadow: '0 6px 18px color-mix(in srgb, var(--pp-color-content-primary) 24%, transparent)',
    display: 'flex',
    height: '52px',
    justifyContent: 'center',
    overflow: 'hidden',
    width: '52px',
  });
  image.alt = '';
  image.draggable = false;
  image.src = CURRENT_LOCATION_SQUIRREL_URL;
  Object.assign(image.style, {
    height: '46px',
    objectFit: 'contain',
    width: '46px',
  });
  element.append(image);
  return element;
}

export function LocalMapCanvas({
  overlayMode,
  presentation,
  rendererRevision,
  onReady,
  onRendererError,
  remoteStyleUrl = null,
  onProviderReady,
  onProviderFailure,
  savedPlaceCollection = null,
  onSavedPlaceHover,
  onSavedPlaceActivate,
  walkingRouteState,
  onWalkingRouteRenderFailure,
}: LocalMapCanvasProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const mapRef = useRef<MapLibreMap | null>(null);
  const providerHandleRef = useRef<ProviderRendererHandle | null>(null);
  const markersRef = useRef<Marker[]>([]);
  const walkingRouteMarkerRef = useRef<Marker | null>(null);
  const framedWalkingRouteRef = useRef<SavedPlaceWalkingRouteFrameIdentity<MapLibreMap> | null>(
    null,
  );
  const syncSavedOverlayRef = useRef<(() => void) | null>(null);
  const presentationRef = useRef(presentation);
  const savedPlaceStateRef = useRef({
    collection: savedPlaceCollection,
    onHover: onSavedPlaceHover,
    onActivate: onSavedPlaceActivate,
  });
  const walkingRouteStateRef = useRef(walkingRouteState);

  useEffect(() => {
    presentationRef.current = presentation;
  }, [presentation]);

  useEffect(() => {
    savedPlaceStateRef.current = {
      collection: savedPlaceCollection,
      onHover: onSavedPlaceHover,
      onActivate: onSavedPlaceActivate,
    };
    syncSavedOverlayRef.current?.();
  }, [onSavedPlaceActivate, onSavedPlaceHover, savedPlaceCollection]);

  useEffect(() => {
    walkingRouteStateRef.current = walkingRouteState;
    syncSavedOverlayRef.current?.();
  }, [walkingRouteState]);

  useEffect(() => {
    const container = containerRef.current;

    if (container == null) {
      return;
    }

    const containerElement = container;
    const providerMode = remoteStyleUrl != null;
    let disposed = false;
    let map: MapLibreMap | null = null;
    let providerHandle: ProviderRendererHandle | null = null;
    let styleReady = false;
    let savedOverlayRegistered = false;
    let savedInteractionsRegistered = false;
    let localFavoriteAssetLoading: Promise<void> | null = null;

    async function initializeMap() {
      try {
        const maplibre = await import('maplibre-gl');

        if (disposed) {
          return;
        }

        map = new maplibre.Map(createWebMapOptions(containerElement, remoteStyleUrl));
        mapRef.current = map;
        const initializedMap = map;
        const routePattern = createWebWalkingRoutePattern({
          map: initializedMap,
          isCurrent: () => !disposed && map === initializedMap,
          onChange: () => syncSavedOverlayRef.current?.(),
        });
        const cartographyElement = map.getCanvasContainer();
        cartographyElement.style.visibility = providerMode ? 'hidden' : 'visible';

        map.dragRotate.disable();
        map.touchZoomRotate.disableRotation();
        map.touchPitch.disable();
        map.keyboard.disableRotation();
        map.addControl(
          new maplibre.NavigationControl({
            showCompass: false,
            showZoom: true,
          }),
          'bottom-right',
        );

        const registerPinPopOverlay = (
          providerActivation?: ProviderRendererActivation,
          runProviderOverlayMutation?: ProviderOverlayMutationRunner,
        ) => {
          if (providerActivation !== undefined) styleReady = true;
          const overlayMap = map;
          const isOverlayMapCurrent = () => !disposed && overlayMap != null && map === overlayMap;

          if (overlayMap == null || !isOverlayMapCurrent()) {
            return;
          }

          const runOverlayMutation: ProviderOverlayMutationRunner = (operation) => {
            if (!isOverlayMapCurrent()) return false;
            if (runProviderOverlayMutation !== undefined) {
              return runProviderOverlayMutation(operation) === true && isOverlayMapCurrent();
            }
            operation();
            return isOverlayMapCurrent();
          };

          if (!runOverlayMutation(() => {})) return;

          if (providerActivation !== undefined) {
            containerElement.dataset.themeCandidate = providerActivation.theme.candidateId;
            containerElement.dataset.themeManifestDigest = providerActivation.theme.manifestDigest;
            containerElement.dataset.roadPatterns = providerActivation.theme.roadPatterns;
            containerElement.dataset.subwayTrackPattern =
              providerActivation.theme.subwayTrackPattern;
          }

          const removeWalkingRouteLayers = () => {
            if (overlayMap.getLayer(SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID)) {
              overlayMap.removeLayer(SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID);
            }
            if (overlayMap.getLayer(SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID)) {
              overlayMap.removeLayer(SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID);
            }
            if (overlayMap.getSource(SAVED_PLACE_WALKING_ROUTE_SOURCE_ID)) {
              overlayMap.removeSource(SAVED_PLACE_WALKING_ROUTE_SOURCE_ID);
            }
          };

          const syncWalkingRoute = () => {
            const routeState = walkingRouteStateRef.current;
            try {
              if (routeState?.routeVisible && routeState.response !== null) {
                const patternReady = routePattern.prepare(runOverlayMutation, routeState.generation);
                const routeData = projectSavedPlaceWalkingRouteGeoJson(routeState.response);
                const source = overlayMap.getSource(SAVED_PLACE_WALKING_ROUTE_SOURCE_ID) as
                  GeoJSONSource | undefined;
                if (source === undefined) {
                  if (
                    !runOverlayMutation(() =>
                      overlayMap.addSource(SAVED_PLACE_WALKING_ROUTE_SOURCE_ID, {
                        type: 'geojson',
                        data: routeData,
                      }),
                    )
                  ) {
                    return;
                  }
                } else if (!runOverlayMutation(() => source.setData(routeData))) {
                  return;
                }

                const beforeLayer = [
                  SAVED_PLACE_MAP_CLUSTER_LAYER_ID,
                  SAVED_PLACE_MAP_HIT_LAYER_ID,
                  SAVED_PLACE_MAP_SYMBOL_LAYER_ID,
                  SAVED_PLACE_MAP_LABEL_LAYER_ID,
                ].find((layerId) => overlayMap.getLayer(layerId) !== undefined);
                if (
                  !overlayMap.getLayer(SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID) &&
                  !runOverlayMutation(() =>
                    overlayMap.addLayer(
                      {
                        id: SAVED_PLACE_WALKING_ROUTE_CASING_LAYER_ID,
                        type: 'line',
                        source: SAVED_PLACE_WALKING_ROUTE_SOURCE_ID,
                        layout: { 'line-cap': 'round', 'line-join': 'round' },
                        paint: WALKING_ROUTE_GROUND_PAINT,
                      },
                      beforeLayer,
                    ),
                  )
                ) {
                  return;
                }
                if (
                  patternReady &&
                  !overlayMap.getLayer(SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID) &&
                  !runOverlayMutation(() =>
                    overlayMap.addLayer(
                      {
                        id: SAVED_PLACE_WALKING_ROUTE_MAIN_LAYER_ID,
                        type: 'symbol',
                        source: SAVED_PLACE_WALKING_ROUTE_SOURCE_ID,
                        layout: WALKING_ROUTE_FOOTPRINT_LAYOUT,
                        paint: WALKING_ROUTE_FOOTPRINT_PAINT,
                      },
                      beforeLayer,
                    ),
                  )
                ) {
                  return;
                }

                if (
                  shouldFrameSavedPlaceWalkingRoute(
                    framedWalkingRouteRef.current,
                    overlayMap,
                    routeState.generation,
                  )
                ) {
                  const coordinates = resolveSavedPlaceWalkingRouteFrameCoordinates(
                    routeState.origin,
                    routeState.response.route.geometry.coordinates,
                  );
                  const first = coordinates[0];
                  if (first !== undefined) {
                    const firstPoint: [number, number] = [first[0], first[1]];
                    const bounds = new maplibre.LngLatBounds(firstPoint, firstPoint);
                    for (const coordinate of coordinates.slice(1)) {
                      bounds.extend([coordinate[0], coordinate[1]]);
                    }
                    const reduceMotion = window.matchMedia(
                      '(prefers-reduced-motion: reduce)',
                    ).matches;
                    if (
                      runOverlayMutation(() =>
                        overlayMap.fitBounds(bounds, {
                          duration: reduceMotion ? 0 : 600,
                          maxZoom: 17,
                          padding: { top: 88, right: 44, bottom: 300, left: 44 },
                        }),
                      )
                    ) {
                      framedWalkingRouteRef.current = {
                        map: overlayMap,
                        generation: routeState.generation,
                      };
                    }
                  }
                }
              } else {
                runOverlayMutation(removeWalkingRouteLayers);
              }

              if (routeState?.squirrelVisible && routeState.origin !== null) {
                const origin = routeState.origin;
                if (walkingRouteMarkerRef.current === null) {
                  const marker = new maplibre.Marker({
                    element: createCurrentLocationSquirrelElement(),
                    anchor: 'center',
                  }).setLngLat([origin.longitude, origin.latitude]);
                  walkingRouteMarkerRef.current = marker;
                  if (!runOverlayMutation(() => marker.addTo(overlayMap))) {
                    walkingRouteMarkerRef.current = null;
                    marker.remove();
                    return;
                  }
                } else {
                  runOverlayMutation(() =>
                    walkingRouteMarkerRef.current?.setLngLat([origin.longitude, origin.latitude]),
                  );
                }
              } else if (walkingRouteMarkerRef.current !== null) {
                const marker = walkingRouteMarkerRef.current;
                walkingRouteMarkerRef.current = null;
                runOverlayMutation(() => marker.remove());
              }
            } catch {
              try {
                runOverlayMutation(removeWalkingRouteLayers);
              } catch {
                // A style revision can invalidate cleanup between guarded mutations.
              }
              const marker = walkingRouteMarkerRef.current;
              walkingRouteMarkerRef.current = null;
              if (marker !== null) {
                try {
                  runOverlayMutation(() => marker.remove());
                } catch {
                  // The route failure is already isolated from the base map.
                }
              }
              if (routeState?.phase === 'READY') {
                onWalkingRouteRenderFailure?.(routeState.generation);
              }
            }
          };

          if (overlayMode === 'validation') {
            if (
              !runOverlayMutation(() =>
                overlayMap.addSource(WEB_MAP_SOURCE_ID, {
                  type: 'geojson',
                  data: presentationRef.current.footprints,
                }),
              )
            ) {
              return;
            }
            if (
              !runOverlayMutation(() =>
                overlayMap.addLayer({
                  id: WEB_MAP_FILL_LAYER_ID,
                  type: 'fill',
                  source: WEB_MAP_SOURCE_ID,
                  paint: WEB_MAP_LAYER_PAINT.fill,
                }),
              )
            ) {
              return;
            }
            if (
              !runOverlayMutation(() =>
                overlayMap.addLayer({
                  id: WEB_MAP_OUTLINE_LAYER_ID,
                  type: 'line',
                  source: WEB_MAP_SOURCE_ID,
                  paint: WEB_MAP_LAYER_PAINT.outline,
                }),
              )
            ) {
              return;
            }

            for (const marker of markersRef.current) {
              if (!runOverlayMutation(() => marker.remove())) return;
            }
            const nextMarkers: Marker[] = [];
            markersRef.current = nextMarkers;

            for (const markerData of presentationRef.current.markers) {
              if (!runOverlayMutation(() => {})) return;
              const popup = new maplibre.Popup({
                closeButton: false,
                closeOnClick: false,
                offset: 24,
              }).setText(`${markerData.name} · ${markerData.message}`);
              const marker = new maplibre.Marker({
                element: createMarkerElement(markerData),
                anchor: 'bottom',
              })
                .setLngLat(markerData.anchor)
                .setPopup(popup);

              nextMarkers.push(marker);
              if (!runOverlayMutation(() => marker.addTo(overlayMap))) return;
              if (!runOverlayMutation(() => marker.togglePopup())) return;
            }
            return;
          }

          syncWalkingRoute();

          const registerSavedLayers = (
            favoriteAsset: typeof FAVORITE_ASSET,
            favorite: ProviderRendererActivation['favorite'],
          ) => {
            const collection = savedPlaceStateRef.current.collection;
            if (
              savedOverlayRegistered &&
              overlayMap.getSource(SAVED_PLACE_MAP_SOURCE_ID) === undefined
            ) {
              savedOverlayRegistered = false;
            }
            if (savedOverlayRegistered) {
              runOverlayMutation(() => {
                const source = overlayMap.getSource(SAVED_PLACE_MAP_SOURCE_ID) as
                  GeoJSONSource | undefined;
                source?.setData(createSavedPlaceOverlayData(collection));
                if (providerMode && overlayMap.getLayer(SAVED_PLACE_MAP_LABEL_LAYER_ID)) {
                  overlayMap.setLayoutProperty(
                    SAVED_PLACE_MAP_LABEL_LAYER_ID,
                    'text-field',
                    createSavedPlaceLabelExpression(collection),
                  );
                }
              });
              return;
            }
            if (collection === null) return;

            containerElement.dataset.favoriteAsset = favoriteAsset.logicalId;
            if (!runOverlayMutation(() => ensureSavedPlaceCategoryIcons(overlayMap))) {
              return;
            }
            if (
              !runOverlayMutation(() =>
                overlayMap.addSource(SAVED_PLACE_MAP_SOURCE_ID, {
                  type: 'geojson',
                  data: createSavedPlaceOverlayData(collection),
                  cluster: true,
                  clusterMaxZoom: SAVED_PLACE_MAP_CLUSTER_MAX_ZOOM,
                  clusterRadius: SAVED_PLACE_MAP_CLUSTER_RADIUS,
                }),
              )
            ) {
              return;
            }
            if (
              !runOverlayMutation(() =>
                overlayMap.addLayer({
                  id: SAVED_PLACE_MAP_CLUSTER_LAYER_ID,
                  type: 'circle',
                  source: SAVED_PLACE_MAP_SOURCE_ID,
                  maxzoom: SAVED_PLACE_MAP_PIN_MIN_ZOOM,
                  paint: {
                    'circle-radius': [
                      'step',
                      ['coalesce', ['get', 'point_count'], 1],
                      22,
                      10,
                      25,
                      50,
                      28,
                    ],
                    'circle-color': SAVED_PLACE_MAP_CLUSTER_FILL,
                    'circle-opacity': 0.9,
                    'circle-stroke-color': SAVED_PLACE_MAP_CLUSTER_OUTLINE,
                    'circle-stroke-width': 2,
                    'circle-stroke-opacity': 0.95,
                  },
                }),
              )
            ) {
              return;
            }
            if (
              providerMode &&
              !runOverlayMutation(() =>
                overlayMap.addLayer({
                  id: SAVED_PLACE_MAP_CLUSTER_COUNT_LAYER_ID,
                  type: 'symbol',
                  source: SAVED_PLACE_MAP_SOURCE_ID,
                  maxzoom: SAVED_PLACE_MAP_PIN_MIN_ZOOM,
                  layout: {
                    'text-field': [
                      'case',
                      ['has', 'point_count'],
                      ['to-string', ['get', 'point_count_abbreviated']],
                      '1',
                    ],
                    'text-font': ['Noto Sans Bold'],
                    'text-size': 16,
                    'text-anchor': 'center',
                    'text-offset': [0, 0],
                    'text-padding': 2,
                    'text-allow-overlap': true,
                    'text-ignore-placement': true,
                  },
                  paint: {
                    'text-color': SAVED_PLACE_MAP_CLUSTER_TEXT,
                  },
                }),
              )
            ) {
              return;
            }
            if (
              !runOverlayMutation(() =>
                overlayMap.addLayer({
                  id: SAVED_PLACE_MAP_HIT_LAYER_ID,
                  type: 'circle',
                  source: SAVED_PLACE_MAP_SOURCE_ID,
                  minzoom: SAVED_PLACE_MAP_PIN_MIN_ZOOM,
                  paint: {
                    'circle-radius': 28,
                    'circle-translate': [0, -12],
                    'circle-translate-anchor': 'viewport',
                    'circle-color': MAP_SEMANTIC_STYLE.localCanvasBackground,
                    'circle-opacity': 0.01,
                  },
                }),
              )
            ) {
              return;
            }
            if (
              !runOverlayMutation(() =>
                overlayMap.addLayer({
                  id: SAVED_PLACE_MAP_SYMBOL_LAYER_ID,
                  type: 'symbol',
                  source: SAVED_PLACE_MAP_SOURCE_ID,
                  minzoom: SAVED_PLACE_MAP_PIN_MIN_ZOOM,
                  layout: {
                    'icon-image': favoriteAsset.logicalId,
                    'icon-size': favorite.defaultScale,
                    'icon-anchor': favorite.anchor,
                    'icon-offset': [...SAVED_PLACE_MARKER_OFFSET],
                    'icon-allow-overlap': favorite.allowOverlap,
                    'icon-ignore-placement': favorite.ignorePlacement,
                  },
                }),
              )
            ) {
              return;
            }
            if (
              providerMode &&
              !runOverlayMutation(() =>
                overlayMap.addLayer({
                  id: SAVED_PLACE_MAP_LABEL_LAYER_ID,
                  type: 'symbol',
                  source: SAVED_PLACE_MAP_SOURCE_ID,
                  minzoom: SAVED_PLACE_MAP_LABEL_MIN_ZOOM,
                  layout: {
                    'symbol-placement': 'point',
                    'text-field': createSavedPlaceLabelExpression(collection),
                    'text-font': ['Noto Sans Bold'],
                    'text-size': 13,
                    'text-anchor': 'center',
                    'text-offset': [0, -3.45],
                    'text-max-width': 14,
                    'text-line-height': 1.1,
                    'text-letter-spacing': 0.01,
                    'text-padding': 3,
                    'text-allow-overlap': false,
                    'text-ignore-placement': false,
                    'text-optional': false,
                  },
                  paint: {
                    'text-color': lightTokens.color.headerContent,
                    'text-halo-color': lightTokens.color.surface,
                    'text-halo-width': 2,
                    'text-halo-blur': 0.5,
                  },
                }),
              )
            ) {
              return;
            }

            const cardIdFrom = (event: MapLayerMouseEvent): string | null => {
              const cardId = event.features?.[0]?.properties?.['cardId'];
              return typeof cardId === 'string' &&
                savedPlaceStateRef.current.collection?.previewByCardId.has(cardId)
                ? cardId
                : null;
            };
            const handlePointerMove = (event: MapLayerMouseEvent) => {
              cartographyElement.style.cursor = 'pointer';
              savedPlaceStateRef.current.onHover?.(cardIdFrom(event));
            };
            const handlePointerLeave = () => {
              cartographyElement.style.cursor = '';
              savedPlaceStateRef.current.onHover?.(null);
            };
            const handleClick = (event: MapLayerMouseEvent) => {
              const cardId = cardIdFrom(event);
              if (cardId === null) return;
              savedPlaceStateRef.current.onHover?.(null);
              cartographyElement.tabIndex = -1;
              savedPlaceStateRef.current.onActivate?.(cardId, cartographyElement);
            };
            const handleClusterPointerEnter = () => {
              cartographyElement.style.cursor = 'pointer';
            };
            const handleClusterPointerLeave = () => {
              cartographyElement.style.cursor = '';
            };
            const handleClusterClick = (event: MapLayerMouseEvent) => {
              const feature = event.features?.[0];
              if (feature?.geometry.type !== 'Point') return;

              const [longitude, latitude] = feature.geometry.coordinates;
              if (!Number.isFinite(longitude) || !Number.isFinite(latitude)) return;

              const center: [number, number] = [longitude!, latitude!];
              const clusterId = feature.properties?.['cluster_id'];
              if (typeof clusterId !== 'number') {
                runOverlayMutation(() =>
                  overlayMap.easeTo({
                    center,
                    zoom: SAVED_PLACE_MAP_PIN_MIN_ZOOM,
                    duration: 350,
                  }),
                );
                return;
              }

              const source = overlayMap.getSource(SAVED_PLACE_MAP_SOURCE_ID) as
                GeoJSONSource | undefined;
              if (source === undefined) return;

              void source
                .getClusterExpansionZoom(clusterId)
                .then((zoom) => {
                  runOverlayMutation(() =>
                    overlayMap.easeTo({
                      center,
                      zoom: Math.max(SAVED_PLACE_MAP_PIN_MIN_ZOOM, zoom),
                      duration: 350,
                    }),
                  );
                })
                .catch(() => {
                  if (!disposed) {
                    onRendererError('Failed to expand the saved-place cluster');
                  }
                });
            };
            if (
              !savedInteractionsRegistered &&
              !runOverlayMutation(() => {
                overlayMap.on('mousemove', SAVED_PLACE_MAP_HIT_LAYER_ID, handlePointerMove);
                overlayMap.on('mouseleave', SAVED_PLACE_MAP_HIT_LAYER_ID, handlePointerLeave);
                overlayMap.on('click', SAVED_PLACE_MAP_HIT_LAYER_ID, handleClick);
                overlayMap.on(
                  'mouseenter',
                  SAVED_PLACE_MAP_CLUSTER_LAYER_ID,
                  handleClusterPointerEnter,
                );
                overlayMap.on(
                  'mouseleave',
                  SAVED_PLACE_MAP_CLUSTER_LAYER_ID,
                  handleClusterPointerLeave,
                );
                overlayMap.on('click', SAVED_PLACE_MAP_CLUSTER_LAYER_ID, handleClusterClick);
              })
            ) {
              return;
            }
            savedInteractionsRegistered = true;
            savedOverlayRegistered = true;
          };

          const favorite =
            providerActivation?.favorite ?? MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite;
          const favoriteAsset = providerActivation?.favoriteAsset ?? FAVORITE_ASSET;
          if (
            providerMode ||
            providerActivation !== undefined ||
            SAVED_PLACE_MARKER_ASSETS.every((asset) => overlayMap.hasImage(asset.logicalId))
          ) {
            registerSavedLayers(favoriteAsset, favorite);
            return;
          }
          localFavoriteAssetLoading ??= Promise.all(
            SAVED_PLACE_MARKER_ASSETS.map(async (asset) => ({
              asset,
              data: (await overlayMap.loadImage(asset.url)).data,
            })),
          )
            .then((loaded) => {
              if (!runOverlayMutation(() => {})) return;
              for (const { asset, data } of loaded) {
                if (
                  !overlayMap.hasImage(asset.logicalId) &&
                  !runOverlayMutation(() =>
                    overlayMap.addImage(asset.logicalId, data, { pixelRatio: asset.pixelRatio }),
                  )
                ) {
                  return;
                }
              }
              registerSavedLayers(favoriteAsset, favorite);
            })
            .catch(() => {
              if (!disposed) onRendererError('Failed to load the saved-place marker asset');
            });
        };

        syncSavedOverlayRef.current = () => {
          if (disposed || map === null || !styleReady) return;
          if (providerMode) {
            if (providerHandle === null) return;
            registerPinPopOverlay(undefined, providerHandle.runOverlayMutation);
            return;
          }
          registerPinPopOverlay();
        };

        if (providerMode) {
          // Every provider-mode renderer decision lives in the shared adapter so
          // an injected fake MapLibre map exercises this exact path in tests.
          providerHandle = attachProviderRenderer(
            map,
            {
              onStyleLoaded: registerPinPopOverlay,
              onProviderReveal: () => {
                if (disposed) {
                  return;
                }

                cartographyElement.style.visibility = 'visible';
              },
              onProviderReady: () => onProviderReady?.(),
              onProviderFailure: (reason, compatibilityReason) => {
                if (mapRef.current === map) mapRef.current = null;
                onProviderFailure?.(reason, compatibilityReason);
              },
            },
            maplibre.getVersion,
          );
          providerHandleRef.current = providerHandle;
          return;
        }

        map.on('error', (event) => {
          if (disposed) {
            return;
          }

          onRendererError(
            event.error instanceof Error ? event.error.message : 'Unknown local renderer error',
          );
        });

        map.on('load', () => {
          if (disposed || map == null) {
            return;
          }

          styleReady = true;
          registerPinPopOverlay();
          onReady();
        });
      } catch (error) {
        if (disposed) {
          return;
        }

        if (providerMode) {
          if (mapRef.current === map) mapRef.current = null;
          if (providerHandleRef.current === providerHandle) providerHandleRef.current = null;
          reportProviderBootstrapFailure({
            onProviderFailure: (reason, compatibilityReason) =>
              onProviderFailure?.(reason, compatibilityReason),
          });
          return;
        }

        onRendererError(
          error instanceof Error ? error.message : 'Failed to initialize local renderer',
        );
      }
    }

    void initializeMap();

    return () => {
      disposed = true;
      syncSavedOverlayRef.current = null;
      if (providerHandleRef.current === providerHandle) providerHandleRef.current = null;
      for (const marker of markersRef.current) {
        marker.remove();
      }
      markersRef.current = [];
      walkingRouteMarkerRef.current?.remove();
      walkingRouteMarkerRef.current = null;
      if (framedWalkingRouteRef.current?.map === map) {
        framedWalkingRouteRef.current = null;
      }
      mapRef.current = null;

      if (providerHandle != null) {
        providerHandle.dispose();
        return;
      }

      map?.remove();
    };
  }, [
    overlayMode,
    onProviderFailure,
    onProviderReady,
    onReady,
    onRendererError,
    onWalkingRouteRenderFailure,
    remoteStyleUrl,
    rendererRevision,
  ]);

  useEffect(() => {
    if (overlayMode !== 'validation') return;
    const map = mapRef.current;
    const providerHandle = providerHandleRef.current;
    const providerMode = remoteStyleUrl != null;

    if (map == null) {
      return;
    }

    const isOverlayMapCurrent = () =>
      mapRef.current === map &&
      (!providerMode || (providerHandle != null && providerHandleRef.current === providerHandle));
    const runOverlayMutation: ProviderOverlayMutationRunner = (operation) => {
      if (!isOverlayMapCurrent()) return false;
      if (providerMode) {
        return providerHandle?.runOverlayMutation(operation) === true && isOverlayMapCurrent();
      }
      operation();
      return isOverlayMapCurrent();
    };

    if (!syncWebMapFootprints(map, presentation, runOverlayMutation)) return;

    void import('maplibre-gl').then((maplibre) => {
      if (!runOverlayMutation(() => {})) return;

      for (const marker of markersRef.current) {
        if (!runOverlayMutation(() => marker.remove())) return;
      }
      const nextMarkers: Marker[] = [];
      markersRef.current = nextMarkers;

      for (const markerData of presentation.markers) {
        if (!runOverlayMutation(() => {})) return;
        const popup = new maplibre.Popup({
          closeButton: false,
          closeOnClick: false,
          offset: 24,
        }).setText(`${markerData.name} · ${markerData.message}`);
        const marker = new maplibre.Marker({
          element: createMarkerElement(markerData),
          anchor: 'bottom',
        })
          .setLngLat(markerData.anchor)
          .setPopup(popup);

        nextMarkers.push(marker);
        if (!runOverlayMutation(() => marker.addTo(map))) return;
        if (!runOverlayMutation(() => marker.togglePopup())) return;
      }
    });
  }, [overlayMode, presentation, remoteStyleUrl]);

  return (
    <div className="absolute inset-0">
      <div
        ref={containerRef}
        className="h-full w-full"
        role="application"
        aria-label={
          overlayMode === 'saved'
            ? '저장한 장소 지도'
            : 'PinPop repository-owned local validation map'
        }
        data-renderer-revision={rendererRevision}
      />
    </div>
  );
}
