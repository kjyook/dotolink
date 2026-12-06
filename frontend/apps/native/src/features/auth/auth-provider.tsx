import { isAndroidLocalDemoRuntime } from './auth-build-target';
import type {NaverVisibilitySnapshot} from './naver-direct-visibility';
import type {ClientLibraryResponse} from '@pinpop/shared';
import type { PlaceEffectiveProfile } from '@pinpop/shared';
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { AppState, Linking, Platform, type AppStateStatus } from 'react-native';
import type { AuthReturnTarget, SavedPlaceCardSaveRequest } from '@pinpop/shared';
import type {
  SavedPlaceLibraryFavoriteResponse,
  SavedPlaceLibraryKeywordsResponse,
  SavedPlaceLibraryArchiveQueryInput,
  SavedPlaceLibraryRemovalResponse,
} from '@pinpop/shared/saved-place-library-ux';
import {
  NativeAuthConfigViolation,
  readNativeAuthRuntimeConfig,
  requireNativeAuthPlatformConfig,
  type NativeAuthBuildEnvironment,
} from './auth-config';
import type {
  NativeAuthRuntime,
  NativeAuthPresentationGeneration,
  NativeAuthResidualRecovery,
  NativeAuthReturnEvent,
  NativeAuthState,
  NativeLogoutResult,
  WithdrawalConfirmation,
  NativeSavedPlaceSessionStepResult,
  NativeSavedPlacePrivateRequestResult,
  NativeSavedPlaceCardDetailRequestResult,
  NativeSavedPlaceDetailRequestOwner,
  NativeSavedPlaceDetailAuthCleanupMarker,
  NativeSavedPlaceForegroundLease,
  NativeSavedPlaceForegroundResult,
} from './auth-runtime';
import type { AuthenticatedNativeSavedPlaceCardRequestResult } from './authenticated-resource-request';
import { isNativeAuthCallback } from './auth-url';
import {
  createNativeWalkingRoutePermissionCoordinator,
  type NativeAndroidWalkingRoutePermissionLifecycle,
  type NativeWalkingRoutePermissionPort,
} from './walking-route-permission/permission-coordinator';
import {
  projectNativeSavedPlaceLibraryAuthMode,
  type NativeSavedPlaceLibraryAuthMode,
} from './saved-place-auth-mode';

export type { NativeSavedPlaceLibraryAuthMode } from './saved-place-auth-mode';

// A replacement provider owns a different serialized vault. Retire the old SDK
// writes before constructing/booting the next one, including full unmount/remount.
let kakaoOwnerRetirement: Promise<void> | null = null;

