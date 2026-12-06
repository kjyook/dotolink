'use client';

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
} from 'react';
import type {
  MentorDemoMapPinPresentation,
  MentorDemoMapSelectionState,
  SourceEntryResolutionResponse,
} from '@pinpop/shared';

import { useAuth } from '../auth';
import {
  deriveCandidateChoiceCounts,
  effectivePlaceProfile,
  sourceCandidateProofIds,
} from '@pinpop/shared';
import { ManualSearchSheet } from './manual-search-sheet';
import { useManualPlaceRecovery } from './use-manual-place-recovery';
import { useSourceInformationSave } from './use-source-information-save';
import { SourceInformationChoiceSheet } from './source-information-choice-sheet';
import type { PlaceResolutionRowViewModel } from '@pinpop/shared';
import {
  PlaceResolutionRequestError,
  createPlaceResolutionRequestCoordinator,
  isAbortError,
  requestPlaceCandidateResolution,
  validatePlaceResolutionSubmission,
} from './resolution-request';
import {
  RESOLUTION_STATE_COPY,
  createPlaceCandidateSelectionPresentation,
  problemCopy,
} from './selection-model';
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
  createPlaceResolutionSourceSummary,
} from './place-candidate-selection-screen';
import {
  SavedPlaceSaveController,
  SavedPlaceSaveRuntimeBridge,
  classifySavedPlaceSaveAuthEntry,
  projectSavedPlaceSaveAuthBoundary,
} from './saved-place-save-controller';
import { MentorDemoPlaceCandidateScreen } from './mentor-demo-place-candidate-screen';
import { NaverJobResult } from './naver-job-result';
import { naverJobErrorCopy, naverJobStatusLabel, useNaverExtractionJobs } from './use-naver-extraction-jobs';

const NAVER_JOBS_ENABLED = effectivePlaceProfile(
  process.env.NEXT_PUBLIC_PINPOP_PLACE_PROFILE,
  process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED,
) === 'NAVER_V1';

type PlaceSessionPhase = 'IDLE' | 'LOADING' | 'RESULT' | 'FAILURE';

export interface PlaceCandidateSelectionAppProps {
  readonly children: ReactNode;
  readonly resolutionVisible?: boolean;
  readonly onCancelRequest: () => void;
  readonly onDiscardedRecheckDismissed: () => void;
  readonly onInputProblem: () => void;
  readonly onModalDismissed: () => void;
  readonly onModalOpened: () => void;
  readonly onRequestStarted: () => void;
  readonly onMentorMapReturn: () => void;
  readonly onReturnToPrimary: () => void;
  readonly onSaveCompleted: () => void;
}

export interface WebMentorDemoCandidateEntry {
  readonly pin: MentorDemoMapPinPresentation;
  readonly thumbnailUrl: string;
  readonly placeholderUrl: string;
}

export interface PlaceCandidateSelectionSession {
  readonly hasActiveFlow: boolean;
  readonly modalOpen: boolean;
  readonly mentorSelection: MentorDemoMapSelectionState;
  readonly phase: PlaceSessionPhase;
  abortAndClear(): void;
  consumeMentorMapReturnFocus(): void;
  dismissMentorCandidateFromHistory(): void;
  dismissUrlEntryFromHistory(): void;
  openMentorDemoCandidate(entry: WebMentorDemoCandidateEntry): void;
  openUrlEntry(): void;
}

const PlaceCandidateSelectionContext = createContext<PlaceCandidateSelectionSession | null>(null);

export function usePlaceCandidateSelectionSession(): PlaceCandidateSelectionSession {
  const session = useContext(PlaceCandidateSelectionContext);
  if (session === null) {
    throw new Error('Place candidate selection session is not mounted.');
  }
  return session;
}

