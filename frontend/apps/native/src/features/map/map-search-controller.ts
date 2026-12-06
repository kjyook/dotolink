import type {ClientMapSearchResponse, ClientMapSaveRequest, ClientMapSaveResponse, NeutralCandidate, NeutralIdentityChoice} from '@pinpop/shared';
import {buildNeutralMapSaveRequest, type NeutralComposedProof} from '@pinpop/shared/saved-place-card-client';
import {parseNeutralMapProofComposition} from '@pinpop/shared/map-place-save';
import {validateIdentityChoice} from '@pinpop/shared';
import {nativeMapResults, type NativeMapSearchResult} from './map-search-presentation';
import {
  parseMapPlaceSearchRequest,
} from '@pinpop/shared/map-place-search';
type MapVisitResult<T> =
  | Readonly<{ kind: 'success'; value: T }>
  | Readonly<{
      kind: 'problem';
      problem: { code: string; status: number; retryable: boolean };
      retryNotBefore?: number;
    }>
  | Readonly<{ kind: 'transport' | 'auth-required' }>;

export interface NativeMapSearchPort {
  onCardCreated?(): void;
  epoch(): number;
  search(query: string, signal: AbortSignal): Promise<MapVisitResult<ClientMapSearchResponse>>;
  save(
    body: ClientMapSaveRequest,
    key: string,
    signal: AbortSignal,
  ): Promise<MapVisitResult<ClientMapSaveResponse>>;
  selectionProof?: (input: unknown, signal: AbortSignal) => Promise<MapVisitResult<NeutralComposedProof>>;
  key(): Promise<string>;
  changed(): void;
  now(): number;
}
export type NativeMapSearchSnapshot = Readonly<{
  identityCandidate: NeutralCandidate | null;
  query: string;
  phase: 'idle' | 'loading' | 'ready' | 'empty' | 'error' | 'limited';
  response: ClientMapSearchResponse | null;
  selected: NativeMapSearchResult | null;
  selectionRevision: number;
  dropdown: boolean;
  message: string | null;
  retryAt: number | null;
  savePhase: 'idle' | 'pending' | 'unknown' | 'success' | 'error';
  savedCardId: string | null;
  saveNoticeVisible: boolean;
}>;
const initial = (): NativeMapSearchSnapshot => ({
  identityCandidate: null,
  query: '',
  phase: 'idle',
  response: null,
  selected: null,
  selectionRevision: 0,
  dropdown: false,
  message: null,
  retryAt: null,
  savePhase: 'idle',
  savedCardId: null,
  saveNoticeVisible: false,
});
/** One owner session, memory only. Unknown save receipts survive view changes and proof expiry. */
export class NativeMapSearchSession {
  private state = initial();
  private listeners = new Set<() => void>();
  private cache = new Map<string, ClientMapSearchResponse>();
  private responseQuery: string | null = null;
  private read: AbortController | null = null;
  private write: AbortController | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private generation = 0;
  private active = false;
  private disposed = false;
  private frozen: {
    key: string;
    body: ClientMapSaveRequest;
    selected: NativeMapSearchResult;
    query: string;
  } | null = null;
  private selectedAuthority: {body: ClientMapSaveRequest; expiresAt: string} | {composition: ReturnType<typeof parseNeutralMapProofComposition>; expiresAt: string} | null = null;
  private selectedExpiry: string | null = null;
  private cooldownUntil: number | null = null;
  constructor(
    readonly owner: number,
    private port: NativeMapSearchPort,
  ) {}
  update(port: NativeMapSearchPort) {
    this.port = port;
  }
  snapshot = () => this.state;
  canSelectResults = () =>
    (this.state.phase === 'ready' || this.state.phase === 'limited') &&
    this.responseQuery === this.state.query.trim();
  subscribe = (fn: () => void) => {
    this.listeners.add(fn);
    return () => {
      this.listeners.delete(fn);
    };
  };
  private publish(p: Partial<NativeMapSearchSnapshot>) {
    if (!this.disposed) {
      this.state = { ...this.state, ...p };
      this.listeners.forEach((fn) => fn());
    }
  }
  private owns(signal?: AbortSignal) {
    return this.active && !this.disposed && !signal?.aborted && this.port.epoch() === this.owner;
  }
  private cancelRead() {
    this.generation++;
    this.read?.abort();
    this.read = null;
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
  }
  activate(active: boolean) {
    if (this.active === active) return;
    this.active = active;
    if (!active) {
      this.cancelRead();
      this.write?.abort();
      this.write = null;
      this.clear();
    }
  }
  /** Explicit empty search entry; never starts a provider request or replaces an uncertain save. */
  beginDirectFind(): boolean {
    if (!this.owns() || this.frozen || ['pending', 'unknown'].includes(this.state.savePhase)) return false;
    this.cancelRead();
    this.selectedAuthority = null;
    this.publish({...initial(), dropdown:true, selectionRevision:this.state.selectionRevision+1});
    return true;
  }
  input(query: string) {
    if (!this.owns() || this.state.savePhase === 'pending' || query === this.state.query) return;
    if (query.trim() === this.state.query.trim() && this.read && this.state.phase === 'loading') {
      this.publish({ query, dropdown: true });
      return;
    }
    this.cancelRead();
    if (!query.trim()) {
      this.clear();
      return;
    }
    if (query.trim() !== this.state.query.trim()) this.selectedAuthority = null;
    this.publish({
      query,
      dropdown: true,
      phase: 'idle',
      message: null,
      selected: null,
      identityCandidate: null,
      savedCardId: null,
      saveNoticeVisible: false,
      savePhase: this.frozen ? this.state.savePhase : 'idle',
    });
    this.timer = setTimeout(() => {
      this.timer = null;
      void this.search();
    }, 350);
  }

