import { HistoryList, HistorySourceScreen, PostExtractionHistorySession } from './src/features/post-extraction-history';
import {InstalledAppUpdateGate, useAppUpdate, useUpdatePresentation} from './src/features/app-update';
import {UpdateEntryDeferral, deferShareLinks} from './src/app/update-entry-deferral';
import {UpdateSessionFenceBinding} from './src/app/update-session-fence';
import { AppOverlayLayerProvider } from './src/components/layout/app-overlay-layer';
import { FeedbackMotionProvider } from './src/components/ui/feedback-motion';
import { NativeEntryAnnouncements } from './src/app/native-entry-announcements';
import { createAnnouncementEntryCoordinator, type AnnouncementEntryCoordinator } from './src/app/announcement-entry-coordinator';
import { readOnboardingReviewSurface } from './src/app/onboarding-review-surface';
import {
  NativeSupportFeature,
  useNativeSupportFeature,
  nativeSupportEnabled,
} from './src/features/support';
import {
  AnnouncementsButton,
  NativeAnnouncementsFeature,
  nativeAnnouncementsEnabled,
  createAutomaticAnnouncementSession,
  createInstalledAnnouncementConfirmationStore,
  type AutomaticAnnouncementSession,
} from './src/features/announcements';
import { NEUTRAL_PLACE_CONTRACT } from '@pinpop/shared';
import { FloatingIconButton } from './src/components/ui/floating-icon-button';
import { NativePageStack } from './src/app/native-page-stack';
import { NativeMapSheet } from './src/app/native-map-sheet';
import { type NaverImportController, NaverImportSession, NaverImportSharedEntry, NaverImportSheet } from './src/features/naver-bookmark-import';
import type { PageNavigation } from './src/components/layout/page-navigation';
import { NativeMapSearchSession, createNativeVisitSampleAdapter } from './src/features/map';
import {
  NativeLocationVisitSession,
  SavedPlacePinSummary,
} from './src/features/saved-place-card-detail';
import './global.css';
import { deferNativeSettingsReturnFocus } from './src/app/map-entry-epoch';
import { createNativeSavedPlaceDirectionsNavigation } from './src/app/saved-place-directions-navigation';

import {
  type ReactNode,
  cloneElement,
  useCallback,
  useEffect,
  useLayoutEffect,
  memo,
  useMemo,
  useState,
  useSyncExternalStore,
} from 'react';
import {
  AccessibilityInfo,
  AppState,
  BackHandler,
  findNodeHandle,
  InteractionManager,
  Linking,
  Modal,
  Platform,
  StatusBar,
  StyleSheet,
  View,
  type GestureResponderEvent,
} from 'react-native';
import { SafeAreaProvider, useSafeAreaInsets } from 'react-native-safe-area-context';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { nativeLightTokens } from '@pinpop/design-system/native';
import { myRoomColors } from './src/components/ui/my-room-colors';
import type { SavedPlaceLibraryNavigationIntent } from '@pinpop/shared/saved-place-card-library-list-client';
import type { NativeExtractionSelection as AnyExtractionJobSelection } from './src/features/extraction-jobs/extraction-job-request';

import { AppErrorBoundary } from './src/app/app-error-boundary';
import { mountProductMeasurement, productEvents } from './src/app/product-measurement';
import { NativeExtractionRegistration, type NativeExtractionRegistrationState } from './src/app/native-extraction-registration';
import { NativeAuthEntry } from './src/app/native-auth-entry';
import { enrichmentIntentLabel, useEnrichmentIntentObservation } from './src/features/auth/enrichment-intent-client';
import { appSurfaceTopPadding, initialAppSurface, type AppSurface } from './src/app/app-surface';
import { readDevValidationSurface } from './src/app/dev-validation-surface';
import {
  INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE,
  closeAuthPresentation,
  createManualShareTutorialEntry,
  discardShareTutorial,
  exitShareTutorial,
  openAuthPresentation,
  openManualShareTutorial,
  routeNativeAuthReturn,
  type AuthPresentationOrigin,
  type PostLoginTutorialRoutingState,
} from './src/app/post-login-tutorial-routing';
import { readShareTutorialReviewSurface } from './src/app/share-tutorial-review-surface';
import { acceptNotificationEducationLogin } from './src/app/post-login-notification-education';
import {
  NotificationEducation,
  NotificationEducationReplayButton,
  createNotificationEducationReplaySession,
  createInstalledNotificationEducationStore,
  mountNotificationEducationStorage,
  type NotificationEducationStore,
} from './src/features/notification-education';
import {
  createMapEntryEpochCoordinator,
  createMapHomeEntryEpochCoordinator,
} from './src/app/map-entry-epoch';
import {
  ArchiveScreen,
  NativeArchiveListController,
  type NativeArchiveListRuntimePort,
} from './src/features/archive';
import {
  NativeAuthProvider,
  SavedPlaceImagesQuery,
  NativeAuthSurface,
  nativeAuthShowsBack,
  useNativeAuth,
  type NativeAuthPresentationGeneration,
  type NativeAuthReturnEvent,
} from './src/features/auth';
import {
  NativeAppSettingsScreen,
  createInstalledLocationUsageStore,
  readInstalledPushPermission,
  requestInstalledLocationPermission,
  tryOpenInstalledPushSettings,
} from './src/features/app-settings';
import {
  readNativeForegroundLocationPermission,
  type NativeLocationNoticeBudget,
} from './src/features/map';

import { MyInfoScreen } from './src/features/my-info';
import { ComingSoonScreen } from './src/features/coming-soon';
import {
  CommunityVillageScene,
  VillageLinkEntry,
  villageLinkForBuilding,
  type VillageLink,
} from './src/features/community-village';
import {
  PlaygroundSession,
  PlaygroundVillageEntry,
  playgroundPages,
  usePlaygroundSnapshot,
  type PlaygroundPort,
} from './src/features/acorn-playground';
import {
  CommunityBoardHome,
  CommunityOverlay,
  CommunitySession,
  communityHomeOpen,
  CommunityVillageEntry,
  communityBoardEnabled,
  communityPages,
  useCommunitySnapshot,
  type CommunityPort,
  type ShareCard,
} from './src/features/community-board';
import {
  NativeBrandSquirrel,
  NativeMyHomeFeature,
  NativeMyHomeSettingsScreen,
  NativeShareSetupGuideEntry,
  NativeMyHomeController,
  myHomeEnabled,
  useNativeMyHomeMapAvatar,
  type MyHomePort,
} from './src/features/my-home';
import {
  SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND,
  ShareTutorialScreen,
  ShareTutorialReviewHarness,
  type ShareTutorialResultPreviewRenderProps,
} from './src/features/share-tutorial';
import {
  INITIAL_PRIMARY_ROUTE,
  selectPrimaryRoute,
  type PrimaryRoute,
} from './src/app/primary-route';
import { BottomNavigation } from './src/components/layout/bottom-navigation';
import { BOUNDED_SHELL_MAX_WIDTH } from './src/components/layout/primary-navigation-items';
import { useSoftwareKeyboardVisible } from './src/components/layout/use-software-keyboard-visible';
import { Button, Surface, Text } from './src/components/ui';
import { MapHomeScreen, MapValidationScreen } from './src/features/map';
import { AppLaunchPresentation } from './src/features/app-launch';
import { ExecutionQueueScreen, nativeDayRecommendationAvailable } from './src/features/execution-queue';
import {
  useExtractionNotificationPresentation,
  useExtractionNotificationResponses,
} from './src/features/notifications';
import { RetentionNotificationTaps, useRetentionNotificationTaps } from './src/features/retention-notifications';
import {
  ExtractionNotificationScreen,
  ExtractionLoadingScreen,
  ExtractionFailureRecoveryScreen,
  ExtractionNotificationBell,
  ExtractionSelectionBanner,
  extractionNotificationRows,
  extractionReadyHighlight,
  useExtractionQueue,
  NativeShareReadinessNotice,
  type ExtractionQueuePort,
} from './src/features/extraction-jobs';
import { shareReadinessNoticeVisible } from './src/features/extraction-jobs/native-share-readiness-notice';
import {
  PetCompanionHost,
  PetSettingsSwitch,
  createPetDataPort,
  petCompanionEnabled,
  type PetAiPort,
  type PetScheduleSeed,
  type PetSeedEvent,
} from './src/features/pet-companion';
import { buildSavedPlaceMapPreviewV2Request } from '@pinpop/shared/saved-place-map-preview';
import {
  SavedPlaceCardDetailFeature,
  NativeVisitRecordSession,
  SavedPlaceMapDetailPreview,
} from './src/features/saved-place-card-detail';
import {
  PlaceCandidateSelectionApp,
  PlaceCandidateTutorialPreview,
  type PlaceCandidateSelectionSessionHandle,
  type PlaceCandidateSharedEntry,
} from './src/features/place-candidate-selection';
import {
  advanceAndroidNaverOwner,
  bindAndroidNaverShare,
  consumeSharedPayloads,
  discardAndroidShareSetupPractice,
  createSharePreviewController,
  expoSharingPort,
  isShareIntentEnabled,
  isNaverShareSource,
  startShareEntryRuntime,
  type AndroidNaverImportEntry,
} from './src/features/share-intent';
import {
  INITIAL_URL_PREVIEW_VALIDATION_MODE,
  UrlPreviewScreen,
  createPreviewRequestCoordinator,
  resetUrlPreviewValidationMode,
  selectUrlPreviewValidationMode,
  sharedUrlRejectedMessage,
  type UrlPreviewValidationMode,
} from './src/features/url-preview';
import { createDisplayLanguageSetting, installAppDisplayLanguage } from './src/app/display-language';
import { loadEnglishCopies } from './src/app/english-copy';
import { translateText } from './src/components/ui/localization';

// 표시 언어는 첫 렌더 전에 한 번 정하고 프로세스가 끝날 때까지 바꾸지 않는다.
installAppDisplayLanguage(loadEnglishCopies);
const displayLanguageSetting = createDisplayLanguageSetting();

const styles = StyleSheet.create({
  bounded: {
    alignSelf: 'center',
    flex: 1,
    maxWidth: BOUNDED_SHELL_MAX_WIDTH,
    width: '100%',
  },
  authPresentation: {
    flex: 1,
  },
  content: {
    flex: 1,
  },
  navigationHidden: {
    display: 'none',
  },
  navigationPresentation: {
    overflow: 'visible',
    zIndex: 30,
  },
  primaryPresentation: {
    flex: 1,
  },
  archivePresentation: {
    flex: 1,
  },
  notificationBackground: { backgroundColor: myRoomColors.paper },
  archiveDetailOverlay: {
    backgroundColor: nativeLightTokens.color.canvas,
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
    zIndex: 20,
  },
  root: {
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
  },
  switch: {
    alignItems: 'center',
    borderBottomColor: nativeLightTokens.color.borderSubtle,
    borderBottomWidth: 1,
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
    justifyContent: 'space-between',
    paddingBottom: nativeLightTokens.spacing.sm,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingTop: nativeLightTokens.spacing.sm,
  },
  switchActions: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
  },
});

const SHARE_INTENT_ENABLED = isShareIntentEnabled(
  process.env.EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED,
);
const nativeMapSearchEnabled = () =>
  process.env.EXPO_PUBLIC_PINPOP_MAP_PLACE_SEARCH_ENABLED === '1';
const nativeLocationVisitsEnabled = () =>
  process.env.EXPO_PUBLIC_PINPOP_LOCATION_VISITS_ENABLED === '1';
const nativeCoursesEnabled = () =>
  process.env.EXPO_PUBLIC_PINPOP_SAVED_PLACE_COURSES_ENABLED === '1';
const nativePermissionSettingsPort = {
  openNotificationSettings: async () => {
    const native = await import('./modules/pinpop-share-ingestion');
    return native.openOnboardingNotificationSettings();
  },
  readPushPermission: readInstalledPushPermission,
  readLocationPermission: () => readNativeForegroundLocationPermission(),
  requestLocationPermission: Platform.OS === 'ios'
    ? (isCurrent: () => boolean) => requestInstalledLocationPermission(isCurrent)
    : undefined,
  tryOpenPushSettings: (isCurrent: () => boolean) => tryOpenInstalledPushSettings(isCurrent),
  openSettings: () => Linking.openSettings(),
};

const DEV_VALIDATION_SURFACE = readDevValidationSurface();
const SHARE_TUTORIAL_REVIEW_ENABLED = readShareTutorialReviewSurface(DEV_VALIDATION_SURFACE);

type PrimaryReselect = { readonly route: PrimaryRoute; readonly revision: number };

function renderShareTutorialResultPreview({ onShare }: ShareTutorialResultPreviewRenderProps) {
  return <PlaceCandidateTutorialPreview onTutorialShare={onShare} />;
}

function StandaloneAuthPresentation({
  onDismiss,
  origin,
  presentationGeneration,
  navigation,
}: {
  readonly navigation?: PageNavigation;
  readonly onDismiss: () => void;
  readonly origin: AuthPresentationOrigin;
  readonly presentationGeneration: NativeAuthPresentationGeneration | null;
}) {
  const auth = useNativeAuth();
  const [phaseRef] = useState<{ current: typeof auth.state.phase }>(() => ({
    current: auth.state.phase,
  }));
  phaseRef.current = auth.state.phase;
  const dismissBlocked =
    auth.state.phase === 'anonymous' ||
    auth.state.phase === 'logging-out' ||
    auth.state.phase === 'preparing-withdrawal' ||
    auth.state.phase === 'withdrawing';
  const dismiss = useCallback(() => {
    const phase = phaseRef.current;
    if (
      phase === 'anonymous' ||
      phase === 'logging-out' ||
      phase === 'preparing-withdrawal' ||
      phase === 'withdrawing'
    ) {
      return;
    }
    if (phase === 'withdrawal-confirmation' && !auth.cancelWithdrawalConfirmation()) {
      return;
    }
    onDismiss();
  }, [auth, onDismiss, phaseRef]);

  useEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      dismiss();
      return true;
    });
    return () => subscription.remove();
  }, [dismiss]);

  if (origin === 'NONE') return null;
  return (
    <Surface accessibilityLabel={translateText('로그인 및 계정 관리')} style={styles.authPresentation}>
      <NativeAuthSurface
        presentationGeneration={presentationGeneration}
        navigation={navigation}
        onClose={dismiss}
        closeDisabled={dismissBlocked}
      />
    </Surface>
  );
}

const ArchiveControllerLifetime = memo(function ArchiveControllerLifetime({
  archiveController,
  visibility,
  shared,
}: {
  readonly archiveController: NativeArchiveListController;
  readonly visibility?: Parameters<NativeArchiveListController['applyNaverVisibility']>[0];
  readonly shared?:
    import('./src/features/auth/shared-enrichment-client').NativeSharedEnrichmentClient | null;
}) {
  useEffect(() => {
    if (!shared) return;
    let previous = shared.coordinator.libraryVersion;
    const stop = shared.subscribe((change) => {
      const current = shared.coordinator.libraryVersion;
      if (current !== previous) {
        previous = current;
        // Archive reconciles the removal receipt and refreshes the list itself.
        if (change !== 'confirmed-card-removal') archiveController.invalidateShared();
      }
    });
    let appState = AppState.currentState;
    const foreground = AppState.addEventListener('change', (state) => {
      const resumed = appState !== 'active' && state === 'active';
      appState = state;
      if (resumed) archiveController.revalidateShared();
    });
    return () => {
      stop();
      foreground.remove();
    };
  }, [archiveController, shared]);
  useLayoutEffect(() => {
    if (visibility !== undefined) archiveController.applyNaverVisibility(visibility);
  }, [archiveController, visibility]);
  return null;
});

const ArchiveDetailCommitLifetime = memo(function ArchiveDetailCommitLifetime({
  archiveCardDetailIntent,
  archiveDetailEpochRef,
  archiveDetailMountedRef,
  initialDetailOwnerMismatch,
  onArchiveCloseCardDetail,
  showArchiveDetail,
}: {
  readonly archiveCardDetailIntent: SavedPlaceLibraryNavigationIntent | null;
  readonly archiveDetailEpochRef: { current: number | null };
  readonly archiveDetailMountedRef: { current: boolean };
  readonly initialDetailOwnerMismatch: boolean;
  readonly onArchiveCloseCardDetail: () => void;
  readonly showArchiveDetail: boolean;
}) {
  useLayoutEffect(() => {
    if (archiveCardDetailIntent === null) {
      archiveDetailMountedRef.current = false;
      return;
    }
    if (initialDetailOwnerMismatch) {
      archiveDetailEpochRef.current = null;
      onArchiveCloseCardDetail();
      return;
    }
    if (showArchiveDetail) archiveDetailMountedRef.current = true;
  }, [
    archiveCardDetailIntent,
    initialDetailOwnerMismatch,
    archiveDetailEpochRef,
    archiveDetailMountedRef,
    onArchiveCloseCardDetail,
    showArchiveDetail,
  ]);
  return null;
});

function renderDefaultMap(useValidationMap: boolean) {
  return useValidationMap ? <MapValidationScreen /> : <MapHomeScreen />;
}

// Mounted outside the initial auth gate so owner changes also invalidate a waiting draft.
function AndroidShareAuthBoundary({
  onOwner,
}: {
  readonly onOwner: (owner: number | null, profile: string | undefined, phase: string, importOwner: number | null) => void;
}) {
  const auth = useNativeAuth();
  const [presentedOwner] = useState<{ current: number | null }>(() => ({ current: null }));
  const [presentedImportOwner] = useState<{ current: number | null }>(() => ({ current: null }));
  // Cold refresh has no authenticated owner yet. Only an already presented owner
  // survives a warm refresh; the first restored session must still claim its draft.
  const owner =
    auth.state.phase === 'authenticated' ||
    (auth.state.phase === 'refreshing' &&
      presentedOwner.current === auth.notificationPrincipalEpoch)
      ? auth.notificationPrincipalEpoch
      : null;
  useLayoutEffect(() => {
    const retainImportOwner = ['policy-required', 'confirming-session', 'refreshing'].includes(auth.state.phase) &&
      presentedImportOwner.current === auth.notificationPrincipalEpoch;
    presentedOwner.current = owner;
    if (!retainImportOwner) presentedImportOwner.current = owner;
    onOwner(owner, auth.placeProfile, auth.state.phase, presentedImportOwner.current);
  }, [owner, auth.notificationPrincipalEpoch, auth.placeProfile, auth.state.phase, onOwner, presentedOwner]);
  return null;
}

