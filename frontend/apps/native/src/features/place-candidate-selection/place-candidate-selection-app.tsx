import { isNativeNaverSelection, nativeExtractionSourceUrl } from '../extraction-jobs/extraction-job-request';
import { parseTikTokPostUrl, parseYoutubeVideoUrl } from '@pinpop/shared';
import {openNativeNaverMap} from '../map';
import {useNeutralSourceSave} from './use-neutral-source-save';
import {IdentityChoiceSheet} from './identity-choice-sheet';
import type { CompletionClientExtractionJob } from '@pinpop/shared';
import type { ClientSourceResolution as SourceEntryResolutionResponse, ClientPlaceRow as PlaceResolutionRowViewModel } from '@pinpop/shared';
import type { NativeExtractionSelection as AnyExtractionJobSelection } from '../extraction-jobs/extraction-job-request';
import {
  AccessibilityInfo,
  AppState,
  InteractionManager,
  Linking,
  Platform,
  View,
} from 'react-native';
import {
  forwardRef,
  useCallback,
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import * as Crypto from 'expo-crypto';
import type { CommitPlaceSelections } from '@pinpop/shared';
import { clientCandidateObservationIds } from '@pinpop/shared';

import {
  NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS,
  createNativePlaceResolutionDevFixtureV3,
  type NativePlaceResolutionDevFixtureId,
} from './dev-fixtures';
import { useNativeAuth } from '../auth';
import { sourceCandidateProofIds, deriveCandidateChoiceCounts } from '@pinpop/shared';
import { ManualSearchSheet } from './manual-search-sheet';
import { useManualPlaceRecovery } from './use-manual-place-recovery';
import { useSourceInformationSave } from './use-source-information-save';
import { SourceInformationChoiceSheet } from './source-information-choice-sheet';
import {
  createPlaceCandidateSelectionPresentation,
  createAsyncPlaceCandidateSelectionPresentation,
  problemCopy,
  RESOLUTION_STATE_COPY,
} from './resolution-model';
import {
  PlaceResolutionRequestError,
  createPlaceResolutionRequestCoordinator,
  isAbortError,
  requestPlaceCandidateResolution,
  resolveNativePlaceResolutionEndpoint,
  validatePlaceResolutionSubmission,
} from './resolution-request';
import {
  createPlaceCandidateSelectionState,
  togglePlaceCandidateSelection,
  type PlaceSelectionState,
} from './selection-state';
import {
  PlaceCandidateSelectionScreen,
  PlaceResolutionFailureScreen,
  PlaceResolutionLoadingScreen,
  UrlEntryBottomSheet,
  isVerifiedKakaoPlaceUrl,
} from './place-candidate-selection-screen';
import {
  NativeSavedPlaceSaveController,
  NativeSavedPlaceSaveRuntimeBridge,
  classifyNativeSavedPlaceSaveAuthEntry,
  projectNativeSavedPlaceSaveAuthBoundary,
} from './saved-place-save-controller';
import { translateText } from '../../components/ui/localization';

type PlaceSessionPhase = 'IDLE' | 'LOADING' | 'RESULT' | 'FAILURE';
type ModalReturnTarget = 'PRIMARY' | 'RESULT';

const IS_NATIVE_DEVELOPMENT = typeof __DEV__ !== 'undefined' && __DEV__;
const NATIVE_API_BASE_URL = process.env.EXPO_PUBLIC_PINPOP_API_BASE_URL;
const NATIVE_PLACE_RESOLUTION_ENDPOINT = resolveNativePlaceResolutionEndpoint(NATIVE_API_BASE_URL);

function readDevelopmentFixtureId(
  value: string | undefined,
): NativePlaceResolutionDevFixtureId | null {
  if (!IS_NATIVE_DEVELOPMENT || value === undefined) {
    return null;
  }
  return NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS.find((fixtureId) => fixtureId === value) ?? null;
}

const DEVELOPMENT_FIXTURE_ID = readDevelopmentFixtureId(
  process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_DEV_FIXTURE,
);

function createAbortError(): Error {
  const error = new Error('Place resolution development fixture was cancelled.');
  error.name = 'AbortError';
  return error;
}

async function loadDevelopmentFixture(
  fixtureId: NativePlaceResolutionDevFixtureId,
  signal: AbortSignal,
): Promise<SourceEntryResolutionResponse> {
  await new Promise<void>((resolve, reject) => {
    if (signal.aborted) {
      reject(createAbortError());
      return;
    }
    const timeout = setTimeout(resolve, 900);
    signal.addEventListener(
      'abort',
      () => {
        clearTimeout(timeout);
        reject(createAbortError());
      },
      { once: true },
    );
  });
  return createNativePlaceResolutionDevFixtureV3(fixtureId, true);
}

export interface PlaceCandidateSelectionSessionHandle {
  abortAndClear(): void;
  openUrlEntry(): void;
  openPreparedResult(result: AnyExtractionJobSelection, onDisplayed?: () => void): void;
}

/** Root adapts external input; this feature owns only the URL-sheet presentation. */
export type PlaceCandidateSharedEntry = Readonly<{
  revision: number;
  /** Recheck the root-owned entry immediately before presenting a captured prop. */
  isCurrent: (owner: number, profile: string | undefined) => boolean;
  input: { kind: 'accepted'; url: string } | { kind: 'rejected'; message: string };
}>;

const TIKTOK_UNAVAILABLE = '현재 TikTok 링크를 가져올 수 없어요.';
const YOUTUBE_UNAVAILABLE = '현재 YouTube 링크를 가져올 수 없어요.';

const SHARED_ENTRY_MESSAGE =
  '공유한 URL을 불러왔습니다. 내용을 확인한 뒤 정보 추출하기를 선택하세요.';
const SHARED_ENTRY_REJECTED_TITLE = '공유한 URL을 사용할 수 없습니다';

export interface PlaceCandidateSelectionAppProps {
  readonly onCardCreated?: () => void;
  readonly onExtractionAccepted?: (entryPoint: 'url_input' | 'incoming_share') => void;
  readonly onResultDisplayed?: (kind: 'ready' | 'partial' | 'no_candidate' | undefined) => void;
  readonly active: boolean;
  readonly pendingSharedEntry?: PlaceCandidateSharedEntry | null;
  readonly onSharedEntryConsumed?: (revision: number) => void;
  readonly onSharedEntryInteraction?: () => void;
  readonly commitSelections?: CommitPlaceSelections;
  readonly loginReturnTarget: 'archive' | 'map' | 'me';
  readonly onAuthLoginRequested: () => void;
  readonly onAuthPolicyRequested: () => void;
  readonly onCancelRequest: () => void;
  readonly onDiscardedRecheckDismissed: () => void;
  readonly onInputProblem: () => void;
  readonly onModalDismissed: () => void;
  readonly onRequestStarted: () => void;
  readonly onReturnToPrimary: () => void;
  readonly onSaveCompleted?: () => void;
  readonly onJobCreated?: (job: CompletionClientExtractionJob, owner: number) => void;
  readonly onPreparedResultInvalidated?: (target: {jobId: string; owner: number; epoch: string} | null) => void;
}

export const PlaceCandidateSelectionApp = forwardRef<
  PlaceCandidateSelectionSessionHandle,
  PlaceCandidateSelectionAppProps
>(function PlaceCandidateSelectionApp(
  {
    active,
    pendingSharedEntry,
    onSharedEntryConsumed,
    onSharedEntryInteraction,
    commitSelections,
    loginReturnTarget,
    onAuthLoginRequested,
    onAuthPolicyRequested,
    onCancelRequest,
    onDiscardedRecheckDismissed,
    onInputProblem,
    onModalDismissed,
    onRequestStarted,
    onReturnToPrimary,
    onSaveCompleted,
    onCardCreated,
    onExtractionAccepted,
    onResultDisplayed,
    onJobCreated,
    onPreparedResultInvalidated,
  },
  ref,
) {
  const auth = useNativeAuth();
  const observation = useRef({ onCardCreated, onExtractionAccepted, onResultDisplayed });
  observation.current = { onCardCreated, onExtractionAccepted, onResultDisplayed };
  const observedResult = useRef<object | null>(null);
  const legacyResultOwner = useRef<number | null>(null);
  const neutralSaveRequestRef = useRef(auth.saveNeutralPlaceCards); neutralSaveRequestRef.current = auth.saveNeutralPlaceCards;
  const mapProofRef = useRef(auth.requestMapPlaceSelectionProof); mapProofRef.current = auth.requestMapPlaceSelectionProof;
  const mapSaveRef = useRef(auth.requestMapPlaceSave); mapSaveRef.current = auth.requestMapPlaceSave;
  const neutralContextRef = useRef<() => import('./recovery-request').RequestContext>(() => ({apiBaseUrl: null, accessToken: null}));
  const createAttempt = useRef<{ owner: number; epoch: string; url: string; outcomeUnknown?: boolean; input: Readonly<{ url: string; clientRequestId: string; deviceRegistrationId: null; completionMode?: 'HYBRID' | 'MANUAL' }> } | null>(null);
  const [saveRuntime] = useState(
    () =>
      new NativeSavedPlaceSaveRuntimeBridge(
        auth.currentSavedPlacePrincipalEpoch,
        auth.savePlaceCards,
      ),
  );
  const [saveController] = useState(
    () =>
      new NativeSavedPlaceSaveController({
        createIdempotencyKey: () => Crypto.randomUUID(),
        currentPrincipalEpoch: saveRuntime.currentPrincipalEpoch,
        now: Date.now,
        neutralContext: () => neutralContextRef.current(),
        requestNeutral: (body, signal, frozen) => neutralSaveRequestRef.current?.(body, signal, frozen) ?? Promise.resolve({kind: 'transport'} as const),
        requestMapProof: (body, signal) => mapProofRef.current?.(body, signal) ?? Promise.resolve({kind: 'transport'} as const),
        requestMapSave: (body, key, signal) => mapSaveRef.current?.(body, key, signal) ?? Promise.resolve({kind: 'transport'} as const),
        request: saveRuntime.request,
        onCardCreated: () => observation.current.onCardCreated?.(),
      }),
  );
  const savePresentation = useSyncExternalStore(
    saveController.subscribe,
    saveController.snapshot,
    saveController.snapshot,
  );
  const saveAuthEntry = classifyNativeSavedPlaceSaveAuthEntry(auth.state);
  const visibleSavePresentation = projectNativeSavedPlaceSaveAuthBoundary(
    savePresentation,
    auth.state,
  );
  useEffect(() => {
    saveRuntime.update(auth.currentSavedPlacePrincipalEpoch, auth.savePlaceCards);
  }, [auth.currentSavedPlacePrincipalEpoch, auth.savePlaceCards, saveRuntime]);
  const [coordinator] = useState(() => createPlaceResolutionRequestCoordinator());
  const [commitAnnouncement, setCommitAnnouncement] = useState('');
  const [draft, setDraft] = useState('');
  const [sharedInput, setSharedInput] = useState(false);
  const sharedInputRef = useRef(false);
  const displayedSharedRevision = useRef<number | null>(null);
  const [sharedNotice, setSharedNotice] = useState<{ message: string; rejected: boolean } | null>(null);
  const [failureMessage, setFailureMessage] = useState<string | null>(null);
  const [failureRetryable, setFailureRetryable] = useState(false);
  const [inlineError, setInlineError] = useState<string | null>(null);
  const [modalOpen, setModalOpen] = useState(false);
  const [modalReturnTarget, setModalReturnTarget] = useState<ModalReturnTarget>('PRIMARY');
  const [phase, setPhase] = useState<PlaceSessionPhase>('IDLE');
  const [response, setResponse] = useState<SourceEntryResolutionResponse | null>(null);
  const [preparedResponse, setPreparedResponse] = useState<AnyExtractionJobSelection | null>(null);
  const preparedPrivateOwnerRef = useRef<number | null>(null);
  const preparedOwnerRef = useRef<number | null>(null);
  const preparedDisplayedRef = useRef<(() => void) | null>(null);
  const visiblePreparedResponse =
    preparedOwnerRef.current === auth.notificationPrincipalEpoch && (!isNativeNaverSelection(preparedResponse) || preparedPrivateOwnerRef.current === auth.savedPlacePrincipalEpoch && preparedResponse.dataEpoch === auth.placeDataEpoch) ? preparedResponse : null;
  const [selections, setSelections] = useState<PlaceSelectionState>({});
  const resultHeadingRef = useRef<View>(null);
  const saveFeedbackRef = useRef<View>(null);
  const restoreFocusAfterDismissRef = useRef(false);
  const discardedRecheckModalRef = useRef(false);
  const sessionGenerationRef = useRef(0);
  const saveAttemptGenerationRef = useRef(0);
  const deliveredSaveGenerationRef = useRef(0);
  const saveHandoffRef = useRef<{
    readonly attemptGeneration: number;
    readonly principalEpoch: number;
    readonly response: SourceEntryResolutionResponse | AnyExtractionJobSelection | null;
    readonly sessionGeneration: number;
  } | null>(null);

  const basePresentation = useMemo(
    () =>
      visiblePreparedResponse !== null
        ? createAsyncPlaceCandidateSelectionPresentation(visiblePreparedResponse, selections)
        : response === null
          ? coordinator.getSubmittedUrl()
            ? {
                view: { state: 'FAILED' as const, retryable: false, countMismatch: null, rows: [] },
                counts: deriveCandidateChoiceCounts([], selections),
                actions: [] as const,
                canCommit: false,
                commitment: {
                  requestId: 'manual-only',
                  normalizedUrl: coordinator.getSubmittedUrl()!,
                  selections: [],
                },
                source: {
                  category: null,
                  contentType: null,
                  placeCount: 0,
                  previewImageUrl: null,
                  region: null,
                  sourcePresentation: { title: null, tags: [] },
                  titleExcerpt: null,
                  sourceUrl: coordinator.getSubmittedUrl()!,
                },
              }
            : null
          : createPlaceCandidateSelectionPresentation(response, selections),
    [visiblePreparedResponse, response, selections, coordinator, phase],
  );
  const candidateSessionIdentity = useMemo(
    () => Object.freeze(Object.create(null)) as object,
    [preparedResponse, response],
  );

  const recoveryGeneration = `${auth.placeProfile}:${auth.savedPlacePrincipalEpoch}:${active}:${auth.savedPlaceRuntimeActive}:${visiblePreparedResponse ? `${visiblePreparedResponse.jobId}:${visiblePreparedResponse.resultRevision}:${nativeExtractionSourceUrl(visiblePreparedResponse)}` : response?.requestId ?? coordinator.getSubmittedUrl() ?? phase}`;
  const recoveryContext = useCallback(
    () => ({ apiBaseUrl: NATIVE_API_BASE_URL ?? null, accessToken: auth.currentAccessToken(), placeProfile: auth.placeProfile, principalEpoch: auth.savedPlacePrincipalEpoch, reportPlaceProblem: auth.reportPlaceProblem,
      ...(visiblePreparedResponse?.schemaVersion === 'extraction-job-selection.tiktok.v1'
        ? {tiktokResult: {jobId: visiblePreparedResponse.jobId, resultRevision: visiblePreparedResponse.resultRevision}} : {}),
      ...(visiblePreparedResponse?.schemaVersion === 'extraction-job-selection.youtube.v1' ? {youtubeResult: true as const} : {}),
      dataEpoch: isNativeNaverSelection(visiblePreparedResponse) ? visiblePreparedResponse.dataEpoch : response?.schemaVersion === 'instagram-place-candidate-resolution.v6' ? response.dataEpoch : null }),
    [auth, visiblePreparedResponse, response],
  );
  neutralContextRef.current = recoveryContext;
  const recovery = useManualPlaceRecovery({
    generation: recoveryGeneration,
    sourceContext: (visiblePreparedResponse?.schemaVersion === 'extraction-job-selection.v2' || isNativeNaverSelection(visiblePreparedResponse))
      ? { jobId: visiblePreparedResponse.jobId, resultRevision: visiblePreparedResponse.resultRevision } : null,
    sourceUrl:
      active && auth.savedPlaceRuntimeActive
        ? (basePresentation?.source.sourceUrl ?? coordinator.getSubmittedUrl())
        : null,
    rows: basePresentation?.view.rows ?? [],
    selections,
    requestContext: recoveryContext,
    mapSearch: auth.requestMapPlaceSearch,
    createRowId: useCallback(() => Crypto.randomUUID(), []),
    onConfirmed: useCallback(
      (rowKey, candidateId) => {
        if (saveController.snapshot().selectionFrozen || saveController.snapshot().busy) return;
        saveController.cancel();
        setSelections((current) => ({ ...current, [rowKey]: candidateId }));
        setPhase('RESULT');
      },
      [saveController],
    ),
  });
  const legacyInformationSave = useSourceInformationSave({
    generation: recoveryGeneration,
    sourceUrl: active && auth.savedPlaceRuntimeActive ? basePresentation?.source.sourceUrl ?? coordinator.getSubmittedUrl() : null,
    rows: recovery.rows, selections, manualSelections: recovery.manualSelections,
    automaticIds: visiblePreparedResponse ? (visiblePreparedResponse.schemaVersion === 'extraction-job-selection.v5' || visiblePreparedResponse.schemaVersion === 'extraction-job-selection.tiktok.v1' || visiblePreparedResponse.schemaVersion === 'extraction-job-selection.youtube.v1' || visiblePreparedResponse.schemaVersion === 'extraction-job-selection.v3') ? {} : clientCandidateObservationIds(visiblePreparedResponse) : response ? clientCandidateObservationIds(response) : {},
    baseSaveProof: (visiblePreparedResponse ?? response)?.saveProof ?? null, requestContext: recoveryContext,
    onSave: useCallback(request => saveController.startMixed(request), [saveController]),
  });
  const neutralInformationSave = useNeutralSourceSave({enabled: auth.placeProfile === 'NAVER_V1', generation: recoveryGeneration,
    sourceUrl: active && auth.savedPlaceRuntimeActive ? basePresentation?.source.sourceUrl ?? coordinator.getSubmittedUrl() : null,
    selectionContext: isNativeNaverSelection(visiblePreparedResponse)
      ? {kind: 'SOURCE_RESULT', jobId: visiblePreparedResponse.jobId, resultRevision: visiblePreparedResponse.resultRevision} : null,
    rows: recovery.rows, selections, manualSelections: recovery.manualSelections,
    baseSaveProof: visiblePreparedResponse?.saveProof ?? null, requestContext: recoveryContext,
    onSave: (request, mapPlaces) => saveController.startNeutral(request, mapPlaces)});
  const informationSave = auth.placeProfile === 'NAVER_V1' ? neutralInformationSave : legacyInformationSave;
  const composing = informationSave.busy;
  const directFind = useCallback((row: PlaceResolutionRowViewModel | null) => {
    if (saveController.snapshot().selectionFrozen || saveController.snapshot().busy) return;
    recovery.open(row);
  }, [recovery.open, saveController]);
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (state) => {
      if (state !== 'active') {
        recovery.close();
        informationSave.cancel();
      }
    });
    return () => subscription.remove();
  }, [recovery.close, informationSave.cancel]);
  const presentation =
    basePresentation === null
      ? null
      : (() => {
          const counts = deriveCandidateChoiceCounts(recovery.rows, selections);
          return {
            ...basePresentation,
            counts,
            canCommit:
              counts.selected > 0 &&
              (basePresentation.canCommit || recovery.manualSelections.length > 0),
            view: {
              ...basePresentation.view,
              rows: recovery.rows,
              state:
                (recovery.manualSelections.length > 0) && counts.selectable > 0
                  ? ('PARTIAL' as const)
                  : basePresentation.view.state,
            },
          };
        })();
  const effectiveSavePresentation = composing
    ? {
        ...visibleSavePresentation,
        busy: true,
        phase: 'saving' as const,
        buttonLabel: '저장 중…' as const,
      }
    : { ...visibleSavePresentation, message: visibleSavePresentation.message ?? informationSave.message ?? (commitAnnouncement || null) };

  const clearSession = useCallback(() => {
    sharedInputRef.current = false;
    setSharedInput(false);
    setSharedNotice(null);
    createAttempt.current = null;
    preparedOwnerRef.current = null; preparedPrivateOwnerRef.current = null;
    preparedDisplayedRef.current = null;
    sessionGenerationRef.current += 1;
    saveHandoffRef.current = null;
    coordinator.invalidate();
    informationSave.invalidate();
    recovery.close();
    saveController.discardForSourceChange();
    setCommitAnnouncement('');
    restoreFocusAfterDismissRef.current = false;
    setDraft('');
    setFailureMessage(null);
    setFailureRetryable(false);
    setInlineError(null);
    setModalOpen(false);
    setModalReturnTarget('PRIMARY');
    setPhase('IDLE');
    setResponse(null);
    setPreparedResponse(null);
    setSelections({});
    discardedRecheckModalRef.current = false;
  }, [coordinator, saveController, recovery.close, informationSave.invalidate]);

  // A prop survives the auth gate's unmounted feature. Acknowledge only after presentation.
  useEffect(() => {
    if (!pendingSharedEntry || displayedSharedRevision.current === pendingSharedEntry.revision ||
        auth.state.phase !== 'authenticated' || auth.residualRecovery != null ||
        !pendingSharedEntry.isCurrent(auth.notificationPrincipalEpoch, auth.placeProfile)) return;
    clearSession();
    displayedSharedRevision.current = pendingSharedEntry.revision;
    sharedInputRef.current = true;
    setSharedInput(true);
    const rejected = pendingSharedEntry.input.kind === 'rejected';
    const message = pendingSharedEntry.input.kind === 'accepted'
      ? SHARED_ENTRY_MESSAGE
      : `${SHARED_ENTRY_REJECTED_TITLE}. ${pendingSharedEntry.input.message}`;
    setSharedNotice({ message, rejected });
    setDraft(pendingSharedEntry.input.kind === 'accepted' ? pendingSharedEntry.input.url : '');
    setModalOpen(true);
    AccessibilityInfo.announceForAccessibility(translateText(message));
    onSharedEntryConsumed?.(pendingSharedEntry.revision);
  }, [pendingSharedEntry, auth.state.phase, auth.notificationPrincipalEpoch, auth.placeProfile, auth.residualRecovery, clearSession, onSharedEntryConsumed]);

  const openUrlEntry = useCallback(() => {
    sharedInputRef.current = false;
    setSharedInput(false);
    setSharedNotice(null);
    discardedRecheckModalRef.current = false;
    const hasVisibleResult = phase === 'RESULT' || phase === 'FAILURE';
    setDraft('');
    setInlineError(null);
    setModalReturnTarget(hasVisibleResult ? 'RESULT' : 'PRIMARY');
    setModalOpen(true);
  }, [phase]);

  const openPreparedResult = useCallback(
    (result: AnyExtractionJobSelection, onDisplayed?: () => void) => {
      createAttempt.current = null;
      preparedOwnerRef.current = auth.notificationPrincipalEpoch; preparedPrivateOwnerRef.current = auth.savedPlacePrincipalEpoch;
      preparedDisplayedRef.current = onDisplayed ?? null;
      sessionGenerationRef.current += 1;
      coordinator.invalidate();
      saveController.discardForSourceChange();
      saveHandoffRef.current = null;
      setCommitAnnouncement('');
      setDraft('');
      setFailureMessage(null);
      setFailureRetryable(false);
      setInlineError(null);
      setModalOpen(false);
      setModalReturnTarget('RESULT');
      setResponse(null);
      setPreparedResponse(result);
      const initial = createAsyncPlaceCandidateSelectionPresentation(result, {});
      setSelections(createPlaceCandidateSelectionState(initial.view.rows, result.places));
      setPhase('RESULT');
      onRequestStarted();
    },
    [auth.notificationPrincipalEpoch, auth.savedPlacePrincipalEpoch, coordinator, onRequestStarted, saveController],
  );

  const restartUrlEntryFromSaveFailure = useCallback(() => {
    coordinator.invalidate();
    saveController.discardForSourceChange();
    discardedRecheckModalRef.current = true;
    restoreFocusAfterDismissRef.current = false;
    setCommitAnnouncement('');
    setDraft('');
    setFailureMessage(null);
    setFailureRetryable(false);
    setInlineError(null);
    setModalReturnTarget('PRIMARY');
    setPhase('IDLE');
    setResponse(null);
    setPreparedResponse(null);
    setSelections({});
    setModalOpen(true);
  }, [coordinator, saveController]);

  useImperativeHandle(
    ref,
    () => ({
      abortAndClear: clearSession,
      openUrlEntry,
      openPreparedResult,
    }),
    [clearSession, openPreparedResult, openUrlEntry],
  );

  useEffect(
    () => () => {
      coordinator.invalidate();
      saveController.discardForSourceChange();
    },
    [coordinator, saveController],
  );

  useEffect(() => {
    saveHandoffRef.current = null;
    saveController.invalidatePrincipal();
  }, [auth.savedPlacePrincipalEpoch, auth.placeDataEpoch, auth.placeProfile, saveController, preparedResponse, response]);

  useEffect(() => {
    if (auth.placeProfile !== 'NAVER_V1') return;
    const preparedInvalid = isNativeNaverSelection(preparedResponse) &&
      (preparedPrivateOwnerRef.current !== auth.savedPlacePrincipalEpoch ||
        preparedOwnerRef.current !== auth.notificationPrincipalEpoch ||
        preparedResponse.dataEpoch !== auth.placeDataEpoch);
    const responseInvalid = response?.schemaVersion === 'instagram-place-candidate-resolution.v6' &&
      response.dataEpoch !== auth.placeDataEpoch;
    if (!preparedInvalid && !responseInvalid) return;
    // Discard all private candidates and save proofs. Only the durable locator may
    // survive a foreground recheck, scoped to the same account and DB generation.
    const target = preparedInvalid && preparedOwnerRef.current === auth.notificationPrincipalEpoch &&
      preparedResponse.dataEpoch === auth.placeDataEpoch
      ? {jobId: preparedResponse.jobId, owner: auth.notificationPrincipalEpoch, epoch: preparedResponse.dataEpoch}
      : null;
    clearSession();
    if (active) onPreparedResultInvalidated?.(target);
  }, [active, auth.savedPlacePrincipalEpoch, auth.notificationPrincipalEpoch, auth.placeDataEpoch,
    auth.placeProfile, saveController, clearSession, onPreparedResultInvalidated, preparedResponse, response]);

  useEffect(() => {
    if (
      preparedOwnerRef.current !== null &&
      preparedOwnerRef.current !== auth.notificationPrincipalEpoch
    )
      clearSession();
  }, [auth.notificationPrincipalEpoch, clearSession]);

  useEffect(() => {
    if (!active || phase !== 'RESULT' || visiblePreparedResponse === null || presentation === null)
      return;
    const displayed = preparedDisplayedRef.current;
    preparedDisplayedRef.current = null;
    displayed?.();
  }, [active, phase, presentation, visiblePreparedResponse]);

  useEffect(() => {
    const source = visiblePreparedResponse ?? response;
    if (!active || phase !== 'RESULT' || !source || !basePresentation ||
      !auth.savedPlaceRuntimeActive || DEVELOPMENT_FIXTURE_ID !== null || commitSelections ||
      observedResult.current === source ||
      (!visiblePreparedResponse && legacyResultOwner.current !== auth.currentSavedPlacePrincipalEpoch())) return;
    observedResult.current = source;
    const state = basePresentation.view.state;
    const kind = state === 'READY' ? 'ready' : state === 'PARTIAL' ? 'partial'
      : state === 'NO_PLACES' ? 'no_candidate' : undefined;
    try { observation.current.onResultDisplayed?.(kind); } catch { /* Keep result presentation independent. */ }
  }, [active, phase, visiblePreparedResponse, response, basePresentation, auth, commitSelections]);

  useEffect(() => {
    if (savePresentation.phase !== 'retryable-failed' || savePresentation.action !== null) return;
    const timer = globalThis.setInterval(() => saveController.refreshTimeGate(), 1_000);
    return () => globalThis.clearInterval(timer);
  }, [saveController, savePresentation.action, savePresentation.phase]);

  useEffect(() => {
    if (visibleSavePresentation.message === null) return;
    AccessibilityInfo.announceForAccessibility(translateText(visibleSavePresentation.message));
    const task = InteractionManager.runAfterInteractions(() => {
      if (saveFeedbackRef.current !== null) {
        AccessibilityInfo.sendAccessibilityEvent(saveFeedbackRef.current, 'focus');
      }
    });
    return () => task.cancel();
  }, [visibleSavePresentation.message]);

  useEffect(() => {
    const announcement = commitAnnouncement || informationSave.message;
    if (announcement) AccessibilityInfo.announceForAccessibility(translateText(announcement));
  }, [commitAnnouncement, informationSave.message]);

  useEffect(() => {
    if (!active || !auth.savedPlaceRuntimeActive) {
      saveHandoffRef.current = null;
      saveController.discardForSourceChange();
    }
  }, [active, auth.savedPlaceRuntimeActive, saveController]);

  useEffect(() => {
    if (phase === 'LOADING') {
      const copy = RESOLUTION_STATE_COPY.LOADING;
      AccessibilityInfo.announceForAccessibility(`${translateText(copy.title)}. ${translateText(copy.message)}`);
    }
  }, [phase]);

  useEffect(() => {
    if (
      active &&
      (phase === 'RESULT' || phase === 'FAILURE') &&
      resultHeadingRef.current !== null
    ) {
      AccessibilityInfo.sendAccessibilityEvent(resultHeadingRef.current, 'focus');
    }
  }, [active, phase]);

  const executeRequest = useCallback(
    async (submittedUrl: string) => {
      sessionGenerationRef.current += 1;
      saveHandoffRef.current = null;
      saveController.discardForSourceChange();
      discardedRecheckModalRef.current = false;
      const tiktok = parseTikTokPostUrl(submittedUrl.trim());
      const youtube = parseYoutubeVideoUrl(submittedUrl.trim());
      if ((tiktok !== null || youtube !== null) && (auth.placeProfile !== 'NAVER_V1' || !auth.placeProducersEnabled)) {
        setInlineError(youtube ? YOUTUBE_UNAVAILABLE : TIKTOK_UNAVAILABLE);
        return;
      }
      const lease = coordinator.begin(tiktok?.normalizedUrl ?? (youtube ? submittedUrl.trim() : submittedUrl));
      const principalEpoch = auth.currentSavedPlacePrincipalEpoch();
      const entryPoint = sharedInputRef.current ? 'incoming_share' : 'url_input';
      restoreFocusAfterDismissRef.current = false;
      setFailureMessage(null);
      setFailureRetryable(false);
      setCommitAnnouncement('');
      setInlineError(null);
      setModalOpen(false);
      setPhase('LOADING');
      setResponse(null);
      setPreparedResponse(null);
      setSelections({});
      onRequestStarted();

      try {
        if (auth.placeProfile === 'NAVER_V1') {
          if (!auth.placeProducersEnabled || !auth.createExtractionJob || !onJobCreated) {
            setFailureMessage('새 추출 요청이 비활성화되어 있어요. 기존 결과는 알림 목록에서 확인해 주세요.'); setFailureRetryable(false); setPhase('FAILURE'); return;
          }
          const owner = auth.notificationPrincipalEpoch;
          let epoch = auth.currentPlaceDataEpoch?.() ?? auth.placeDataEpoch ?? null;
          if (epoch === null) {
            const page = await auth.requestExtractionJobs({ limit: 1 }, lease.signal);
            if (lease.signal.aborted || !coordinator.canCommit(lease.token) || auth.currentSavedPlacePrincipalEpoch() !== principalEpoch) return;
            if (page.kind !== 'success' || (page.value.schemaVersion !== 'extraction-job-list.v2' && page.value.schemaVersion !== 'extraction-job-list.v3')) {
              setFailureMessage('장소 조회 상태를 확인하지 못했어요. 다시 확인해 주세요.'); setFailureRetryable(true); setPhase('FAILURE'); return;
            }
            epoch = page.value.dataEpoch;
          }
          let attempt = createAttempt.current;
          if (attempt && (attempt.owner !== owner || attempt.epoch !== epoch)) { createAttempt.current = null; attempt = null; }
          if (attempt && attempt.url !== lease.submittedUrl) {
            setFailureMessage('이전 요청의 접수 여부를 먼저 확인해 주세요. 같은 URL로 다시 확인할 수 있어요.'); setFailureRetryable(false); setPhase('FAILURE'); return;
          }
          if (!attempt) {
            attempt = { owner, epoch, url: lease.submittedUrl, input: Object.freeze({ url: lease.submittedUrl, clientRequestId: Crypto.randomUUID(), deviceRegistrationId: null, completionMode: 'HYBRID' as const }) };
            createAttempt.current = attempt;
          }
          if (attempt.input.completionMode === undefined) {
            attempt = {...attempt, input: Object.freeze({...attempt.input, completionMode: 'MANUAL' as const})};
            createAttempt.current = attempt;
          }
          const created = await auth.createExtractionJob(attempt.input, lease.signal);
          const outcomeUnknown = created.kind === 'invalid-response' || created.kind === 'transport' && created.outcomeUnknown;
          const tiktokUnavailable = tiktok !== null &&
            (created.kind === 'producer-disabled' || created.kind === 'problem' && created.problem.code === 'TIKTOK_ADMISSION_DISABLED');
          const youtubeUnavailable = youtube !== null &&
            (created.kind === 'producer-disabled' || created.kind === 'problem' && created.problem.code === 'FEATURE_UNAVAILABLE');
          if (createAttempt.current === attempt) {
            createAttempt.current = outcomeUnknown ? {...attempt, outcomeUnknown: true}
              : (tiktokUnavailable || youtubeUnavailable) && attempt.outcomeUnknown ? attempt : null;
          }
          if (lease.signal.aborted || !coordinator.canCommit(lease.token) || auth.currentSavedPlacePrincipalEpoch() !== principalEpoch) return;
          if (tiktokUnavailable || youtubeUnavailable) {
            setPhase('IDLE');
            setInlineError(youtubeUnavailable ? YOUTUBE_UNAVAILABLE : TIKTOK_UNAVAILABLE);
            setModalOpen(true);
            return;
          }
          if (created.kind === 'success' && (created.value.schemaVersion === 'extraction-job.v2' || created.value.schemaVersion === 'extraction-job.v3') && created.value.dataEpoch === epoch) {
            try { observation.current.onExtractionAccepted?.(entryPoint); } catch { /* Keep accepted extraction independent. */ }
            onJobCreated(created.value, owner); setPhase('IDLE'); return;
          }
          setFailureMessage(outcomeUnknown ? '요청의 접수 여부를 확인하지 못했어요. 다시 확인하면 같은 요청으로 접수 상태를 확인해요.' : '추출 요청을 접수하지 못했어요. 현재 상태를 확인한 뒤 다시 시도해 주세요.');
          setFailureRetryable(outcomeUnknown || created.kind === 'transport' || created.kind === 'problem' && created.problem.retryable); setPhase('FAILURE'); return;
        }
        const nextResponse =
          DEVELOPMENT_FIXTURE_ID === null
            ? await requestPlaceCandidateResolution(
                lease.submittedUrl,
                lease.signal,
                NATIVE_API_BASE_URL ?? null,
                fetch,
                auth.currentAccessToken(),
              )
            : await loadDevelopmentFixture(DEVELOPMENT_FIXTURE_ID, lease.signal);
        const requestIsCurrent = coordinator.canCommit(lease.token);
        if (auth.currentSavedPlacePrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearSession();
          return;
        }
        if (!requestIsCurrent) {
          return;
        }
        const initialPresentation = createPlaceCandidateSelectionPresentation(nextResponse, {});
        setSelections(createPlaceCandidateSelectionState(initialPresentation.view.rows, nextResponse.places));
        setResponse(nextResponse);
        legacyResultOwner.current = principalEpoch;
        if (DEVELOPMENT_FIXTURE_ID === null) {
          try { observation.current.onExtractionAccepted?.(entryPoint); } catch { /* Keep extraction independent. */ }
        }
        setPreparedResponse(null);
        setPhase('RESULT');
      } catch (error) {
        const requestIsCurrent = coordinator.canCommit(lease.token);
        if (auth.currentSavedPlacePrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearSession();
          return;
        }
        if (isAbortError(error) || !requestIsCurrent) {
          return;
        }
        if (error instanceof PlaceResolutionRequestError && error.kind === 'INPUT') {
          setPhase('IDLE');
          setModalReturnTarget('PRIMARY');
          setInlineError(problemCopy(error.displayKey));
          setModalOpen(true);
          onInputProblem();
          return;
        }
        const displayKey =
          error instanceof PlaceResolutionRequestError ? error.displayKey : 'UNKNOWN_DIAGNOSTIC';
        setFailureMessage(problemCopy(displayKey));
        setFailureRetryable(error instanceof PlaceResolutionRequestError && error.retryable);
        setPhase('FAILURE');
      }
    },
    [auth, coordinator, onInputProblem, onRequestStarted, onJobCreated, saveController],
  );

  const changeDraft = useCallback((value: string) => {
    onSharedEntryInteraction?.();
    setSharedNotice(null);
    setInlineError(null);
    setDraft(value);
  }, [onSharedEntryInteraction]);

  const submitDraft = useCallback(() => {
    onSharedEntryInteraction?.();
    setSharedNotice(null);
    try {
      validatePlaceResolutionSubmission(draft);
      if (DEVELOPMENT_FIXTURE_ID === null && NATIVE_PLACE_RESOLUTION_ENDPOINT === null) {
        throw new PlaceResolutionRequestError('MISSING_CONFIGURATION', 'DISABLED');
      }
    } catch (error) {
      const displayKey =
        error instanceof PlaceResolutionRequestError ? error.displayKey : 'UNKNOWN_DIAGNOSTIC';
      setInlineError(problemCopy(displayKey));
      return;
    }
    void executeRequest(draft);
  }, [draft, executeRequest, onSharedEntryInteraction]);

  const dismissModal = useCallback(() => {
    onSharedEntryInteraction?.();
    if (sharedInputRef.current) {
      clearSession();
      onReturnToPrimary();
      return;
    }
    restoreFocusAfterDismissRef.current = modalReturnTarget === 'PRIMARY';
    setDraft('');
    setInlineError(null);
    setModalOpen(false);
    if (modalReturnTarget === 'PRIMARY') {
      coordinator.invalidate();
      setFailureMessage(null);
      setPhase('IDLE');
      setResponse(null);
      setPreparedResponse(null);
      setSelections({});
    }
    const discardedRecheck = discardedRecheckModalRef.current;
    discardedRecheckModalRef.current = false;
    if (discardedRecheck) {
      onDiscardedRecheckDismissed();
      return;
    }
    if (Platform.OS !== 'ios') {
      InteractionManager.runAfterInteractions(() => {
        if (restoreFocusAfterDismissRef.current) {
          restoreFocusAfterDismissRef.current = false;
          onModalDismissed();
        }
      });
    }
  }, [coordinator, modalReturnTarget, onDiscardedRecheckDismissed, onModalDismissed, onSharedEntryInteraction, clearSession, onReturnToPrimary]);

  const finishModalDismiss = useCallback(() => {
    if (restoreFocusAfterDismissRef.current) {
      restoreFocusAfterDismissRef.current = false;
      onModalDismissed();
    }
  }, [onModalDismissed]);

  const cancelRequest = useCallback(() => {
    clearSession();
    onCancelRequest();
  }, [clearSession, onCancelRequest]);

  const returnToPrimary = useCallback(() => {
    clearSession();
    onReturnToPrimary();
  }, [clearSession, onReturnToPrimary]);

  const retryRequest = useCallback(() => {
    saveController.cancel();
    const submittedUrl = coordinator.getSubmittedUrl();
    if (submittedUrl !== null) {
      void executeRequest(submittedUrl);
    }
  }, [coordinator, executeRequest, saveController]);

  const toggleCandidate = useCallback(
    (placeContextId: string, candidateId: string) => {
      if (
        presentation === null ||
        composing ||
        saveController.snapshot().busy ||
        saveController.snapshot().selectionFrozen ||
        saveController.snapshot().phase === 'succeeded' ||
        saveController.snapshot().phase === 'terminal-failed'
      ) {
        return;
      }
      saveController.cancel();
      setCommitAnnouncement('');
      setSelections((current) =>
        togglePlaceCandidateSelection(presentation.view.rows, current, placeContextId, candidateId),
      );
    },
    [presentation, composing, saveController, savePresentation.busy, savePresentation.phase],
  );

  const commit = useCallback(() => {
    if (
      presentation === null ||
      !presentation.canCommit ||
      composing ||
      savePresentation.phase !== 'idle'
    ) {
      return;
    }
    if (commitSelections !== undefined) {
      commitSelections(presentation.commitment);
      AccessibilityInfo.announceForAccessibility(
        translateText('선택을 확정했습니다. 현재 결과 화면을 유지합니다.'),
      );
      return;
    }
    if (saveAuthEntry === 'blocked') {
      setCommitAnnouncement('로그인 상태를 확인할 수 없어 장소를 저장할 수 없어요.');
      return;
    }
    if (saveAuthEntry === 'policy') {
      setCommitAnnouncement('장소를 저장하려면 최신 약관 확인이 필요해요.');
      const epoch = auth.currentSavedPlacePrincipalEpoch();
      onAuthPolicyRequested();
      void auth.prepareSavedPlacePolicyConsent(epoch, loginReturnTarget);
      return;
    }
    if (saveAuthEntry === 'login') {
      setCommitAnnouncement('장소를 저장하려면 로그인이 필요해요.');
      onAuthLoginRequested();
      void auth.login(loginReturnTarget);
      return;
    }
    const saveSource = preparedResponse ?? response;
    if (saveSource !== null || recovery.manualSelections.length > 0) {
      setCommitAnnouncement('');
      const attemptGeneration = saveAttemptGenerationRef.current + 1;
      saveAttemptGenerationRef.current = attemptGeneration;
      saveHandoffRef.current = {
        attemptGeneration,
        principalEpoch: auth.currentSavedPlacePrincipalEpoch(),
        response: saveSource,
        sessionGeneration: sessionGenerationRef.current,
      };
      if (recovery.manualSelections.length === 0 && preparedResponse?.schemaVersion === 'extraction-job-selection.v1')
        saveController.startPrepared(preparedResponse, presentation.commitment);
      else if (recovery.manualSelections.length === 0 && !preparedResponse && response?.schemaVersion === 'instagram-place-candidate-resolution.v3')
        saveController.start(response, presentation.commitment);
      else void informationSave.begin();
    }
  }, [
    auth,
    commitSelections,
    loginReturnTarget,
    onAuthLoginRequested,
    onAuthPolicyRequested,
    presentation,
    preparedResponse,
    response,
    saveAuthEntry,
    saveController,
    savePresentation.phase,
    composing,
    recovery.manualSelections,
    recovery.rows,
    recoveryGeneration,
    informationSave.begin,
    recoveryContext,
    selections,
  ]);

  useEffect(() => {
    const handoff = saveHandoffRef.current;
    if (
      onSaveCompleted === undefined ||
      commitSelections !== undefined ||
      !active ||
      phase !== 'RESULT' ||
      (response === null && preparedResponse === null && recovery.manualSelections.length === 0) ||
      savePresentation.phase !== 'succeeded' ||
      savePresentation.outcomeCounts === null ||
      handoff === null ||
      deliveredSaveGenerationRef.current === handoff.attemptGeneration ||
      handoff.response !== (preparedResponse ?? response) ||
      handoff.sessionGeneration !== sessionGenerationRef.current ||
      handoff.principalEpoch !== auth.currentSavedPlacePrincipalEpoch() ||
      !auth.savedPlaceRuntimeActive
    ) {
      return;
    }
    deliveredSaveGenerationRef.current = handoff.attemptGeneration;
    const counts = savePresentation.outcomeCounts;
    AccessibilityInfo.announceForAccessibility(
      translateText(`장소 ${counts.total}곳을 저장했어요. 새 카드 ${counts.created}곳, 출처 추가 ${counts.sourceAttached}곳, 이미 저장됨 ${counts.alreadySaved}곳이에요.`),
    );
    clearSession();
    onSaveCompleted();
  }, [
    active,
    auth,
    clearSession,
    commitSelections,
    onSaveCompleted,
    phase,
    response,
    preparedResponse,
    savePresentation.outcomeCounts,
    savePresentation.phase,
  ]);

  const handleSaveAction = useCallback(() => {
    if (savePresentation.action === 'compare-again') {
      informationSave.invalidate(); saveController.cancel(); setCommitAnnouncement('선택 완료를 눌러 최신 정보를 다시 비교해 주세요.');
    } else if (savePresentation.action === 'retry') {
      saveController.retry();
    } else if (savePresentation.action === 'login') {
      saveController.cancel();
      onAuthLoginRequested();
      void auth.login(loginReturnTarget);
    } else if (savePresentation.action === 'policy') {
      const epoch = auth.currentSavedPlacePrincipalEpoch();
      saveController.cancel();
      onAuthPolicyRequested();
      void auth.prepareSavedPlacePolicyConsent(epoch, loginReturnTarget);
    } else if (savePresentation.action === 'confirm' || savePresentation.action === 'reload') {
      const step =
        savePresentation.action === 'confirm' ? 'confirm-session' : 'reload-session-once';
      const lease = saveController.beginRequiredAuthStep(step);
      if (lease === null) return;
      const operation =
        step === 'confirm-session'
          ? auth.confirmSavedPlaceSession(lease.principalEpoch)
          : auth.reloadSavedPlaceSession(lease.principalEpoch);
      void operation.then((result) => {
        if (result === 'completed') saveController.completeRequiredAuthStep(lease);
        else if (result === 'not-started') saveController.cancelRequiredAuthStep(lease);
        else saveController.exhaustRequiredAuthStep(lease);
      });
    } else if (savePresentation.action === 'recheck') {
      restartUrlEntryFromSaveFailure();
    }
  }, [
    auth,
    loginReturnTarget,
    onAuthLoginRequested,
    onAuthPolicyRequested,
    restartUrlEntryFromSaveFailure,
    saveController,
    savePresentation.action,
    informationSave.invalidate,
  ]);

  const openProviderLink = useCallback(async (placeUrl: string) => {
    if (auth.placeProfile === 'NAVER_V1') {
      const candidate = recovery.rows.flatMap(row => row.candidates).find(value => value.provider === 'NAVER' && value.placeUrl === placeUrl);
      if (!candidate || !('neutral' in candidate)) return;
      const owner = auth.savedPlacePrincipalEpoch;
      await openNativeNaverMap({action: candidate.neutral.mapAction, name: candidate.providerPlaceName, address: candidate.displayAddress,         isCurrent: () => active && AppState.currentState === 'active' && auth.currentSavedPlacePrincipalEpoch() === owner, canOpen: url => Linking.canOpenURL(url), open: url => Linking.openURL(url)}).catch(() => AccessibilityInfo.announceForAccessibility(translateText('지도 링크를 열지 못했어요.'))); return;
    }
    if (!isVerifiedKakaoPlaceUrl(placeUrl)) {
      AccessibilityInfo.announceForAccessibility(translateText('Kakao 장소 링크를 안전하게 열지 못했습니다.'));
      return;
    }
    try {
      await Linking.openURL(placeUrl);
    } catch {
      AccessibilityInfo.announceForAccessibility(translateText('Kakao 장소 링크를 열지 못했습니다.'));
    }
  }, [auth, active, recovery.rows]);

  return (
    <>
      <UrlEntryBottomSheet
        acceptsTikTok={auth.placeProfile === 'NAVER_V1'}
        draft={draft}
        inlineError={inlineError}
        visible={modalOpen}
        sharedInput={sharedInput}
        sharedNotice={sharedNotice}
        onChangeDraft={changeDraft}
        onDismiss={dismissModal}
        onDismissed={finishModalDismiss}
        onSubmit={submitDraft}
      />
      {!active ? null : phase === 'LOADING' ? (
        <PlaceResolutionLoadingScreen onCancel={cancelRequest} />
      ) : phase === 'RESULT' && presentation?.view.state === 'FAILED' ? (
        <PlaceResolutionFailureScreen
          canRetry={presentation.actions.includes('RETRY')}
          onDirectFind={() => recovery.open(null)}
          headingRef={resultHeadingRef}
          message={RESOLUTION_STATE_COPY.FAILED.message}
          onOpenUrlModal={openUrlEntry}
          onRetry={retryRequest}
          onReturnToPrimary={returnToPrimary}
        />
      ) : phase === 'RESULT' && presentation !== null ? (
        <PlaceCandidateSelectionScreen
          headingRef={resultHeadingRef}
          principalEpoch={auth.savedPlacePrincipalEpoch}
          presentation={presentation}
          saveFeedbackRef={saveFeedbackRef}
          savePresentation={effectiveSavePresentation}
          selections={selections}
          sessionIdentity={candidateSessionIdentity}
          summary={presentation.source}
          onCommit={commit}
          onOpenProviderLink={(placeUrl) => {
            void openProviderLink(placeUrl);
          }}
          onOpenUrlModal={openUrlEntry}
          onRetry={retryRequest}
          onSaveAction={handleSaveAction}
          onReturnToPrimary={returnToPrimary}
          onToggle={toggleCandidate}
          onDirectFind={directFind}
        />
      ) : phase === 'FAILURE' && failureMessage !== null ? (
        <PlaceResolutionFailureScreen
          canRetry={failureRetryable}
          onDirectFind={() => recovery.open(null)}
          headingRef={resultHeadingRef}
          message={failureMessage}
          onOpenUrlModal={openUrlEntry}
          onRetry={retryRequest}
          onReturnToPrimary={returnToPrimary}
        />
      ) : null}

      {neutralInformationSave.identity && <IdentityChoiceSheet candidate={neutralInformationSave.identity} onChoose={neutralInformationSave.chooseIdentity} onClose={neutralInformationSave.cancel} />}
      {informationSave.comparison && <SourceInformationChoiceSheet {...informationSave.comparison}
        onSelect={informationSave.select} onApply={informationSave.apply} onApplyAllIncoming={informationSave.applyAllIncoming} onClose={informationSave.cancel} />}
      {recovery.draft && (
        <ManualSearchSheet
          placeProfile={auth.placeProfile}
          sourceContextAvailable={(visiblePreparedResponse?.schemaVersion === 'extraction-job-selection.v2' || isNativeNaverSelection(visiblePreparedResponse)) && basePresentation?.view.rows.some(row => row.placeContextId === recovery.draft?.rowKey)}
          draft={recovery.draft}
          addressHint={recovery.addressHint}
          region={recovery.region}
          onClearRegion={recovery.clearRegion}
          onEditRegion={recovery.editRegion}
          replacing={recovery.replacing}
          message={recovery.message}
          onEvent={recovery.event}
          onSearch={recovery.search}
          onApply={recovery.apply}
          onClose={recovery.close}
        />
      )}
    </>
  );
});
