import {
  changeDayArrivalTime, changeDayStartTime, changeDayStopDuration, inspectDayTimetable, reorderDayTimetableStops, estimateDayWalkingMinutes,
  type DayConfirmedPlace, type DayItineraryDetail, type DayItineraryMutationReceipt, type DayRecommendationItem,
  type DayRecommendationRequest, type DayRecommendationResponse, type DaySearchContext, type DayTimetableStop,
} from '@pinpop/shared/day-itinerary';
import type { ClientMapSearchResponse, ClientMapSaveResponse } from '@pinpop/shared';
import type { PublicNeutralCandidate, NeutralIdentityChoice, NeutralCoordinate } from '@pinpop/shared';

type LocatedPlace = Readonly<{ location: Readonly<{ longitude: string; latitude: string }> | null; coordinateKind: NeutralCoordinate['kind'] | null }>;
/** A saved Naver place's stored location as a draft coordinate; personal places and removed stops have none. */
export function savedPlaceCoordinate(place: object | null | undefined): NeutralCoordinate | null {
  if (!place || !('location' in place) || !('coordinateKind' in place)) return null;
  const { location, coordinateKind } = place as LocatedPlace;
  if (location === null || coordinateKind === null) return null;
  const lat = Number(location.latitude), lng = Number(location.longitude);
  return Number.isFinite(lat) && Number.isFinite(lng) ? { lat, lng, kind: coordinateKind } : null;
}
import { buildNeutralMapSaveRequest, type NeutralComposedProof, type NeutralMapSaveRequest } from '@pinpop/shared/saved-place-card-client';
import { parseSavedPlaceScheduleUpdateRequest } from '@pinpop/shared/saved-place-course';
import { prepareNativeDayMutation, type NativeDayMutationSnapshot, type NativeDayRecommendationResult,
  type NativeCourseRequestResult, type MapVisitResult } from '../auth';

export interface NativeDayPort {
  enabled?(): boolean; requestEpoch?(): number; owner(): string; available(): boolean; epoch(): string | null; now(): number; today(): string;
  recommend(input: DayRecommendationRequest, signal: AbortSignal): Promise<NativeDayRecommendationResult>;
  read(id: string, signal: AbortSignal): Promise<NativeCourseRequestResult<DayItineraryDetail>>;
  mutate(snapshot: NativeDayMutationSnapshot, signal: AbortSignal, dispatched: () => void): Promise<NativeCourseRequestResult<DayItineraryMutationReceipt>>;
  search(query: string, signal: AbortSignal): Promise<MapVisitResult<ClientMapSearchResponse>>;
  proof(body: unknown, signal: AbortSignal): Promise<MapVisitResult<NeutralComposedProof>>;
  save(body: NeutralMapSaveRequest, key: string, signal: AbortSignal): Promise<MapVisitResult<ClientMapSaveResponse>>;
  key(): Promise<string>;
}
export type DayDraft = Readonly<{ name: string; date: string; items: readonly DayRecommendationItem[]; stops: readonly DayTimetableStop[];
  scheduleId?: string; revision?: number; dirty: boolean }>;
type CardAttempt = Readonly<{ candidateId: string; body: NeutralMapSaveRequest; key: string }>;
export type NativeDayState = Readonly<{
  legacy: boolean; owner: string; screen: 'input' | 'result' | 'detail'; phase: 'idle' | 'loading' | 'ready' | 'saving' | 'unknown' | 'error' | 'unavailable';
  input: DayRecommendationRequest; result: DayRecommendationResponse | null; draft: DayDraft | null; detail: DayItineraryDetail | null;
  message: string | null; retryAt: number | null; savedCards: Readonly<Record<string, string>>;
  pendingCard: CardAttempt | null; pendingSave: NativeDayMutationSnapshot | null;
  choice: Readonly<{ targetId: string; candidates: readonly PublicNeutralCandidate[]; context: DaySearchContext | null }> | null;
  choices: Readonly<Record<string, NeutralIdentityChoice>>;
}>;
export function emptyNativeDay(owner = ''): NativeDayState {
  return {legacy: false, owner, screen: 'input', phase: 'idle', input: {query: '', region: '', scope: 'MY_PLACES', allowExternal: false, intent: 'AUTO'},
    result: null, draft: null, detail: null, message: null, retryAt: null, savedCards: {}, pendingCard: null, pendingSave: null, choice: null, choices: {}};
}

