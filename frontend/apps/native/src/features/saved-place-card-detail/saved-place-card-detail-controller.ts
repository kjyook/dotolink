import {NaverFreshnessClock, projectNaverDirectInformation, applyNaverDirectCompletion} from './naver-direct-presentation';
import {naverPublicationCurrent, type NaverPublication, type NaverVisibilitySnapshot} from '../auth/place-projections';
import type {AnyNaverDirectSavedPlaceDetail as NaverDirectSavedPlaceDetail} from '@pinpop/shared/saved-place-card-detail-client';
import {
  activateSavedPlaceCardDetailAuthAction,
  activateSavedPlaceCardDetailDirections,
  activateSavedPlaceCardDetailExternal,
  activateSavedPlaceCardDetailPlaceholderControl,
  applySavedPlaceCardDetailAuth,
  backFromSavedPlaceCardDetail,
  cleanupSavedPlaceCardDetail,
  completeSavedPlaceCardDetail,
  completeSavedPlaceCardDetailAutomaticAuth,
  completeSavedPlaceCardDetailSessionConfirmation,
  createSavedPlaceCardDetailClientState,
  expireSavedPlaceCardDetailNotice,
  reachSavedPlaceCardDetailPollBoundary,
  reachSavedPlaceCardDetailPollSlot,
  refreshSavedPlaceCardDetailSeoulDay,
  rejectSavedPlaceCardDetailNativeOpener,
  retrySavedPlaceCardDetail,
  selectSavedPlaceCardDetailConfirmationSchedule,
  tickSavedPlaceCardDetailConfirmation,
  selectSavedPlaceCardDetailNextPollSchedule,
  selectSavedPlaceCardDetailPollBoundarySchedule,
  settleSavedPlaceCardDetailTimestamp,
  startSavedPlaceCardDetail,
  toggleSavedPlaceCardDetail,
  type SavedPlaceCardDetailAuthRuntimeIntent,
  type SavedPlaceCardDetailClientState,
  type SavedPlaceCardDetailDispatch,
  type SavedPlaceCardDetailDisclosureTarget,
  type SavedPlaceCardDetailExternalAction,
  type SavedPlaceCardDetailPlaceholderControlId,
  type SavedPlaceCardDetailPollSchedule,
  type SavedPlaceCardDetailRequestFence,
  type SavedPlaceCardDetailTransition,
} from '@pinpop/shared/saved-place-card-detail-client';

import type {
  NativeSavedPlaceDetailAuthCleanupMarker,
  NativeSavedPlaceCardDetailRequestResult,
  NativeSavedPlaceForegroundResult,
  NativeSavedPlaceSessionStepResult,
} from '../auth';
import {
  projectNativeDetailPresentation,
  projectNativeSocialDetail,
  type NativeDetailPresentation,
} from './native-detail-presentation';

type TimerHandle = ReturnType<typeof globalThis.setTimeout>;
type Listener = () => void;

export interface NativeSavedPlaceCardDetailRuntimePort {
  readonly onDirectionsRequested?: () => void;
  readonly monotonicNow?: () => number;
  readonly currentPlaceProjectionContext?: () => string;
  readonly currentNaverVisibility?: () => NaverVisibilitySnapshot | undefined;
  readonly request: (
    dispatch: SavedPlaceCardDetailDispatch,
    signal: AbortSignal,
  ) => Promise<NativeSavedPlaceCardDetailRequestResult>;
  readonly recoverAuth: (
    intent: Extract<SavedPlaceCardDetailAuthRuntimeIntent, { type: 'RUN_AUTOMATIC_AUTH' }>,
    expectedPrincipalEpoch: number,
  ) => Promise<NativeSavedPlaceSessionStepResult>;
  readonly confirmSession: (
    expectedPrincipalEpoch: number,
  ) => Promise<NativeSavedPlaceSessionStepResult>;
  readonly handoffAuth: (
    intent: Extract<
      SavedPlaceCardDetailAuthRuntimeIntent,
      { type: 'LOGIN' | 'SHOW_POLICY_CONSENT' }
    >,
    expectedPrincipalEpoch: number,
  ) => Promise<void>;
  readonly openExternal: (url: string) => Promise<void>;
  readonly now: () => number;
  readonly setTimeout: (callback: () => void, delayMs: number) => TimerHandle;
  readonly clearTimeout: (handle: TimerHandle) => void;
  readonly onBackToArchive: () => void;
  readonly onPrincipalUnavailable: () => void;
}

