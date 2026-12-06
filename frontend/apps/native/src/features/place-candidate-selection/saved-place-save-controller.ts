import { parseCanonicalTikTokPostUrl, parseCanonicalYoutubeVideoUrl, type ClientMapSaveRequest } from '@pinpop/shared';
import {buildNeutralMapSaveRequest, freezeSocialBatchSaveAttempt, parseSocialBatchSaveResponse, freezeTikTokBatchSaveAttempt, parseTikTokBatchSaveResponse,
  freezeNeutralBatchSaveAttempt, neutralSaveCompletionIsCurrent, parseNeutralBatchSaveResponse} from '@pinpop/shared/saved-place-card-client';
import {parseNeutralSaveBatchRequest, parseTikTokSaveBatchRequest, parseSocialSaveBatchRequest, type NeutralSaveBatchRequest} from '@pinpop/shared/saved-place-card';
import {SOCIAL_SOURCE_CONTRACT} from '@pinpop/shared/extraction-job';
import type {NativeFrozenSaveAttempt} from '../auth/map-search-visit-request';
import type {RequestContext} from './recovery-request';
import type {MapRecoveryChoice} from './neutral-source-save';
class NeutralNativeSaveFailure extends Error {constructor(readonly code: string, readonly retryable: boolean, readonly status: number) {super('Neutral save failed');}}
import type { MixedSavedPlaceCardBatchRequest } from "@pinpop/shared/saved-place-card";
import {
  type PlaceCandidateResolutionResponseV3,
  type PlaceSelectionCommitment,
} from '@pinpop/shared';
import type { ExtractionJobSelection } from '@pinpop/shared/extraction-job';
import { parseSavedPlaceCardBatchRequest } from '@pinpop/shared/saved-place-card';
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
  AuthenticatedNativeSavedPlaceCardRequestAborted,
  type AuthenticatedNativeSavedPlaceCardRequestResult,
} from '../auth';

export type NativeSavedPlaceSaveAction =
  'confirm' | 'login' | 'policy' | 'recheck' | 'reload' | 'retry' | 'compare-again';

export interface NativeSavedPlaceSavePresentation {
  readonly action: NativeSavedPlaceSaveAction | null;
  readonly busy: boolean;
  readonly selectionFrozen?: boolean;
  readonly buttonLabel: '선택 완료' | '저장 중…' | '저장 완료';
  readonly message: string | null;
  readonly phase: SavedPlaceCardPublicState['phase'];
  readonly tone: 'neutral' | 'success' | 'error';
}

export interface NativeSavedPlaceSaveOutcomeCounts {
  readonly total: number;
  readonly created: number;
  readonly sourceAttached: number;
  readonly alreadySaved: number;
}

export interface NativeSavedPlaceSaveSnapshot extends NativeSavedPlaceSavePresentation {
  readonly outcomeCounts: NativeSavedPlaceSaveOutcomeCounts | null;
}

export interface NativeSavedPlaceSaveAuthStepLease {
  readonly principalEpoch: number;
  readonly step: SavedPlaceCardRequiredAuthStep;
  readonly token: symbol;
}

export interface NativeSavedPlaceSaveControllerDependencies {
  readonly onCardCreated?: () => void;
  readonly createIdempotencyKey: () => string;
  readonly currentPrincipalEpoch: () => number;
  readonly now: () => number;
  readonly neutralContext?: () => RequestContext;
  readonly requestNeutral?: ReturnType<typeof import('../auth').useNativeAuth>['saveNeutralPlaceCards'];
  readonly requestMapProof?: ReturnType<typeof import('../auth').useNativeAuth>['requestMapPlaceSelectionProof'];
  readonly requestMapSave?: ReturnType<typeof import('../auth').useNativeAuth>['requestMapPlaceSave'];
  readonly request: (
    request: SavedPlaceCardDispatch['request'],
    signal: AbortSignal,
  ) => Promise<AuthenticatedNativeSavedPlaceCardRequestResult>;
}

export class NativeSavedPlaceSaveRuntimeBridge {
  constructor(
    private principalEpoch: () => number,
    private requester: NativeSavedPlaceSaveControllerDependencies['request'],
  ) {}