  async search(force = false) {
    if (!this.owns() || this.state.savePhase === 'pending') return;
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    let query: string;
    try {
      query = parseMapPlaceSearchRequest({ query: this.state.query }).query;
    } catch {
      return;
    }
    if (this.cooldownUntil !== null && this.port.now() < this.cooldownUntil) {
      this.publish({
        phase: 'limited',
        retryAt: this.cooldownUntil,
        message: '검색 요청이 많아요. 잠시 후 다시 시도해 주세요.',
      });
      return;
    }
    if (this.read && this.state.phase === 'loading') return;
    const cached = this.cache.get(query);
    if (
      !force &&
      cached &&
      (cached.expiresAt === null || Date.parse(cached.expiresAt) > this.port.now())
    ) {
      this.responseQuery = query;
      this.publish({
        response: cached,
        phase: cached.results.length ? 'ready' : 'empty',
        dropdown: true,
        message: null,
        retryAt: null,
      });
      return;
    }
    this.cancelRead();
    this.selectedAuthority = null;
    const generation = this.generation;
    const abort = new AbortController();
    this.read = abort;
    this.publish({ phase: 'loading', dropdown: true, message: null, identityCandidate: null });
    try {
      const r = await this.port.search(query, abort.signal);
      if (!this.owns(abort.signal) || generation !== this.generation) return;
      if (r.kind === 'success') {
        this.responseQuery = query;
        this.cache.set(query, r.value);
        if (this.cache.size > 16) this.cache.delete(this.cache.keys().next().value!);
        this.publish({
          response: r.value,
          phase: r.value.results.length ? 'ready' : 'empty',
          retryAt: null,
          message: null,
        });
      } else if (r.kind === 'problem' && r.problem.status === 429) {
        this.cooldownUntil = r.retryNotBefore ?? this.port.now() + 60000;
        this.publish({
          phase: 'limited',
          retryAt: this.cooldownUntil,
          message: '검색 요청이 많아요. 잠시 후 다시 시도해 주세요.',
        });
      } else if(r.kind === 'problem' && r.problem.code === 'IDENTITY_CONFLICT') {
        this.publish({phase:'error',message:'같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.'});
      } else
        this.publish({
          phase: 'error',
          message:
            r.kind === 'auth-required'
              ? '로그인 후 장소를 검색해 주세요.'
              : '검색을 불러오지 못했어요. 다시 검색해 주세요.',
        });
    } catch {
      if (this.owns(abort.signal) && generation === this.generation)
        this.publish({ phase: 'error', message: '검색을 불러오지 못했어요. 다시 검색해 주세요.' });
    } finally {
      if (this.read === abort) this.read = null;
    }
  }
  select(resultId: string) {
    if (!this.owns() || this.state.savePhase === 'pending' || !this.canSelectResults()) return;
    const response = this.state.response;
    const selected = response ? nativeMapResults(response).find((r) => r.resultId === resultId) : undefined;
    if (!selected || !response) return;
    this.cancelRead();
    this.selectedExpiry = response.expiresAt;
    this.selectedAuthority = selected.kind === 'NAVER_PLACE' && response.schemaVersion === 'map-search.v3' && response.selectionProof && response.expiresAt
      ? {composition: parseNeutralMapProofComposition({selectionContext: {kind: 'MAP_SEARCH', requestId: response.searchId}, selections: [{candidateId: selected.neutral.candidateId}], mapSearchSelectionProof: response.selectionProof}), expiresAt: response.expiresAt}
      : selected.kind === 'KAKAO_PLACE' && response.selectionProof && response.expiresAt
        ? {
            body: { selectionProof: response.selectionProof, resultId },
            expiresAt: response.expiresAt,
          }
        : null;
    this.publish({
      selected,
      identityCandidate: null,
      selectionRevision: this.state.selectionRevision + 1,
      dropdown: false,
      savePhase: this.frozen ? this.state.savePhase : 'idle',
      saveNoticeVisible: true,
      savedCardId: selected.kind !== 'ADDRESS' ? selected.savedCardId : null,
      message: null,
    });
  }
  chooseIdentity(choice: NeutralIdentityChoice) {if (!this.state.identityCandidate || this.state.selected?.kind !== 'NAVER_PLACE' || this.state.identityCandidate !== this.state.selected.neutral) return; this.publish({identityCandidate: null}); void this.save(choice);}
  cancelIdentity() {this.publish({identityCandidate: null});}
  isCurrentSelection(selected: NativeMapSearchResult) {return this.owns() && this.state.selected === selected;}
  results() {return this.state.response ? nativeMapResults(this.state.response) : [];}
  expired() {
    return (
      this.state.selected != null && this.state.selected.kind !== 'ADDRESS' &&
      this.selectedExpiry !== null &&
      Date.parse(this.selectedExpiry) <= this.port.now()
    );
  }
  expire() {
    if (this.expired() && !this.frozen)
      this.publish({ message: '검색 결과가 만료되었어요. 다시 검색해 주세요.', identityCandidate: null });
  }
  clear() {
    this.cancelRead();
    this.responseQuery = null;
    this.selectedAuthority = null;
    this.selectedExpiry = null;
    this.publish({
      ...initial(),
      selectionRevision: this.state.selectionRevision + 1,
      // Closing a view releases presentation only; an ambiguous write still owns its receipt.
      savePhase: this.frozen ? (this.write ? 'pending' : 'unknown') : 'idle',
    });
  }
  hasUnresolvedSave() {
    return this.frozen !== null;
  }
  isSelectedSaveAttempt() {
    return this.frozen !== null && ('resultId' in this.frozen.body ? this.frozen.body.resultId : this.frozen.body.selectedCandidateIds[0]) === this.state.selected?.resultId;
  }
  restoreUnresolvedSave() {
    if (!this.owns() || !this.frozen) return;
    this.cancelRead();
    this.selectedAuthority = null;
    this.selectedExpiry = null;
    this.publish({
      query: this.frozen.query,
      selected: this.frozen.selected,
      identityCandidate: null,
      dropdown: false,
      selectionRevision: this.state.selectionRevision + 1,
      saveNoticeVisible: true,
      savedCardId: null,
      message:
        this.state.savePhase === 'pending'
          ? null
          : '저장 결과를 확인하지 못했어요. 같은 요청으로 확인해 주세요.',
    });
  }
  async save(identityChoice?: NeutralIdentityChoice) {
    if (!this.owns() || this.state.savePhase === 'pending') return;
    const selected = this.state.selected;
    if (this.frozen && !this.isSelectedSaveAttempt()) {
      this.restoreUnresolvedSave();
      return;
    }
    if (!this.frozen) {
      if (!selected || selected.kind === 'ADDRESS' || this.state.savedCardId) return;
      if (this.expired()) {
        this.expire();
        return;
      }
      if (selected.kind === 'NAVER_PLACE' && selected.neutral.identitySelection === 'CHOOSE_EXISTING_OR_NEW' && identityChoice === undefined) {this.publish({identityCandidate: selected.neutral}); return;}
      if (selected.kind === 'NAVER_PLACE') {try {validateIdentityChoice(selected.neutral, identityChoice);} catch {return;}}
      const authority = this.selectedAuthority;
      if (!authority) {
        this.publish({ message: '검색 결과에서 장소를 다시 선택해 주세요.' });
        return;
      }
      const generation = this.generation;
      this.publish({ savePhase: 'pending', message: null });
      try {
        let body: ClientMapSaveRequest;
        if ('composition' in authority) {
          if (!this.port.selectionProof || selected.kind !== 'NAVER_PLACE') throw new Error('Proof unavailable');
          const composition = parseNeutralMapProofComposition({...authority.composition,
            selections: [{candidateId: selected.neutral.candidateId, ...(identityChoice ? {identityChoice} : {})}]});
          const preparation = new AbortController(); this.write = preparation;
          try {const issued = await this.port.selectionProof(composition, preparation.signal);
            if (!this.owns(preparation.signal) || generation !== this.generation) return;
            if(issued.kind === 'problem' && issued.problem.code === 'IDENTITY_CONFLICT'){this.publish({savePhase:'error',message:'같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.'});return;}
            if (issued.kind !== 'success') throw new Error('Proof unavailable'); body = buildNeutralMapSaveRequest(composition, issued.value);
          } finally {if (this.write === preparation) this.write = null;}
        } else body = authority.body;
        const key = await this.port.key();
        if (!this.owns() || generation !== this.generation) return;
        this.frozen = { key, body, selected, query: this.state.query };
      } catch {
        if (this.owns())
          this.publish({ savePhase: 'error', message: '저장 요청을 준비하지 못했어요.' });
        return;
      }
    }
    const attempt = this.frozen;
    const abort = new AbortController();
    this.write = abort;
    this.publish({ savePhase: 'pending', message: null });
    try {
      const r = await this.port.save(attempt.body, attempt.key, abort.signal);
      if (!this.owns(abort.signal) || this.write !== abort) return;
      if (r.kind === 'success') {
        this.frozen = null;
        this.publish({
          savePhase: 'success',
          savedCardId: r.value.cardId,
          message: '보관함에 저장했어요.',
        });
        if (r.value.outcome === 'CREATED') {
          try { this.port.onCardCreated?.(); } catch { /* Keep the confirmed save successful. */ }
        }
        this.port.changed();
      } else if (r.kind === 'problem' && r.problem.status < 500) {
        this.frozen = null;
        if(r.problem.code === 'IDENTITY_CONFLICT'){this.publish({savePhase:'error',message:'같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.'});}
        else if (r.problem.code === 'MAP_SAVE_PROOF_EXPIRED') {
          this.selectedAuthority = null;
          this.selectedExpiry = new Date(0).toISOString();
          this.cache.delete(this.state.query.trim());
          this.publish({
            savePhase: 'error',
            message: '검색 결과가 만료되었어요. 다시 검색해 주세요.',
          });
        } else
          this.publish({
            savePhase: 'error',
            message: '장소를 저장하지 못했어요. 다시 시도해 주세요.',
          });
      } else
        this.publish({
          savePhase: 'unknown',
          message: this.state.saveNoticeVisible
            ? '저장 결과를 확인하지 못했어요. 같은 요청으로 확인해 주세요.'
            : null,
        });
    } catch {
      if (this.owns(abort.signal))
        this.publish({
          savePhase: 'unknown',
          message: this.state.saveNoticeVisible
            ? '저장 결과를 확인하지 못했어요. 같은 요청으로 확인해 주세요.'
            : null,
        });
    } finally {
      if (this.write === abort) this.write = null;
    }
  }
  dispose() {
    this.activate(false);
    this.disposed = true;
    this.frozen = null;
    this.cache.clear();
    this.responseQuery = null;
    this.state = initial();
    this.listeners.clear();
  }
}
