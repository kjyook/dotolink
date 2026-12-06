'use client';

import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  MAP_BASEMAP_ACTION_LABEL,
  MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
  MAP_SEMANTIC_STYLE,
  MOCK_POI_BUILDING_FIXTURES,
  type MapThemeCompatibilityReason,
  type MapBasemapConfigResolution,
} from '@pinpop/shared';
import type { SavedPlaceMapPreviewSnapshot } from '@pinpop/shared/saved-place-map-preview';

import { LocalMapCanvas } from './local-map-canvas';
import type { RenderMapPlaceDetail } from './map-place-sheet';
import sheetStyles from './map-place-sheet.module.css';
import {
  SavedPlaceMapPreviewPanel,
  SavedPlaceMapStateNotice,
} from './saved-place-map-preview-panel';
import { SavedPlaceWalkingRoutePanel } from './saved-place-walking-route-panel';
import type { SavedPlaceWalkingRouteWebSnapshot } from './saved-place-walking-route-runtime';
import { Button, Surface, Text } from '../../components/ui';
import { DotoLinkLogo, FeatureHeader } from '../../components/layout/feature-header';
import {
  getMapStatusAccessibility,
  getScenarioButtonVariant,
  shouldRestoreRetryFocus,
  type WebRendererStatus,
} from './map-validation-accessibility';
import {
  INITIAL_WEB_MAP_SCENARIO_STATE,
  WEB_MAP_SCENARIO_OPTIONS,
  createWebMapPresentation,
  createWebMapRendererErrorPresentation,
  isWebMapScenarioDisabled,
  transitionWebMapScenario,
  type WebMapPresentation,
} from './local-map-model';
import { readWebBasemapConfig, readWebMapTilerStyleUrl } from './basemap-env';
import {
  canRetryProvider,
  canUseLocalFallback,
  composeWebMapPresentation,
  createInitialWebProviderState,
  isProviderSession,
  isRemoteBasemapVisible,
  isScenarioRetryDisabled,
  isSyntheticLoadingDisabled,
  normalizeScenarioForProviderRetry,
  reduceWebProviderState,
  scheduleAttemptBound,
  selectWebChromeCopy,
  shouldInjectSyntheticProviderFailure,
  shouldRestoreProviderRetryFocus,
  shouldRouteRetryToProvider,
  toProviderSafeScenarioOptions,
  type WebComposedPresentation,
  type WebProviderEvent,
  type WebProviderRendererFailure,
  type WebProviderState,
} from './provider-map-model';

const CATEGORY_LABELS = {
  cafe: '카페',
  restaurant: '식당',
  'exhibition-popup': '전시·팝업',
} as const;

type MapScreenSurface = 'product' | 'validation';
type SavedPlaceSelection = Readonly<{ cardId: string; traversalGeneration: number }>;

/**
 * Test-only seam (R31). Production renders `<MapValidationScreen />` with no
 * props, so the seam cannot activate provider mode or build a keyed URL in the
 * shipped bundle; it only lets a test inject a fake valid-provider resolution
 * and drive the renderer double.
 */
export interface MapValidationScreenSeam {
  readonly resolution: MapBasemapConfigResolution;
  readonly styleUrl: string | null;
  readonly initialProviderState?: WebProviderState;
  readonly attemptTimeoutMs?: number;
}

function StatusOverlay({
  presentation,
  onRetry,
  retryLabel = '렌더러 다시 시작',
  allowComposedRetry = false,
  children,
  bottomInset,
}: {
  readonly presentation: WebComposedPresentation;
  readonly onRetry?: () => void;
  readonly retryLabel?: string;
  readonly allowComposedRetry?: boolean;
  readonly children?: ReactNode;
  readonly bottomInset?: string;
}) {
  if (presentation.status === 'ready' || presentation.status === 'fallback') {
    return null;
  }

  return (
    <div
      className="pp-map-overlay-scrim pointer-events-none absolute inset-0 z-10 flex items-center justify-center p-6 backdrop-blur-[2px]"
      style={{ bottom: bottomInset }}
    >
      <div
        className="pointer-events-auto flex max-h-full w-full max-w-sm flex-col items-center gap-3 overflow-y-auto"
        data-testid="map-recovery-stack"
      >
        <Surface
          className="pp-chrome-panel pointer-events-auto w-full shrink-0 rounded-[var(--pp-radius-lg)] p-6 text-center"
          variant="panel"
        >
          {presentation.status === 'loading' ? (
            <div
              className="mx-auto mb-4 h-8 w-8 animate-spin rounded-full border-4 border-[var(--pp-color-border-subtle)] border-t-[var(--pp-color-primary)]"
              aria-hidden="true"
            />
          ) : (
            <div
              className="mx-auto mb-4 flex h-10 w-10 items-center justify-center rounded-[var(--pp-radius-md)] bg-[var(--pp-color-error-surface)] text-lg font-black text-[var(--pp-color-error-content)]"
              aria-hidden="true"
            >
              {presentation.status === 'error' ? '!' : '·'}
            </div>
          )}
          <Text as="p" textRole="title">
            {presentation.title}
          </Text>
          {presentation.message == null ? null : (
            <Text as="p" className="mt-2 text-[var(--pp-color-content-secondary)]" textRole="body">
              {presentation.message}
            </Text>
          )}
          {presentation.status === 'error' &&
          onRetry != null &&
          retryLabel != null &&
          (allowComposedRetry || presentation.owner === 'local-scenario') ? (
            <Button className="mt-5" onClick={onRetry} size="md" variant="primary">
              {retryLabel}
            </Button>
          ) : null}
        </Surface>
        {children}
      </div>
    </div>
  );
}

