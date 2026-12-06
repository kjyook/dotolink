import {
  projectWebDetailPresentation,
  projectWebTikTokDetail,
  type WebDetailPresentation,
} from './web-detail-presentation';
import {
  activateSavedPlaceCardDetailAuthAction,
  activateSavedPlaceCardDetailDirections,
  activateSavedPlaceCardDetailPlaceholderControl,
  applySavedPlaceCardDetailAuth,
  backFromSavedPlaceCardDetail,
  cleanupSavedPlaceCardDetail,
  completeSavedPlaceCardDetail,
  completeSavedPlaceCardDetailAutomaticAuth,
  completeSavedPlaceCardDetailSessionConfirmation,
  createSavedPlaceCardDetailClientState,
  expireSavedPlaceCardDetailNotice,
  projectSavedPlaceCardDetailAuthProblem,
  reachSavedPlaceCardDetailPollBoundary,
  reachSavedPlaceCardDetailPollSlot,
  refreshSavedPlaceCardDetailSeoulDay,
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
  type SavedPlaceCardDetailPlaceholderControlId,
  type SavedPlaceCardDetailPollSchedule,
  type SavedPlaceCardDetailRequestFence,
  type SavedPlaceCardDetailTransition,
} from '@pinpop/shared/saved-place-card-detail-client';

import type { WebSavedPlaceCardDetailRequestResult } from './saved-place-card-detail-request';

type Listener = () => void;
type Timer = number;

export interface WebSavedPlaceCardDetailRuntimePort {
  readonly request: (
    dispatch: SavedPlaceCardDetailDispatch,
    signal: AbortSignal,
  ) => Promise<WebSavedPlaceCardDetailRequestResult>;
  readonly handleAuthProjection: (
    projection: ReturnType<typeof projectSavedPlaceCardDetailAuthProblem>['sourceProjection'],
  ) => void;
  readonly recoverAuth: (
    intent: Extract<SavedPlaceCardDetailAuthRuntimeIntent, { type: 'RUN_AUTOMATIC_AUTH' }>,
    expectedPrincipalEpoch: number,
  ) => Promise<boolean>;
  readonly confirmSession: (expectedPrincipalEpoch: number) => Promise<boolean>;
  readonly login: () => Promise<WebSavedPlaceCardDetailAuthHandoffOutcome>;
  readonly submitPolicy: () => Promise<WebSavedPlaceCardDetailAuthHandoffOutcome>;
  readonly currentPrincipalEpoch: () => number;
  readonly navigateArchive: () => void;
  readonly now: () => number;
}

export type WebSavedPlaceCardDetailAuthHandoffOutcome =
  'REDIRECTED' | 'SUCCEEDED' | 'FAILED' | 'UNCHANGED';

export interface WebSavedPlaceCardDetailAuthStateSnapshot {
  readonly kind: string;
  readonly account?: { readonly policyAcceptanceRequired?: boolean };
}

export function classifyWebSavedPlaceCardDetailAuthHandoff(input: {
  readonly operation: 'LOGIN' | 'SHOW_POLICY_CONSENT';
  readonly before: WebSavedPlaceCardDetailAuthStateSnapshot;
  readonly after: WebSavedPlaceCardDetailAuthStateSnapshot;
  readonly locationChanged: boolean;
}): WebSavedPlaceCardDetailAuthHandoffOutcome {
  if (input.operation === 'LOGIN' && input.locationChanged) {
    return 'REDIRECTED';
  }
  if (input.after === input.before) return 'UNCHANGED';
  if (input.operation === 'LOGIN' && input.after.kind === 'redirecting') return 'REDIRECTED';
  if (input.after.kind === 'retryable-error' || input.after.kind === 'terminal-error') {
    return 'FAILED';
  }
  if (
    input.operation === 'SHOW_POLICY_CONSENT' &&
    input.after.kind === 'authenticated' &&
    input.after.account?.policyAcceptanceRequired === false
  ) {
    return 'SUCCEEDED';
  }
  return 'UNCHANGED';
}

