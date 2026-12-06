import type { MixedSavedPlaceCardBatchRequest } from "@pinpop/shared/saved-place-card";
import type { PlaceCandidateResolutionResponseV3, PlaceSelectionCommitment } from '@pinpop/shared';
import {
  cancelSavedPlaceCardSave,
  completeSavedPlaceCardSaveFailure,
  completeSavedPlaceCardSaveSuccess,
  createInitialSavedPlaceCardState,
  invalidateSavedPlaceCardPrincipal,
  projectSavedPlaceCardState,
  retrySavedPlaceCardSave,
  startSavedPlaceCardSave,
  startSavedPlaceCardSaveRequest,
  type SavedPlaceCardClientState,
  type SavedPlaceCardDispatch,
  type SavedPlaceCardPublicState,
  type SavedPlaceCardRequiredAuthStep,
} from '@pinpop/shared/saved-place-card-client';

import {
  AuthenticatedSavedPlaceCardRequestAborted,
  type AuthenticatedSavedPlaceCardRequestResult,
} from '../auth';
import type { WebSavedPlaceSaveOutcomeCounts } from './place-candidate-selection-v3-presentation';

export type SavedPlaceSaveAction = 'login' | 'policy' | 'recheck' | 'reload' | 'retry' | 'compare-again';

export interface SavedPlaceSavePresentation {
  readonly action: SavedPlaceSaveAction | null;
  readonly busy: boolean;
  readonly selectionFrozen?: boolean;
  readonly buttonLabel: '선택 완료' | '저장 중…' | '저장 완료';
  readonly message: string | null;
  readonly phase: SavedPlaceCardPublicState['phase'];
  readonly tone: 'neutral' | 'success' | 'error';
}

export interface WebSavedPlaceSaveSnapshot extends SavedPlaceSavePresentation {
  readonly outcomeCounts: WebSavedPlaceSaveOutcomeCounts | null;
}

export interface SavedPlaceSaveAuthStepLease {
  readonly principalEpoch: number;
  readonly step: SavedPlaceCardRequiredAuthStep;
  readonly token: symbol;
}

export interface SavedPlaceSaveControllerDependencies {
  readonly createIdempotencyKey: () => string;
  readonly currentPrincipalEpoch: () => number;
  readonly now: () => number;
  readonly request: (
    request: SavedPlaceCardDispatch['request'],
    signal: AbortSignal,
  ) => Promise<AuthenticatedSavedPlaceCardRequestResult>;
}

export class SavedPlaceSaveRuntimeBridge {
  constructor(
    private principalEpoch: () => number,
    private requester: SavedPlaceSaveControllerDependencies['request'],
  ) {}

  update(
    principalEpoch: () => number,
    requester: SavedPlaceSaveControllerDependencies['request'],
  ): void {
    this.principalEpoch = principalEpoch;
    this.requester = requester;
  }

  currentPrincipalEpoch = (): number => this.principalEpoch();

  request: SavedPlaceSaveControllerDependencies['request'] = (request, signal) =>
    this.requester(request, signal);
}

const IDLE_PRESENTATION: WebSavedPlaceSaveSnapshot = Object.freeze({
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: null,
  outcomeCounts: null,
  phase: 'idle',
  tone: 'neutral',
});

type SavedPlaceSaveAuthEntry = 'save' | 'login' | 'blocked';

interface SavedPlaceSaveAuthState {
  readonly kind: string;
  readonly reason?: string;
}

const ACCOUNT_DISABLED_SAVE_PRESENTATION: WebSavedPlaceSaveSnapshot = Object.freeze({
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: '비활성화된 계정은 장소를 저장할 수 없어요.',
  outcomeCounts: null,
  phase: 'terminal-failed',
  tone: 'error',
});

export function classifySavedPlaceSaveAuthEntry(
  state: SavedPlaceSaveAuthState,
): SavedPlaceSaveAuthEntry {
  if (state.kind === 'authenticated') return 'save';
  if (state.kind === 'terminal-error' && state.reason === 'account-disabled') return 'blocked';
  return 'login';
}