function MapScreen({
  savedPlaceSnapshot,
  onSavedPlaceRetry,
  onSheetVisibilityChange,
  renderSavedPlaceDetail,
  walkingRouteSnapshot,
  onWalkingRouteRequest,
  detailDirectionsIntent,
  onDetailWalkingRouteRequest,
  onWalkingRouteConfirmDisclosure,
  onWalkingRouteCancelDisclosure,
  onWalkingRouteRetry,
  onWalkingRouteClear,
  onWalkingRouteDestinationChange,
  onWalkingRouteRenderFailure,
  seam,
  surface,
}: {
  readonly savedPlaceSnapshot?: SavedPlaceMapPreviewSnapshot;
  readonly onSavedPlaceRetry?: () => void;
  readonly onSheetVisibilityChange?: (visible: boolean) => void;
  readonly renderSavedPlaceDetail?: RenderMapPlaceDetail;
  readonly walkingRouteSnapshot?: SavedPlaceWalkingRouteWebSnapshot;
  readonly detailDirectionsIntent?: Readonly<{ generation: number; cardId: string }> | null;
  readonly onDetailWalkingRouteRequest?: (cardId: string) => void;
  readonly onWalkingRouteRequest?: (cardId: string) => void;
  readonly onWalkingRouteConfirmDisclosure?: () => void;
  readonly onWalkingRouteCancelDisclosure?: () => void;
  readonly onWalkingRouteRetry?: () => void;
  readonly onWalkingRouteClear?: () => void;
  readonly onWalkingRouteDestinationChange?: (cardId: string) => void;
  readonly onWalkingRouteRenderFailure?: (generation: number) => void;
  readonly seam?: MapValidationScreenSeam;
  readonly surface: MapScreenSurface;
}) {
  const [scenarioState, setScenarioState] = useState(INITIAL_WEB_MAP_SCENARIO_STATE);
  const [rendererStatus, setRendererStatus] = useState<WebRendererStatus>('initializing');
  const [rendererError, setRendererError] = useState<string | null>(null);
  const retryFocusPendingRef = useRef(false);
  // Deliberately separate from `retryFocusPendingRef`. A provider terminal state
  // remounts the local canvas, which sets `rendererStatus` to `ready`; sharing
  // one flag would let the PP-40 local effect consume a provider retry the
  // moment it starts loading, moving focus before the next terminal state.
  const providerRetryFocusPendingRef = useRef(false);
  const statusRef = useRef<HTMLElement>(null);

  const resolution = useMemo(() => seam?.resolution ?? readWebBasemapConfig(), [seam]);
  const remoteStyleUrl = useMemo(
    () => (seam == null ? readWebMapTilerStyleUrl(resolution) : seam.styleUrl),
    [resolution, seam],
  );
  const [providerState, setProviderState] = useState<WebProviderState>(
    () => seam?.initialProviderState ?? createInitialWebProviderState(resolution),
  );

  const dispatchProvider = useCallback((event: WebProviderEvent) => {
    setProviderState((current) => reduceWebProviderState(current, event));
  }, []);

  const providerVisible = isRemoteBasemapVisible(providerState);
  const providerSession = isProviderSession(providerState);
  // `rendererError` is not cleared when a provider attempt starts, so it can be
  // stale while the remote basemap is visible. Scope it to the local canvas so a
  // past local failure cannot follow the session into a provider attempt: left
  // unqualified it would route retry off the provider budget, keep the scenario
  // controls disabled and strip the PinPop overlay for the rest of the session.
  // In local mode this is identical to `rendererError`.
  const localRendererError = rendererError != null && !providerVisible ? rendererError : null;
  const hasLocalRendererError = localRendererError != null;

  const localPresentation = useMemo(() => {
    if (surface === 'validation') return createWebMapPresentation(scenarioState.scenario);
    const empty = createWebMapPresentation('empty');
    return {
      ...empty,
      status: 'ready' as const,
      title: '지도 준비 완료',
      message: '저장한 장소를 표시할 수 있습니다.',
    };
  }, [scenarioState.scenario, surface]);
  const selectedPresentation = useMemo(() => {
    if (localRendererError != null) {
      return surface === 'product'
        ? createWebMapPresentation('error')
        : createWebMapRendererErrorPresentation(localRendererError);
    }

    if (surface === 'product' && !providerVisible && rendererStatus === 'initializing') {
      return createWebMapPresentation('loading');
    }

    return localPresentation;
  }, [localRendererError, localPresentation, providerVisible, rendererStatus, surface]);
  const providerReadyPresentation = useMemo(
    () => (surface === 'validation' ? createWebMapPresentation('ready') : localPresentation),
    [localPresentation, surface],
  );
  const presentation = useMemo(
    () => composeWebMapPresentation(providerState, selectedPresentation, providerReadyPresentation),
    [providerReadyPresentation, providerState, selectedPresentation],
  );
  const productPresentation = useMemo<WebComposedPresentation>(() => {
    if (presentation.status === 'loading') {
      return {
        ...presentation,
        title: '지도 준비 중',
        message: '잠시만 기다려 주세요.',
      };
    }
    if (presentation.status === 'error') {
      return {
        ...presentation,
        title: '지도를 불러오지 못했습니다',
        message: '잠시 후 다시 시도해 주세요.',
      };
    }
    if (presentation.status === 'empty') {
      return {
        ...presentation,
        title: '표시할 장소가 없습니다',
        message: '장소가 추가되면 지도에서 확인할 수 있습니다.',
      };
    }
    return presentation;
  }, [presentation]);
  // The renderer must draw the same overlay the status surface reports. The
  // arbitrated canvas is the single source for both, otherwise a stale scenario
  // can leave the remote basemap with no PinPop overlay while the panel counts
  // footprints that are not on screen.
  const canvasPresentation = useMemo<WebMapPresentation>(
    () => ({
      ...selectedPresentation,
      footprints: presentation.footprints,
      markers: presentation.markers,
    }),
    [presentation.footprints, presentation.markers, selectedPresentation],
  );
  const statusAccessibility = useMemo(
    () => getMapStatusAccessibility(presentation.status),
    [presentation.status],
  );
  const chromeCopy = useMemo(() => selectWebChromeCopy(providerState), [providerState]);
  const scenarioOptions = useMemo(
    () => toProviderSafeScenarioOptions(providerState, WEB_MAP_SCENARIO_OPTIONS),
    [providerState],
  );
  const attemptTimeoutMs = seam?.attemptTimeoutMs ?? MAP_BASEMAP_ATTEMPT_TIMEOUT_MS;
  const [pinnedSavedPlace, setPinnedSavedPlace] = useState<SavedPlaceSelection | null>(null);
  const seenDirectionsGeneration = useRef<number | null>(null);
  const supplementarySelection = useRef<Readonly<{ generation: number; cardId: string }> | null>(
    null,
  );
  const [detailExpanded, setDetailExpanded] = useState(false);
  const mapRegionRef = useRef<HTMLElement>(null);
  const savedPreviewReturnFocusRef = useRef<HTMLElement | null>(null);
  const walkingRouteReturnFocusRef = useRef<HTMLButtonElement | null>(null);
  const selectionCollection =
    savedPlaceSnapshot?.phase === 'READY' ? savedPlaceSnapshot.collection : null;
  const validSavedCardId = (selection: SavedPlaceSelection | null): string | null =>
    selection !== null &&
    selection.traversalGeneration === savedPlaceSnapshot?.traversalGeneration &&
    selectionCollection?.previewByCardId.has(selection.cardId) === true
      ? selection.cardId
      : null;
  const pinnedSavedCardId = validSavedCardId(pinnedSavedPlace);
  const detailVisible = pinnedSavedCardId !== null && detailExpanded;
  useEffect(() => {
    onSheetVisibilityChange?.(pinnedSavedCardId !== null);
    return () => onSheetVisibilityChange?.(false);
  }, [pinnedSavedCardId, onSheetVisibilityChange]);

  useEffect(() => {
    let current = true;
    queueMicrotask(() => {
      if (!current) return;
      if (!detailDirectionsIntent) {
        supplementarySelection.current = null;
        return;
      }
      if (seenDirectionsGeneration.current !== detailDirectionsIntent.generation) {
        seenDirectionsGeneration.current = detailDirectionsIntent.generation;
        supplementarySelection.current = detailDirectionsIntent;
        setDetailExpanded(false);
        if (pinnedSavedPlace?.cardId !== detailDirectionsIntent.cardId) setPinnedSavedPlace(null);
        if (!walkingRouteSnapshot?.disclosureOpen)
          mapRegionRef.current?.focus({ preventScroll: true });
      }
      const pending = supplementarySelection.current;
      if (pending && savedPlaceSnapshot?.phase === 'READY' && savedPlaceSnapshot.collection) {
        supplementarySelection.current = null;
        if (savedPlaceSnapshot.collection.previewByCardId.has(pending.cardId)) {
          setPinnedSavedPlace({
            cardId: pending.cardId,
            traversalGeneration: savedPlaceSnapshot.traversalGeneration,
          });
        }
      }
    });
    return () => {
      current = false;
    };
  }, [
    detailDirectionsIntent,
    savedPlaceSnapshot,
    pinnedSavedPlace?.cardId,
    walkingRouteSnapshot?.disclosureOpen,
  ]);

  const pinSavedCard = useCallback(
    (cardId: string, returnFocus: HTMLElement) => {
      if (
        savedPlaceSnapshot?.phase !== 'READY' ||
        savedPlaceSnapshot.collection?.previewByCardId.has(cardId) !== true
      ) {
        return;
      }
      supplementarySelection.current = null;
      savedPreviewReturnFocusRef.current = returnFocus;
      onWalkingRouteDestinationChange?.(cardId);
      setPinnedSavedPlace({
        cardId,
        traversalGeneration: savedPlaceSnapshot.traversalGeneration,
      });
    },
    [onWalkingRouteDestinationChange, savedPlaceSnapshot],
  );

  const requestWalkingRoute = useCallback(
    (cardId: string, returnFocus: HTMLButtonElement) => {
      walkingRouteReturnFocusRef.current = returnFocus;
      onWalkingRouteRequest?.(cardId);
    },
    [onWalkingRouteRequest],
  );

  const cancelWalkingRouteDisclosure = useCallback(() => {
    supplementarySelection.current = null;
    onWalkingRouteCancelDisclosure?.();
    const returnFocus = walkingRouteReturnFocusRef.current;
    window.requestAnimationFrame(() => {
      if (returnFocus?.isConnected) returnFocus.focus({ preventScroll: true });
      else mapRegionRef.current?.focus({ preventScroll: true });
    });
  }, [onWalkingRouteCancelDisclosure]);

  const confirmWalkingRouteDisclosure = useCallback(() => {
    onWalkingRouteConfirmDisclosure?.();
  }, [onWalkingRouteConfirmDisclosure]);

  const clearWalkingRoute = useCallback(() => {
    supplementarySelection.current = null;
    onWalkingRouteClear?.();
    const returnFocus = walkingRouteReturnFocusRef.current;
    window.requestAnimationFrame(() => {
      if (returnFocus?.isConnected) returnFocus.focus({ preventScroll: true });
      else mapRegionRef.current?.focus({ preventScroll: true });
    });
  }, [onWalkingRouteClear]);

  const closePinnedSavedCard = useCallback(() => {
    supplementarySelection.current = null;
    const returnFocus = savedPreviewReturnFocusRef.current;
    savedPreviewReturnFocusRef.current = null;
    setPinnedSavedPlace(null);
    window.requestAnimationFrame(() => {
      if (returnFocus?.isConnected && !returnFocus.closest('[aria-hidden="true"],[inert]'))
        returnFocus.focus({ preventScroll: true });
      else mapRegionRef.current?.focus({ preventScroll: true });
    });
  }, []);

  // PinPop-owned attempt bound (R32). It starts when a provider revision mounts
  // and is released by ready, any terminal transition, retry or unmount.
  useEffect(
    () =>
      scheduleAttemptBound(
        providerState,
        attemptTimeoutMs,
        (callback, delayMs) => {
          const timer = setTimeout(callback, delayMs);
          return () => clearTimeout(timer);
        },
        dispatchProvider,
      ) ?? undefined,
    [attemptTimeoutMs, dispatchProvider, providerState],
  );

  // R20/R29: a provider retry disables the control that had focus, so the same
  // retry-focus contract as the local path applies — focus moves to the status
  // surface once the retry reaches its next terminal state, exactly once.
  const activateProviderRetry = useCallback(() => {
    if (!canRetryProvider(providerState)) {
      return;
    }

    providerRetryFocusPendingRef.current = true;
    setScenarioState(normalizeScenarioForProviderRetry);
    dispatchProvider({ type: 'provider-retry' });
  }, [dispatchProvider, providerState]);

  useEffect(() => {
    if (!shouldRestoreProviderRetryFocus(providerRetryFocusPendingRef.current, providerState)) {
      return;
    }

    statusRef.current?.focus();
    providerRetryFocusPendingRef.current = false;
  }, [providerState]);

  const handleProviderReady = useCallback(() => {
    dispatchProvider({ type: 'renderer-ready', providerRevision: providerState.providerRevision });
  }, [dispatchProvider, providerState.providerRevision]);

  const handleProviderFailure = useCallback(
    (reason: WebProviderRendererFailure, compatibilityReason?: MapThemeCompatibilityReason) => {
      // R18 keeps the sanitized detail at this internal boundary. The public
      // lifecycle intentionally collapses it to the existing generic reason.
      void compatibilityReason;
      dispatchProvider({
        type: 'renderer-failed',
        providerRevision: providerState.providerRevision,
        reason,
      });
    },
    [dispatchProvider, providerState.providerRevision],
  );

  const retryRenderer = useCallback((restoreFocus: boolean) => {
    retryFocusPendingRef.current = restoreFocus;
    setRendererError(null);
    setRendererStatus('initializing');
    setScenarioState((current) => transitionWebMapScenario(current, 'retry'));
  }, []);

  const handleReady = useCallback(() => {
    setRendererError(null);
    setRendererStatus('ready');
  }, []);

  const handleRendererError = useCallback((message: string) => {
    setRendererError(message);
    setRendererStatus('error');
  }, []);

  useEffect(() => {
    if (!shouldRestoreRetryFocus(retryFocusPendingRef.current, rendererStatus)) {
      return;
    }

    statusRef.current?.focus();
    retryFocusPendingRef.current = false;
  }, [presentation.status, rendererStatus]);

  const productRecoveryLabel = (() => {
    if (presentation.status !== 'error') {
      return undefined;
    }
    if (canRetryProvider(providerState)) {
      return MAP_BASEMAP_ACTION_LABEL.providerRetry;
    }
    if (canUseLocalFallback(providerState)) {
      return MAP_BASEMAP_ACTION_LABEL.useLocal;
    }
    if (presentation.owner === 'local-scenario') {
      return '지도 다시 불러오기';
    }
    return undefined;
  })();
  const handleProductRecovery = useCallback(() => {
    if (canRetryProvider(providerState)) {
      activateProviderRetry();
      return;
    }
    if (canUseLocalFallback(providerState)) {
      dispatchProvider({ type: 'use-local' });
      return;
    }
    if (presentation.owner === 'local-scenario') {
      retryRenderer(true);
    }
  }, [activateProviderRetry, dispatchProvider, presentation.owner, providerState, retryRenderer]);

  const combinedMapNotice =
    savedPlaceSnapshot !== undefined &&
    savedPlaceSnapshot.phase !== 'READY' &&
    productPresentation.status !== 'ready' &&
    productPresentation.status !== 'fallback';

  if (surface === 'product') {
    return (
      <div
        className="relative flex h-[100dvh] min-h-[320px] w-full shrink-0 flex-col overflow-hidden"
        data-testid="map-home-screen"
        style={{ background: MAP_SEMANTIC_STYLE.localCanvasBackground }}
      >
        <div
          inert={detailVisible || walkingRouteSnapshot?.disclosureOpen}
          aria-hidden={detailVisible || walkingRouteSnapshot?.disclosureOpen || undefined}
        >
          <FeatureHeader leading={<DotoLinkLogo />} title="지도" />
        </div>
        <section
          ref={mapRegionRef}
          tabIndex={-1}
          aria-label="저장한 장소 지도"
          className="relative min-h-0 flex-1 overflow-hidden outline-none"
          style={{ background: MAP_SEMANTIC_STYLE.localCanvasBackground }}
        >
          <div
            className={`${sheetStyles.canvas} absolute inset-0`}
            data-sheet-open={pinnedSavedCardId !== null}
            inert={detailVisible || walkingRouteSnapshot?.disclosureOpen}
            aria-hidden={detailVisible || walkingRouteSnapshot?.disclosureOpen || undefined}
          >
            <LocalMapCanvas
              key={`provider-revision-${providerState.providerRevision}`}
              overlayMode="saved"
              presentation={canvasPresentation}
              rendererRevision={scenarioState.rendererRevision}
              onReady={handleReady}
              onRendererError={handleRendererError}
              remoteStyleUrl={providerVisible ? remoteStyleUrl : null}
              onProviderReady={handleProviderReady}
              onProviderFailure={handleProviderFailure}
              savedPlaceCollection={savedPlaceSnapshot?.collection ?? null}
              onSavedPlaceActivate={pinSavedCard}
              walkingRouteState={walkingRouteSnapshot?.route}
              onWalkingRouteRenderFailure={onWalkingRouteRenderFailure}
            />
            <StatusOverlay
              presentation={productPresentation}
              onRetry={productRecoveryLabel == null ? undefined : handleProductRecovery}
              retryLabel={productRecoveryLabel}
              allowComposedRetry
              bottomInset="var(--pp-navigation-reservation, 0px)"
            >
              {combinedMapNotice && savedPlaceSnapshot ? (
                <SavedPlaceMapStateNotice
                  snapshot={savedPlaceSnapshot}
                  onRetry={() => onSavedPlaceRetry?.()}
                  inline
                />
              ) : null}
            </StatusOverlay>
            <section
              ref={statusRef}
              className="sr-only"
              role={statusAccessibility.role}
              aria-live={statusAccessibility.live}
              aria-busy={statusAccessibility.busy}
              tabIndex={-1}
            >
              {productPresentation.message ?? productPresentation.title}
            </section>
          </div>
          <div
            inert={walkingRouteSnapshot?.disclosureOpen}
            aria-hidden={walkingRouteSnapshot?.disclosureOpen || undefined}
          >
            {savedPlaceSnapshot === undefined ? null : (
              <SavedPlaceMapPreviewPanel
                snapshot={savedPlaceSnapshot}
                showStateNotice={!combinedMapNotice}
                pinnedCardId={pinnedSavedCardId}
                onPinCard={pinSavedCard}
                onClosePinnedCard={closePinnedSavedCard}
                onRetry={() => onSavedPlaceRetry?.()}
                renderDetail={renderSavedPlaceDetail}
                onExpandedChange={setDetailExpanded}
                onDetailWalkingRouteRequest={
                  onDetailWalkingRouteRequest
                    ? (cardId, returnFocus) => {
                        walkingRouteReturnFocusRef.current = returnFocus;
                        onDetailWalkingRouteRequest(cardId);
                      }
                    : undefined
                }
                onWalkingRouteRequest={requestWalkingRoute}
              />
            )}
          </div>
          {walkingRouteSnapshot === undefined ? null : (
            <SavedPlaceWalkingRoutePanel
              snapshot={walkingRouteSnapshot}
              onConfirmDisclosure={confirmWalkingRouteDisclosure}
              onCancelDisclosure={cancelWalkingRouteDisclosure}
              onRetry={() => onWalkingRouteRetry?.()}
              onClear={clearWalkingRoute}
            />
          )}
        </section>
      </div>
    );
  }

  return (
    <div className="flex w-full flex-1 flex-col px-4 py-5">
      <Surface
        as="header"
        className="pp-chrome-panel mb-5 flex flex-col gap-4 rounded-[var(--pp-radius-lg)] px-6 py-5 sm:flex-row sm:items-center sm:justify-between"
        variant="panel"
      >
        <div className="flex items-center gap-4">
          <div className="flex h-12 w-12 items-center justify-center rounded-[var(--pp-radius-md)] bg-[var(--pp-color-primary)] text-xl font-black text-[var(--pp-color-on-primary)]">
            P
          </div>
          <div>
            <Text
              as="p"
              className="tracking-[0.18em] text-[var(--pp-color-focus-ring)] uppercase"
              textRole="caption"
            >
              PinPop Map Lab
            </Text>
            <Text as="h1" className="mt-1 tracking-[-0.04em]" textRole="title">
              {chromeCopy.heading}
            </Text>
          </div>
        </div>
        <div className="flex min-h-11 items-center gap-2 self-start rounded-full border border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-canvas)] px-3 py-2 text-[var(--pp-color-content-secondary)] sm:self-auto">
          <span
            className={`h-2.5 w-2.5 rounded-full ${
              rendererStatus === 'ready'
                ? 'bg-[var(--pp-color-success-content)]'
                : rendererStatus === 'error'
                  ? 'bg-[var(--pp-color-error-content)]'
                  : 'animate-pulse bg-[var(--pp-color-focus-ring)]'
            }`}
            aria-hidden="true"
          />
          <Text as="span" textRole="caption">
            {rendererStatus === 'ready'
              ? 'Local renderer ready'
              : rendererStatus === 'error'
                ? 'Renderer error'
                : 'Initializing renderer'}
          </Text>
        </div>
      </Surface>

      <section className="grid flex-1 gap-5">
        <div
          className="pp-map-frame relative min-h-[590px] overflow-hidden rounded-[34px] border-[6px]"
          style={{ background: MAP_SEMANTIC_STYLE.localCanvasBackground }}
        >
          <LocalMapCanvas
            key={`provider-revision-${providerState.providerRevision}`}
            overlayMode="validation"
            presentation={canvasPresentation}
            rendererRevision={scenarioState.rendererRevision}
            onReady={handleReady}
            onRendererError={handleRendererError}
            remoteStyleUrl={providerVisible ? remoteStyleUrl : null}
            onProviderReady={handleProviderReady}
            onProviderFailure={handleProviderFailure}
          />

          <Surface className="pp-chrome-panel pointer-events-none absolute top-5 left-5 z-10 max-w-[290px] rounded-[var(--pp-radius-md)] px-4 py-3">
            <Text
              as="p"
              className="tracking-[0.12em] text-[var(--pp-color-focus-ring)] uppercase"
              textRole="caption"
            >
              {chromeCopy.caption}
            </Text>
            <Text
              as="p"
              className="mt-1 text-[var(--pp-color-content-secondary)]"
              textRole="caption"
            >
              {chromeCopy.description}
            </Text>
          </Surface>

          <Surface className="pp-chrome-panel pointer-events-none absolute right-5 bottom-5 z-10 hidden rounded-[var(--pp-radius-md)] px-4 py-3 text-[var(--pp-color-content-secondary)] sm:block">
            <div className="flex items-center gap-2">
              <span
                className="h-3 w-3 rounded-sm border-2"
                style={{
                  background: MAP_SEMANTIC_STYLE.selectedFootprintFill,
                  borderColor: MAP_SEMANTIC_STYLE.selectedFootprintOutline,
                }}
              />
              <Text as="span" textRole="caption">
                Synthetic building footprint
              </Text>
            </div>
            <Text as="p" className="mt-1.5" textRole="caption">
              Pan · zoom enabled / rotate · pitch disabled
            </Text>
          </Surface>

          <StatusOverlay presentation={presentation} onRetry={() => retryRenderer(true)} />
        </div>

        <aside className="flex flex-col gap-5">
          <Surface as="section" className="pp-chrome-panel rounded-[var(--pp-radius-lg)] p-5">
            <div className="flex items-start justify-between gap-3">
              <div>
                <Text
                  as="p"
                  className="tracking-[0.15em] text-[var(--pp-color-focus-ring)] uppercase"
                  textRole="caption"
                >
                  Scenario
                </Text>
                <Text as="h2" className="mt-1 tracking-[-0.025em]" textRole="title">
                  상태 재현
                </Text>
              </div>
              <Text
                as="span"
                className="rounded-full bg-[var(--pp-color-canvas)] px-3 py-1 text-[var(--pp-color-focus-ring)]"
                textRole="caption"
              >
                {scenarioState.scenario}
              </Text>
            </div>

            <div className="mt-4 grid grid-cols-2 gap-2">
              {scenarioOptions.map((option) => {
                const active =
                  option.id !== 'retry' &&
                  option.id === scenarioState.scenario &&
                  localRendererError == null;
                const disabled =
                  isWebMapScenarioDisabled(localRendererError, option.id) ||
                  isSyntheticLoadingDisabled(providerState, option.id) ||
                  isScenarioRetryDisabled(providerState, option.id, hasLocalRendererError);

                return (
                  <Button
                    key={option.id}
                    title={option.description}
                    aria-pressed={active}
                    disabled={disabled}
                    size="md"
                    variant={getScenarioButtonVariant(option.id === 'retry', active)}
                    onClick={() => {
                      if (
                        shouldRouteRetryToProvider(providerState, option.id, hasLocalRendererError)
                      ) {
                        activateProviderRetry();
                        return;
                      }

                      if (option.id === 'retry') {
                        retryRenderer(false);
                        return;
                      }

                      retryFocusPendingRef.current = false;
                      if (shouldInjectSyntheticProviderFailure(providerState, option.id)) {
                        dispatchProvider({
                          type: 'renderer-failed',
                          providerRevision: providerState.providerRevision,
                          reason: 'RENDERER_FAILURE',
                        });
                        return;
                      }

                      setScenarioState((current) => transitionWebMapScenario(current, option.id));
                    }}
                    className="w-full justify-start text-left"
                  >
                    {option.label}
                  </Button>
                );
              })}
            </div>
          </Surface>

          {providerSession ? (
            <Surface as="section" className="pp-chrome-panel rounded-[var(--pp-radius-lg)] p-5">
              <Text
                as="p"
                className="tracking-[0.15em] text-[var(--pp-color-focus-ring)] uppercase"
                textRole="caption"
              >
                Basemap provider
              </Text>
              <div className="mt-3 flex flex-col gap-2">
                <Button
                  disabled={!canRetryProvider(providerState)}
                  onClick={activateProviderRetry}
                  size="md"
                  variant="primary"
                  className="w-full justify-start text-left"
                >
                  {MAP_BASEMAP_ACTION_LABEL.providerRetry}
                </Button>
                <Button
                  disabled={!canUseLocalFallback(providerState)}
                  onClick={() => dispatchProvider({ type: 'use-local' })}
                  size="md"
                  variant="secondary"
                  className="w-full justify-start text-left"
                >
                  {MAP_BASEMAP_ACTION_LABEL.useLocal}
                </Button>
              </div>
            </Surface>
          ) : null}

          <section
            ref={statusRef}
            className="rounded-[var(--pp-radius-lg)] focus:outline-none"
            role={statusAccessibility.role}
            aria-live={statusAccessibility.live}
            aria-busy={statusAccessibility.busy}
            tabIndex={-1}
          >
            <Surface
              className="pp-chrome-panel pp-map-status rounded-[var(--pp-radius-lg)] p-5"
              data-status={presentation.status}
            >
              <Text as="p" className="tracking-[0.15em] uppercase" textRole="caption">
                Current state
              </Text>
              <Text as="h2" className="mt-2 tracking-[-0.03em]" textRole="title">
                {presentation.title}
              </Text>
              {presentation.message == null ? null : (
                <Text as="p" className="mt-2" textRole="body">
                  {presentation.message}
                </Text>
              )}
              <div className="mt-4 flex flex-wrap gap-2">
                <Text
                  as="span"
                  className="rounded-full border border-current px-3 py-1.5"
                  textRole="caption"
                >
                  {presentation.footprints.features.length} footprints
                </Text>
                <Text
                  as="span"
                  className="rounded-full border border-current px-3 py-1.5"
                  textRole="caption"
                >
                  {presentation.markers.length} markers
                </Text>
              </div>
            </Surface>
          </section>

          <Surface as="section" className="pp-chrome-panel rounded-[var(--pp-radius-lg)] p-5">
            <Text
              as="p"
              className="tracking-[0.15em] text-[var(--pp-color-focus-ring)] uppercase"
              textRole="caption"
            >
              Repository fixtures
            </Text>
            <div className="mt-3 space-y-2">
              {MOCK_POI_BUILDING_FIXTURES.map((fixture, index) => (
                <div
                  key={fixture.id}
                  className="flex items-center gap-3 rounded-[var(--pp-radius-md)] border border-[var(--pp-color-border-subtle)] bg-[var(--pp-color-canvas)] p-3"
                >
                  <Text
                    as="span"
                    className="flex h-8 w-8 shrink-0 items-center justify-center rounded-[var(--pp-radius-sm)] bg-[var(--pp-color-surface)] text-[var(--pp-color-focus-ring)]"
                    textRole="caption"
                  >
                    {index + 1}
                  </Text>
                  <div className="min-w-0">
                    <Text as="p" className="truncate" textRole="label">
                      {fixture.name}
                    </Text>
                    <Text
                      as="p"
                      className="mt-0.5 text-[var(--pp-color-content-secondary)]"
                      textRole="caption"
                    >
                      {CATEGORY_LABELS[fixture.category]} · synthetic
                    </Text>
                  </div>
                </div>
              ))}
            </div>
          </Surface>
        </aside>
      </section>
    </div>
  );
}

