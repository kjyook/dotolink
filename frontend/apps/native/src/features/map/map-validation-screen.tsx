import type { PageStackComponent } from '../../components/layout/page-navigation';
import { MapSearchView } from './map-search-view';
import type { NativeMapSearchSession, NativeMapSearchSnapshot } from './map-search-controller';
import {
  RegionalPilotControls,
  RegionalMapAttribution,
  regionalPilotEnabled,
  useRegionalPilot,
} from './regional-vector/controls';
import {
  NativeSavedPlaceMapHost,
  type NativeSavedPlaceMapPort,
  type NativeSavedPlaceLoadingPresentation,
} from './saved-place-map-host';
import {
  MapHomeLoading,
  MapHomeLoadFailure,
  MapHomeNotice,
  MapHomeReloadControl,
} from './map-home-loading';
import type { RenderMapPlaceDetail } from './map-place-sheet';
import type { SavedPlaceMapPreviewCollection } from '@pinpop/shared/saved-place-map-preview';
import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from 'react';
import {
  AccessibilityInfo,
  AppState,
  Image,
  Keyboard,
  Linking,
  Platform,
  ScrollView,
  StyleSheet,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { NetworkManager } from '@maplibre/maplibre-react-native';
import { nativeLightTokens } from '@pinpop/design-system/native';
import {
  MAP_BASEMAP_ACTION_LABEL,
  type MapThemeCompatibilityReason,
  type MentorDemoMapPinPresentation,
  type MentorDemoMapSelectionState,
} from '@pinpop/shared';

import { Button, Surface, Text } from '../../components/ui';
import wordmark from '../../../assets/app-launch/wordmark.png';
import {
  dispatchStatusAnnouncement,
  getScenarioButtonVariant,
  getStatusLiveRegion,
  shouldRestoreRetryFocus,
  type NativeRendererStatus,
  type StatusAnnouncement,
} from './map-validation-accessibility';
import { LocalMapCanvas } from './local-map-canvas';
import { NativeV3CartographyPreview } from './native-v3-cartography-preview';
import {
  INITIAL_NATIVE_MENTOR_DEMO_SELECTION,
  NATIVE_MENTOR_DEMO_PINS,
  findNativeMentorDemoPin,
} from './mentor-demo-presentation';
import {
  beginNativeV3ZeroNetworkSession,
  type NativeV3ZeroNetworkSession,
} from './native-v3-network-session';
import { acquireNativeV3PreviewDefaultStyleRedirect } from './basemap-bootstrap';
import { readNativeBasemapConfig } from './basemap-env';
import {
  INITIAL_NATIVE_MAP_SCENARIO_STATE,
  NATIVE_MAP_SCENARIO_OPTIONS,
  createNativeMapPresentation,
  createNativeMapRendererErrorPresentation,
  isNativeMapScenarioDisabled,
  transitionNativeMapScenario,
  type NativeMapPresentation,
} from './native-map-model';
import type { NativeLocationUsageGate } from './location-usage-gate';
import {
  getNativeMapEntryLocationFocus,
  type NativeMapEntryLocationFocus,
  type NativeMapLocationEntry,
} from './native-map-entry-location-focus';
import {
  NativeUserLocationPresentation,
  selectNativeUserLocationSolicitation,
} from './native-user-location-presentation';
import { createNativeUserLocationRuntimePort } from './native-user-location-platform';
import { readNativeLocationSettingsPermission } from './native-location-permission-observation';
import {
  createNativeLocationEntryNotice,
  createNativeLocationNoticeBudget,
  type NativeLocationNoticeBudget,
} from './native-location-entry-notice';
import { NativeLocationEntryNoticeView } from './native-location-entry-notice-view';
import {
  NativeUserLocationSession,
  type NativeUserLocationSnapshot,
} from './native-user-location-session';
import { createNativeSavedPlaceWalkingRoutePlatformRuntime } from './saved-place-walking-route-platform';
import type { NativeSavedPlaceWalkingRouteSnapshot } from './saved-place-walking-route-runtime';
import {
  createNativeSavedPlaceWalkingRouteCameraPadding,
  type NativeSavedPlaceWalkingRouteOverlayLayout,
} from './saved-place-walking-route-layout';
import { useNativeProviderStyle } from './native-provider-style';
import {
  canRetryProvider,
  canConsumeNativeFavoriteReturnFocus,
  canUseLocalFallback,
  composeNativeMapPresentation,
  createInitialNativeProviderState,
  isProviderSession,
  isRemoteBasemapVisible,
  isScenarioRetryDisabled,
  isSyntheticLoadingDisabled,
  normalizeScenarioForProviderRetry,
  reduceNativeProviderState,
  selectAnnouncementScenarioKey,
  selectNativeChromeSubtitle,
  shouldInjectSyntheticProviderFailure,
  shouldRestoreProviderRetryFocus,
  shouldRouteRetryToProvider,
  toProviderSafeScenarioOptions,
  type NativeComposedPresentation,
  type NativeProviderEvent,
  type NativeProviderState,
} from './provider-map-model';
import { translateText } from '../../components/ui/localization';

type MapScreenSurface = 'product' | 'validation';

let productUserLocationSession: NativeUserLocationSession | null = null;

function getProductUserLocationSession(): NativeUserLocationSession {
  productUserLocationSession ??= new NativeUserLocationSession(
    createNativeUserLocationRuntimePort(),
  );
  return productUserLocationSession;
}

interface MapContentProps {
  readonly topInset?: number;
  readonly recentPlacesInteraction?: import('./saved-place-map-host').NativeRecentPlacesInteraction;
  readonly savedPlaceListControl?: ReactNode;
  readonly searchSession?: NativeMapSearchSession;
  readonly searchSnapshot?: NativeMapSearchSnapshot;
  readonly onSearchOpenDetail?: (id: string) => void;
  readonly entryLocationFocus?: NativeMapEntryLocationFocus;
  readonly entryLocationEpoch?: number;
  readonly onEntryLocationGranted?: () => boolean;
  readonly userLocationAvatar?:
    import('./native-user-location-asset').NativeUserLocationAvatar | null;
  readonly savedPlaceListFocus?: import('./native-saved-place-list-focus').NativeSavedPlaceListFocusPresentation;
  readonly loadingPresentation?: NativeSavedPlaceLoadingPresentation;
  readonly mapUxActive?: boolean;
  readonly locationActive?: boolean;
  readonly locationControlActive?: boolean;
  readonly locationControlRef?: import('react').Ref<import('react-native').View>;
  readonly locationContextKey?: string;
  readonly isLocationContextCurrent?: (requestId: number) => boolean;
  readonly onUserLocationControl?: () => void;
  readonly headerTrailing?: ReactNode;
  readonly statusContent?: ReactNode;
  readonly locationEntryNotice?: ReactNode;
  readonly onLocationPresentationBusyChange?: (busy: boolean) => void;
  readonly savedPlaceCollection?: SavedPlaceMapPreviewCollection | null;
  readonly onSavedPlaceSelect?: (cardId: string) => void;
  readonly covered?: boolean;
  readonly surface: MapScreenSurface;
  readonly favoritePins?: readonly MentorDemoMapPinPresentation[];
  readonly selectedFavoritePinId?: string | null;
  readonly returnFocusPinId?: string | null;
  readonly onFavoriteActivate?: (pinId: string) => void;
  readonly onReturnFocusConsumed?: () => void;
  readonly userLocationSnapshot?: NativeUserLocationSnapshot;
  readonly onUserLocationDismiss?: () => void;
  readonly onUserLocationPrimaryAction?: () => void;
  readonly walkingRouteSnapshot?: NativeSavedPlaceWalkingRouteSnapshot;
  readonly walkingRouteOverlayLayout?: NativeSavedPlaceWalkingRouteOverlayLayout;
  readonly onWalkingRouteRenderFailure?: (generation: number) => void;
  readonly onWalkingRouteFrameSpaceUnavailable?: (generation: number) => boolean;
  readonly onMapViewportHeightChange?: (height: number) => void;
}

const styles = StyleSheet.create({
  accessibilityStatus: {
    height: 1,
    left: 0,
    opacity: 0,
    position: 'absolute',
    top: 0,
    width: 1,
  },
  chrome: {
    flexGrow: 1,
  },
  safeArea: {
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
  },
  safeAreaProvider: {
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
  },
  scroll: {
    flex: 1,
  },
  scrollContent: {
    flexGrow: 1,
  },
  header: {
    borderBottomColor: nativeLightTokens.color.borderSubtle,
    borderBottomWidth: 1,
    paddingBottom: nativeLightTokens.spacing.md,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingTop: nativeLightTokens.spacing.sm,
  },
  headerRow: {
    alignItems: 'center',
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'space-between',
    rowGap: nativeLightTokens.spacing.xs,
  },
  headerSubtitle: {
    marginTop: nativeLightTokens.spacing.xs,
  },
  mapFrame: {
    flex: 1,
    minHeight: 400,
    overflow: 'hidden',
    position: 'relative',
  },
  productStatusOverlay: { position: 'absolute', top: 12, left: 20, right: 20, zIndex: 1 },
  productNotificationOverlay: {
    position: 'absolute',
    top: 14,
    left: 20,
    right: 20,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    zIndex: 3,
  },
  productWordmark: { width: 100, height: 43 },
  productMapFrame: {
    flex: 1,
    minHeight: 400,
    overflow: 'hidden',
    position: 'relative',
  },
  productRoot: {
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
  },
  overlay: {
    alignItems: 'center',
    bottom: 0,
    justifyContent: 'center',
    left: 0,
    paddingHorizontal: nativeLightTokens.spacing.xxl,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  overlayCard: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    maxWidth: 384,
    padding: nativeLightTokens.spacing.xl,
    width: '100%',
  },
  overlayMessage: {
    marginTop: nativeLightTokens.spacing.sm,
  },
  overlayRetry: {
    marginTop: nativeLightTokens.spacing.lg,
  },
  productRecoveryOverlay: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    bottom: 72,
    padding: 20,
    justifyContent: 'center',
  },
  productRecoveryScroll: { maxHeight: '100%', flexGrow: 0 },
  productRecoveryContent: { alignItems: 'center', gap: 16 },
  providerActions: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
    marginTop: nativeLightTokens.spacing.sm,
  },
  providerPanel: {
    borderTopColor: nativeLightTokens.color.borderSubtle,
    borderTopWidth: 1,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingVertical: nativeLightTokens.spacing.md,
  },
  rendererPill: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.canvas,
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 1,
    flexDirection: 'row',
    gap: nativeLightTokens.spacing.sm,
    paddingHorizontal: nativeLightTokens.spacing.md,
    paddingVertical: nativeLightTokens.spacing.xs,
  },
  rendererPillDot: {
    borderRadius: nativeLightTokens.radius.full,
    height: 10,
    width: 10,
  },
  scenarioGrid: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingVertical: nativeLightTokens.spacing.md,
  },
  statusCounts: {
    marginTop: nativeLightTokens.spacing.sm,
  },
  statusMessage: {
    marginTop: nativeLightTokens.spacing.xs,
  },
  statusSummary: {
    borderTopColor: nativeLightTokens.color.borderSubtle,
    borderTopWidth: 1,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingVertical: nativeLightTokens.spacing.md,
  },
  validationChooser: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
    justifyContent: 'center',
    padding: nativeLightTokens.spacing.xl,
  },
  validationChooserActions: {
    gap: nativeLightTokens.spacing.sm,
    marginTop: nativeLightTokens.spacing.lg,
  },
  validationChooserCard: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    maxWidth: 440,
    padding: nativeLightTokens.spacing.xl,
    width: '100%',
  },
  validationChooserCopy: {
    marginTop: nativeLightTokens.spacing.sm,
  },
});