export function projectSavedPlaceSaveAuthBoundary(
  presentation: WebSavedPlaceSaveSnapshot,
  state: SavedPlaceSaveAuthState,
): WebSavedPlaceSaveSnapshot {
  return classifySavedPlaceSaveAuthEntry(state) === 'blocked'
    ? ACCOUNT_DISABLED_SAVE_PRESENTATION
    : presentation;
}

function failurePresentation(publicState: SavedPlaceCardPublicState): WebSavedPlaceSaveSnapshot {
  const failure = publicState.failure;
  if (failure === null) return IDLE_PRESENTATION;
  if (failure.savedPlaceProblemCode === 'SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE') return {
    action: 'compare-again', busy: false, buttonLabel: '선택 완료', message: '저장된 정보가 바뀌었어요. 최신 정보를 다시 비교해 주세요.',
    outcomeCounts: null, phase: publicState.phase, tone: 'error',
  };
  const next = failure.authAction?.next;
  if (next === 'show-policy-consent') {
    return {
      action: 'policy',
      busy: false,
      buttonLabel: '선택 완료',
      message: '저장하려면 최신 약관 확인이 필요해요.',
      outcomeCounts: null,
      phase: publicState.phase,
      tone: 'error',
    };
  }
  if (failure.requiredAuthStep === 'reload-session-once') {
    return {
      action: 'reload',
      busy: false,
      buttonLabel: '선택 완료',
      message: '로그인 상태를 확인한 뒤 다시 저장해 주세요.',
      outcomeCounts: null,
      phase: publicState.phase,
      tone: 'error',
    };
  }
  if (next === 'none') {
    return {
      action: null,
      busy: false,
      buttonLabel: '선택 완료',
      message:
        failure.authAction !== null &&
        'code' in failure.authAction &&
        failure.authAction.code === 'AUTH_ACCOUNT_DISABLED'
          ? '비활성화된 계정은 장소를 저장할 수 없어요.'
          : '로그인 상태를 확인할 수 없어 장소를 저장할 수 없어요.',
      outcomeCounts: null,
      phase: publicState.phase,
      tone: 'error',
    };
  }
  if (next === 'restart-login') {
    return {
      action: 'login',
      busy: false,
      buttonLabel: '선택 완료',
      message: '로그인 상태를 다시 확인해 주세요.',
      outcomeCounts: null,
      phase: publicState.phase,
      tone: 'error',
    };
  }
  if (publicState.canRetry) {
    return {
      action: 'retry',
      busy: false,
      buttonLabel: '선택 완료',
      message:
        failure.reason === 'OUTCOME_UNKNOWN'
          ? '저장 결과를 확인하지 못했어요. 같은 요청으로 다시 시도해 주세요.'
          : '장소를 저장하지 못했어요. 잠시 후 다시 시도해 주세요.',
      outcomeCounts: null,
      phase: publicState.phase,
      tone: 'error',
    };
  }
  if (failure.retryable) {
    return {
      action: null,
      busy: false,
      buttonLabel: '선택 완료',
      message: '잠시 후 다시 시도할 수 있어요.',
      outcomeCounts: null,
      phase: publicState.phase,
      tone: 'error',
    };
  }
  return {
    action: 'recheck',
    busy: false,
    buttonLabel: '선택 완료',
    message: '현재 장소 정보를 저장할 수 없어요. 장소를 다시 확인해 주세요.',
    outcomeCounts: null,
    phase: publicState.phase,
    tone: 'error',
  };
}

