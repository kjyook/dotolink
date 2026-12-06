import type { NativeExtractionSelection as AnyExtractionJobSelection } from './extraction-job-request';
import { hasExtractionCompletion } from '@pinpop/shared';
import type { CompletionClientNotificationItem as ExtractionNotificationItem } from '@pinpop/shared';
import { decideCompletionClientExtractionPoll } from '@pinpop/shared';
import { completionClientExtractionProgress } from '@pinpop/shared';
import type { CompletionClientExtractionJobProgress as ExtractionJobProgress, CompletionClientExtractionJob as ExtractionJob, CompletionClientExtractionJobList as ExtractionJobList, CompletionClientNotificationList as ExtractionNotificationList, CompletionClientNotificationSummary as ExtractionNotificationSummary } from '@pinpop/shared';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState } from 'react-native';
import * as Crypto from 'expo-crypto';
import { estimateExtractionServerNow, ExtractionRequestCoalescer } from '@pinpop/shared/extraction-job';

import type { ExtractionJobRequestResult } from './extraction-job-request';
import { SelectedExtractionFlow, type ExtractionLoadingState } from './extraction-loading-model';
import {
  latestExtractionNotification,
  mergeExtractionNotifications,
} from './extraction-notification-model';
import {
  canOpenExtractionResult,
  canManuallyRecoverExtractionJob,
  extractionResultKey,
  mergeExtractionJobPage,
  type ExtractionQueueState,
  type ExtractionResultState,
} from './extraction-job-model';