  update(
    principalEpoch: () => number,
    requester: NativeSavedPlaceSaveControllerDependencies['request'],
  ): void {
    this.principalEpoch = principalEpoch;
    this.requester = requester;
  }

  currentPrincipalEpoch = (): number => this.principalEpoch();

  request: NativeSavedPlaceSaveControllerDependencies['request'] = (request, signal) =>
    this.requester(request, signal);
}

const IDLE_PRESENTATION: NativeSavedPlaceSaveSnapshot = Object.freeze({
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: null,
  outcomeCounts: null,
  phase: 'idle',
  tone: 'neutral',
});

export type NativeSavedPlaceSaveAuthEntry = 'save' | 'login' | 'policy' | 'blocked';

interface NativeSavedPlaceSaveAuthState {
  readonly phase: string;
  readonly reason?: string;
}

const ACCOUNT_UNAVAILABLE_PRESENTATION: NativeSavedPlaceSaveSnapshot = Object.freeze({
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: '로그인 상태를 확인할 수 없어 장소를 저장할 수 없어요.',
  outcomeCounts: null,
  phase: 'terminal-failed',
  tone: 'error',
});

const RESTART_LOGIN_PRESENTATION: NativeSavedPlaceSaveSnapshot = Object.freeze({
  action: 'login',
  busy: false,
  buttonLabel: '선택 완료',
  message: '로그인 상태를 다시 확인해 주세요.',
  outcomeCounts: null,
  phase: 'terminal-failed',
  tone: 'error',
});

export function classifyNativeSavedPlaceSaveAuthEntry(
  state: NativeSavedPlaceSaveAuthState,
): NativeSavedPlaceSaveAuthEntry {
  if (state.phase === 'authenticated') return 'save';
  if (state.phase === 'policy-required') return 'policy';
  if (state.phase === 'terminal-error' && state.reason === 'account-unavailable') return 'blocked';
  return 'login';
}

export function projectNativeSavedPlaceSaveAuthBoundary(
  presentation: NativeSavedPlaceSaveSnapshot,
  state: NativeSavedPlaceSaveAuthState,
): NativeSavedPlaceSaveSnapshot {
  if (presentation.phase !== 'idle') return presentation;
  if (classifyNativeSavedPlaceSaveAuthEntry(state) === 'blocked') {
    return ACCOUNT_UNAVAILABLE_PRESENTATION;
  }
  return presentation;
}