/** All drafts, proofs, successful card IDs and exact retries belong to this owner in process memory. */
export class NativeDayController {
  private state: NativeDayState;
  private flight: AbortController | null = null;
  private active = false;
  private flightEpoch: number | undefined;
  private contexts = new Map<string, DaySearchContext>();
  constructor(private readonly port: NativeDayPort | undefined, private readonly changed: (state: NativeDayState) => void,
    private readonly saved: (id: string) => void) { this.state = emptyNativeDay(port?.owner()); }
  getSnapshot = () => this.state;
  enabled = () => this.port !== undefined && (this.port.enabled?.() ?? true);
  private publish(patch: Partial<NativeDayState>) {this.state = {...this.state, ...patch}; this.changed(this.state);}
  private ready() {return this.active && this.enabled() && !!this.port?.available() && this.port.owner() === this.state.owner;}
  locked = () => this.state.phase === 'saving' || this.state.phase === 'unknown';
  private editable() {return this.ready() && !this.locked() && this.flight === null;}
  private cancel() {this.flight?.abort(); this.flight = null;}
  setContext(active: boolean) {
    const owner = this.port?.owner() ?? '';
    if (owner !== this.state.owner) {this.cancel(); this.contexts.clear(); this.state = emptyNativeDay(owner); this.changed(this.state);}
    this.active = active;
    if (!active && this.flight) {
      this.cancel(); this.publish({phase: this.state.phase === 'saving' && (this.state.pendingCard || this.state.pendingSave) ? 'unknown' : 'idle'});
    }
  }
  reset() {this.cancel(); this.contexts.clear(); this.state = emptyNativeDay(this.port?.owner()); this.changed(this.state);}
  input(patch: Partial<DayRecommendationRequest>) {
    if (!this.editable()) return;
    const changed = ['query', 'region', 'scope'].some(key => key in patch && patch[key as keyof DayRecommendationRequest] !== this.state.input[key as keyof DayRecommendationRequest]);
    this.publish({input: {...this.state.input, ...patch, ...(changed ? {allowExternal: false, confirmedPlaces: [], confirmedSearchContexts: []} : {})},
      result: changed ? null : this.state.result, message: null});
  }
  manual() {if (this.editable()) this.publish({draft: null, result: null, screen: 'input'});}
  legacy() {if (this.editable()) this.publish({legacy: true});}
  conditions() {if (this.locked()) return; this.cancel(); this.publish({screen: 'input', phase: 'idle', message: null});}
  async recommend(intent?: 'DAY_ITINERARY', allowExternal = this.state.input.allowExternal) {
    if (!this.editable() || (this.state.retryAt ?? 0) > this.port!.now()) return;
    const input = {...this.state.input, allowExternal, ...(intent ? {intent} : {})};
    const flight = new AbortController(), owner = this.state.owner; this.flight = flight; this.flightEpoch = this.port?.requestEpoch?.();
    this.publish({screen: 'result', phase: 'loading', input, message: null, choice: null});
    try {
      const result = await this.port!.recommend(input, flight.signal);
      if (!this.current(flight, owner)) return;
      if (result.kind === 'success') {
        const value = result.value;
        this.contexts = new Map(value.searchContexts.map(context => [context.searchId, context]));
        this.publish({phase: 'ready', result: value, detail: null, savedCards: {}, pendingCard: null, pendingSave: null, choices: {},
          draft: {name: value.kind === 'DAY_ITINERARY' ? '나의 하루 일정' : '추천 장소', date: this.port!.today(), items: value.items,
            stops: value.kind === 'PLACE' ? [] : value.items.map((item, i) => value.timetable?.stops.find(stop => stop.candidateId === item.candidateId) ?? {candidateId: item.candidateId, arrivalTime: null, stayMinutes: 30, travelMinutesToNext: i === value.items.length - 1 ? 0 : 15}), dirty: false}});
      } else this.publish({...(result.kind === 'invalid' ? {screen: 'input' as const} : {}), phase: result.kind === 'unavailable' ? 'unavailable' : 'error',
        retryAt: result.kind === 'limited' || result.kind === 'auth' && result.problem.status === 429 ? result.retryNotBeforeEpochMs : null,
        message: result.kind === 'invalid' ? '입력한 장소·지역·시간을 확인해주세요.' : '추천을 가져오지 못했어요. 입력한 내용은 그대로예요.'});
    } catch {if (this.current(flight, owner)) this.publish({phase: 'error', message: '연결을 확인하고 다시 시도해주세요.'});}
    finally {if (this.flight === flight) this.flight = null;}
  }
  private current(flight: AbortController, owner: string) {return this.ready() && this.state.owner === owner && this.flight === flight && this.flightEpoch === this.port?.requestEpoch?.() && !flight.signal.aborted;}
  isConfirmed(item: DayRecommendationItem) {
    return (this.state.input.confirmedPlaces ?? []).some(place => item.source === 'NAVER' ? place.source === 'NAVER' && place.searchContextId === item.searchContextId && place.candidateId === item.naverCandidate?.candidateId
      : item.cardId ? place.source === 'OWNED' && place.cardId === item.cardId : place.source === 'PUBLIC_DB' && place.publicPlaceId === item.publicPlaceId);
  }
  confirm(item: DayRecommendationItem, identityChoice?: NeutralIdentityChoice, toggle = true) {
    if (!this.editable()) return;
    const place: DayConfirmedPlace = item.source === 'NAVER' ? {source: 'NAVER', searchContextId: item.searchContextId!, candidateId: item.naverCandidate!.candidateId, ...(identityChoice ? {identityChoice} : {})}
      : item.cardId ? {source: 'OWNED', cardId: item.cardId} : {source: 'PUBLIC_DB', publicPlaceId: item.publicPlaceId!};
    const previous = this.state.input.confirmedPlaces ?? [];
    const same = (value: DayConfirmedPlace) => place.source === 'OWNED' ? value.source === 'OWNED' && value.cardId === place.cardId : place.source === 'PUBLIC_DB'
      ? value.source === 'PUBLIC_DB' && value.publicPlaceId === place.publicPlaceId : value.source === 'NAVER' && value.candidateId === place.candidateId && value.searchContextId === place.searchContextId;
    if (!toggle && previous.some(same) && identityChoice === undefined) return;
    const confirmedPlaces = previous.filter(value => !same(value));
    if (!previous.some(same) || !toggle || identityChoice) confirmedPlaces.push(place);
    const ids = new Set(confirmedPlaces.flatMap(p => p.source === 'NAVER' ? [p.searchContextId] : []));
    this.input({confirmedPlaces, confirmedSearchContexts: [...this.contexts.values()].filter(c => ids.has(c.searchId))});
    this.publish({message: '선택한 장소를 반영했어요. 추천받기를 눌러 계속해주세요.'});
  }
  edit(patch: Partial<Pick<DayDraft, 'name' | 'date'>>) {if (this.editable() && this.state.draft) this.publish({draft: {...this.state.draft, ...patch, dirty: true}, message: null});}
  private stops(change: (stops: readonly DayTimetableStop[]) => readonly DayTimetableStop[], message?: string) {
    if (!this.editable() || !this.state.draft) return;
    try {this.publish({draft: {...this.state.draft, stops: change(this.state.draft.stops), dirty: true}, message: message ?? null});}
    catch {this.publish({message: '같은 날의 시간과 체류·이동 시간을 확인해주세요.'});}
  }
  start(time: string) {this.stops(s => changeDayStartTime(s, time), '시작 시각에 맞춰 방문 시각을 순서대로 맞췄어요.');}
  arrival(index: number, time: string | null) {this.stops(s => changeDayArrivalTime(s, index, time));}
  duration(index: number, change: {stayMinutes?: number | null; travelMinutesToNext?: number | null}) {
    this.stops(s => changeDayStopDuration(s, index, change), '뒤 장소의 방문 시각을 순서대로 맞췄어요.');
  }
  private reorder(items: readonly DayRecommendationItem[], stops: readonly DayTimetableStop[]) {
    const coordinates = Object.fromEntries(items.map(item => [item.candidateId, item.coordinate]));
    this.stops(previous => reorderDayTimetableStops(previous, stops, coordinates));
    this.publish({draft: {...this.state.draft!, items}});
  }
  add(item: import('@pinpop/shared').ClientLibraryItem) {
    const draft = this.state.draft; if (!this.editable() || !draft || draft.items.length >= 10 || draft.items.some(p => p.cardId === item.cardId)) return;
    const candidate: DayRecommendationItem = {candidateId: item.cardId, cardId: item.cardId, publicPlaceId: null, source: 'OWNED', name: item.displayName,
      address: item.address.displayLabel, category: item.libraryCategory ?? 'OTHER', coordinate: savedPlaceCoordinate('place' in item ? item.place : null), reason: '직접 고른 장소', businessHoursStatus: 'UNCONFIRMED', naverCandidate: null, searchContextId: null};
    this.reorder([...draft.items, candidate], [...draft.stops, {candidateId: candidate.candidateId, arrivalTime: null, stayMinutes: 30, travelMinutesToNext: 0}]);
  }
  toDay() {if (this.editable() && this.state.result) {for (const item of this.state.result.items) this.confirm(item, undefined, false); void this.recommend('DAY_ITINERARY');}}
  remove(id: string) {if (this.editable() && this.state.draft) this.reorder(this.state.draft.items.filter(item => item.candidateId !== id), this.state.draft.stops.filter(stop => stop.candidateId !== id));}
  move(index: number, to: number) {
    if (!this.editable() || !this.state.draft || to < 0 || to >= this.state.draft.items.length) return;
    const items = [...this.state.draft.items], stops = [...this.state.draft.stops];
    items.splice(to, 0, items.splice(index, 1)[0]!); stops.splice(to, 0, stops.splice(index, 1)[0]!); this.reorder(items, stops);
  }
  async load(id: string): Promise<DayItineraryDetail | null> {
    if (!this.ready() || this.locked()) return null;
    this.cancel();
    const flight = new AbortController(), owner = this.state.owner; this.flight = flight; this.flightEpoch = this.port?.requestEpoch?.();
    try {
      const result = await this.port!.read(id, flight.signal);
      if (!this.current(flight, owner)) return null;
      if (result.kind !== 'success') {this.publish({phase: 'error', message: '일정을 읽지 못했어요. 다시 확인해주세요.'}); return null;}
      this.publish({detail: result.value, result: null, screen: 'detail', phase: 'ready', draft: this.state.draft && (this.state.draft.scheduleId === undefined || this.state.draft.scheduleId === id) ? this.state.draft : null, message: null}); return result.value;
    } finally {if (this.flight === flight) this.flight = null;}
  }
  editDetail(copy = false) {
    const detail = this.state.detail;
    if (!this.editable() || detail?.kind !== 'DAY_ITINERARY' || !detail.timetable) return;
    const items: DayRecommendationItem[] = detail.schedule.course.stops.map(stop => ({candidateId: stop.cardId, source: 'OWNED', cardId: stop.cardId,
      publicPlaceId: null, name: stop.availability === 'REMOVED' ? '삭제된 장소' : ('name' in stop.place ? stop.place.name : stop.place.displayName),
      address: stop.availability === 'REMOVED' ? null : ('roadAddress' in stop.place ? stop.place.roadAddress ?? stop.place.lotAddress : stop.place.address.displayLabel), category: 'OTHER', coordinate: stop.availability === 'REMOVED' ? null : savedPlaceCoordinate(stop.place), reason: '저장한 일정의 장소',
      businessHoursStatus: 'UNCONFIRMED', naverCandidate: null, searchContextId: null}));
    const original = detail.timetable.stops.map(stop => ({...stop, candidateId: stop.cardId}));
    const activeIds = new Set(detail.schedule.course.stops.filter(stop => stop.availability === 'ACTIVE').map(stop => stop.cardId));
    const copiedItems = copy ? items.filter(item => activeIds.has(item.cardId!)) : items;
    // A removed stop joins its neighbours with a new edge; estimate it from their saved coordinates, not the default.
    const coordinates = Object.fromEntries(copiedItems.map(item => [item.candidateId, item.coordinate]));
    const copiedStops = copy ? reorderDayTimetableStops(original, original.filter(stop => activeIds.has(stop.cardId)), coordinates) : original;
    this.publish({screen: 'result', message: copy && copiedItems.length < items.length ? '삭제된 장소를 제외한 새 초안을 만들었어요. 원래 일정은 그대로예요.' : null,
      draft: {name: detail.schedule.course.name, date: copy ? this.port!.today() : detail.schedule.plannedForDate,
      items: copiedItems, stops: copiedStops, dirty: copy,
      ...(copy ? {} : {scheduleId: detail.schedule.scheduleId, revision: detail.schedule.revision})}, savedCards: {}, pendingCard: null, pendingSave: null});
  }
  async reconcile() {
    const draft = this.state.draft; if (!draft?.scheduleId || !this.editable()) return;
    const detail = await this.load(draft.scheduleId);
    if (detail?.kind === 'DAY_ITINERARY' && this.state.draft === draft) this.publish({screen: 'result', draft: {...draft, revision: detail.schedule.revision}, message: '최신 변경을 확인했어요. 작성한 내용으로 저장하려면 일정 저장을 눌러주세요.'});
  }
  cancelEdit() {if (!this.locked()) this.publish({draft: null, screen: 'detail', message: null});}
  async find(targetId: string, query?: string, autoSamePublic = false) {
    if (!this.editable()) return;
    const target = this.state.draft?.items.find(item => item.candidateId === targetId); if (!target) return;
    const flight = new AbortController(), owner = this.state.owner; this.flight = flight; this.flightEpoch = this.port?.requestEpoch?.();
    this.publish({phase: 'loading', message: null});
    try {
      const result = await this.port!.search(query ?? [target.name, target.address].filter(Boolean).join(' ').slice(0, 120), flight.signal);
      if (!this.current(flight, owner)) return;
      if (result.kind !== 'success' || result.value.schemaVersion !== 'map-search.v3') {this.publish({phase: 'error', message: '장소를 확인하지 못했어요. 다시 찾아주세요.'}); return;}
      const value = result.value; const candidates = value.results.filter((item): item is PublicNeutralCandidate => 'placeId' in item && item.regionMatch !== 'CONFLICTED');
      const context = value.selectionProof && value.expiresAt ? {searchId: value.searchId, selectionProof: value.selectionProof, expiresAt: value.expiresAt, dataEpoch: value.dataEpoch} : null;
      const same = candidates.filter(item => item.placeId === target.publicPlaceId);
      this.publish({phase: 'ready', choice: {targetId, candidates, context}, message: candidates.length ? '이름과 주소를 확인해 장소를 선택해주세요.' : '검색된 장소가 없어요. 검색어를 바꿔주세요.'});
      if (autoSamePublic && same.length === 1) this.choose(same[0]!);
    } finally {if (this.flight === flight) this.flight = null;}
  }
  choose(candidate: PublicNeutralCandidate, identityChoice?: NeutralIdentityChoice) {
    const choice = this.state.choice, draft = this.state.draft;
    if (!this.ready() || !choice || !choice.context || !draft || this.locked() || !choice.candidates.some(item => item.candidateId === candidate.candidateId)) return;
    const context = choice.context;
    this.contexts.set(context.searchId, context);
    const index = draft.items.findIndex(item => item.candidateId === choice.targetId);
    const changed = draft.items[index]?.publicPlaceId !== candidate.placeId || JSON.stringify(draft.items[index]?.coordinate) !== JSON.stringify(candidate.coordinate);
    const coordinates = draft.items.map((item, i) => i === index ? candidate.coordinate : item.coordinate);
    const stops = changed ? draft.stops.map((stop, i) => i !== index && i + 1 !== index ? stop : {...stop,
      travelMinutesToNext: i === draft.stops.length - 1 ? 0 : estimateDayWalkingMinutes(coordinates[i] ?? null, coordinates[i + 1] ?? null)}) : draft.stops;
    this.publish({choice: null, choices: {...this.state.choices, ...(identityChoice ? {[choice.targetId]: identityChoice} : {})},
      draft: {...draft, stops, dirty: true, items: draft.items.map(item => item.candidateId !== choice.targetId ? item : {...item, source: 'NAVER',
        publicPlaceId: candidate.placeId, cardId: candidate.savedCardId, name: candidate.name, address: candidate.roadAddress ?? candidate.lotAddress,
        category: candidate.libraryCategory, coordinate: candidate.coordinate, naverCandidate: candidate, searchContextId: context.searchId})}, message: '확인한 장소를 반영했어요. 저장 버튼으로 계속해주세요.'});
  }
  closeChoice() {this.publish({choice: null});}
  private valid(timetable = true): boolean {
    const draft = this.state.draft; if (!draft) return false;
    try {
      parseSavedPlaceScheduleUpdateRequest({plannedForDate: draft.date});
      const cards = draft.items.flatMap(item => {const id = this.state.savedCards[item.candidateId] ?? item.cardId; return id ? [id] : [];});
      if (new Set(cards).size !== cards.length) return false;
      return draft.name.trim().length > 0 && [...draft.name.trim()].length <= 80 && draft.date >= this.port!.today() && draft.items.length > 0 && draft.items.length <= 10 &&
        draft.stops.length === draft.items.length && draft.stops.every((stop, i) => stop.candidateId === draft.items[i]!.candidateId) && (!timetable || inspectDayTimetable(draft.stops).length === 0);
    } catch {return false;}
  }
  canSave = () => this.valid() && !this.locked() && this.state.phase !== 'loading' && this.state.choice === null;
  /** Only the visit times stop the save: the screen keeps the button pressable and asks for the times instead. */
  needsTimes = () => !this.valid() && this.valid(false) && !this.locked() && this.state.phase !== 'loading' && this.state.choice === null;
  async save() {
    if (!this.ready() || this.flight || this.state.choice || (!this.locked() && !this.valid())) return;
    const draft = this.state.draft; if (!draft) return;
    const priorUnknownCard = this.state.phase === 'unknown' && this.state.pendingCard !== null;
    const priorUnknownSave = this.state.phase === 'unknown' && this.state.pendingSave !== null;
    const flight = new AbortController(), owner = this.state.owner; this.flight = flight; this.flightEpoch = this.port?.requestEpoch?.();
    this.publish({phase: 'saving', message: null});
    try {
      for (const item of draft.items) {
        if (this.state.savedCards[item.candidateId] || item.cardId) continue;
        let attempt = this.state.pendingCard;
        if (!attempt) {
          const context = item.searchContextId ? this.contexts.get(item.searchContextId) : undefined;
          if (!item.naverCandidate || !context || Date.parse(context.expiresAt) <= this.port!.now()) {
            this.publish({phase: 'ready', message: '저장 전 장소 정보를 다시 확인해주세요.'});
            this.flight = null; await this.find(item.candidateId, undefined, item.source === 'PUBLIC_DB');
            if (item.source === 'PUBLIC_DB' && this.state.choice === null && this.state.draft?.items.find(p => p.candidateId === item.candidateId)?.naverCandidate) await this.save();
            return;
          }
          const composition = {selectionContext: {kind: 'MAP_SEARCH', requestId: context.searchId}, selections: [{candidateId: item.naverCandidate.candidateId,
            ...(this.state.choices[item.candidateId] ? {identityChoice: this.state.choices[item.candidateId]} : {})}], mapSearchSelectionProof: context.selectionProof};
          const proof = await this.port!.proof(composition, flight.signal);
          if (!this.current(flight, owner)) return;
          if (proof.kind !== 'success') {
            this.publish({phase: 'error', message: '장소 확인 기한이나 선택을 다시 확인해주세요.'});
            if (proof.kind === 'problem' && ['PROOF_EXPIRED', 'IDENTITY_SELECTION_CHANGED', 'IDENTITY_CONFLICT'].includes(proof.problem.code)) {this.publish({phase: 'ready'}); this.flight = null; await this.find(item.candidateId);}
            return;
          }
          const body = buildNeutralMapSaveRequest(composition, proof.value), key = await this.port!.key();
          if (!this.current(flight, owner)) return;
          attempt = {candidateId: item.candidateId, body, key}; this.publish({pendingCard: attempt});
        }
        const result = await this.port!.save(attempt.body, attempt.key, flight.signal);
        if (!this.current(flight, owner)) return;
        if (result.kind !== 'success') {
          const unknown = result.kind === 'transport' || result.kind === 'problem' && result.problem.status >= 500 || priorUnknownCard && result.kind === 'auth-required';
          this.publish({phase: unknown ? 'unknown' : 'error', pendingCard: unknown ? attempt : null,
            message: unknown ? '저장 결과를 확인하지 못했어요. 같은 요청으로 결과 확인을 눌러주세요.' : '완료된 장소는 보관했어요. 남은 장소를 다시 확인해주세요.'});
          if (result.kind === 'problem' && ['PROOF_EXPIRED', 'IDENTITY_SELECTION_CHANGED', 'IDENTITY_CONFLICT'].includes(result.problem.code)) {
            this.publish({phase: 'ready'}); this.flight = null; await this.find(item.candidateId); }
          return;
        }
        this.publish({savedCards: {...this.state.savedCards, [attempt.candidateId]: result.value.cardId}, pendingCard: null});
      }
      let snapshot = this.state.pendingSave;
      if (!snapshot) {
        const epoch = this.port!.epoch() ?? this.state.result?.dataEpoch ?? this.state.detail?.schedule.dataEpoch;
        if (!epoch) throw new Error('Missing owner epoch');
        const key = await this.port!.key(); if (!this.current(flight, owner)) return;
        snapshot = prepareNativeDayMutation({name: draft.name.trim(), plannedForDate: draft.date,
          stops: draft.stops.map(stop => ({cardId: this.state.savedCards[stop.candidateId] ?? draft.items.find(item => item.candidateId === stop.candidateId)!.cardId!,
            arrivalTime: stop.arrivalTime!, stayMinutes: stop.stayMinutes!, travelMinutesToNext: stop.travelMinutesToNext!}))},
          {key, expectedRevision: draft.revision ?? null}, epoch, draft.scheduleId);
        this.publish({pendingSave: snapshot});
      }
      let dispatched = false;
      const result = await this.port!.mutate(snapshot, flight.signal, () => {dispatched = true;});
      const unknown = result.kind === 'transport' && result.outcomeUnknown || result.kind === 'problem' && result.problem.status >= 500 || priorUnknownSave && (!dispatched || result.kind === 'auth');
      if (!this.current(flight, owner)) return;
      if (result.kind === 'success') {
        this.publish({phase: 'ready', screen: 'detail', result: null, draft: null, pendingSave: null, input: {...this.state.input, query: '', allowExternal: false, intent: 'AUTO', confirmedPlaces: [], confirmedSearchContexts: []}, message: '일정을 저장했어요.'});
        this.flight = null; this.saved(result.value.result.scheduleId);
      } else this.publish({phase: unknown ? 'unknown' : 'error',
        pendingSave: unknown ? snapshot : null,
        message: result.kind === 'problem' && result.problem.status === 409 ? '일정이 변경됐어요. 최신 내용을 다시 확인해주세요. 작성 내용은 보관돼요.' : '장소 저장은 유지돼요. 같은 요청으로 일정 저장 결과를 확인해주세요.'});
    } catch {if (this.current(flight, owner)) this.publish({phase: this.state.pendingCard || this.state.pendingSave ? 'unknown' : 'error', message: '저장한 장소와 작성 내용을 보관했어요. 다시 시도해주세요.'});}
    finally {if (this.flight === flight) this.flight = null;}
  }
}
