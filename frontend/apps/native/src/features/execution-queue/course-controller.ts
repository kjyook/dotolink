import { NativeDayController, emptyNativeDay, type NativeDayPort, type NativeDayState } from './day-itinerary-controller';
import type {ClientLibraryResponse, ClientLibraryItem, ClientCourseDetail, ClientCourseStop, ClientScheduleDetail, ClientScheduleCalendar, ClientCourseReceipt} from '@pinpop/shared';
import {
  compareSavedPlaceScheduleOrder,
  parseSavedPlaceCourseWriteRequest,
  parseSavedPlaceScheduleUpdateRequest,
  savedPlaceCourseWeekDates,
  type CourseListPreviewStop,
  type SavedPlaceCourseListRow,
} from '@pinpop/shared/saved-place-course';
import type { DayItineraryDetail } from '@pinpop/shared/day-itinerary';
import { normalizeSavedPlaceLibrarySearch, type SavedPlaceLibraryQueryCategory, type SavedPlaceLibraryQueryInput } from '@pinpop/shared/saved-place-library-ux';
import {
  prepareNativeCourseMutation,
  validateNativeRecommendationInput, normalizeNativePreference, validNativePreference,
  type NativePreferenceRequest, type NativePreferenceResult,
  type NativeRecommendationInput,
  type NativeRecommendationResult,
  type NativeCourseMutationInput,
  type NativeCourseMutationSnapshot,
  type NativeCourseMutationResult,
  type NativeCourseReadKind,
  type NativeCourseReadRequest,
  type NativeCourseReadValues,
  type NativeCourseRequestResult,
  type NativeSavedPlacePrivateRequestResult,
} from '../auth';
import { emptyCoursePreference, preferenceBackBlocked, type CoursePreference } from './course-preference';
import { decodeKeywordPreference, keywordPreferenceDraft, preferenceKeywords, type PreferenceKeywordId } from './preference-keywords';
import { emptyCourseRecommendation, recommendationCanCreateCourse, type CourseRecommendation } from './course-recommendation';

export type CourseView =
  | Readonly<{ kind: 'home' }>
  | Readonly<{ kind: 'places' | 'order' | 'recommendation' | 'recommendation-result' | 'preference' }>
  | Readonly<{ kind: 'course'; courseId: string }>
  | Readonly<{ kind: 'schedule'; scheduleId: string }>
  | Readonly<{ kind: 'date' }>;
export type CoursePlacePreview = Readonly<{ displayName: string; address: string | null; thumbnail: string | null; removed: boolean }>;
export type CourseDraft = Readonly<{
  courseId: string | null; expectedRevision: number | null; name: string; cardIds: readonly string[];
  initialName: string; initialCardIds: readonly string[]; returnScheduleId: string | null;
}>;
export type ScheduleDraft = Readonly<{
  courseId: string; scheduleId: string | null; expectedRevision: number; plannedForDate: string; startTime: string | null;
  initialDate: string; initialTime: string | null;
}>;
type ReadChannel = NativeCourseReadKind | 'library';
export type CourseDeletion = Readonly<
  { kind: 'course'; courseId: string; revision: number; count: number } |
  { kind: 'schedule'; scheduleId: string; courseId: string; revision: number }
>;
export type CourseOperation = Readonly<{
  phase: 'idle' | 'preparing' | 'pending' | 'unknown' | 'definite' | 'saved';
  snapshot: NativeCourseMutationSnapshot | null; message: string | null;
  receipt: ClientCourseReceipt | null; conflict: boolean;
}>;
export type CoursePreview = Readonly<{ revision: number; stops: readonly CourseListPreviewStop[] }>;
export type DayTimetableEntry = Readonly<{ revision: number; timetable: DayItineraryDetail['timetable'] }>;
type ListRow<K extends 'courses' | 'schedules'> = NativeCourseReadValues[K]['items'][number];
function coursePreviewPatch(previous: NativeCourseState['coursePreviews'], rows: readonly ListRow<'courses'>[]) {
  const next = { ...previous };
  for (const row of rows) {
    if ('previewStops' in row) next[row.courseId] = { revision: row.revision, stops: row.previewStops };
    else delete next[row.courseId];
  }
  return next;
}
function dayTimetablePatch(previous: NativeCourseState['dayTimetables'], rows: readonly ListRow<'schedules'>[]) {
  const next = { ...previous };
  for (const row of rows) {
    if ('timetable' in row) next[row.scheduleId] = { revision: row.revision, timetable: row.timetable };
    else delete next[row.scheduleId];
  }
  return next;
}
export type NativeCourseState = Readonly<{
  ownerGeneration: number; view: CourseView; tab: 'calendar' | 'courses'; selectedDate: string;
  courses: readonly SavedPlaceCourseListRow[]; courseCursor: string | null;
  schedules: readonly ClientScheduleDetail[]; scheduleCursor: string | null;
  /** Echoed list preview projection, bound to the row revision it came with; absent when the server did not echo it. */
  coursePreviews: Readonly<Record<string, CoursePreview>>;
  dayTimetables: Readonly<Record<string, DayTimetableEntry>>;
  courseDetails: Readonly<Record<string, ClientCourseDetail>>;
  scheduleDetails: Readonly<Record<string, ClientScheduleDetail>>;
  calendar: ClientScheduleCalendar | null;
  library: readonly ClientLibraryItem[]; libraryCursor: string | null; libraryTotal: number | null;
  search: string; category: SavedPlaceLibraryQueryCategory; librarySearchError: string | null;
  courseDraft: CourseDraft | null; scheduleDraft: ScheduleDraft | null;
  previews: Readonly<Record<string, CoursePlacePreview>>;
  reads: Readonly<Partial<Record<ReadChannel, 'loading' | 'ready' | 'error'>>>;
  readMessage: string | null; operation: CourseOperation; deletion: CourseDeletion | null;
  preference: CoursePreference;
  recommendation: CourseRecommendation;
  day: NativeDayState;
  picker: Readonly<{ open: boolean; detent: number; scrollOffset: number }>;
  placeDetail: Readonly<{ cardId: string; principalEpoch: number }> | null;
}>;
export interface NativeCoursePort {
  readonly day?: NativeDayPort;
  readonly ownerGeneration: () => number;
  readonly isAvailable?: () => boolean;
  readonly principalEpoch?: () => number;
  readonly recommendationPlaceContract?: () => 'neutral-v2' | null;
  readonly preference?: (request: NativePreferenceRequest, signal: AbortSignal, onDispatched: () => void) => Promise<NativePreferenceResult>;
  readonly recommend?: (input: NativeRecommendationInput, signal: AbortSignal) => Promise<NativeRecommendationResult>;
  readonly now: () => number;
  readonly read: <K extends NativeCourseReadKind>(request: NativeCourseReadRequest<K>, signal: AbortSignal) => Promise<NativeCourseRequestResult<NativeCourseReadValues[K]>>;
  readonly mutate: (snapshot: NativeCourseMutationSnapshot, signal: AbortSignal, onDispatched: () => void) => Promise<NativeCourseMutationResult>;
  readonly key: () => Promise<string>;
  readonly library: (query: SavedPlaceLibraryQueryInput, signal: AbortSignal) => Promise<NativeSavedPlacePrivateRequestResult<ClientLibraryResponse>>;
}

export function nativeCourseToday(now: number): string {
  const parts = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(now);
  return ['year', 'month', 'day'].map((name) => parts.find((part) => part.type === name)!.value).join('-');
}
export function nativeCourseShiftDate(date: string, amount: number): string {
  const value = new Date(date + 'T00:00:00Z');
  value.setUTCDate(value.getUTCDate() + amount);
  const result = value.toISOString().slice(0, 10);
  parseSavedPlaceScheduleUpdateRequest({ plannedForDate: result });
  return result;
}
export function nativeCourseWeekStart(date: string): string {
  const day = new Date(date + 'T00:00:00Z').getUTCDay();
  const monday = nativeCourseShiftDate(date, -(day + 6) % 7);
  return savedPlaceCourseWeekDates(monday)[0]!;
}
const idle = (): CourseOperation => ({ phase: 'idle', snapshot: null, message: null, receipt: null, conflict: false });
export function emptyNativeCourseState(owner: number, now: number): NativeCourseState {
  return {
    ownerGeneration: owner, view: { kind: 'home' }, tab: 'calendar', selectedDate: nativeCourseToday(now),
    courses: [], courseCursor: null, schedules: [], scheduleCursor: null, coursePreviews: {}, dayTimetables: {}, courseDetails: {}, scheduleDetails: {},
    calendar: null, library: [], libraryCursor: null, libraryTotal: null, search: '', category: 'CAFE', librarySearchError: null,
    courseDraft: null, scheduleDraft: null, previews: {}, reads: {}, readMessage: null, operation: idle(), deletion: null,
    preference: emptyCoursePreference(),
    recommendation: emptyCourseRecommendation(), day: emptyNativeDay(),
    picker: { open: false, detent: 0, scrollOffset: 0 }, placeDetail: null,
  };
}
const preview = (stop: ClientCourseStop): CoursePlacePreview => stop.availability === 'REMOVED'
  ? { displayName: '삭제된 장소', address: null, thumbnail: null, removed: true }
  : { displayName: 'name' in stop.place ? stop.place.name : stop.place.displayName, address: 'roadAddress' in stop.place ? stop.place.roadAddress ?? stop.place.lotAddress : stop.place.address.displayLabel, thumbnail: stop.place.thumbnail?.url ?? null, removed: false };
const libraryPreview = (item: ClientLibraryItem): CoursePlacePreview =>
  ({ displayName: item.displayName, address: item.address.displayLabel, thumbnail: item.thumbnail?.url ?? null, removed: false });
const locked = (operation: CourseOperation): boolean => ['preparing', 'pending', 'unknown'].includes(operation.phase);
const mergeRows = <T>(previous: readonly T[], incoming: readonly T[], id: (row: T) => string): T[] => {
  const rows = new Map(previous.map((row) => [id(row), row]));
  incoming.forEach((row) => rows.set(id(row), row));
  return [...rows.values()];
};
const wait = (ms: number, signal: AbortSignal): Promise<void> => new Promise((resolve, reject) => {
  const abort = () => { clearTimeout(timer); signal.removeEventListener('abort', abort); reject(new Error('Cancelled')); };
  const timer = setTimeout(() => { signal.removeEventListener('abort', abort); resolve(); }, ms);
  signal.addEventListener('abort', abort, { once: true });
  if (signal.aborted) abort();
});