function MapContent({
  topInset = 0,
  entryLocationFocus,
  entryLocationEpoch,
  onEntryLocationGranted,
  loadingPresentation,
  mapUxActive = true,
  locationActive = true,
  locationControlActive = locationActive,
  locationControlRef,
  locationContextKey = '',
  isLocationContextCurrent,
  onUserLocationControl,
  headerTrailing,
  statusContent,
  locationEntryNotice,
  onLocationPresentationBusyChange,
  searchSession,
  savedPlaceListControl,
  recentPlacesInteraction,
  searchSnapshot,
  onSearchOpenDetail,
  savedPlaceCollection = null,
  savedPlaceListFocus,
  onSavedPlaceSelect,
  covered = false,
  surface,
  favoritePins = [],
  selectedFavoritePinId = null,
  returnFocusPinId = null,
  onFavoriteActivate,
  onReturnFocusConsumed,
  userLocationSnapshot,
  userLocationAvatar,
  onUserLocationDismiss,
  onUserLocationPrimaryAction,
  walkingRouteSnapshot,
  walkingRouteOverlayLayout,
  onWalkingRouteRenderFailure,
  onWalkingRouteFrameSpaceUnavailable,
  onMapViewportHeightChange,
}: MapContentProps) {
  const regionalPilot = useRegionalPilot();
  const regionalEnabled = regionalPilotEnabled();
  const [searchExpanded, setSearchExpanded] = useState(false);
  const insets = useSafeAreaInsets();
  const horizontalSafeArea = { left: insets.left, right: insets.right };
  const walkingRouteCameraPadding = useMemo(
    () =>
      walkingRouteOverlayLayout === undefined
        ? null
        : createNativeSavedPlaceWalkingRouteCameraPadding(walkingRouteOverlayLayout, insets),
    [insets, walkingRouteOverlayLayout],
  );
  const [scenarioState, setScenarioState] = useState(INITIAL_NATIVE_MAP_SCENARIO_STATE);
  const scenarioRef = useRef(scenarioState.scenario);
  scenarioRef.current = scenarioState.scenario;
  const [rendererStatus, setRendererStatus] = useState<NativeRendererStatus>('initializing');
  const [rendererError, setRendererError] = useState<string | null>(null);
  const retryFocusPendingRef = useRef(false);
  // Deliberately separate from `retryFocusPendingRef`. A provider terminal state
  // remounts the local canvas, which sets `rendererStatus` to `ready`; sharing
  // one flag would let the PP-40 local effect consume a provider retry the
  // moment it starts loading, moving focus before the next terminal state.
  const providerRetryFocusPendingRef = useRef(false);
  const lastAnnouncementRef = useRef<StatusAnnouncement | null>(null);
  const statusRef = useRef<View>(null);

  const resolution = useMemo(() => readNativeBasemapConfig(), []);
  const [providerState, setProviderState] = useState<NativeProviderState>(() =>
    createInitialNativeProviderState(resolution),
  );
  const providerRevisionRef = useRef(providerState.providerRevision);
  providerRevisionRef.current = providerState.providerRevision;

  const dispatchProvider = useCallback((event: NativeProviderEvent) => {
    setProviderState((current) => reduceNativeProviderState(current, event));
  }, []);

  const handleProviderStyleReady = useCallback((providerRevision: number) => {
    if (providerRevision !== providerRevisionRef.current) {
      return;
    }

    // Batched with the guarded-object state update in the acquisition owner:
    // synthetic local loading never survives the same-revision remote remount.
    setScenarioState(normalizeScenarioForProviderRetry);
  }, []);

  const handleProviderStyleFailure = useCallback(
    (providerRevision: number, compatibilityReason?: MapThemeCompatibilityReason) => {
      if (providerRevision !== providerRevisionRef.current) return;
      // Keep the closed diagnostic at the loader/attempt test boundary only. The
      // user lifecycle intentionally remains the existing generic failure.
      void compatibilityReason;
      entryLocationFocus?.cancel();
      dispatchProvider({
        type: 'renderer-failed',
        providerRevision,
        reason: 'STYLE_LOAD_FAILED',
        scenario: scenarioRef.current,
      });
    },
    [dispatchProvider, entryLocationFocus],
  );

  const handleProviderAttemptTimeout = useCallback(
    (providerRevision: number) => {
      if (providerRevision !== providerRevisionRef.current) return;
      entryLocationFocus?.cancel();
      dispatchProvider({
        type: 'attempt-timeout',
        providerRevision,
        scenario: scenarioRef.current,
      });
    },
    [dispatchProvider, entryLocationFocus],
  );

  const {
    resource: providerStyleResource,
    terminateAttempt,
    completeAttempt,
  } = useNativeProviderStyle({
    resolution,
    providerRevision: providerState.providerRevision,
    onStyleReady: handleProviderStyleReady,
    onStyleFailure: handleProviderStyleFailure,
    onAttemptTimeout: handleProviderAttemptTimeout,
  });

  const currentRemoteStyle =
    providerStyleResource?.providerRevision === providerState.providerRevision
      ? providerStyleResource.style
      : null;
  const currentRemoteV3Assets =
    providerStyleResource?.providerRevision === providerState.providerRevision
      ? providerStyleResource.activeAssets
      : null;
  const providerVisible = currentRemoteStyle != null && isRemoteBasemapVisible(providerState);
  const providerSession = isProviderSession(providerState);
  // Identity of the mounted canvas. The remote visibility is part of it so a
  // terminal transition actually removes the remote renderer and mounts a fresh
  // local one, as R17 and the spec's composition table require. Swapping
  // `mapStyle` in place would leave the same MLRN view alive and, if the swap
  // ever no-ops, would keep remote cartography on screen after the attribution
  // is hidden.
  const canvasKey = `provider-revision-${providerState.providerRevision}-${
    providerVisible ? 'remote' : 'local'
  }`;
  // `rendererError` is not cleared when a provider attempt starts, so it can be
  // stale while the remote basemap is visible. Scope it to the local canvas so a
  // past local failure cannot follow the session into a provider attempt: left
  // unqualified it would route retry off the provider budget, keep the scenario
  // controls disabled and strip the PinPop overlay for the rest of the session.
  // In local mode this is identical to `rendererError`.
  const localRendererError = rendererError != null && !providerVisible ? rendererError : null;
  const hasLocalRendererError = localRendererError != null;

  const localPresentation = useMemo(
    () => createNativeMapPresentation(scenarioState.scenario),
    [scenarioState.scenario],
  );
  const selectedPresentation = useMemo(() => {
    if (localRendererError != null) {
      return surface === 'product'
        ? createNativeMapPresentation('error')
        : createNativeMapRendererErrorPresentation(localRendererError);
    }

    if (surface === 'product' && !providerVisible && rendererStatus === 'initializing') {
      return createNativeMapPresentation('loading');
    }

    return localPresentation;
  }, [localPresentation, localRendererError, providerVisible, rendererStatus, surface]);
  const providerReadyPresentation = useMemo(() => createNativeMapPresentation('ready'), []);
  const presentation = useMemo(
    () =>
      composeNativeMapPresentation(
        surface === 'product' && providerVisible && rendererStatus === 'initializing'
          ? { ...providerState, lifecycle: 'loading' }
          : providerState,
        selectedPresentation,
        providerReadyPresentation,
        providerVisible,
      ),
    [
      providerReadyPresentation,
      providerState,
      providerVisible,
      rendererStatus,
      selectedPresentation,
      surface,
    ],
  );
  const productPresentation = useMemo<NativeComposedPresentation>(() => {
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
  const canvasPresentation = useMemo<NativeMapPresentation>(
    () => ({
      ...selectedPresentation,
      footprints: presentation.footprints,
      markers: presentation.markers,
    }),
    [presentation.footprints, presentation.markers, selectedPresentation],
  );
  const chromeSubtitle = useMemo(
    () => selectNativeChromeSubtitle(providerState, providerVisible),
    [providerState, providerVisible],
  );
  const scenarioOptions = useMemo(
    () =>
      toProviderSafeScenarioOptions(providerState, NATIVE_MAP_SCENARIO_OPTIONS, providerVisible),
    [providerState, providerVisible],
  );

  // R17 restores accessibility focus once after every retry path; unlike web R16
  // the contract is not limited to a retry control that disappears.
  const retryRenderer = useCallback(() => {
    retryFocusPendingRef.current = true;
    lastAnnouncementRef.current = null;
    setRendererError(null);
    setRendererStatus('initializing');
    setScenarioState((current) => transitionNativeMapScenario(current, 'retry'));
  }, []);

  // R20/R29: a provider retry disables the control that had focus, so the same
  // retry-focus contract as the local path applies — focus moves to the status
  // surface once the retry reaches its next terminal state, exactly once.
  const activateProviderRetry = useCallback(() => {
    if (!canRetryProvider(providerState)) {
      return;
    }

    providerRetryFocusPendingRef.current = true;
    lastAnnouncementRef.current = null;
    terminateAttempt();
    setScenarioState(normalizeScenarioForProviderRetry);
    dispatchProvider({ type: 'provider-retry' });
  }, [dispatchProvider, providerState, terminateAttempt]);

  const handleReady = useCallback(() => {
    setRendererStatus('ready');
    setRendererError(null);
  }, []);

  const handleRendererError = useCallback(
    (message: string) => {
      entryLocationFocus?.cancel();
      setRendererError(message);
      setRendererStatus('error');
    },
    [entryLocationFocus],
  );

  const handleProviderPreparing = useCallback(() => setRendererStatus('initializing'), []);
  const handleProviderReady = useCallback(() => {
    completeAttempt();
    setRendererStatus('ready');
    dispatchProvider({ type: 'renderer-ready', providerRevision: providerState.providerRevision });
  }, [completeAttempt, dispatchProvider, providerState.providerRevision]);

  const handleProviderFailure = useCallback(() => {
    entryLocationFocus?.cancel();
    terminateAttempt();
    dispatchProvider({
      type: 'renderer-failed',
      providerRevision: providerState.providerRevision,
      reason: 'STYLE_LOAD_FAILED',
      scenario: scenarioRef.current,
    });
  }, [entryLocationFocus, dispatchProvider, providerState.providerRevision, terminateAttempt]);

  // A remounted canvas has not reported anything yet, so the PP-40 terminal
  // gate has to close again. Without this the `ready` a previous local canvas
  // left behind would be reused after a provider retry and the next terminal
  // transition would announce before the freshly mounted local renderer is
  // actually terminal.
  useEffect(() => {
    setRendererStatus('initializing');
    setRendererError(null);
  }, [canvasKey]);

  // PP-40 R17 gates the iOS announcement on the local renderer reaching a
  // terminal state, but the local canvas never reports ready while the remote
  // basemap owns it, so that gate would stay shut for the whole provider
  // session and iOS would announce nothing. While the remote is visible the
  // provider lifecycle supplies the terminal signal instead; every other
  // lifecycle mounts the local canvas again and returns to the PP-40 signal
  // unchanged.
  const announcementRendererStatus: NativeRendererStatus = providerVisible
    ? providerState.lifecycle === 'ready'
      ? 'ready'
      : 'initializing'
    : rendererStatus;

  useEffect(() => {
    const announcement: StatusAnnouncement = {
      // 안내는 표시 언어로 읽는다. 언어는 프로세스 동안 바뀌지 않으므로 중복 판정에 영향이 없다.
      message: translateText(presentation.message ?? presentation.title),
      scenario: selectAnnouncementScenarioKey(presentation.owner, scenarioState.scenario),
      status: presentation.status,
    };

    lastAnnouncementRef.current = dispatchStatusAnnouncement({
      announce: (message) => AccessibilityInfo.announceForAccessibility(message),
      current: announcement,
      platform: Platform.OS,
      previous: lastAnnouncementRef.current,
      rendererStatus: announcementRendererStatus,
    });
  }, [
    announcementRendererStatus,
    presentation.message,
    presentation.owner,
    presentation.status,
    presentation.title,
    scenarioState.scenario,
  ]);

  useEffect(() => {
    if (!shouldRestoreRetryFocus(retryFocusPendingRef.current, rendererStatus)) {
      return;
    }

    const statusNode = statusRef.current;

    if (statusNode != null) {
      AccessibilityInfo.sendAccessibilityEvent(statusNode, 'focus');
    }

    retryFocusPendingRef.current = false;
  }, [presentation.status, rendererStatus]);

  useEffect(() => {
    if (!shouldRestoreProviderRetryFocus(providerRetryFocusPendingRef.current, providerState)) {
      return;
    }

    const statusNode = statusRef.current;

    if (statusNode != null) {
      AccessibilityInfo.sendAccessibilityEvent(statusNode, 'focus');
    }

    providerRetryFocusPendingRef.current = false;
  }, [providerState]);

  const showOverlay = presentation.status !== 'ready' && presentation.status !== 'fallback';
  const productRecovery = (() => {
    if (presentation.status !== 'error') {
      return null;
    }
    if (canRetryProvider(providerState)) {
      return {
        label: MAP_BASEMAP_ACTION_LABEL.providerRetry,
        run: activateProviderRetry,
      };
    }
    if (canUseLocalFallback(providerState)) {
      return {
        label: MAP_BASEMAP_ACTION_LABEL.useLocal,
        run: () => {
          terminateAttempt();
          dispatchProvider({ type: 'use-local', scenario: scenarioState.scenario });
        },
      };
    }
    if (presentation.owner === 'local-scenario') {
      return {
        label: '지도 다시 불러오기',
        run: retryRenderer,
      };
    }
    return null;
  })();

  if (surface === 'product') {
    const showSavedPlaceFailure =
      mapUxActive && !covered && loadingPresentation?.failed && !loadingPresentation.loading;
    const showSavedPlaceNotice =
      !covered && loadingPresentation?.notice && !loadingPresentation.loading;
    const showProviderNotice =
      showOverlay &&
      productPresentation.status !== 'empty' &&
      productPresentation.status !== 'loading';
    const toolbarVisible = searchSession != null || headerTrailing != null;
    return (
      <View
        pointerEvents="box-none"
        style={[
          styles.productRoot,
          { marginLeft: horizontalSafeArea.left, marginRight: horizontalSafeArea.right },
        ]}
        testID="map-home-screen"
      >
        <View
          accessibilityLabel={translateText('저장한 장소 지도')}
          style={styles.productMapFrame}
          onLayout={(event) => onMapViewportHeightChange?.(event.nativeEvent.layout.height)}
        >
          <LocalMapCanvas
            regionalPilot={regionalEnabled ? regionalPilot.input : undefined}
            product
            searchSnapshot={searchSnapshot}
            savedPlaceCollection={savedPlaceCollection}
            onSavedPlaceSelect={onSavedPlaceSelect}
            key={canvasKey}
            presentation={canvasPresentation}
            rendererRevision={scenarioState.rendererRevision}
            onReady={handleReady}
            onRendererError={handleRendererError}
            remoteStyle={providerVisible ? currentRemoteStyle : null}
            entryLocationFocus={entryLocationFocus}
            entryLocationEpoch={entryLocationEpoch}
            onEntryLocationGranted={onEntryLocationGranted}
            entryMapReady={
              rendererStatus === 'ready' &&
              (!providerVisible || providerState.lifecycle === 'ready')
            }
            remoteV3Assets={providerVisible ? currentRemoteV3Assets : null}
            userLocationEnabled={userLocationSnapshot !== undefined}
            userLocationAvatar={userLocationAvatar}
            userLocationMounted={userLocationSnapshot?.shouldMountUserLocation ?? false}
            userLocationFocusRequestId={userLocationSnapshot?.focusRequestId ?? 0}
            userLocationActive={
              locationActive && (!covered || recentPlacesInteraction?.allowsMapControls === true)
            }
            userLocationContextKey={locationContextKey}
            isUserLocationContextCurrent={isLocationContextCurrent}
            savedPlaceListFocus={savedPlaceListFocus}
            savedPlaceListFocusActive={
              mapUxActive &&
              Boolean(
                savedPlaceListFocus?.intent &&
                savedPlaceListFocus.isCurrent(savedPlaceListFocus.intent),
              )
            }
            onMapTouchChange={recentPlacesInteraction?.onMapTouchChange}
            walkingRouteState={walkingRouteSnapshot?.route}
            walkingRouteCameraPadding={walkingRouteCameraPadding}
            onWalkingRouteRenderFailure={onWalkingRouteRenderFailure}
            onWalkingRouteFrameSpaceUnavailable={onWalkingRouteFrameSpaceUnavailable}
            onProviderPreparing={handleProviderPreparing}
            onProviderReady={handleProviderReady}
            onProviderFailure={handleProviderFailure}
          />

          {regionalEnabled && !covered ? (
            <>
              <RegionalPilotControls
                pilot={regionalPilot}
                topInset={topInset + (toolbarVisible ? 84 : 24)}
              />
              <RegionalMapAttribution />
            </>
          ) : null}

          {!covered && !searchExpanded ? <View
            pointerEvents="box-none"
            style={[styles.productStatusOverlay, {
              top: topInset + (toolbarVisible ? 84 : 24) + (regionalEnabled ? 64 : 0),
            }]}
          >
            {statusContent}
          </View> : null}
          {mapUxActive &&
          !covered &&
          (loadingPresentation?.loading || productPresentation.status === 'loading') ? (
            <MapHomeLoading
              label={loadingPresentation?.loading ? undefined : '지도를 불러오는 중'}
            />
          ) : null}
          {showSavedPlaceFailure || showSavedPlaceNotice || showProviderNotice ? (
            <View
              pointerEvents="box-none"
              style={styles.productRecoveryOverlay}
              testID="map-home-recovery-overlay"
            >
              <ScrollView
                style={styles.productRecoveryScroll}
                contentContainerStyle={styles.productRecoveryContent}
                bounces={false}
                testID="map-home-recovery-stack"
              >
                {showSavedPlaceFailure ? (
                  <MapHomeLoadFailure inline onRetry={loadingPresentation!.onRetry} />
                ) : showSavedPlaceNotice ? (
                  <MapHomeNotice inline title={loadingPresentation!.notice!} />
                ) : null}
                {showProviderNotice ? (
                  <Surface style={styles.overlayCard} testID="map-home-provider-failure">
                    <Text textRole="label">{productPresentation.title}</Text>
                    {productPresentation.message == null ? null : (
                      <Text color="contentSecondary" style={styles.overlayMessage} textRole="body">
                        {productPresentation.message}
                      </Text>
                    )}
                    {productRecovery == null ? null : (
                      <View style={styles.overlayRetry}>
                        <Button label={productRecovery.label} onPress={productRecovery.run} />
                      </View>
                    )}
                  </Surface>
                ) : null}
              </ScrollView>
            </View>
          ) : null}
          {!covered && loadingPresentation?.reloadAvailable && !loadingPresentation.loading ? (
            <MapHomeReloadControl onPress={loadingPresentation.onRetry} />
          ) : null}

          {userLocationSnapshot === undefined ||
          onUserLocationDismiss === undefined ||
          onUserLocationPrimaryAction === undefined ? null : (
            <NativeUserLocationPresentation
              key={locationContextKey}
              onPresentationBusyChange={onLocationPresentationBusyChange}
              snapshot={userLocationSnapshot}
              onCoveredChange={recentPlacesInteraction?.onOverlayCoveredChange}
              onDismiss={onUserLocationDismiss}
              onPrimaryAction={onUserLocationPrimaryAction}
              onLocationControl={() => {
                Keyboard.dismiss();
                recentPlacesInteraction?.onMapTouchChange(true);
                onUserLocationControl?.();
              }}
              controlRef={locationControlRef}
              active={
                locationControlActive &&
                (!covered || recentPlacesInteraction?.allowsMapControls === true)
              }
              bottomInset={insets.bottom}
              controlBottomOffset={recentPlacesInteraction?.height ?? 0}
              ControlPosition={recentPlacesInteraction?.ControlPosition}
            />
          )}
          {savedPlaceListControl}
          {searchSession && !covered && (
            <MapSearchView
              hideIdleSearch
              onSearchExpandedChange={setSearchExpanded}
              topInset={topInset}
              session={searchSession}
              onOpenDetail={onSearchOpenDetail ?? (() => undefined)}
              toolbarTrailing={headerTrailing}
            />
          )}
          {!searchSession && !covered ? (
            <View
              pointerEvents="box-none"
              onTouchStart={Keyboard.dismiss}
              style={[styles.productNotificationOverlay, { top: topInset + 24 }]}
            >
              <Image
                source={wordmark}
                resizeMode="contain"
                accessibilityLabel={translateText('도토링크')}
                style={styles.productWordmark}
              />
              {headerTrailing}
            </View>
          ) : null}
          <View
            ref={statusRef}
            accessible
            accessibilityLabel={translateText(productPresentation.message ?? productPresentation.title)}
            accessibilityLiveRegion={getStatusLiveRegion(presentation.status)}
            style={styles.accessibilityStatus}
          />
        </View>
        {locationEntryNotice}
      </View>
    );
  }

  // PP-108 R24. SafeArea owner가 app root 하나로 통합된 뒤에는 vertical inset을 app root가
  // 소유합니다. 상단은 root의 mode switch가, 하단은 Bottom Navigation이 이미 예약하므로 이
  // 화면이 같은 inset을 다시 적용하면 지도가 두 번 밀립니다. Horizontal inset은 attribution이
  // 계속 소비합니다.
  return (
    <View style={styles.safeArea}>
      <ScrollView contentContainerStyle={styles.scrollContent} style={styles.scroll}>
        <Surface style={styles.chrome} variant="canvas">
          <Surface style={styles.header}>
            <View style={styles.headerRow}>
              <Text textRole="title">PinPop Map Lab</Text>
              <View style={styles.rendererPill}>
                <View
                  aria-hidden
                  style={[
                    styles.rendererPillDot,
                    {
                      backgroundColor:
                        rendererStatus === 'ready'
                          ? nativeLightTokens.color.successContent
                          : rendererStatus === 'error'
                            ? nativeLightTokens.color.errorContent
                            : nativeLightTokens.color.focusRing,
                    },
                  ]}
                />
                <Text color="contentSecondary" textRole="caption">
                  {rendererStatus === 'ready'
                    ? 'Local renderer ready'
                    : rendererStatus === 'error'
                      ? 'Renderer error'
                      : 'Initializing renderer'}
                </Text>
              </View>
            </View>
            <Text color="contentSecondary" style={styles.headerSubtitle} textRole="caption">
              {chromeSubtitle}
            </Text>
          </Surface>

          <View style={styles.scenarioGrid}>
            {scenarioOptions.map((option) => {
              const active =
                option.id !== 'retry' &&
                option.id === scenarioState.scenario &&
                localRendererError == null;
              const disabled =
                isNativeMapScenarioDisabled(localRendererError, option.id) ||
                isSyntheticLoadingDisabled(providerState, option.id, providerVisible) ||
                isScenarioRetryDisabled(providerState, option.id, hasLocalRendererError);

              return (
                <Button
                  key={option.id}
                  accessibilityHint={option.description}
                  accessibilityState={{ selected: active }}
                  disabled={disabled}
                  label={option.label}
                  variant={getScenarioButtonVariant(option.id === 'retry', active)}
                  onPress={() => {
                    if (
                      shouldRouteRetryToProvider(providerState, option.id, hasLocalRendererError)
                    ) {
                      activateProviderRetry();
                      return;
                    }

                    if (option.id === 'retry') {
                      retryRenderer();
                      return;
                    }

                    retryFocusPendingRef.current = false;
                    providerRetryFocusPendingRef.current = false;

                    if (
                      shouldInjectSyntheticProviderFailure(
                        providerState,
                        option.id,
                        providerVisible,
                      )
                    ) {
                      handleProviderFailure();
                      return;
                    }

                    setScenarioState((current) => transitionNativeMapScenario(current, option.id));
                  }}
                />
              );
            })}
          </View>

          <View style={styles.mapFrame}>
            <LocalMapCanvas
              regionalPilot={regionalEnabled ? regionalPilot.input : undefined}
              key={canvasKey}
              presentation={canvasPresentation}
              rendererRevision={scenarioState.rendererRevision}
              onReady={handleReady}
              onRendererError={handleRendererError}
              remoteStyle={providerVisible ? currentRemoteStyle : null}
              remoteV3Assets={providerVisible ? currentRemoteV3Assets : null}
              onProviderPreparing={handleProviderPreparing}
              onProviderReady={handleProviderReady}
              onProviderFailure={handleProviderFailure}
            />

            {showOverlay ? (
              // `box-none` so the transparent full-frame overlay cannot swallow
              // map gestures outside the card. Attribution renders after this
              // sibling so it stays visible and tappable if scaled overlay copy
              // reaches the bottom Safe Area.
              <View pointerEvents="box-none" style={styles.overlay}>
                <Surface style={styles.overlayCard}>
                  <Text textRole="label">{presentation.title}</Text>
                  {presentation.message == null ? null : (
                    <Text color="contentSecondary" style={styles.overlayMessage} textRole="body">
                      {presentation.message}
                    </Text>
                  )}
                  {presentation.owner === 'local-scenario' && presentation.status === 'error' ? (
                    <View style={styles.overlayRetry}>
                      <Button label="렌더러 다시 시작" onPress={retryRenderer} />
                    </View>
                  ) : null}
                </Surface>
              </View>
            ) : null}
          </View>

          {providerSession ? (
            <Surface style={styles.providerPanel}>
              <Text color="contentSecondary" textRole="caption">
                Basemap provider
              </Text>
              <View style={styles.providerActions}>
                <Button
                  disabled={!canRetryProvider(providerState)}
                  label={MAP_BASEMAP_ACTION_LABEL.providerRetry}
                  onPress={activateProviderRetry}
                />
                <Button
                  disabled={!canUseLocalFallback(providerState)}
                  label={MAP_BASEMAP_ACTION_LABEL.useLocal}
                  variant="secondary"
                  onPress={() => {
                    terminateAttempt();
                    dispatchProvider({ type: 'use-local', scenario: scenarioState.scenario });
                  }}
                />
              </View>
            </Surface>
          ) : null}

          <Surface
            ref={statusRef}
            accessible
            accessibilityLiveRegion={getStatusLiveRegion(presentation.status)}
            style={styles.statusSummary}
          >
            <Text textRole="label">{presentation.title}</Text>
            {presentation.message == null ? null : (
              <Text color="contentSecondary" style={styles.statusMessage} textRole="caption">
                {presentation.message}
              </Text>
            )}
            <Text color="contentSecondary" style={styles.statusCounts} textRole="caption">
              Footprint {presentation.footprints.features.length}개 · Fallback marker{' '}
              {presentation.markers.length}개
            </Text>
          </Surface>
        </Surface>
      </ScrollView>
    </View>
  );
}

/**
 * PP-108 R24. SafeArea owner는 app root 하나뿐입니다. 이 화면은 provider를 다시 만들지 않고
 * root가 제공하는 inset만 소비합니다.
 */
export function MapValidationScreen({
  renderDetail,
  onExpandedChange,
  onSheetOpenChange,
}: {
  readonly renderDetail?: RenderMapPlaceDetail;
  readonly onExpandedChange?: (expanded: boolean) => void;
  readonly onSheetOpenChange?: (open: boolean) => void;
} = {}) {
  const previewAvailable = (globalThis as { __DEV__?: boolean }).__DEV__ === true;
  const [mode, setMode] = useState<
    'chooser' | 'location-preview' | 'map-lab' | 'v3-preview' | 'saved-place-preview'
  >(() => (previewAvailable ? 'chooser' : 'map-lab'));
  const [previewUnavailable, setPreviewUnavailable] = useState(false);
  const [previewRedirectReady, setPreviewRedirectReady] = useState(false);
  const previewRedirectSessionRef = useRef<NativeV3ZeroNetworkSession | null>(null);
  const previewNetworkSessionRef = useRef<NativeV3ZeroNetworkSession | null>(null);
  const openV3Preview = useCallback(
    (nextMode: 'location-preview' | 'v3-preview' | 'saved-place-preview') => {
      if (previewRedirectSessionRef.current == null || previewNetworkSessionRef.current != null) {
        return;
      }

      const result = beginNativeV3ZeroNetworkSession(NetworkManager);

      if (result.kind !== 'started') {
        setPreviewUnavailable(true);
        return;
      }

      previewNetworkSessionRef.current = result.session;
      setPreviewUnavailable(false);
      setMode(nextMode);
    },
    [],
  );

  useLayoutEffect(() => {
    if (!previewAvailable) {
      return;
    }

    const result = acquireNativeV3PreviewDefaultStyleRedirect();

    if (result.kind !== 'started') {
      setPreviewUnavailable(true);
      return;
    }

    previewRedirectSessionRef.current = result.session;
    setPreviewRedirectReady(true);

    return () => {
      result.session.release();
      previewRedirectSessionRef.current = null;
    };
  }, [previewAvailable]);

  useLayoutEffect(() => {
    if (mode === 'v3-preview' || mode === 'location-preview' || mode === 'saved-place-preview') {
      return;
    }

    previewNetworkSessionRef.current?.release();
    previewNetworkSessionRef.current = null;
  }, [mode]);

  useLayoutEffect(
    () => () => {
      previewNetworkSessionRef.current?.release();
      previewNetworkSessionRef.current = null;
      previewRedirectSessionRef.current?.release();
      previewRedirectSessionRef.current = null;
    },
    [],
  );

  if (previewAvailable && mode === 'chooser') {
    return (
      <View style={styles.validationChooser} testID="map-validation-mode-chooser">
        <Surface style={styles.validationChooserCard}>
          <Text accessibilityRole="header" textRole="title">
            PinPop Map Lab
          </Text>
          <Text color="contentSecondary" style={styles.validationChooserCopy} textRole="body">
            기존 상태 검증과 zero-network V3 actual renderer 중 확인할 화면을 선택하세요.
          </Text>
          <View style={styles.validationChooserActions}>
            <Button
              disabled={!previewRedirectReady}
              label="V3 지도 미리보기"
              onPress={() => openV3Preview('v3-preview')}
            />
            <Button
              disabled={!previewRedirectReady}
              label="현재 위치 다람쥐 미리보기"
              onPress={() => openV3Preview('location-preview')}
              variant="secondary"
            />
            <Button
              disabled={!previewRedirectReady}
              label="저장 장소 시트 미리보기"
              onPress={() => openV3Preview('saved-place-preview')}
            />
            <Button label="기존 Map Lab" onPress={() => setMode('map-lab')} variant="secondary" />
          </View>
          {previewUnavailable ? (
            <Text color="contentSecondary" textRole="caption">
              zero-network session을 열 수 없어 V3 preview를 시작하지 않았습니다.
            </Text>
          ) : null}
        </Surface>
      </View>
    );
  }

  if (previewAvailable && mode === 'saved-place-preview') {
    const { SavedPlaceMapPreviewFixture } =
      require('./saved-place-map-preview-fixture') as typeof import('./saved-place-map-preview-fixture');
    return (
      <SavedPlaceMapPreviewFixture
        onExit={() => setMode('chooser')}
        renderDetail={renderDetail}
        onExpandedChange={onExpandedChange}
        onSheetOpenChange={onSheetOpenChange}
      />
    );
  }

  if (previewAvailable && mode === 'v3-preview') {
    return <NativeV3CartographyPreview onExit={() => setMode('chooser')} />;
  }

  if (previewAvailable && mode === 'location-preview') {
    return (
      <NativeV3CartographyPreview showSyntheticUserLocation onExit={() => setMode('chooser')} />
    );
  }

  return (
    <View style={styles.safeAreaProvider}>
      <MapContent surface="validation" />
    </View>
  );
}

export interface MapHomeScreenProps {
  readonly secondaryPageCovered?: boolean;
  /** Includes existing local modal/pending presentation occupancy. */
  readonly onPresentationBusyChange?: (busy: boolean) => void;
  readonly NativeSheet?: import('../../components/layout/map-sheet-presentation').NativeMapSheetComponent;
  readonly nativeSheetMode?: 'list-and-summary' | 'summary-only';
  readonly navigationFooter?: ReactNode;
  /** Top safe area delegated by the app shell to map overlays. */
  readonly topInset?: number;
  readonly PageStack?: PageStackComponent;
  readonly searchSession?: NativeMapSearchSession;
  readonly onSearchOpenDetail?: (id: string) => void;
  readonly renderPlaceImages?: import('./recent-places-drawer').RenderRecentPlaceImages;
  readonly history?: import('./recent-places-drawer').MapDrawerHistory;
  readonly renderSummary?: import('./saved-place-map-host').NativeSavedPlaceMapHostProps['renderSummary'];
  readonly invalidationGeneration?: number;
  readonly locationNoticeBudget?: NativeLocationNoticeBudget;
  readonly locationEntry?: NativeMapLocationEntry;
  readonly userLocationAvatar?:
    import('./native-user-location-asset').NativeUserLocationAvatar | null;
  readonly locationControlRef?: import('react').Ref<import('react-native').View>;
  readonly locationUsage?: NativeLocationUsageGate;
  readonly onOpenLocationSettings?: () => void;
  readonly headerTrailing?: ReactNode;
  readonly statusContent?: ReactNode;
  readonly savedPlacePort?: NativeSavedPlaceMapPort;
  readonly renderDetail?: RenderMapPlaceDetail;
  readonly onExpandedChange?: (expanded: boolean) => void;
  readonly onSheetOpenChange?: (open: boolean) => void;
  readonly detailDirectionsIntent?: Readonly<{
    generation: number;
    cardId: string;
    consumed: boolean;
  }> | null;
  readonly takeDetailDirections?: (generation: number) => string | null;
  readonly onDetailDirectionsDiscard?: () => void;
  readonly onDetailWalkingRouteRequest?: (cardId: string) => void;
  readonly onDirectDirectionsRequested?: () => void;
  readonly active?: boolean;
  readonly selection?: MentorDemoMapSelectionState;
  readonly mapEntryEpoch?: number;
  readonly onFavoriteActivate?: (pin: MentorDemoMapPinPresentation) => void;
  readonly onReturnFocusConsumed?: () => void;
}

export function MapHomeScreen({
  secondaryPageCovered = false,
  onPresentationBusyChange,
  NativeSheet,
  nativeSheetMode,
  navigationFooter,
  topInset = 0,
  PageStack,
  searchSession,
  onSearchOpenDetail,
  renderSummary,
  renderPlaceImages,
  history,
  invalidationGeneration,
  locationNoticeBudget,
  locationEntry,
  userLocationAvatar,
  locationControlRef,
  locationUsage,
  onOpenLocationSettings,
  headerTrailing,
  statusContent,
  savedPlacePort,
  renderDetail,
  detailDirectionsIntent,
  takeDetailDirections,
  onDetailDirectionsDiscard,
  onDetailWalkingRouteRequest,
  onDirectDirectionsRequested,
  onExpandedChange,
  onSheetOpenChange,
  active = true,
  selection = INITIAL_NATIVE_MENTOR_DEMO_SELECTION,
  mapEntryEpoch = 1,
  onFavoriteActivate = () => undefined,
  onReturnFocusConsumed = () => undefined,
}: MapHomeScreenProps = {}) {
  const searchSnapshot = useSyncExternalStore(
    searchSession?.subscribe ?? (() => () => undefined),
    searchSession?.snapshot ?? (() => undefined),
    searchSession?.snapshot ?? (() => undefined),
  );
  useEffect(() => {
    searchSession?.activate(active && savedPlacePort?.active === true);
    return () => searchSession?.activate(false);
  }, [searchSession, active, savedPlacePort?.active]);
  const usageEnabled = useSyncExternalStore(
    locationUsage?.subscribe ?? (() => () => undefined),
    locationUsage?.isEnabled ?? (() => true),
    locationUsage?.isEnabled ?? (() => true),
  );
  const usageRef = useRef(locationUsage);
  const usageAvailability = useSyncExternalStore(
    locationUsage?.subscribe ?? (() => () => undefined),
    locationUsage?.getAvailability ?? (() => 'unknown' as const),
    locationUsage?.getAvailability ?? (() => 'unknown' as const),
  );
  usageRef.current = locationUsage;
  const savedPlacePortRef = useRef(savedPlacePort);
  savedPlacePortRef.current = savedPlacePort;
  const walkingRoutePrincipalEpoch =
    savedPlacePort?.walkingRoutePermission?.currentPrincipalEpoch() ?? null;
  const runtimeMounted = useRef(false);
  const runtimeMountEpoch = useRef(0);
  const discardDirectionsRef = useRef(onDetailDirectionsDiscard);
  discardDirectionsRef.current = onDetailDirectionsDiscard;
  const activeRef = useRef(active);
  activeRef.current = active;
  const [walkingRouteRuntime] = useState(() =>
    createNativeSavedPlaceWalkingRoutePlatformRuntime(
      (cardId, origin, signal) => {
        const current = savedPlacePortRef.current;
        const epoch = current?.walkingRoutePermission?.currentPrincipalEpoch() ?? null;
        return (usageRef.current?.isEnabled() ?? true) &&
          runtimeMounted.current &&
          activeRef.current &&
          AppState.currentState === 'active' &&
          epoch !== null &&
          current?.requestWalkingRoute !== undefined
          ? current.requestWalkingRoute(cardId, origin, signal)
          : Promise.resolve({ kind: 'auth-handoff' });
      },
      {
        locationUsage,
        currentPrincipalEpoch: () => {
          const current = savedPlacePortRef.current;
          if (
            !(usageRef.current?.isEnabled() ?? true) ||
            !runtimeMounted.current ||
            !activeRef.current ||
            AppState.currentState !== 'active'
          )
            return null;
          return current?.walkingRoutePermission?.currentPrincipalEpoch() ?? null;
        },
        permission: () =>
          (usageRef.current?.isEnabled() ?? true) && runtimeMounted.current && activeRef.current
            ? (savedPlacePortRef.current?.walkingRoutePermission ?? null)
            : null,
      },
    ),
  );
  const walkingRouteSnapshot = useSyncExternalStore(
    walkingRouteRuntime.subscribe,
    walkingRouteRuntime.snapshot,
    walkingRouteRuntime.snapshot,
  );
  const [userLocationSession] = useState(getProductUserLocationSession);
  const [userLocationSnapshot, setUserLocationSnapshot] = useState<NativeUserLocationSnapshot>(() =>
    userLocationSession.getSnapshot(),
  );
  const [foreground, setForeground] = useState(() => AppState.currentState === 'active');
  const entryLocationFocus = useMemo(
    () => (locationEntry ? getNativeMapEntryLocationFocus(locationEntry.owner) : undefined),
    [locationEntry?.owner],
  );
  const [locationCovered, setLocationCovered] = useState(false);
  const [mapSheetInteractive, setMapSheetInteractive] = useState(false);
  useEffect(() => {
    if (searchSnapshot?.selected) entryLocationFocus?.cancel();
  }, [searchSnapshot?.selectionRevision, entryLocationFocus]);

  const locationPrincipalEpoch = savedPlacePort?.principalEpoch;
  const [modalOccupancy, setModalOccupancy] = useState<{ owner: number | undefined; notice: boolean; location: boolean } | null>(null);
  const [locationActionPending, setLocationActionPending] = useState(false);
  const reportNoticePresentation = useCallback((busy: boolean) => {
    if (savedPlacePortRef.current?.principalEpoch !== locationPrincipalEpoch) return;
    setModalOccupancy(previous => {
      const value = previous !== null && previous.owner === locationPrincipalEpoch ? previous : { owner: locationPrincipalEpoch, notice: false, location: false };
      return value.notice === busy ? value : { ...value, notice: busy };
    });
  }, [locationPrincipalEpoch]);
  const reportLocationPresentation = useCallback((busy: boolean) => {
    if (savedPlacePortRef.current?.principalEpoch !== locationPrincipalEpoch) return;
    setModalOccupancy(previous => {
      const value = previous !== null && previous.owner === locationPrincipalEpoch ? previous : { owner: locationPrincipalEpoch, notice: false, location: false };
      return value.location === busy ? value : { ...value, location: busy };
    });
  }, [locationPrincipalEpoch]);
  const openLocationSettingsRef = useRef(onOpenLocationSettings);
  openLocationSettingsRef.current = onOpenLocationSettings;
  const noticeContext = useRef({ active, foreground, covered: locationCovered });
  noticeContext.current = { active, foreground, covered: locationCovered };
  const [locationNotice] = useState(() =>
    createNativeLocationEntryNotice(
      {
        readPermission: readNativeLocationSettingsPermission,
        currentPermissionActionEpoch: () => walkingRouteRuntime.permissionActionEpoch?.() ?? 0,
        openAppSettings: () => openLocationSettingsRef.current?.(),
        openDeviceSettings: () => Linking.openSettings(),
        isCurrent: () => {
          const current = savedPlacePortRef.current;
          return (
            activeRef.current &&
            !noticeContext.current.covered &&
            !userLocationSession.isExplicitPermissionActionPending() &&
            !walkingRouteRuntime.isPermissionActionPending?.() &&
            AppState.currentState === 'active' &&
            (current === undefined ||
              (current.settled &&
                (!current.authenticated ||
                  current.currentPrincipalEpoch() === current.principalEpoch)))
          );
        },
      },
      locationNoticeBudget ?? createNativeLocationNoticeBudget(),
    ),
  );
  const noticeSnapshot = useSyncExternalStore(
    locationNotice.subscribe,
    locationNotice.getSnapshot,
    locationNotice.getSnapshot,
  );
  const noticeCovered =
    locationCovered || selectNativeUserLocationSolicitation(userLocationSnapshot.phase) !== null;
  noticeContext.current.covered = noticeCovered;
  useLayoutEffect(() => {
    locationNotice.setContext({
      entryEpoch: locationEntry?.epoch ?? mapEntryEpoch,
      principalEpoch: locationPrincipalEpoch,
      active: active && (savedPlacePort?.settled ?? true),
      foreground,
      covered: noticeCovered,
      usage: usageAvailability,
    });
  }, [
    locationNotice,
    locationEntry?.epoch,
    mapEntryEpoch,
    locationPrincipalEpoch,
    active,
    foreground,
    noticeCovered,
    usageAvailability,
    savedPlacePort?.settled,
  ]);
  useEffect(
    () => locationEntry?.owner.subscribeInvalidation?.(locationNotice.suspend),
    [locationEntry?.owner, locationNotice],
  );
  useEffect(
    () =>
      locationNotice.subscribe(() => {
        const next = locationNotice.getSnapshot();
        if (next.kind !== null || (next.observed && next.permission !== 'granted'))
          entryLocationFocus?.cancel(locationEntry?.epoch);
        const context = noticeContext.current;
        if (
          next.observed &&
          context.active &&
          !context.covered &&
          AppState.currentState === 'active' &&
          next.permission !== 'checking' &&
          next.permission !== 'granted'
        ) {
          userLocationSession.rejectObservedPermission(
            next.permission === 'services-disabled' ? 'service-unavailable' : next.permission,
          );
          walkingRouteRuntime.clear('clear');
        }
      }),
    [
      locationNotice,
      entryLocationFocus,
      locationEntry?.epoch,
      userLocationSession,
      walkingRouteRuntime,
    ],
  );
  // Notifications can change the product activity epoch without leaving this
  // logical map entry. Display restoration belongs to the root entry owner.
  const locationSessionEpoch = locationEntry?.epoch ?? mapEntryEpoch;
  const userLocationContextRef = useRef({
    principalEpoch: locationPrincipalEpoch,
    entryEpoch: locationSessionEpoch,
    foreground,
    mounted: active,
    secondaryPageCovered,
  });

  useLayoutEffect(() => {
    if (!locationUsage) return;
    // A fresh presentation never resumes an old grant solely because the app preference is ON.
    userLocationSession.setUsageEnabled(false);
    const sync = () => userLocationSession.setUsageEnabled(locationUsage.isEnabled());
    sync();
    return locationUsage.subscribe(sync);
  }, [locationUsage, userLocationSession]);

  useEffect(
    () =>
      userLocationSession.subscribe(() => {
        setUserLocationSnapshot(userLocationSession.getSnapshot());
        setLocationActionPending(false);
      }),
    [userLocationSession],
  );

  useEffect(() => {
    const subscription = AppState.addEventListener('change', (nextState) => {
      if (nextState !== 'active') locationNotice.suspend();
      if (nextState !== 'active') entryLocationFocus?.cancel();
      walkingRouteRuntime.contextChanged(
        nextState === 'background' ? 'native-background' : 'principal-change',
      );
      setForeground(nextState === 'active');
      const next = { ...userLocationContextRef.current, foreground: nextState === 'active' };
      userLocationContextRef.current = next;
      userLocationSession.setContext(next);
    });
    return () => subscription.remove();
  }, [entryLocationFocus, locationNotice, userLocationSession, walkingRouteRuntime]);

  useLayoutEffect(() => {
    runtimeMounted.current = true;
    const epoch = ++runtimeMountEpoch.current;
    return () => {
      entryLocationFocus?.cancel();
      runtimeMounted.current = false;
      locationNotice.suspend();
      const current = { ...userLocationContextRef.current, secondaryPageCovered: false };
      userLocationSession.setContext({ ...current, mounted: false });
      queueMicrotask(() => {
        if (runtimeMountEpoch.current !== epoch) return;
        discardDirectionsRef.current?.();
        walkingRouteRuntime.dispose();
        locationNotice.dispose();
      });
    };
  }, [entryLocationFocus, locationNotice, userLocationSession, walkingRouteRuntime]);

  useLayoutEffect(() => {
    const next = {
      principalEpoch: locationPrincipalEpoch,
      entryEpoch: locationSessionEpoch,
      foreground,
      mounted: active && (!locationCovered || mapSheetInteractive),
      secondaryPageCovered,
    };
    userLocationContextRef.current = next;
    userLocationSession.setContext(next);
  }, [
    active,
    secondaryPageCovered,
    foreground,
    locationCovered,
    mapSheetInteractive,
    locationPrincipalEpoch,
    locationSessionEpoch,
    userLocationSession,
  ]);
  const isLocationContextCurrent = useCallback(
    (requestId: number) => {
      const current = savedPlacePortRef.current;
      return (
        (usageRef.current?.isEnabled() ?? true) &&
        runtimeMounted.current &&
        activeRef.current &&
        AppState.currentState === 'active' &&
        userLocationSession.isFocusRequestCurrent(requestId) &&
        (current === undefined ||
          (current.principalEpoch === locationPrincipalEpoch &&
            (!current.authenticated || current.currentPrincipalEpoch() === locationPrincipalEpoch)))
      );
    },
    [locationPrincipalEpoch, userLocationSession],
  );

  useLayoutEffect(() => {
    if (!entryLocationFocus || !locationEntry) return;
    const principal = savedPlacePort?.settled ? locationPrincipalEpoch : undefined;
    entryLocationFocus.setContext({
      epoch: locationEntry.epoch,
      principalEpoch: principal,
      admission: locationEntry.admission,
      active: active && foreground && !locationCovered,
      isCurrent: () => {
        const current = savedPlacePortRef.current;
        return (
          runtimeMounted.current &&
          activeRef.current &&
          AppState.currentState === 'active' &&
          (usageRef.current?.isEnabled() ?? true) &&
          (current === undefined ||
            (current.settled &&
              current.principalEpoch === principal &&
              (!current.authenticated || current.currentPrincipalEpoch() === principal)))
        );
      },
    });
  }, [
    entryLocationFocus,
    locationEntry?.epoch,
    locationEntry?.admission,
    active,
    foreground,
    locationCovered,
    locationPrincipalEpoch,
    savedPlacePort?.settled,
  ]);

  const localPresentationBusy = onPresentationBusyChange !== undefined && active && foreground && (
    modalOccupancy !== null && modalOccupancy.owner === locationPrincipalEpoch && (modalOccupancy.notice || modalOccupancy.location)
    || walkingRouteSnapshot?.disclosureOpen === true || walkingRouteSnapshot?.route?.phase === 'ACQUIRING'
    || locationCovered
    || locationActionPending
    || userLocationSnapshot.phase === 'requesting'
    || selectNativeUserLocationSolicitation(userLocationSnapshot.phase) !== null
    || !noticeCovered && (usageAvailability === 'unknown' || locationNotice.isInspecting() || noticeSnapshot.kind !== null)
  );
  useLayoutEffect(() => {
    onPresentationBusyChange?.(localPresentationBusy);
    return () => onPresentationBusyChange?.(false);
  }, [onPresentationBusyChange, localPresentationBusy]);
  const acceptEntryLocationGrant = useCallback(() => {
    const permission = locationNotice.getSnapshot().permission;
    return (
      (permission === 'checking' || permission === 'granted') &&
      userLocationSession.acceptAlreadyGrantedEntry(locationSessionEpoch, locationPrincipalEpoch)
    );
  }, [locationNotice, userLocationSession, locationSessionEpoch, locationPrincipalEpoch]);

  useLayoutEffect(() => {
    if (!active) walkingRouteRuntime.clear('unmount');
    else
      walkingRouteRuntime.contextChanged(
        savedPlacePort?.authenticated ? 'principal-change' : 'logout',
      );
  }, [
    active,
    savedPlacePort?.active,
    savedPlacePort?.authenticated,
    savedPlacePort?.principalEpoch,
    walkingRoutePrincipalEpoch,
    walkingRouteRuntime,
  ]);

  useLayoutEffect(() => {
    if (
      !detailDirectionsIntent ||
      detailDirectionsIntent.consumed ||
      !takeDetailDirections ||
      !active ||
      AppState.currentState !== 'active' ||
      savedPlacePort?.active !== true ||
      !savedPlacePort.authenticated ||
      !savedPlacePort.settled ||
      walkingRoutePrincipalEpoch === null
    )
      return;
    const cardId = takeDetailDirections(detailDirectionsIntent.generation);
    if (cardId === null) return;
    walkingRouteRuntime.clear('clear');
    if (!(usageRef.current?.isEnabled() ?? true)) {
      onDetailDirectionsDiscard?.();
      onOpenLocationSettings?.();
    } else walkingRouteRuntime.requestRoute(cardId);
  }, [
    active,
    detailDirectionsIntent,
    takeDetailDirections,
    savedPlacePort?.active,
    savedPlacePort?.authenticated,
    savedPlacePort?.settled,
    walkingRoutePrincipalEpoch,
    walkingRouteRuntime,
    onDetailDirectionsDiscard,
    onOpenLocationSettings,
  ]);

  return (
    <NativeSavedPlaceMapHost
      secondaryPageCovered={secondaryPageCovered}
      PageStack={PageStack}
      NativeSheet={NativeSheet}
      nativeSheetMode={nativeSheetMode}
      navigationFooter={navigationFooter}
      pageStackActive={active}
      renderListControlInMap
      port={savedPlacePort}
      renderSummary={renderSummary}
      renderPlaceImages={renderPlaceImages}
      history={history}
      invalidationGeneration={invalidationGeneration}
      detailDirectionsIntent={detailDirectionsIntent}
      onDetailWalkingRouteRequest={
        onDetailWalkingRouteRequest
          ? (cardId) => {
              entryLocationFocus?.cancel();
              onDetailWalkingRouteRequest(cardId);
            }
          : undefined
      }
      mapFocusRef={
        locationControlRef && typeof locationControlRef === 'object'
          ? locationControlRef
          : undefined
      }
      renderDetail={renderDetail}
      onExpandedChange={onExpandedChange}
      onSheetOpenChange={onSheetOpenChange}
      onLocationCoveredChange={(covered, mapInteractive) => {
        if (covered) entryLocationFocus?.cancel();
        setLocationCovered(covered);
        setMapSheetInteractive(mapInteractive === true);
      }}
      walkingRouteSnapshot={walkingRouteSnapshot}
      onWalkingRouteRequest={(cardId) => {
        locationNotice.supersedePendingRead();
        entryLocationFocus?.cancel();
        if (!(usageRef.current?.isEnabled() ?? true)) onOpenLocationSettings?.();
        else walkingRouteRuntime.requestRoute(cardId, onDirectDirectionsRequested);
      }}
      onWalkingRouteConfirmDisclosure={() => {
        locationNotice.supersedePendingRead();
        entryLocationFocus?.cancel();
        if (!(usageRef.current?.isEnabled() ?? true)) onOpenLocationSettings?.();
        else walkingRouteRuntime.confirmDisclosure();
      }}
      onWalkingRouteCancelDisclosure={() => {
        onDetailDirectionsDiscard?.();
        walkingRouteRuntime.cancelDisclosure();
      }}
      onWalkingRouteRetry={() => {
        locationNotice.supersedePendingRead();
        entryLocationFocus?.cancel();
        if (!(usageRef.current?.isEnabled() ?? true)) onOpenLocationSettings?.();
        else walkingRouteRuntime.retry();
      }}
      onWalkingRouteClear={() => {
        onDetailDirectionsDiscard?.();
        walkingRouteRuntime.clear('clear');
      }}
      onWalkingRouteDestinationChange={(cardId) => {
        entryLocationFocus?.cancel();
        onDetailDirectionsDiscard?.();
        walkingRouteRuntime.destinationChanged(cardId);
      }}
      onWalkingRouteRenderFailure={walkingRouteRuntime.renderFailed}
    >
      {(
        collection,
        onSelect,
        covered,
        routeSnapshot,
        onRouteRenderFailure,
        routeOverlayLayout,
        loadingPresentation,
        listFocus,
        onRouteFrameSpaceUnavailable,
        onMapViewportHeightChange,
        savedPlaceListControl,
        recentPlacesInteraction,
      ) => (
        <MapContent
          topInset={topInset}
          surface="product"
          savedPlaceListControl={savedPlaceListControl}
          recentPlacesInteraction={recentPlacesInteraction}
          searchSession={searchSession}
          searchSnapshot={searchSnapshot}
          onSearchOpenDetail={onSearchOpenDetail}
          entryLocationFocus={entryLocationFocus}
          entryLocationEpoch={locationEntry?.epoch}
          onEntryLocationGranted={acceptEntryLocationGrant}
          userLocationAvatar={userLocationAvatar}
          headerTrailing={headerTrailing}
          statusContent={statusContent}
          onLocationPresentationBusyChange={reportLocationPresentation}
          locationEntryNotice={
            <NativeLocationEntryNoticeView
              key={locationPrincipalEpoch ?? 'anonymous'}
              onPresentationBusyChange={reportNoticePresentation}
              snapshot={noticeSnapshot}
              active={
                active &&
                foreground &&
                !covered &&
                !noticeCovered &&
                usageAvailability !== 'unknown'
              }
              onDismiss={locationNotice.dismiss}
              onPrimaryAction={() => {
                entryLocationFocus?.cancel(locationEntry?.epoch);
                locationNotice.primaryAction();
              }}
              onManualSettings={() => {
                entryLocationFocus?.cancel(locationEntry?.epoch);
                locationNotice.openManualSettings();
              }}
              onReadRetry={() => {
                entryLocationFocus?.cancel(locationEntry?.epoch);
                locationNotice.refresh();
              }}
              returnFocusRef={
                locationControlRef && typeof locationControlRef === 'object'
                  ? locationControlRef
                  : undefined
              }
            />
          }
          savedPlaceCollection={collection}
          onSavedPlaceSelect={(cardId) => {
            entryLocationFocus?.cancel();
            onSelect(cardId);
          }}
          covered={covered}
          loadingPresentation={loadingPresentation}
          savedPlaceListFocus={listFocus}
          mapUxActive={active && foreground}
          locationActive={
            usageEnabled && active && foreground && (!locationCovered || mapSheetInteractive)
          }
          locationControlActive={active && foreground && (!locationCovered || mapSheetInteractive)}
          locationControlRef={locationControlRef}
          locationContextKey={`${mapEntryEpoch}:${locationPrincipalEpoch ?? 0}`}
          isLocationContextCurrent={isLocationContextCurrent}
          userLocationSnapshot={
            usageEnabled
              ? userLocationSnapshot
              : {
                  ...userLocationSnapshot,
                  phase: 'unmounted',
                  permission: 'unknown',
                  shouldMountUserLocation: false,
                  shouldRenderSquirrel: false,
                }
          }
          onUserLocationDismiss={userLocationSession.dismissSolicitation}
          onUserLocationPrimaryAction={() => {
            locationNotice.supersedePendingRead();
            if (onPresentationBusyChange) setLocationActionPending(true);
            userLocationSession.activatePrimaryAction();
            if (!userLocationSession.isExplicitPermissionActionPending()) setLocationActionPending(false);
          }}
          onUserLocationControl={() => {
            locationNotice.supersedePendingRead();
            entryLocationFocus?.cancel();
            if (!(usageRef.current?.isEnabled() ?? true)) onOpenLocationSettings?.();
            else {
              if (onPresentationBusyChange) setLocationActionPending(true);
              userLocationSession.activateLocationControl();
              if (!userLocationSession.isExplicitPermissionActionPending()) setLocationActionPending(false);
            }
          }}
          walkingRouteSnapshot={routeSnapshot}
          walkingRouteOverlayLayout={routeOverlayLayout}
          onWalkingRouteRenderFailure={onRouteRenderFailure}
          onWalkingRouteFrameSpaceUnavailable={onRouteFrameSpaceUnavailable}
          onMapViewportHeightChange={onMapViewportHeightChange}
        />
      )}
    </NativeSavedPlaceMapHost>
  );
}