function sameFence(
  left: SavedPlaceCardDetailRequestFence,
  right: SavedPlaceCardDetailRequestFence,
) {
  return (
    left.cardId === right.cardId &&
    left.principalEpoch === right.principalEpoch &&
    left.detailGeneration === right.detailGeneration &&
    left.logicalDispatch === right.logicalDispatch
  );
}

function scheduleKey(value: SavedPlaceCardDetailPollSchedule | null) {
  if (value === null) return null;
  return `${value.kind}:${value.epochMs}:${value.slotIndex ?? '-'}:${value.fence.cardId}:${value.fence.principalEpoch}:${value.fence.detailGeneration}`;
}

export class WebSavedPlaceCardDetailController {
  private state: SavedPlaceCardDetailClientState;
  private readonly listeners = new Set<Listener>();
  private activeTransport: {
    fence: SavedPlaceCardDetailRequestFence;
    controller: AbortController;
  } | null = null;
  private slotTimer: { key: string; handle: Timer } | null = null;
  private boundaryTimer: { key: string; handle: Timer } | null = null;
  private confirmationTimer: { key: string; handle: Timer } | null = null;
  private noticeTimer: { generation: number; handle: Timer } | null = null;
  private seoulTimer: {
    epochMs: number;
    hours: NonNullable<SavedPlaceCardDetailClientState['presentation']>['businessHours'];
    handle: Timer;
  } | null = null;
  private disposed = false;
  private webPresentation: WebDetailPresentation | null = null;
  presentationDetails = () => this.webPresentation;
  private started = false;
  private closed = false;
  private authRuntimeGeneration = 0;
  private lifecycleGeneration = 0;
  private authHandoffInFlight = false;
  private currentAuthCleanupInProgress = false;
  private port: WebSavedPlaceCardDetailRuntimePort | null;

  constructor(
    principalEpoch: number,
    private readonly cardId: unknown,
    port: WebSavedPlaceCardDetailRuntimePort | null,
    private reduceMotion = false,
  ) {
    this.port = port;
    this.state = createSavedPlaceCardDetailClientState(principalEpoch);
  }