function failurePresentation(publicState: SavedPlaceCardPublicState): NativeSavedPlaceSaveSnapshot {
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
  if (failure.requiredAuthStep === 'confirm-session') {
    return {
      action: 'confirm',
      busy: false,
      buttonLabel: '선택 완료',
      message: '로그인 상태를 확인한 뒤 다시 저장해 주세요.',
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
      message: '로그인 상태를 다시 불러온 뒤 저장해 주세요.',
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

export function projectNativeSavedPlaceSavePresentation(
  publicState: SavedPlaceCardPublicState,
): NativeSavedPlaceSaveSnapshot {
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

export class NativeSavedPlaceSaveController {
  private state: SavedPlaceCardClientState = createInitialSavedPlaceCardState();
  private proofUnavailable = false;
  private neutralAttempt: {
    source: {frozen: NativeFrozenSaveAttempt; request: NeutralSaveBatchRequest; done: boolean} | null;
    maps: Array<{choice: MapRecoveryChoice; key: string; body: ClientMapSaveRequest | null; done: boolean}>;
    principal: number; epoch: string | null;
    counts: {total: number; created: number; sourceAttached: number; alreadySaved: number};
  } | null = null;
  private neutralPresentation: NativeSavedPlaceSaveSnapshot | null = null;
  private active: AbortController | null = null;
  private pendingAuthStepLease: NativeSavedPlaceSaveAuthStepLease | null = null;
  private readonly exhaustedAuthSteps = new Set<SavedPlaceCardRequiredAuthStep>();
  private terminalRemediation: 'restart-login' | null = null;
  private terminalRemediationPrincipalEpoch: number | null = null;
  private presentation: NativeSavedPlaceSaveSnapshot = IDLE_PRESENTATION;
  private readonly listeners = new Set<() => void>();

  constructor(private readonly dependencies: NativeSavedPlaceSaveControllerDependencies) {}

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  snapshot = (): NativeSavedPlaceSaveSnapshot => this.presentation;

  refreshTimeGate(): void {
    if (this.state.phase === 'retryable-failed') this.emit();
  }

  start(response: PlaceCandidateResolutionResponseV3, commitment: PlaceSelectionCommitment): void {
    if (this.terminalRemediation !== null) return;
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
    if (transition.dispatch !== null) this.exhaustedAuthSteps.clear();
    this.proofUnavailable = false;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  startPrepared(response: ExtractionJobSelection, commitment: PlaceSelectionCommitment): void {
    if (this.terminalRemediation !== null || this.state.phase !== 'idle') return;
    if (
      commitment.requestId !== response.jobId ||
      commitment.normalizedUrl !== response.source.normalizedUrl
    ) {
      this.proofUnavailable = true;
      this.emit();
      return;
    }
    const available = new Map(
      response.places.flatMap((place) =>
        place.candidates.map(
          (candidate) =>
            [candidate.candidateId, { placeContextId: place.placeContextId, candidate }] as const,
        ),
      ),
    );
    const selectedCandidateIds: string[] = [];
    for (const selection of commitment.selections) {
      const current = available.get(selection.candidateId);
      if (
        current === undefined ||
        current.placeContextId !== selection.placeContextId ||
        current.candidate.providerPlaceId !== selection.providerPlaceId ||
        current.candidate.provider !== selection.provider
      ) {
        this.proofUnavailable = true;
        this.emit();
        return;
      }
      selectedCandidateIds.push(selection.candidateId);
    }
    try {
      const request = parseSavedPlaceCardBatchRequest({
        saveProof: response.saveProof,
        selectedCandidateIds,
        idempotencyKey: this.dependencies.createIdempotencyKey(),
      });
      const transition = startSavedPlaceCardSaveRequest(this.state, {
        request,
        principalEpoch: this.dependencies.currentPrincipalEpoch(),
      });
      this.state = transition.state;
      if (transition.dispatch !== null) this.exhaustedAuthSteps.clear();
      this.proofUnavailable = false;
      this.emit();
      if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
    } catch {
      this.proofUnavailable = true;
      this.emit();
    }
  }

  startComposed(saveProof: string, selectedCandidateIds: readonly string[]): void {
    if (this.terminalRemediation !== null || this.state.phase !== 'idle') return;
    const transition = startSavedPlaceCardSaveRequest(this.state, {
      request: {
        saveProof,
        selectedCandidateIds: [...selectedCandidateIds],
        idempotencyKey: this.dependencies.createIdempotencyKey(),
      },
      principalEpoch: this.dependencies.currentPrincipalEpoch(),
    });
    this.state = transition.state;
    if (transition.dispatch !== null) this.exhaustedAuthSteps.clear();
    this.proofUnavailable = false;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  startMixed(request: Omit<MixedSavedPlaceCardBatchRequest, "idempotencyKey">): void {
    if (this.terminalRemediation !== null || this.state.phase !== 'idle') return;
    const transition = startSavedPlaceCardSaveRequest(this.state, {
      request: {
        ...request,
        idempotencyKey: this.dependencies.createIdempotencyKey(),
      },
      principalEpoch: this.dependencies.currentPrincipalEpoch(),
    });
    this.state = transition.state;
    if (transition.dispatch !== null) this.exhaustedAuthSteps.clear();
    this.proofUnavailable = false;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  startNeutral(request: Omit<NeutralSaveBatchRequest, 'idempotencyKey'> | null, maps: readonly MapRecoveryChoice[] = []): void {
    if (this.presentation.phase !== 'idle' || this.active || !this.dependencies.neutralContext) return;
    const context = this.dependencies.neutralContext();
    if (context.placeProfile !== 'NAVER_V1' || context.principalEpoch !== this.dependencies.currentPrincipalEpoch()) return;
    try {
      let source: NonNullable<typeof this.neutralAttempt>['source'] = null;
      if (request) {
        const youtube = request.url !== null && parseCanonicalYoutubeVideoUrl(request.url) !== null;
        const tiktok = request.url !== null && parseCanonicalTikTokPostUrl(request.url) !== null;
        const parsed = (youtube ? parseSocialSaveBatchRequest : tiktok ? parseTikTokSaveBatchRequest : parseNeutralSaveBatchRequest)(
          {...request, idempotencyKey: this.dependencies.createIdempotencyKey()});
        if ((youtube || tiktok) && !context.dataEpoch) throw new Error('Missing data epoch');
        const frozen = youtube ? freezeSocialBatchSaveAttempt(parsed, context.dataEpoch!, context.principalEpoch)
          : tiktok ? freezeTikTokBatchSaveAttempt(parsed, context.dataEpoch!, context.principalEpoch)
            : freezeNeutralBatchSaveAttempt(parsed, context.dataEpoch ?? null, context.principalEpoch);
        source = {request: parsed, frozen, done: false};
      }
      if (!source && !maps.length || maps.length && (!context.youtubeResult || !context.dataEpoch)) throw new Error('Missing save context');
      this.neutralAttempt = {source, maps: maps.map(choice => ({choice, key: this.dependencies.createIdempotencyKey(), body: null, done: false})),
        principal: context.principalEpoch, epoch: context.dataEpoch ?? null, counts: {total: 0, created: 0, sourceAttached: 0, alreadySaved: 0}};
      void this.dispatchNeutral();
    } catch {this.neutralPresentation = {...IDLE_PRESENTATION, phase: 'terminal-failed', action: 'recheck', tone: 'error', message: '장소를 다시 확인해 주세요.'}; this.emit();}
  }

  private async dispatchNeutral(): Promise<void> {
    const attempt = this.neutralAttempt, context = this.dependencies.neutralContext?.();
    if (!attempt || !context || context.placeProfile !== 'NAVER_V1' || this.active) return;
    const owned = () => attempt.principal === this.dependencies.currentPrincipalEpoch() &&
      (attempt.epoch === null || attempt.epoch === this.dependencies.neutralContext?.().dataEpoch) &&
      (!attempt.source || neutralSaveCompletionIsCurrent(attempt.source.frozen, this.dependencies.currentPrincipalEpoch(), this.dependencies.neutralContext?.().dataEpoch ?? null));
    if (!owned()) return;
    const controller = new AbortController(); this.active = controller;
    const current = () => this.active === controller && !controller.signal.aborted && this.neutralAttempt === attempt
      && owned();
    this.neutralPresentation = {...IDLE_PRESENTATION, phase: 'saving', busy: true, buttonLabel: '저장 중…'}; this.emit();
    try {
      const count = (outcome: 'CREATED' | 'SOURCE_ATTACHED' | 'ALREADY_SAVED') => {
        const firstCreated = outcome === 'CREATED' && attempt.counts.created === 0;
        attempt.counts.total++;
        attempt.counts[outcome === 'CREATED' ? 'created' : outcome === 'SOURCE_ATTACHED' ? 'sourceAttached' : 'alreadySaved']++;
        if (firstCreated) {
          try { this.dependencies.onCardCreated?.(); } catch { /* Observation cannot change a save receipt. */ }
        }
      };
      const source = attempt.source;
      if (source && !source.done) {
        if (!this.dependencies.requestNeutral) throw new Error('Save transport unavailable');
        const outcome = await this.dependencies.requestNeutral(JSON.parse(source.frozen.body), controller.signal, source.frozen);
        if (!current()) return;
        if (outcome.kind === 'problem') throw new NeutralNativeSaveFailure(outcome.problem.code, outcome.problem.retryable, outcome.problem.status);
        if (outcome.kind === 'auth-required') throw new NeutralNativeSaveFailure('AUTH_REQUIRED', false, 401);
        if (outcome.kind !== 'success') throw new Error('Outcome unknown');
        const parse = source.frozen.sourceContract === SOCIAL_SOURCE_CONTRACT ? parseSocialBatchSaveResponse
          : source.frozen.sourceContract ? parseTikTokBatchSaveResponse : parseNeutralBatchSaveResponse;
        const response = parse(outcome.value, source.request, source.frozen.dataEpoch);
        source.done = true;
        response.items.forEach(item => count(item.outcome));
      }
      for (const map of attempt.maps) {
        if (!current()) return;
        if (map.done) continue;
        if (!map.body) {
          if (Date.parse(map.choice.expiresAt) <= this.dependencies.now()) throw new NeutralNativeSaveFailure('MAP_PROOF_EXPIRED', false, 409);
          const proof = await this.dependencies.requestMapProof?.(map.choice.composition, controller.signal);
          if (!current()) return;
          if (proof?.kind === 'problem') throw new NeutralNativeSaveFailure(proof.problem.code, proof.problem.retryable, proof.problem.status);
          if (proof?.kind !== 'success') throw new Error('Map selection proof unavailable');
          map.body = buildNeutralMapSaveRequest(map.choice.composition, proof.value);
        }
        const result = await this.dependencies.requestMapSave?.(map.body, map.key, controller.signal);
        if (!current()) return;
        if (result?.kind === 'problem') throw new NeutralNativeSaveFailure(result.problem.code, result.problem.retryable, result.problem.status);
        if (result?.kind !== 'success' || !('dataEpoch' in result.value) || result.value.dataEpoch !== attempt.epoch) throw new Error('Map save outcome unknown');
        map.done = true;
        count(result.value.outcome);
      }
      const counts = {...attempt.counts};
      this.neutralPresentation = {...IDLE_PRESENTATION, phase: 'succeeded', buttonLabel: '저장 완료', tone: 'success', outcomeCounts: counts,
        message: `장소 ${counts.total}곳을 저장했어요.`};
    } catch (error) {
      if (!current()) return;
      const failure = error instanceof NeutralNativeSaveFailure ? error : null;
      const known = failure && failure.status !== undefined && failure.status > 0;
      const retryable = !known || failure?.retryable === true;
      const action = failure?.code === 'AUTH_REQUIRED' ? 'login' : failure?.code === 'SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE' ? 'compare-again'
        : retryable ? 'retry' : 'recheck';
      this.neutralPresentation = {...IDLE_PRESENTATION, phase: retryable ? 'retryable-failed' : 'terminal-failed', action, tone: 'error', selectionFrozen: retryable,
        outcomeCounts: attempt.counts.total ? {...attempt.counts} : null,
        message: attempt.counts.total > 0 ? `장소 ${attempt.counts.total}곳을 저장했어요. 나머지 장소의 저장 상태를 확인해 주세요.`
          : failure?.code === 'IDENTITY_CONFLICT' ? '같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.' : known ? '장소와 로그인 상태를 다시 확인해 주세요.' : '저장 결과를 확인하지 못했어요. 같은 요청으로 다시 시도해 주세요.'};
    } finally {if (this.active === controller) {this.active = null; this.emit();}}
  }

  retry(): void {
    if (this.neutralAttempt) {if (this.presentation.action === 'retry') void this.dispatchNeutral(); return;}
    if (this.pendingAuthStepLease !== null || this.terminalRemediation !== null) return;
    const transition = retrySavedPlaceCardSave(this.state, {
      currentPrincipalEpoch: this.dependencies.currentPrincipalEpoch(),
      nowEpochMs: this.dependencies.now(),
    });
    this.state = transition.state;
    this.emit();
    if (transition.dispatch !== null) void this.dispatch(transition.dispatch);
  }

  beginRequiredAuthStep(
    step: SavedPlaceCardRequiredAuthStep,
  ): NativeSavedPlaceSaveAuthStepLease | null {
    if (
      this.pendingAuthStepLease !== null ||
      this.exhaustedAuthSteps.has(step) ||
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

  completeRequiredAuthStep(lease: NativeSavedPlaceSaveAuthStepLease): void {
    if (this.pendingAuthStepLease !== lease) return;
    this.pendingAuthStepLease = null;
    this.exhaustedAuthSteps.add(lease.step);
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

  cancelRequiredAuthStep(lease: NativeSavedPlaceSaveAuthStepLease): void {
    if (this.pendingAuthStepLease === lease) this.pendingAuthStepLease = null;
  }

  exhaustRequiredAuthStep(lease: NativeSavedPlaceSaveAuthStepLease): void {
    if (this.pendingAuthStepLease !== lease) return;
    this.pendingAuthStepLease = null;
    this.exhaustedAuthSteps.add(lease.step);
    this.emit();
  }

  cancel(): void {
    if (this.presentation.selectionFrozen) return;
    this.discardForSourceChange();
  }

  /** Explicitly leaving this source invalidates its UI lease; it does not undo a dispatched save. */
  discardForSourceChange(): void {
    this.neutralAttempt = null; this.neutralPresentation = null;
    this.active?.abort();
    this.active = null;
    this.pendingAuthStepLease = null;
    this.exhaustedAuthSteps.clear();
    this.terminalRemediation = null;
    this.terminalRemediationPrincipalEpoch = null;
    this.proofUnavailable = false;
    this.state = cancelSavedPlaceCardSave(this.state);
    this.emit();
  }

  invalidatePrincipal(): void {
    this.neutralAttempt = null; this.neutralPresentation = null;
    const preserveTerminalRemediation =
      this.terminalRemediation === 'restart-login' &&
      this.terminalRemediationPrincipalEpoch === this.dependencies.currentPrincipalEpoch();
    this.active?.abort();
    this.active = null;
    this.pendingAuthStepLease = null;
    this.exhaustedAuthSteps.clear();
    if (!preserveTerminalRemediation) {
      this.terminalRemediation = null;
      this.terminalRemediationPrincipalEpoch = null;
    }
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
        const wasSucceeded = this.state.phase === 'succeeded';
        this.terminalRemediation = null;
        this.terminalRemediationPrincipalEpoch = null;
        const currentPrincipalEpoch = this.dependencies.currentPrincipalEpoch();
        this.state = completeSavedPlaceCardSaveSuccess(
          this.state,
          dispatch.fence,
          currentPrincipalEpoch,
          result.body,
        );
        const outcome = projectSavedPlaceCardState(this.state, this.dependencies.now());
        if (!wasSucceeded && outcome.phase === 'succeeded' && (outcome.summary?.created ?? 0) > 0) {
          try { this.dependencies.onCardCreated?.(); } catch { /* Observation cannot change a save receipt. */ }
        }
      } else {
        const canPresentTerminalRemediation =
          result.terminalRemediation === 'restart-login' &&
          this.active === controller &&
          !controller.signal.aborted;
        const currentPrincipalEpoch = this.dependencies.currentPrincipalEpoch();
        this.state = completeSavedPlaceCardSaveFailure(
          this.state,
          dispatch.fence,
          currentPrincipalEpoch,
          result.completion,
        );
        this.terminalRemediation =
          canPresentTerminalRemediation && this.state.phase === 'idle' ? 'restart-login' : null;
        this.terminalRemediationPrincipalEpoch =
          this.terminalRemediation === 'restart-login' ? currentPrincipalEpoch : null;
      }
      this.emit();
    } catch (failure) {
      if (!(failure instanceof AuthenticatedNativeSavedPlaceCardRequestAborted)) {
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
    if (this.neutralPresentation) {this.presentation = this.neutralPresentation; for (const listener of this.listeners) listener(); return;}
    const exhausted =
      this.state.phase === 'retryable-failed' &&
      this.state.failure.requiredAuthStep !== null &&
      this.exhaustedAuthSteps.has(this.state.failure.requiredAuthStep);
    this.presentation =
      this.terminalRemediation === 'restart-login'
        ? RESTART_LOGIN_PRESENTATION
        : this.proofUnavailable
          ? {
              action: 'recheck',
              busy: false,
              buttonLabel: '선택 완료',
              message: '저장 확인 정보가 없어 장소를 다시 확인해야 해요.',
              outcomeCounts: null,
              phase: 'terminal-failed',
              tone: 'error',
            }
          : exhausted
            ? {
                action: 'recheck',
                busy: false,
                buttonLabel: '선택 완료',
                message: '로그인 상태를 확인할 수 없어 장소를 다시 확인해 주세요.',
                outcomeCounts: null,
                phase: 'terminal-failed',
                tone: 'error',
              }
            : projectNativeSavedPlaceSavePresentation(
                projectSavedPlaceCardState(this.state, this.dependencies.now()),
              );
    for (const listener of this.listeners) listener();
  }
}