function sameRequestFence(
  left: SavedPlaceCardDetailRequestFence,
  right: SavedPlaceCardDetailRequestFence,
): boolean {
  return (
    left.cardId === right.cardId &&
    left.principalEpoch === right.principalEpoch &&
    left.detailGeneration === right.detailGeneration &&
    left.logicalDispatch === right.logicalDispatch
  );
}

function scheduleKey(schedule: SavedPlaceCardDetailPollSchedule | null): string | null {
  if (schedule === null) return null;
  return [
    schedule.kind,
    schedule.epochMs,
    schedule.slotIndex ?? '-',
    schedule.fence.cardId,
    schedule.fence.principalEpoch,
    schedule.fence.detailGeneration,
    schedule.fence.t0EpochMs,
  ].join(':');
}

export class NativeSavedPlaceCardDetailController {
  private state: SavedPlaceCardDetailClientState;
  private readonly listeners = new Set<Listener>();
  private activeTransport: Readonly<{
    fence: SavedPlaceCardDetailRequestFence;
    controller: AbortController;
  }> | null = null;
  private slotTimer: Readonly<{ key: string; handle: TimerHandle }> | null = null;
  private boundaryTimer: Readonly<{ key: string; handle: TimerHandle }> | null = null;
  private confirmationTimer: Readonly<{ key: string; handle: TimerHandle }> | null = null;
  private noticeTimer: Readonly<{ generation: number; handle: TimerHandle }> | null = null;
  private seoulTimer: Readonly<{
    epochMs: number;
    businessHours: NonNullable<SavedPlaceCardDetailClientState['presentation']>['businessHours'];
    handle: TimerHandle;
  }> | null = null;
  private started = false;
  private closed = false;
  private disposed = false;
  private lastForegroundGeneration = 0;
  private detailPresentation: NativeDetailPresentation | null = null;
  private naverDirect: (NaverDirectSavedPlaceDetail | NonNullable<Extract<NativeSavedPlaceCardDetailRequestResult, {kind: 'tiktok-detail' | 'social-detail'}>['naverDirect']>) | undefined;
  private naverPublication: NaverPublication | undefined;
  private freshnessClock = new NaverFreshnessClock();
  private monotonicNow = () => this.port.monotonicNow?.() ?? this.port.now();
  private naverCurrent = () => naverPublicationCurrent(this.port.currentNaverVisibility?.(), this.naverPublication, String(this.cardId));
  applyNaverVisibility(): void {
    if (this.naverDirect === undefined || this.naverDirect.enrichment === null || this.naverCurrent()) return;
    this.naverDirect = {...this.naverDirect, enrichment: null, freshness: null};
    this.state = {...this.state, phase: 'ENRICHMENT_ABSENT', poll: createSavedPlaceCardDetailClientState(this.state.principalEpoch).poll,
      presentation: this.state.presentation === null ? null : {...this.state.presentation, phase: 'ENRICHMENT_ABSENT', statusMessage: null}};
    this.syncTimers();
    this.publish();
  }

  constructor(
    principalEpoch: number,
    private cardId: unknown,
    private port: NativeSavedPlaceCardDetailRuntimePort,
    private reduceMotion: boolean = true,
    private readonly placeProfile?: import('@pinpop/shared').PlaceEffectiveProfile,
  ) {
    this.state = createSavedPlaceCardDetailClientState(principalEpoch);
  }

  snapshot = (): SavedPlaceCardDetailClientState => this.state;

  presentationDetails = (): NativeDetailPresentation | null => this.detailPresentation === null ? null :
    {...this.detailPresentation, ...(this.naverDirect === undefined ? {} : {naverDirect: this.naverCurrent()
      ? projectNaverDirectInformation(this.naverDirect, this.freshnessClock.now(this.monotonicNow()), this.state.phase === 'PREPARING_DELAYED') : null})};