/** Owner-scoped process memory. Server projections never replace form fields. */
export class NativeCourseController {
  private state: NativeCourseState;
  readonly day: NativeDayController;
  private active = false;
  private visible = false;
  private selected = false;
  private readonly listeners = new Set<() => void>();
  private readonly reads = new Map<ReadChannel, AbortController>();
  private write: { controller: AbortController; dispatched: boolean } | null = null;
  private preferenceFlight: { controller: AbortController; dispatched: boolean } | null = null;
  private recommendationFlight: AbortController | null = null;
  private recommendationEpoch: number | null = null;
  private deletionGeneration = 0;
  private contextGeneration = 0;
  private pendingLibraryScrollOffset: number | undefined;
  private preferenceReturnPresentation: { owner: number; picker: NativeCourseState['picker']; detail: NativeCourseState['placeDetail'] } | null = null;
  private navigationGeneration = 0;
  private projectionGeneration = 0;
  private dayScheduleGeneration = 0;
  private readonly courseProjectionGenerations = new Map<string, number>();
  private readonly courseRowGenerations = new Map<string, number>();
  constructor(private readonly port: NativeCoursePort) {
    this.state = emptyNativeCourseState(port.ownerGeneration(), port.now());
    this.day = new NativeDayController(port.day ? {...port.day, available: () => port.day!.available() && !locked(this.state.operation)} : undefined, day => this.publish({day, ...(this.state.view.kind.startsWith('recommendation') ? {view: {kind: day.screen === 'input' ? 'recommendation' as const : 'recommendation-result' as const}} : {})}), id => {
      this.publish({view: {kind: 'schedule', scheduleId: id}, courseDraft: null, scheduleDraft: null}); void this.refresh();
      this.notifyPetScheduleCreated('DAY_QUERY', 'PLACE_QUERY');
    });
    this.state = {...this.state, day: this.day.getSnapshot()};
  }
  getSnapshot = (): NativeCourseState => this.state;
  subscribe = (listener: () => void): (() => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private placeContract: "neutral-v1"|"neutral-v2"|null = null;
  private petSeed: Readonly<{ key: string; kind: NativeCoursePetSeed['kind'] }> | null = null;
  private petScheduleCreated: ((key: string) => void) | null = null;
  private projectionScope: Readonly<{ contract: 'neutral-v1' | 'neutral-v2' | null; epoch: string | null }> | null = null;
  private acceptPlaceProjection(value: unknown): boolean {
    if (value === null || typeof value !== 'object' || !('schemaVersion' in value) || typeof value.schemaVersion !== 'string') return false;
    const contract = value.schemaVersion.endsWith('.neutral.v2') ? 'neutral-v2' : value.schemaVersion.endsWith('.neutral.v1') ? 'neutral-v1' : null;
    const epoch = contract === null ? null : 'dataEpoch' in value && typeof value.dataEpoch === 'string' ? value.dataEpoch : null;
    if (contract !== null && epoch === null) return false;
    if (this.projectionScope !== null && (this.projectionScope.contract !== contract || this.projectionScope.epoch !== epoch)) return false;
    this.projectionScope = { contract, epoch };
    this.placeContract = contract;
    return true;
  }
  private currentLibraryPicker(): NativeCourseState['picker'] {
    const picker = this.state.picker, offset = this.pendingLibraryScrollOffset;
    return offset === undefined || offset === picker.scrollOffset ? picker : { ...picker, scrollOffset: offset };
  }
  private publish(patch: Partial<NativeCourseState>): void {
    // Carry the latest offset into real state transitions without notifying on scroll.
    const picker = this.currentLibraryPicker();
    this.pendingLibraryScrollOffset = undefined;
    if (patch.view && patch.view.kind !== this.state.view.kind) {
      patch = { ...patch, picker: patch.picker ?? { ...picker, open: false }, placeDetail: patch.placeDetail ?? null };
      if (!['preference', 'places'].includes(patch.view!.kind)) this.preferenceReturnPresentation = null;
    } else if (!patch.picker && picker !== this.state.picker) {
      patch = { ...patch, picker };
    }
    if (patch.view && patch.view.kind !== 'preference' && !patch.view.kind.startsWith('recommendation')) {
      this.cancelRecommendation();
      const draft = patch.courseDraft === undefined ? this.state.courseDraft : patch.courseDraft;
      const keepInput = (patch.view.kind === 'places' || patch.view.kind === 'order') && draft?.courseId === null;
      const previous = this.state.recommendation;
      // A method switch keeps only this owner's in-memory form, never a result
      // or an in-flight request. Leaving creation clears the form as before.
      patch = { ...patch, recommendation: { ...emptyCourseRecommendation(), retryAt: previous.retryAt,
        ...(keepInput ? { input: previous.input, filtersExpanded: previous.filtersExpanded, generation: previous.generation + 1 } : {}) } };
    }
    if (patch.view !== undefined && patch.view !== this.state.view ||
      patch.selectedDate !== undefined && patch.selectedDate !== this.state.selectedDate ||
      patch.tab !== undefined && patch.tab !== this.state.tab) this.navigationGeneration++;
    this.state = { ...this.state, ...patch }; this.listeners.forEach((listener) => listener());
  }
  private owns(owner = this.state.ownerGeneration): boolean { return owner === this.state.ownerGeneration && owner === this.port.ownerGeneration(); }
  private ready(): boolean { return this.owns() && this.active && this.visible && (this.port.isAvailable?.() ?? true); }
  isLocked = (): boolean => this.day.locked() || !this.ready() || locked(this.state.operation) || this.preferenceBackBlocked();
  private cancelReads(): void {
    this.contextGeneration++;
    const reads = { ...this.state.reads };
    this.reads.forEach((controller, channel) => { controller.abort(); delete reads[channel]; });
    this.reads.clear();
    this.publish({ reads });
  }
  private cancelFlights(): void {
    this.day.setContext(false);
    this.day.setContext(this.active && this.visible);
    this.cancelPreference();
    this.cancelRecommendation();
    if (this.state.recommendation.phase === 'loading') this.publish({
      view: { kind: 'recommendation' }, recommendation: { ...this.state.recommendation, phase: 'input', value: null },
    });
    this.cancelReads();
    const write = this.write;
    this.write = null;
    if (write !== null) {
      write.controller.abort();
      this.publish({ operation: write.dispatched && this.state.operation.snapshot !== null
        ? { ...this.state.operation, phase: 'unknown', message: '처리 결과를 확인하지 못했어요. 같은 요청으로 다시 시도해주세요.' }
        : idle() });
    }
  }
  setContext(owner: number, active: boolean, visible: boolean, selected = visible, principalEpoch = owner): void {
    const previousActive = this.active, previousVisible = this.visible, previousSelected = this.selected;
    if (owner !== this.state.ownerGeneration) {
      this.preferenceReturnPresentation = null;
      this.petSeed = null;
      this.placeContract=null; this.projectionScope=null;
      this.cancelFlights();
      this.projectionGeneration = 0; this.courseProjectionGenerations.clear(); this.courseRowGenerations.clear();
      this.state = {...emptyNativeCourseState(owner, this.port.now()), day: this.day.getSnapshot()};
      this.listeners.forEach((listener) => listener());
    }
    this.active = active; this.visible = visible; this.selected = selected;
    this.day.setContext(active && visible);
    if (this.recommendationEpoch !== principalEpoch) {
      const invalidatePreference = this.recommendationEpoch !== null && this.state.preference.ownerEpoch !== null;
      this.recommendationEpoch = principalEpoch;
      if (invalidatePreference && !(this.day.enabled() && this.state.day.draft)) {
        this.cancelPreference();
        const manual = this.state.view.kind === 'places' && this.state.courseDraft?.courseId === null;
        if (manual) this.preferenceReturnPresentation = { owner, picker: this.currentLibraryPicker(), detail: this.state.placeDetail };
        this.publish({ preference: { ...this.state.preference,
          ...(manual ? { editing: true, returnView: 'places' as const } : {}) },
          ...(['preference', 'recommendation', 'recommendation-result'].includes(this.state.view.kind) || manual ? { view: { kind: 'preference' as const } } : {}) });
      }
      this.cancelRecommendation();
      if (this.state.view.kind.startsWith('recommendation') && !(this.day.enabled() && this.state.day.draft)) this.recommendationConditions();
    }
    if (!active || !visible) { this.cancelFlights(); return; }
    if (this.state.view.kind === 'preference' && this.state.preference.ownerEpoch !== null &&
      this.state.preference.ownerEpoch !== principalEpoch) void this.loadPreference();
    if (!previousSelected && selected && this.state.view.kind !== 'preference' && this.state.courseDraft === null && this.state.scheduleDraft === null && this.state.day.draft === null && !this.state.day.input.query && !this.day.locked() && !locked(this.state.operation)) {
      const today = nativeCourseToday(this.port.now());
      this.publish({ view: { kind: 'home' }, tab: 'calendar', selectedDate: today,
        ...(today === this.state.selectedDate ? {} : { schedules: [], scheduleCursor: null }) });
    }
    if (!previousActive || !previousVisible) void this.refresh();
  }
  dispose(): void { this.day.reset(); this.preferenceReturnPresentation = null; this.petSeed = null; this.placeContract=null; this.projectionScope=null; this.active = false; this.visible = false; this.listeners.clear(); this.cancelFlights(); this.courseProjectionGenerations.clear(); this.courseRowGenerations.clear(); this.state = emptyNativeCourseState(this.port.ownerGeneration(), this.port.now()); }
  private changedForm(patch: Partial<NativeCourseState>): void {
    if (this.isLocked()) return;
    this.publish({ ...patch, operation: this.state.operation.phase === 'definite' ? { ...idle(), conflict: this.state.operation.conflict } : this.state.operation });
  }
  setTab(tab: 'calendar' | 'courses'): void { if (!this.ready()) return; this.publish({ tab }); void this.refreshHome(); }
  selectDate(date: string): void {
    if (!this.ready()) return;
    try { parseSavedPlaceScheduleUpdateRequest({ plannedForDate: date }); nativeCourseWeekStart(date); }
    catch { return; }
    this.publish({ selectedDate: date, ...(date === this.state.selectedDate ? {} : { schedules: [], scheduleCursor: null }) }); void this.refreshHome();
  }
  shiftWeek(amount: -7 | 7): void { try { this.selectDate(nativeCourseShiftDate(this.state.selectedDate, amount)); } catch { /* Closed date range. */ } }
  today(): void { this.selectDate(nativeCourseToday(this.port.now())); }

  private async read<K extends NativeCourseReadKind>(request: NativeCourseReadRequest<K>, onNotFound?: () => void): Promise<NativeCourseReadValues[K] | null> {
    if (!this.ready()) return null;
    const channel = request.kind;
    this.reads.get(channel)?.abort();
    const controller = new AbortController(), owner = this.state.ownerGeneration;
    this.reads.set(channel, controller);
    this.publish({ reads: { ...this.state.reads, [channel]: 'loading' }, readMessage: null });
    const current = () => this.ready() && this.owns(owner) && this.reads.get(channel) === controller && !controller.signal.aborted;
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        let result: NativeCourseRequestResult<NativeCourseReadValues[K]>;
        try { result = await this.port.read(request, controller.signal); }
        catch { result = { kind: 'transport', reason: 'network', outcomeUnknown: false }; }
        if (!current()) return null;
        if (result.kind === 'success' && !this.acceptPlaceProjection(result.value)) result = { kind: 'transport', reason: 'contract', outcomeUnknown: false };
        if (result.kind === 'success') {
          this.publish({ reads: { ...this.state.reads, [channel]: 'ready' } });
          return result.value;
        }
        const transient = result.kind === 'transport' && (result.reason === 'network' || result.reason === 'timeout') ||
          result.kind === 'problem' && result.problem.status === 503;
        if (transient && attempt === 0) { await wait(1_000, controller.signal); if (!current()) return null; continue; }
        if (result.kind === 'problem' && result.problem.status === 404) onNotFound?.();
        this.publish({ reads: { ...this.state.reads, [channel]: 'error' }, readMessage:
          result.kind === 'auth' ? '로그인 상태를 확인해주세요.' :
          result.kind === 'problem' && result.problem.status === 404 ? '찾을 수 없는 코스 또는 일정이에요.' :
          result.kind === 'problem' && result.problem.status === 503 ? '지금은 일정을 이용할 수 없어요. 잠시 후 다시 확인해주세요.' :
          '최신 정보를 불러오지 못했어요. 작성한 내용은 보관돼요.' });
        return null;
      }
      return null;
    } catch { return null; }
    finally { if (this.reads.get(channel) === controller) this.reads.delete(channel); }
  }

  private courseRows(rows: readonly SavedPlaceCourseListRow[], requestGeneration?: number, details = this.state.courseDetails): SavedPlaceCourseListRow[] {
    return rows.map(row => {
      const course = details[row.courseId], courseGeneration = this.courseProjectionGenerations.get(row.courseId) ?? 0;
      const rowGeneration = requestGeneration ?? this.courseRowGenerations.get(row.courseId) ?? 0;
      if (course === undefined || course.revision < row.revision || course.revision === row.revision && courseGeneration < rowGeneration) {
        this.courseRowGenerations.set(row.courseId, rowGeneration); return row;
      }
      this.courseRowGenerations.set(row.courseId, courseGeneration);
      const photo = course.stops.find(stop => stop.availability === 'ACTIVE' && stop.place.thumbnail !== null);
      return { ...row, name: course.name, revision: course.revision, stopCount: course.stops.length,
        hasRemovedStops: course.stops.some(stop => stop.availability === 'REMOVED'), linkedScheduleCount: course.linkedScheduleCount,
        representativeThumbnail: photo?.availability === 'ACTIVE' ? photo.place.thumbnail : null, updatedAt: course.updatedAt };
    }).sort((a, b) => a.updatedAt > b.updatedAt ? -1 : a.updatedAt < b.updatedAt ? 1 : a.courseId > b.courseId ? -1 : 1);
  }
  private scheduleProjection(incoming: readonly ClientScheduleDetail[], requestGeneration: number, incomingCourse?: ClientCourseDetail): Pick<NativeCourseState, 'courseDetails' | 'scheduleDetails' | 'schedules' | 'courses'> {
    const courseDetails = { ...this.state.courseDetails };
    const scheduleDetails = { ...this.state.scheduleDetails };
    for (const value of incoming) {
      const previous = scheduleDetails[value.scheduleId];
      scheduleDetails[value.scheduleId] = previous !== undefined && previous.revision > value.revision ? previous : value;
    }
    const parents = [...incoming.map(row => row.course), ...(incomingCourse === undefined ? [] : [incomingCourse])];
    for (const course of parents) {
      const previous = courseDetails[course.courseId];
      const previousGeneration = this.courseProjectionGenerations.get(course.courseId) ?? 0;
      // Card projections and linked counts can change without a course revision.
      if (previous === undefined || course.revision > previous.revision || course.revision === previous.revision && requestGeneration >= previousGeneration) {
        courseDetails[course.courseId] = course;
        this.courseProjectionGenerations.set(course.courseId, Math.max(requestGeneration, previousGeneration));
      }
    }
    for (const [id, row] of Object.entries(scheduleDetails)) {
      const course = courseDetails[row.course.courseId] ?? row.course;
      if (course !== row.course) {
        const family=(schema:string)=>schema==='saved-place-course.neutral.v1'?'v1':schema==='saved-place-course.neutral.v2'?'v2':'legacy';
        const rowFamily=family(row.schemaVersion),courseFamily=family(course.schemaVersion);
        if(rowFamily===courseFamily&&(rowFamily==='legacy'||'dataEpoch' in row&&'dataEpoch' in course&&row.dataEpoch===course.dataEpoch))scheduleDetails[id]={...row,course} as ClientScheduleDetail;
      }
    }
    return { courseDetails, scheduleDetails, courses: this.courseRows(this.state.courses, undefined, courseDetails),
      schedules: this.state.schedules.map(row => scheduleDetails[row.scheduleId] ?? row)
        .filter(row => row.plannedForDate === this.state.selectedDate).sort(compareSavedPlaceScheduleOrder) };
  }
  async refreshHome(): Promise<void> {
    if (!this.ready()) return;
    const date = this.state.selectedDate, owner = this.state.ownerGeneration, generation = this.contextGeneration;
    const weekStart = nativeCourseWeekStart(date), projectionGeneration = ++this.projectionGeneration;
    await Promise.all([
      this.read({ kind: 'courses', limit: 20 }).then((value) => { if (value !== null && this.ready() && this.owns(owner) && generation === this.contextGeneration) this.publish({ courses: this.courseRows(value.items, projectionGeneration), coursePreviews: coursePreviewPatch(this.state.coursePreviews, value.items), courseCursor: value.page.nextCursor }); }),
      this.read({ kind: 'schedules', plannedForDate: date, limit: 20 }).then((value) => {
        if (value !== null && this.ready() && this.owns(owner) && generation === this.contextGeneration && this.state.selectedDate === date) {
          const projection = this.scheduleProjection(value.items, projectionGeneration);
          const items = value.items.map(item => projection.scheduleDetails[item.scheduleId]!);
          this.publish({ ...projection, dayTimetables: dayTimetablePatch(this.state.dayTimetables, value.items), schedules: items.filter(item => item.plannedForDate === date).sort(compareSavedPlaceScheduleOrder), scheduleCursor: value.page.nextCursor });
        }
      }),
      this.read({ kind: 'calendar', weekStart }).then((value) => { if (value !== null && this.ready() && this.owns(owner) && generation === this.contextGeneration && nativeCourseWeekStart(this.state.selectedDate) === weekStart) this.publish({ calendar: value }); }),
    ]);
  }
  async appendCourses(): Promise<void> {
    const cursor = this.state.courseCursor, owner = this.state.ownerGeneration, generation = this.contextGeneration;
    if (cursor === null || this.state.reads.courses === 'loading') return;
    const projectionGeneration = ++this.projectionGeneration;
    const value = await this.read({ kind: 'courses', cursor, limit: 20 });
    if (value !== null && this.ready() && this.owns(owner) && generation === this.contextGeneration) this.publish({ coursePreviews: coursePreviewPatch(this.state.coursePreviews, value.items), courses: mergeRows(this.state.courses, this.courseRows(value.items, projectionGeneration), (row) => row.courseId)
      .sort((a, b) => a.updatedAt > b.updatedAt ? -1 : a.updatedAt < b.updatedAt ? 1 : a.courseId > b.courseId ? -1 : 1), courseCursor: value.page.nextCursor });
  }
  async appendSchedules(): Promise<void> {
    const cursor = this.state.scheduleCursor, date = this.state.selectedDate, owner = this.state.ownerGeneration, generation = this.contextGeneration;
    if (cursor === null || this.state.reads.schedules === 'loading') return;
    const projectionGeneration = ++this.projectionGeneration;
    const value = await this.read({ kind: 'schedules', plannedForDate: date, cursor, limit: 20 });
    if (value !== null && this.ready() && this.owns(owner) && generation === this.contextGeneration && this.state.selectedDate === date) {
      const projection = this.scheduleProjection(value.items, projectionGeneration);
      const items = value.items.map(item => projection.scheduleDetails[item.scheduleId]!);
      this.publish({ ...projection, dayTimetables: dayTimetablePatch(this.state.dayTimetables, value.items), schedules: mergeRows(projection.schedules, items, row => row.scheduleId)
        .filter(item => item.plannedForDate === date).sort(compareSavedPlaceScheduleOrder), scheduleCursor: value.page.nextCursor });
    }
  }
  async loadCourse(courseId: string): Promise<ClientCourseDetail | null> {
    const owner = this.state.ownerGeneration, generation = this.contextGeneration, projectionGeneration = ++this.projectionGeneration;
    const value = await this.read({ kind: 'course', courseId }, () => {
      this.cancelReads();
      const courseDetails = { ...this.state.courseDetails }; delete courseDetails[courseId];
      this.publish({ courseDetails, courses: this.state.courses.filter(row => row.courseId !== courseId),
        scheduleDetails: Object.fromEntries(Object.entries(this.state.scheduleDetails).filter(([, row]) => row.course.courseId !== courseId)),
        schedules: this.state.schedules.filter(row => row.course.courseId !== courseId), calendar: null });
    });
    if (!this.ready() || !this.owns(owner) || generation !== this.contextGeneration) return null;
    if (value === null) return null;
    const projection = this.scheduleProjection([], projectionGeneration, value);
    const current = projection.courseDetails[courseId]!;
    this.publish({ ...projection,
      previews: { ...this.state.previews, ...Object.fromEntries(current.stops.map((stop) => [stop.cardId, preview(stop)])) } });
    return current;
  }
  async loadSchedule(scheduleId: string): Promise<ClientScheduleDetail | null> {
    const owner = this.state.ownerGeneration, generation = this.contextGeneration, projectionGeneration = ++this.projectionGeneration;
    let value: ClientScheduleDetail | null;
    if (this.day.enabled() && !this.state.day.legacy) {
      const read = ++this.dayScheduleGeneration;
      this.publish({reads: {...this.state.reads, schedule: 'loading'}, readMessage: null});
      const detail = await this.day.load(scheduleId);
      if (!this.ready() || !this.owns(owner) || generation !== this.contextGeneration || read !== this.dayScheduleGeneration) return null;
      value = detail?.schedule ?? null; this.placeContract = 'neutral-v2';
      this.publish({reads: {...this.state.reads, schedule: value ? 'ready' : 'error'}, readMessage: value ? null : this.state.day.message});
    } else value = await this.read({ kind: 'schedule', scheduleId }, () => {
      const courseId = this.state.scheduleDetails[scheduleId]?.course.courseId ?? this.state.schedules.find(row => row.scheduleId === scheduleId)?.course.courseId;
      this.cancelReads();
      const courseDetails = { ...this.state.courseDetails }; if (courseId !== undefined) delete courseDetails[courseId];
      this.publish({ courseDetails, courses: this.state.courses.filter(row => row.courseId !== courseId),
        scheduleDetails: Object.fromEntries(Object.entries(this.state.scheduleDetails).filter(([id, row]) => id !== scheduleId && row.course.courseId !== courseId)),
        schedules: this.state.schedules.filter(row => row.scheduleId !== scheduleId), calendar: null });
    });
    if (!this.ready() || !this.owns(owner) || generation !== this.contextGeneration) return null;
    if (value === null) return null;
    const projection = this.scheduleProjection([value], projectionGeneration);
    const current = projection.scheduleDetails[scheduleId]!;
    this.publish({ ...projection,
      previews: { ...this.state.previews, ...Object.fromEntries(current.course.stops.map((stop) => [stop.cardId, preview(stop)])) } });
    return current;
  }
  async refresh(): Promise<void> {
    const view = this.state.view;
    await Promise.all([
      this.refreshHome(),
      view.kind === 'course' ? this.loadCourse(view.courseId) :
      view.kind === 'schedule' ? this.loadSchedule(view.scheduleId) :
      this.state.courseDraft?.courseId !== null && this.state.courseDraft?.courseId !== undefined ? this.loadCourse(this.state.courseDraft.courseId) :
      this.state.scheduleDraft?.scheduleId ? this.loadSchedule(this.state.scheduleDraft.scheduleId) :
      this.state.scheduleDraft !== null ? this.loadCourse(this.state.scheduleDraft.courseId) : Promise.resolve(null),
      view.kind === 'places' ? this.loadLibrary() : Promise.resolve(),
    ]);
  }
  private canStartMutation(): boolean {
    if (this.isLocked()) return false;
    if (this.state.courseDraft !== null || this.state.scheduleDraft !== null || this.state.day.draft !== null) {
      this.cancelDeletion();
      this.resumeDraft();
      return false;
    }
    return true;
  }
  private cancelRecommendation(): void {
    this.recommendationFlight?.abort();
    this.recommendationFlight = null;
  }
  private cancelPreference(): void {
    const flight = this.preferenceFlight;
    this.preferenceFlight = null;
    if (!flight) return;
    flight.controller.abort();
    const p = this.state.preference;
    const unknown = p.submitted !== null && (flight.dispatched || p.phase === 'checking');
    this.publish({ preference: { ...p, phase: unknown ? 'unknown' : p.phase === 'saving' ? 'error' : 'load-error',
      message: unknown ? '저장 결과를 먼저 확인해 주세요.' : '연결을 확인하고 다시 시도해 주세요.' } });
  }
  private preferenceReady(): boolean {
    const p = this.state.preference;
    return p.saved !== null && validNativePreference(p.saved) &&
      p.ownerEpoch === (this.port.principalEpoch?.() ?? this.state.ownerGeneration) && !preferenceBackBlocked(p);
  }
  preferenceBackBlocked = (): boolean => this.state.view.kind === 'preference' && preferenceBackBlocked(this.state.preference);
  async loadPreference(): Promise<void> {
    if (!this.ready() || this.preferenceFlight || this.state.view.kind !== 'preference') return;
    const before = this.state.preference, checking = before.submitted !== null;
    const flight = { controller: new AbortController(), dispatched: false };
    const owner = this.state.ownerGeneration, epoch = this.port.principalEpoch?.() ?? owner;
    this.preferenceFlight = flight;
    this.publish({ preference: { ...before, phase: checking ? 'checking' : 'loading', message: null, authRequired: false } });
    const current = () => this.ready() && this.owns(owner) && (this.port.principalEpoch?.() ?? owner) === epoch &&
      this.preferenceFlight === flight && !flight.controller.signal.aborted && this.state.view.kind === 'preference';
    try {
      const result = await this.port.preference?.({ kind: 'read' }, flight.controller.signal, () => undefined) ?? { kind: 'auth-required' };
      if (!current()) return;
      if (result.kind === 'success') {
        if (checking && result.preferenceText !== before.submitted) {
          this.publish({ preference: { ...before, phase: 'conflict', saved: result.preferenceText,
            submitted: null, ownerEpoch: epoch, authRequired: false,
            message: '현재 저장된 취향과 작성한 내용이 달라요. 작성한 취향을 저장하려면 다시 저장해 주세요.' } });
        } else if (!checking && this.preferenceReturnPresentation?.owner === owner && before.draft === before.saved &&
          result.preferenceText === before.saved && validNativePreference(result.preferenceText)) {
          this.acceptPreference(result.preferenceText, epoch);
        } else if (!checking && (before.editing || before.draft !== (before.saved ?? ''))) {
          // The owner lineage survived foreground validation. Preserve its editor
          // draft while refreshing the account value; never replay a pending PUT.
          const changed = before.saved !== result.preferenceText;
          this.publish({ preference: { ...before, phase: changed ? 'conflict' : 'input',
            saved: result.preferenceText, ownerEpoch: epoch, message: changed ? '현재 저장된 취향이 바뀌었어요. 작성한 내용은 그대로예요.' : null } });
        } else if (checking || result.preferenceText !== '') {
          this.acceptPreference(result.preferenceText, epoch);
        } else {
          this.publish({ preference: { ...before, phase: 'input', saved: '', ownerEpoch: epoch, message: null, authRequired: false } });
        }
      } else {
        this.publish({ preference: { ...before, phase: checking ? 'unknown' : 'load-error',
          authRequired: result.kind === 'auth-required' || result.kind === 'auth' && [401, 403].includes(result.problem.status),
          message: checking ? '저장 상태를 확인하지 못했어요. 작성한 내용은 그대로예요.' : '저장된 취향을 확인해야 일정을 시작할 수 있어요. 잠시 후 다시 시도해 주세요.' } });
      }
    } catch {
      if (current()) this.publish({ preference: { ...before, phase: checking ? 'unknown' : 'load-error',
        message: '연결을 확인하고 다시 시도해 주세요.' } });
    } finally { if (this.preferenceFlight === flight) this.preferenceFlight = null; }
  }
  private acceptPreference(preferenceText: string, epoch: number): void {
    const before = this.state.preference;
    const presentation = before.editing && before.returnView === 'places' && this.preferenceReturnPresentation?.owner === this.state.ownerGeneration
      ? this.preferenceReturnPresentation : null;
    this.preferenceReturnPresentation = null;
    this.publish({ preference: { ...before, phase: 'idle', saved: preferenceText, draft: preferenceText, keywordIds: decodeKeywordPreference(preferenceText),
      submitted: null, ownerEpoch: epoch, editing: false, message: null, authRequired: false },
      view: { kind: before.editing ? before.returnView : 'recommendation' },
      ...(presentation ? { picker: presentation.picker, placeDetail: presentation.detail ? { ...presentation.detail, principalEpoch: epoch } : null } : {}) });
  }
  editPreference(): void {
    if (!this.ready() || !this.preferenceReady() || this.isLocked() ||
      !['recommendation', 'places'].includes(this.state.view.kind)) return;
    this.cancelRecommendation();
    this.publish({ view: { kind: 'preference' }, preference: { ...this.state.preference, phase: 'input',
      editing: true, draft: this.state.preference.saved!, keywordIds: decodeKeywordPreference(this.state.preference.saved!), message: null, authRequired: false,
      returnView: this.state.view.kind === 'places' ? 'places' : 'recommendation' } });
  }
  setPreferenceDraft(draft: string): void {
    if (!this.ready() || this.state.view.kind !== 'preference' ||
      !['input', 'error', 'conflict'].includes(this.state.preference.phase)) return;
    this.publish({ preference: { ...this.state.preference, draft, keywordIds: decodeKeywordPreference(draft), phase: 'input', message: null, authRequired: false } });
  }
  replacePreferenceWithKeywords(): void {
    if (!this.ready() || this.state.view.kind !== 'preference' || !['input', 'error', 'conflict'].includes(this.state.preference.phase)) return;
    this.publish({ preference: { ...this.state.preference, draft: '', keywordIds: [], phase: 'input', message: null, authRequired: false } });
  }
  togglePreferenceKeyword(id: PreferenceKeywordId): void {
    const p = this.state.preference;
    if (!this.ready() || this.state.view.kind !== 'preference' || !['input', 'error', 'conflict'].includes(p.phase) ||
      p.keywordIds === null || !preferenceKeywords.some(word => word.id === id)) return;
    const selected = p.keywordIds.includes(id);
    if (!selected && p.keywordIds.length >= 5) return;
    const keywordIds = selected ? p.keywordIds.filter(word => word !== id) : [...p.keywordIds, id];
    this.publish({ preference: { ...p, keywordIds, draft: keywordPreferenceDraft(keywordIds), phase: 'input', message: null, authRequired: false } });
  }
  async savePreference(): Promise<void> {
    const before = this.state.preference;
    if (!this.ready() || this.preferenceFlight || this.state.view.kind !== 'preference' ||
      !['input', 'error', 'conflict'].includes(before.phase) || !validNativePreference(before.draft) || decodeKeywordPreference(before.draft) === null) return;
    const submitted = normalizeNativePreference(before.draft), owner = this.state.ownerGeneration;
    const epoch = this.port.principalEpoch?.() ?? owner;
    const flight = { controller: new AbortController(), dispatched: false };
    this.preferenceFlight = flight;
    this.publish({ preference: { ...before, phase: 'saving', submitted, message: null, authRequired: false } });
    const current = () => this.ready() && this.owns(owner) && (this.port.principalEpoch?.() ?? owner) === epoch &&
      this.preferenceFlight === flight && !flight.controller.signal.aborted && this.state.view.kind === 'preference';
    try {
      const result = await this.port.preference?.({ kind: 'write', preferenceText: submitted }, flight.controller.signal,
        () => { flight.dispatched = true; }) ?? { kind: 'auth-required' };
      if (!current()) return;
      if (result.kind === 'success' && result.preferenceText === submitted) this.acceptPreference(result.preferenceText, epoch);
      else {
        const unknown = result.kind === 'success' || 'outcomeUnknown' in result && result.outcomeUnknown;
        this.publish({ preference: { ...this.state.preference, phase: unknown ? 'unknown' : 'error',
          submitted: unknown ? submitted : null,
          authRequired: result.kind === 'auth-required' || result.kind === 'auth' && [401, 403].includes(result.problem.status),
          message: unknown ? '연결이 끊겨 저장 결과를 확인하지 못했어요. 작성한 내용은 그대로 보관하고 있어요.' :
            '취향을 저장하지 못했어요. 작성한 내용은 그대로예요. 다시 저장해 주세요.' } });
      }
    } catch {
      if (current()) this.publish({ preference: { ...this.state.preference, phase: flight.dispatched ? 'unknown' : 'error',
        submitted: flight.dispatched ? submitted : null, message: '연결을 확인하고 다시 시도해 주세요.' } });
    } finally { if (this.preferenceFlight === flight) this.preferenceFlight = null; }
  }

  useLegacySchedule(id: string): void {this.day.legacy(); void this.loadSchedule(id);}
  useLegacyRecommendation(): void {
    this.day.legacy(); const input = this.state.day.input;
    this.publish({view: {kind: 'recommendation'}, recommendation: {...emptyCourseRecommendation(), input: {query: input.query, region: input.region ?? '', scope: input.scope, category: 'ALL'}}});
  }
  openRecommendation(): void {
    this.day.setContext(this.active && this.visible);
    if (!this.owns() || !this.visible || locked(this.state.operation)) return;
    if (this.state.day.draft || this.state.day.pendingCard || this.state.day.pendingSave || this.state.day.input.query) {this.resumeDraft(); return;}
    if (this.state.courseDraft || this.state.scheduleDraft) { this.resumeDraft(); return; }
    this.cancelRecommendation();
    if (!this.day.locked()) this.day.reset();
    if (!this.ready()) {
      this.publish({ view: { kind: 'recommendation' }, recommendation: emptyCourseRecommendation() }); return;
    }
    const previous = this.state.preference;
    const retained = previous.submitted !== null || previous.draft !== (previous.saved ?? '');
    this.publish({ view: { kind: 'preference' }, preference: retained ? previous : emptyCoursePreference(),
      recommendation: { ...emptyCourseRecommendation(), retryAt: this.state.recommendation.retryAt }, deletion: null });
    if (!retained) void this.loadPreference();
  }
  private canSwitchCreationMethod(): boolean {
    return !this.isLocked() && this.preferenceReady() && this.state.scheduleDraft === null &&
      (this.state.courseDraft === null || this.state.courseDraft.courseId === null) &&
      (this.state.view.kind === 'places' || this.state.view.kind.startsWith('recommendation'));
  }
  switchCreationMethod(method: 'recommendation' | 'manual'): void {
    if (!this.canSwitchCreationMethod()) return;
    if (method === 'recommendation') {
      if (this.state.view.kind === 'places') this.recommendationConditions();
    } else if (this.state.view.kind !== 'places') {
      if (this.day.enabled()) this.day.manual();
      if (this.state.courseDraft === null) this.createCourse('CAFE');
      else { this.publish({ view: { kind: 'places' } }); void this.loadLibrary(); }
    }
  }
  setRecommendationFiltersExpanded(filtersExpanded: boolean): void {
    if (!this.ready() || this.state.view.kind !== 'recommendation') return;
    this.publish({ recommendation: { ...this.state.recommendation, filtersExpanded } });
  }
  setRecommendationInput(patch: Partial<NativeRecommendationInput>): void {
    if (!this.ready() || this.state.view.kind !== 'recommendation') return;
    this.cancelRecommendation();
    const previous = this.state.recommendation;
    this.publish({ recommendation: { ...previous, input: { ...previous.input, ...patch }, phase: 'input',
      value: null, submitted: null, invalid: null, generation: previous.generation + 1 } });
  }
  recommendationConditions(scope?: NativeRecommendationInput['scope']): void {
    if (!this.owns()) return;
    this.cancelRecommendation();
    const previous = this.state.recommendation;
    this.publish({ view: { kind: 'recommendation' }, recommendation: { ...previous,
      input: scope ? { ...previous.input, scope } : previous.input, phase: 'input', value: null,
      submitted: null, invalid: null, generation: previous.generation + 1 } });
  }
  async requestRecommendation(): Promise<void> {
    if (!this.ready() || !this.preferenceReady() || !this.state.view.kind.startsWith('recommendation') || this.recommendationFlight ||
      (this.state.recommendation.retryAt ?? 0) > this.port.now()) return;
    const previous = this.state.recommendation;
    const prepared = validateNativeRecommendationInput(previous.input);
    if (!prepared.valid) {
      this.publish({ view: { kind: 'recommendation' }, recommendation: { ...previous, phase: 'input', value: null,
        invalid: prepared.field, validationAttempt: previous.validationAttempt + 1 } });
      return;
    }
    const flight = new AbortController(), owner = this.state.ownerGeneration;
    const epoch = this.port.principalEpoch?.() ?? owner;
    this.recommendationFlight = flight;
    this.publish({ view: { kind: 'recommendation-result' }, recommendation: { ...previous, phase: 'loading',
      value: null, submitted: prepared.value, invalid: null, generation: previous.generation + 1, ownerEpoch: epoch, retryAt: null } });
    const current = () => this.ready() && this.owns(owner) && (this.port.principalEpoch?.() ?? owner) === epoch &&
      this.state.view.kind === 'recommendation-result' && this.recommendationFlight === flight && !flight.signal.aborted;
    try {
      const result = await this.port.recommend?.(prepared.value, flight.signal) ?? { kind: 'auth-required' };
      if (!current()) return;
      const state = this.state.recommendation;
      if (result.kind === 'success') this.publish({ recommendation: { ...state, value: result.value,
        phase: result.value.status === 'READY' ? 'ready' : 'empty' } });
      else if (result.kind === 'invalid') this.publish({ view: { kind: 'recommendation' }, recommendation: {
        ...state, phase: 'input', invalid: result.field, validationAttempt: state.validationAttempt + 1 } });
      else if (result.kind === 'limited' || result.kind === 'auth' && result.problem.status === 429)
        this.publish({ recommendation: { ...state, phase: 'limited', retryAt: result.retryNotBeforeEpochMs } });
      else this.publish({ recommendation: { ...state, phase:
        result.kind === 'unavailable' || result.kind === 'auth' && result.problem.status === 503 ? 'unavailable' :
        result.kind === 'auth-required' || result.kind === 'auth' && [401, 403].includes(result.problem.status) ? 'auth' : 'error' } });
    } catch { if (current()) this.publish({ recommendation: { ...this.state.recommendation, phase: 'error' } }); }
    finally { if (this.recommendationFlight === flight) this.recommendationFlight = null; }
  }
  /** Pet handoff (squirrel-pet-companion R11): fills an existing editor only; never writes. */
  setPetScheduleCreatedListener(listener: ((key: string) => void) | null): void { this.petScheduleCreated = listener; }
  applyPetSeed(seed: NativeCoursePetSeed): 'applied' | 'busy' | 'not-ready' {
    if (!this.ready()) return 'not-ready';
    const day = this.state.day;
    if (this.isLocked() || this.day.locked() || this.state.courseDraft !== null || this.state.scheduleDraft !== null ||
      day.draft !== null || day.pendingCard !== null || day.pendingSave !== null) return 'busy';
    if (seed.kind === 'COURSE_FROM_PLACES') {
      const places = seed.places.slice(0, 10);
      if (places.length === 0) return 'busy';
      if (this.port.recommendationPlaceContract) this.placeContract = this.port.recommendationPlaceContract();
      this.publish({ courseDraft: { courseId: null, expectedRevision: null, name: '', cardIds: places.map((place) => place.cardId),
        initialName: '', initialCardIds: [], returnScheduleId: null }, view: { kind: 'order' }, operation: idle(), deletion: null,
        previews: { ...this.state.previews, ...Object.fromEntries(places.map((place) => [place.cardId, {
          displayName: place.displayName, address: place.address, thumbnail: null, removed: false,
        }])) } });
    } else if (seed.kind === 'DAY_QUERY') {
      if (day.input.query) return 'busy';
      this.openRecommendation();
      // Without day mode the pet only opens the existing entry (R10 PLAN_DAY).
      if (this.day.enabled()) this.day.input({ query: seed.query, ...(seed.plannedForDate ? { plannedForDate: seed.plannedForDate } : {}) });
    } else {
      if (day.input.query) return 'busy';
      this.openRecommendation();
      // `pet-ai-recommend-handoff` R5: prefill only; the user presses "추천받기". Changing query/scope resets
      // `allowExternal` to false and the pet never turns it on.
      if (this.day.enabled()) this.day.input({ query: seed.query, scope: 'ALL_PLACES',
        ...(seed.region ? { region: seed.region } : {}), ...(seed.plannedForDate ? { plannedForDate: seed.plannedForDate } : {}) });
    }
    this.petSeed = { key: seed.key, kind: seed.kind };
    return 'applied';
  }
  private notifyPetScheduleCreated(...kinds: readonly NativeCoursePetSeed['kind'][]): void {
    const seed = this.petSeed;
    if (seed === null || !kinds.includes(seed.kind)) return;
    this.petSeed = null;
    this.petScheduleCreated?.(seed.key);
  }
  createCourseFromRecommendation(): void {
    const recommendation = this.state.recommendation;
    if (this.state.view.kind !== 'recommendation-result' || recommendation.phase !== 'ready' ||
      recommendation.ownerEpoch !== (this.port.principalEpoch?.() ?? this.state.ownerGeneration) ||
      !recommendationCanCreateCourse(recommendation.value) || !this.canSwitchCreationMethod()) return;
    const items = recommendation.value!.items;
    // Recommendations have no place projection. Use the current Auth profile's
    // existing mutation contract even when home projections have not arrived.
    if (this.port.recommendationPlaceContract) this.placeContract = this.port.recommendationPlaceContract();
    this.publish({ courseDraft: { courseId: null, expectedRevision: null, name: this.state.courseDraft?.name ?? '', cardIds: items.map(item => item.cardId!),
      initialName: '', initialCardIds: [], returnScheduleId: null }, view: { kind: 'order' }, operation: idle(),
      previews: { ...this.state.previews, ...Object.fromEntries(items.map(item => [item.cardId!, {
        displayName: item.placeName, address: item.address, thumbnail: null, removed: false,
      }])) } });
  }
  openCourse(courseId: string): void { if (this.isLocked()) return; this.publish({ view: { kind: 'course', courseId }, deletion: null }); void this.loadCourse(courseId); }
  openSchedule(scheduleId: string): void { if (this.isLocked()) return; this.publish({ view: { kind: 'schedule', scheduleId }, deletion: null }); void this.loadSchedule(scheduleId); }
  createCourse(category: SavedPlaceLibraryQueryCategory = 'ALL'): void {
    if (!this.canStartMutation()) return;
    this.publish({ courseDraft: { courseId: null, expectedRevision: null, name: '', cardIds: [], initialName: '', initialCardIds: [], returnScheduleId: null },
      view: { kind: 'places' }, operation: idle(), search: '', category, library: [], libraryCursor: null, librarySearchError: null });
    void this.loadLibrary();
  }
  async editCourseFromSchedule(scheduleId: string): Promise<void> {
    if (!this.canStartMutation()) return;
    const navigation = this.navigationGeneration;
    const schedule = await this.loadSchedule(scheduleId);
    if (schedule !== null && navigation === this.navigationGeneration && !this.isLocked()) {
      if (this.state.day.detail?.kind === 'DAY_ITINERARY') {this.publish({view: {kind: 'schedule', scheduleId}}); this.day.editDetail();}
      else this.editCourse(schedule.course.courseId, scheduleId);
    }
  }
  editCourse(courseId: string, returnScheduleId: string | null = null): void {
    if (!this.canStartMutation()) return;
    const course = this.state.courseDetails[courseId] ?? (returnScheduleId === null ? undefined : this.state.scheduleDetails[returnScheduleId]?.course);
    if (course === undefined) return;
    this.publish({ courseDraft: { courseId, expectedRevision: course.revision, name: course.name, cardIds: course.stops.map((stop) => stop.cardId),
      initialName: course.name, initialCardIds: course.stops.map((stop) => stop.cardId), returnScheduleId },
      view: { kind: 'order' }, operation: idle(), previews: { ...this.state.previews, ...Object.fromEntries(course.stops.map((stop) => [stop.cardId, preview(stop)])) } });
    void this.loadCourse(courseId);
  }
  setCourseName(name: string): void { const draft = this.state.courseDraft; if (draft !== null) this.changedForm({ courseDraft: { ...draft, name } }); }
  togglePlace(cardId: string): void {
    const draft = this.state.courseDraft;
    if (draft === null || this.isLocked()) return;
    const selected = draft.cardIds.includes(cardId);
    if (!selected && (draft.cardIds.length >= 10 || !this.state.library.some((item) => item.cardId === cardId))) return;
    if (selected && this.state.previews[cardId]?.removed && !draft.initialCardIds.includes(cardId)) return;
    const ids = selected ? draft.cardIds.filter((id) => id !== cardId) : [...draft.cardIds, cardId];
    this.changedForm({ courseDraft: { ...draft, cardIds: ids } });
  }
  movePlace(cardId: string, to: number): void {
    const draft = this.state.courseDraft;
    if (draft === null || this.isLocked() || to < 0 || to >= draft.cardIds.length) return;
    const from = draft.cardIds.indexOf(cardId);
    if (from < 0) return;
    const ids = [...draft.cardIds]; ids.splice(from, 1); ids.splice(to, 0, cardId);
    this.changedForm({ courseDraft: { ...draft, cardIds: ids } });
  }
  openLibraryPicker(): void {
    if (this.isLocked() || this.state.courseDraft === null && this.state.day.draft === null) return;
    this.publish({ picker: { ...this.currentLibraryPicker(), open: true } });
    if (this.state.category !== 'CAFE' && this.state.category !== 'FOOD') { this.setCategory('CAFE'); return; }
    if (this.state.reads.library !== 'ready' && this.state.reads.library !== 'loading') void this.loadLibrary();
  }
  closeLibraryPicker(owner = this.state.ownerGeneration): void { if (this.owns(owner)) this.publish({ picker: { ...this.currentLibraryPicker(), open: false } }); }
  recordLibraryScrollOffset(owner: number, offset: number): void {
    if (owner === this.state.ownerGeneration && this.ready() && this.state.picker.open && this.state.placeDetail === null && Number.isFinite(offset)) {
      this.pendingLibraryScrollOffset = Math.max(0, offset);
    }
  }
  rememberLibraryPresentation(detent: number, scrollOffset = this.currentLibraryPicker().scrollOffset): void {
    if (!this.ready() || !this.state.picker.open) return;
    const picker = this.currentLibraryPicker(), nextDetent = detent === 1 ? 1 : 0;
    if (nextDetent === picker.detent && scrollOffset === picker.scrollOffset) return;
    this.publish({ picker: { ...picker, detent: nextDetent, scrollOffset: Math.max(0, scrollOffset) } });
  }
  openPlaceDetail(cardId: string): void {
    if (this.isLocked() || this.state.previews[cardId]?.removed ||
      !this.state.library.some(item => item.cardId === cardId) && !this.state.courseDraft?.cardIds.includes(cardId) && !this.state.day.draft?.items.some(item => item.cardId === cardId) && !this.state.day.detail?.schedule.course.stops.some(stop => stop.cardId === cardId && stop.availability === 'ACTIVE')) return;
    this.publish({ placeDetail: { cardId, principalEpoch: this.port.principalEpoch?.() ?? this.state.ownerGeneration } });
  }
  closePlaceDetail(detail = this.state.placeDetail, owner = this.state.ownerGeneration): void {
    if (this.owns(owner) && detail === this.state.placeDetail) this.publish({ placeDetail: null });
  }
  showPlaces(): void { if (this.isLocked() || this.state.courseDraft === null) return; this.publish({ view: { kind: 'places' } }); void this.loadLibrary(); }
  showOrder(): void { if (this.isLocked() || this.state.courseDraft === null || this.state.courseDraft.cardIds.length < 1) return; this.publish({ view: { kind: 'order' } }); }
  setSearch(search: string): void { if (this.ready()) this.publish({ search, librarySearchError: null, ...(search === this.state.search ? {} : { libraryCursor: null, picker: { ...this.state.picker, scrollOffset: 0 } }) }); }
  setCategory(category: SavedPlaceLibraryQueryCategory): void { if (!this.ready()) return; this.publish({ category, libraryCursor: null, picker: { ...this.state.picker, scrollOffset: 0 } }); void this.loadLibrary(); }
  async loadLibrary(append = false): Promise<void> {
    if (!this.ready()) return;
    const cursor = append ? this.state.libraryCursor : null;
    if (append && cursor === null) return;
    this.reads.get('library')?.abort();
    this.reads.delete('library');
    // Reuse the request contract to present a field error before a list request.
    try { normalizeSavedPlaceLibrarySearch(this.state.search); }
    catch {
      this.publish({ librarySearchError: '검색어는 2~64자로 입력해주세요.', readMessage: null,
        reads: { ...this.state.reads, library: 'error' } });
      return;
    }
    const controller = new AbortController(), owner = this.state.ownerGeneration;
    this.reads.set('library', controller);
    this.publish({ reads: { ...this.state.reads, library: 'loading' }, readMessage: null, librarySearchError: null });
    const query = { q: this.state.search, category: this.state.category, limit: 20, ...(cursor === null ? {} : { cursor }) };
    const current = () => this.ready() && this.owns(owner) && this.reads.get('library') === controller && !controller.signal.aborted;
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        let result = await this.port.library(query, controller.signal);
        if (!current()) return;
        if (result.kind === 'success' && !this.acceptPlaceProjection(result.value)) result = { kind: 'transport', outcomeUnknown: false };
        if (result.kind === 'success') {
          this.publish({ library: append ? mergeRows(this.state.library, result.value.items, (row) => row.cardId) : result.value.items,
            libraryCursor: query.q === this.state.search && query.category === this.state.category ? result.value.page.nextCursor : null, libraryTotal: result.value.library.activeTotal,
            previews: { ...this.state.previews, ...Object.fromEntries(result.value.items.map((item) => [item.cardId, libraryPreview(item)])) },
            reads: { ...this.state.reads, library: 'ready' } });
          return;
        }
        const retryable = result.kind === 'problem' && result.problem.status === 503 ||
          result.kind === 'transport' && (result.reason === 'network' || result.reason === 'timeout');
        if (attempt === 0 && retryable) {
          await wait(1_000, controller.signal); if (!current()) return; continue;
        }
        this.publish({ reads: { ...this.state.reads, library: 'error' }, readMessage: '저장 장소를 불러오지 못했어요. 선택은 보관돼요.' });
        return;
      }
    } catch {
      if (current()) this.publish({ reads: { ...this.state.reads, library: 'error' }, readMessage: '저장 장소를 불러오지 못했어요. 선택은 보관돼요.' });
    } finally { if (this.reads.get('library') === controller) this.reads.delete('library'); }
  }

  registerCourse(courseId: string): void {
    const course = this.state.courseDetails[courseId];
    if (!this.canStartMutation() || course === undefined || !course.canSchedule) return;
    const today = nativeCourseToday(this.port.now()), date = this.state.selectedDate < today ? today : this.state.selectedDate;
    this.publish({ scheduleDraft: { courseId, scheduleId: null, expectedRevision: course.revision, plannedForDate: date, startTime: null, initialDate: date, initialTime: null },
      view: { kind: 'date' }, operation: idle() });
    void this.loadCourse(courseId);
  }
  editSchedule(scheduleId: string): void {
    if (!this.canStartMutation()) return;
    if (this.day.enabled() && !this.state.day.legacy) {
      const detail = this.state.day.detail;
      if (!detail || detail.schedule.scheduleId !== scheduleId) {
        const navigation = this.navigationGeneration;
        void this.loadSchedule(scheduleId).then(value => {if (value && navigation === this.navigationGeneration) this.editSchedule(scheduleId);}); return;
      }
      if (detail.kind === 'DAY_ITINERARY') {this.publish({view: {kind: 'schedule', scheduleId}}); this.day.editDetail(); return;}
    }
    const schedule = this.state.scheduleDetails[scheduleId];
    if (schedule === undefined) return;
    this.publish({ scheduleDraft: { courseId: schedule.course.courseId, scheduleId, expectedRevision: schedule.revision,
      plannedForDate: schedule.plannedForDate, startTime: schedule.startTime, initialDate: schedule.plannedForDate, initialTime: schedule.startTime },
      view: { kind: 'date' }, operation: idle() });
    void this.loadSchedule(scheduleId);
  }
  setScheduleDate(plannedForDate: string): void { const draft = this.state.scheduleDraft; if (draft !== null) this.changedForm({ scheduleDraft: { ...draft, plannedForDate } }); }
  setScheduleTime(startTime: string | null): void { const draft = this.state.scheduleDraft; if (draft !== null) this.changedForm({ scheduleDraft: { ...draft, startTime: startTime === '' ? null : startTime } }); }

  async saveCourse(): Promise<void> {
    const draft = this.state.courseDraft;
    if (draft === null || this.isLocked()) return;
    try { parseSavedPlaceCourseWriteRequest({ name: draft.name, cardIds: draft.cardIds }); }
    catch { this.publish({ operation: { ...idle(), conflict: this.state.operation.conflict, phase: 'definite', message: '코스 이름(1~80자)과 서로 다른 장소 1~10곳을 확인해주세요.' } }); return; }
    const body = { name: draft.name, cardIds: [...draft.cardIds] };
    const course = draft.courseId === null ? undefined : this.state.courseDetails[draft.courseId];
    if (draft.courseId !== null && course === undefined) return;
    if (draft.courseId !== null && this.state.operation.conflict && this.state.reads.course !== 'ready') return;
    const expectedRevision = this.state.operation.conflict && course !== undefined ? course.revision : draft.expectedRevision;
    if (expectedRevision !== draft.expectedRevision) this.publish({ courseDraft: { ...draft, expectedRevision } });
    await this.submit(draft.courseId === null ? { action: 'CREATE_COURSE', body } :
      { action: 'UPDATE_COURSE', courseId: draft.courseId, expectedRevision: expectedRevision!, body });
  }
  async saveSchedule(): Promise<void> {
    const draft = this.state.scheduleDraft;
    if (draft === null || this.isLocked()) return;
    const course = this.state.courseDetails[draft.courseId];
    const schedule = draft.scheduleId === null ? undefined : this.state.scheduleDetails[draft.scheduleId];
    if (course === undefined || draft.scheduleId !== null && schedule === undefined) return;
    try {
      parseSavedPlaceScheduleUpdateRequest({ plannedForDate: draft.plannedForDate, startTime: draft.startTime });
      if (draft.plannedForDate < nativeCourseToday(this.port.now())) throw new Error('Past target date');
      if (draft.scheduleId === null && !course.canSchedule) throw new Error('Removed stops');
    } catch { this.publish({ operation: { ...idle(), conflict: this.state.operation.conflict, phase: 'definite', message: '오늘 이후 날짜와 선택 시간을 확인해주세요. 삭제된 장소가 있는 코스는 새로 등록할 수 없어요.' } }); return; }
    const channel = draft.scheduleId === null ? 'course' : 'schedule';
    if (this.state.operation.conflict && this.state.reads[channel] !== 'ready') return;
    const expectedRevision = this.state.operation.conflict ? (schedule?.revision ?? course.revision) : draft.expectedRevision;
    if (expectedRevision !== draft.expectedRevision) this.publish({ scheduleDraft: { ...draft, expectedRevision } });
    const body = { plannedForDate: draft.plannedForDate, startTime: draft.startTime };
    await this.submit(draft.scheduleId === null ? { action: 'CREATE_SCHEDULE', body: { ...body, courseId: course.courseId, expectedCourseRevision: expectedRevision } } :
      { action: 'UPDATE_SCHEDULE', scheduleId: draft.scheduleId, courseId: course.courseId, expectedRevision, body });
  }
  async askDeleteCourse(courseId: string): Promise<void> {
    if (!this.canStartMutation()) return;
    const generation = ++this.deletionGeneration, view = this.state.view;
    const course = await this.loadCourse(courseId);
    if (course !== null && generation === this.deletionGeneration && this.state.view === view && this.canStartMutation()) this.publish({ deletion: { kind: 'course', courseId, revision: course.revision, count: course.linkedScheduleCount } });
  }
  async askDeleteSchedule(scheduleId: string): Promise<void> {
    if (!this.canStartMutation()) return;
    const generation = ++this.deletionGeneration, view = this.state.view;
    const schedule = await this.loadSchedule(scheduleId);
    if (schedule !== null && generation === this.deletionGeneration && this.state.view === view && this.canStartMutation()) this.publish({ deletion: { kind: 'schedule', scheduleId, courseId: schedule.course.courseId, revision: schedule.revision } });
  }
  cancelDeletion(): void { this.deletionGeneration++; this.publish({ deletion: null }); }
  async confirmDeletion(): Promise<void> {
    if (!this.canStartMutation()) return;
    const deletion = this.state.deletion;
    if (deletion === null) return;
    this.publish({ deletion: null });
    await this.submit(deletion.kind === 'course' ?
      { action: 'DELETE_COURSE', courseId: deletion.courseId, expectedRevision: deletion.revision, expectedLinkedScheduleCount: deletion.count } :
      { action: 'DELETE_SCHEDULE', scheduleId: deletion.scheduleId, courseId: deletion.courseId, expectedRevision: deletion.revision });
  }
  private async submit(input: NativeCourseMutationInput): Promise<void> {
    if (this.isLocked()) return;
    const flight = { controller: new AbortController(), dispatched: false }, owner = this.state.ownerGeneration;
    this.write = flight;
    this.publish({ operation: { ...idle(), phase: 'preparing' } });
    try {
      const key = await this.port.key();
      if (!this.ready() || !this.owns(owner) || this.write !== flight) return;
      const snapshot = prepareNativeCourseMutation(input, key, this.placeContract);
      this.publish({ operation: { phase: 'pending', snapshot, message: null, receipt: null, conflict: false } });
      await this.dispatch(snapshot, flight, owner);
    } catch {
      if (this.ready() && this.owns(owner) && this.write === flight) this.publish({ operation: { ...idle(), phase: 'definite', message: '입력을 확인하고 다시 저장해주세요. 작성한 내용은 보관돼요.' } });
    } finally { if (this.write === flight) this.write = null; }
  }
  async retryMutation(): Promise<void> {
    const snapshot = this.state.operation.snapshot;
    if (!this.ready() || this.state.operation.phase !== 'unknown' || snapshot === null || this.write !== null) return;
    const flight = { controller: new AbortController(), dispatched: true }, owner = this.state.ownerGeneration;
    this.write = flight;
    this.publish({ operation: { ...this.state.operation, phase: 'pending', message: null } });
    try { await this.dispatch(snapshot, flight, owner); }
    finally { if (this.write === flight) this.write = null; }
  }
  private async dispatch(snapshot: NativeCourseMutationSnapshot, flight: { controller: AbortController; dispatched: boolean }, owner: number): Promise<void> {
    const priorUnknown = flight.dispatched;
    let dispatched = false, result: NativeCourseMutationResult;
    try { result = await this.port.mutate(snapshot, flight.controller.signal, () => {
      if (this.write === flight && this.owns(owner) && !flight.controller.signal.aborted) { dispatched = true; flight.dispatched = true; }
    }); }
    catch { result = { kind: 'transport', reason: 'network', outcomeUnknown: true }; }
    if (!this.ready() || !this.owns(owner) || this.write !== flight || flight.controller.signal.aborted) return;
    this.write = null;
    if (result.kind === 'success') { this.saved(result.value); return; }
    if (result.kind === 'problem' && result.problem.status === 404 && snapshot.action.startsWith('DELETE_')) {
      this.cancelFlights();
      const course = snapshot.action === 'DELETE_COURSE', courseId = snapshot.courseId!, targetId = snapshot.targetId!;
      const courseDetails = { ...this.state.courseDetails }, scheduleDetails = { ...this.state.scheduleDetails };
      delete courseDetails[courseId];
      for (const [id, value] of Object.entries(scheduleDetails)) if (value.course.courseId === courseId) delete scheduleDetails[id];
      this.publish({ view: { kind: 'home' }, reads: {}, courseDetails, scheduleDetails, calendar: null,
        courses: this.state.courses.filter(row => row.courseId !== courseId),
        schedules: this.state.schedules.filter(row => course ? row.course.courseId !== courseId : row.scheduleId !== targetId) });
    }
    const reconcile = result.kind === 'problem' && (result.problem.status === 409 || result.problem.status === 404 && !snapshot.action.startsWith('DELETE_') && snapshot.action !== 'CREATE_COURSE');
    const unknown = priorUnknown && (!dispatched || result.kind === 'auth') || result.kind === 'transport' && result.outcomeUnknown || result.kind === 'problem' && result.problem.status >= 500;
    this.publish({ operation: { phase: unknown ? 'unknown' : 'definite', snapshot: unknown ? snapshot : null, receipt: null, conflict: reconcile,
      message: unknown ? '처리 결과를 확인하지 못했어요. 같은 요청으로 다시 시도해주세요.' :
      result.kind === 'auth' ? '로그인 상태를 확인해주세요. 작성한 내용은 보관돼요.' :
      result.kind === 'problem' && result.problem.status === 409 ? '서버의 최신 정보가 바뀌었어요. 작성 내용은 보관돼요. 최신 정보를 확인하고 다시 저장해주세요.' :
      result.kind === 'problem' && result.problem.status === 404 ? '코스·일정 또는 장소를 찾지 못했어요. 작성 내용은 보관돼요. 최신 정보를 확인해주세요.' :
      '저장하지 못했어요. 입력을 확인하고 다시 시도해주세요.' } });
    if (result.kind === 'problem' && result.problem.status === 404 && snapshot.action.startsWith('DELETE_')) void this.refreshHome();
    if (reconcile && result.kind === 'problem') {
      if (result.problem.status === 404) { this.cancelFlights(); this.publish({ reads: {} }); }
      if (snapshot.action.endsWith('COURSE') && snapshot.targetId !== null) await this.loadCourse(snapshot.targetId);
      else if (snapshot.action === 'CREATE_SCHEDULE' && snapshot.courseId !== null) await this.loadCourse(snapshot.courseId);
      else if (snapshot.targetId !== null) await this.loadSchedule(snapshot.targetId);
    }
  }
  private saved(receipt: ClientCourseReceipt): void {
    if (receipt.action === 'CREATE_SCHEDULE') this.notifyPetScheduleCreated('COURSE_FROM_PLACES');
    this.cancelFlights();
    const oldDraft = this.state.courseDraft, scheduleDraft = this.state.scheduleDraft, parked = this.state.view.kind === 'home';
    const messages = { CREATE_COURSE: '코스를 저장했어요.', UPDATE_COURSE: '코스 변경을 저장했어요.',
      CREATE_SCHEDULE: '일정에 담았어요.', UPDATE_SCHEDULE: '일정 변경을 저장했어요.',
      DELETE_COURSE: '코스와 연결된 일정을 삭제했어요.', DELETE_SCHEDULE: '일정을 삭제했어요.' } as const;
    const patch: { -readonly [P in keyof NativeCourseState]?: NativeCourseState[P] } = { operation: { phase: 'saved', snapshot: null, receipt, message: messages[receipt.action], conflict: false }, deletion: null };
    switch (receipt.action) {
      case 'CREATE_COURSE': {
        const today = nativeCourseToday(this.port.now()), date = this.state.selectedDate < today ? today : this.state.selectedDate;
        patch.courseDraft = null;
        patch.scheduleDraft = { courseId: receipt.result.courseId, scheduleId: null, expectedRevision: receipt.result.revision, plannedForDate: date, startTime: null, initialDate: date, initialTime: null };
        patch.view = { kind: 'date' };
        break;
      }
      case 'UPDATE_COURSE': {
        const courseId = receipt.result.courseId, details = { ...this.state.courseDetails }; delete details[courseId];
        patch.courseDetails = details;
        patch.courses = this.state.courses.filter(row => row.courseId !== courseId);
        patch.scheduleDetails = Object.fromEntries(Object.entries(this.state.scheduleDetails).filter(([, row]) => row.course.courseId !== courseId));
        patch.schedules = this.state.schedules.filter(row => row.course.courseId !== courseId);
        patch.courseDraft = null;
        patch.view = oldDraft?.returnScheduleId ? { kind: 'schedule', scheduleId: oldDraft.returnScheduleId } : { kind: 'course', courseId };
        break;
      }
      case 'CREATE_SCHEDULE':
      case 'UPDATE_SCHEDULE':
        if (receipt.action === 'CREATE_SCHEDULE') {
          const courseId = receipt.result.courseId, details = { ...this.state.courseDetails }; delete details[courseId];
          patch.courseDetails = details; patch.courses = this.state.courses.filter(row => row.courseId !== courseId);
          patch.scheduleDetails = Object.fromEntries(Object.entries(this.state.scheduleDetails).filter(([, row]) => row.course.courseId !== courseId));
          patch.schedules = []; patch.scheduleCursor = null; patch.calendar = null;
        }
        if (receipt.action === 'UPDATE_SCHEDULE') {
          const details = { ...this.state.scheduleDetails }; delete details[receipt.result.scheduleId];
          patch.scheduleDetails = details;
          patch.schedules = this.state.schedules.filter(row => row.scheduleId !== receipt.result.scheduleId);
          patch.calendar = null;
        }
        patch.scheduleDraft = null;
        patch.view = { kind: 'schedule', scheduleId: receipt.result.scheduleId };
        break;
      case 'DELETE_COURSE': {
        const details = { ...this.state.courseDetails }; delete details[receipt.result.courseId];
        patch.courseDetails = details;
        patch.courses = this.state.courses.filter((row) => row.courseId !== receipt.result.courseId);
        patch.schedules = this.state.schedules.filter((row) => row.course.courseId !== receipt.result.courseId);
        patch.scheduleDetails = Object.fromEntries(Object.entries(this.state.scheduleDetails).filter(([, row]) => row.course.courseId !== receipt.result.courseId));
        patch.calendar = null; patch.view = { kind: 'home' }; patch.courseDraft = null; patch.scheduleDraft = null;
        break;
      }
      case 'DELETE_SCHEDULE': {
        const courseId = receipt.result.courseId, details = { ...this.state.courseDetails }; delete details[courseId];
        patch.courseDetails = details;
        patch.courses = this.state.courses.filter((row) => row.courseId !== courseId);
        patch.scheduleDetails = Object.fromEntries(Object.entries(this.state.scheduleDetails).filter(([, row]) => row.course.courseId !== courseId));
        patch.schedules = this.state.schedules.filter((row) => row.scheduleId !== receipt.result.scheduleId);
        patch.calendar = null; patch.reads = { ...this.state.reads, courses: 'loading' };
        patch.view = { kind: 'home' };
        if (scheduleDraft?.scheduleId === receipt.result.scheduleId) patch.scheduleDraft = null;
        break;
      }
    }
    if (parked) delete patch.view;
    this.publish(patch);
    void this.refresh();
  }

  hasUnsavedChanges(): boolean {
    if (this.state.day.draft?.dirty) return true;
    const course = this.state.courseDraft, schedule = this.state.scheduleDraft;
    return this.state.view.kind === 'preference' ? this.state.preference.draft !== (this.state.preference.saved ?? '') : course !== null && (course.name !== course.initialName || course.cardIds.join(',') !== course.initialCardIds.join(',')) ||
      schedule !== null && (schedule.plannedForDate !== schedule.initialDate || schedule.startTime !== schedule.initialTime);
  }
  backKind(): 'root' | 'inside' | 'discard' | 'pending' {
    if (this.day.locked()) return 'pending';
    if (this.preferenceBackBlocked()) return 'pending';
    if (locked(this.state.operation)) return 'pending';
    if (this.state.view.kind === 'recommendation-result') return 'inside';
    if (this.state.view.kind === 'order') return 'inside';
    if (this.hasUnsavedChanges()) return 'discard';
    return this.state.view.kind === 'home' ? 'root' : 'inside';
  }
  back(): void {
    if (this.preferenceBackBlocked()) return;
    if (this.state.view.kind === 'recommendation-result') { this.day.conditions(); this.recommendationConditions(); return; }
    if (locked(this.state.operation)) { this.returnFromOperation(); return; }
    if (this.state.view.kind === 'order') { this.showPlaces(); return; }
    if (this.hasUnsavedChanges()) return;
    this.discardAndReturn();
  }
  discardAndReturn(): void {
    this.petSeed = null;
    if (this.day.locked()) return;
    if (this.state.view.kind === 'schedule' && this.state.day.draft) {this.day.cancelEdit(); return;}
    this.preferenceReturnPresentation = null;
    if (locked(this.state.operation) || this.preferenceBackBlocked()) return;
    if (this.state.view.kind === 'preference') {
      const previous = this.state.preference;
      this.cancelPreference();
      this.publish({ view: { kind: previous.editing && previous.saved ? previous.returnView : 'home' },
        preference: previous.editing ? { ...previous, draft: previous.saved ?? '', keywordIds: decodeKeywordPreference(previous.saved ?? ''), phase: 'idle', editing: false, message: null } : emptyCoursePreference() });
      return;
    }
    this.day.reset();
    const course = this.state.courseDraft, schedule = this.state.scheduleDraft;
    const view: CourseView = course?.returnScheduleId ? { kind: 'schedule', scheduleId: course.returnScheduleId } :
      course?.courseId ? { kind: 'course', courseId: course.courseId } :
      schedule?.scheduleId ? { kind: 'schedule', scheduleId: schedule.scheduleId } :
      schedule?.courseId ? { kind: 'course', courseId: schedule.courseId } : { kind: 'home' };
    this.publish({ view, courseDraft: null, scheduleDraft: null, deletion: null, operation: idle() });
    void this.refresh();
  }
  returnFromOperation(): void { this.day.setContext(false); this.day.setContext(this.active && this.visible); this.publish({ view: { kind: 'home' }, deletion: null }); void this.refreshHome(); }
  resumeDraft(): void {
    if (!this.ready()) return;
    if (this.state.day.draft || this.day.locked() ||
      this.state.day.input.query && this.state.courseDraft === null && this.state.scheduleDraft === null) {
      this.publish({view: this.state.day.draft?.scheduleId ? {kind: 'schedule', scheduleId: this.state.day.draft.scheduleId} : {kind: this.state.day.screen === 'input' ? 'recommendation' : 'recommendation-result'}}); return;
    }
    this.publish({ view: this.state.courseDraft !== null ? { kind: 'order' } : this.state.scheduleDraft !== null ? { kind: 'date' } : { kind: 'home' } });
  }
}

export type NativeCoursePetSeed =
  | Readonly<{ kind: 'COURSE_FROM_PLACES'; key: string; places: readonly Readonly<{ cardId: string; displayName: string; address: string | null }>[] }>
  | Readonly<{ kind: 'DAY_QUERY'; key: string; query: string; plannedForDate: string | null }>
  /** `pet-ai-recommend-handoff` R5: a new-place recommendation prefill; `region` is the question's SPAN text. */
  | Readonly<{ kind: 'PLACE_QUERY'; key: string; query: string; region: string | null; plannedForDate: string | null }>;