export function PlaceCandidateSelectionApp({
  children,
  resolutionVisible = true,
  onCancelRequest,
  onDiscardedRecheckDismissed,
  onInputProblem,
  onModalDismissed,
  onModalOpened,
  onRequestStarted,
  onMentorMapReturn,
  onReturnToPrimary,
  onSaveCompleted,
}: PlaceCandidateSelectionAppProps) {
  const auth = useAuth();
  const comparisonReturnFocus = useRef<HTMLElement | null>(null);
  const [saveRuntime] = useState(
    () => new SavedPlaceSaveRuntimeBridge(auth.currentPrincipalEpoch, auth.savePlaceCards),
  );
  const [saveController] = useState(
    () =>
      new SavedPlaceSaveController({
        createIdempotencyKey: () => crypto.randomUUID(),
        currentPrincipalEpoch: saveRuntime.currentPrincipalEpoch,
        now: () => Date.now(),
        request: saveRuntime.request,
      }),
  );
  const savePresentation = useSyncExternalStore(
    saveController.subscribe,
    saveController.snapshot,
    saveController.snapshot,
  );
  const saveAuthEntry = classifySavedPlaceSaveAuthEntry(auth.state);
  const visibleSavePresentation = projectSavedPlaceSaveAuthBoundary(savePresentation, auth.state);
  useEffect(() => {
    saveRuntime.update(auth.currentPrincipalEpoch, auth.savePlaceCards);
  }, [auth.currentPrincipalEpoch, auth.savePlaceCards, saveRuntime]);
  const [coordinator] = useState(() => createPlaceResolutionRequestCoordinator());
  const [commitAnnouncement, setCommitAnnouncement] = useState('');
  const [draft, setDraft] = useState('');
  const [failureMessage, setFailureMessage] = useState<string | null>(null);
  const [failureRetryable, setFailureRetryable] = useState(false);
  const [inlineError, setInlineError] = useState<string | null>(null);
  const [modalOpen, setModalOpen] = useState(false);
  const [mentorCandidate, setMentorCandidate] = useState<WebMentorDemoCandidateEntry | null>(null);
  const [mentorSelection, setMentorSelection] = useState<MentorDemoMapSelectionState>({
    kind: 'map',
    selectedPinId: null,
    returnFocusPinId: null,
  });
  const [phase, setPhase] = useState<PlaceSessionPhase>('IDLE');
  const [response, setResponse] = useState<SourceEntryResolutionResponse | null>(null);
  const [selections, setSelections] = useState<PlaceSelectionState>({});
  const {
    view: naverView, recent: recentJobs, begin: beginNaverJob, clear: clearNaverJobs,
    confirm: confirmNaverJob, openRecent: openNaverJob, prepareRecent, isCurrentResult, acceptEpoch, invalidateEpoch,
  } = useNaverExtractionJobs(NAVER_JOBS_ENABLED, modalOpen, resolutionVisible);
  const displayedPhase = naverView.kind === 'idle' ? phase : naverView.kind === 'error' ? 'FAILURE'
    : naverView.kind === 'result' ? 'RESULT' : 'LOADING';
  const inputRef = useRef<HTMLInputElement>(null);
  const resultHeadingRef = useRef<HTMLHeadingElement | null>(null);
  const pendingResultFocusRef = useRef(false);
  const modalOpenedWithResultRef = useRef(false);
  const discardedRecheckModalRef = useRef(false);
  const originFocusRef = useRef<HTMLElement | null>(null);

  const submittedSourceUrl = coordinator.getSubmittedUrl();
  const basePresentation = useMemo(
    () =>
      response === null
        ? submittedSourceUrl
          ? {
              view: {
                state: 'FAILED' as const,
                retryable: failureRetryable,
                countMismatch: null,
                rows: [],
              },
              counts: deriveCandidateChoiceCounts([], selections),
              actions: [] as const,
              canCommit: false,
              commitment: {
                requestId: 'manual-only',
                normalizedUrl: submittedSourceUrl,
                selections: [],
              },
            }
          : null
        : createPlaceCandidateSelectionPresentation(response, selections),
    [response, selections, submittedSourceUrl, failureRetryable],
  );

  const recoveryGeneration = `${auth.principalEpoch}:${response?.requestId ?? coordinator.getSubmittedUrl() ?? phase}`;
  const recoveryContext = useCallback(() => ({}), []);
  const recovery = useManualPlaceRecovery({
    generation: recoveryGeneration,
    sourceUrl: response?.input.normalizedUrl ?? coordinator.getSubmittedUrl(),
    rows: basePresentation?.view.rows ?? [],
    selections,
    requestContext: recoveryContext,
    createRowId: useCallback(() => crypto.randomUUID(), []),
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
  const informationSave = useSourceInformationSave({
    generation: recoveryGeneration, sourceUrl: response?.input.normalizedUrl ?? coordinator.getSubmittedUrl(), rows: recovery.rows,
    selections, manualSelections: recovery.manualSelections, automaticIds: response ? sourceCandidateProofIds(response) : {},
    baseSaveProof: response?.saveProof ?? null, requestContext: recoveryContext,
    onSave: useCallback(request => saveController.startMixed(request), [saveController]),
  });
  const composing = informationSave.busy;
  const invalidateInformationSave = informationSave.invalidate;
  const beginInformationSave = informationSave.begin;
  const openRecovery = recovery.open;
  const closeRecovery = recovery.close;
  const directFind = useCallback((row: PlaceResolutionRowViewModel | null) => {
    if (saveController.snapshot().selectionFrozen || saveController.snapshot().busy) return;
    openRecovery(row);
  }, [openRecovery, saveController]);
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
    : visibleSavePresentation;

  const clearSession = useCallback(() => {
    coordinator.invalidate();
    clearNaverJobs();
    invalidateInformationSave();
    closeRecovery();
    saveController.discardForSourceChange();
    setCommitAnnouncement('');
    setDraft('');
    setFailureMessage(null);
    setFailureRetryable(false);
    setInlineError(null);
    setModalOpen(false);
    setPhase('IDLE');
    setResponse(null);
    setSelections({});
    discardedRecheckModalRef.current = false;
  }, [coordinator, saveController, closeRecovery, invalidateInformationSave, clearNaverJobs]);

  const restoreOriginFocus = useCallback(() => {
    window.requestAnimationFrame(() => {
      if (originFocusRef.current?.isConnected) {
        originFocusRef.current.focus();
      }
    });
  }, []);

  const openUrlEntry = useCallback(() => {
    discardedRecheckModalRef.current = false;
    originFocusRef.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    modalOpenedWithResultRef.current = displayedPhase !== 'IDLE' && (NAVER_JOBS_ENABLED || displayedPhase !== 'LOADING');
    if (NAVER_JOBS_ENABLED) prepareRecent();
    setDraft('');
    setInlineError(null);
    setModalOpen(true);
    onModalOpened();
  }, [displayedPhase, onModalOpened, prepareRecent]);

  const restartUrlEntryFromSaveFailure = useCallback(() => {
    coordinator.invalidate();
    // This action is offered only for a known terminal failure; unknown outcomes remain retry-only.
    saveController.cancel();
    originFocusRef.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    modalOpenedWithResultRef.current = false;
    discardedRecheckModalRef.current = true;
    setCommitAnnouncement('');
    setDraft('');
    setFailureMessage(null);
    setFailureRetryable(false);
    setInlineError(null);
    setPhase('IDLE');
    setResponse(null);
    setSelections({});
    setModalOpen(true);
    onModalOpened();
  }, [coordinator, onModalOpened, saveController]);

  const dismissUrlEntry = useCallback(
    (notifyNavigation: boolean) => {
      setDraft('');
      setInlineError(null);
      setModalOpen(false);
      const discardedRecheck = discardedRecheckModalRef.current;
      discardedRecheckModalRef.current = false;
      if (!modalOpenedWithResultRef.current) {
        coordinator.invalidate();
        setFailureMessage(null);
        setFailureRetryable(false);
        setPhase('IDLE');
        setResponse(null);
        setSelections({});
      }
      if (discardedRecheck) {
        onDiscardedRecheckDismissed();
      } else {
        restoreOriginFocus();
        if (notifyNavigation) onModalDismissed();
      }
    },
    [coordinator, onDiscardedRecheckDismissed, onModalDismissed, restoreOriginFocus],
  );

  const executeRequest = useCallback(
    async (submittedUrl: string) => {
      saveController.discardForSourceChange();
      discardedRecheckModalRef.current = false;
      const lease = coordinator.begin(submittedUrl);
      const principalEpoch = auth.currentPrincipalEpoch();
      setCommitAnnouncement('');
      setFailureMessage(null);
      setFailureRetryable(false);
      setInlineError(null);
      setModalOpen(false);
      setPhase('LOADING');
      setResponse(null);
      setSelections({});
      onRequestStarted();

      try {
        const nextResponse = await requestPlaceCandidateResolution(
          lease.submittedUrl,
          lease.signal,
        );
        const requestIsCurrent = coordinator.canCommit(lease.token);
        if (auth.currentPrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearSession();
          return;
        }
        if (!requestIsCurrent) return;
        const initialPresentation = createPlaceCandidateSelectionPresentation(nextResponse, {});
        setSelections(createPlaceCandidateSelectionState(initialPresentation.view.rows));
        setResponse(nextResponse);
        setPhase('RESULT');
      } catch (error) {
        const requestIsCurrent = coordinator.canCommit(lease.token);
        if (auth.currentPrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearSession();
          return;
        }
        if (isAbortError(error) || !requestIsCurrent) return;
        if (error instanceof PlaceResolutionRequestError && error.kind === 'INPUT') {
          setPhase('IDLE');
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
    [auth, clearSession, coordinator, onInputProblem, onRequestStarted, saveController],
  );

  const submitDraft = useCallback(() => {
    let url: string;
    try {
      url = validatePlaceResolutionSubmission(draft);
    } catch (error) {
      const displayKey =
        error instanceof PlaceResolutionRequestError ? error.displayKey : 'UNKNOWN_DIAGNOSTIC';
      setInlineError(problemCopy(displayKey));
      return;
    }
    if (NAVER_JOBS_ENABLED) {
      if (!beginNaverJob(url)) return;
      setDraft('');
      setInlineError(null);
      setModalOpen(false);
      onRequestStarted();
    } else void executeRequest(draft);
  }, [beginNaverJob, draft, executeRequest, onRequestStarted]);

  const openRecentJob = useCallback((jobId: string) => {
    if (!openNaverJob(jobId)) return;
    setDraft('');
    setInlineError(null);
    setModalOpen(false);
    onRequestStarted();
  }, [onRequestStarted, openNaverJob]);

  const cancelRequest = useCallback(() => {
    clearSession();
    onCancelRequest();
  }, [clearSession, onCancelRequest]);

  const returnToPrimary = useCallback(() => {
    clearSession();
    onReturnToPrimary();
  }, [clearSession, onReturnToPrimary]);

  const openMentorDemoCandidate = useCallback((entry: WebMentorDemoCandidateEntry) => {
    setMentorCandidate(entry);
    setMentorSelection({
      kind: 'candidate',
      selectedPinId: entry.pin.pinId,
      returnFocusPinId: entry.pin.pinId,
    });
  }, []);

  const returnMentorDemoCandidateToMap = useCallback(() => {
    setMentorSelection((current) =>
      current.kind === 'candidate'
        ? {
            kind: 'map',
            selectedPinId: current.selectedPinId,
            returnFocusPinId: current.returnFocusPinId,
          }
        : current,
    );
    onMentorMapReturn();
  }, [onMentorMapReturn]);

  const dismissMentorCandidateFromHistory = useCallback(() => {
    setMentorSelection((current) =>
      current.kind === 'candidate'
        ? {
            kind: 'map',
            selectedPinId: current.selectedPinId,
            returnFocusPinId: current.returnFocusPinId,
          }
        : current,
    );
  }, []);

  const consumeMentorMapReturnFocus = useCallback(() => {
    setMentorSelection((current) =>
      current.kind === 'map' && current.returnFocusPinId !== null
        ? { ...current, returnFocusPinId: null }
        : current,
    );
  }, []);

  const retryRequest = useCallback(() => {
    saveController.cancel();
    const submittedUrl = coordinator.getSubmittedUrl();
    if (submittedUrl !== null) void executeRequest(submittedUrl);
  }, [coordinator, executeRequest, saveController]);

  const toggleCandidate = useCallback(
    (placeContextId: string, candidateId: string) => {
      const savePresentation = saveController.snapshot();
      if (
        presentation === null ||
        composing ||
        savePresentation.busy ||
        savePresentation.selectionFrozen ||
        savePresentation.phase === 'succeeded' ||
        savePresentation.phase === 'terminal-failed'
      )
        return;
      saveController.cancel();
      setSelections((current) =>
        togglePlaceCandidateSelection(presentation.view.rows, current, placeContextId, candidateId),
      );
    },
    [presentation, composing, saveController],
  );

  const commit = useCallback(() => {
    if (
      presentation === null ||
      !presentation.canCommit ||
      composing ||
      savePresentation.phase !== 'idle'
    )
      return;
    if (saveAuthEntry === 'blocked') {
      setCommitAnnouncement('비활성화된 계정은 장소를 저장할 수 없어요.');
      return;
    }
    if (saveAuthEntry === 'login') {
      setCommitAnnouncement('장소를 저장하려면 로그인이 필요해요.');
      void auth.login();
      return;
    }
    setCommitAnnouncement('');
    if (response?.schemaVersion === 'instagram-place-candidate-resolution.v3' && recovery.manualSelections.length === 0)
      saveController.start(response, presentation.commitment);
    else {
      comparisonReturnFocus.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      void beginInformationSave();
    }
  }, [auth, presentation, response, saveAuthEntry, saveController, savePresentation.phase, composing,
    recovery.manualSelections.length, beginInformationSave]);

  const handleSaveAction = useCallback(() => {
    if (savePresentation.action === 'compare-again') {
      invalidateInformationSave(); saveController.cancel(); setCommitAnnouncement('선택 완료를 눌러 최신 정보를 다시 비교해 주세요.');
    } else if (savePresentation.action === 'retry') {
      saveController.retry();
    } else if (savePresentation.action === 'login') {
      saveController.cancel();
      void auth.login();
    } else if (savePresentation.action === 'policy') {
      saveController.cancel();
      void auth.submitPolicy();
    } else if (savePresentation.action === 'reload') {
      const lease = saveController.beginRequiredAuthStep('reload-session-once');
      if (lease === null) return;
      void auth.reloadSavedPlaceSession(lease.principalEpoch).then((result) => {
        if (result === 'reloaded') saveController.completeRequiredAuthStep(lease);
        else if (result === 'not-started') saveController.cancelRequiredAuthStep(lease);
        else saveController.exhaustRequiredAuthStep(lease);
      });
    } else if (savePresentation.action === 'recheck') {
      restartUrlEntryFromSaveFailure();
    }
  }, [auth, restartUrlEntryFromSaveFailure, saveController, savePresentation.action, invalidateInformationSave]);

  useEffect(() => {
    saveController.invalidatePrincipal();
  }, [auth.principalEpoch, saveController]);

  useEffect(() => {
    if (savePresentation.phase !== 'retryable-failed' || savePresentation.action !== null) return;
    const timer = window.setInterval(() => saveController.refreshTimeGate(), 1_000);
    return () => window.clearInterval(timer);
  }, [saveController, savePresentation.action, savePresentation.phase]);

  const deliveredSaveSuccessRef = useRef(false);
  useEffect(() => {
    if (savePresentation.phase !== 'succeeded') {
      if (savePresentation.phase === 'idle') deliveredSaveSuccessRef.current = false;
      return;
    }
    if (deliveredSaveSuccessRef.current) return;
    deliveredSaveSuccessRef.current = true;
    clearSession();
    onSaveCompleted();
  }, [clearSession, onSaveCompleted, savePresentation.phase]);

  useEffect(
    () => () => {
      coordinator.invalidate();
      saveController.cancel();
    },
    [coordinator, saveController],
  );

  /**
   * 응답이 route mount보다 먼저 완료되면 이 effect 시점에는 heading이 아직 없다.
   * 그 경우 pending flag만 남기고, 아래 attachResultHeading callback ref가
   * heading mount 시점에 focus를 이어받는다.
   */
  useEffect(() => {
    if (displayedPhase !== 'RESULT' && displayedPhase !== 'FAILURE') {
      pendingResultFocusRef.current = false;
      return;
    }
    pendingResultFocusRef.current = true;
    window.requestAnimationFrame(() => {
      const heading = resultHeadingRef.current;
      if (heading === null || !pendingResultFocusRef.current) return;
      pendingResultFocusRef.current = false;
      heading.focus();
    });
  }, [displayedPhase, naverView, response]);

  const attachResultHeading = useCallback((node: HTMLHeadingElement | null) => {
    resultHeadingRef.current = node;
    if (node !== null && pendingResultFocusRef.current) {
      pendingResultFocusRef.current = false;
      window.requestAnimationFrame(() => node.focus());
    }
  }, []);

  const session = useMemo<PlaceCandidateSelectionSession>(
    () => ({
      abortAndClear: clearSession,
      consumeMentorMapReturnFocus,
      dismissMentorCandidateFromHistory,
      dismissUrlEntryFromHistory: () => dismissUrlEntry(false),
      hasActiveFlow: modalOpen || displayedPhase !== 'IDLE' || mentorSelection.kind === 'candidate',
      mentorSelection,
      modalOpen,
      openMentorDemoCandidate,
      openUrlEntry,
      phase: displayedPhase,
    }),
    [
      clearSession,
      consumeMentorMapReturnFocus,
      dismissMentorCandidateFromHistory,
      dismissUrlEntry,
      mentorSelection,
      modalOpen,
      openMentorDemoCandidate,
      openUrlEntry,
      displayedPhase,
    ],
  );

  const routeContent =
    mentorSelection.kind === 'candidate' && mentorCandidate !== null ? (
      <MentorDemoPlaceCandidateScreen
        pin={mentorCandidate.pin}
        placeholderUrl={mentorCandidate.placeholderUrl}
        thumbnailUrl={mentorCandidate.thumbnailUrl}
        onReturnToMap={returnMentorDemoCandidateToMap}
      />
    ) : naverView.kind === 'submitting' || naverView.kind === 'tracking' ? (
      <PlaceResolutionLoadingScreen onCancel={cancelRequest} queued={naverView.kind === 'tracking'} />
    ) : naverView.kind === 'result' ? (
      <NaverJobResult key={`${naverView.result.jobId}:${naverView.result.resultRevision}:${naverView.run}`}
        result={naverView.result} clock={naverView.clock} owner={naverView.owner}
        isCurrent={() => isCurrentResult(naverView.owner, naverView.result.dataEpoch, naverView.run)}
        acceptEpoch={acceptEpoch} onEpochExpired={() => invalidateEpoch(naverView.owner)}
        headingRef={attachResultHeading} onClose={returnToPrimary} onOpenUrl={openUrlEntry} />
    ) : naverView.kind === 'error' ? (
      <PlaceResolutionFailureScreen canRetry={naverView.confirm} headingRef={attachResultHeading}
        message={naverJobErrorCopy(naverView.code)} retryLabel="접수 확인" onRetry={confirmNaverJob}
        onOpenUrlModal={openUrlEntry} onReturnToPrimary={returnToPrimary} />
    ) : phase === 'LOADING' ? (
      <PlaceResolutionLoadingScreen onCancel={cancelRequest} />
    ) : phase === 'RESULT' && presentation?.view.state === 'FAILED' ? (
      <PlaceResolutionFailureScreen
        canRetry={presentation.actions.includes('RETRY')}
        onDirectFind={() => recovery.open(null)}
        headingRef={attachResultHeading}
        message={RESOLUTION_STATE_COPY.FAILED.message}
        onOpenUrlModal={openUrlEntry}
        onRetry={retryRequest}
        onReturnToPrimary={returnToPrimary}
      />
    ) : phase === 'RESULT' && presentation !== null ? (
      <PlaceCandidateSelectionScreen
        headingRef={attachResultHeading}
        principalEpoch={auth.principalEpoch}
        presentation={presentation}
        savePresentation={effectiveSavePresentation}
        selections={selections}
        summary={
          response
            ? createPlaceResolutionSourceSummary(response)
            : {
                category: null,
                contentType: null,
                placeCount: recovery.rows.length,
                previewImageUrl: null,
                region: null,
                sourceUrl: coordinator.getSubmittedUrl()!,
              }
        }
        onCommit={commit}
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
        headingRef={attachResultHeading}
        message={failureMessage}
        onOpenUrlModal={openUrlEntry}
        onRetry={retryRequest}
        onReturnToPrimary={returnToPrimary}
      />
    ) : null;

  return (
    <PlaceCandidateSelectionContext.Provider value={session}>
      <PlaceCandidateSelectionRouteContext.Provider value={routeContent}>
        <div
          className="flex min-h-full flex-1 flex-col"
          inert={modalOpen || recovery.draft !== null || informationSave.comparison !== null ? true : undefined}
          aria-hidden={modalOpen || recovery.draft !== null || informationSave.comparison !== null ? true : undefined}
        >
          {children}
        </div>
        {recovery.draft && (
          <ManualSearchSheet
            draft={recovery.draft}
            addressHint={recovery.addressHint}
          region={recovery.region}
          onClearRegion={recovery.clearRegion}
          onEditRegion={recovery.editRegion}
          onComposition={recovery.composition}
            replacing={recovery.replacing}
            message={recovery.message}
            onEvent={recovery.event}
            onSearch={recovery.search}
            onApply={recovery.apply}
            onClose={recovery.close}
          />
        )}

        {informationSave.comparison && <SourceInformationChoiceSheet {...informationSave.comparison}
          returnFocus={comparisonReturnFocus}
          onSelect={informationSave.select} onApply={informationSave.apply} onApplyAllIncoming={informationSave.applyAllIncoming} onClose={informationSave.cancel} />}
        <UrlEntryBottomSheet
          draft={draft}
          inlineError={inlineError}
          inputRef={inputRef}
          visible={modalOpen}
          recentJobs={NAVER_JOBS_ENABLED && <section aria-label="최근 분석" className="mt-4 border-t pt-3">
            <h3 className="text-sm font-bold">최근 분석</h3>
            {recentJobs.kind === 'loading' && <p role="status">최근 분석을 불러오는 중…</p>}
            {recentJobs.kind === 'error' && <p role="status">최근 분석을 불러오지 못했어요.</p>}
            {recentJobs.kind === 'ready' && (recentJobs.jobs.length === 0
              ? <p className="text-sm">최근 분석이 없어요.</p>
              : <ul className="max-h-44 overflow-y-auto">
                {recentJobs.jobs.map(job => <li key={job.jobId}>
                  <button type="button" className="flex min-h-11 w-full items-center justify-between gap-2 text-left text-sm"
                    onClick={() => openRecentJob(job.jobId)}>
                    <time dateTime={job.createdAt}>{new Date(job.createdAt).toLocaleString('ko-KR')}</time>
                    <span>{naverJobStatusLabel[job.status]}</span>
                  </button>
                </li>)}
              </ul>)}
          </section>}
          onChangeDraft={(value) => {
            setDraft(value);
            setInlineError(null);
          }}
          onDismiss={() => dismissUrlEntry(true)}
          onSubmit={submitDraft}
        />
        <p
          className={
            (commitAnnouncement || informationSave.message)
              ? 'fixed right-5 bottom-24 left-5 z-30 rounded-2xl bg-white p-4 text-center text-sm text-[#246E62] shadow-lg'
              : 'sr-only'
          }
          role="status"
          aria-live="polite"
          aria-atomic="true"
        >
          {phase === 'LOADING'
            ? `${RESOLUTION_STATE_COPY.LOADING.title}. ${RESOLUTION_STATE_COPY.LOADING.message}`
            : commitAnnouncement || informationSave.message}
        </p>
      </PlaceCandidateSelectionRouteContext.Provider>
    </PlaceCandidateSelectionContext.Provider>
  );
}

const PlaceCandidateSelectionRouteContext = createContext<ReactNode>(null);

export function PlaceCandidateSelectionRoute() {
  return useContext(PlaceCandidateSelectionRouteContext);
}