export interface NativeAuthContextValue {
  readonly naverImportEnabled?: boolean;
  readonly enrichmentIntents?: NativeAuthRuntime['enrichmentIntents'];
  readonly hasNaverImportHandoff?: NativeAuthRuntime['hasNaverImportHandoff'];
  readonly consumeNaverImportHandoff?: NativeAuthRuntime['consumeNaverImportHandoff'];
  readonly previewNaverImport?: NativeAuthRuntime['previewNaverImport'];
  readonly resolveNaverImport?: NativeAuthRuntime['resolveNaverImport'];
  readonly saveNaverImport?: NativeAuthRuntime['saveNaverImport'];
  readonly queryEnrichmentIntents?: NativeAuthRuntime['queryEnrichmentIntents'];
  readonly retryEnrichmentIntent?: NativeAuthRuntime['retryEnrichmentIntent'];
  readonly cancelKakaoLogin?: NativeAuthRuntime['cancelKakaoLogin'];
  readonly loginBrowser?: NativeAuthContextValue['login'];
  readonly sharedEnrichment?: import('./shared-enrichment-client').NativeSharedEnrichmentClient | null;
  readonly placeProjectionContext?: string;
  readonly currentPlaceProjectionContext?: () => string;
  readonly naverVisibility?: NaverVisibilitySnapshot;
  readonly currentNaverVisibility?: () => NaverVisibilitySnapshot | undefined;
  readonly placeProfile?: PlaceEffectiveProfile;
  readonly placeDataEpoch?: string | null;
  readonly placeInteractionEpoch?: number;
  readonly currentPlaceInteractionEpoch?: () => number;
  readonly currentPlaceDataEpoch?: () => string | null;
  readonly placeProducersEnabled?: boolean;
  readonly createExtractionJob?: NativeAuthRuntime['createExtractionJob'];
  readonly reportPlaceProblem?: NativeAuthRuntime['reportPlaceProblem'];
  readonly provider?: 'kakao' | 'apple';
  readonly appleAvailable?: boolean;
  readonly loginApple?: NativeAuthContextValue['login'];
  readonly currentAccessToken: () => string | null;
  readonly issueShareIngestionGrant: NativeAuthRuntime['issueShareIngestionGrant'];
  readonly revokeShareIngestionGrant: NativeAuthRuntime['revokeShareIngestionGrant'];
  readonly putExtractionNotificationDevice: NativeAuthRuntime['putExtractionNotificationDevice'];
  readonly deleteExtractionNotificationDevice: NativeAuthRuntime['deleteExtractionNotificationDevice'];
  readonly requestExtractionHistory: NativeAuthRuntime['requestExtractionHistory'];
  readonly requestExtractionJobs: NativeAuthRuntime['requestExtractionJobs'];
  readonly requestExtractionJob: NativeAuthRuntime['requestExtractionJob'];
  readonly requestExtractionJobProgress: NativeAuthRuntime['requestExtractionJobProgress'];
  readonly requestExtractionResult: NativeAuthRuntime['requestExtractionResult'];
  readonly retryExtractionJob: NativeAuthRuntime['retryExtractionJob'];
  readonly dismissExtractionJob: NativeAuthRuntime['dismissExtractionJob'];
  readonly requestExtractionNotifications: NativeAuthRuntime['requestExtractionNotifications'];
  readonly requestExtractionNotificationSummary: NativeAuthRuntime['requestExtractionNotificationSummary'];
  readonly resolveExtractionNotification: NativeAuthRuntime['resolveExtractionNotification'];
  readonly resolveRetentionNotification?: NativeAuthRuntime['resolveRetentionNotification'];
  readonly markExtractionNotificationRead: NativeAuthRuntime['markExtractionNotificationRead'];
  readonly courseOwnerGeneration: number;
  readonly currentCourseOwnerGeneration: () => number;
  readonly requestSavedPlaceCourse: NativeAuthRuntime['requestSavedPlaceCourse'];
  readonly requestRecommendationPreference?: NativeAuthRuntime['requestRecommendationPreference'];
  readonly requestRecommendation?: NativeAuthRuntime['requestRecommendation'];
  readonly requestDayRecommendation?: NativeAuthRuntime['requestDayRecommendation'];
  readonly requestDayItineraryDetail?: NativeAuthRuntime['requestDayItineraryDetail'];
  readonly mutateDayItinerary?: NativeAuthRuntime['mutateDayItinerary'];
  readonly mutateSavedPlaceCourse: NativeAuthRuntime['mutateSavedPlaceCourse'];
  readonly createCourseMutationKey: NativeAuthRuntime['createCourseMutationKey'];
  readonly requestSavedPlaceMapPreview: NativeAuthRuntime['requestSavedPlaceMapPreview'];
  readonly placeImagesEnabled?: boolean;
  readonly requestSavedPlaceImages?: NativeAuthRuntime['requestSavedPlaceImages'];
  readonly requestSavedPlaceWalkingRoute: NativeAuthRuntime['requestSavedPlaceWalkingRoute'];
  readonly requestSavedPlaceFavoriteState: NativeAuthRuntime['requestSavedPlaceFavoriteState'];
  readonly requestSavedPlaceFavorite: NativeAuthRuntime['requestSavedPlaceFavorite'];
  readonly requestSavedPlaceVisitState: NativeAuthRuntime['requestSavedPlaceVisitState'];
  readonly saveNeutralPlaceCards?: NativeAuthRuntime['saveNeutralPlaceCards'];
  readonly requestMapPlaceSelectionProof: NativeAuthRuntime['requestMapPlaceSelectionProof'];
  readonly requestMapPlaceSearch: NativeAuthRuntime['requestMapPlaceSearch'];
  readonly requestMapPlaceSave: NativeAuthRuntime['requestMapPlaceSave'];
  readonly requestLocationVisit: NativeAuthRuntime['requestLocationVisit'];
  readonly requestLocationVisitState: NativeAuthRuntime['requestLocationVisitState'];
  readonly requestSavedPlaceVisitRecord: NativeAuthRuntime['requestSavedPlaceVisitRecord'];
  readonly requestMyHome: NativeAuthRuntime['requestMyHome'];
  readonly requestCommunication: NativeAuthRuntime['requestCommunication'];
  readonly requestCommunity: NativeAuthRuntime['requestCommunity'];
  readonly requestPet: NativeAuthRuntime['requestPet'];
  readonly createSupportMutationKey: NativeAuthRuntime['createSupportMutationKey'];
  readonly requestSavedPlaceRecentVisits: NativeAuthRuntime['requestSavedPlaceRecentVisits'];
  readonly currentMyHomePrincipalEpoch: () => number;
  /** `pet-ai-gemini-notice` R4: signed-in privacy policy link; never changes auth state. */
  readonly openCurrentPrivacyPolicy: NativeAuthRuntime['openCurrentPrivacyPolicy'];
  readonly state: NativeAuthState;
  readonly residualRecovery: NativeAuthResidualRecovery | null;
  readonly principalBindingEpoch: number;
  readonly notificationPrincipalEpoch: number;
  readonly savedPlacePrincipalEpoch: number;
  readonly savedPlaceDetailAuthCleanupMarker: NativeSavedPlaceDetailAuthCleanupMarker | null;
  readonly currentSavedPlacePrincipalEpoch: () => number;
  readonly savePlaceCards: (
    request: SavedPlaceCardSaveRequest,
    signal: AbortSignal,
  ) => Promise<AuthenticatedNativeSavedPlaceCardRequestResult>;
  readonly savedPlaceLibraryAuthMode: NativeSavedPlaceLibraryAuthMode;
  readonly savedPlaceRuntimeActive: boolean;
  readonly savedPlaceForegroundResult: NativeSavedPlaceForegroundResult | null;
  readonly walkingRoutePermission: NativeWalkingRoutePermissionPort;
  readonly requestSavedPlaceCardDetail: (
    path: string,
    expectedCanonicalCardId: string,
    signal: AbortSignal,
    owner: NativeSavedPlaceDetailRequestOwner,
  ) => Promise<NativeSavedPlaceCardDetailRequestResult>;
  readonly requestSavedPlaceLibrary: (
    query: SavedPlaceLibraryArchiveQueryInput,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<ClientLibraryResponse>>;
  readonly requestSavedPlaceLibraryKeywords: (
    cardId: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryKeywordsResponse>>;
  readonly requestSavedPlaceLibraryFavorite: (
    cardId: string,
    revision: number,
    favorite: boolean,
    idempotencyKey: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryFavoriteResponse>>;
  readonly requestSavedPlaceLibraryRemoval: (
    cardId: string,
    revision: number,
    idempotencyKey: string,
    alreadyRanAutomaticAuth: boolean,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlacePrivateRequestResult<SavedPlaceLibraryRemovalResponse>>;
  readonly createSavedPlaceLibraryIdempotencyKey: () => Promise<string>;
  readonly confirmSavedPlaceSession: (
    expectedPrincipalEpoch: number,
  ) => Promise<NativeSavedPlaceSessionStepResult>;
  readonly reloadSavedPlaceSession: (
    expectedPrincipalEpoch: number,
  ) => Promise<NativeSavedPlaceSessionStepResult>;
  readonly refreshSavedPlaceSession: (
    expectedPrincipalEpoch: number,
  ) => Promise<NativeSavedPlaceSessionStepResult>;
  readonly prepareSavedPlacePolicyConsent: (
    expectedPrincipalEpoch: number,
    returnTarget: AuthReturnTarget,
    presentationGeneration?: NativeAuthPresentationGeneration | null,
  ) => Promise<boolean>;
  readonly login: (
    returnTarget?: AuthReturnTarget,
    presentationGeneration?: NativeAuthPresentationGeneration | null,
  ) => Promise<void>;
  readonly cancelLoginRecovery: () => Promise<void>;
  readonly completeSignup: (accepted: boolean) => Promise<void>;
  readonly cancelSignup: () => Promise<void>;
  readonly acceptCurrentPolicy: (accepted: boolean) => Promise<void>;
  readonly logout: (scope: 'current' | 'all') => Promise<NativeLogoutResult | null>;
  readonly prepareWithdrawal: () => Promise<WithdrawalConfirmation | null>;
  readonly cancelWithdrawalConfirmation: () => boolean;
  readonly confirmWithdrawal: (confirmation: WithdrawalConfirmation) => Promise<void>;
  readonly retry: () => Promise<void>;
  readonly retryResidualCleanup: () => Promise<void>;
  readonly openPolicy: (kind: 'terms' | 'privacy') => Promise<void>;
  readonly clearLocalSession: () => Promise<void>;
}

const unavailableState: NativeAuthState = {
  phase: 'terminal-error',
  reason: 'contract',
};

const NativeAuthContext = createContext<NativeAuthContextValue | null>(null);

function runtimeEnvironment(): NativeAuthBuildEnvironment {
  return {
    EXPO_PUBLIC_PINPOP_API_BASE_URL: process.env.EXPO_PUBLIC_PINPOP_API_BASE_URL,
    EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: process.env.EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN,
    EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: process.env.EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI,
    EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: process.env.EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN,
  };
}

function androidPermissionLifecycle(): NativeAndroidWalkingRoutePermissionLifecycle | null {
  if (Platform.OS !== 'android') return null;
  try {
    return (
      require('pinpop-walking-route-permission') as typeof import('pinpop-walking-route-permission')
    ).getAndroidWalkingRoutePermissionLifecycle();
  } catch {
    return null;
  }
}

export function NativeAuthProvider({
  children,
  onReturnTarget,
  androidWalkingRoutePermissionLifecycle,
}: {
  readonly children: ReactNode;
  readonly onReturnTarget: (event: NativeAuthReturnEvent) => void;
  readonly androidWalkingRoutePermissionLifecycle?: NativeAndroidWalkingRoutePermissionLifecycle | null;
}) {
  const [runtimeRef] = useState<{ current: NativeAuthRuntime | null }>(() => ({
    current: null,
  }));
  const [state, setState] = useState<NativeAuthState>({ phase: 'bootstrapping' });
  const [appleAvailable, setAppleAvailable] = useState(false);
  const [provider, setProvider] = useState<'kakao' | 'apple'>('kakao');
  const [residualRecovery, setResidualRecovery] = useState<NativeAuthResidualRecovery | null>(null);
  const [principalBindingEpoch, setPrincipalBindingEpoch] = useState(0);
  const [savedPlacePrincipalEpoch, setSavedPlacePrincipalEpoch] = useState(0);
  const [placeDataEpoch, setPlaceDataEpoch] = useState<string | null>(null);
  const [naverVisibility, setNaverVisibility] = useState<NaverVisibilitySnapshot>();
  const [savedPlaceDetailAuthCleanupMarker, setSavedPlaceDetailAuthCleanupMarker] =
    useState<NativeSavedPlaceDetailAuthCleanupMarker | null>(null);
  const [savedPlaceLibraryRuntimeActive, setSavedPlaceLibraryRuntimeActive] = useState(false);
  const [savedPlaceForegroundResult, setSavedPlaceForegroundResult] =
    useState<NativeSavedPlaceForegroundResult | null>(null);
  const savedPlaceForegroundLeaseRef = useRef<NativeSavedPlaceForegroundLease | null>(null);
  const [walkingRoutePermission] = useState(() =>
    createNativeWalkingRoutePermissionCoordinator({
      os: Platform.OS,
      androidLifecycle: androidWalkingRoutePermissionLifecycle ?? androidPermissionLifecycle(),
      isActive: () => AppState.currentState === 'active',
      currentPrincipalEpoch: () =>
        runtimeRef.current?.getWalkingRoutePermissionPrincipalEpoch() ?? null,
      session: () => {
        const runtime = runtimeRef.current;
        const snapshot = runtime?.getSnapshot();
        return {
          lineage: runtime?.getNotificationPrincipalEpoch() ?? -1,
          available: snapshot?.phase === 'authenticated' || snapshot?.phase === 'refreshing',
        };
      },
    }),
  );

  useEffect(() => {
    let stopped = false;
    let ownedRuntime: NativeAuthRuntime | null = null;
    let unsubscribeRuntime: (() => void) | null = null;
    let removeAppleListener: (() => void) | null = null;
    let removeAppStateListener: (() => void) | null = null;
    let callbackUri: string | null = null;
    let lastAppState: AppStateStatus | null = AppState.currentState;
    let savedPlaceForegroundAttemptGeneration = 0;
    let initializationFailed = false;
    const queuedLinks: string[] = [];
    let draining = false;

    const drainLinks = async (): Promise<void> => {
      if (draining || runtimeRef.current === null) return;
      draining = true;
      try {
        while (!stopped) {
          const value = queuedLinks.shift();
          if (value === undefined) return;
          await runtimeRef.current.handleLink(value);
        }
      } finally {
        draining = false;
      }
    };

    const acceptLink = (value: string | null): void => {
      if (value === null || callbackUri === null || !isNativeAuthCallback(value, callbackUri)) {
        return;
      }
      queuedLinks.push(value);
      void drainLinks();
    };

    const linkSubscription = Linking.addEventListener?.('url', ({ url }) => acceptLink(url));
    const initialize = async (): Promise<void> => {
      try {
        const config = readNativeAuthRuntimeConfig(runtimeEnvironment());
        // Android admission belongs to the native platform factory below.
        if (Platform.OS !== 'android') requireNativeAuthPlatformConfig(
          config,
          Platform.OS,
          __DEV__,
          process.env.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO,
          isAndroidLocalDemoRuntime(Platform.OS, __DEV__),
        );
        // Filter and queue warm links while the native factory loads; no runtime can drain yet.
        callbackUri = config.callbackUri;
        const { createNativeAuthPlatformRuntime } = await import('./auth-platform');
        if (kakaoOwnerRetirement !== null) await kakaoOwnerRetirement;
        if (stopped) return;
        const runtime = createNativeAuthPlatformRuntime(config);
        if (process.env.EXPO_PUBLIC_PINPOP_NAVER_BOOKMARK_IMPORT_ENABLED === '1') {
          const iosHandoff = Platform.OS === 'ios' &&
            process.env.EXPO_PUBLIC_PINPOP_SHARE_INTENT_ENABLED === '1' &&
            process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED === '1';
          runtime.configureNaverImport({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch },
            iosHandoff ? async () => (await import('../../../modules/pinpop-share-ingestion')).default : undefined);
        }
        if (runtime.sharedEnrichment) {
          runtime.configureEnrichmentIntents({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch });
        }
        ownedRuntime = runtime;
        lastAppState = AppState.currentState;
        runtime.setTikTokAdmissionForeground?.(lastAppState === 'active');
        const appStateSubscription = AppState.addEventListener('change', (nextState) => {
          if (stopped) return;
          const previous = lastAppState;
          lastAppState = nextState;
          const runtime = runtimeRef.current;
          if (previous !== nextState && (previous === 'active' || nextState === 'active')) {
            runtime?.setTikTokAdmissionForeground?.(nextState === 'active');
          }
          runtime?.sharedEnrichment?.setForeground(nextState === 'active');
          runtime?.enrichmentIntents?.setForeground(nextState === 'active');
          walkingRoutePermission.appState(nextState);
          if (nextState !== 'active') {
            savedPlaceForegroundAttemptGeneration += 1;
            setSavedPlaceLibraryRuntimeActive(false);
            if (previous === 'active') {
              setSavedPlaceForegroundResult(null);
              savedPlaceForegroundLeaseRef.current = runtime?.invalidatePrincipalBindings() ?? null;
              setPrincipalBindingEpoch((current) => current + 1);
              setSavedPlacePrincipalEpoch(runtime?.getSavedPlacePrincipalEpoch() ?? 0);
            }
          } else if (previous !== 'active') {
            if (runtime !== null) {
              const attemptGeneration = ++savedPlaceForegroundAttemptGeneration;
              const lease = savedPlaceForegroundLeaseRef.current;
              savedPlaceForegroundLeaseRef.current = null;
              void runtime.onForeground(lease ?? undefined).then(
                (result) => {
                  if (
                    stopped ||
                    lastAppState !== 'active' ||
                    runtimeRef.current !== runtime ||
                    attemptGeneration !== savedPlaceForegroundAttemptGeneration
                  )
                    return;
                  if (result !== null) setSavedPlaceForegroundResult(result);
                  walkingRoutePermission.foreground(result);
                  setSavedPlacePrincipalEpoch(runtime.getSavedPlacePrincipalEpoch());
                  setPlaceDataEpoch(runtime.getPlaceDataEpoch());
          setNaverVisibility(runtime.getNaverVisibility());
                  setSavedPlaceLibraryRuntimeActive(true);
                },
                () => {
                  if (
                    !stopped &&
                    runtimeRef.current === runtime &&
                    attemptGeneration === savedPlaceForegroundAttemptGeneration
                  )
                    walkingRoutePermission.dispose();
                },
              );
            } else if (initializationFailed) {
              setSavedPlaceLibraryRuntimeActive(true);
            }
          }
        });
        removeAppStateListener = () => appStateSubscription.remove();
        let initialUrl: string | null = null;
        try {
          initialUrl = await Linking.getInitialURL();
        } catch {
          // A failed cold-link read must not block vault/session recovery.
        }
        if (stopped) return;
        acceptLink(initialUrl);
        runtimeRef.current = runtime;
        runtime.sharedEnrichment?.setForeground(lastAppState === 'active');
        runtime.enrichmentIntents?.setForeground(lastAppState === 'active');
        runtime.setReturnHandler(onReturnTarget);
        unsubscribeRuntime = runtime.subscribe(() => {
          walkingRoutePermission.authChanged();
          setState(runtime.getSnapshot());
          setAppleAvailable(runtime.getAppleAvailable());
          setProvider(runtime.getProvider());
          setResidualRecovery(runtime.getResidualSnapshot());
          setSavedPlacePrincipalEpoch(runtime.getSavedPlacePrincipalEpoch());
          setPlaceDataEpoch(runtime.getPlaceDataEpoch());
          setNaverVisibility(runtime.getNaverVisibility());
          setSavedPlaceDetailAuthCleanupMarker(runtime.getSavedPlaceDetailAuthCleanupMarker());
        });
        setState(runtime.getSnapshot());
        setResidualRecovery(runtime.getResidualSnapshot());
        setPlaceDataEpoch(runtime.getPlaceDataEpoch());
          setNaverVisibility(runtime.getNaverVisibility());
        if (lastAppState !== 'active') {
          savedPlaceForegroundLeaseRef.current = runtime.invalidatePrincipalBindings();
          setPrincipalBindingEpoch((current) => current + 1);
          setSavedPlacePrincipalEpoch(runtime.getSavedPlacePrincipalEpoch());
        }
        const bootForegroundAttemptGeneration = savedPlaceForegroundAttemptGeneration;
        removeAppleListener = runtime.subscribeAppleRevocation();
        void runtime.prepareAppleLogin();
        await runtime.boot();
        await drainLinks();
        if (
          !stopped &&
          lastAppState === 'active' &&
          runtimeRef.current === runtime &&
          savedPlaceForegroundAttemptGeneration === bootForegroundAttemptGeneration
        ) {
          setSavedPlacePrincipalEpoch(runtime.getSavedPlacePrincipalEpoch());
          setSavedPlaceLibraryRuntimeActive(true);
          walkingRoutePermission.foreground(null);
        }
      } catch (error) {
        if (!stopped) {
          initializationFailed = true;
          setResidualRecovery(null);
          setState(
            error instanceof NativeAuthConfigViolation
              ? unavailableState
              : {
                  phase: 'retryable-error',
                  reason: 'bootstrap',
                  canRetry: false,
                  retryAt: null,
                },
          );
          if (lastAppState === 'active') setSavedPlaceLibraryRuntimeActive(true);
        }
      }
    };

    void initialize();
    return () => {
      stopped = true;
      queuedLinks.length = 0;
      linkSubscription?.remove?.();
      removeAppStateListener?.();
      removeAppleListener?.();
      unsubscribeRuntime?.();
      ownedRuntime?.setReturnHandler(null);
      ownedRuntime?.cancelRecommendationRequest();
      ownedRuntime?.cancelPreferenceRequest();
      const retired = ownedRuntime?.retireKakaoLoginOwner?.();
      if (retired !== undefined) {
        const barrier = Promise.all([kakaoOwnerRetirement, retired]).then(() => undefined, () => undefined);
        kakaoOwnerRetirement = barrier;
        void barrier.then(() => { if (kakaoOwnerRetirement === barrier) kakaoOwnerRetirement = null; });
      }
      if (runtimeRef.current === ownedRuntime) runtimeRef.current = null;
      walkingRoutePermission.dispose();
    };
  }, [onReturnTarget, runtimeRef, walkingRoutePermission]);

  const call = useCallback(
    async (operation: (runtime: NativeAuthRuntime) => Promise<void>): Promise<void> => {
      const runtime = runtimeRef.current;
      if (runtime !== null) await operation(runtime);
    },
    [],
  );

  const value: NativeAuthContextValue = {
    cancelKakaoLogin: runtimeRef.current?.cancelKakaoLogin,
    loginBrowser: (returnTarget = 'me', presentationGeneration = null) =>
      call((runtime) => runtime.startBrowserLogin(returnTarget, presentationGeneration)),
    placeImagesEnabled: process.env.EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED === '1' && (runtimeRef.current?.getPlaceProfile() !== 'NAVER_V1' || runtimeRef.current?.getNaverDirectEnabled() === true),
    provider,
    appleAvailable,
    loginApple: (returnTarget = 'me', presentationGeneration = null) =>
      call((runtime) => runtime.startAppleLogin(returnTarget, presentationGeneration)),
    currentAccessToken: () => runtimeRef.current?.currentAccessToken() ?? null,
    issueShareIngestionGrant: (installationId, input, signal) =>
      runtimeRef.current?.issueShareIngestionGrant(installationId, input, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    revokeShareIngestionGrant: (installationId, input, signal) =>
      runtimeRef.current?.revokeShareIngestionGrant(installationId, input, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    putExtractionNotificationDevice: (installationId, input, signal) =>
      runtimeRef.current?.putExtractionNotificationDevice(installationId, input, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    deleteExtractionNotificationDevice: (installationId, input, signal) =>
      runtimeRef.current?.deleteExtractionNotificationDevice(installationId, input, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    requestExtractionHistory: (query, signal, owner) =>
      runtimeRef.current?.requestExtractionHistory(query, signal, owner) ??
      Promise.resolve({ kind: 'unavailable' }),
    requestExtractionJobs: (query, signal) =>
      runtimeRef.current?.requestExtractionJobs(query, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    requestExtractionJob: (jobId, signal) =>
      runtimeRef.current?.requestExtractionJob(jobId, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    requestExtractionResult: (jobId, signal) =>
      runtimeRef.current?.requestExtractionResult(jobId, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    requestExtractionJobProgress: (jobId, signal) =>
      runtimeRef.current?.requestExtractionJobProgress(jobId, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    retryExtractionJob: (jobId, input, signal) =>
      runtimeRef.current?.retryExtractionJob(jobId, input, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    dismissExtractionJob: (jobId, signal) =>
      runtimeRef.current?.dismissExtractionJob(jobId, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    requestExtractionNotifications: (query, signal) =>
      runtimeRef.current?.requestExtractionNotifications(query, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    requestExtractionNotificationSummary: (signal) =>
      runtimeRef.current?.requestExtractionNotificationSummary(signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    resolveExtractionNotification: (resumeId, signal) =>
      runtimeRef.current?.resolveExtractionNotification(resumeId, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    resolveRetentionNotification: (owner, locator, signal) =>
      runtimeRef.current?.resolveRetentionNotification(owner, locator, signal) ?? Promise.resolve(null),
    markExtractionNotificationRead: (jobId, revision, signal) =>
      runtimeRef.current?.markExtractionNotificationRead(jobId, revision, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: true }),
    courseOwnerGeneration: runtimeRef.current?.getCourseOwnerGeneration() ?? 0,
    currentCourseOwnerGeneration: () => runtimeRef.current?.getCourseOwnerGeneration() ?? 0,
    requestRecommendationPreference: (request, signal, onDispatched) => runtimeRef.current?.requestRecommendationPreference(request, signal, onDispatched) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestDayRecommendation: (input, signal) => runtimeRef.current?.requestDayRecommendation(input, signal) ?? Promise.resolve({kind: 'auth-required'} as const),
    requestDayItineraryDetail: (id, signal) => runtimeRef.current?.requestDayItineraryDetail(id, signal) ?? Promise.resolve({kind: 'transport', reason: 'unavailable', outcomeUnknown: false} as const),
    mutateDayItinerary: (snapshot, signal, onDispatched) => runtimeRef.current?.mutateDayItinerary(snapshot, signal, onDispatched) ?? Promise.resolve({kind: 'transport', reason: 'unavailable', outcomeUnknown: false} as const),
    requestRecommendation: (input, signal) => runtimeRef.current?.requestRecommendation(input, signal) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestSavedPlaceCourse: (request, signal) =>
      runtimeRef.current?.requestSavedPlaceCourse(request, signal) ??
      Promise.resolve({ kind: 'transport', reason: 'unavailable', outcomeUnknown: false }),
    mutateSavedPlaceCourse: (snapshot, signal, onDispatched) =>
      runtimeRef.current?.mutateSavedPlaceCourse(snapshot, signal, onDispatched) ??
      Promise.resolve({ kind: 'transport', reason: 'unavailable', outcomeUnknown: false }),
    createCourseMutationKey: async () => {
      const runtime = runtimeRef.current;
      if (runtime === null) throw new Error('Native Auth runtime is unavailable');
      return runtime.createCourseMutationKey();
    },
    requestSavedPlaceMapPreview: (request, signal) =>
      runtimeRef.current?.requestSavedPlaceMapPreview(request, signal) ??
      Promise.resolve({ kind: 'failure', reason: 'AUTH' }),
    requestSavedPlaceImages: (cardIds, signal) =>
      runtimeRef.current?.requestSavedPlaceImages(cardIds, signal) ??
      Promise.resolve({ kind: 'unavailable' }),
    requestSavedPlaceWalkingRoute: (cardId, origin, signal) =>
      runtimeRef.current?.requestSavedPlaceWalkingRoute(cardId, origin, signal) ??
      Promise.resolve({ kind: 'auth-handoff' }),
    requestSavedPlaceFavoriteState: (cardId, signal) =>
      runtimeRef.current?.requestSavedPlaceFavoriteState(cardId, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    requestSavedPlaceFavorite: (cardId, revision, favorite, key, signal) =>
      runtimeRef.current?.requestSavedPlaceFavorite(cardId, revision, favorite, key, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    requestSavedPlaceVisitState: (cardId, signal) =>
      runtimeRef.current?.requestSavedPlaceVisitState(cardId, signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    saveNeutralPlaceCards: (body, signal, frozen) => runtimeRef.current?.saveNeutralPlaceCards(body, signal, frozen) ?? Promise.resolve({kind: 'transport'} as const),
    requestMapPlaceSelectionProof: (body, signal) => runtimeRef.current?.requestMapPlaceSelectionProof(body, signal) ?? Promise.resolve({kind: 'transport'} as const),
    requestMapPlaceSearch: (query, signal) =>
      runtimeRef.current?.requestMapPlaceSearch(query, signal) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestMapPlaceSave: (body, key, signal) =>
      runtimeRef.current?.requestMapPlaceSave(body, key, signal) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestLocationVisit: (cardId, body, key, signal) =>
      runtimeRef.current?.requestLocationVisit(cardId, body, key, signal) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestLocationVisitState: (cardId, signal) =>
      runtimeRef.current?.requestLocationVisitState(cardId, signal) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestSavedPlaceVisitRecord: (cardId, key, signal) =>
      runtimeRef.current?.requestSavedPlaceVisitRecord(cardId, key, signal) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestCommunication: (request, signal, owner) => runtimeRef.current?.requestCommunication(request, signal, owner) ?? Promise.resolve({kind:'auth-required'}),
    requestCommunity: (request, signal, owner) =>
      runtimeRef.current?.requestCommunity(request, signal, owner) ?? Promise.resolve({ kind: 'auth-required' }),
    requestPet: (request, signal, owner) =>
      runtimeRef.current?.requestPet(request, signal, owner) ?? Promise.resolve({ kind: 'auth-required' }),
    createSupportMutationKey: () => runtimeRef.current?.createSupportMutationKey() ?? Promise.reject(new Error('Communication unavailable')),
    requestMyHome: (request, signal) =>
      runtimeRef.current?.requestMyHome(request, signal) ??
      Promise.resolve({ kind: 'auth-required' }),
    requestSavedPlaceRecentVisits: (signal) =>
      runtimeRef.current?.requestSavedPlaceRecentVisits(signal) ??
      Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    currentMyHomePrincipalEpoch: () => runtimeRef.current?.getNotificationPrincipalEpoch() ?? 0,
    openCurrentPrivacyPolicy: (owner) =>
      runtimeRef.current?.openCurrentPrivacyPolicy(owner) ?? Promise.resolve('unavailable'),
    state,
    residualRecovery,
    principalBindingEpoch,
    sharedEnrichment: runtimeRef.current?.sharedEnrichment,
    enrichmentIntents: runtimeRef.current?.enrichmentIntents,
    naverImportEnabled: runtimeRef.current?.getNaverImportEnabled?.() ?? false,
    hasNaverImportHandoff: () => runtimeRef.current?.hasNaverImportHandoff?.() ?? Promise.resolve(false),
    consumeNaverImportHandoff: (isEligible, present) =>
      runtimeRef.current?.consumeNaverImportHandoff?.(isEligible, present) ?? Promise.resolve(),
    previewNaverImport: (url, signal) => runtimeRef.current?.previewNaverImport?.(url, signal) ??
      Promise.resolve({ kind: 'inactive' }),
    resolveNaverImport: (itemToken, signal) => runtimeRef.current?.resolveNaverImport?.(itemToken, signal) ??
      Promise.resolve({ kind: 'inactive' }),
    saveNaverImport: (rows, signal) => runtimeRef.current?.saveNaverImport?.(rows, signal) ??
      Promise.resolve({ kind: 'inactive' }),
    queryEnrichmentIntents: (ids, signal) => runtimeRef.current?.queryEnrichmentIntents?.(ids, signal) ??
      Promise.resolve({ kind: 'inactive' }),
    retryEnrichmentIntent: (id, generation, key, signal) => runtimeRef.current?.retryEnrichmentIntent?.(id, generation, key, signal) ??
      Promise.resolve({ kind: 'inactive' }),
    placeProjectionContext: runtimeRef.current?.getPlaceProjectionContext(),
    currentPlaceProjectionContext: () => runtimeRef.current?.getPlaceProjectionContext() ?? '',
    naverVisibility: runtimeRef.current?.getNaverDirectEnabled() ? naverVisibility : undefined,
    currentNaverVisibility: () => runtimeRef.current?.getNaverDirectEnabled() ? runtimeRef.current.getNaverVisibility() : undefined,
    placeProfile: runtimeRef.current?.getPlaceProfile() ?? 'LEGACY_V1',
    placeDataEpoch: runtimeRef.current ? placeDataEpoch : null,
    placeInteractionEpoch: runtimeRef.current?.getPlaceInteractionEpoch() ?? 0,
    currentPlaceInteractionEpoch: () => runtimeRef.current?.getPlaceInteractionEpoch() ?? 0,
    currentPlaceDataEpoch: () => runtimeRef.current?.getPlaceDataEpoch() ?? null,
    placeProducersEnabled: runtimeRef.current?.getPlaceProducersEnabled() ?? false,
    reportPlaceProblem: (code, expectedEpoch) => runtimeRef.current?.reportPlaceProblem(code, expectedEpoch),
    createExtractionJob: (input, signal) => runtimeRef.current?.createExtractionJob(input, signal) ?? Promise.resolve({ kind: 'transport', outcomeUnknown: false }),
    notificationPrincipalEpoch: runtimeRef.current?.getNotificationPrincipalEpoch() ?? 0,
    savedPlacePrincipalEpoch,
    savedPlaceDetailAuthCleanupMarker,
    savedPlaceLibraryAuthMode: projectNativeSavedPlaceLibraryAuthMode(
      state,
      savedPlaceLibraryRuntimeActive,
    ),
    savedPlaceRuntimeActive: savedPlaceLibraryRuntimeActive,
    savedPlaceForegroundResult,
    walkingRoutePermission: walkingRoutePermission.port,
    currentSavedPlacePrincipalEpoch: () =>
      runtimeRef.current?.getSavedPlacePrincipalEpoch() ?? savedPlacePrincipalEpoch,
    savePlaceCards: async (request, signal) => {
      const runtime = runtimeRef.current;
      if (runtime === null) {
        return { kind: 'failure', completion: { kind: 'outcome-unknown' } };
      }
      return runtime.savePlaceCards(request, signal);
    },
    requestSavedPlaceLibrary: (query, alreadyRanAutomaticAuth, signal) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? Promise.resolve({ kind: 'transport', outcomeUnknown: false } as const)
        : runtime.requestSavedPlaceLibrary(query, alreadyRanAutomaticAuth, signal);
    },
    requestSavedPlaceLibraryKeywords: (cardId, alreadyRanAutomaticAuth, signal) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? Promise.resolve({ kind: 'transport', outcomeUnknown: false } as const)
        : runtime.requestSavedPlaceLibraryKeywords(cardId, alreadyRanAutomaticAuth, signal);
    },
    requestSavedPlaceLibraryFavorite: (
      cardId,
      revision,
      favorite,
      idempotencyKey,
      alreadyRanAutomaticAuth,
      signal,
    ) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? Promise.resolve({ kind: 'transport', outcomeUnknown: true } as const)
        : runtime.requestSavedPlaceLibraryFavorite(
            cardId,
            revision,
            favorite,
            idempotencyKey,
            alreadyRanAutomaticAuth,
            signal,
          );
    },
    requestSavedPlaceLibraryRemoval: (
      cardId,
      revision,
      idempotencyKey,
      alreadyRanAutomaticAuth,
      signal,
    ) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? Promise.resolve({ kind: 'transport', outcomeUnknown: true } as const)
        : runtime.requestSavedPlaceLibraryRemoval(
            cardId,
            revision,
            idempotencyKey,
            alreadyRanAutomaticAuth,
            signal,
          );
    },
    createSavedPlaceLibraryIdempotencyKey: async () => {
      const runtime = runtimeRef.current;
      if (runtime === null) throw new Error('Native auth runtime is unavailable');
      return runtime.createSavedPlaceLibraryIdempotencyKey();
    },
    requestSavedPlaceCardDetail: async (path, expectedCanonicalCardId, signal, owner) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? {
            kind: 'auth',
            code: 'AUTH_ACCESS_MISSING',
            retryNotBeforeEpochMs: null,
            principalEpochAfterCleanup: savedPlacePrincipalEpoch,
          }
        : runtime.requestSavedPlaceCardDetail(path, expectedCanonicalCardId, signal, owner);
    },
    confirmSavedPlaceSession: async (expectedPrincipalEpoch) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? 'not-started'
        : runtime.confirmSavedPlaceSession(expectedPrincipalEpoch);
    },
    reloadSavedPlaceSession: async (expectedPrincipalEpoch) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? 'not-started'
        : runtime.reloadSavedPlaceSession(expectedPrincipalEpoch);
    },
    refreshSavedPlaceSession: async (expectedPrincipalEpoch) => {
      const runtime = runtimeRef.current;
      return runtime === null
        ? 'not-started'
        : runtime.refreshSavedPlaceSession(expectedPrincipalEpoch);
    },
    prepareSavedPlacePolicyConsent: async (
      expectedPrincipalEpoch,
      returnTarget,
      presentationGeneration = null,
    ) => {
      const runtime = runtimeRef.current;
      return (
        runtime !== null &&
        runtime.prepareSavedPlacePolicyConsent(
          expectedPrincipalEpoch,
          returnTarget,
          presentationGeneration,
        )
      );
    },
    login: (returnTarget = 'me', presentationGeneration = null) =>
      call((runtime) => runtime.startLogin(returnTarget, presentationGeneration)),
    cancelLoginRecovery: () => call((runtime) => runtime.cancelLoginRecovery()),
    completeSignup: (accepted) => call((runtime) => runtime.completeSignup(accepted)),
    cancelSignup: () => call((runtime) => runtime.cancelSignup()),
    acceptCurrentPolicy: (accepted) => call((runtime) => runtime.acceptCurrentPolicy(accepted)),
    logout: async (scope) => {
      const runtime = runtimeRef.current;
      return runtime === null ? null : runtime.logout(scope);
    },
    prepareWithdrawal: async () => {
      const runtime = runtimeRef.current;
      return runtime === null ? null : runtime.prepareWithdrawal();
    },
    cancelWithdrawalConfirmation: () => runtimeRef.current?.cancelWithdrawalConfirmation() ?? false,
    confirmWithdrawal: (confirmation) => call((runtime) => runtime.confirmWithdrawal(confirmation)),
    retry: () => call((runtime) => runtime.retry()),
    retryResidualCleanup: () => call((runtime) => runtime.retryResidualCleanup()),
    openPolicy: (kind) => call((runtime) => runtime.openPolicy(kind)),
    clearLocalSession: () => call((runtime) => runtime.clearLocalSession()),
  };

  return <NativeAuthContext.Provider value={value}>{children}</NativeAuthContext.Provider>;
}

export function useNativeAuth(): NativeAuthContextValue {
  const value = useContext(NativeAuthContext);
  if (value === null) throw new Error('NativeAuthProvider is required');
  return value;
}

/** Optional capability consumers remain inert without an Auth provider. */
export function useOptionalNativeAuthForPlaceImages() {
  return useContext(NativeAuthContext);
}