export function projectSavedPlaceSavePresentation(
  publicState: SavedPlaceCardPublicState,
): WebSavedPlaceSaveSnapshot {
  if (publicState.phase === 'idle') return IDLE_PRESENTATION;
  if (publicState.phase === 'saving') {
    return {
      action: null,
      busy: true,
      buttonLabel: '저장 중…',
      message: '선택한 장소를 저장하고 있어요.',
      outcomeCounts: null,
      phase: publicState.phase,
      tone: 'neutral',
    };
  }
  if (publicState.phase === 'succeeded' && publicState.summary !== null) {
    const { alreadySaved, created, sourceAttached, total } = publicState.summary;
    return {
      action: null,
      busy: false,
      buttonLabel: '저장 완료',
      message: `장소 ${total}곳을 저장했어요. 새 카드 ${created}곳, 출처 추가 ${sourceAttached}곳, 이미 저장됨 ${alreadySaved}곳이에요.`,
      outcomeCounts: Object.freeze({ total, created, sourceAttached, alreadySaved }),
      phase: publicState.phase,
      tone: 'success',
    };
  }
  return { ...failurePresentation(publicState), ...(publicState.failure?.reason === 'OUTCOME_UNKNOWN' ? { selectionFrozen: true } : {}) };
}

export class SavedPlaceSaveController {
  private state: SavedPlaceCardClientState = createInitialSavedPlaceCardState();
  private proofUnavailable = false;
  private active: AbortController | null = null;
  private pendingAuthStepLease: SavedPlaceSaveAuthStepLease | null = null;
  private reloadSessionAttempted = false;
  private presentation: WebSavedPlaceSaveSnapshot = IDLE_PRESENTATION;
  private readonly listeners = new Set<() => void>();

  constructor(private readonly dependencies: SavedPlaceSaveControllerDependencies) {}

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  snapshot = (): WebSavedPlaceSaveSnapshot => this.presentation;

  refreshTimeGate(): void {
    if (this.state.phase === 'retryable-failed') this.emit();
  }