  subscribe = (listener: Listener): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  updatePort(port: NativeSavedPlaceCardDetailRuntimePort): void {
    this.port = port;
  }

  updateReduceMotion(reduceMotion: boolean): void {
    this.reduceMotion = reduceMotion;
  }

  applyCurrentAuthCleanup(marker: NativeSavedPlaceDetailAuthCleanupMarker): void {
    if (this.disposed) return;
    const request = this.state.activeRequest;
    if (
      request === null ||
      marker.previousPrincipalEpoch !== request.fence.principalEpoch ||
      marker.principalEpoch <= marker.previousPrincipalEpoch
    ) {
      return;
    }
    if (
      this.activeTransport !== null &&
      sameRequestFence(this.activeTransport.fence, request.fence)
    ) {
      this.activeTransport.controller.abort();
      this.activeTransport = null;
    }
    this.commit(
      applySavedPlaceCardDetailAuth(this.state, {
        fence: request.fence,
        code: marker.code,
        channel: 'native',
        retryNotBeforeEpochMs: marker.retryNotBeforeEpochMs,
        principalEpochAfterCleanup: marker.principalEpoch,
      }),
    );
  }

  start(principalEpoch: number): void {
    if (this.started || this.disposed) return;
    this.started = true;
    this.commit(startSavedPlaceCardDetail(this.state, { cardId: this.cardId, principalEpoch }));
  }