function AppShell() {
  const update = useAppUpdate();
  const [updateEntries] = useState(() => new UpdateEntryDeferral(update.controller));
  const [updateSession] = useState(() => ({current:() => 'unmounted'}));
  useEffect(() => { updateEntries.flush(); }, [updateEntries, update.snapshot.decision]);
  useEffect(() => () => updateEntries.clear(), [updateEntries]);
  // R24. Product shell의 top inset은 root가 소유합니다. Full-screen tutorial surface는
  // 자체 배경과 StatusBar를 맞추기 위해 inset을 presentation entry에 위임합니다.
  const insets = useSafeAreaInsets();
  const [shareController] = useState(() =>
    createSharePreviewController(createPreviewRequestCoordinator()),
  );
  const [mode, setMode] = useState<UrlPreviewValidationMode>(
    DEV_VALIDATION_SURFACE ?? INITIAL_URL_PREVIEW_VALIDATION_MODE,
  );
  const [surface, setSurfaceState] = useState<AppSurface>(() =>
    initialAppSurface(DEV_VALIDATION_SURFACE, SHARE_TUTORIAL_REVIEW_ENABLED),
  );
  const [primaryRoute, setPrimaryRouteState] = useState<PrimaryRoute>(INITIAL_PRIMARY_ROUTE);
  const [notificationsOpen, setNotificationsOpenState] = useState(false);
  const [retentionTaps] = useState(() => new RetentionNotificationTaps());
  const [createdExtractionJob, setCreatedExtractionJob] = useState<{
    jobId: string;
    owner: number;
    epoch: string;
  } | null>(null);
  const [archiveCardDetailIntent, setArchiveCardDetailIntent] =
    useState<SavedPlaceLibraryNavigationIntent | null>(null);
  const [archiveInvalidationGeneration, setArchiveInvalidationGeneration] = useState(0);
  const [mapHistoryResultInvalidations, setMapHistoryResultInvalidations] = useState(0);
  const [authOrigin, setAuthOrigin] = useState<AuthPresentationOrigin>('NONE');
  const [homeSubpageOpen, setHomeSubpageOpen] = useState(false);
  const [settingsPresentationOpen, setSettingsPresentationOpen] = useState(false);
  const [accountReturnRoute] = useState(() => ({ current: 'me' as PrimaryRoute }));
  const [authOriginRef] = useState<{ current: AuthPresentationOrigin }>(() => ({
    current: 'NONE',
  }));
  const [authPresentationGeneration, setAuthPresentationGeneration] =
    useState<NativeAuthPresentationGeneration | null>(null);
  const [postLoginRoutingRef] = useState<{ current: PostLoginTutorialRoutingState }>(() => ({
    current: INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE,
  }));
  const [notificationEducationStore] = useState(createInstalledNotificationEducationStore);
  const [announcementEntries] = useState(createAnnouncementEntryCoordinator);
  const [acceptedAnnouncementLogin, setAcceptedAnnouncementLogin] = useState(0);
  const [automaticAnnouncementSession] = useState(() => nativeAnnouncementsEnabled()
    ? createAutomaticAnnouncementSession(createInstalledAnnouncementConfirmationStore()) : null);
  useEffect(() => automaticAnnouncementSession?.mountStorage(), [automaticAnnouncementSession]);
  useEffect(
    () => mountNotificationEducationStorage(notificationEducationStore),
    [notificationEducationStore],
  );
  const [authReturnSuppressedRef] = useState<{ current: boolean }>(() => ({ current: false }));
  const [coursePolicyPresentationRef] = useState<{
    current: Readonly<{
      generation: NativeAuthPresentationGeneration;
      ownsPrincipal: () => boolean;
    }> | null;
  }>(() => ({ current: null }));
  const [authEntryRef] = useState<{ current: View | null }>(() => ({ current: null }));
  const [authEntryFocusPending, setAuthEntryFocusPending] = useState(false);
  const [placeSessionRef] = useState<{ current: PlaceCandidateSelectionSessionHandle | null }>(
    () => ({ current: null }),
  );
  const [placeAuthReturnPendingRef] = useState<{ current: boolean }>(() => ({ current: false }));
  const [placeAuthOriginRouteRef] = useState<{ current: PrimaryRoute }>(() => ({
    current: INITIAL_PRIMARY_ROUTE,
  }));
  const [extractionActionTagRef] = useState<{ current: number | null }>(() => ({ current: null }));
  const [extractionModalOpen, setExtractionModalOpen] = useState(false);
  const [extractionFocusPending, setExtractionFocusPending] = useState(false);
  const [shareTutorialEntryRef] = useState<{ current: View | null }>(() => ({ current: null }));
  const [archiveTutorialEntryRef] = useState<{ current: View | null }>(() => ({ current: null }));
  const [shareTutorialFocusTarget, setShareTutorialFocusTarget] = useState<
    'me' | 'archive' | 'map' | null
  >(null);
  const [screenSnapshot, setScreenSnapshot] = useState(() => shareController.getCurrentSnapshot());
  const [sharedEntryRevision, setSharedEntryRevision] = useState(0);
  // A bottom-tab tap on the tab already shown; the inner content returns that tab to its root (마을 → village scene).
  const [primaryReselect, setPrimaryReselect] = useState<PrimaryReselect | null>(null);
  const [pendingSharedEntry, setPendingSharedEntry] = useState<PlaceCandidateSharedEntry | null>(
    null,
  );
  const [pendingNaverShare, setPendingNaverShare] = useState<AndroidNaverImportEntry | null>(null);
  useEffect(() => {
    if (pendingNaverShare === null) return;
    const expire = setTimeout(() => setPendingNaverShare((entry) =>
      entry?.revision === pendingNaverShare.revision ? null : entry),
    Math.max(0, pendingNaverShare.createdAt + 15 * 60_000 - Date.now()));
    return () => clearTimeout(expire);
  }, [pendingNaverShare]);
  const [sharedEntryBinding] = useState(() => ({
    current: null as { owner: number | null; profile: string | undefined } | null,
    owner: null as number | null,
    importOwner: null as number | null,
    importRead: null as { owner: number | null } | null,
    profile: undefined as string | undefined,
    phase: 'bootstrapping',
  }));
  const productShareEnabled =
    Platform.OS === 'android' &&
    SHARE_INTENT_ENABLED &&
    DEV_VALIDATION_SURFACE === null &&
    !SHARE_TUTORIAL_REVIEW_ENABLED;
  const discardSharedEntry = useCallback(() => {
    if (sharedEntryBinding.current === null) return;
    shareController.closePreview();
    sharedEntryBinding.current = null;
    setPendingSharedEntry(null);
  }, [shareController, sharedEntryBinding]);
  const onSharedOwner = useCallback(
    (owner: number | null, profile: string | undefined, phase: string, importOwner: number | null) => {
      const binding = sharedEntryBinding.current;
      if (process.env.EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED === '1' &&
          sharedEntryBinding.importOwner !== null && sharedEntryBinding.importOwner !== importOwner) {
        shareController.invalidateColdInitial();
      }
      sharedEntryBinding.owner = owner;
      sharedEntryBinding.importOwner = importOwner;
      sharedEntryBinding.profile = profile;
      sharedEntryBinding.phase = phase;
      if (sharedEntryBinding.importRead !== null) {
        sharedEntryBinding.importRead = advanceAndroidNaverOwner(
          sharedEntryBinding.importRead.owner, importOwner, profile, phase,
        );
      }
      setPendingNaverShare((entry) => entry === null ? null : bindAndroidNaverShare(entry, importOwner, profile, phase));
      if (binding === null) return;
      if (binding.owner === null) {
        // The anonymous draft may enter its first authenticated session, once.
        if (owner !== null) {
          binding.owner = owner;
          binding.profile = profile;
        }
        return;
      }
      if (binding.owner === owner && binding.profile === profile) return;
      discardSharedEntry();
      placeSessionRef.current?.abortAndClear();
      setExtractionModalOpen(false);
      setExtractionFocusPending(false);
    },
    [discardSharedEntry, shareController, sharedEntryBinding, placeSessionRef],
  );
  const consumeSharedEntry = useCallback(
    (revision: number) => {
      setPendingSharedEntry((current) => (current?.revision === revision ? null : current));
      // Do not retain a second copy in the preview controller after the feature mounted.
      if (shareController.getCurrentSnapshot().revision === revision)
        shareController.releaseShareSnapshot();
    },
    [shareController],
  );
  const interactWithSharedEntry = useCallback(() => {
    shareController.invalidateColdInitial();
    shareController.releaseShareSnapshot();
    setPendingSharedEntry(null);
  }, [shareController]);
  const [mapPlaceSheetOpen, setMapPlaceSheetOpen] = useState(false);
  const [mapSearchDetailOpen, setMapSearchDetailOpen] = useState(false);
  const [courseHomePresentation, setCourseHomePresentation] = useState(true);
  const [mapEntryEpochCoordinator] = useState(createMapEntryEpochCoordinator);
  const [mapHomeEntryCoordinator] = useState(createMapHomeEntryEpochCoordinator);
  const [locationNoticeBudget] = useState<NativeLocationNoticeBudget>(() => {
    let presentedEpoch = 0;
    return Object.freeze({
      claim: (epoch: number) => {
        if (!Number.isSafeInteger(epoch) || epoch <= presentedEpoch) return false;
        presentedEpoch = epoch;
        return true;
      },
    });
  });
  const [primaryCommands] = useState(() => ({ surface, primaryRoute, notificationsOpen }));
  const [mapHistoryResult] = useState(() => ({ current: false }));
  const setSurface = useCallback(
    (next: AppSurface) => {
      if (primaryCommands.surface !== next) mapHomeEntryCoordinator.invalidate();
      if (next !== 'PLACE_RESOLUTION') mapHistoryResult.current = false;
      primaryCommands.surface = next;
      setSurfaceState(next);
    },
    [mapHistoryResult, mapHomeEntryCoordinator, primaryCommands],
  );
  const setPrimaryRoute = useCallback(
    (next: PrimaryRoute) => {
      if (primaryCommands.primaryRoute !== next) mapHomeEntryCoordinator.invalidate();
      primaryCommands.primaryRoute = next;
      setPrimaryRouteState(next);
    },
    [mapHomeEntryCoordinator, primaryCommands],
  );
  const setNotificationsOpen = useCallback(
    (next: boolean) => {
      if (primaryCommands.notificationsOpen !== next) mapHomeEntryCoordinator.invalidate();
      primaryCommands.notificationsOpen = next;
      setNotificationsOpenState(next);
    },
    [mapHomeEntryCoordinator, primaryCommands],
  );
  const keyboardVisible = useSoftwareKeyboardVisible();
  // Keep the complete visibility conjunction together: shell contract tests and reviewers audit
  // that keyboard/sheet suppression changes only navigation, never product map activity.
  // prettier-ignore
  const navigationVisible =
    surface === 'PRIMARY' &&
    mode === 'MAP' &&
    !keyboardVisible && !mapPlaceSheetOpen &&
    archiveCardDetailIntent === null &&
    !homeSubpageOpen &&
    !mapSearchDetailOpen &&
    (primaryRoute !== 'queue' || courseHomePresentation);
  const homeActionVisible =
    DEV_VALIDATION_SURFACE === null && (primaryRoute !== 'queue' || courseHomePresentation);
  const authPrimaryRetained =
    (surface === 'AUTH' &&
      (authOrigin === 'ARCHIVE' ||
        authOrigin === 'MY_PAGE' ||
        authOrigin === 'PLACE_RESOLUTION')) ||
    (surface === 'SHARE_TUTORIAL' &&
      (primaryRoute === 'queue' ||
        ((primaryRoute === 'map' || primaryRoute === 'me') && homeSubpageOpen)));
  const primaryContentMounted = surface === 'PRIMARY' || authPrimaryRetained;
  const primaryContentPresentationMounted = primaryContentMounted || surface === 'PLACE_RESOLUTION';
  const primaryContentVisible = surface === 'PRIMARY';
  const productMapActive =
    DEV_VALIDATION_SURFACE === null &&
    !notificationsOpen &&
    surface === 'PRIMARY' &&
    primaryRoute === 'map' &&
    mode === 'MAP';
  const mapEntryRetained = productMapActive ||
    (mapHistoryResult.current && surface === 'PLACE_RESOLUTION' && primaryRoute === 'map');
  const mapEntryEpoch = mapEntryEpochCoordinator.preview(mapEntryRetained).epoch;
  const mapHomeSelected = DEV_VALIDATION_SURFACE === null && primaryRoute === 'map';
  const mapHomeEntryEpoch = mapHomeEntryCoordinator.preview(
    mapHomeSelected,
    productMapActive,
  ).epoch;

  useEffect(() => {
    mapEntryEpochCoordinator.commit(mapEntryRetained);
  }, [mapEntryEpochCoordinator, mapEntryRetained]);
  useEffect(() => {
    mapHomeEntryCoordinator.commit(mapHomeSelected, productMapActive);
  }, [mapHomeEntryCoordinator, mapHomeSelected, productMapActive]);

  const updateAuthOrigin = useCallback(
    (nextOrigin: AuthPresentationOrigin) => {
      authOriginRef.current = nextOrigin;
      setAuthOrigin(nextOrigin);
    },
    [authOriginRef],
  );

  const openAuth = useCallback(
    (origin: Exclude<AuthPresentationOrigin, 'NONE'>) => {
      const opened = openAuthPresentation(postLoginRoutingRef.current, origin);
      postLoginRoutingRef.current = opened.state;
      coursePolicyPresentationRef.current = null;
      setAuthPresentationGeneration(opened.generation);
      authReturnSuppressedRef.current = false;
      setAuthEntryFocusPending(false);
      if (origin === 'MY_PAGE')
        accountReturnRoute.current = primaryRoute === 'map' && homeSubpageOpen ? 'map' : 'me';
      updateAuthOrigin(origin);
      setSurface('AUTH');
      return opened.generation;
    },
    [
      authReturnSuppressedRef,
      coursePolicyPresentationRef,
      postLoginRoutingRef,
      updateAuthOrigin,
      accountReturnRoute,
      primaryRoute,
      homeSubpageOpen,
    ],
  );

  const [gatedSharePreview] = useState(() => ({ current: false }));
  const requireInitialAuthentication = useCallback(() => {
    if (postLoginRoutingRef.current.authPresentation?.status === 'active') return;
    gatedSharePreview.current = surface === 'DEV_VALIDATION' && DEV_VALIDATION_SURFACE === null;
    openAuth(
      gatedSharePreview.current || sharedEntryBinding.current !== null
        ? 'PLACE_RESOLUTION'
        : 'MY_PAGE',
    );
  }, [openAuth, postLoginRoutingRef, gatedSharePreview, sharedEntryBinding, surface]);

  const applyInitialAuthentication = useCallback(() => {
    // A fresh login has already consumed this presentation and selected the
    // tutorial. Session/policy recovery without a return event goes to home.
    if (
      postLoginRoutingRef.current.authPresentation?.status !== 'active' ||
      (authOriginRef.current !== 'MY_PAGE' &&
        !gatedSharePreview.current &&
        sharedEntryBinding.current === null)
    )
      return;
    postLoginRoutingRef.current = closeAuthPresentation(postLoginRoutingRef.current);
    setAuthPresentationGeneration(null);
    updateAuthOrigin('NONE');
    const resumeShare = gatedSharePreview.current;
    gatedSharePreview.current = false;
    setSurface(resumeShare ? 'DEV_VALIDATION' : 'PRIMARY');
  }, [
    postLoginRoutingRef,
    authOriginRef,
    updateAuthOrigin,
    setSurface,
    gatedSharePreview,
    sharedEntryBinding,
  ]);

  const completeInitialAuthentication = useCallback(() => {
    const owner = updateSession.current();
    updateEntries.route('auth-ready', () => updateSession.current() === owner, applyInitialAuthentication);
  }, [applyInitialAuthentication, updateEntries, updateSession]);

  const selectPrimary = useCallback(
    (nextRoute: PrimaryRoute) => {
      discardSharedEntry();
      setNotificationsOpen(false);
      placeAuthReturnPendingRef.current = false;
      placeSessionRef.current?.abortAndClear();
      setArchiveCardDetailIntent(null);
      setPrimaryRoute(selectPrimaryRoute(nextRoute));
    },
    [placeAuthReturnPendingRef, placeSessionRef, discardSharedEntry],
  );
  const selectPrimaryTab = useCallback(
    (nextRoute: PrimaryRoute) => {
      if (nextRoute === primaryRoute) {
        setPrimaryReselect((current) => ({ route: nextRoute, revision: (current?.revision ?? 0) + 1 }));
      }
      selectPrimary(nextRoute);
    },
    [primaryRoute, selectPrimary],
  );

  const openShareTutorial = useCallback(
    (origin: 'MANUAL_MY_PAGE' | 'MANUAL_ARCHIVE' = 'MANUAL_MY_PAGE') => {
      postLoginRoutingRef.current = openManualShareTutorial(postLoginRoutingRef.current, origin);
      setShareTutorialFocusTarget(null);
      setSurface('SHARE_TUTORIAL');
    },
    [postLoginRoutingRef],
  );

  const returnFromShareTutorial = useCallback(() => {
    const decision = exitShareTutorial(postLoginRoutingRef.current);
    if (decision.kind === 'ignored') return;
    postLoginRoutingRef.current = decision.state;
    if (primaryRoute === 'queue' && !decision.restoreManualEntryFocus) setPrimaryRoute('queue');
    else if (!(primaryRoute === 'map' && homeSubpageOpen && decision.restoreManualEntryFocus))
      setPrimaryRoute(decision.route);
    setSurface('PRIMARY');
    setShareTutorialFocusTarget(
      decision.restoreManualEntryFocus && (decision.route === 'me' || decision.route === 'archive')
        ? primaryRoute === 'map' && homeSubpageOpen
          ? 'map'
          : decision.route
        : null,
    );
  }, [postLoginRoutingRef, primaryRoute, homeSubpageOpen]);

  const applyAuthReturn = useCallback(
    (event: NativeAuthReturnEvent) => {
      const decision = routeNativeAuthReturn(postLoginRoutingRef.current, event);
      if (
        !acceptNotificationEducationLogin(
          decision,
          authReturnSuppressedRef.current,
          notificationEducationStore,
        )
      )
        return;
      if (decision.kind === 'ignored') return;
      setAcceptedAnnouncementLogin(value => value + 1);

      const returnToCoursePolicy =
        event.presentationGeneration !== null &&
        event.presentationGeneration === coursePolicyPresentationRef.current?.generation &&
        coursePolicyPresentationRef.current.ownsPrincipal();
      coursePolicyPresentationRef.current = null;
      postLoginRoutingRef.current = decision.state;
      authReturnSuppressedRef.current = true;
      setAuthPresentationGeneration(null);
      updateAuthOrigin('NONE');

      if (sharedEntryBinding.current !== null) {
        postLoginRoutingRef.current = discardShareTutorial(decision.state);
        setPrimaryRoute('map');
        setSurface('PRIMARY');
        return;
      }

      if (gatedSharePreview.current) {
        gatedSharePreview.current = false;
        postLoginRoutingRef.current = discardShareTutorial(decision.state);
        setSurface('DEV_VALIDATION');
        return;
      }

      if (decision.kind === 'open-post-login-tutorial') {
        placeAuthReturnPendingRef.current = false;
        setShareTutorialFocusTarget(null);
        if (returnToCoursePolicy) {
          postLoginRoutingRef.current = discardShareTutorial(decision.state);
          setPrimaryRoute('queue');
          setSurface('PRIMARY');
        } else setSurface('SHARE_TUTORIAL');
        return;
      }

      const origin = decision.origin;
      if (origin === 'ARCHIVE') {
        setPrimaryRoute('archive');
        setSurface('PRIMARY');
        return;
      }
      if (origin === 'PLACE_RESOLUTION') {
        placeAuthReturnPendingRef.current = false;
        setPrimaryRoute(placeAuthOriginRouteRef.current);
        setSurface('PLACE_RESOLUTION');
        return;
      }
      placeSessionRef.current?.abortAndClear();
      setExtractionModalOpen(false);
      setExtractionFocusPending(false);
      setScreenSnapshot(shareController.closePreview());
      setMode(resetUrlPreviewValidationMode());
      setPrimaryRoute(selectPrimaryRoute(decision.target));
      setSurface('PRIMARY');
    },
    [
      authReturnSuppressedRef,
      coursePolicyPresentationRef,
      notificationEducationStore,
      gatedSharePreview,
      sharedEntryBinding,
      placeAuthOriginRouteRef,
      placeAuthReturnPendingRef,
      placeSessionRef,
      postLoginRoutingRef,
      shareController,
      updateAuthOrigin,
    ],
  );

  const returnFromAuth = useCallback((event: NativeAuthReturnEvent) => {
    const owner=updateSession.current();
    updateEntries.route('auth', () => updateSession.current() === owner, () => applyAuthReturn(event));
  }, [applyAuthReturn, updateEntries, updateSession]);

  const dismissAuth = useCallback(() => {
    const origin = authOriginRef.current;
    if (origin === 'NONE') return;
    const closingSharedEntry = sharedEntryBinding.current !== null;
    if (closingSharedEntry) discardSharedEntry();
    postLoginRoutingRef.current = closeAuthPresentation(postLoginRoutingRef.current);
    coursePolicyPresentationRef.current = null;
    authReturnSuppressedRef.current = true;
    setAuthPresentationGeneration(null);
    updateAuthOrigin('NONE');
    if (closingSharedEntry) {
      placeSessionRef.current?.abortAndClear();
      setExtractionModalOpen(false);
      setPrimaryRoute('map');
      setSurface('PRIMARY');
      return;
    }
    if (origin === 'PLACE_RESOLUTION') {
      placeAuthReturnPendingRef.current = false;
      setPrimaryRoute(placeAuthOriginRouteRef.current);
      setSurface('PLACE_RESOLUTION');
      return;
    }
    if (origin === 'MY_PAGE' && primaryRoute === 'queue') {
      setSurface('PRIMARY');
      return;
    }
    setPrimaryRoute(origin === 'ARCHIVE' ? 'archive' : accountReturnRoute.current);
    setSurface('PRIMARY');
    if (origin === 'MY_PAGE') setAuthEntryFocusPending(true);
  }, [
    authOriginRef,
    authReturnSuppressedRef,
    accountReturnRoute,
    sharedEntryBinding,
    discardSharedEntry,
    placeSessionRef,
    coursePolicyPresentationRef,
    placeAuthOriginRouteRef,
    placeAuthReturnPendingRef,
    postLoginRoutingRef,
    primaryRoute,
    updateAuthOrigin,
  ]);

  const openArchiveCardDetail = useCallback((intent: SavedPlaceLibraryNavigationIntent) => {
    setArchiveCardDetailIntent(intent);
  }, []);

  const openArchiveAuth = useCallback(() => openAuth('ARCHIVE'), [openAuth]);
  const openArchiveDetailAuth = useCallback(() => {
    setArchiveCardDetailIntent(null);
    openArchiveAuth();
  }, [openArchiveAuth]);

  useEffect(() => {
    if (surface !== 'PRIMARY' || primaryRoute !== 'archive') {
      setArchiveCardDetailIntent(null);
    }
  }, [primaryRoute, surface]);

  useEffect(() => {
    // The standalone tutorial review surface owns the root exclusively. Do not even compose the
    // incoming-share lifecycle in this mode: a late cold/warm payload must not replace the
    // memory-only tutorial with URL Preview. Product surfaces keep the existing runtime below.
    if (SHARE_TUTORIAL_REVIEW_ENABLED) {
      shareController.dispose();
      return undefined;
    }

    shareController.activate();
    const unsubscribe = shareController.subscribe((nextSnapshot) => {
      const owner = updateSession.current();
      updateEntries.route('share', () => updateSession.current() === owner, () => {
      const importRead = sharedEntryBinding.importRead;
      sharedEntryBinding.importRead = null;
      if (productShareEnabled && process.env.EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED === '1' &&
          nextSnapshot.initial.kind === 'ACCEPTED_URL' && isNaverShareSource(nextSnapshot.initial.url)) {
        const { importOwner: owner, profile, phase } = sharedEntryBinding;
        const entry = importRead === null ? null : bindAndroidNaverShare({
          url: nextSnapshot.initial.url, revision: nextSnapshot.revision,
          owner: importRead.owner, createdAt: Date.now(),
        }, owner, profile, phase);
        setPendingNaverShare(entry);
        shareController.releaseShareSnapshot();
        return;
      }
      if (nextSnapshot.initial.kind !== 'MANUAL_EMPTY') setPendingNaverShare(null);
      postLoginRoutingRef.current = discardShareTutorial(
        closeAuthPresentation(postLoginRoutingRef.current),
      );
      authReturnSuppressedRef.current = true;
      setAuthPresentationGeneration(null);
      authOriginRef.current = 'NONE';
      setAuthOrigin('NONE');
      placeAuthReturnPendingRef.current = false;
      placeSessionRef.current?.abortAndClear();
      setExtractionModalOpen(false);
      setExtractionFocusPending(false);
      if (productShareEnabled && nextSnapshot.initial.kind !== 'MANUAL_EMPTY') {
        setCreatedExtractionJob(null);
        setSharedEntryRevision(nextSnapshot.revision);
        const binding = {
          owner: sharedEntryBinding.owner,
          profile: sharedEntryBinding.profile,
        };
        sharedEntryBinding.current = binding;
        setPendingSharedEntry({
          revision: nextSnapshot.revision,
          isCurrent: (owner, profile) =>
            sharedEntryBinding.current === binding &&
            binding.owner === owner &&
            binding.profile === profile,
          input:
            nextSnapshot.initial.kind === 'ACCEPTED_URL'
              ? { kind: 'accepted', url: nextSnapshot.initial.url }
              : {
                  kind: 'rejected',
                  message: sharedUrlRejectedMessage(nextSnapshot.initial.reason),
                },
        });
        extractionActionTagRef.current = null;
        setNotificationsOpen(false);
        setArchiveCardDetailIntent(null);
        setPrimaryRoute('map');
        setMode('MAP');
        setExtractionModalOpen(true);
        setSurface('PRIMARY');
        return;
      }
      setScreenSnapshot(nextSnapshot);
      setMode('URL_PREVIEW');
      setSurface('DEV_VALIDATION');
      });
    });
    const runtime = startShareEntryRuntime({
      consume: () => {
        const { importOwner, profile, phase } = sharedEntryBinding;
        sharedEntryBinding.importRead = advanceAndroidNaverOwner(importOwner, importOwner, profile, phase);
        return consumeSharedPayloads(expoSharingPort);
      },
      discardPractice: Platform.OS === 'android'
        ? () => discardAndroidShareSetupPractice(expoSharingPort)
        : undefined,
      controller: shareController,
      enabled: SHARE_INTENT_ENABLED,
      linkSource: deferShareLinks(Linking, updateEntries, () => updateSession.current()),
    });

    return () => {
      unsubscribe();
      runtime.stop();
      shareController.dispose();
    };
  }, [
    authOriginRef,
    authReturnSuppressedRef,
    placeAuthReturnPendingRef,
    placeSessionRef,
    postLoginRoutingRef,
    shareController,
    productShareEnabled,
    sharedEntryBinding,
    extractionActionTagRef,
  ]);

  // R23. close는 기존 reset을 실행하고 primary map으로 돌아갑니다. archive나 me에서 share가
  // 유입돼 Preview로 전환됐더라도 닫으면 지도가 보여야 하므로 primary route도 함께 되돌립니다.
  const closePreview = useCallback(() => {
    placeAuthReturnPendingRef.current = false;
    placeSessionRef.current?.abortAndClear();
    setScreenSnapshot(shareController.closePreview());
    setMode(resetUrlPreviewValidationMode());
    setPrimaryRoute(INITIAL_PRIMARY_ROUTE);
    setSurface('PRIMARY');
  }, [placeAuthReturnPendingRef, placeSessionRef, shareController]);

  const handleManualInteraction = useCallback(() => {
    setScreenSnapshot(shareController.releaseShareSnapshot());
  }, [shareController]);

  const selectMode = useCallback(
    (nextMode: UrlPreviewValidationMode) => {
      if (nextMode === 'URL_PREVIEW' && mode === 'URL_PREVIEW') {
        return;
      }
      if (nextMode === 'URL_PREVIEW') {
        placeAuthReturnPendingRef.current = false;
        placeSessionRef.current?.abortAndClear();
        setScreenSnapshot(shareController.openManualPreview());
        setSurface('DEV_VALIDATION');
      } else {
        // R23. MAP 선택도 primary map으로 돌아갑니다.
        setScreenSnapshot(shareController.selectMap());
        setPrimaryRoute(INITIAL_PRIMARY_ROUTE);
        setSurface('PRIMARY');
      }
      setMode(selectUrlPreviewValidationMode(nextMode));
    },
    [mode, placeAuthReturnPendingRef, placeSessionRef, shareController],
  );

  const openPlaceResolution = useCallback(
    (event?: GestureResponderEvent) => {
      extractionActionTagRef.current =
        event === undefined
          ? null
          : (findNodeHandle(event.currentTarget as unknown as number) ?? null);
      setExtractionModalOpen(true);
      placeSessionRef.current?.openUrlEntry();
    },
    [extractionActionTagRef, placeSessionRef],
  );

  const openPreparedExtractionResult = useCallback(
    (selection: AnyExtractionJobSelection, onDisplayed: () => void, origin?: 'map-history') => {
      mapHistoryResult.current = origin === 'map-history';
      setNotificationsOpen(false);
      setExtractionModalOpen(false);
      setExtractionFocusPending(false);
      placeSessionRef.current?.openPreparedResult(selection, onDisplayed);
    },
    [mapHistoryResult, placeSessionRef],
  );

  const restoreExtractionActionFocus = useCallback(() => {
    setExtractionModalOpen(false);
    if (sharedEntryBinding.current !== null) {
      discardSharedEntry();
      setExtractionFocusPending(false);
      setPrimaryRoute('map');
      setSurface('PRIMARY');
      return;
    }
    setExtractionFocusPending(true);
  }, [sharedEntryBinding, discardSharedEntry, setPrimaryRoute, setSurface]);

  const returnFromPlaceResolution = useCallback(() => {
    placeAuthReturnPendingRef.current = false;
    setSurface('PRIMARY');
    restoreExtractionActionFocus();
  }, [placeAuthReturnPendingRef, restoreExtractionActionFocus]);

  const completePlaceResolutionSave = useCallback(() => {
    discardSharedEntry();
    setNotificationsOpen(false);
    placeAuthReturnPendingRef.current = false;
    placeSessionRef.current?.abortAndClear();
    authReturnSuppressedRef.current = true;
    postLoginRoutingRef.current = discardShareTutorial(
      closeAuthPresentation(postLoginRoutingRef.current),
    );
    setAuthPresentationGeneration(null);
    updateAuthOrigin('NONE');
    setArchiveCardDetailIntent(null);
    setExtractionModalOpen(false);
    setExtractionFocusPending(false);
    setArchiveInvalidationGeneration((generation) => generation + 1);
    setPrimaryRoute('archive');
    setSurface('PRIMARY');
  }, [
    authReturnSuppressedRef,
    placeAuthReturnPendingRef,
    placeSessionRef,
    postLoginRoutingRef,
    updateAuthOrigin,
    discardSharedEntry,
  ]);

  const showPlaceResolutionInputProblem = useCallback(() => {
    setExtractionModalOpen(true);
    setSurface('PRIMARY');
  }, []);

  useEffect(() => {
    if (!extractionFocusPending || !navigationVisible) {
      return undefined;
    }
    const focusTask = InteractionManager.runAfterInteractions(() => {
      if (extractionActionTagRef.current !== null) {
        AccessibilityInfo.setAccessibilityFocus(extractionActionTagRef.current);
      }
      setExtractionFocusPending(false);
    });
    return () => focusTask.cancel();
  }, [extractionActionTagRef, extractionFocusPending, navigationVisible]);

  useEffect(() => {
    if (
      shareTutorialFocusTarget === null ||
      surface !== 'PRIMARY' ||
      (!navigationVisible && !homeSubpageOpen) ||
      primaryRoute !== shareTutorialFocusTarget
    ) {
      return undefined;
    }
    const focusTask = InteractionManager.runAfterInteractions(() => {
      const target = findNodeHandle(
        shareTutorialFocusTarget === 'archive'
          ? archiveTutorialEntryRef.current
          : shareTutorialEntryRef.current,
      );
      if (target !== null) {
        AccessibilityInfo.setAccessibilityFocus(target);
      }
      setShareTutorialFocusTarget(null);
    });
    return () => focusTask.cancel();
  }, [
    archiveTutorialEntryRef,
    homeSubpageOpen,
    navigationVisible,
    primaryRoute,
    shareTutorialEntryRef,
    shareTutorialFocusTarget,
    surface,
  ]);

  useEffect(() => {
    if (
      !authEntryFocusPending ||
      surface !== 'PRIMARY' ||
      (!navigationVisible && !homeSubpageOpen) ||
      (primaryRoute !== 'me' && primaryRoute !== 'map')
    ) {
      return undefined;
    }
    const focusTask = InteractionManager.runAfterInteractions(() => {
      const target = findNodeHandle(authEntryRef.current);
      if (target !== null) AccessibilityInfo.setAccessibilityFocus(target);
      setAuthEntryFocusPending(false);
    });
    return () => focusTask.cancel();
  }, [
    authEntryFocusPending,
    authEntryRef,
    navigationVisible,
    primaryRoute,
    surface,
    homeSubpageOpen,
  ]);

  useEffect(() => {
    if (surface !== 'PLACE_RESOLUTION') {
      return undefined;
    }
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      placeAuthReturnPendingRef.current = false;
      placeSessionRef.current?.abortAndClear();
      setSurface('PRIMARY');
      restoreExtractionActionFocus();
      return true;
    });
    return () => subscription.remove();
  }, [placeAuthReturnPendingRef, placeSessionRef, restoreExtractionActionFocus, surface]);

  useEffect(() => {
    if (!notificationsOpen || surface !== 'PRIMARY') return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      setNotificationsOpen(false);
      return true;
    });
    return () => subscription.remove();
  }, [notificationsOpen, surface]);

  // R14, R15, R22. URL Preview secondary flow와 software keyboard 표시 중에는 Bottom
  // Navigation과 그 content reservation을 함께 제거하고, 조건이 풀리면 같은 primary route로
  // 복원합니다. primary route state는 secondary mode와 분리돼 있어 별도 저장이 필요 없습니다.
  const navigationMounted =
    !homeSubpageOpen &&
    archiveCardDetailIntent === null &&
    (navigationVisible ||
      extractionModalOpen ||
      extractionFocusPending ||
      surface === 'PLACE_RESOLUTION');

  const fullBleedArtRoute =
    primaryRoute === 'community' || (primaryRoute === 'queue' && !nativeCoursesEnabled());
  // Map/MyRoom root pages keep their own bottom bar through native push/pop. The next
  // page covers the bar instead of removing it and resizing the retained root at pop end.
  const embeddedNavigation =
    DEV_VALIDATION_SURFACE === null &&
    mode === 'MAP' &&
    (primaryRoute === 'map' ||
      (primaryRoute === 'me' && myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED)) ||
      // The board's detail and composer pages cover the bar like Map/MyRoom pages instead of removing it mid-transition.
      (primaryRoute === 'community' &&
        communityBoardEnabled(
          process.env.EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED,
          myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED),
        )));
  // Keep the iOS map viewport stable while its native sheet replaces the
  // footer. Removing the bar's layout can cancel MapLibre's in-flight easeTo.
  const retainMapFooterLayout =
    embeddedNavigation &&
    primaryRoute === 'map' &&
    Platform.OS === 'ios' &&
    (nativeMapSearchEnabled() || nativeLocationVisitsEnabled());
  const rootNavigationMounted = embeddedNavigation
    ? (surface === 'PRIMARY' || (surface === 'AUTH' && authPrimaryRetained)) &&
      (retainMapFooterLayout || (!keyboardVisible && !mapPlaceSheetOpen && !mapSearchDetailOpen))
    : navigationMounted;
  const rootNavigation = rootNavigationMounted ? (
    <View
      testID="primary-navigation"
      pointerEvents={navigationVisible ? 'auto' : 'none'}
      accessibilityElementsHidden={!navigationVisible}
      importantForAccessibility={navigationVisible ? 'auto' : 'no-hide-descendants'}
      style={[
        styles.navigationPresentation,
        navigationVisible || embeddedNavigation ? null : styles.navigationHidden,
        retainMapFooterLayout && !navigationVisible ? { opacity: 0 } : null,
      ]}
    >
      <BottomNavigation
        selectedRoute={primaryRoute}
        secondaryActive={notificationsOpen}
        onHomeAction={homeActionVisible ? () => selectPrimary('map') : undefined}
        onSelect={selectPrimaryTab}
      />
    </View>
  ) : null;

  const mapFooterVisible =
    surface === 'PRIMARY' &&
    mode === 'MAP' &&
    archiveCardDetailIntent === null &&
    (retainMapFooterLayout || !homeSubpageOpen) &&
    !mapSearchDetailOpen;
  const mapNavigationFooter =
    retainMapFooterLayout && rootNavigation
      ? cloneElement(rootNavigation, {
          pointerEvents: mapFooterVisible ? 'auto' : 'none',
          accessibilityElementsHidden: !mapFooterVisible,
          importantForAccessibility: mapFooterVisible ? 'auto' : 'no-hide-descendants',
          style: [styles.navigationPresentation, { zIndex: 0, opacity: mapFooterVisible ? 1 : 0 }],
        })
      : rootNavigation;

  const renderApp = (naverImport: NaverImportController | null, importActivation: number) => (
      <NativeExtractionRegistration enabled={DEV_VALIDATION_SURFACE === null && !SHARE_TUTORIAL_REVIEW_ENABLED}>
      {(extractionRegistration) => <>
      {productShareEnabled ? <AndroidShareAuthBoundary onOwner={onSharedOwner} /> : null}
      <NativeAuthEntry
        enabled={DEV_VALIDATION_SURFACE === null && !SHARE_TUTORIAL_REVIEW_ENABLED}
        presentationGeneration={authPresentationGeneration}
        onAuthenticationRequired={requireInitialAuthentication}
        onSessionReady={completeInitialAuthentication}
      >
        <Surface
          style={[
            styles.root,
            (notificationsOpen || settingsPresentationOpen) &&
              surface === 'PRIMARY' &&
              styles.notificationBackground,
          ]}
          variant="canvas"
        >
          <View
            style={[
              styles.bounded,
              {
                paddingTop: appSurfaceTopPadding(
                  surface,
                  insets.top,
                  (fullBleedArtRoute ||
                    primaryRoute === 'map' ||
                    (primaryRoute === 'me' &&
                      myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED))) &&
                    DEV_VALIDATION_SURFACE == null,
                ),
              },
            ]}
          >
            {/* Validation harness는 exact dev selector로 cold start한 경우에만 노출합니다. */}
            {surface !== 'PLACE_RESOLUTION' &&
            surface !== 'AUTH' &&
            DEV_VALIDATION_SURFACE != null &&
            (mode === 'URL_PREVIEW' || primaryRoute === 'map') ? (
              <ValidationModeSwitch mode={mode} onSelect={selectMode} />
            ) : null}
            {/* Owner-approved Native spacing: CHANGELOG.md. Only the FAB rises by 19dp. */}
            <View style={styles.content}>
              {surface === 'SHARE_TUTORIAL_REVIEW' ? (
                <ShareTutorialReviewHarness
                  renderResultPreview={renderShareTutorialResultPreview}
                />
              ) : surface === 'SHARE_TUTORIAL' ? (
                <ShareTutorialScreen
                  onExit={returnFromShareTutorial}
                  renderResultPreview={renderShareTutorialResultPreview}
                  socialBackground={SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND}
                />
              ) : surface === 'DEV_VALIDATION' && mode === 'URL_PREVIEW' ? (
                <UrlPreviewScreen
                  key={screenSnapshot.revision}
                  initialSnapshot={screenSnapshot.initial}
                  requestCoordinator={shareController.requestCoordinator}
                  onClose={closePreview}
                  onManualInteraction={handleManualInteraction}
                />
              ) : null}
              {primaryContentPresentationMounted && naverImport !== null ? (
                <View
                  accessibilityElementsHidden={!primaryContentVisible && surface !== 'AUTH'}
                  importantForAccessibility={
                    primaryContentVisible || surface === 'AUTH' ? 'auto' : 'no-hide-descendants'
                  }
                  style={[
                    styles.primaryPresentation,
                    primaryContentVisible || surface === 'AUTH' ? null : styles.navigationHidden,
                  ]}
                >
                  <PrimaryRouteContent
                    androidProductShareEnabled={productShareEnabled}
                    androidShareEntryBusy={productShareEnabled &&
                      (extractionModalOpen || pendingSharedEntry !== null ||
                        sharedEntryBinding.current !== null)}
                    extractionRegistration={extractionRegistration}
                    productMeasurementEligible={DEV_VALIDATION_SURFACE === null && !SHARE_TUTORIAL_REVIEW_ENABLED &&
                      (surface === 'PRIMARY' || surface === 'PLACE_RESOLUTION')}
                    authPresentation={
                      surface === 'AUTH'
                        ? {
                            origin: authOrigin,
                            presentationGeneration: authPresentationGeneration,
                            onDismiss: dismissAuth,
                          }
                        : undefined
                    }
                    navigationFooter={embeddedNavigation ? rootNavigation : undefined}
                    mapNavigationFooter={embeddedNavigation ? mapNavigationFooter : undefined}
                    primaryTopInset={
                      (primaryRoute === 'map' ||
                        (primaryRoute === 'me' &&
                          myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED))) &&
                      DEV_VALIDATION_SURFACE == null
                        ? insets.top
                        : 0
                    }
                    notificationEducationStore={notificationEducationStore}
                    announcementEntries={announcementEntries}
                    acceptedAnnouncementLogin={acceptedAnnouncementLogin}
                    automaticAnnouncementSession={nativeAnnouncementsEnabled() ? automaticAnnouncementSession : null}
                    educationMapAvailable={
                      productMapActive &&
                      !extractionModalOpen &&
                      !mapPlaceSheetOpen &&
                      !mapSearchDetailOpen &&
                      !homeSubpageOpen &&
                      !keyboardVisible &&
                      pendingSharedEntry === null && sharedEntryBinding.current === null &&
                      createdExtractionJob === null && !extractionFocusPending
                    }
                    onHomeSubpageChange={setHomeSubpageOpen}
                    onSettingsPresentationChange={setSettingsPresentationOpen}
                    archiveInvalidationGeneration={archiveInvalidationGeneration}
                    archiveTutorialEntryRef={archiveTutorialEntryRef}
                    authEntryRef={authEntryRef}
                    onArchiveAuthRequested={openArchiveAuth}
                    naverImport={naverImport}
                    importActivation={importActivation}
                    pendingNaverShare={pendingNaverShare}
                    onConsumeNaverShare={(revision) => setPendingNaverShare((entry) => entry?.revision === revision ? null : entry)}
                    onNavigateImportArchive={() => { setPrimaryRoute('archive'); setSurface('PRIMARY'); }}
                    onArchiveOpenCardDetail={openArchiveCardDetail}
                    archiveCardDetailIntent={archiveCardDetailIntent}
                    onArchiveCloseCardDetail={() => setArchiveCardDetailIntent(null)}
                    onNavigateDirectionsMap={() => selectPrimary('map')}
                    onArchiveDetailAuthRequested={openArchiveDetailAuth}
                    onMapSheetOpenChange={setMapPlaceSheetOpen}
                    onMapSearchDetailOpenChange={setMapSearchDetailOpen}
                    onCourseHomePresentationChange={setCourseHomePresentation}
                    mapActive={productMapActive}
                    mapEntryEpoch={mapEntryEpoch}
                    mapHomeEntryEpoch={mapHomeEntryEpoch}
                    mapHomeEntryOwner={mapHomeEntryCoordinator}
                    locationNoticeBudget={locationNoticeBudget}
                    onOpenAuth={() => openAuth('MY_PAGE')}
                    onOpenCourseAuth={(policyConsent, ownsPrincipal) => {
                      const generation = openAuth('MY_PAGE');
                      coursePolicyPresentationRef.current = policyConsent
                        ? { generation, ownsPrincipal }
                        : null;
                      return generation;
                    }}
                    notificationsOpen={notificationsOpen}
                    retentionTaps={retentionTaps}
                    onCloseNotifications={() => setNotificationsOpen(false)}
                    onOpenNotifications={() => setNotificationsOpen(true)}
                    sharedEntryRevision={sharedEntryRevision}
                    createdExtractionJob={createdExtractionJob}
                    onCreatedExtractionConsumed={() => setCreatedExtractionJob(null)}
                    onOpenExtractionSelection={openPreparedExtractionResult}
                    mapHistoryResultInvalidations={mapHistoryResultInvalidations}
                    onOpenShareTutorial={openShareTutorial}
                    primaryContentVisible={primaryContentVisible}
                    route={primaryRoute}
                    shareTutorialEntryRef={shareTutorialEntryRef}
                    useValidationMap={DEV_VALIDATION_SURFACE != null}
                    petEligible={
                      DEV_VALIDATION_SURFACE === null && navigationVisible && surface === 'PRIMARY' &&
                      !notificationsOpen && !settingsPresentationOpen
                    }
                    onSelectPrimaryRoute={selectPrimary}
                    primaryReselect={primaryReselect}
                  />
                </View>
              ) : null}
              <PlaceCandidateSelectionApp
                ref={placeSessionRef}
                onCardCreated={productEvents.extractionCardCreated}
                onExtractionAccepted={productEvents.extractionAccepted}
                onResultDisplayed={productEvents.resultDisplayed}
                pendingSharedEntry={pendingSharedEntry}
                onSharedEntryConsumed={consumeSharedEntry}
                onSharedEntryInteraction={productShareEnabled ? interactWithSharedEntry : undefined}
                active={surface === 'PLACE_RESOLUTION'}
                onPreparedResultInvalidated={(target) => {
                  if (mapHistoryResult.current) {
                    setMapHistoryResultInvalidations(value => value + 1);
                  } else {
                    setCreatedExtractionJob(target);
                  }
                  setNotificationsOpen(false);
                  setSurface('PRIMARY');
                }}
                onJobCreated={(job, owner) => {
                  if ((job.schemaVersion !== 'extraction-job.v2' && job.schemaVersion !== 'extraction-job.v3')) return;
                  setCreatedExtractionJob({ jobId: job.jobId, owner, epoch: job.dataEpoch });
                  setExtractionModalOpen(false);
                  setNotificationsOpen(false);
                  setSurface('PRIMARY');
                }}
                loginReturnTarget={
                  primaryRoute === 'queue' || primaryRoute === 'community' ? 'map' : primaryRoute
                }
                onAuthLoginRequested={() => {
                  placeAuthOriginRouteRef.current = primaryRoute;
                  placeAuthReturnPendingRef.current = true;
                  openAuth('PLACE_RESOLUTION');
                }}
                onAuthPolicyRequested={() => {
                  placeAuthOriginRouteRef.current = primaryRoute;
                  placeAuthReturnPendingRef.current = true;
                  openAuth('PLACE_RESOLUTION');
                }}
                onCancelRequest={returnFromPlaceResolution}
                onDiscardedRecheckDismissed={returnFromPlaceResolution}
                onInputProblem={showPlaceResolutionInputProblem}
                onModalDismissed={restoreExtractionActionFocus}
                onSaveCompleted={completePlaceResolutionSave}
                onRequestStarted={() => {
                  setExtractionModalOpen(false);
                  setExtractionFocusPending(false);
                  setSurface('PLACE_RESOLUTION');
                }}
                onReturnToPrimary={returnFromPlaceResolution}
              />
            </View>
          </View>
          {!embeddedNavigation ? rootNavigation : null}
        </Surface>
      </NativeAuthEntry>
    </>}
      </NativeExtractionRegistration>
  );

  return (
    <NativeAuthProvider onReturnTarget={returnFromAuth}>
      {update.controller ? <UpdateSessionFenceBinding binding={updateSession} /> : null}
      {SHARE_TUTORIAL_REVIEW_ENABLED ? renderApp(null, 0) : (
        <NaverImportSession invalidateArchive={() => setArchiveInvalidationGeneration((generation) => generation + 1)}>
          {renderApp}
        </NaverImportSession>
      )}
    </NativeAuthProvider>
  );
}