export interface MapHomeScreenProps {
  readonly savedPlaceSnapshot: SavedPlaceMapPreviewSnapshot;
  readonly onSavedPlaceRetry: () => void;
  readonly onSheetVisibilityChange?: (visible: boolean) => void;
  readonly renderSavedPlaceDetail?: RenderMapPlaceDetail;
  readonly walkingRouteSnapshot: SavedPlaceWalkingRouteWebSnapshot;
  readonly detailDirectionsIntent?: Readonly<{ generation: number; cardId: string }> | null;
  readonly onDetailWalkingRouteRequest?: (cardId: string) => void;
  readonly onWalkingRouteRequest: (cardId: string) => void;
  readonly onWalkingRouteConfirmDisclosure: () => void;
  readonly onWalkingRouteCancelDisclosure: () => void;
  readonly onWalkingRouteRetry: () => void;
  readonly onWalkingRouteClear: () => void;
  readonly onWalkingRouteDestinationChange: (cardId: string) => void;
  readonly onWalkingRouteRenderFailure: (generation: number) => void;
}

export function MapHomeScreen(props: MapHomeScreenProps) {
  return <MapScreen {...props} surface="product" />;
}

export function MapValidationScreen({ seam }: { readonly seam?: MapValidationScreenSeam } = {}) {
  return <MapScreen seam={seam} surface="validation" />;
}