  snapshot = () => this.state;
  subscribe = (listener: Listener) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  updatePort(port: WebSavedPlaceCardDetailRuntimePort) {
    this.port = port;
    if (this.disposed) {
      this.state = createSavedPlaceCardDetailClientState(port.currentPrincipalEpoch());
      this.disposed = false;
      this.started = false;
      this.closed = false;
      this.authHandoffInFlight = false;
      this.currentAuthCleanupInProgress = false;
      this.lifecycleGeneration += 1;
      this.publish();
    }
  }
  private runtimePort() {
    if (this.port === null) throw new Error('Saved-place detail runtime port is not bound');
    return this.port;
  }
  updateReduceMotion(value: boolean) {
    this.reduceMotion = value;
  }
  start() {
    if (this.disposed || this.started || this.closed) return;
    this.started = true;
    this.commit(
      startSavedPlaceCardDetail(this.state, {
        cardId: this.cardId,
        principalEpoch: this.state.principalEpoch,
      }),
    );
  }
  unavailableBeforeStart() {
    if (this.disposed || this.started) return;
    this.started = true;
    this.closed = true;
    this.authRuntimeGeneration += 1;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'UNMOUNT'));
    this.runtimePort().navigateArchive();
  }
  retry() {
    if (this.disposed || this.closed) return;
    this.commit(retrySavedPlaceCardDetail(this.state, this.runtimePort().now()));
  }
  toggle(target: SavedPlaceCardDetailDisclosureTarget) {
    if (this.disposed || this.closed) return;
    this.commit(toggleSavedPlaceCardDetail(this.state, target));
  }
  placeholder(controlId: SavedPlaceCardDetailPlaceholderControlId) {
    if (this.disposed || this.closed) return;
    this.commit(activateSavedPlaceCardDetailPlaceholderControl(this.state, controlId));
  }
  authAction() {
    if (this.disposed || this.closed || this.authHandoffInFlight) return;
    if (this.state.auth?.action?.type === 'RETRY') {
      this.retry();
      return;
    }
    this.commit(activateSavedPlaceCardDetailAuthAction(this.state, 'web'));
  }
  principalChanged(principalEpoch: number) {
    if (this.disposed || this.closed) return;
    if (principalEpoch === this.state.principalEpoch) return;
    if (!this.started) {
      this.state = createSavedPlaceCardDetailClientState(principalEpoch);
      this.publish();
      return;
    }
    this.closed = true;
    this.authRuntimeGeneration += 1;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'PRINCIPAL_CHANGE', principalEpoch));
    this.runtimePort().navigateArchive();
  }
  providerPrincipalCleanup() {
    if (this.disposed || this.closed || this.currentAuthCleanupInProgress) return;
    this.closed = true;
    this.authRuntimeGeneration += 1;
    const nextEpoch = this.state.principalEpoch + 1;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'PRINCIPAL_CHANGE', nextEpoch));
    this.runtimePort().navigateArchive();
  }
  directions(expected: SavedPlaceCardDetailClientState): string | null {
    if (this.disposed || this.closed || this.state !== expected) return null;
    if (expected.presentation?.origin === 'NAVER') return null;
    const action = expected.presentation?.directionsAction;
    if (action?.id !== 'START_SAVED_PLACE_WALKING_ROUTE') return null;
    const next = activateSavedPlaceCardDetailDirections(this.state, action);
    if (next.rootIntent?.type !== 'START_SAVED_PLACE_WALKING_ROUTE') return null;
    this.commit(next); // Invalidate the captured callback before transferring ownership.
    return next.rootIntent.cardId;
  }

  back() {
    if (this.disposed || this.closed) return;
    this.started = true;
    this.closed = true;
    this.authRuntimeGeneration += 1;
    this.commit(backFromSavedPlaceCardDetail(this.state));
  }
  dispose() {
    if (this.disposed) return;
    this.closed = true;
    this.authRuntimeGeneration += 1;
    this.lifecycleGeneration += 1;
    this.commit(cleanupSavedPlaceCardDetail(this.state, 'UNMOUNT'));
    this.disposed = true;
    this.activeTransport?.controller.abort();
    this.activeTransport = null;
    this.clearTimers();
    this.listeners.clear();
  }

  private publish() {
    if (!this.disposed) for (const listener of this.listeners) listener();
  }

  private commit(transition: SavedPlaceCardDetailTransition) {
    if (this.disposed) return;
    this.state = transition.state;
    if (this.state.presentation === null) this.webPresentation = null;
    if (
      transition.transportRuntime !== null &&
      this.activeTransport !== null &&
      sameFence(this.activeTransport.fence, transition.transportRuntime.fence)
    ) {
      this.activeTransport.controller.abort();
      this.activeTransport = null;
    }
    this.publish();
    this.syncTimers();
    if (transition.dispatch !== null) void this.execute(transition.dispatch);
    if (transition.authRuntime !== null) {
      const generation = this.authRuntimeGeneration + 1;
      this.authRuntimeGeneration = generation;
      if (
        transition.authRuntime.type === 'LOGIN' ||
        transition.authRuntime.type === 'SHOW_POLICY_CONSENT'
      ) {
        this.authHandoffInFlight = true;
      }
      void this.runAuth(transition.authRuntime, generation);
    }
    if (transition.rootIntent?.type === 'BACK_TO_ARCHIVE') this.runtimePort().navigateArchive();
  }

  private async execute(dispatch: SavedPlaceCardDetailDispatch) {
    const controller = new AbortController();
    this.activeTransport = { fence: dispatch.fence, controller };
    let result: WebSavedPlaceCardDetailRequestResult;
    try {
      result = await this.runtimePort().request(dispatch, controller.signal);
    } catch {
      if (controller.signal.aborted || this.disposed) return;
      result = {
        kind: 'detail',
        result: { kind: 'DETAIL_REQUEST_FAILURE', failure: { kind: 'TRANSPORT', retryable: true } },
      };
    }
    if (this.disposed || controller.signal.aborted) return;
    if (this.activeTransport !== null && sameFence(this.activeTransport.fence, dispatch.fence)) {
      this.activeTransport = null;
    }
    const completedAtEpochMs = this.runtimePort().now();
    const boundary = selectSavedPlaceCardDetailPollBoundarySchedule(this.state);
    if (boundary !== null && completedAtEpochMs >= boundary.epochMs) {
      this.commit(reachSavedPlaceCardDetailPollBoundary(this.state, boundary, completedAtEpochMs));
      return;
    }
    if (result.kind === 'auth') {
      const projected = projectSavedPlaceCardDetailAuthProblem({
        code: result.code,
        channel: 'web',
        alreadyRanAutomaticAuth: this.state.alreadyRanAutomaticAuth,
        retryNotBeforeEpochMs: result.retryNotBeforeEpochMs,
      });
      this.currentAuthCleanupInProgress = true;
      try {
        this.runtimePort().handleAuthProjection(projected.sourceProjection);
      } finally {
        this.currentAuthCleanupInProgress = false;
      }
      this.commit(
        applySavedPlaceCardDetailAuth(this.state, {
          fence: dispatch.fence,
          code: result.code,
          channel: 'web',
          retryNotBeforeEpochMs: result.retryNotBeforeEpochMs,
          principalEpochAfterCleanup: this.runtimePort().currentPrincipalEpoch(),
        }),
      );
      return;
    }
    if (result.kind === 'tiktok-detail') {
      const previous = this.state;
      if (
        !previous.activeRequest ||
        !sameFence(previous.activeRequest.fence, dispatch.fence) ||
        this.runtimePort().currentPrincipalEpoch() !== dispatch.fence.principalEpoch
      )
        return;
      const { body, presentation } = projectWebTikTokDetail(result.detail, this.reduceMotion);
      this.webPresentation = presentation;
      this.commit({
        state: {
          ...previous,
          phase: body.phase,
          presentation: body,
          auth: null,
          authOperationFence: null,
          activeRequest: null,
          focusTarget: null,
          poll: createSavedPlaceCardDetailClientState(previous.principalEpoch).poll,
        },
        dispatch: null,
        effect: null,
        rootIntent: null,
        authRuntime: null,
        transportRuntime: null,
      });
      return;
    }
    const completion = {
      fence: dispatch.fence,
      result: result.result,
      completedAtEpochMs,
      presentation: { reduceMotion: this.reduceMotion },
    } as const;
    const slot = selectSavedPlaceCardDetailNextPollSchedule(this.state);
    const coincident =
      boundary?.epochMs === completedAtEpochMs
        ? boundary
        : slot?.epochMs === completedAtEpochMs
          ? slot
          : null;
    const transition =
      coincident === null
        ? completeSavedPlaceCardDetail(this.state, completion)
        : settleSavedPlaceCardDetailTimestamp(this.state, {
            schedule: coincident,
            firedAtEpochMs: completedAtEpochMs,
            completion,
          });
    if (
      transition.state !== this.state &&
      transition.state.presentation !== null &&
      result.result.kind === 'DETAIL_RESPONSE'
    ) {
      this.webPresentation = projectWebDetailPresentation(result.result.response);
    }
    this.commit(transition);
  }

  private async runAuth(intent: SavedPlaceCardDetailAuthRuntimeIntent, generation: number) {
    if (intent.type === 'RUN_AUTOMATIC_AUTH') {
      let recovered = false;
      try {
        recovered = await this.runtimePort().recoverAuth(intent, intent.fence.principalEpoch);
      } catch {
        recovered = false;
      }
      if (
        !this.disposed &&
        !this.closed &&
        generation === this.authRuntimeGeneration &&
        this.runtimePort().currentPrincipalEpoch() === intent.fence.principalEpoch
      ) {
        this.commit(
          completeSavedPlaceCardDetailAutomaticAuth(
            this.state,
            intent.fence,
            recovered ? 'SUCCEEDED' : 'FAILED',
          ),
        );
      }
      return;
    }
    if (intent.type === 'CONFIRM_SESSION') {
      let confirmed = false;
      try {
        confirmed = await this.runtimePort().confirmSession(intent.fence.principalEpoch);
      } catch {
        confirmed = false;
      }
      if (
        this.disposed ||
        this.closed ||
        generation !== this.authRuntimeGeneration ||
        this.runtimePort().currentPrincipalEpoch() !== intent.fence.principalEpoch
      ) {
        return;
      }
      this.commit(
        completeSavedPlaceCardDetailSessionConfirmation(
          this.state,
          intent.fence,
          confirmed ? 'COMPLETED' : 'FAILED',
        ),
      );
      return;
    }
    if (intent.type === 'LOGIN') {
      let outcome: WebSavedPlaceCardDetailAuthHandoffOutcome = 'FAILED';
      try {
        outcome = await this.runtimePort().login();
      } catch {
        outcome = 'FAILED';
      }
      this.completeAuthHandoff(outcome, generation);
      return;
    }
    if (intent.type === 'SHOW_POLICY_CONSENT') {
      let outcome: WebSavedPlaceCardDetailAuthHandoffOutcome = 'FAILED';
      try {
        outcome = await this.runtimePort().submitPolicy();
      } catch {
        outcome = 'FAILED';
      }
      this.completeAuthHandoff(outcome, generation);
    }
  }

  private completeAuthHandoff(
    outcome: WebSavedPlaceCardDetailAuthHandoffOutcome,
    generation: number,
  ) {
    if (
      this.disposed ||
      this.closed ||
      generation !== this.authRuntimeGeneration ||
      this.runtimePort().currentPrincipalEpoch() !== this.state.principalEpoch
    ) {
      return;
    }
    this.authHandoffInFlight = false;
    if (outcome === 'UNCHANGED') return;
    this.started = true;
    this.closed = true;
    this.authRuntimeGeneration += 1;
    if (outcome !== 'REDIRECTED') this.runtimePort().navigateArchive();
  }

  private syncTimers() {
    this.syncPoll('SLOT');
    this.syncPoll('BOUNDARY');
    this.syncConfirmationTimer();
    this.syncNotice();
    this.syncSeoul();
  }

  private syncConfirmationTimer(): void {
    const schedule = selectSavedPlaceCardDetailConfirmationSchedule(this.state);
    const key = schedule === null ? null : [
      schedule.fence.cardId, schedule.fence.principalEpoch,
      schedule.fence.detailGeneration, schedule.fence.t0EpochMs, schedule.epochMs,
    ].join(':');
    if (this.confirmationTimer?.key === key) return;
    if (this.confirmationTimer !== null) window.clearTimeout(this.confirmationTimer.handle);
    this.confirmationTimer = null;
    if (schedule === null || key === null) return;
    const nowEpochMs = this.runtimePort().now();
    if (!Number.isSafeInteger(nowEpochMs) || nowEpochMs < 0) return;
    const lifecycleGeneration = this.lifecycleGeneration;
    const handle = window.setTimeout(() => {
      if (this.disposed || lifecycleGeneration !== this.lifecycleGeneration || this.confirmationTimer?.key !== key) return;
      this.confirmationTimer = null;
      this.commit(tickSavedPlaceCardDetailConfirmation(this.state, schedule, this.runtimePort().now()));
    }, Math.max(0, schedule.epochMs - nowEpochMs));
    this.confirmationTimer = { key, handle };
  }

  private syncPoll(kind: 'SLOT' | 'BOUNDARY') {
    const schedule =
      kind === 'SLOT'
        ? selectSavedPlaceCardDetailNextPollSchedule(this.state)
        : selectSavedPlaceCardDetailPollBoundarySchedule(this.state);
    const selected = schedule?.kind === kind ? schedule : null;
    const key = scheduleKey(selected);
    const current = kind === 'SLOT' ? this.slotTimer : this.boundaryTimer;
    if (current?.key === key) return;
    if (current !== null) window.clearTimeout(current.handle);
    if (kind === 'SLOT') this.slotTimer = null;
    else this.boundaryTimer = null;
    if (selected === null || key === null) return;
    const lifecycleGeneration = this.lifecycleGeneration;
    const handle = window.setTimeout(
      () => {
        if (this.disposed || lifecycleGeneration !== this.lifecycleGeneration) return;
        if (kind === 'SLOT') this.slotTimer = null;
        else this.boundaryTimer = null;
        const firedAt = this.runtimePort().now();
        this.commit(
          kind === 'SLOT'
            ? reachSavedPlaceCardDetailPollSlot(this.state, selected, firedAt)
            : reachSavedPlaceCardDetailPollBoundary(this.state, selected, firedAt),
        );
      },
      Math.max(0, selected.epochMs - this.runtimePort().now()),
    );
    if (kind === 'SLOT') this.slotTimer = { key, handle };
    else this.boundaryTimer = { key, handle };
  }

  private syncNotice() {
    const notice = this.state.notice;
    if (notice === null) {
      if (this.noticeTimer !== null) window.clearTimeout(this.noticeTimer.handle);
      this.noticeTimer = null;
      return;
    }
    if (this.noticeTimer?.generation === notice.generation) return;
    if (this.noticeTimer !== null) window.clearTimeout(this.noticeTimer.handle);
    const lifecycleGeneration = this.lifecycleGeneration;
    const handle = window.setTimeout(() => {
      if (this.disposed || lifecycleGeneration !== this.lifecycleGeneration) return;
      this.commit(expireSavedPlaceCardDetailNotice(this.state, notice.generation));
    }, notice.durationMs);
    this.noticeTimer = { generation: notice.generation, handle };
  }

  private syncSeoul() {
    const hours = this.state.presentation?.businessHours ?? null;
    const epochMs = hours?.nextSeoulMidnightEpochMs ?? null;
    if (hours === null || epochMs === null) {
      if (this.seoulTimer !== null) window.clearTimeout(this.seoulTimer.handle);
      this.seoulTimer = null;
      return;
    }
    if (this.seoulTimer?.epochMs === epochMs && this.seoulTimer.hours === hours) return;
    if (this.seoulTimer !== null) window.clearTimeout(this.seoulTimer.handle);
    const lifecycleGeneration = this.lifecycleGeneration;
    const handle = window.setTimeout(
      () => {
        if (
          this.disposed ||
          lifecycleGeneration !== this.lifecycleGeneration ||
          this.state.presentation === null ||
          this.seoulTimer?.hours !== hours
        )
          return;
        this.seoulTimer = null;
        const presentation = refreshSavedPlaceCardDetailSeoulDay(
          this.state.presentation,
          this.runtimePort().now(),
        );
        if (presentation !== this.state.presentation) {
          this.state = Object.freeze({ ...this.state, presentation });
          this.publish();
          this.syncTimers();
        }
      },
      Math.max(0, epochMs - this.runtimePort().now()),
    );
    this.seoulTimer = { epochMs, hours, handle };
  }

  private clearTimers() {
    if (this.confirmationTimer !== null) window.clearTimeout(this.confirmationTimer.handle);
    this.confirmationTimer = null;
    if (this.slotTimer !== null) window.clearTimeout(this.slotTimer.handle);
    if (this.boundaryTimer !== null) window.clearTimeout(this.boundaryTimer.handle);
    if (this.noticeTimer !== null) window.clearTimeout(this.noticeTimer.handle);
    if (this.seoulTimer !== null) window.clearTimeout(this.seoulTimer.handle);
    this.slotTimer = null;
    this.boundaryTimer = null;
    this.noticeTimer = null;
    this.seoulTimer = null;
  }
}