  start(response: PlaceCandidateResolutionResponseV3, commitment: PlaceSelectionCommitment): void {
    if (response.status === 'POLICY_BLOCKED' || response.saveProof === null) {
      if (this.state.phase !== 'idle') return;
      this.proofUnavailable = true;
      this.emit();
      return;
    }
    const transition = startSavedPlaceCardSave(this.state, {
      response,
      commitment,
      createIdempotencyKey: this.dependencies.createIdempotencyKey,
      principalEpoch: this.dependencies.currentPrincipalEpoch(),
    });
    this.state = transition.state;
    if (transition.dispatch !== null) this.reloadSessionAttempted = false;
    this.proofUnavailable = false;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  startComposed(saveProof: string, selectedCandidateIds: readonly string[]): void {
    const transition = startSavedPlaceCardSaveRequest(this.state, {
      request: {
        saveProof,
        selectedCandidateIds: [...selectedCandidateIds],
        idempotencyKey: this.dependencies.createIdempotencyKey(),
      },
      principalEpoch: this.dependencies.currentPrincipalEpoch(),
    });
    this.state = transition.state;
    if (transition.dispatch !== null) this.reloadSessionAttempted = false;
    this.proofUnavailable = false;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  startMixed(request: Omit<MixedSavedPlaceCardBatchRequest, "idempotencyKey">): void {
    if (this.state.phase !== 'idle') return;
    const transition = startSavedPlaceCardSaveRequest(this.state, {
      request: {
        ...request,
        idempotencyKey: this.dependencies.createIdempotencyKey(),
      },
      principalEpoch: this.dependencies.currentPrincipalEpoch(),
    });
    this.state = transition.state;
    if (transition.dispatch !== null) this.reloadSessionAttempted = false;
    this.proofUnavailable = false;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  retry(): void {
    if (this.pendingAuthStepLease !== null) return;
    const transition = retrySavedPlaceCardSave(this.state, {
      currentPrincipalEpoch: this.dependencies.currentPrincipalEpoch(),
      nowEpochMs: this.dependencies.now(),
    });
    this.state = transition.state;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  beginRequiredAuthStep(step: SavedPlaceCardRequiredAuthStep): SavedPlaceSaveAuthStepLease | null {
    if (
      this.pendingAuthStepLease !== null ||
      (step === 'reload-session-once' && this.reloadSessionAttempted) ||
      this.state.phase !== 'retryable-failed' ||
      this.state.failure.requiredAuthStep !== step
    ) {
      return null;
    }
    const lease = Object.freeze({
      principalEpoch: this.state.attempt.principalEpoch,
      step,
      token: Symbol(step),
    });
    this.pendingAuthStepLease = lease;
    return lease;
  }

  completeRequiredAuthStep(lease: SavedPlaceSaveAuthStepLease): void {
    if (this.pendingAuthStepLease !== lease) return;
    this.pendingAuthStepLease = null;
    if (lease.step === 'reload-session-once') this.reloadSessionAttempted = true;
    if (this.dependencies.currentPrincipalEpoch() !== lease.principalEpoch) return;
    const transition = retrySavedPlaceCardSave(this.state, {
      currentPrincipalEpoch: lease.principalEpoch,
      nowEpochMs: this.dependencies.now(),
      completedAuthStep: lease.step,
    });
    this.state = transition.state;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  cancelRequiredAuthStep(lease: SavedPlaceSaveAuthStepLease): void {
    if (this.pendingAuthStepLease === lease) this.pendingAuthStepLease = null;
  }

  exhaustRequiredAuthStep(lease: SavedPlaceSaveAuthStepLease): void {
    if (this.pendingAuthStepLease !== lease) return;
    this.pendingAuthStepLease = null;
    if (lease.step === 'reload-session-once') this.reloadSessionAttempted = true;
    this.emit();
  }

  cancel(): void {
    if (this.presentation.selectionFrozen) return;
    this.discardForSourceChange();
  }

  /** Explicitly leaving this source invalidates its UI lease; it does not undo a dispatched save. */
  discardForSourceChange(): void {
    this.active?.abort();
    this.active = null;
    this.pendingAuthStepLease = null;
    this.reloadSessionAttempted = false;
    this.proofUnavailable = false;
    this.state = cancelSavedPlaceCardSave(this.state);
    this.emit();
  }

  invalidatePrincipal(): void {
    this.active?.abort();
    this.active = null;
    this.pendingAuthStepLease = null;
    this.reloadSessionAttempted = false;
    this.proofUnavailable = false;
    this.state = invalidateSavedPlaceCardPrincipal(this.state);
    this.emit();
  }

  private async dispatch(dispatch: SavedPlaceCardDispatch): Promise<void> {
    const controller = new AbortController();
    this.active = controller;
    try {
      const result = await this.dependencies.request(dispatch.request, controller.signal);
      if (result.kind === 'success') {
        this.state = completeSavedPlaceCardSaveSuccess(
          this.state,
          dispatch.fence,
          this.dependencies.currentPrincipalEpoch(),
          result.body,
        );
      } else {
        this.state = completeSavedPlaceCardSaveFailure(
          this.state,
          dispatch.fence,
          this.dependencies.currentPrincipalEpoch(),
          result.completion,
        );
      }
      this.emit();
    } catch (failure) {
      if (!(failure instanceof AuthenticatedSavedPlaceCardRequestAborted)) {
        this.state = completeSavedPlaceCardSaveFailure(
          this.state,
          dispatch.fence,
          this.dependencies.currentPrincipalEpoch(),
          { kind: 'outcome-unknown' },
        );
        this.emit();
      }
    } finally {
      if (this.active === controller) this.active = null;
    }
  }

  private emit(): void {
    const reloadSessionExhausted =
      this.reloadSessionAttempted &&
      this.state.phase === 'retryable-failed' &&
      this.state.failure.requiredAuthStep === 'reload-session-once';
    this.presentation = this.proofUnavailable
      ? {
          action: 'recheck',
          busy: false,
          buttonLabel: '선택 완료',
          message: '저장 확인 정보가 없어 장소를 다시 확인해야 해요.',
          outcomeCounts: null,
          phase: 'terminal-failed',
          tone: 'error',
        }
      : reloadSessionExhausted
        ? {
            action: 'recheck',
            busy: false,
            buttonLabel: '선택 완료',
            message: '로그인 상태를 다시 확인할 수 없어 장소를 다시 확인해 주세요.',
            outcomeCounts: null,
            phase: 'terminal-failed',
            tone: 'error',
          }
        : projectSavedPlaceSavePresentation(
            projectSavedPlaceCardState(this.state, this.dependencies.now()),
          );
    for (const listener of this.listeners) listener();
  }
}