  replaceCard(cardId: unknown, principalEpoch: number): void {
    if (this.disposed || this.closed) return;
    if (principalEpoch !== this.state.principalEpoch) {
      this.started = true;
      this.closed = true;
      this.commit(cleanupSavedPlaceCardDetail(this.state, 'PRINCIPAL_CHANGE', principalEpoch));
      this.port.onPrincipalUnavailable();
      return;
    }
    if (Object.is(cardId, this.cardId)) return;
    this.started = true;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'CARD_ID_CHANGE', principalEpoch));
    this.freshnessClock = new NaverFreshnessClock();
    this.naverDirect = undefined;
    this.naverPublication = undefined;
    this.cardId = cardId;
    this.commit(startSavedPlaceCardDetail(this.state, { cardId, principalEpoch }));
  }

  updatePrincipalEpoch(principalEpoch: number): void {
    if (this.disposed || this.closed || principalEpoch === this.state.principalEpoch) return;
    this.started = true;
    this.closed = true;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'PRINCIPAL_CHANGE', principalEpoch));
    this.port.onPrincipalUnavailable();
  }

  background(principalEpoch: number): void {
    if (this.disposed || this.closed) return;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'NATIVE_BACKGROUND', principalEpoch));
  }

  foreground(result: NativeSavedPlaceForegroundResult, principalEpoch: number): void {
    if (this.disposed || this.closed || result.generation <= this.lastForegroundGeneration) return;
    this.lastForegroundGeneration = result.generation;
    if (
      result.outcome !== 'SAME' ||
      result.principalEpoch !== principalEpoch ||
      result.principalEpoch !== this.state.principalEpoch
    ) {
      this.started = true;
      this.closed = true;
      this.commit(cleanupSavedPlaceCardDetail(this.state, 'PRINCIPAL_CHANGE', principalEpoch));
      this.port.onPrincipalUnavailable();
      return;
    }
    if (!this.started) {
      this.started = true;
      this.commit(
        startSavedPlaceCardDetail(this.state, {
          cardId: this.cardId,
          principalEpoch: result.principalEpoch,
        }),
      );
      return;
    }
    this.commit(
      startSavedPlaceCardDetail(this.state, {
        cardId: this.cardId,
        principalEpoch: result.principalEpoch,
        cause: 'FOREGROUND_RESUME',
      }),
    );
  }

  retry(): void {
    this.commit(retrySavedPlaceCardDetail(this.state, this.port.now()));
  }

  toggle(target: SavedPlaceCardDetailDisclosureTarget): void {
    this.commit(toggleSavedPlaceCardDetail(this.state, target));
  }

  activatePlaceholder(controlId: SavedPlaceCardDetailPlaceholderControlId): void {
    this.commit(activateSavedPlaceCardDetailPlaceholderControl(this.state, controlId));
  }

  activateExternal(action: SavedPlaceCardDetailExternalAction): void {
    if (this.disposed || this.closed) return;
    const transition = activateSavedPlaceCardDetailExternal(this.state, action);
    const isDirections = action === this.state.presentation?.directionsAction;
    this.commit(transition);
    if (isDirections && transition.effect?.type === 'OPEN_VERIFIED_EXTERNAL_URL') {
      try { this.port.onDirectionsRequested?.(); } catch { /* Observation cannot block navigation. */ }
    }
  }

  activateAuth(): void {
    const action = this.state.auth?.action;
    this.commit(
      action?.type === 'RETRY'
        ? retrySavedPlaceCardDetail(this.state, this.port.now())
        : activateSavedPlaceCardDetailAuthAction(this.state, 'native'),
    );
  }

  directions(expected: SavedPlaceCardDetailClientState): string | null {
    if (this.disposed || this.closed || this.state !== expected) return null;
    const action = expected.presentation?.directionsAction;
    if (action?.id !== 'START_SAVED_PLACE_WALKING_ROUTE') return null;
    const next = activateSavedPlaceCardDetailDirections(this.state, action);
    if (next.rootIntent?.type !== 'START_SAVED_PLACE_WALKING_ROUTE') return null;
    this.commit(next); // Invalidate the captured callback before transferring ownership.
    try { this.port.onDirectionsRequested?.(); } catch { /* Observation cannot block navigation. */ }
    return next.rootIntent.cardId;
  }

  back(): void {
    if (this.disposed || this.closed) return;
    this.started = true;
    this.closed = true;
    this.commit(backFromSavedPlaceCardDetail(this.state));
  }

  dispose(): void {
    if (this.disposed) return;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'UNMOUNT'));
    this.disposed = true;
    this.clearAllTimers();
    this.activeTransport?.controller.abort();
    this.activeTransport = null;
    this.listeners.clear();
  }

  private publish(): void {
    if (this.disposed) return;
    for (const listener of this.listeners) listener();
  }

  private commit(transition: SavedPlaceCardDetailTransition): void {
    if (this.disposed) return;
    const effect = transition.effect;
    // External actions emit a platform-local notice; placeholder/opener failure
    // transitions already carry their notice in the shared state.
    if (effect?.type === 'SHOW_LOCAL_NOTICE' && transition.state.notice === this.state.notice) {
      const generation = transition.state.noticeGeneration + 1;
      if (!Number.isSafeInteger(generation)) throw new RangeError('Invalid notice generation');
      this.state = Object.freeze({
        ...transition.state,
        noticeGeneration: generation,
        notice: Object.freeze({
          generation,
          message: effect.message,
          durationMs: effect.durationMs,
        }),
      });
    } else {
      this.state = transition.state;
    }
    if (this.state.presentation === null) { this.detailPresentation = null; this.naverDirect = undefined; this.naverPublication = undefined; }
    if (
      transition.transportRuntime !== null &&
      this.activeTransport !== null &&
      sameRequestFence(this.activeTransport.fence, transition.transportRuntime.fence)
    ) {
      this.activeTransport.controller.abort();
      this.activeTransport = null;
    }
    this.publish();
    this.syncTimers();
    if (transition.dispatch !== null) void this.execute(transition.dispatch);
    if (transition.effect?.type === 'OPEN_VERIFIED_EXTERNAL_URL') {
      void this.openExternal(transition.effect.url, transition.effect.openerAttemptGeneration);
    }
    if (transition.authRuntime !== null) void this.runAuth(transition.authRuntime);
    if (
      transition.authRuntime?.type === 'LOGIN' ||
      transition.authRuntime?.type === 'SHOW_POLICY_CONSENT'
    ) {
      this.started = true;
      this.closed = true;
    }
    if (transition.rootIntent?.type === 'BACK_TO_ARCHIVE') this.port.onBackToArchive();
  }

  private async execute(dispatch: SavedPlaceCardDetailDispatch): Promise<void> {
    if (this.disposed) return;
    const projectionContext = this.port.currentPlaceProjectionContext?.();
    const controller = new AbortController();
    this.activeTransport = { fence: dispatch.fence, controller };
    let result: NativeSavedPlaceCardDetailRequestResult;
    try {
      result = await this.port.request(dispatch, controller.signal);
    } catch {
      if (controller.signal.aborted || this.disposed) return;
      result = {
        kind: 'detail',
        result: {
          kind: 'DETAIL_REQUEST_FAILURE',
          failure: { kind: 'TRANSPORT', retryable: true },
        },
      };
    }
    if (this.disposed || controller.signal.aborted || result.kind === 'stale' || projectionContext !== this.port.currentPlaceProjectionContext?.()) return;
    if (
      this.activeTransport !== null &&
      sameRequestFence(this.activeTransport.fence, dispatch.fence)
    ) {
      this.activeTransport = null;
    }
    const completedAtEpochMs = this.port.now();
    const boundary = selectSavedPlaceCardDetailPollBoundarySchedule(this.state);
    if (boundary !== null && completedAtEpochMs >= boundary.epochMs) {
      this.commit(reachSavedPlaceCardDetailPollBoundary(this.state, boundary, completedAtEpochMs));
      return;
    }
    if (result.kind === 'auth') {
      this.commit(
        applySavedPlaceCardDetailAuth(this.state, {
          fence: dispatch.fence,
          code: result.code,
          channel: 'native',
          retryNotBeforeEpochMs: result.retryNotBeforeEpochMs,
          principalEpochAfterCleanup: result.principalEpochAfterCleanup,
        }),
      );
      return;
    }
    if (result.kind === 'tiktok-detail' || result.kind === 'social-detail') {
      const previous = this.state;
      if (!previous.activeRequest || !sameRequestFence(previous.activeRequest.fence, dispatch.fence)) return;
      const presentation = projectNativeSocialDetail(result.detail, this.reduceMotion);
      const {sources} = result.detail.detail;
      const legacy = {...result.detail, schemaVersion: 'saved-place-detail.neutral.v2' as const,
        detail: {...result.detail.detail, sources: {...sources, items: sources.items.filter(item => item.platform !== 'TIKTOK' && item.platform !== 'YOUTUBE')}},
        sourceInformation: null};
      this.detailPresentation = projectNativeDetailPresentation(legacy);
      this.naverPublication = result.publication;
      this.naverDirect = result.naverDirect;
      let transition: SavedPlaceCardDetailTransition = {
        state: {...previous, phase: presentation.phase, activeRequest: null, auth: null, authOperationFence: null,
          presentation, poll: {confirmationElapsedSeconds: 0, t0EpochMs: null, boundaryEpochMs: null, nextAnchoredSlotIndex: 1, logicalDispatchCount: 0}},
        dispatch: null, effect: null, rootIntent: null, authRuntime: null, transportRuntime: null,
      };
      if (this.naverDirect) {
        if (!this.naverCurrent()) this.naverDirect = {...this.naverDirect, enrichment: null, freshness: null};
        this.freshnessClock.accept(this.naverDirect.freshness?.evaluatedAt, this.monotonicNow());
        transition = applyNaverDirectCompletion(previous, transition, this.naverDirect, completedAtEpochMs);
      }
      this.commit(transition);
      return;
    }
    const completion = {
      fence: dispatch.fence,
      result: result.result,
      completedAtEpochMs,
      presentation: { reduceMotion: this.reduceMotion, placeProfile: this.placeProfile },
    } as const;
    const slot = selectSavedPlaceCardDetailNextPollSchedule(this.state);
    const coincident =
      boundary?.epochMs === completedAtEpochMs
        ? boundary
        : slot?.epochMs === completedAtEpochMs
          ? slot
          : null;
    let transition =
      coincident !== null && result.naverDirect === undefined
        ? settleSavedPlaceCardDetailTimestamp(this.state, {
            schedule: coincident,
            firedAtEpochMs: completedAtEpochMs,
            completion,
          })
        : completeSavedPlaceCardDetail(this.state, completion);
    if (transition.state !== this.state && transition.state.presentation !== null && result.result.kind === 'DETAIL_RESPONSE') {
      this.detailPresentation = projectNativeDetailPresentation(result.result.response);
      this.naverPublication = result.publication;
      this.naverDirect = result.naverDirect;
      if (this.naverDirect !== undefined) {
        if (!this.naverCurrent()) this.naverDirect = {...this.naverDirect, enrichment: null, freshness: null};
        this.freshnessClock.accept(this.naverDirect.freshness?.evaluatedAt, this.monotonicNow());
        transition = applyNaverDirectCompletion(this.state, transition, this.naverDirect, completedAtEpochMs);
        if (coincident?.kind === 'SLOT') transition = reachSavedPlaceCardDetailPollSlot(transition.state, coincident, completedAtEpochMs);
      }
    }
    this.commit(transition);
  }

  private async openExternal(url: string, generation: number): Promise<void> {
    try {
      await this.port.openExternal(url);
    } catch {
      if (!this.disposed) {
        this.commit(rejectSavedPlaceCardDetailNativeOpener(this.state, generation));
      }
    }
  }

  private async runAuth(intent: SavedPlaceCardDetailAuthRuntimeIntent): Promise<void> {
    if (intent.type === 'RUN_AUTOMATIC_AUTH') {
      let outcome: NativeSavedPlaceSessionStepResult;
      try {
        outcome = await this.port.recoverAuth(intent, intent.fence.principalEpoch);
      } catch {
        outcome = 'failed';
      }
      if (this.disposed) return;
      if (outcome === 'not-started') return;
      this.commit(
        completeSavedPlaceCardDetailAutomaticAuth(
          this.state,
          intent.fence,
          outcome === 'completed' ? 'SUCCEEDED' : 'FAILED',
        ),
      );
      return;
    }
    if (intent.type === 'CONFIRM_SESSION') {
      let outcome: NativeSavedPlaceSessionStepResult;
      try {
        outcome = await this.port.confirmSession(intent.fence.principalEpoch);
      } catch {
        outcome = 'failed';
      }
      if (this.disposed) return;
      this.commit(
        completeSavedPlaceCardDetailSessionConfirmation(
          this.state,
          intent.fence,
          outcome === 'completed'
            ? 'COMPLETED'
            : outcome === 'not-started'
              ? 'NOT_STARTED'
              : 'FAILED',
        ),
      );
      return;
    }
    try {
      await this.port.handoffAuth(intent, this.state.principalEpoch);
    } catch {
      // Login and policy are one-way handoffs; detail was already purged and closed.
    }
  }

  private syncTimers(): void {
    this.syncPollTimer('SLOT');
    this.syncPollTimer('BOUNDARY');
    this.syncConfirmationTimer();
    this.syncNoticeTimer();
    this.syncSeoulTimer();
  }

  private syncConfirmationTimer(): void {
    const schedule = selectSavedPlaceCardDetailConfirmationSchedule(this.state);
    const key = schedule === null ? null : [
      schedule.fence.cardId, schedule.fence.principalEpoch,
      schedule.fence.detailGeneration, schedule.fence.t0EpochMs, schedule.epochMs,
    ].join(':');
    if (this.confirmationTimer?.key === key) return;
    if (this.confirmationTimer !== null) this.port.clearTimeout(this.confirmationTimer.handle);
    this.confirmationTimer = null;
    if (schedule === null || key === null) return;
    const nowEpochMs = this.port.now();
    if (!Number.isSafeInteger(nowEpochMs) || nowEpochMs < 0) return;
    const handle = this.port.setTimeout(() => {
      if (this.disposed || this.confirmationTimer?.key !== key) return;
      this.confirmationTimer = null;
      this.commit(tickSavedPlaceCardDetailConfirmation(this.state, schedule, this.port.now()));
    }, Math.max(0, schedule.epochMs - nowEpochMs));
    this.confirmationTimer = { key, handle };
  }

  private syncPollTimer(kind: 'SLOT' | 'BOUNDARY'): void {
    const schedule =
      kind === 'SLOT'
        ? selectSavedPlaceCardDetailNextPollSchedule(this.state)
        : selectSavedPlaceCardDetailPollBoundarySchedule(this.state);
    const selected = schedule?.kind === kind ? schedule : null;
    const key = scheduleKey(selected);
    const current = kind === 'SLOT' ? this.slotTimer : this.boundaryTimer;
    if (current?.key === key) return;
    if (current !== null) this.port.clearTimeout(current.handle);
    if (kind === 'SLOT') this.slotTimer = null;
    else this.boundaryTimer = null;
    if (selected === null || key === null) return;
    const handle = this.port.setTimeout(
      () => {
        const firedAtEpochMs = this.port.now();
        const run = () => {
          if (this.disposed) return;
          if (kind === 'SLOT' && this.slotTimer?.key === key) this.slotTimer = null;
          if (kind === 'BOUNDARY' && this.boundaryTimer?.key === key) {
            this.boundaryTimer = null;
          }
          this.commit(
            kind === 'SLOT'
              ? reachSavedPlaceCardDetailPollSlot(this.state, selected, firedAtEpochMs)
              : reachSavedPlaceCardDetailPollBoundary(this.state, selected, firedAtEpochMs),
          );
        };
        if (kind === 'SLOT') {
          if (this.slotTimer?.key !== key) return;
          // Give every completion stamped at this anchored epoch one task turn to reduce first.
          // The reducer still receives the captured anchored firing time, and cleanup can cancel
          // this tracked settle timer before it runs.
          const settleHandle = this.port.setTimeout(run, 0);
          this.slotTimer = { key, handle: settleHandle };
          return;
        }
        run();
      },
      Math.max(0, selected.epochMs - this.port.now()),
    );
    const next = { key, handle };
    if (kind === 'SLOT') this.slotTimer = next;
    else this.boundaryTimer = next;
  }

  private syncNoticeTimer(): void {
    const notice = this.state.notice;
    if (notice === null) {
      if (this.noticeTimer !== null) this.port.clearTimeout(this.noticeTimer.handle);
      this.noticeTimer = null;
      return;
    }
    if (this.noticeTimer?.generation === notice.generation) return;
    if (this.noticeTimer !== null) this.port.clearTimeout(this.noticeTimer.handle);
    const handle = this.port.setTimeout(() => {
      if (!this.disposed) {
        this.commit(expireSavedPlaceCardDetailNotice(this.state, notice.generation));
      }
    }, notice.durationMs);
    this.noticeTimer = { generation: notice.generation, handle };
  }

  private syncSeoulTimer(): void {
    const businessHours = this.state.presentation?.businessHours ?? null;
    const epochMs = businessHours?.nextSeoulMidnightEpochMs ?? null;
    if (businessHours === null || epochMs === null) {
      if (this.seoulTimer !== null) this.port.clearTimeout(this.seoulTimer.handle);
      this.seoulTimer = null;
      return;
    }
    if (this.seoulTimer?.epochMs === epochMs && this.seoulTimer.businessHours === businessHours) {
      return;
    }
    if (this.seoulTimer !== null) this.port.clearTimeout(this.seoulTimer.handle);
    const handle = this.port.setTimeout(
      () => {
        if (
          this.disposed ||
          this.state.presentation === null ||
          this.seoulTimer?.businessHours !== businessHours
        ) {
          return;
        }
        this.seoulTimer = null;
        const refreshed = refreshSavedPlaceCardDetailSeoulDay(
          this.state.presentation,
          this.port.now(),
        );
        if (refreshed !== this.state.presentation) {
          this.state = Object.freeze({ ...this.state, presentation: refreshed });
          this.publish();
          this.syncTimers();
        }
      },
      Math.max(0, epochMs - this.port.now()),
    );
    this.seoulTimer = { epochMs, businessHours, handle };
  }

  private clearAllTimers(): void {
    if (this.confirmationTimer !== null) this.port.clearTimeout(this.confirmationTimer.handle);
    this.confirmationTimer = null;
    if (this.slotTimer !== null) this.port.clearTimeout(this.slotTimer.handle);
    if (this.boundaryTimer !== null) this.port.clearTimeout(this.boundaryTimer.handle);
    if (this.noticeTimer !== null) this.port.clearTimeout(this.noticeTimer.handle);
    if (this.seoulTimer !== null) this.port.clearTimeout(this.seoulTimer.handle);
    this.slotTimer = null;
    this.boundaryTimer = null;
    this.noticeTimer = null;
    this.seoulTimer = null;
  }
}