/**
 * App root는 primary route를 선택하고 각 feature의 public entry와 callback만 조합합니다.
 * My Page는 entry presentation을 소유하고 tutorial presentation을 직접 import하지 않습니다.
 */
function PrimaryRouteContent({
  androidProductShareEnabled,
  androidShareEntryBusy,
  extractionRegistration,
  productMeasurementEligible,
  authPresentation,
  navigationFooter,
  mapNavigationFooter,
  primaryTopInset = 0,
  notificationEducationStore,
  announcementEntries,
  acceptedAnnouncementLogin,
  automaticAnnouncementSession,
  educationMapAvailable,
  onHomeSubpageChange,
  onSettingsPresentationChange,
  archiveCardDetailIntent,
  archiveInvalidationGeneration,
  archiveTutorialEntryRef,
  authEntryRef,
  onArchiveAuthRequested,
  naverImport,
  importActivation,
  pendingNaverShare,
  onConsumeNaverShare,
  onNavigateImportArchive,
  onArchiveCloseCardDetail,
  onNavigateDirectionsMap,
  onArchiveDetailAuthRequested,
  onArchiveOpenCardDetail,
  onMapSheetOpenChange,
  onMapSearchDetailOpenChange,
  onCourseHomePresentationChange,
  mapActive,
  mapEntryEpoch,
  mapHomeEntryEpoch,
  mapHomeEntryOwner,
  locationNoticeBudget,
  onOpenAuth,
  onOpenCourseAuth,
  notificationsOpen,
  retentionTaps,
  onCloseNotifications,
  onOpenNotifications,
  onOpenExtractionSelection,
  mapHistoryResultInvalidations,
  createdExtractionJob,
  sharedEntryRevision = 0,
  onCreatedExtractionConsumed,
  onOpenShareTutorial,
  primaryContentVisible,
  route,
  shareTutorialEntryRef,
  useValidationMap,
  petEligible = false,
  onSelectPrimaryRoute,
  primaryReselect = null,
}: {
  readonly petEligible?: boolean;
  readonly onSelectPrimaryRoute?: (route: PrimaryRoute) => void;
  readonly primaryReselect?: PrimaryReselect | null;
  readonly extractionRegistration: NativeExtractionRegistrationState;
  readonly androidProductShareEnabled: boolean;
  readonly androidShareEntryBusy: boolean;
  readonly productMeasurementEligible: boolean;
  readonly authPresentation?: {
    readonly origin: AuthPresentationOrigin;
    readonly presentationGeneration: NativeAuthPresentationGeneration | null;
    readonly onDismiss: () => void;
  };
  readonly navigationFooter?: ReactNode;
  readonly mapNavigationFooter?: ReactNode;
  readonly primaryTopInset?: number;
  readonly notificationEducationStore: NotificationEducationStore;
  readonly announcementEntries: AnnouncementEntryCoordinator;
  readonly acceptedAnnouncementLogin: number;
  readonly automaticAnnouncementSession: AutomaticAnnouncementSession | null;
  readonly educationMapAvailable: boolean;
  readonly onHomeSubpageChange: (open: boolean) => void;
  readonly onSettingsPresentationChange: (open: boolean) => void;
  readonly archiveCardDetailIntent: SavedPlaceLibraryNavigationIntent | null;
  readonly archiveInvalidationGeneration: number;
  readonly archiveTutorialEntryRef: { current: View | null };
  readonly authEntryRef: { current: View | null };
  readonly onArchiveAuthRequested: () => void;
  readonly naverImport: NaverImportController;
  readonly importActivation: number;
  readonly pendingNaverShare: AndroidNaverImportEntry | null;
  readonly onConsumeNaverShare: (revision: number) => void;
  readonly onNavigateImportArchive: () => void;
  readonly onArchiveCloseCardDetail: () => void;
  readonly onNavigateDirectionsMap: () => void;
  readonly onArchiveDetailAuthRequested: () => void;
  readonly onArchiveOpenCardDetail: (intent: SavedPlaceLibraryNavigationIntent) => void;
  readonly onMapSheetOpenChange: (open: boolean) => void;
  readonly onMapSearchDetailOpenChange: (open: boolean) => void;
  readonly onCourseHomePresentationChange: (home: boolean) => void;
  readonly mapActive: boolean;
  readonly mapEntryEpoch: number;
  readonly mapHomeEntryEpoch: number;
  readonly mapHomeEntryOwner: object & { readonly invalidate: () => void };
  readonly locationNoticeBudget: NativeLocationNoticeBudget;
  readonly onOpenAuth: () => void;
  readonly onOpenCourseAuth: (
    policyConsent: boolean,
    ownsPrincipal: () => boolean,
  ) => NativeAuthPresentationGeneration;
  readonly notificationsOpen: boolean;
  readonly retentionTaps: RetentionNotificationTaps;
  readonly onCloseNotifications: () => void;
  readonly onOpenNotifications: () => void;
  readonly sharedEntryRevision?: number;
  readonly mapHistoryResultInvalidations: number;
  readonly createdExtractionJob?: { jobId: string; owner: number; epoch: string } | null;
  readonly onCreatedExtractionConsumed?: () => void;
  readonly onOpenExtractionSelection: (
    selection: AnyExtractionJobSelection,
    onDisplayed: () => void,
    origin?: 'map-history',
  ) => void;
  readonly onOpenShareTutorial: (origin?: 'MANUAL_MY_PAGE' | 'MANUAL_ARCHIVE') => void;
  readonly primaryContentVisible: boolean;
  readonly route: PrimaryRoute;
  readonly shareTutorialEntryRef: { current: View | null };
  readonly useValidationMap: boolean;
}) {
  const primaryInsets = useSafeAreaInsets();
  const auth = useNativeAuth();
  const [importEntryRef] = useState<{ current: View | null }>(() => ({ current: null }));
  const importView = useSyncExternalStore(naverImport.subscribe, naverImport.getSnapshot, naverImport.getSnapshot);
  const [archiveIntentCardIds, setArchiveIntentCardIds] = useState<readonly string[]>([]);
  const archiveIntentStatuses = useEnrichmentIntentObservation(
    auth.enrichmentIntents, archiveIntentCardIds, !importView.open, auth.savedPlacePrincipalEpoch,
  );
  useEffect(() => () => naverImport.close(), [naverImport]);
  const restoreImportFocus = useCallback(() => {
    InteractionManager.runAfterInteractions(() => {
      const target = findNodeHandle(importEntryRef.current);
      if (target !== null) AccessibilityInfo.setAccessibilityFocus(target);
    });
  }, []);
  const productMeasurementActive = productMeasurementEligible && auth.state.phase === 'authenticated';
  useEffect(() => mountProductMeasurement(productMeasurementActive), [productMeasurementActive]);
  const authPage =
    !!authPresentation && nativeAuthShowsBack(auth.state, auth.residualRecovery != null);
  const [locationUsage] = useState(createInstalledLocationUsageStore);
  const locationUsageSnapshot = useSyncExternalStore(
    locationUsage.subscribe,
    locationUsage.getSnapshot,
    locationUsage.getSnapshot,
  );
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [settingsMenuOpen, setSettingsMenuOpen] = useState(false);
  const support = useNativeSupportFeature(route === 'map' ? 'MAP' : 'MY_PAGE');
  const update = useAppUpdate();
  const [updateRoutes] = useState(() => new UpdateEntryDeferral(update.controller));
  const [updateRouteOwner] = useState<{current: () => string}>(() => ({current: () => ''}));
  updateRouteOwner.current = () => JSON.stringify([
    auth.currentMyHomePrincipalEpoch?.() ?? auth.notificationPrincipalEpoch,
    auth.principalBindingEpoch, auth.placeProfile, auth.currentPlaceDataEpoch?.(), auth.currentPlaceInteractionEpoch?.(),
  ]);
  useEffect(() => {updateRoutes.flush();}, [updateRoutes, update.snapshot.decision]);
  useEffect(() => () => updateRoutes.clear(), [updateRoutes]);
  const [automaticAnnouncement, setAutomaticAnnouncement] = useState<{ owner: number; visible: boolean } | null>(null);
  const automaticAnnouncementOpen = nativeAnnouncementsEnabled() && automaticAnnouncement?.owner === auth.notificationPrincipalEpoch && automaticAnnouncement.visible;
  const automaticAnnouncementVisibility = useCallback((owner: number, visible: boolean) => {
    setAutomaticAnnouncement(previous => previous?.owner === owner && previous.visible === visible ? previous : { owner, visible });
  }, []);
  const [mapPresentation, setMapPresentation] = useState<{ owner: number; busy: boolean } | null>(null);
  const mapPresentationBusy = mapPresentation !== null && mapPresentation.owner === auth.notificationPrincipalEpoch && mapPresentation.busy;
  const automaticMapReady = mapPresentation !== null && mapPresentation.owner === auth.notificationPrincipalEpoch && !mapPresentation.busy;
  const [announcementOwner, setAnnouncementOwner] = useState<number | null>(null);
  const announcementsOpen =
    nativeAnnouncementsEnabled() && announcementOwner === auth.notificationPrincipalEpoch;
  const supportTarget = useMemo(
    () => ({ current: null as { node: View | null; owner: number } | null }),
    [],
  );
  const announcementTarget = useMemo(
    () => ({ current: null as { node: View | null; owner: number } | null }),
    [],
  );
  const communicationContext = useMemo(
    () => ({
      current: {
        owner: auth.notificationPrincipalEpoch,
        eligible: false,
        mounted: true,
        currentOwner: auth.currentMyHomePrincipalEpoch,
        androidShareEntryBusy: false,
        shareSetupFocusCovered: false,
        shareSetupFocusOrigin: null as 'map-settings' | 'my-home-settings' | 'legacy' | null,
        sharedEntryRevision: 0,
      },
    }),
    [],
  );
  const mapPresentationObserver = useMemo(() => {
    const owner = auth.notificationPrincipalEpoch;
    return (busy: boolean) => {
      const current = communicationContext.current;
      if (!current.mounted || !Number.isSafeInteger(owner) || current.owner !== owner || current.currentOwner?.() !== owner) return;
      setMapPresentation(previous => previous !== null && previous.owner === owner && previous.busy === busy ? previous : { owner, busy });
    };
  }, [auth.notificationPrincipalEpoch, communicationContext]);
  useEffect(() => {
    communicationContext.current.mounted = true;
    return () => {
      communicationContext.current.mounted = false;
    };
  }, [communicationContext]);
  const openSupport = (node: View | null) => {
    supportTarget.current = { node, owner: auth.notificationPrincipalEpoch };
    support.controller.open();
  };
  const openAnnouncements = (node: View | null) => {
    announcementTarget.current = { node, owner: auth.notificationPrincipalEpoch };
    setAnnouncementOwner(auth.notificationPrincipalEpoch);
  };
  const returnSupportFocus = useCallback(() => {
    deferNativeSettingsReturnFocus(() => {
      const target = supportTarget.current,
        current = communicationContext.current;
      if (
        support.controller.snapshot().open ||
        !current.mounted ||
        !current.eligible ||
        target?.owner !== current.owner ||
        current.currentOwner?.() !== current.owner
      )
        return null;
      return target.node;
    });
  }, [support.controller]);
  const closeAnnouncements = useCallback(() => {
    setAnnouncementOwner(null);
    setTimeout(() => {
      const target = announcementTarget.current,
        current = communicationContext.current;
      if (
        !current.mounted ||
        !current.eligible ||
        target?.owner !== current.owner ||
        current.currentOwner?.() !== current.owner
      )
        return;
      try {
        const node = findNodeHandle(target.node);
        if (node !== null) AccessibilityInfo.setAccessibilityFocus(node);
      } catch {
        /* Ignore a detached native focus target. */
      }
    }, 350);
  }, []);
  useEffect(() => {
    if (route !== 'map') setSettingsMenuOpen(false);
  }, [route]);
  const [myHomeSubpageOpen, setMyHomeSubpageOpen] = useState(false);
  // Playground pages cover the whole app like other native subpages: the bottom bar is removed.
  const [playgroundCovering, setPlaygroundCovering] = useState(false);
  const [communityCovering, setCommunityCovering] = useState(false);
  const [extractionLoadingOpen, setExtractionLoadingOpen] = useState(false);
  const [settingsSection, setSettingsSection] = useState<'location' | undefined>();
  const [mapSearchDetail, setMapSearchDetail] = useState<string | null>(null);
  const [mapHomeRevision, setMapHomeRevision] = useState(0);
  const [mapMutationGeneration, setMapMutationGeneration] = useState(0);
  const openSettings = useCallback(() => {
    mapHomeEntryOwner.invalidate();
    settingsReturnEntryRef.current = settingsEntryRef;
    setSettingsSection(undefined);
    setSettingsOpen(true);
  }, [mapHomeEntryOwner]);
  const [settingsEntryRef] = useState(() => ({ current: null as View | null }));
  const [educationReplay, setEducationReplay] = useState<
    ReturnType<typeof createNotificationEducationReplaySession> | null
  >(null);
  const [educationReplayRef] = useState(() => ({ current: null as View | null }));
  const [shareSetupReplay, setShareSetupReplay] = useState<
    (ReturnType<typeof createNotificationEducationReplaySession> & {
      readonly entry: 'settings' | 'legacy';
      readonly sharedEntryRevision: number;
    }) | null
  >(null);
  const [shareSetupGuideEntryRef] = useState(() => ({ current: null as View | null }));
  const [legacyShareSetupGuideEntryRef] = useState(() => ({ current: null as View | null }));
  const openShareSetupGuide = (entry: 'settings' | 'legacy') => {
    if (!shareSetupSupported || androidShareEntryBusy || !auth.savedPlaceRuntimeActive ||
        auth.currentMyHomePrincipalEpoch() !== auth.notificationPrincipalEpoch) return;
    setShareSetupReplay({
      ...createNotificationEducationReplaySession(auth.notificationPrincipalEpoch),
      entry,
      sharedEntryRevision,
    });
  };
  const [mapSettingsEntryRef] = useState(() => ({ current: null as View | null }));

  const [settingsReturnEntryRef] = useState(() => ({ current: settingsEntryRef }));
  useEffect(() => {
    void locationUsage.initialize();
  }, [locationUsage]);
  useEffect(
    () =>
      locationUsage.subscribe(() => {
        const snapshot = locationUsage.getSnapshot();
        if (snapshot.phase !== 'loading' && (snapshot.phase !== 'ready' || !snapshot.enabled))
          mapHomeEntryOwner.invalidate();
      }),
    [locationUsage, mapHomeEntryOwner],
  );
  const [settingsReturnContext] = useState(() => ({
    current: {
      mounted: false,
      route,
      primaryContentVisible,
      notificationsOpen,
      settingsOpen,
      settingsMenuOpen,
      principal: auth.principalBindingEpoch,
    },
  }));
  settingsReturnContext.current = {
    ...settingsReturnContext.current,
    route,
    primaryContentVisible,
    notificationsOpen,
    settingsOpen,
    settingsMenuOpen,
    principal: auth.principalBindingEpoch,
  };
  useEffect(() => {
    settingsReturnContext.current.mounted = true;
    return () => {
      settingsReturnContext.current.mounted = false;
    };
  }, [settingsReturnContext]);
  const closeSettings = useCallback(() => {
    const principal = settingsReturnContext.current.principal;
    const originRoute = settingsReturnContext.current.route;
    settingsReturnContext.current.settingsOpen = false;

    setSettingsOpen(false);
    deferNativeSettingsReturnFocus(() => {
      const current = settingsReturnContext.current;
      if (
        !current.mounted ||
        current.route !== originRoute ||
        !current.primaryContentVisible ||
        current.notificationsOpen ||
        current.settingsOpen ||
        current.principal !== principal
      )
        return null;
      return settingsReturnEntryRef.current.current;
    });
  }, [settingsReturnContext, settingsEntryRef]);
  const closeSettingsMenu = useCallback(() => {
    const principal = settingsReturnContext.current.principal;
    const originRoute = settingsReturnContext.current.route;
    settingsReturnContext.current.settingsMenuOpen = false;
    setSettingsMenuOpen(false);
    deferNativeSettingsReturnFocus(() => {
      const current = settingsReturnContext.current;
      if (
        !current.mounted ||
        current.route !== originRoute ||
        !current.primaryContentVisible ||
        current.notificationsOpen ||
        current.settingsOpen ||
        current.settingsMenuOpen ||
        current.principal !== principal
      )
        return null;
      return mapSettingsEntryRef.current;
    });
  }, [mapSettingsEntryRef, settingsReturnContext]);
  const [homeActivityControllerRef] = useState(() => ({
    current: null as NativeMyHomeController | null,
  }));
  const [homeVisitDetail, setHomeVisitDetail] = useState<{ cardId: string; epoch: number } | null>(
    null,
  );
  const [directionsMounted] = useState(() => ({ current: false }));
  const [directionsContext] = useState(() => ({
    current: {
      auth,
      route,
      primaryContentVisible,
      notificationsOpen,
      settingsOpen: settingsOpen || settingsMenuOpen,
      archiveCardDetailIntent,
      homeVisitDetail,
      mapEntryEpoch,
    },
  }));
  directionsContext.current = {
    auth,
    route,
    primaryContentVisible,
    notificationsOpen,
    settingsOpen: settingsOpen || settingsMenuOpen,
    archiveCardDetailIntent,
    homeVisitDetail,
    mapEntryEpoch,
  };
  const [admittedSources] = useState(() => new WeakSet<object>());
  const [directions] = useState(() =>
    createNativeSavedPlaceDirectionsNavigation(() => {
      const current = directionsContext.current;
      const usable =
        current.auth.state.phase === 'authenticated' && current.auth.savedPlaceRuntimeActive;
      return {
        principalEpoch: usable ? current.auth.currentSavedPlacePrincipalEpoch() : null,
        foreground: current.auth.savedPlaceRuntimeActive,
        rootActive:
          directionsMounted.current &&
          usable &&
          current.primaryContentVisible &&
          !current.notificationsOpen &&
          !current.settingsOpen,
        route: current.route,
      };
    }),
  );
  const [directionsIntent, setDirectionsIntent] = useState(directions.snapshot);
  useEffect(() => {
    const sync = () => setDirectionsIntent(directions.snapshot());
    const unsubscribe = directions.subscribe(sync);
    sync();
    return unsubscribe;
  }, [directions]);
  useEffect(() => {
    directions.contextChanged();
  }, [
    directions,
    route,
    primaryContentVisible,
    notificationsOpen,
    settingsOpen,
    settingsMenuOpen,
    auth.state.phase,
    auth.savedPlaceRuntimeActive,
    auth.savedPlacePrincipalEpoch,
  ]);
  useEffect(() => {
    directionsMounted.current = true;
    return () => {
      directionsMounted.current = false;
      directions.clear();
    };
  }, [directions]);
  const acceptStandaloneDirections = (
    source: object,
    cardId: string,
    expectedEpoch: number,
    kind: 'archive' | 'me',
  ) => {
    const current = directionsContext.current;
    if (
      !directionsMounted.current ||
      admittedSources.has(source) ||
      current.route !== kind ||
      (kind === 'archive'
        ? current.archiveCardDetailIntent !== source
        : current.homeVisitDetail !== source)
    )
      return;
    admittedSources.add(source);
    if (directions.admit(cardId, expectedEpoch) === null) {
      admittedSources.delete(source);
      return;
    }
    setHomeVisitDetail(null);
    onNavigateDirectionsMap();
  };
  const mapDirectionsPrincipalEpoch = auth.savedPlacePrincipalEpoch;
  const extractionProducerEnabled = process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED === '1';
  const extractionEnabled = extractionProducerEnabled || auth.placeProfile === 'NAVER_V1';
  const extractionPushEnabled = process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED === '1';
  const shareSetupSupported = androidProductShareEnabled ||
    (Platform.OS === 'ios' && extractionEnabled && extractionPushEnabled);
  // Private extraction calls reject while the auth runtime is refreshing. Let
  // each hook pause and rerun when the authenticated phase is restored.
  const extractionAuthenticated = auth.state.phase === 'authenticated';
  const clearLocalShareGrant =
    auth.state.phase === 'anonymous' ||
    auth.state.phase === 'logging-out' ||
    auth.state.phase === 'withdrawing' ||
    auth.state.phase === 'deletion-pending';
  const { notificationRegistration, shareRegistration } = extractionRegistration;
  const extractionPort = useMemo<ExtractionQueuePort>(
    () => ({
      markExtractionNotificationRead: auth.markExtractionNotificationRead,
      requestExtractionJob: auth.requestExtractionJob,
      requestExtractionJobProgress: auth.requestExtractionJobProgress,
      requestExtractionJobs: auth.requestExtractionJobs,
      requestExtractionNotifications: auth.requestExtractionNotifications,
      requestExtractionNotificationSummary: auth.requestExtractionNotificationSummary,
      requestExtractionResult: auth.requestExtractionResult,
      retryExtractionJob: auth.retryExtractionJob,
      dismissExtractionJob: auth.dismissExtractionJob,
    }),
    [
      auth.dismissExtractionJob,
      auth.markExtractionNotificationRead,
      auth.requestExtractionJob,
      auth.requestExtractionJobProgress,
      auth.requestExtractionJobs,
      auth.requestExtractionNotifications,
      auth.requestExtractionNotificationSummary,
      auth.requestExtractionResult,
      auth.retryExtractionJob,
    ],
  );
  const [refreshAutomaticSaved] = useState(() => ({ current: () => undefined as void }));
  const extractionQueue = useExtractionQueue({
    active: extractionEnabled && (primaryContentVisible || extractionLoadingOpen),
    authenticated: extractionAuthenticated,
    deviceRegistrationId: notificationRegistration.deviceRegistrationId,
    principalEpoch: auth.principalBindingEpoch,
    port: extractionPort,
    onAutomaticSaved: () => refreshAutomaticSaved.current(),
    onForeground: () => refreshAutomaticSaved.current(),
    onResultReady: (selection, onDisplayed) => {
      onOpenExtractionSelection(selection, onDisplayed);
      setPushResolution((current) => (current?.phase === 'job' ? null : current));
    },
    retryScopeEpoch:
      auth.placeProfile === 'NAVER_V1'
        ? (auth.placeInteractionEpoch ?? auth.notificationPrincipalEpoch)
        : auth.notificationPrincipalEpoch,
    projectionKey:
      auth.placeProfile === 'NAVER_V1'
        ? `${auth.placeProfile}:${NEUTRAL_PLACE_CONTRACT}:${auth.savedPlacePrincipalEpoch}:${auth.placeDataEpoch ?? 'unknown'}`
        : undefined,
    selectionScopeKey: `${route}:${sharedEntryRevision}`,
    selectionScreenActive: notificationsOpen || extractionLoadingOpen,
    onSelectionActiveChange: setExtractionLoadingOpen,
  });
  const supportModalVisible =
    support.open &&
    primaryContentVisible &&
    !authPresentation &&
    !notificationsOpen &&
    !settingsOpen &&
    !extractionQueue.loadingState;
  const legacyShareSetup = shareSetupReplay?.entry === 'legacy';
  const shareSetupEntryRef = legacyShareSetup ? legacyShareSetupGuideEntryRef : shareSetupGuideEntryRef;
  const shareSetupAvailable = update.snapshot.prompt === 'allowed' && shareSetupSupported && primaryContentVisible &&
    !androidShareEntryBusy &&
    (!androidProductShareEnabled || shareSetupReplay?.sharedEntryRevision === sharedEntryRevision) &&
    (legacyShareSetup
      ? route === 'me' && legacyShareSetupGuideEntryRef.current !== null
      : settingsMenuOpen || (route === 'me' && myHomeSubpageOpen)) &&
    !authPresentation && !notificationsOpen && !settingsOpen && !announcementsOpen &&
    !supportModalVisible && !extractionQueue.loadingState &&
    extractionQueue.resultState.kind === 'closed';
  const shareSetupGuidePresented = shareSetupReplay !== null &&
    shareSetupReplay.owner === auth.notificationPrincipalEpoch && shareSetupAvailable;
  useEffect(() => {
    if (shareSetupReplay && (!shareSetupAvailable || shareSetupReplay.owner !== auth.notificationPrincipalEpoch))
      setShareSetupReplay(null);
  }, [shareSetupReplay, shareSetupAvailable, auth.notificationPrincipalEpoch]);
  communicationContext.current = {
    owner: auth.notificationPrincipalEpoch,
    mounted: communicationContext.current.mounted,
    currentOwner: auth.currentMyHomePrincipalEpoch,
    androidShareEntryBusy,
    shareSetupFocusCovered: shareSetupGuidePresented || announcementsOpen || automaticAnnouncementOpen,
    shareSetupFocusOrigin: settingsMenuOpen
      ? 'map-settings'
      : route === 'me'
        ? myHomeSubpageOpen ? 'my-home-settings' : 'legacy'
        : null,
    sharedEntryRevision,
    eligible:
      auth.savedPlaceRuntimeActive &&
      primaryContentVisible &&
      !authPresentation &&
      !notificationsOpen &&
      !settingsOpen &&
      !supportModalVisible &&
      !extractionQueue.loadingState,
  };
  useEffect(() => {
    onHomeSubpageChange(
      settingsOpen ||
        settingsMenuOpen ||
        myHomeSubpageOpen ||
        playgroundCovering ||
        communityCovering ||
        announcementsOpen ||
        supportModalVisible,
    );
    return () => onHomeSubpageChange(false);
  }, [
    settingsOpen,
    settingsMenuOpen,
    myHomeSubpageOpen,
    playgroundCovering,
    communityCovering,
    announcementsOpen,
    supportModalVisible,
    onHomeSubpageChange,
  ]);
  useEffect(() => {
    onSettingsPresentationChange(
      settingsOpen || settingsMenuOpen || announcementsOpen || supportModalVisible,
    );
    return () => onSettingsPresentationChange(false);
  }, [
    settingsOpen,
    settingsMenuOpen,
    announcementsOpen,
    supportModalVisible,
    onSettingsPresentationChange,
  ]);
  const [consumedCreatedJob] = useState<{ current: object | null }>(() => ({ current: null }));
  useEffect(() => {
    if (!createdExtractionJob || consumedCreatedJob.current === createdExtractionJob) return;
    if (
      createdExtractionJob.owner !== auth.notificationPrincipalEpoch ||
      auth.placeProfile !== 'NAVER_V1'
    ) {
      consumedCreatedJob.current = createdExtractionJob;
      onCreatedExtractionConsumed?.();
      return;
    }
    if (!extractionAuthenticated || !primaryContentVisible || !auth.savedPlaceRuntimeActive) return;
    const epoch = auth.currentPlaceDataEpoch?.() ?? auth.placeDataEpoch;
    if (epoch !== createdExtractionJob.epoch) {
      onCreatedExtractionConsumed?.();
      return;
    }
    consumedCreatedJob.current = createdExtractionJob;
    extractionQueue.openResolvedJob(createdExtractionJob.jobId);
    onCreatedExtractionConsumed?.();
  }, [
    createdExtractionJob,
    auth,
    extractionAuthenticated,
    primaryContentVisible,
    extractionQueue,
    onCreatedExtractionConsumed,
  ]);
  const [pushResolution, setPushResolution] = useState<{
    owner: number;
    binding: number;
    route: PrimaryRoute;
    phase: 'resolving' | 'job';
    initialResult?: typeof extractionQueue.resultState;
  } | null>(null);
  // A resolver survives unrelated result/inbox changes. Once handed to the queue,
  // a new result snapshot means loading has taken priority or closeResult cancelled it.
  useEffect(() => {
    if (
      pushResolution &&
      (pushResolution.owner !== auth.notificationPrincipalEpoch ||
        pushResolution.binding !== auth.principalBindingEpoch ||
        !primaryContentVisible ||
        !extractionAuthenticated ||
        !auth.savedPlaceRuntimeActive ||
        !extractionEnabled ||
        !extractionPushEnabled ||
        (pushResolution.phase === 'job' &&
          (pushResolution.route !== route ||
            pushResolution.initialResult !== extractionQueue.resultState)))
    )
      setPushResolution(null);
  }, [
    pushResolution,
    auth.notificationPrincipalEpoch,
    auth.principalBindingEpoch,
    route,
    primaryContentVisible,
    extractionAuthenticated,
    auth.savedPlaceRuntimeActive,
    extractionEnabled,
    extractionPushEnabled,
    extractionQueue.resultState,
  ]);
  const extractionUnreadCount = extractionQueue.notificationSummary?.unreadCount ?? 0;
  const {
    confirmSavedPlaceSession,
    createSavedPlaceLibraryIdempotencyKey,
    currentSavedPlacePrincipalEpoch,
    login,
    prepareSavedPlacePolicyConsent,
    refreshSavedPlaceSession,
    reloadSavedPlaceSession,
    requestSavedPlaceLibrary,
    requestSavedPlaceLibraryFavorite,
    requestSavedPlaceLibraryKeywords,
    requestSavedPlaceLibraryRemoval,
    savedPlaceLibraryAuthMode,
    savedPlacePrincipalEpoch,
  } = auth;
  const requestArchiveAuthHandoff = useCallback(
    async (action: 'login' | 'show-policy-consent', expectedPrincipalEpoch: number) => {
      if (currentSavedPlacePrincipalEpoch() !== expectedPrincipalEpoch) return;
      if (action === 'login') {
        onArchiveAuthRequested();
        await login('archive');
        return;
      }
      if (auth.state.phase === 'signup-policy-required') {
        onArchiveAuthRequested();
        return;
      }
      const ready = await prepareSavedPlacePolicyConsent(expectedPrincipalEpoch, 'archive');
      if (ready) onArchiveAuthRequested();
    },
    [
      auth.state.phase,
      currentSavedPlacePrincipalEpoch,
      login,
      onArchiveAuthRequested,
      prepareSavedPlacePolicyConsent,
      savedPlacePrincipalEpoch,
    ],
  );
  const archiveRuntime = useMemo<NativeArchiveListRuntimePort>(
    () => ({
      list: requestSavedPlaceLibrary,
      keywords: requestSavedPlaceLibraryKeywords,
      favorite: requestSavedPlaceLibraryFavorite,
      remove: async (...args) => {
        const owner = auth.currentMyHomePrincipalEpoch();
        const result = await requestSavedPlaceLibraryRemoval(...args);
        const home = homeActivityControllerRef.current;
        if (
          result.kind === 'success' &&
          owner === auth.currentMyHomePrincipalEpoch() &&
          home?.epoch === owner
        )
          void home.refreshActivity(true);
        return result;
      },
      recoverAuth: async (projection, expectedPrincipalEpoch) =>
        (await (projection.operation === 'refresh'
          ? refreshSavedPlaceSession(expectedPrincipalEpoch)
          : reloadSavedPlaceSession(expectedPrincipalEpoch))) === 'completed',
      confirmSession: async (expectedPrincipalEpoch) =>
        (await confirmSavedPlaceSession(expectedPrincipalEpoch)) === 'completed',
      requestAuthHandoff: requestArchiveAuthHandoff,
      currentNaverVisibility: auth.currentNaverVisibility,
      now: Date.now,
      createIdempotencyKey: createSavedPlaceLibraryIdempotencyKey,
    }),
    [
      createSavedPlaceLibraryIdempotencyKey,
      confirmSavedPlaceSession,
      refreshSavedPlaceSession,
      reloadSavedPlaceSession,
      requestArchiveAuthHandoff,
      requestSavedPlaceLibrary,
      requestSavedPlaceLibraryFavorite,
      requestSavedPlaceLibraryKeywords,
      requestSavedPlaceLibraryRemoval,
      auth.currentMyHomePrincipalEpoch,
      auth.currentNaverVisibility,
    ],
  );
  const archiveController = useMemo(
    () => new NativeArchiveListController(savedPlacePrincipalEpoch, archiveRuntime),
    [savedPlacePrincipalEpoch, auth.placeProjectionContext],
  );
  // The owner-scoped controller outlives individual primary tabs.
  useEffect(() => () => archiveController.dispose(), [archiveController]);
  const libraryItems = useSyncExternalStore(
    archiveController.subscribe,
    () => archiveController.snapshot().items,
    () => archiveController.snapshot().items,
  );
  const librarySourcePreview = (cardId: unknown) => {
    if (
      typeof cardId !== 'string' ||
      !auth.savedPlaceRuntimeActive ||
      archiveController.principalEpoch !== auth.currentSavedPlacePrincipalEpoch()
    )
      return undefined;
    const item = libraryItems.find((item) => item.cardId === cardId);
    return item?.thumbnail
      ? { cardId, principalEpoch: archiveController.principalEpoch, url: item.thumbnail.url }
      : undefined;
  };
  const [appliedInvalidationRef] = useState<{ current: number }>(() => ({
    current: archiveInvalidationGeneration,
  }));
  useEffect(() => {
    if (appliedInvalidationRef.current === archiveInvalidationGeneration) return;
    appliedInvalidationRef.current = archiveInvalidationGeneration;
    archiveController.invalidate();
    setMapMutationGeneration((generation) => generation + 1);
    void homeActivityControllerRef.current?.refreshActivity(true);
    void homeActivityControllerRef.current?.refresh(false);
  }, [appliedInvalidationRef, archiveController, archiveInvalidationGeneration]);
  refreshAutomaticSaved.current = () => {
    archiveController.invalidate();
    setMapMutationGeneration(value => value + 1);
    void homeActivityControllerRef.current?.refreshActivity(true);
    void homeActivityControllerRef.current?.refresh(false);
  };
  const [archiveDetailEpochRef] = useState<{ current: number | null }>(() => ({ current: null }));
  const [archiveDetailMountedRef] = useState<{ current: boolean }>(() => ({ current: false }));
  const handleArchiveOpenCardDetail = useCallback(
    (intent: SavedPlaceLibraryNavigationIntent) => {
      // Capture the list owner at the activation boundary. A principal transition may publish
      // before React renders the opaque detail intent, so render-time capture could otherwise
      // bless the successor principal as the owner of the old card activation.
      archiveDetailEpochRef.current = savedPlacePrincipalEpoch;
      archiveDetailMountedRef.current = false;
      onArchiveOpenCardDetail(intent);
    },
    [onArchiveOpenCardDetail, savedPlacePrincipalEpoch],
  );
  const handleArchiveDetailAuthRequested = useCallback(() => {
    // A one-way login/policy handoff must reveal the live Auth projection, not the retained
    // same-principal Archive snapshot used by Back.
    archiveDetailEpochRef.current = null;
    onArchiveDetailAuthRequested();
  }, [onArchiveDetailAuthRequested]);
  const canRetainArchiveAfterDetail =
    auth.state.phase === 'refreshing' || auth.state.phase === 'retryable-error';
  const shouldClearArchiveDetailEpoch =
    archiveCardDetailIntent === null &&
    (route !== 'archive' ||
      archiveDetailEpochRef.current !== savedPlacePrincipalEpoch ||
      !canRetainArchiveAfterDetail);
  const retainedArchiveDetailEpoch = shouldClearArchiveDetailEpoch
    ? null
    : archiveDetailEpochRef.current;
  useEffect(() => {
    if (shouldClearArchiveDetailEpoch) archiveDetailEpochRef.current = null;
  }, [archiveDetailEpochRef, shouldClearArchiveDetailEpoch]);
  const archiveDetailOwnerIsCurrent = retainedArchiveDetailEpoch === savedPlacePrincipalEpoch;
  const initialDetailOwnerMismatch =
    archiveCardDetailIntent !== null &&
    !archiveDetailMountedRef.current &&
    !archiveDetailOwnerIsCurrent;
  const showArchiveDetail =
    archiveCardDetailIntent !== null &&
    retainedArchiveDetailEpoch !== null &&
    !initialDetailOwnerMismatch;
  const archiveAuthMode = archiveDetailOwnerIsCurrent
    ? 'authenticated'
    : archiveCardDetailIntent !== null && savedPlaceLibraryAuthMode === 'authenticated'
      ? 'loading'
      : savedPlaceLibraryAuthMode;
  archiveController.updatePort(archiveRuntime);
  const visitSession = useMemo(
    () =>
      myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED)
        ? new NativeVisitRecordSession(auth.notificationPrincipalEpoch, {
            onVisitRecorded: productEvents.visitRecorded,
            request: auth.requestSavedPlaceVisitRecord,
            newKey: auth.createSavedPlaceLibraryIdempotencyKey,
            currentEpoch: auth.currentMyHomePrincipalEpoch,
          })
        : null,
    [auth.notificationPrincipalEpoch],
  );
  visitSession?.updatePort({
    onVisitRecorded: productEvents.visitRecorded,
    request: auth.requestSavedPlaceVisitRecord,
    newKey: auth.createSavedPlaceLibraryIdempotencyKey,
    currentEpoch: auth.currentMyHomePrincipalEpoch,
  });
  useEffect(() => () => visitSession?.dispose(), [visitSession]);
  useEffect(() => {
    if (!auth.savedPlaceRuntimeActive || auth.state.phase !== 'authenticated')
      visitSession?.pause();
  }, [auth.savedPlaceRuntimeActive, auth.state.phase, visitSession]);
  const homeRuntime: MyHomePort = {
    request: auth.requestMyHome,
    newId: auth.createSavedPlaceLibraryIdempotencyKey,
    currentEpoch: auth.currentMyHomePrincipalEpoch,
    readRecentVisits: async (signal) => {
      const result = await auth.requestSavedPlaceRecentVisits(signal);
      return result.kind === 'success'
        ? result
        : {
            kind:
              result.kind === 'problem' && result.problem.status === 503 ? 'unavailable' : 'error',
            ...(result.kind === 'problem' &&
            ['PLACE_CAPABILITY_UNAVAILABLE', 'PLACE_DATA_EPOCH_EXPIRED'].includes(
              result.problem.code,
            )
              ? { clearPlaces: true as const }
              : {}),
          };
    },
    readCounts: async (signal) => {
      const result = await auth.requestSavedPlaceLibrary(
        { limit: 1, includeUserConfirmed: true },
        false,
        signal,
      );
      return result.kind === 'success'
        ? { saved: result.value.library.activeTotal, visited: result.value.counts.visited }
        : null;
    },
  };
  const homeController = useMemo(
    () =>
      myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED)
        ? new NativeMyHomeController(auth.notificationPrincipalEpoch, homeRuntime)
        : null,
    [auth.notificationPrincipalEpoch],
  );
  homeController?.updatePort(homeRuntime);
  const [homeControllerRef] = useState(() => ({ current: homeController }));
  homeControllerRef.current = homeController;
  // 마을의 공지사항·꾸미기상점 건물 시트. CTA는 기존 공지사항 페이지와 마이룸 상점을 연다.
  const [villageLink, setVillageLink] = useState<{ owner: number; link: VillageLink } | null>(null);
  const villageLinkSheet =
    route === 'community' && villageLink?.owner === auth.notificationPrincipalEpoch ? villageLink.link : null;
  const pressVillageLink = (index: number) => {
    const link = villageLinkForBuilding(index);
    if (link === null || villageLinkSheet !== null) return false;
    if (link === 'announcements' && !nativeAnnouncementsEnabled()) return false;
    if (
      link === 'shop' &&
      (homeController === null || !auth.savedPlaceRuntimeActive || auth.state.phase !== 'authenticated')
    )
      return false;
    setVillageLink({ owner: auth.notificationPrincipalEpoch, link });
    return true;
  };
  const openVillageLink = (link: VillageLink) => {
    setVillageLink(null);
    if (link === 'announcements') {
      openAnnouncements(null);
      return;
    }
    onSelectPrimaryRoute?.('me');
    homeController?.open('shop');
  };
  useEffect(() => {
    if (route !== 'community') setVillageLink(null);
  }, [route]);
  // Playground: one owner-epoch session; an owner change or logout clears its private state.
  const playgroundSession = useMemo(() => {
    const port: PlaygroundPort = {
      request: (request, signal) => auth.requestMyHome(request, signal),
      newId: auth.createSavedPlaceLibraryIdempotencyKey,
      currentEpoch: auth.currentMyHomePrincipalEpoch,
    };
    return new PlaygroundSession(port, auth.notificationPrincipalEpoch, {
      myHomeEnabled: myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED),
      onEconomyChanged: () => void homeControllerRef.current?.refresh(),
    });
  }, [auth.notificationPrincipalEpoch]);
  const [previousPlaygroundSession] = useState(() => ({ current: playgroundSession }));
  useEffect(() => {
    const previous = previousPlaygroundSession.current;
    previousPlaygroundSession.current = playgroundSession;
    if (previous !== playgroundSession) void previous.reset();
  }, [playgroundSession]);
  // R9: resubmit a stored Acorn Ten slot at launch (this owner's session), when auth becomes ready again
  // (a warm refresh answers auth-required and keeps the slot) and on foreground return.
  const playgroundAuthReady = auth.state.phase === 'authenticated';
  useEffect(() => {
    if (!playgroundAuthReady || !myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED)) return;
    void playgroundSession.resumeStoredPlay();
    const foreground = AppState?.addEventListener?.('change', (state) => {
      if (state === 'active') void playgroundSession.resumeStoredPlay();
    });
    return () => foreground?.remove();
  }, [playgroundSession, playgroundAuthReady]);
  const playgroundSnapshot = usePlaygroundSnapshot(playgroundSession);
  const playgroundOpen = playgroundSnapshot.pages.length > 0;
  useEffect(() => setPlaygroundCovering(playgroundOpen), [playgroundOpen]);
  // Neighborhood board: one owner-epoch session; logout or an owner change discards drafts and late replies.
  const communityEnabled = communityBoardEnabled(
    process.env.EXPO_PUBLIC_PINPOP_COMMUNITY_ENABLED,
    myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED),
  );
  const [archiveControllerRef] = useState(() => ({ current: archiveController }));
  archiveControllerRef.current = archiveController;
  const communitySession = useMemo(() => {
    const owner = auth.notificationPrincipalEpoch;
    const port: CommunityPort = {
      request: (request, signal) => auth.requestCommunity(request, signal, owner),
      newId: auth.createSavedPlaceLibraryIdempotencyKey,
      currentEpoch: auth.currentMyHomePrincipalEpoch,
    };
    return new CommunitySession(port, owner, {
      enabled: communityEnabled,
      onPlaceSaved: () => {
        archiveControllerRef.current.invalidate();
        void homeControllerRef.current?.refresh();
      },
    });
  }, [auth.notificationPrincipalEpoch, communityEnabled]);
  const [previousCommunitySession] = useState(() => ({ current: communitySession }));
  useEffect(() => {
    const previous = previousCommunitySession.current;
    previousCommunitySession.current = communitySession;
    if (previous !== communitySession) previous.reset();
  }, [communitySession]);
  const communitySnapshot = useCommunitySnapshot(communitySession);
  // The board home stays in the community tab with the tab bar (Figma A–C); detail and composer pages cover it.
  const communityBoardHome = communityHomeOpen(communitySnapshot);
  const communityOpen = communitySnapshot.pages.some(page => page !== 'home');
  useEffect(() => setCommunityCovering(communityOpen), [communityOpen]);
  // Tapping 마을 again while the board home is open goes back to the village scene.
  const [handledPrimaryReselect] = useState(() => ({ current: primaryReselect }));
  useEffect(() => {
    if (handledPrimaryReselect.current === primaryReselect) return;
    handledPrimaryReselect.current = primaryReselect;
    if (primaryReselect?.route === 'community' && route === 'community' && communityBoardHome) communitySession.leave();
  }, [primaryReselect, route, communityBoardHome, communitySession, handledPrimaryReselect]);
  const villageSheetOpen = route === 'community' &&
    (communitySnapshot.sheet || playgroundSnapshot.sheet !== null || villageLinkSheet !== null);
  const onRetentionTap = useRetentionNotificationTaps(retentionTaps, {
    enabled: Platform.OS === 'ios' && process.env.EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED === '1',
    session: auth.state.phase === 'authenticated' ? 'owned'
      : ['bootstrapping', 'refreshing', 'confirming-session'].includes(auth.state.phase) ? 'restoring' : 'none',
    ready: primaryContentVisible && auth.state.phase === 'authenticated' && auth.savedPlaceRuntimeActive &&
      !update.controller?.blocked() && !automaticAnnouncementOpen && !shareSetupGuidePresented &&
      !importView.open && !playgroundOpen && !communityOpen && !villageSheetOpen &&
      communitySnapshot.share === null,
    owner: auth.notificationPrincipalEpoch,
    binding: `${auth.principalBindingEpoch}:${auth.savedPlacePrincipalEpoch}`,
    resolve: (owner, locator, signal) => auth.resolveRetentionNotification?.(owner, locator, signal) ?? Promise.resolve(null),
    onDestination: (destination, isCurrent) => {
      const owner = updateRouteOwner.current();
      updateRoutes.route('notification', () => isCurrent() && updateRouteOwner.current() === owner, () => {
        setSettingsOpen(false);
        setSettingsMenuOpen(false);
        announcementTarget.current = null;
        setAnnouncementOwner(null);
        if (support.controller.snapshot().open) {
          supportTarget.current = null;
          support.controller.close();
        }
        extractionQueue.closeResult();
        setMapSearchDetail(null);
        if (destination.destination === 'APP_HOME') {
          directions.clear();
          mapSearchSession?.clear();
          // The map owns a nested pin detail even when the already-selected tab stays the same.
          if (route === 'map') setMapHomeRevision(revision => revision + 1);
          onNavigateDirectionsMap();
          return;
        }
        onSelectPrimaryRoute?.('archive');
        if (destination.destination === 'CARD_DETAIL') {
          handleArchiveOpenCardDetail({ type: 'open-card-detail', cardId: destination.cardId });
        }
      });
    },
  });
  useExtractionNotificationResponses({
    enabled: auth.placeProfile === 'NAVER_V1' || (extractionEnabled && extractionPushEnabled),
    authenticated: extractionAuthenticated,
    ready:
      !update.controller?.blocked() && primaryContentVisible && auth.state.phase === 'authenticated' && auth.savedPlaceRuntimeActive,
    principalEpoch: auth.notificationPrincipalEpoch,
    bindingEpoch: auth.principalBindingEpoch,
    resolve: auth.resolveExtractionNotification,
    readJob: auth.requestExtractionJob,
    onAppEntry: extractionQueue.refresh,
    onResolved: (jobId) => {
      const owner = updateRouteOwner.current();
      updateRoutes.route('notification', () => updateRouteOwner.current() === owner, () => {
      // Keep push priority until selected loading, a verified result or the inbox owns presentation.
      const pending = {
        owner: auth.notificationPrincipalEpoch,
        binding: auth.principalBindingEpoch,
        route,
        phase: 'job' as const,
        initialResult: extractionQueue.resultState,
      };
      setPushResolution(pending);
      extractionQueue.openResolvedJob(jobId, () => {
        onOpenNotifications();
        setPushResolution((current) => (current === pending ? null : current));
      });
      });
    },
    onUnavailable: () => {
      const owner = updateRouteOwner.current();
      updateRoutes.route('notification', () => updateRouteOwner.current() === owner, () => {
        onOpenNotifications(); setPushResolution(null);
      });
    },
    onArrival: extractionQueue.refresh,
    onRetentionTap,
  });
  /** R22: SHARE on every saved-place detail mount opens S1 only while the board flag is on. */
  const shareToCommunity = communityEnabled ? (card: ShareCard) => communitySession.requestShare(card) : undefined;
  useEffect(() => {
    if (auth.placeProfile === 'NAVER_V1') homeController?.clearPlaceProjection();
  }, [homeController, auth.placeProfile, auth.placeInteractionEpoch]);
  const homeSnapshot = useSyncExternalStore(
    homeController?.subscribe ?? (() => () => undefined),
    homeController?.snapshot ?? (() => null),
    homeController?.snapshot ?? (() => null),
  );
  const preparedHomeMapAvatar = useNativeMyHomeMapAvatar(
    homeSnapshot?.home?.customization.selection ?? null,
    auth.notificationPrincipalEpoch,
    auth.state.phase === 'authenticated' &&
      auth.savedPlaceRuntimeActive &&
      route === 'map' &&
      primaryContentVisible,
  );
  const committedMapAvatar = myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED)
    ? preparedHomeMapAvatar
    : undefined;
  homeActivityControllerRef.current = homeController;
  useEffect(() => {
    if (route !== 'me' || homeVisitDetail?.epoch !== savedPlacePrincipalEpoch)
      setHomeVisitDetail(null);
  }, [route, savedPlacePrincipalEpoch, homeVisitDetail?.epoch]);
  const showHomeVisitDetail = route === 'me' && homeVisitDetail?.epoch === savedPlacePrincipalEpoch;

  useEffect(() => () => homeController?.dispose(), [homeController]);
  useEffect(() => {
    void homeController?.activate(
      auth.savedPlaceRuntimeActive && auth.state.phase === 'authenticated',
    );
  }, [auth.savedPlaceRuntimeActive, auth.state.phase, homeController]);
  const visitChanged = useCallback(() => {
    setMapMutationGeneration((x) => x + 1);
    archiveController.invalidate();
    void homeController?.refreshActivity(true);
    void homeController?.refresh(false);
  }, [archiveController, homeController]);
  const visitSample = useMemo(
    () =>
      nativeLocationVisitsEnabled()
        ? createNativeVisitSampleAdapter(locationUsage, auth.walkingRoutePermission)
        : null,
    [locationUsage, auth.walkingRoutePermission],
  );
  const placeInteractionOwner =
    auth.placeProfile === 'NAVER_V1'
      ? (auth.placeInteractionEpoch ?? auth.savedPlacePrincipalEpoch)
      : auth.notificationPrincipalEpoch;
  const locationVisitPort = {
    onVisitRecorded: productEvents.visitRecorded,
    currentEpoch:
      auth.placeProfile === 'NAVER_V1'
        ? (auth.currentPlaceInteractionEpoch ?? auth.currentSavedPlacePrincipalEpoch)
        : auth.currentMyHomePrincipalEpoch,
    newKey: auth.createSavedPlaceLibraryIdempotencyKey,
    read: auth.requestLocationVisitState,
    request: auth.requestLocationVisit,
    canRetainPermissionIntent: visitSample?.isPermissionPromptPending,
    acquire: visitSample ?? (async () => ({ kind: 'failure' as const, reason: 'unavailable' })),
    settings: (target: 'app' | 'os') => {
      if (target === 'app') {
        openSettings();
        setSettingsSection('location');
      } else return nativePermissionSettingsPort.openSettings();
    },
    changed: visitChanged,
  };
  const locationVisitSession = useMemo(
    () =>
      nativeLocationVisitsEnabled()
        ? new NativeLocationVisitSession(placeInteractionOwner, locationVisitPort)
        : null,
    [placeInteractionOwner],
  );
  locationVisitSession?.updatePort(locationVisitPort);
  useEffect(() => () => locationVisitSession?.dispose(), [locationVisitSession]);
  useEffect(() => {
    if (!auth.savedPlaceRuntimeActive || settingsOpen) locationVisitSession?.pause();
  }, [auth.savedPlaceRuntimeActive, settingsOpen, locationVisitSession]);
  useEffect(() => {
    if (
      auth.savedPlaceRuntimeActive &&
      auth.state.phase === 'authenticated' &&
      auth.savedPlaceForegroundResult?.outcome === 'SAME' &&
      route === 'map' &&
      !settingsOpen
    ) {
      const cardId = locationVisitSession?.takePermissionReconfirmation();
      if (cardId) setMapSearchDetail(cardId);
    }
  }, [
    auth.savedPlaceRuntimeActive,
    auth.state.phase,
    auth.savedPlaceForegroundResult,
    route,
    settingsOpen,
    locationVisitSession,
  ]);
  const activeVisitSession = locationVisitSession ?? visitSession;
  const searchPort = {
    onCardCreated: productEvents.mapCardCreated,
    epoch:
      auth.placeProfile === 'NAVER_V1'
        ? (auth.currentPlaceInteractionEpoch ?? auth.currentSavedPlacePrincipalEpoch)
        : auth.currentMyHomePrincipalEpoch,
    selectionProof: auth.requestMapPlaceSelectionProof,
    search: auth.requestMapPlaceSearch,
    save: auth.requestMapPlaceSave,
    key: auth.createSavedPlaceLibraryIdempotencyKey,
    changed: visitChanged,
    now: Date.now,
  };
  const mapSearchSession = useMemo(
    () =>
      nativeMapSearchEnabled()
        ? new NativeMapSearchSession(placeInteractionOwner, searchPort)
        : null,
    [placeInteractionOwner],
  );
  mapSearchSession?.update(searchPort);
  const [pendingReconfirmation, setPendingReconfirmation] = useState<string | null>(null);
  const failureRecoveryOwner=`${auth.notificationPrincipalEpoch}:${placeInteractionOwner}:${auth.placeProfile}:${auth.placeDataEpoch ?? 'none'}`;
  const [pendingFailureRecovery,setPendingFailureRecovery]=useState<Readonly<{owner:string;entry:number}>|null>(null);
  const failureRecoveryVisible=primaryContentVisible && extractionAuthenticated && extractionQueue.resultState.kind==='manual-search';
  const failureRecoveryTracking=failureRecoveryVisible || pendingFailureRecovery!==null;
  const [failureRecoveryForeground]=useState(()=>({current:failureRecoveryTracking && AppState?.currentState==='active'}));
  const failureMapSnapshot=useSyncExternalStore(
    failureRecoveryTracking ? mapSearchSession?.subscribe ?? (()=>()=>undefined) : ()=>()=>undefined,
    failureRecoveryTracking ? mapSearchSession?.snapshot ?? (()=>null) : ()=>null,
    ()=>null,
  );
  useEffect(()=>{
    if(!failureRecoveryTracking){failureRecoveryForeground.current=false;return;}
    failureRecoveryForeground.current=AppState?.currentState==='active';
    const subscription=AppState?.addEventListener?.('change',state=>{
      failureRecoveryForeground.current=state==='active';
      if(state!=='active')setPendingFailureRecovery(null);
    });
    return ()=>subscription?.remove();
  },[failureRecoveryTracking,failureRecoveryForeground]);
  const failureMapAvailable=failureRecoveryTracking && auth.savedPlaceRuntimeActive && mapSearchSession!==null &&
    !mapSearchSession.hasUnresolvedSave() && !['pending','unknown'].includes(failureMapSnapshot?.savePhase ?? 'idle');
  useEffect(()=>{
    if(pendingFailureRecovery===null)return;
    setPendingFailureRecovery(null);
    if(pendingFailureRecovery.owner!==failureRecoveryOwner || !auth.savedPlaceRuntimeActive ||
      !failureRecoveryForeground.current || AppState?.currentState!=='active' ||
      !primaryContentVisible || route!=='map' || !mapActive || pendingFailureRecovery.entry!==mapEntryEpoch ||
      !mapSearchSession || settingsOpen || settingsMenuOpen || authPresentation || notificationsOpen ||
      announcementsOpen || automaticAnnouncementOpen || supportModalVisible || mapSearchDetail)return;
    mapSearchSession.activate(true);
    mapSearchSession.beginDirectFind();
  },[pendingFailureRecovery,failureRecoveryOwner,auth.savedPlaceRuntimeActive,route,mapActive,mapEntryEpoch,
    mapSearchSession,primaryContentVisible,settingsOpen,settingsMenuOpen,authPresentation,notificationsOpen,
    announcementsOpen,automaticAnnouncementOpen,supportModalVisible,mapSearchDetail]);
  const reconfirmSharedPlace = (name: string) => {
    setPendingReconfirmation(name);
    setMapSearchDetail(null);
    onArchiveCloseCardDetail();
    onNavigateDirectionsMap();
  };
  useEffect(() => {
    if (route !== 'map' || !mapActive || !mapSearchSession || pendingReconfirmation === null)
      return;
    const name = pendingReconfirmation;
    setPendingReconfirmation(null);
    mapSearchSession.activate(true);
    mapSearchSession.input(name);
  }, [route, mapActive, mapSearchSession, pendingReconfirmation]);
  useEffect(() => () => mapSearchSession?.dispose(), [mapSearchSession]);
  useEffect(() => {
    setMapSearchDetail(null);
  }, [auth.notificationPrincipalEpoch]);
  const historyOwner = auth.notificationPrincipalEpoch;
  const historyProjection = auth.placeProjectionContext;
  const historyScope = (extractionAuthenticated || auth.state.phase === 'refreshing') &&
    typeof auth.requestExtractionHistory === 'function' && !useValidationMap
    ? `${historyOwner}:${historyProjection ?? auth.placeProfile}:${auth.placeDataEpoch ?? 'none'}`
    : null;
  const [historyPorts] = useState(() => ({ scope: historyScope, auth, open: onOpenExtractionSelection }));
  historyPorts.scope = historyScope;
  historyPorts.auth = auth;
  historyPorts.open = onOpenExtractionSelection;
  const history = useMemo(() => {
    const owns = () => historyScope !== null && historyPorts.scope === historyScope &&
      historyPorts.auth.currentMyHomePrincipalEpoch() === historyOwner &&
      historyPorts.auth.currentPlaceProjectionContext?.() === historyProjection;
    return new PostExtractionHistorySession({
      owns,
      request: (query, signal) => historyPorts.auth.requestExtractionHistory(query, signal, historyOwner),
      openResult: async (jobId, signal) => {
        if (!owns() || signal.aborted) return 'unavailable';
        const result = await historyPorts.auth.requestExtractionResult(jobId, signal);
        if (!owns() || signal.aborted || AppState.currentState !== 'active') return 'unavailable';
        if (result.kind === 'success' && result.value.jobId === jobId) {
          historyPorts.open(result.value, () => undefined, 'map-history');
          return 'opened';
        }
        return result.kind === 'problem' &&
          ['NOT_FOUND', 'RESULT_EXPIRED', 'RESULT_EMPTY', 'RESULT_FAILED', 'RESULT_NOT_READY'].includes(result.problem.code)
          ? 'missing' : 'unavailable';
      },
    });
  }, [historyOwner, historyPorts, historyProjection, historyScope]);
  const historySnapshot = useSyncExternalStore(history.subscribe, history.snapshot, history.snapshot);
  useEffect(() => history.dispose, [history]);
  const historyDetail = historyScope === null ? null : historySnapshot.detail;
  const historyCardId = historyDetail === null ? null : historySnapshot.cardId;
  const presentedMapCard = mapSearchDetail ?? historyCardId;
  const mapSubpageOpen = mapSearchDetail !== null || historyDetail !== null;
  const historyActive = historyScope !== null && extractionAuthenticated && auth.savedPlaceRuntimeActive &&
    mapActive && primaryContentVisible && !authPresentation && !mapSearchDetail &&
    !settingsMenuOpen && !settingsOpen && !announcementsOpen && !automaticAnnouncementOpen &&
    !notificationsOpen && !supportModalVisible;
  useEffect(() => {
    history.setActive(historyActive);
    return () => history.setActive(false);
  }, [history, historyActive]);
  const [historyInvalidation] = useState(() => ({
    generation: mapMutationGeneration,
    resultInvalidations: mapHistoryResultInvalidations,
  }));
  useEffect(() => {
    if (!historyActive || (historyInvalidation.generation === mapMutationGeneration &&
      historyInvalidation.resultInvalidations === mapHistoryResultInvalidations)) return;
    historyInvalidation.generation = mapMutationGeneration;
    historyInvalidation.resultInvalidations = mapHistoryResultInvalidations;
    history.refresh();
  }, [history, historyActive, historyInvalidation, mapHistoryResultInvalidations, mapMutationGeneration]);
  useEffect(() => {
    onMapSearchDetailOpenChange(route === 'map' && mapSubpageOpen);
    return () => onMapSearchDetailOpenChange(false);
  }, [mapSubpageOpen, route, onMapSearchDetailOpenChange]);
  const renderPrimaryRoute = () => {
    if (route === 'community') {
      if (communityBoardHome) {
        return (
          <View style={styles.primaryPresentation}>
            <View style={styles.primaryPresentation}>
              <CommunityBoardHome session={communitySession} epoch={auth.notificationPrincipalEpoch} />
            </View>
            {navigationFooter}
          </View>
        );
      }
      return (
        <View style={styles.primaryPresentation}>
          <View style={styles.primaryPresentation}>
          <CommunityVillageScene
            key={`village:${auth.notificationPrincipalEpoch}`}
            active={
              primaryContentVisible &&
              !notificationsOpen &&
              !settingsOpen &&
              !announcementsOpen &&
              !supportModalVisible &&
              !importView.open &&
              !extractionQueue.loadingState &&
              extractionQueue.resultState.kind === 'closed' &&
              !playgroundOpen &&
              !communityOpen
            }
            squirrelRenderer={NativeBrandSquirrel}
            onBuildingPress={(index) =>
              communitySession.buildingPress(index) || playgroundSession.buildingPress(index) || pressVillageLink(index)
            }
          />
          <PlaygroundVillageEntry session={playgroundSession} snapshot={playgroundSnapshot} />
          <CommunityVillageEntry session={communitySession} snapshot={communitySnapshot} />
          <VillageLinkEntry link={villageLinkSheet} onOpen={openVillageLink} onClose={() => setVillageLink(null)} />
          </View>
          {navigationFooter}
        </View>
      );
    }
    if (route === 'queue' && !nativeCoursesEnabled()) {
      return <ComingSoonScreen testID="queue-placeholder" />;
    }
    if (route === 'archive') {
      return (
        <>
          <ArchiveControllerLifetime
            archiveController={archiveController}
            visibility={auth.naverVisibility}
            shared={auth.sharedEnrichment}
          />
          <ArchiveDetailCommitLifetime
            archiveCardDetailIntent={archiveCardDetailIntent}
            archiveDetailEpochRef={archiveDetailEpochRef}
            archiveDetailMountedRef={archiveDetailMountedRef}
            initialDetailOwnerMismatch={initialDetailOwnerMismatch}
            onArchiveCloseCardDetail={onArchiveCloseCardDetail}
            showArchiveDetail={showArchiveDetail}
          />
          <NativePageStack
            key={`archive:${auth.notificationPrincipalEpoch}`}
            active={primaryContentVisible && !notificationsOpen && !settingsOpen}
            pages={[
              {
                id: 'archive',
                render: () => (
                  <View
                    accessibilityElementsHidden={showArchiveDetail}
                    importantForAccessibility={showArchiveDetail ? 'no-hide-descendants' : 'auto'}
                    pointerEvents={showArchiveDetail ? 'none' : 'auto'}
                    style={styles.archivePresentation}
                  >
                    <ArchiveScreen
                      renderPlaceImages={(options) => <SavedPlaceImagesQuery {...options} />}
                      key={savedPlacePrincipalEpoch}
                      authMode={archiveAuthMode}
                      controller={archiveController}
                      enrichment={auth.enrichmentIntents ? {
                        onVisible: setArchiveIntentCardIds,
                        onRefresh: () => { void auth.enrichmentIntents?.read(); },
                        labelFor: (cardId) => enrichmentIntentLabel(archiveIntentStatuses[cardId]),
                      } : undefined}
                      visible={primaryContentVisible && !showArchiveDetail && !notificationsOpen}
                      onLogin={() => {
                        void requestArchiveAuthHandoff('login', savedPlacePrincipalEpoch);
                      }}
                      onOpenCardDetail={handleArchiveOpenCardDetail}
                      onTutorial={() => onOpenShareTutorial('MANUAL_ARCHIVE')}
                      tutorialEntryRef={archiveTutorialEntryRef}
                      importAction={auth.naverImportEnabled && DEV_VALIDATION_SURFACE === null ? {
                        onPress: () => { naverImport.open(); },
                        buttonRef: importEntryRef,
                        blocked: !sharedImportAvailable,
                      } : undefined}
                      onPolicy={() => {
                        void requestArchiveAuthHandoff(
                          'show-policy-consent',
                          savedPlacePrincipalEpoch,
                        );
                      }}
                    />
                  </View>
                ),
              },
              ...(showArchiveDetail
                ? [
                    {
                      id: 'detail',
                      render: (navigation?: PageNavigation) => (
                        <View style={styles.archiveDetailOverlay}>
                          <SavedPlaceCardDetailFeature
                            onShareToCommunity={shareToCommunity}
                            onDirectionsRequested={productEvents.directionsRequested}
                            onReconfirmPlace={reconfirmSharedPlace}
                            navigation={navigation}
                            cardId={archiveCardDetailIntent.cardId}
                            sourcePreview={librarySourcePreview(archiveCardDetailIntent.cardId)}
                            initialPrincipalEpoch={retainedArchiveDetailEpoch}
                            onClose={onArchiveCloseCardDetail}
                            onStartDirections={(cardId) => {
                              if (
                                retainedArchiveDetailEpoch !== null &&
                                cardId === archiveCardDetailIntent.cardId
                              )
                                acceptStandaloneDirections(
                                  archiveCardDetailIntent,
                                  cardId,
                                  retainedArchiveDetailEpoch,
                                  'archive',
                                );
                            }}
                            onOpenArchiveAuth={handleArchiveDetailAuthRequested}
                            onFavoriteChanged={() => archiveController.invalidate()}
                            onVisitChanged={visitChanged}
                            visitSession={activeVisitSession ?? undefined}
                            active={primaryContentVisible && !notificationsOpen && !settingsOpen}
                          />
                        </View>
                      ),
                    },
                  ]
                : []),
            ]}
          />
        </>
      );
    }
    if (route === 'me') {
      const archiveLifetime = (
        <ArchiveControllerLifetime
          archiveController={archiveController}
          visibility={auth.naverVisibility}
          shared={auth.sharedEnrichment}
        />
      );
      const legacy = (onRetryMyHome?: () => void) => (
        <>
          <View style={{ flex: 1, paddingTop: primaryTopInset }}>
            <MyInfoScreen
              onRetryMyHome={onRetryMyHome}
              onOpenSupport={nativeSupportEnabled() ? openSupport : undefined}
              onOpenSettings={openSettings}
              settingsEntryRef={settingsEntryRef}
              authEntryRef={authEntryRef}
              onOpenAuth={onOpenAuth}
              onOpenShareTutorial={createManualShareTutorialEntry(
                onOpenShareTutorial,
                'MANUAL_MY_PAGE',
              )}
              shareTutorialEntryRef={shareTutorialEntryRef}
            >
              {androidProductShareEnabled && auth.savedPlaceRuntimeActive && (
                <NativeShareSetupGuideEntry
                  entryRef={legacyShareSetupGuideEntryRef}
                  onPress={() => openShareSetupGuide('legacy')}
                />
              )}
            </MyInfoScreen>
            {navigationFooter}
          </View>
        </>
      );
      if (
        !myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED) ||
        (auth.state.phase !== 'authenticated' && auth.state.phase !== 'refreshing')
      )
        return (
          <>
            {archiveLifetime}
            {legacy()}
          </>
        );
      return (
        <>
          {archiveLifetime}
          <NativePageStack
            key={`me:${auth.notificationPrincipalEpoch}`}
            active={primaryContentVisible && !notificationsOpen && !settingsOpen}
            pages={[
              {
                id: 'home',
                render: () => (
                  <View
                    style={styles.archivePresentation}
                    pointerEvents={showHomeVisitDetail ? 'none' : 'auto'}
                    accessibilityElementsHidden={showHomeVisitDetail}
                    importantForAccessibility={showHomeVisitDetail ? 'no-hide-descendants' : 'auto'}
                  >
                    <NativeMyHomeFeature
                      displayLanguage={displayLanguageSetting}
                      onOpenAnnouncements={nativeAnnouncementsEnabled() ? openAnnouncements : undefined}
                      onOpenSupport={nativeSupportEnabled() ? openSupport : undefined}
                      navigationFooter={navigationFooter}
                      topInset={primaryTopInset}
                      PageStack={Platform.OS === 'ios' ? NativePageStack : undefined}
                      key={auth.notificationPrincipalEpoch}
                      epoch={auth.notificationPrincipalEpoch}
                      port={homeRuntime}
                      controller={homeController ?? undefined}
                      active={
                        primaryContentVisible &&
                        !notificationsOpen &&
                        !settingsOpen &&
                        !showHomeVisitDetail &&
                        !announcementsOpen &&
                        !supportModalVisible &&
                        auth.savedPlaceRuntimeActive &&
                        auth.state.phase === 'authenticated'
                      }
                      fallback={legacy(
                        homeController ? () => void homeController.refresh() : undefined,
                      )}
                      onSubpageChange={setMyHomeSubpageOpen}
                      onOpenVisit={(cardId) => {
                        if (auth.currentSavedPlacePrincipalEpoch() === savedPlacePrincipalEpoch)
                          setHomeVisitDetail({ cardId, epoch: savedPlacePrincipalEpoch });
                      }}
                      onOpenAuth={onOpenAuth}
                      authEntryRef={authEntryRef}
                      guideEntryRef={shareTutorialEntryRef}
                      onGuide={createManualShareTutorialEntry(
                        onOpenShareTutorial,
                        'MANUAL_MY_PAGE',
                      )}
                      onShareSetupGuide={shareSetupSupported ? () => openShareSetupGuide('settings') : undefined}
                      shareSetupGuideEntryRef={shareSetupGuideEntryRef}
                      onLogout={() => {
                        onOpenAuth();
                        void auth.logout('current');
                      }}
                      headerTrailing={
                        extractionEnabled ? (
                          <ExtractionNotificationBell
                            variant="floating"
                            unreadCount={extractionUnreadCount}
                            onOpen={onOpenNotifications}
                          />
                        ) : null
                      }
                      onOpenSettings={openSettings}
                      settingsEntryRef={settingsEntryRef}
                    />
                  </View>
                ),
              },
              ...(showHomeVisitDetail && homeVisitDetail
                ? [
                    {
                      id: 'detail',
                      render: (navigation?: PageNavigation) => (
                        <View
                          style={[styles.archiveDetailOverlay, { paddingTop: primaryTopInset }]}
                        >
                          <SavedPlaceCardDetailFeature
                            onShareToCommunity={shareToCommunity}
                            onDirectionsRequested={productEvents.directionsRequested}
                            onReconfirmPlace={reconfirmSharedPlace}
                            navigation={navigation}
                            cardId={homeVisitDetail.cardId}
                            sourcePreview={librarySourcePreview(homeVisitDetail.cardId)}
                            initialPrincipalEpoch={homeVisitDetail.epoch}
                            onClose={() => setHomeVisitDetail(null)}
                            onStartDirections={(cardId) => {
                              if (cardId === homeVisitDetail.cardId)
                                acceptStandaloneDirections(
                                  homeVisitDetail,
                                  cardId,
                                  homeVisitDetail.epoch,
                                  'me',
                                );
                            }}
                            onOpenArchiveAuth={() => {
                              setHomeVisitDetail(null);
                              onOpenAuth();
                            }}
                            onFavoriteChanged={() => archiveController.invalidate()}
                            onVisitChanged={visitChanged}
                            visitSession={activeVisitSession ?? undefined}
                            active={primaryContentVisible && !notificationsOpen && !settingsOpen}
                          />
                        </View>
                      ),
                    },
                  ]
                : []),
            ]}
          />
        </>
      );
    }
    if (route === 'queue') {
      return (
        <>
          <ArchiveControllerLifetime
            archiveController={archiveController}
            visibility={auth.naverVisibility}
            shared={auth.sharedEnrichment}
          />
        </>
      );
    }
    return (
      <>
        <ArchiveControllerLifetime
          archiveController={archiveController}
          visibility={auth.naverVisibility}
          shared={auth.sharedEnrichment}
        />
        <NativePageStack
          key={`map:${auth.notificationPrincipalEpoch}`}
          active={primaryContentVisible && !notificationsOpen && !settingsOpen && !announcementsOpen}
          pages={[
            {
              id: 'map',
              render: () => (
                <View
                  testID="map-primary-context"
                  style={styles.primaryPresentation}
                  accessibilityElementsHidden={mapSubpageOpen}
                  importantForAccessibility={mapSubpageOpen ? 'no-hide-descendants' : 'auto'}
                  pointerEvents={mapSubpageOpen ? 'none' : 'auto'}
                >
                  {useValidationMap ? (
                    <MapValidationScreen
                      onSheetOpenChange={onMapSheetOpenChange}
                      renderDetail={(sheet) => (
                        <SavedPlaceMapDetailPreview
                          cardId={sheet.cardId}
                          initialPrincipalEpoch={7}
                          onClose={sheet.onClose}
                          onOpenArchiveAuth={() => undefined}
                          sheet={sheet}
                        />
                      )}
                    />
                  ) : (
                    <MapHomeScreen
                      key={mapHomeRevision}
                      secondaryPageCovered={
                        Platform.OS === 'ios' && primaryContentVisible && !authPresentation &&
                        !supportModalVisible && !mapSearchDetail &&
                        (notificationsOpen || settingsMenuOpen || settingsOpen || announcementsOpen)
                      }
                      onDirectDirectionsRequested={productEvents.directionsRequested}
                      history={historyScope === null ? undefined : {
                        selected: historySnapshot.tab === 'history',
                        select: (selected) => history.setTab(selected ? 'history' : 'places'),
                        render: (context) => (
                          <HistoryList
                            key={historyScope}
                            session={history}
                            snapshot={historySnapshot}
                            {...context}
                            active={context.active && historyActive && !mapSubpageOpen}
                          />
                        ),
                      }}
                      NativeSheet={
                        (Platform.OS === 'ios' || Platform.OS === 'android') &&
                        (nativeMapSearchEnabled() || nativeLocationVisitsEnabled())
                          ? NativeMapSheet
                          : undefined
                      }
                      nativeSheetMode={Platform.OS === 'android' ? 'summary-only' : undefined}
                      navigationFooter={mapNavigationFooter}
                      renderPlaceImages={({children, ...options}) => (
                        <SavedPlaceImagesQuery {...options} includeSourcePreviews
                          sourcePreviewGeneration={archiveInvalidationGeneration}>
                          {(images, onDecodeFailure, context) =>
                            children(images, onDecodeFailure, context)}
                        </SavedPlaceImagesQuery>
                      )}
                      topInset={primaryTopInset}
                      statusContent={
                        !petCompanionEnabled() && educationAvailable && extractionEnabled && extractionAuthenticated &&
                        !automaticAnnouncementOpen && !shareSetupGuidePresented ? (
                          <ExtractionSelectionBanner
                            state={extractionQueue.state}
                            notifications={extractionQueue.notificationItems}
                            summary={extractionQueue.notificationSummary}
                            onOpenResult={extractionQueue.openResolvedJob}
                          />
                        ) : null
                      }
                      PageStack={NativePageStack}
                      searchSession={mapSearchSession ?? undefined}
                      onSearchOpenDetail={setMapSearchDetail}
                      invalidationGeneration={mapMutationGeneration}
                      renderSummary={
                        nativeMapSearchEnabled() || nativeLocationVisitsEnabled()
                          ? ({
                              cardId,
                              preview,
                              onClose,
                              onDetail,
                              onExpand,
                              onWalking,
                              onVisibleHeightChange,
                              visible,
                              nativeSheet,
                              nativeSheetExpanded,
                              onPresentationCoveredChange,
                            }) => (
                              <SavedPlaceImagesQuery key={cardId} cardIds={[cardId]} generation={cardId}
                                sourcePreviewsOnly includeSourcePreviews sourcePreviewGeneration={archiveInvalidationGeneration}
                                active={auth.savedPlaceRuntimeActive && !settingsOpen && !announcementsOpen && visible !== false}>
                                {(_photos, _failed, context) => <SavedPlacePinSummary
                                key={cardId}
                                nativeSheet={nativeSheet}
                                onPresentationCoveredChange={onPresentationCoveredChange}
                                bottomInset={primaryInsets.bottom}
                                renderImages={({ active: imageActive, children }) => (
                                  <SavedPlaceImagesQuery cardIds={[cardId]} generation={cardId}
                                    projection="DETAIL" active={imageActive}>
                                    {(photos, failed, imageContext) => children({
                                      images: photos[cardId]?.images ?? [],
                                      revision: imageContext?.revisionByCardId[cardId],
                                      onDecodeFailure: (id) => failed?.(cardId, id),
                                      onSelectionChange: (id) => imageContext?.onSelectionChange?.(cardId, id),
                                    })}
                                  </SavedPlaceImagesQuery>
                                )}
                                nativeSheetExpanded={nativeSheetExpanded}
                                sourcePreviewUri={context?.sourcePreviewByCardId?.[cardId]}
                                keywords={preview.displayKeywords}
                                cardId={cardId}
                                name={preview.displayName}
                                category={preview.displayCategoryLabel}
                                address={
                                  'displayAddress' in preview
                                    ? (preview.displayAddress as string | null)
                                    : null
                                }
                                session={locationVisitSession}
                                active={
                                  auth.savedPlaceRuntimeActive && !settingsOpen && !announcementsOpen && visible !== false
                                }
                                onClose={onClose}
                                onDetail={onDetail}
                                onExpand={onExpand}
                                onWalking={onWalking}
                                onVisibleHeightChange={onVisibleHeightChange}
                              />}
                              </SavedPlaceImagesQuery>
                            )
                          : undefined
                      }
                      onPresentationBusyChange={mapPresentationObserver}
                      locationNoticeBudget={locationNoticeBudget}
                      locationEntry={{
                        owner: mapHomeEntryOwner,
                        epoch: mapHomeEntryEpoch,
                        admission:
                          locationUsageSnapshot.phase === 'loading'
                            ? 'pending'
                            : locationUsageSnapshot.phase === 'ready' &&
                                locationUsageSnapshot.enabled
                              ? 'enabled'
                              : 'blocked',
                      }}
                      userLocationAvatar={committedMapAvatar}
                      locationUsage={locationUsage}
                      detailDirectionsIntent={directionsIntent}
                      takeDetailDirections={directions.take}
                      onDetailDirectionsDiscard={directions.clear}
                      onDetailWalkingRouteRequest={(cardId) => {
                        const current = directionsContext.current;
                        if (current.route === 'map' && current.mapEntryEpoch === mapEntryEpoch)
                          directions.admit(cardId, mapDirectionsPrincipalEpoch);
                      }}
                      locationControlRef={settingsEntryRef}
                      onOpenLocationSettings={openSettings}
                      active={mapActive && !settingsMenuOpen && !settingsOpen && !mapSubpageOpen && !announcementsOpen && !automaticAnnouncementOpen}
                      headerTrailing={
                        <View style={{ flexDirection: 'row', gap: 8 }}>
                          {nativeAnnouncementsEnabled() ? <AnnouncementsButton onOpen={openAnnouncements} /> : null}
                          {extractionEnabled ? (
                            <ExtractionNotificationBell
                              variant="floating"
                              unreadCount={extractionUnreadCount}
                              onOpen={onOpenNotifications}
                            />
                          ) : null}
                          <FloatingIconButton
                            icon="settings"
                            ref={mapSettingsEntryRef}
                            testID="map-home-settings-control"
                            accessibilityLabel={translateText('설정 열기')}
                            onPress={() => {
                              mapHomeEntryOwner.invalidate();
                              setSettingsMenuOpen(true);
                            }}
                          />
                        </View>
                      }
                      mapEntryEpoch={mapEntryEpoch}
                      onSheetOpenChange={onMapSheetOpenChange}
                      savedPlacePort={{
                        settled:
                          auth.state.phase !== 'bootstrapping' && auth.state.phase !== 'refreshing',
                        authenticated:
                          auth.state.phase === 'authenticated' || auth.state.phase === 'refreshing',
                        active: auth.savedPlaceRuntimeActive && mapActive && !announcementsOpen,
                        principalEpoch: auth.savedPlacePrincipalEpoch,
                        currentPrincipalEpoch: auth.currentSavedPlacePrincipalEpoch,
                        foreground: auth.savedPlaceForegroundResult,
                        walkingRoutePermission: auth.walkingRoutePermission,
                        request: auth.requestSavedPlaceMapPreview,
                        requestWalkingRoute: auth.requestSavedPlaceWalkingRoute,
                      }}
                      renderDetail={(sheet) => (
                        <View
                          style={{
                            flex: 1,
                            paddingTop: primaryTopInset,
                            backgroundColor: nativeLightTokens.color.canvas,
                          }}
                        >
                          <SavedPlaceCardDetailFeature
                            onShareToCommunity={shareToCommunity}
                            onDirectionsRequested={productEvents.directionsRequested}
                            onReconfirmPlace={reconfirmSharedPlace}
                            navigation={sheet.navigation}
                            cardId={sheet.cardId}
                            sourcePreview={librarySourcePreview(sheet.cardId)}
                            returnTarget="map"
                            onStartDirections={sheet.onStartDirections}
                            initialPrincipalEpoch={auth.savedPlacePrincipalEpoch}
                            onClose={sheet.onClose}
                            onOpenArchiveAuth={onOpenAuth}
                            sheet={
                              nativeMapSearchEnabled() || nativeLocationVisitsEnabled()
                                ? undefined
                                : sheet
                            }
                            onVisitChanged={visitChanged}
                            visitSession={activeVisitSession ?? undefined}
                            active={primaryContentVisible && !notificationsOpen && !settingsOpen}
                          />
                        </View>
                      )}
                    />
                  )}
                  {Platform.OS === 'ios' &&
                  !useValidationMap &&
                  (nativeMapSearchEnabled() || nativeLocationVisitsEnabled())
                    ? null
                    : navigationFooter}
                </View>
              ),
            },
            ...(historyDetail ? [{
              id: 'post-history-source',
              render: (navigation?: PageNavigation) => (
                <HistorySourceScreen
                  detail={historyDetail}
                  session={history}
                  navigation={navigation}
                  active={historyActive && presentedMapCard === null}
                  topInset={primaryTopInset}
                />
              ),
            }] : []),
            ...(presentedMapCard
              ? [
                  {
                    id: 'detail',
                    render: (navigation?: PageNavigation) => (
                      <View
                        style={[styles.archiveDetailOverlay, { paddingTop: primaryTopInset }]}
                        accessibilityViewIsModal
                      >
                        <SavedPlaceCardDetailFeature
                            onShareToCommunity={shareToCommunity}
                          onDirectionsRequested={productEvents.directionsRequested}
                          onReconfirmPlace={(name) => {
                            if (historyCardId) history.closeSource();
                            reconfirmSharedPlace(name);
                          }}
                          navigation={navigation}
                          cardId={presentedMapCard}
                          sourcePreview={librarySourcePreview(presentedMapCard)}
                          returnTarget="map"
                          initialPrincipalEpoch={auth.savedPlacePrincipalEpoch}
                          onClose={historyCardId ? history.closePlace : () => setMapSearchDetail(null)}
                          onOpenArchiveAuth={onOpenAuth}
                          onStartDirections={(cardId) => {
                            if (historyCardId) history.closeSource();
                            setMapSearchDetail(null);
                            directions.admit(cardId, mapDirectionsPrincipalEpoch);
                          }}
                          visitSession={activeVisitSession ?? undefined}
                          active={primaryContentVisible && !notificationsOpen && !settingsOpen}
                          onVisitChanged={visitChanged}
                        />
                      </View>
                    ),
                  },
                ]
              : []),
          ]}
        />
      </>
    );
  };
  const recoveryModalPresented = useUpdatePresentation(primaryContentVisible && extractionAuthenticated && extractionQueue.resultState.kind === 'manual-search');
  const loadingModalPresented = useUpdatePresentation(extractionQueue.loadingState !== null);
  const sharedImportAvailable = !update.controller?.blocked() && auth.naverImportEnabled === true && auth.state.phase === 'authenticated' &&
    auth.savedPlaceRuntimeActive && primaryContentVisible && !authPresentation && !importView.open &&
    !notificationsOpen && !settingsOpen && !settingsMenuOpen && !announcementsOpen &&
    !automaticAnnouncementOpen && !supportModalVisible && !showArchiveDetail && !mapPresentationBusy &&
    !shareSetupGuidePresented && !mapSubpageOpen && extractionQueue.loadingState === null &&
    extractionQueue.resultState.kind === 'closed' && pushResolution?.owner !== auth.notificationPrincipalEpoch;
  const educationAvailable = update.snapshot.prompt === 'allowed' &&
    educationMapAvailable && primaryContentVisible && route === 'map' &&
    !authPresentation && !mapPresentationBusy && !notificationsOpen && !settingsOpen && !settingsMenuOpen && extractionQueue.loadingState === null &&
    pushResolution?.owner !== auth.notificationPrincipalEpoch && !mapSubpageOpen &&
    !announcementsOpen && !supportModalVisible && extractionQueue.resultState.kind === 'closed';
  const replayEnabled = readOnboardingReviewSurface(Platform.OS) && educationAvailable &&
    extractionAuthenticated && auth.savedPlaceRuntimeActive && extractionEnabled && extractionPushEnabled;
  const activeReplay = educationReplay?.owner === auth.notificationPrincipalEpoch ? educationReplay : null;
  // Squirrel pet (squirrel-pet-companion): App composes eligibility, ports and the schedule handoff.
  const petAuthenticated = auth.savedPlaceRuntimeActive && auth.savedPlaceLibraryAuthMode === 'authenticated';
  // R1: a feature PageStack with a pushed page (archive card detail, My Room visit detail, map search detail) hides the pet.
  const petNestedPage = showArchiveDetail || (showHomeVisitDetail && homeVisitDetail !== null) || mapSubpageOpen;
  const petVisible = petCompanionEnabled() && petEligible && primaryContentVisible && !authPresentation &&
    !supportModalVisible && !automaticAnnouncementOpen && !shareSetupGuidePresented && !importView.open &&
    !settingsOpen && !settingsMenuOpen && !announcementsOpen && !petNestedPage &&
    extractionQueue.loadingState === null && extractionQueue.resultState.kind === 'closed';
  const [petPorts] = useState(() => ({ auth, visitSample }));
  petPorts.auth = auth;
  petPorts.visitSample = visitSample;
  const [petDataPort] = useState(() => createPetDataPort({
    requestLibrary: (query, signal) => petPorts.auth.requestSavedPlaceLibrary(query, false, signal),
    requestPins: (cursor, signal) => petPorts.auth.requestSavedPlaceMapPreview(
      petPorts.auth.placeProfile === 'NAVER_V1'
        ? buildSavedPlaceMapPreviewV2Request(cursor, true, true)
        : nativeMapSearchEnabled()
          ? buildSavedPlaceMapPreviewV2Request(cursor, process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true', true)
          // Same selector as the map runtime without map search: its controller keeps the quality opt-in.
          : buildSavedPlaceMapPreviewV2Request(cursor, process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true', false),
      signal,
    ),
    requestRecentVisits: (signal) => petPorts.auth.requestSavedPlaceRecentVisits(signal),
    sampleLocation: async (signal) => {
      const sampler = petPorts.visitSample;
      if (sampler === null || (await readNativeForegroundLocationPermission()) !== 'granted' || signal.aborted) return null;
      const sample = await sampler(signal);
      return sample.kind === 'success' ? { latitude: sample.location.latitude, longitude: sample.location.longitude } : null;
    },
  }));
  const petData = petAuthenticated ? petDataPort : null;
  // `squirrel-pet-ai-questions` R1/R10: one paid-step port per owner epoch, only with the My Home client flag on.
  const petAiEnabled = petAuthenticated && myHomeEnabled(process.env.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED);
  const petAi = useMemo<PetAiPort | null>(() => {
    if (!petAiEnabled) return null;
    const owner = auth.notificationPrincipalEpoch;
    return {
      owner,
      request: (request, signal) => petPorts.auth.requestPet(request, signal, owner),
      newRequestId: () => petPorts.auth.createSavedPlaceLibraryIdempotencyKey(),
      currentEpoch: () => petPorts.auth.currentMyHomePrincipalEpoch(),
      openPrivacyPolicy: () => petPorts.auth.openCurrentPrivacyPolicy(owner),
    };
  }, [auth.notificationPrincipalEpoch, petAiEnabled, petPorts]);
  const petExtraction = petCompanionEnabled() && extractionEnabled && extractionAuthenticated;
  const petRows = useMemo(
    () => petExtraction ? extractionNotificationRows(extractionQueue.state, extractionQueue.notificationItems) : [],
    [petExtraction, extractionQueue.notificationItems, extractionQueue.state],
  );
  const petEntryRow = petExtraction
    ? extractionReadyHighlight(extractionQueue.state, extractionQueue.notificationItems, extractionQueue.notificationSummary)
    : null;
  const petEntryCount = petEntryRow === null ? 0
    : extractionQueue.notificationSummary && 'unreadActionRequiredCount' in extractionQueue.notificationSummary
      ? Math.max(1, Number(extractionQueue.notificationSummary.unreadActionRequiredCount))
      : 1;
  // R5: the entry card shows once per (owner, highlight revision); a new revision of the same job shows it again.
  const petEntryRevision = (row: NonNullable<typeof petEntryRow>) =>
    `${row.jobId}:${row.notification?.notificationRevision ?? row.job?.notificationRevision ?? 0}`;
  const [petSeed, setPetSeed] = useState<{ owner: number; seed: PetScheduleSeed } | null>(null);
  const [petSeedEvent, setPetSeedEvent] = useState<PetSeedEvent | null>(null);
  const currentPetSeed = petSeed !== null && petSeed.owner === auth.notificationPrincipalEpoch ? petSeed.seed : null;
  const petHost = petCompanionEnabled() ? (
    <PetCompanionHost
      eligible={petVisible}
      ownerKey={String(auth.notificationPrincipalEpoch)}
      bottomBand={primaryInsets.bottom + 72 + (route === 'map' ? 76 : 16)}
      route={route}
      data={petData}
      ai={petAi}
      extractionRows={petRows}
      entryPending={petEntryRow === null ? null : { count: petEntryCount, revision: petEntryRevision(petEntryRow), candidate: petEntryRow.status === 'READY' }}
      seedEvent={petSeedEvent}
      // `pet-ai-recommend-handoff` R4/D11: the queue tab must mount `ExecutionQueueScreen` (courses build gate) and
      // its day mode must hold; otherwise the pet falls back. App joins the two features (ADR 0007).
      recommendationHandoff={nativeCoursesEnabled() && nativeDayRecommendationAvailable(auth)}
      onOpenNotifications={onOpenNotifications}
      onOpenResult={extractionQueue.openResolvedJob}
      onOpenShareGuide={() => {
        // Empty library (R10): open the settings menu that hosts the share-setup guide entry and, when
        // the guide is supported, the guide on top of it. The guide only presents inside the settings
        // menu gate, so opening it from a pet root alone would be dropped.
        mapHomeEntryOwner.invalidate();
        setSettingsMenuOpen(true);
        if (shareSetupSupported) openShareSetupGuide('settings');
      }}
      onSelectRoute={(next) => onSelectPrimaryRoute?.(next)}
      onScheduleSeed={(seed) => {
        setPetSeed({ owner: auth.notificationPrincipalEpoch, seed });
        onSelectPrimaryRoute?.('queue');
      }}
    />
  ) : null;
  return (
    <AppOverlayLayerProvider>
    <View style={styles.primaryPresentation}>
      {educationAvailable && !automaticAnnouncementOpen && !shareSetupGuidePresented && shareReadinessNoticeVisible(shareRegistration) ? (
        <View style={{ paddingTop: primaryInsets.top }}>
          <NativeShareReadinessNotice registration={shareRegistration} />
        </View>
      ) : null}
      <NativeEntryAnnouncements
        session={automaticAnnouncementSession}
        entries={announcementEntries}
        acceptedLogin={acceptedAnnouncementLogin}
        flowKey={activeReplay?.key ?? 'first-login'}
        available={educationAvailable && automaticMapReady && !activeReplay && !shareSetupGuidePresented}
        port={{ request: (request, signal) => auth.currentMyHomePrincipalEpoch() === auth.notificationPrincipalEpoch
          ? auth.requestCommunication(request, signal, auth.notificationPrincipalEpoch) : Promise.resolve({ kind: 'auth-required' }) }}
        ownsOwner={() => auth.currentMyHomePrincipalEpoch() === auth.notificationPrincipalEpoch}
        returnFocusRef={mapSettingsEntryRef}
        onVisibilityChange={automaticAnnouncementVisibility}
        education={{
          store: activeReplay?.store ?? notificationEducationStore,
          onComplete: () => setEducationReplay(null),
          owner: auth.notificationPrincipalEpoch,
          signedOut: clearLocalShareGrant,
          authenticated: extractionAuthenticated && auth.savedPlaceLibraryAuthMode === 'authenticated',
          sessionReady: auth.savedPlaceRuntimeActive,
          supported: extractionEnabled && extractionPushEnabled && Platform.OS === 'ios',
          mapAvailable: educationAvailable && automaticMapReady && !shareSetupGuidePresented,
          registration: notificationRegistration,
          permissions: nativePermissionSettingsPort,
          returnFocusRef: activeReplay ? educationReplayRef : settingsEntryRef,
        }}
      />
      {replayEnabled ? (
        <NotificationEducationReplayButton
          top={primaryInsets.top + 84}
          buttonRef={educationReplayRef}
          onPress={() => setEducationReplay(
            createNotificationEducationReplaySession(auth.notificationPrincipalEpoch),
          )}
        />
      ) : null}
      <View
        style={styles.primaryPresentation}
        accessibilityElementsHidden={supportModalVisible || automaticAnnouncementOpen || shareSetupGuidePresented}
        importantForAccessibility={supportModalVisible || automaticAnnouncementOpen || shareSetupGuidePresented ? 'no-hide-descendants' : 'auto'}
        pointerEvents={supportModalVisible || automaticAnnouncementOpen || shareSetupGuidePresented ? 'none' : 'auto'}
      >
        <NativePageStack
          key={auth.notificationPrincipalEpoch}
          active={
            (primaryContentVisible || authPage) &&
            !extractionQueue.loadingState &&
            !supportModalVisible && !automaticAnnouncementOpen
          }
          pages={[
            {
              id: 'primary',
              render: () => (
                <View
                  style={styles.primaryPresentation}
                  accessibilityElementsHidden={
                    !!authPresentation ||
                    notificationsOpen ||
                    settingsMenuOpen ||
                    settingsOpen ||
                    announcementsOpen
                  }
                  importantForAccessibility={
                    authPresentation ||
                    notificationsOpen ||
                    settingsMenuOpen ||
                    settingsOpen ||
                    announcementsOpen
                      ? 'no-hide-descendants'
                      : 'auto'
                  }
                  pointerEvents={
                    authPresentation ||
                    notificationsOpen ||
                    settingsMenuOpen ||
                    settingsOpen ||
                    announcementsOpen
                      ? 'none'
                      : 'auto'
                  }
                >
                  {nativeCoursesEnabled() ? (
                    <ExecutionQueueScreen
                      renderPlaceDetail={(detail) => <SavedPlaceCardDetailFeature {...detail} onShareToCommunity={shareToCommunity}
                        onOpenArchiveAuth={() => undefined}
                        onRequestAuth={(policyConsent, expectedEpoch) => {
                          if (auth.currentSavedPlacePrincipalEpoch() !== expectedEpoch) return;
                          const owner = auth.currentCourseOwnerGeneration();
                          const generation = onOpenCourseAuth(policyConsent, () => auth.currentCourseOwnerGeneration() === owner);
                          if (policyConsent) void auth.prepareSavedPlacePolicyConsent(expectedEpoch, 'me', generation);
                        }}
                      />}
                      PageStack={Platform.OS === 'ios' ? NativePageStack : undefined}
                      visible={
                        route === 'queue' &&
                        primaryContentVisible &&
                        !notificationsOpen &&
                        !settingsOpen
                      }
                      selected={route === 'queue'}
                      retainPresentation={route === 'queue' && !!authPresentation}
                      onHomePresentationChange={onCourseHomePresentationChange}
                      petSeed={currentPetSeed}
                      onPetSeedResult={(key, status) => { if (status === 'busy') setPetSeedEvent({ key, status }); }}
                      onPetScheduleCreated={(key) => setPetSeedEvent({ key, status: 'created' })}
                      onOpenAuth={() => {
                        const policyConsent = auth.savedPlaceLibraryAuthMode === 'policy';
                        const owner = auth.courseOwnerGeneration;
                        const generation = onOpenCourseAuth(
                          policyConsent,
                          () => auth.currentCourseOwnerGeneration() === owner,
                        );
                        if (policyConsent)
                          void auth.prepareSavedPlacePolicyConsent(
                            auth.savedPlacePrincipalEpoch,
                            'me',
                            generation,
                          );
                      }}
                    />
                  ) : null}
                  {route === 'map' ? (
                    <AppOverlayLayerProvider testID="map-primary-overlay">
                      {renderPrimaryRoute()}
                    </AppOverlayLayerProvider>
                  ) : renderPrimaryRoute()}
                </View>
              ),
            },
            ...playgroundPages(playgroundSession, playgroundSnapshot, auth.notificationPrincipalEpoch),
            ...communityPages(communitySession, communitySnapshot, auth.notificationPrincipalEpoch),
            ...(settingsMenuOpen
              ? [
                  {
                    id: 'settings-menu',
                    render: (navigation?: PageNavigation) => (
                      <View
                        accessibilityElementsHidden={announcementsOpen}
                        importantForAccessibility={
                          announcementsOpen ? 'no-hide-descendants' : 'auto'
                        }
                        pointerEvents={announcementsOpen ? 'none' : 'auto'}
                        style={[
                          styles.archiveDetailOverlay,
                          styles.notificationBackground,
                          { paddingTop: primaryTopInset },
                        ]}
                      >
                        <NativeMyHomeSettingsScreen
                          displayLanguage={displayLanguageSetting}
                          onOpenSupport={nativeSupportEnabled() ? openSupport : undefined}
                          navigation={navigation}
                          active={
                            primaryContentVisible &&
                            !notificationsOpen &&
                            !settingsOpen &&
                            !announcementsOpen &&
                            !supportModalVisible
                          }
                          onClose={closeSettingsMenu}
                          onGuide={createManualShareTutorialEntry(
                            onOpenShareTutorial,
                            'MANUAL_MY_PAGE',
                          )}
                          onShareSetupGuide={shareSetupSupported ? () => openShareSetupGuide('settings') : undefined}
                          shareSetupGuideEntryRef={shareSetupGuideEntryRef}
                          guideEntryRef={shareTutorialEntryRef}
                          onOpenSettings={openSettings}
                          settingsEntryRef={settingsEntryRef}
                          onOpenAuth={onOpenAuth}
                          authEntryRef={authEntryRef}
                          onLogout={
                            auth.state.phase === 'authenticated'
                              ? () => {
                                  onOpenAuth();
                                  void auth.logout('current');
                                }
                              : undefined
                          }
                        />
                      </View>
                    ),
                  },
                ]
              : []),
            ...(announcementsOpen
              ? [
                  {
                    id: 'announcements',
                    render: (navigation?: PageNavigation) => (
                      <View style={[styles.archiveDetailOverlay, styles.notificationBackground, { paddingTop: primaryTopInset }]}>
                        <NativeAnnouncementsFeature
                          onClose={closeAnnouncements}
                          onOpenSupport={nativeSupportEnabled() ? openSupport : undefined}
                          navigation={navigation}
                          PageStack={NativePageStack}
                          active={
                            primaryContentVisible &&
                            !authPresentation &&
                            !notificationsOpen &&
                            !settingsOpen
                          }
                        />
                      </View>
                    ),
                  },
                ]
              : []),
            ...(settingsOpen
              ? [
                  {
                    id: 'settings',
                    render: (navigation?: PageNavigation) => (
                      <View
                        style={[
                          styles.archiveDetailOverlay,
                          styles.notificationBackground,
                          { paddingTop: primaryTopInset },
                        ]}
                        accessibilityViewIsModal
                      >
                        {extractionEnabled && extractionPushEnabled ? (
                          <NativeAppSettingsScreen
                            key={auth.notificationPrincipalEpoch}
                            navigation={navigation}
                            extraction={notificationRegistration}
                            shareReadiness={shareReadinessNoticeVisible(shareRegistration) ? <NativeShareReadinessNotice registration={shareRegistration} /> : null}
                            permissions={nativePermissionSettingsPort}
                            initialSection={settingsSection}
                            onClose={closeSettings}
                            extraSection={petCompanionEnabled() ? <PetSettingsSwitch /> : undefined}
                          />
                        ) : (
                          <NativeAppSettingsScreen
                            key={auth.notificationPrincipalEpoch}
                            navigation={navigation}
                            extraction={{
                              status: 'unavailable',
                              enable: () => undefined,
                              disable: () => undefined,
                            }}
                            permissions={nativePermissionSettingsPort}
                            initialSection={settingsSection}
                            onClose={closeSettings}
                            extraSection={petCompanionEnabled() ? <PetSettingsSwitch /> : undefined}
                          />
                        )}
                      </View>
                    ),
                  },
                ]
              : []),
            ...(notificationsOpen
              ? [
                  {
                    id: 'notifications',
                    render: (navigation?: PageNavigation) => (
                      <View
                        style={[
                          styles.archiveDetailOverlay,
                          styles.notificationBackground,
                          { paddingTop: primaryTopInset },
                        ]}
                      >
                        <ExtractionNotificationScreen
                          key={auth.principalBindingEpoch}
                          navigation={navigation}
                          queue={extractionQueue}
                          authenticated={extractionAuthenticated}
                          onRequireAuth={onOpenAuth}
                          onClose={() => {
                            extractionQueue.closeResult();
                            onCloseNotifications();
                          }}
                        />
                      </View>
                    ),
                  },
                ]
              : []),
            ...(authPage && authPresentation
              ? [
                  {
                    id: 'account',
                    render: (navigation?: PageNavigation) => (
                      <View style={[styles.archiveDetailOverlay, { paddingTop: primaryTopInset }]}>
                        <StandaloneAuthPresentation {...authPresentation} navigation={navigation} />
                      </View>
                    ),
                  },
                ]
              : []),
          ]}
        />
      </View>
      {communityEnabled ? <CommunityOverlay session={communitySession} aboveTabBar={communityBoardHome && !communityOpen && route === 'community'} /> : null}
      {petHost}
      {shareSetupReplay && shareSetupGuidePresented && (
        <NotificationEducation
          key={shareSetupReplay.key}
          shareOnly
          androidShareGuide={androidProductShareEnabled}
          store={shareSetupReplay.store}
          owner={shareSetupReplay.owner}
          signedOut={clearLocalShareGrant}
          authenticated={extractionAuthenticated && auth.savedPlaceLibraryAuthMode === 'authenticated'}
          sessionReady={auth.savedPlaceRuntimeActive}
          supported={shareSetupSupported}
          mapAvailable={shareSetupAvailable}
          registration={notificationRegistration}
          permissions={nativePermissionSettingsPort}
          returnFocusRef={shareSetupEntryRef}
          canRestoreFocus={() => false}
          onComplete={() => {
            const owner = shareSetupReplay.owner;
            const origin = communicationContext.current.shareSetupFocusOrigin;
            setShareSetupReplay(null);
            const restoreShareSetupFocus = () => deferNativeSettingsReturnFocus(() => {
              const current = communicationContext.current;
              if (!current.mounted || !current.eligible || current.owner !== owner ||
                  current.currentOwner?.() !== owner ||
                  (androidProductShareEnabled &&
                    (current.shareSetupFocusCovered || current.androidShareEntryBusy ||
                      origin === null || current.shareSetupFocusOrigin !== origin ||
                      current.sharedEntryRevision !== shareSetupReplay.sharedEntryRevision))) return null;
              return shareSetupEntryRef.current;
            });
            if (androidProductShareEnabled) {
              // Android Modal has no onDismiss callback; wait for its window's fade and focus handoff.
              setTimeout(restoreShareSetupFocus, 350);
            } else {
              restoreShareSetupFocus();
            }
          }}
        />
      )}
      {nativeSupportEnabled() && (
        <NativeSupportFeature
          controller={support.controller}
          presented={supportModalVisible}
          onOpenAuth={onOpenAuth}
          onReturnFocus={returnSupportFocus}
        />
      )}
      {authPresentation && !authPage ? (
        <View style={[styles.archiveDetailOverlay, { paddingTop: primaryTopInset }]}>
          <StandaloneAuthPresentation {...authPresentation} />
        </View>
      ) : null}
      {auth.naverImportEnabled && <NaverImportSharedEntry
        auth={auth} available={sharedImportAvailable && naverImport.canOpenShared()}
        activation={importActivation} pending={pendingNaverShare} controller={naverImport}
        onConsume={onConsumeNaverShare} onNavigate={onNavigateImportArchive} />}
      {importView.open && <NaverImportSheet controller={naverImport} restoreFocus={restoreImportFocus}
        onViewArchive={() => refreshAutomaticSaved.current()} />}
      {recoveryModalPresented && extractionQueue.resultState.kind === 'manual-search' ? (
        <Modal visible presentationStyle="fullScreen" animationType="slide" onRequestClose={extractionQueue.closeResult}
          key={`${extractionQueue.resultState.job.jobId}:${extractionQueue.resultState.job.notificationRevision}`}
          onShow={extractionQueue.markRecoveryDisplayed}>
          <ExtractionFailureRecoveryScreen instagramAgeRestricted={extractionQueue.resultState.instagramAgeRestricted} available={failureMapAvailable} onClose={extractionQueue.closeResult}
            onDirectFind={()=>{
              if(!failureMapAvailable || !failureRecoveryForeground.current || AppState?.currentState!=='active' ||
                !mapSearchSession || mapSearchSession.hasUnresolvedSave() ||
                ['pending','unknown'].includes(mapSearchSession.snapshot().savePhase) || extractionQueue.resultState.kind!=='manual-search')return;
              setPendingFailureRecovery({owner:failureRecoveryOwner,entry:mapEntryEpoch+(mapActive?0:1)});
              extractionQueue.closeResult();onCloseNotifications();setMapSearchDetail(null);onArchiveCloseCardDetail();onNavigateDirectionsMap();
            }}/>
        </Modal>
      ) : null}
      {loadingModalPresented && extractionQueue.loadingState ? (
        <Modal
          visible
          presentationStyle="fullScreen"
          animationType="none"
          onRequestClose={extractionQueue.closeResult}
        >
          <ExtractionLoadingScreen
            key={extractionQueue.loadingState.generation}
            state={extractionQueue.loadingState}
            onClose={extractionQueue.closeResult}
            onReload={() => {
              if (extractionQueue.loadingState)
                extractionQueue.openResolvedJob(extractionQueue.loadingState.jobId);
            }}
            onRetry={() => {
              const job = extractionQueue.loadingState?.job;
              extractionQueue.closeResult();
              if (job) extractionQueue.retry(job);
            }}
          />
        </Modal>
      ) : null}
    </View>
    </AppOverlayLayerProvider>
  );
}

function ValidationModeSwitch({
  mode,
  onSelect,
}: {
  readonly mode: UrlPreviewValidationMode;
  readonly onSelect: (mode: UrlPreviewValidationMode) => void;
}) {
  return (
    <View style={styles.switch}>
      <Text accessibilityRole="header" textRole="label">
        Validation mode
      </Text>
      <View
        accessibilityLabel="Validation mode 선택"
        accessibilityRole="toolbar"
        style={styles.switchActions}
      >
        <Button
          accessibilityHint="기존 지도 validation 화면으로 전환합니다."
          accessibilityLabel="MAP 지도 모드"
          accessibilityState={{ selected: mode === 'MAP' }}
          label="MAP"
          variant={mode === 'MAP' ? 'primary' : 'secondary'}
          onPress={() => onSelect(selectUrlPreviewValidationMode('MAP'))}
        />
        <Button
          accessibilityHint="공개 URL 장소 후보 Preview 화면으로 전환합니다."
          accessibilityLabel="URL_PREVIEW URL Preview 모드"
          accessibilityState={{ selected: mode === 'URL_PREVIEW' }}
          label="URL_PREVIEW"
          variant={mode === 'URL_PREVIEW' ? 'primary' : 'secondary'}
          onPress={() => onSelect(selectUrlPreviewValidationMode('URL_PREVIEW'))}
        />
      </View>
    </View>
  );
}

/**
 * PP-108 R6, R24. Native root는 단일 SafeArea owner, 단일 Query provider, app error
 * boundary와 StatusBar를 조합합니다. Query client는 lazy state initializer로 만들어 app
 * mount 동안 같은 instance를 유지합니다. R7에 따라 global 정책, persistence, devtools와
 * dummy query는 두지 않습니다.
 */
export default function App() {
  const [queryClient] = useState(() => new QueryClient());
  useExtractionNotificationPresentation(
    process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED === '1' &&
      process.env.EXPO_PUBLIC_PINPOP_EXTRACTION_PUSH_ENABLED === '1',
    Platform.OS === 'ios' && process.env.EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED === '1',
  );

  return (
    <SafeAreaProvider>
      <QueryClientProvider client={queryClient}>
        <StatusBar barStyle="dark-content" />
        <AppErrorBoundary>
          <FeedbackMotionProvider>
            <InstalledAppUpdateGate>
            <AppLaunchPresentation
              enabled={DEV_VALIDATION_SURFACE === null && !SHARE_TUTORIAL_REVIEW_ENABLED}
            >
              <AppShell />
            </AppLaunchPresentation>
            </InstalledAppUpdateGate>
          </FeedbackMotionProvider>
        </AppErrorBoundary>
      </QueryClientProvider>
    </SafeAreaProvider>
  );
}