export interface ExtractionQueuePort {
  requestExtractionJobProgress?(
    jobId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJobProgress>>;
  requestExtractionJobs(
    query: Readonly<{ limit?: number; cursor?: string | null }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJobList>>;
  requestExtractionJob(
    jobId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJob>>;
  retryExtractionJob(
    jobId: string,
    input: Readonly<{ clientRequestId: string; deviceRegistrationId: string | null }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionJob>>;
  dismissExtractionJob(
    jobId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<null>>;
  requestExtractionNotificationSummary(
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionNotificationSummary>>;
  requestExtractionNotifications(
    query: Readonly<{ limit?: number; cursor?: string | null }>,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<ExtractionNotificationList>>;
  markExtractionNotificationRead(
    jobId: string,
    notificationRevision: number,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<null>>;
  requestExtractionResult(
    jobId: string,
    signal: AbortSignal,
  ): Promise<ExtractionJobRequestResult<AnyExtractionJobSelection>>;
}

const monotonicNow = () => globalThis.performance?.now?.() ?? Number.NaN;
const canInspectExtractionResult = (job: ExtractionJob, unavailable: ReadonlySet<string>) =>
  canOpenExtractionResult(job, unavailable) || (!unavailable.has(extractionResultKey(job)) && canManuallyRecoverExtractionJob(job));

export function useExtractionQueue(
  options: Readonly<{
    active: boolean;
    authenticated: boolean;
    deviceRegistrationId: string | null;
    principalEpoch: number;
    retryScopeEpoch?: number;
    selectionScopeKey?: string;
    projectionKey?: string;
    selectionScreenActive?: boolean;
    onSelectionActiveChange?(active: boolean): void;
    onAutomaticSaved?(): void;
    onForeground?(): void;
    port: ExtractionQueuePort;
    onResultReady(selection: AnyExtractionJobSelection, onDisplayed: () => void): void;
  }>,
): Readonly<{
  state: ExtractionQueueState;
  resultState: ExtractionResultState;
  loadingState: ExtractionLoadingState | null;
  notificationItems: readonly ExtractionNotificationItem[];
  notificationError: boolean;
  notificationNextCursor: string | null;
  notificationLoadingMore: boolean;
  notificationReadBusy: boolean;
  notificationReadError: boolean;
  actionError: string | null;
  notificationSummary: ExtractionNotificationSummary | null;
  pollingExhaustedJobIds: ReadonlySet<string>;
  unavailableResultKeys: ReadonlySet<string>;
  refresh(): void;
  loadMore(): void;
  loadMoreNotifications(): void;
  markNotificationsRead(items: readonly ExtractionNotificationItem[]): void;
  markRecoveryDisplayed(): void;
  openResult(job: ExtractionJob, onUnavailable?: () => void): void;
  closeResult(): void;
  openNotification(item: ExtractionNotificationItem): void;
  openResolvedJob(jobId: string, onUnavailable?: () => void): void;
  retry(job: ExtractionJob): void;
  dismiss(job: ExtractionJob): void;
}> {
  const [state, setState] = useState<ExtractionQueueState>({
    kind: 'ready',
    items: [],
    nextCursor: null,
  });
  const [resultState, setResultState] = useState<ExtractionResultState>({ kind: 'closed' });
  const [loadingState, setLoadingState] = useState<ExtractionLoadingState | null>(null);
  const [selectedFlow] = useState(() => new SelectedExtractionFlow(setLoadingState, monotonicNow));
  const invalidResultKeysRef = useRef(new Set<string>());
  const [unavailableResultKeys, setUnavailableResultKeys] = useState<ReadonlySet<string>>(
    () => new Set(),
  );
  const unavailableResultKeysRef = useRef(unavailableResultKeys);
  unavailableResultKeysRef.current = unavailableResultKeys;
  const selectedJobRef = useRef<string | null>(null);
  const [notificationItems, setNotificationItems] = useState<readonly ExtractionNotificationItem[]>(
    [],
  );
  const [notificationError, setNotificationError] = useState(false);
  const [notificationNextCursor, setNotificationNextCursor] = useState<string | null>(null);
  const [notificationLoadingMore, setNotificationLoadingMore] = useState(false);
  const [notificationReadBusy, setNotificationReadBusy] = useState(false);
  const [notificationReadError, setNotificationReadError] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);
  const notificationSource = useRef<string | undefined>(undefined);
  const jobSource = useRef<string | undefined>(undefined);
  const notificationCursorRef = useRef(notificationNextCursor);
  notificationCursorRef.current = notificationNextCursor;
  const notificationPageRef = useRef(0);
  const notificationAppendRef = useRef<AbortController | null>(null);
  const notificationReadRef = useRef<AbortController | null>(null);
  const [notificationSummary, setNotificationSummary] =
    useState<ExtractionNotificationSummary | null>(null);
  const [pollingExhaustedJobIds, setPollingExhaustedJobIds] = useState<ReadonlySet<string>>(
    () => new Set(),
  );
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  const foregroundRef = useRef(foreground);
  foregroundRef.current = foreground;
  const stateRef = useRef(state);
  stateRef.current = state;
  const latestJobByIdRef = useRef(new Map<string, ExtractionJob>());
  const latestNotificationByIdRef = useRef(new Map<string, ExtractionNotificationItem>());
  const acknowledgedNotificationRevisionByIdRef = useRef(new Map<string, number>());
  const savedObservations = useRef({ scope: '', receipts: new Set<string>() });
  const observeAutomaticSaved = useCallback((item: ExtractionJob | ExtractionNotificationItem) => {
    if (!('completion' in item) || item.completion.outcome !== 'AUTO_SAVED') return;
    const options = optionsRef.current;
    const scope = `${options.retryScopeEpoch ?? options.principalEpoch}:${options.projectionKey ?? ''}`;
    if (savedObservations.current.scope !== scope) savedObservations.current = { scope, receipts: new Set() };
    const receipt = `${item.dataEpoch}:${item.jobId}:${item.notificationRevision}`;
    if (!savedObservations.current.receipts.has(receipt)) {
      savedObservations.current.receipts.add(receipt);
      options.onAutomaticSaved?.();
    }
    if (selectedJobRef.current === item.jobId) {
      selectedFlow.close();
      selectedJobRef.current = null;
      resultRequestRef.current?.abort();
      resultRequestRef.current = null;
      setResultState({ kind: 'closed' });
    }
  }, [selectedFlow]);
  const rememberJobs = useCallback(
    (jobs: readonly ExtractionJob[]) => {
      for (const job of jobs) {
        const current = latestJobByIdRef.current.get(job.jobId);
        if (
          current === undefined ||
          job.revision > current.revision ||
          (job.revision === current.revision &&
            (job.notificationRevision > current.notificationRevision ||
              (job.notificationRevision === current.notificationRevision &&
                (job.status === 'EXPIRED' || current.status !== 'EXPIRED'))))
        ) {
          latestJobByIdRef.current.set(job.jobId, job);
          selectedFlow.observe(completionClientExtractionProgress(job));
          observeAutomaticSaved(job);
        }
      }
    },
    [selectedFlow, observeAutomaticSaved],
  );
  const rememberNotifications = useCallback((items: readonly ExtractionNotificationItem[]) => {
    for (const item of items) {
      const current = latestNotificationByIdRef.current.get(item.jobId);
      latestNotificationByIdRef.current.set(
        item.jobId,
        latestExtractionNotification(current, item),
      );
      observeAutomaticSaved(latestNotificationByIdRef.current.get(item.jobId)!);
    }
  }, [observeAutomaticSaved]);
  const rememberNotificationRead = useCallback((jobId: string, notificationRevision: number) => {
    acknowledgedNotificationRevisionByIdRef.current.set(
      jobId,
      Math.max(
        notificationRevision,
        acknowledgedNotificationRevisionByIdRef.current.get(jobId) ?? 0,
      ),
    );
    const current = latestNotificationByIdRef.current.get(jobId);
    if (current?.unread && current.notificationRevision <= notificationRevision) {
      latestNotificationByIdRef.current.set(jobId, { ...current, unread: false });
    }
  }, []);
  const isCurrentReadyJob = useCallback((job: ExtractionJob) => {
    const latestJob = latestJobByIdRef.current.get(job.jobId);
    if (
      latestJob === undefined ||
      !canInspectExtractionResult(latestJob, unavailableResultKeysRef.current) ||
      latestJob.revision !== job.revision ||
      latestJob.notificationRevision !== job.notificationRevision
    ) {
      return false;
    }
    const notification = latestNotificationByIdRef.current.get(job.jobId);
    return (
      notification === undefined || notification.notificationRevision <= job.notificationRevision
    );
  }, []);
  const currentNotifications = useCallback((items: readonly ExtractionNotificationItem[]) => {
    return items.map((item) => latestNotificationByIdRef.current.get(item.jobId) ?? item);
  }, []);
  const currentVisibleJobs = useCallback((jobs: readonly ExtractionJob[]) => {
    return jobs
      .map((job) => latestJobByIdRef.current.get(job.jobId) ?? job)
      .filter((job) => {
        if (job.status !== 'READY') return true;
        const notification = latestNotificationByIdRef.current.get(job.jobId);
        return (
          notification === undefined ||
          notification.notificationRevision < job.notificationRevision ||
          notification.kind === 'READY'
        );
      });
  }, []);
  const portRef = useRef(options.port);
  portRef.current = options.port;
  const optionsRef = useRef(options);
  optionsRef.current = options;
  const readSelectedJob = useCallback(
    async (
      jobId: string,
      signal: AbortSignal,
    ): Promise<ExtractionJobRequestResult<ExtractionJob>> => {
      const intent = selectedFlow.generation;
      const response = portRef.current.requestExtractionJobProgress
        ? await portRef.current.requestExtractionJobProgress(jobId, signal)
        : await portRef.current
            .requestExtractionJob(jobId, signal)
            .then((result) =>
              result.kind === 'success'
                ? { ...result, value: completionClientExtractionProgress(result.value) }
                : result,
            );
      if (response.kind !== 'success') return response;
      if (response.value.job.jobId !== jobId) return { kind: 'invalid-response' };
      if (!signal.aborted && selectedFlow.current(intent))
        selectedFlow.observe(response.value, response.serverTimeMs);
      return { ...response, value: response.value.job };
    },
    [selectedFlow],
  );
  const deviceRegistrationIdRef = useRef(options.deviceRegistrationId);
  deviceRegistrationIdRef.current = options.deviceRegistrationId;
  const generationRef = useRef(0);
  const retryAttemptsRef = useRef(
    new Map<
      string,
      {
        input: { clientRequestId: string; deviceRegistrationId: string | null };
        inFlight: boolean;
        completed: boolean;
      }
    >(),
  );
  const anchorRef = useRef<{ serverTimeMs: number; monotonicReceiptMs: number } | null>(null);
  const finalReadJobsRef = useRef(new Set<string>());
  const coalescerRef = useRef(new ExtractionRequestCoalescer<void>());
  const resultRequestRef = useRef<AbortController | null>(null);
  const jobAppendRef = useRef<AbortController | null>(null);
  const requestControllersRef = useRef(new Set<AbortController>());
  // Destination acknowledgements outlive the source screen, but never its owner or foreground.
  const displayControllersRef = useRef(new Set<AbortController>());
  const mountedRef = useRef(true);
  const trackedController = useCallback(() => {
    const controller = new AbortController();
    requestControllersRef.current.add(controller);
    return controller;
  }, []);
  const releaseController = useCallback((controller: AbortController) => {
    requestControllersRef.current.delete(controller);
  }, []);
  const abortRequests = useCallback(() => {
    for (const controller of requestControllersRef.current) controller.abort();
    requestControllersRef.current.clear();
    coalescerRef.current = new ExtractionRequestCoalescer<void>();
    resultRequestRef.current = null;
  }, []);
  const reconcilePollingExhaustion = useCallback((items: readonly ExtractionJob[]) => {
    const next = new Set(
      items
        .filter(
          (job) =>
            finalReadJobsRef.current.has(job.jobId) &&
            (job.status === 'QUEUED' || job.status === 'PROCESSING'),
        )
        .map((job) => job.jobId),
    );
    setPollingExhaustedJobIds((current) => {
      if (current.size === next.size && [...current].every((jobId) => next.has(jobId))) {
        return current;
      }
      return next;
    });
  }, []);
  const refresh = useCallback(() => {
    const generation = generationRef.current;
    const retained =
      stateRef.current.kind === 'ready' ? stateRef.current.items : stateRef.current.retained;
    setState({ kind: 'loading', retained });
    void coalescerRef.current
      .run(async () => {
        notificationPageRef.current += 1;
        notificationAppendRef.current?.abort();
        notificationAppendRef.current = null;
        setNotificationLoadingMore(false);
        setNotificationNextCursor(null);
        const controller = trackedController();
        try {
          const selectedJobId = selectedJobRef.current;
          const [result, summary, notifications, selected] = await Promise.all([
            portRef.current.requestExtractionJobs({ limit: 20 }, controller.signal),
            portRef.current.requestExtractionNotificationSummary(controller.signal),
            portRef.current.requestExtractionNotifications({ limit: 20 }, controller.signal),
            selectedJobId ? readSelectedJob(selectedJobId, controller.signal) : null,
          ]);
          if (controller.signal.aborted || generation !== generationRef.current) return;
          if (summary.kind === 'success') {
            if (summary.value.highlight !== null) rememberNotifications([summary.value.highlight]);
            if ('actionRequiredHighlight' in summary.value && summary.value.actionRequiredHighlight) rememberNotifications([summary.value.actionRequiredHighlight]);
            setNotificationSummary(summary.value);
          } else setNotificationSummary(null);
          if (notifications.kind === 'success') {
            notificationSource.current = notifications.sourceContract;
            rememberNotifications(notifications.value.items);
            const mergedNotifications = mergeExtractionNotifications(
              [],
              currentNotifications(notifications.value.items),
            );
            setNotificationItems(mergedNotifications);
            setNotificationNextCursor(notifications.value.nextCursor);
            setNotificationError(false);
          } else {
            setNotificationError(true);
          }
          if (result.kind === 'success') { jobSource.current = result.sourceContract; rememberJobs(result.value.items); }
          if (selectedJobId === selectedJobRef.current && selected?.kind === 'success') {
            rememberJobs([selected.value]);
            if (selected.instagramAgeRestricted && canManuallyRecoverExtractionJob(selected.value)) {
              selectedFlow.close();
              setResultState({kind: 'manual-search', job: selected.value, instagramAgeRestricted: true});
            } else {
              setResultState(current => current.kind === 'manual-search' && current.instagramAgeRestricted
                ? (canManuallyRecoverExtractionJob(selected.value) ? {kind: 'manual-search', job: selected.value} : {kind: 'closed'})
                : current);
            }
          } else if (
            selectedJobId === selectedJobRef.current &&
            selectedJobId &&
            selected?.kind !== 'success'
          ) {
            selectedFlow.fail();
            setResultState(current => current.kind === 'manual-search' && current.instagramAgeRestricted
              ? {kind: 'closed'} : current);
          }
          if (result.kind === 'success') {
            const incoming =
              selectedJobId === selectedJobRef.current && selected?.kind === 'success'
                ? [
                    ...result.value.items.filter((item) => item.jobId !== selected.value.jobId),
                    selected.value,
                  ]
                : result.value.items;
            rememberJobs(incoming);
            const items = mergeExtractionJobPage(
              [],
              {
                ...result.value,
                items: currentVisibleJobs(incoming),
              },
              false,
            );
            anchorRef.current = {
              serverTimeMs: result.serverTimeMs,
              monotonicReceiptMs: monotonicNow(),
            };
            reconcilePollingExhaustion(items);
            setState({
              kind: 'ready',
              items,
              nextCursor: result.value.nextCursor,
            });
          } else {
            setState({ kind: 'error', retained: currentVisibleJobs(retained), append: false });
          }
        } catch {
          if (!controller.signal.aborted && generation === generationRef.current) {
            setState({ kind: 'error', retained, append: false });
            setNotificationError(true);
          }
        } finally {
          releaseController(controller);
        }
      })
      .catch(() => undefined);
  }, [
    readSelectedJob,
    selectedFlow,
    currentVisibleJobs,
    currentNotifications,
    reconcilePollingExhaustion,
    releaseController,
    rememberJobs,
    rememberNotifications,
    trackedController,
  ]);

  const loadMoreNotifications = useCallback(() => {
    const cursor = notificationCursorRef.current;
    if (!cursor || notificationAppendRef.current || stateRef.current.kind === 'loading') return;
    const generation = generationRef.current;
    const page = notificationPageRef.current;
    const controller = trackedController();
    notificationAppendRef.current = controller;
    setNotificationLoadingMore(true);
    setNotificationError(false);
    void portRef.current
      .requestExtractionNotifications({ limit: 20, cursor }, controller.signal)
      .then((result) => {
        if (
          controller.signal.aborted ||
          generation !== generationRef.current ||
          page !== notificationPageRef.current
        )
          return;
        if ((result.kind === 'success' && result.sourceContract !== notificationSource.current) ||
            (result.kind === 'problem' && result.problem.code === 'REQUEST_INVALID')) {
          setNotificationItems([]);
          refresh();
          return;
        }
        if (result.kind === 'success') {
          rememberNotifications(result.value.items);
          const incoming = currentNotifications(result.value.items);
          setNotificationItems((current) => {
            return mergeExtractionNotifications(current, incoming);
          });
          setNotificationNextCursor(result.value.nextCursor);
        } else setNotificationError(true);
      })
      .catch(() => {
        if (
          !controller.signal.aborted &&
          generation === generationRef.current &&
          page === notificationPageRef.current
        )
          setNotificationError(true);
      })
      .finally(() => {
        releaseController(controller);
        if (notificationAppendRef.current === controller) {
          notificationAppendRef.current = null;
          setNotificationLoadingMore(false);
        }
      });
  }, [currentNotifications, refresh, releaseController, rememberNotifications, trackedController]);

  const markNotificationsRead = useCallback(
    (items: readonly ExtractionNotificationItem[]) => {
      if (
        !optionsRef.current.active ||
        !optionsRef.current.authenticated ||
        notificationReadRef.current
      )
        return;
      const observed = mergeExtractionNotifications([], items).filter((item) => item.unread);
      if (observed.length === 0) return;
      const generation = generationRef.current;
      const controller = trackedController();
      notificationReadRef.current = controller;
      setNotificationReadBusy(true);
      setNotificationReadError(false);
      // Only acknowledge revisions displayed to the user, not revisions arriving during this request.
      void Promise.all(
        observed.map(async (item) => {
          try {
            const read = await portRef.current.markExtractionNotificationRead(
              item.jobId,
              item.notificationRevision,
              controller.signal,
            );
            return read.kind === 'success' ? item : null;
          } catch {
            return null;
          }
        }),
      )
        .then((results) => {
          if (controller.signal.aborted || generation !== generationRef.current) return;
          const acknowledged = new Map(
            results.flatMap((item) =>
              item ? [[item.jobId, item.notificationRevision] as const] : [],
            ),
          );
          for (const [jobId, notificationRevision] of acknowledged) {
            rememberNotificationRead(jobId, notificationRevision);
          }
          setNotificationItems((current) =>
            current.map((item) =>
              item.notificationRevision <= (acknowledged.get(item.jobId) ?? 0)
                ? { ...item, unread: false }
                : item,
            ),
          );
          if (acknowledged.size > 0) setNotificationSummary(null);
          setNotificationReadError(results.some((item) => item === null));
          refresh();
        })
        .finally(() => {
          releaseController(controller);
          if (notificationReadRef.current === controller) {
            notificationReadRef.current = null;
            setNotificationReadBusy(false);
          }
        });
    },
    [refresh, releaseController, rememberNotificationRead, trackedController],
  );

  const markRecoveryDisplayed = useCallback(() => {
    if (resultState.kind !== 'manual-search' || !mountedRef.current || !foregroundRef.current ||
        selectedJobRef.current !== resultState.job.jobId ||
        options.principalEpoch !== optionsRef.current.principalEpoch ||
        (options.retryScopeEpoch ?? options.principalEpoch) !==
          (optionsRef.current.retryScopeEpoch ?? optionsRef.current.principalEpoch) ||
        options.projectionKey !== optionsRef.current.projectionKey) return;
    const job = resultState.job;
    const current = latestJobByIdRef.current.get(job.jobId);
    if (!current || current.revision !== job.revision || current.notificationRevision !== job.notificationRevision ||
        !canManuallyRecoverExtractionJob(current)) return;
    // Keep the observed item across summary replacement/error and page boundaries.
    // Only the exact displayed revision may be acknowledged; a newer notice remains unread.
    const observed = latestNotificationByIdRef.current.get(job.jobId);
    if (observed?.unread && observed.notificationRevision === job.notificationRevision &&
        (acknowledgedNotificationRevisionByIdRef.current.get(job.jobId) ?? 0) < job.notificationRevision)
      markNotificationsRead([observed]);
  }, [resultState, options.principalEpoch, options.retryScopeEpoch, options.projectionKey, markNotificationsRead]);

  const loadMore = useCallback(() => {
    const current = stateRef.current;
    if (current.kind !== 'ready' || current.nextCursor === null || jobAppendRef.current) return;
    const generation = generationRef.current;
    const controller = trackedController();
    jobAppendRef.current = controller;
    void portRef.current
      .requestExtractionJobs({ limit: 20, cursor: current.nextCursor }, controller.signal)
      .then((result) => {
        if (controller.signal.aborted || generation !== generationRef.current) return;
        if ((result.kind === 'success' && result.sourceContract !== jobSource.current) ||
            (result.kind === 'problem' && result.problem.code === 'REQUEST_INVALID')) {
          stateRef.current = {kind: 'ready', items: [], nextCursor: null};
          refresh();
          return;
        }
        if (result.kind === 'success') {
          rememberJobs(result.value.items);
          const latest = stateRef.current;
          const items = mergeExtractionJobPage(
            latest.kind === 'ready' ? latest.items : latest.retained,
            { ...result.value, items: currentVisibleJobs(result.value.items) },
            true,
          );
          anchorRef.current = {
            serverTimeMs: result.serverTimeMs,
            monotonicReceiptMs: monotonicNow(),
          };
          reconcilePollingExhaustion(items);
          setState({
            kind: 'ready',
            items,
            nextCursor: result.value.nextCursor,
          });
        } else setState({ kind: 'error', retained: current.items, append: true });
      })
      .catch(() => {
        if (!controller.signal.aborted && generation === generationRef.current) {
          setState({ kind: 'error', retained: current.items, append: true });
        }
      })
      .finally(() => {
        if (jobAppendRef.current === controller) jobAppendRef.current = null;
        releaseController(controller);
      });
  }, [
    currentVisibleJobs,
    reconcilePollingExhaustion,
    refresh,
    releaseController,
    rememberJobs,
    trackedController,
  ]);

  const retry = useCallback(
    (job: ExtractionJob) => {
      if (!job.retryable || !optionsRef.current.active || !optionsRef.current.authenticated) return;
      let attempt = retryAttemptsRef.current.get(job.jobId);
      if (attempt?.inFlight || attempt?.completed) return;
      if (!attempt) {
        attempt = {
          input: {
            clientRequestId: Crypto.randomUUID(),
            deviceRegistrationId: deviceRegistrationIdRef.current,
          },
          inFlight: false,
          completed: false,
        };
        retryAttemptsRef.current.set(job.jobId, attempt);
      }
      const frozen = attempt;
      frozen.inFlight = true;
      const controller = trackedController();
      const generation = generationRef.current;
      setActionError(null);
      void portRef.current
        .retryExtractionJob(job.jobId, frozen.input, controller.signal)
        .then((result) => {
          if (controller.signal.aborted || generation !== generationRef.current) return;
          if (result.kind === 'success') {
            frozen.completed = true;
            refresh();
          } else setActionError('다시 시도하지 못했어요. 잠시 후 다시 눌러 주세요.');
        })
        .catch(() => {
          if (!controller.signal.aborted && generation === generationRef.current)
            setActionError('다시 시도하지 못했어요. 네트워크를 확인해 주세요.');
        })
        .finally(() => {
          frozen.inFlight = false;
          releaseController(controller);
        });
    },
    [refresh, releaseController, trackedController],
  );

  const closeResult = useCallback(() => {
    selectedFlow.close();
    selectedJobRef.current = null;
    resultRequestRef.current?.abort();
    resultRequestRef.current = null;
    setResultState({ kind: 'closed' });
  }, [selectedFlow]);

  useEffect(() => {
    if (resultState.kind !== 'manual-search') return;
    const current = state.kind === 'ready' ? state.items : state.retained;
    const latest = current.find(job => job.jobId === resultState.job.jobId);
    if (latest && (!canManuallyRecoverExtractionJob(latest) || latest.revision !== resultState.job.revision
        || latest.notificationRevision !== resultState.job.notificationRevision)) closeResult();
  }, [state, resultState, closeResult]);

  useEffect(() => {
    if (resultState.kind !== 'manual-search' || !resultState.instagramAgeRestricted || !anchorRef.current) return;
    const anchor = anchorRef.current;
    const expiresIn = Date.parse(resultState.job.expiresAt) - anchor.serverTimeMs - (monotonicNow() - anchor.monotonicReceiptMs);
    const timer = setTimeout(closeResult, Math.max(0, expiresIn));
    return () => clearTimeout(timer);
  }, [closeResult, resultState]);

  const openResult = useCallback(
    (job: ExtractionJob, onUnavailable?: () => void) => {
      const { active, authenticated, principalEpoch } = optionsRef.current;
      const ownerEpoch = optionsRef.current.retryScopeEpoch ?? principalEpoch;
      if (
        !canInspectExtractionResult(job, unavailableResultKeysRef.current) ||
        !active ||
        !authenticated
      ) {
        onUnavailable?.();
        return;
      }
      if (selectedFlow.jobId !== job.jobId || selectedFlow.routed) selectedFlow.select(job.jobId);
      const intent = selectedFlow.generation;
      selectedJobRef.current = job.jobId;
      rememberJobs([job]);
      if (!isCurrentReadyJob(job)) {
        setResultState({ kind: 'closed' });
        onUnavailable?.();
        refresh();
        return;
      }
      const resultKey = extractionResultKey(job);
      if (invalidResultKeysRef.current.has(resultKey)) {
        selectedFlow.fail(true);
        setResultState({ kind: 'projection-invalid', job });
        onUnavailable?.();
        return;
      }
      resultRequestRef.current?.abort();
      const controller = trackedController();
      resultRequestRef.current = controller;
      const generation = generationRef.current;
      selectedFlow.transfer();
      setResultState({ kind: 'loading', job });
      void portRef.current
        .requestExtractionResult(job.jobId, controller.signal)
        .then((result) => {
          if (
            controller.signal.aborted ||
            !selectedFlow.current(intent) ||
            generation !== generationRef.current ||
            !optionsRef.current.active ||
            !optionsRef.current.authenticated ||
            principalEpoch !== optionsRef.current.principalEpoch
          ) {
            return;
          }
          resultRequestRef.current = null;
          if (result.kind === 'success') {
            if (!isCurrentReadyJob(job)) {
              setResultState({ kind: 'closed' });
              onUnavailable?.();
              refresh();
              return;
            }
            const eligible = () =>
              mountedRef.current &&
              foregroundRef.current &&
              optionsRef.current.active &&
              optionsRef.current.authenticated &&
              principalEpoch === optionsRef.current.principalEpoch &&
              ownerEpoch ===
                (optionsRef.current.retryScopeEpoch ?? optionsRef.current.principalEpoch) &&
              isCurrentReadyJob(job);
            const deliver = () => {
              selectedJobRef.current = null;
              setResultState({ kind: 'closed' });
              let displayed = false;
              try {
                optionsRef.current.onResultReady(result.value, () => {
                  if (
                    displayed ||
                    !selectedFlow.current(intent) ||
                    principalEpoch !== optionsRef.current.principalEpoch ||
                    !mountedRef.current ||
                    !optionsRef.current.authenticated ||
                    ownerEpoch !==
                      (optionsRef.current.retryScopeEpoch ?? optionsRef.current.principalEpoch) ||
                    !foregroundRef.current
                  )
                    return;
                  displayed = true;
                  const acknowledgement = new AbortController();
                  displayControllersRef.current.add(acknowledgement);
                  void portRef.current
                    .markExtractionNotificationRead(
                      job.jobId,
                      job.notificationRevision,
                      acknowledgement.signal,
                    )
                    .then((read) => {
                      if (
                        !acknowledgement.signal.aborted &&
                        mountedRef.current &&
                        ownerEpoch ===
                          (optionsRef.current.retryScopeEpoch ?? optionsRef.current.principalEpoch)
                      ) {
                        if (read.kind === 'success') {
                          rememberNotificationRead(job.jobId, job.notificationRevision);
                          setNotificationItems((current) =>
                            current.map((item) =>
                              item.jobId === job.jobId &&
                              item.notificationRevision <= job.notificationRevision
                                ? { ...item, unread: false }
                                : item,
                            ),
                          );
                          setNotificationSummary(null);
                        }
                        setNotificationReadError(read.kind !== 'success');
                        if (optionsRef.current.active) refresh();
                      }
                    })
                    .catch(() => undefined)
                    .finally(() => displayControllersRef.current.delete(acknowledgement));
                });
              } catch (error) {
                const candidate = error as {
                  readonly name?: unknown;
                  readonly path?: unknown;
                } | null;
                console.warn('[PinPop extraction result]', {
                  event: 'presentation-failed',
                  errorName: typeof candidate?.name === 'string' ? candidate.name : null,
                  errorPath: typeof candidate?.path === 'string' ? candidate.path : null,
                });
                selectedFlow.select(job.jobId);
                selectedFlow.observe(completionClientExtractionProgress(job), result.serverTimeMs);
                selectedFlow.fail();
                setResultState({ kind: 'transient-error', job });
                onUnavailable?.();
              }
            };
            if (!selectedFlow.complete(result.value, result.serverTimeMs, job, eligible, deliver)) {
              setResultState({ kind: 'transient-error', job });
            }
            return;
          }
          if (
            result.kind === 'problem' &&
            ['RESULT_NOT_READY', 'RESULT_FAILED', 'RESULT_EMPTY', 'RESULT_EXPIRED'].includes(
              result.problem.code,
            )
          ) {
            if (
              (job.status === 'FAILED' && result.problem.code === 'RESULT_FAILED') ||
              (job.status === 'NO_CANDIDATE' && result.problem.code === 'RESULT_EMPTY')
            ) {
              // Older jobs have no recovery payload. Stop offering a result that
              // the server has definitively rejected for this revision.
              const unavailable = new Set(unavailableResultKeysRef.current).add(resultKey);
              unavailableResultKeysRef.current = unavailable;
              setUnavailableResultKeys(unavailable);
            }
            if (canManuallyRecoverExtractionJob(job) &&
                ((job.status === 'FAILED' && result.problem.code === 'RESULT_FAILED') ||
                 (job.status === 'NO_CANDIDATE' && result.problem.code === 'RESULT_EMPTY'))) {
              selectedFlow.close();
              setResultState({ kind: 'manual-search', job });
            } else {
              selectedFlow.fail();
              setResultState({ kind: 'closed' });
              onUnavailable?.();
            }
            refresh();
            return;
          }
          if (result.kind === 'problem' && result.problem.code === 'RESULT_PROJECTION_INVALID') {
            invalidResultKeysRef.current.add(resultKey);
            selectedFlow.fail(true);
            setResultState({ kind: 'projection-invalid', job });
            onUnavailable?.();
            return;
          }
          console.warn('[PinPop extraction result]', {
            event: 'request-unsuccessful',
            kind: result.kind,
            problemCode:
              result.kind === 'problem' || result.kind === 'auth-problem'
                ? result.problem.code
                : null,
          });
          selectedFlow.fail();
          setResultState({ kind: 'transient-error', job });
          onUnavailable?.();
        })
        .catch((error) => {
          if (
            !controller.signal.aborted &&
            generation === generationRef.current &&
            selectedFlow.current(intent)
          ) {
            const candidate = error as { readonly name?: unknown; readonly path?: unknown } | null;
            console.warn('[PinPop extraction result]', {
              event: 'request-rejected',
              errorName: typeof candidate?.name === 'string' ? candidate.name : null,
              errorPath: typeof candidate?.path === 'string' ? candidate.path : null,
            });
            resultRequestRef.current = null;
            selectedFlow.fail();
            setResultState({ kind: 'transient-error', job });
            onUnavailable?.();
          }
        })
        .finally(() => releaseController(controller));
    },
    [
      selectedFlow,
      isCurrentReadyJob,
      refresh,
      releaseController,
      rememberJobs,
      rememberNotificationRead,
      trackedController,
    ],
  );

  const dismiss = useCallback(
    (job: ExtractionJob) => {
      const controller = trackedController();
      void portRef.current
        .dismissExtractionJob(job.jobId, controller.signal)
        .then((result) => {
          if (!controller.signal.aborted && result.kind === 'success') refresh();
        })
        .finally(() => releaseController(controller));
    },
    [refresh, releaseController, trackedController],
  );

  const openResolvedJob = useCallback(
    (jobId: string, onUnavailable?: () => void) => {
      if (!optionsRef.current.active || !optionsRef.current.authenticated || !foregroundRef.current)
        return;
      resultRequestRef.current?.abort();
      const intent = selectedFlow.select(jobId);
      selectedJobRef.current = jobId;
      const controller = trackedController();
      resultRequestRef.current = controller;
      const generation = generationRef.current;
      setActionError(null);
      setResultState({ kind: 'closed' });
      void readSelectedJob(jobId, controller.signal)
        .then((response) => {
          if (
            controller.signal.aborted ||
            generation !== generationRef.current ||
            !selectedFlow.current(intent)
          )
            return;
          if (response.kind !== 'success') {
            selectedFlow.fail();
            return;
          }
          const job = response.value;
          rememberJobs([job]);
          anchorRef.current = {
            serverTimeMs: response.serverTimeMs,
            monotonicReceiptMs: monotonicNow(),
          };
          setState((current) => ({
            kind: 'ready',
            items: mergeExtractionJobPage(
              current.kind === 'ready' ? current.items : current.retained,
              { schemaVersion: 'extraction-job-list.v1', items: [job], nextCursor: null },
              true,
            ),
            nextCursor: current.kind === 'ready' ? current.nextCursor : null,
          }));
          if (response.instagramAgeRestricted && canManuallyRecoverExtractionJob(job)) {
            selectedFlow.close();
            setResultState({ kind: 'manual-search', job, instagramAgeRestricted: true });
          } else if (canManuallyRecoverExtractionJob(job) && unavailableResultKeysRef.current.has(extractionResultKey(job))) {
            selectedFlow.close();
            setResultState({ kind: 'manual-search', job });
          } else if (canInspectExtractionResult(job, unavailableResultKeysRef.current))
            openResult(job, onUnavailable);
          else if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
            setResultState({ kind: 'waiting', job });
            refresh();
          } else if ('completion' in job && job.completion.outcome === 'UNAVAILABLE' && job.status === 'READY') closeResult();
          else setResultState({ kind: 'closed' });
        })
        .catch(() => {
          if (
            !controller.signal.aborted &&
            generation === generationRef.current &&
            selectedFlow.current(intent)
          )
            selectedFlow.fail();
        })
        .finally(() => releaseController(controller));
    },
    [
      closeResult,
      openResult,
      readSelectedJob,
      refresh,
      releaseController,
      rememberJobs,
      selectedFlow,
      trackedController,
    ],
  );
  const openNotification = useCallback(
    (item: ExtractionNotificationItem) => {
      rememberNotifications([item]);
      if ('completion' in item && (item.completion.outcome === 'AUTO_SAVED' || item.completion.outcome === 'UNAVAILABLE' && item.kind !== 'FAILED')) {
        markNotificationsRead([item]);
        return;
      }
      openResolvedJob(item.jobId);
    },
    [markNotificationsRead, openResolvedJob, rememberNotifications],
  );

  useEffect(() => {
    if (!selectedFlow.routed) selectedFlow.close();
    selectedJobRef.current = null;
    invalidResultKeysRef.current.clear();
    unavailableResultKeysRef.current = new Set();
    setUnavailableResultKeys(unavailableResultKeysRef.current);
    latestJobByIdRef.current.clear();
    jobSource.current = undefined; notificationSource.current = undefined;
    latestNotificationByIdRef.current.clear();
    acknowledgedNotificationRevisionByIdRef.current.clear();
    generationRef.current += 1;
    abortRequests();
    coalescerRef.current = new ExtractionRequestCoalescer<void>();
    resultRequestRef.current?.abort();
    resultRequestRef.current = null;
    setResultState({ kind: 'closed' });
    anchorRef.current = null;
    finalReadJobsRef.current.clear();
    setPollingExhaustedJobIds(new Set());
    const cleared: ExtractionQueueState = { kind: 'ready', items: [], nextCursor: null };
    stateRef.current = cleared;
    setState(cleared);
    setNotificationSummary(null);
    setNotificationItems([]);
    setNotificationError(false);
    notificationPageRef.current += 1;
    notificationAppendRef.current = null;
    notificationReadRef.current = null;
    setNotificationNextCursor(null);
    setNotificationLoadingMore(false);
    setNotificationReadBusy(false);
    setNotificationReadError(false);
    setActionError(null);
    if (!options.active || !options.authenticated) {
      return;
    }
    if (foregroundRef.current) refresh();
    return abortRequests;
  }, [abortRequests, options.active, options.authenticated, options.principalEpoch, options.projectionKey, refresh]);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      selectedFlow.close();
      for (const controller of displayControllersRef.current) controller.abort();
      displayControllersRef.current.clear();
    };
  }, [options.retryScopeEpoch ?? options.principalEpoch, options.authenticated]);

  useEffect(() => closeResult(), [closeResult, options.selectionScopeKey]);

  const previousSelectionScreen = useRef(options.selectionScreenActive);
  useEffect(() => {
    if (
      previousSelectionScreen.current === true &&
      options.selectionScreenActive === false &&
      !selectedFlow.routed
    )
      closeResult();
    previousSelectionScreen.current = options.selectionScreenActive;
  }, [closeResult, options.selectionScreenActive]);

  useEffect(() => {
    if (!options.active || !options.authenticated || !foreground || resultState.kind !== 'waiting')
      return;
    if (
      state.kind === 'error' ||
      pollingExhaustedJobIds.has(resultState.job.jobId) ||
      (state.kind === 'ready' &&
        (anchorRef.current === null ||
          estimateExtractionServerNow(anchorRef.current, monotonicNow()) === null))
    ) {
      selectedFlow.fail();
      setResultState({ kind: 'transient-error', job: resultState.job });
      return;
    }
    if (state.kind !== 'ready') return;
    const selected = state.items.find((item) => item.jobId === selectedJobRef.current);
    if (selected && canInspectExtractionResult(selected, unavailableResultKeysRef.current))
      openResult(selected);
    else if (selected && selected.status !== 'QUEUED' && selected.status !== 'PROCESSING')
      closeResult();
  }, [
    options.active,
    options.authenticated,
    foreground,
    resultState,
    state,
    pollingExhaustedJobIds,
    openResult,
    closeResult,
  ]);

  useEffect(() => {
    retryAttemptsRef.current.clear();
  }, [options.retryScopeEpoch ?? options.principalEpoch]);

  useEffect(() => {
    if (!options.active || !options.authenticated || !foreground || state.kind !== 'ready') return;
    const nonterminal = state.items.filter(
      (job) => job.status === 'QUEUED' || job.status === 'PROCESSING',
    );
    if (nonterminal.length === 0) return;
    const anchor = anchorRef.current;
    if (anchor === null) return;
    const serverNow = estimateExtractionServerNow(anchor, monotonicNow());
    if (serverNow === null) return;
    const decisions = nonterminal.map((job) => ({
      job,
      decision: decideCompletionClientExtractionPoll(job, serverNow, finalReadJobsRef.current.has(job.jobId)),
    }));
    const finalReads = decisions.filter(({ decision }) => decision.kind === 'FINAL_READ_NOW');
    if (finalReads.length > 0) {
      for (const { job } of finalReads) finalReadJobsRef.current.add(job.jobId);
      const timer = globalThis.setTimeout(refresh, 0);
      return () => globalThis.clearTimeout(timer);
    }
    const delays = decisions.flatMap(({ decision }) =>
      decision.kind === 'WAIT' ? [decision.delayMs] : [],
    );
    if (delays.length === 0) return;
    const timer = globalThis.setTimeout(refresh, Math.max(0, Math.min(...delays)));
    return () => globalThis.clearTimeout(timer);
  }, [foreground, options.active, options.authenticated, refresh, state]);

  useEffect(() => {
    const subscription = AppState.addEventListener('change', (next) => {
      const active = next === 'active';
      foregroundRef.current = active;
      setForeground(active);
      if (!active) {
        const pendingJob = selectedFlow.routed ? null : selectedFlow.jobId;
        closeResult();
        selectedJobRef.current = pendingJob;
        abortRequests();
        for (const controller of displayControllersRef.current) controller.abort();
        displayControllersRef.current.clear();
      } else if (options.active && options.authenticated) {
        optionsRef.current.onForeground?.();
        if (selectedJobRef.current) openResolvedJob(selectedJobRef.current);
        else refresh();
      }
    });
    return () => subscription.remove();
  }, [
    abortRequests,
    closeResult,
    openResolvedJob,
    options.active,
    options.authenticated,
    refresh,
    selectedFlow,
  ]);

  const projectNotification = (item: ExtractionNotificationItem): ExtractionNotificationItem => {
    const current = latestNotificationByIdRef.current.get(item.jobId) ?? item;
    const acknowledgedRevision =
      acknowledgedNotificationRevisionByIdRef.current.get(current.jobId) ?? 0;
    return current.unread && current.notificationRevision <= acknowledgedRevision
      ? { ...current, unread: false }
      : current;
  };
  const projectedNotificationItems = mergeExtractionNotifications(
    [],
    notificationItems.map(projectNotification),
  );
  const projectedNotificationSummary = (() => {
    if (notificationSummary === null) return null;
    if ('actionRequiredHighlight' in notificationSummary) {
      const action = notificationSummary.actionRequiredHighlight;
      const currentAction = action ? projectNotification(action) : null;
      if (currentAction && (currentAction.notificationRevision !== action!.notificationRevision || !currentAction.unread ||
          !hasExtractionCompletion(currentAction) || currentAction.completion.outcome !== 'ACTION_REQUIRED')) return null;
      return { ...notificationSummary, highlight: notificationSummary.highlight ? projectNotification(notificationSummary.highlight) : null } as ExtractionNotificationSummary;
    }
    const highlight = notificationSummary.highlight;
    if (highlight === null) return notificationSummary.readyCount > 0 ? null : notificationSummary;
    const current = projectNotification(highlight);
    if (
      current.notificationRevision !== highlight.notificationRevision ||
      current.kind !== highlight.kind ||
      current.unread !== highlight.unread
    ) {
      return null;
    }
    return notificationSummary;
  })();
  const projectedState: ExtractionQueueState =
    state.kind === 'ready'
      ? { ...state, items: currentVisibleJobs(state.items) }
      : { ...state, retained: currentVisibleJobs(state.retained) };

  const selectedPresentationActive=loadingState !== null || resultState.kind==='manual-search';
  useEffect(() => {
    optionsRef.current.onSelectionActiveChange?.(selectedPresentationActive);
  }, [selectedPresentationActive]);

  return {
    loadingState,
    state: projectedState,
    resultState,
    notificationItems: projectedNotificationItems,
    notificationError,
    notificationNextCursor,
    notificationLoadingMore,
    notificationReadBusy,
    notificationReadError,
    actionError,
    notificationSummary: projectedNotificationSummary,
    pollingExhaustedJobIds,
    unavailableResultKeys,
    refresh,
    loadMore,
    loadMoreNotifications,
    markNotificationsRead,
    markRecoveryDisplayed,
    openResult,
    closeResult,
    openNotification,
    openResolvedJob,
    retry,
    dismiss,
  };
}
