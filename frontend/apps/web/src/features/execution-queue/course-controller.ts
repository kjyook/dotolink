import {
  compareSavedPlaceScheduleOrder,
  parseSavedPlaceCourseWriteRequest,
  parseSavedPlaceScheduleUpdateRequest,
  savedPlaceCourseWeekDates,
  type SavedPlaceCourseMutationReceipt,
  type SavedPlaceScheduleCalendar,
} from '@pinpop/shared/saved-place-course';
import type {
  SavedPlaceLibraryItem,
  SavedPlaceLibraryQueryCategory,
  SavedPlaceLibraryQueryInput,
} from '@pinpop/shared/saved-place-library-ux';
import {
  prepareWebCourseMutation,
  type WebCourseMutationInput,
  type WebCourseMutationSnapshot,
  type WebCourseMutationResult,
  type WebCourseReadKind,
  type WebCourseDetail,
  type WebCourseListRow,
  type WebCourseStop,
  type WebScheduleDetail,
  type WebCourseReadRequest,
  type WebCourseReadValues,
  type WebCourseRequestResult,
  type CourseLibraryRequestResult,
} from '../auth';

export type CourseView =
  | Readonly<{ kind: 'home' }>
  | Readonly<{ kind: 'places' | 'order' }>
  | Readonly<{ kind: 'course'; courseId: string }>
  | Readonly<{ kind: 'schedule'; scheduleId: string }>
  | Readonly<{ kind: 'date' }>;
export type CoursePlacePreview = Readonly<{
  displayName: string;
  address: string | null;
  thumbnail: string | null;
  removed: boolean;
}>;
export type CourseDraft = Readonly<{
  courseId: string | null;
  expectedRevision: number | null;
  name: string;
  cardIds: readonly string[];
  initialName: string;
  initialCardIds: readonly string[];
  returnScheduleId: string | null;
}>;
export type ScheduleDraft = Readonly<{
  courseId: string;
  scheduleId: string | null;
  expectedRevision: number;
  plannedForDate: string;
  startTime: string | null;
  initialDate: string;
  initialTime: string | null;
}>;
type ReadChannel = WebCourseReadKind | 'library';
export type CourseDeletion = Readonly<
  | { kind: 'course'; courseId: string; revision: number; count: number }
  | { kind: 'schedule'; scheduleId: string; courseId: string; revision: number }
>;
export type CourseOperation = Readonly<{
  phase: 'idle' | 'preparing' | 'pending' | 'unknown' | 'definite' | 'saved';
  snapshot: WebCourseMutationSnapshot | null;
  message: string | null;
  receipt: SavedPlaceCourseMutationReceipt | null;
  conflict: boolean;
}>;
export type WebCourseState = Readonly<{
  ownerGeneration: number;
  view: CourseView;
  tab: 'calendar' | 'courses';
  selectedDate: string;
  courses: readonly WebCourseListRow[];
  courseCursor: string | null;
  schedules: readonly WebScheduleDetail[];
  scheduleCursor: string | null;
  courseDetails: Readonly<Record<string, WebCourseDetail>>;
  scheduleDetails: Readonly<Record<string, WebScheduleDetail>>;
  calendar: SavedPlaceScheduleCalendar | null;
  library: readonly SavedPlaceLibraryItem[];
  libraryCursor: string | null;
  libraryTotal: number | null;
  search: string;
  category: SavedPlaceLibraryQueryCategory;
  courseDraft: CourseDraft | null;
  scheduleDraft: ScheduleDraft | null;
  previews: Readonly<Record<string, CoursePlacePreview>>;
  reads: Readonly<Partial<Record<ReadChannel, 'loading' | 'ready' | 'error'>>>;
  readMessage: string | null;
  operation: CourseOperation;
  deletion: CourseDeletion | null;
}>;
export interface WebCoursePort {
  readonly ownerGeneration: () => number;
  readonly isAvailable?: () => boolean;
  readonly now: () => number;
  readonly read: <K extends WebCourseReadKind>(
    request: WebCourseReadRequest<K>,
    signal: AbortSignal,
  ) => Promise<WebCourseRequestResult<WebCourseReadValues[K]>>;
  readonly mutate: (
    snapshot: WebCourseMutationSnapshot,
    signal: AbortSignal,
    onDispatched: () => void,
  ) => Promise<WebCourseMutationResult>;
  readonly key: () => Promise<string>;
  readonly library: (
    query: SavedPlaceLibraryQueryInput,
    signal: AbortSignal,
  ) => Promise<CourseLibraryRequestResult>;
}

export function webCourseToday(now: number): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Seoul',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(now);
  return ['year', 'month', 'day']
    .map((name) => parts.find((part) => part.type === name)!.value)
    .join('-');
}
export function webCourseShiftDate(date: string, amount: number): string {
  const value = new Date(date + 'T00:00:00Z');
  value.setUTCDate(value.getUTCDate() + amount);
  const result = value.toISOString().slice(0, 10);
  parseSavedPlaceScheduleUpdateRequest({ plannedForDate: result });
  return result;
}
export function webCourseWeekStart(date: string): string {
  const day = new Date(date + 'T00:00:00Z').getUTCDay();
  const monday = webCourseShiftDate(date, -(day + 6) % 7);
  return savedPlaceCourseWeekDates(monday)[0]!;
}
const idle = (): CourseOperation => ({
  phase: 'idle',
  snapshot: null,
  message: null,
  receipt: null,
  conflict: false,
});
export function emptyWebCourseState(owner: number, now: number): WebCourseState {
  return {
    ownerGeneration: owner,
    view: { kind: 'home' },
    tab: 'calendar',
    selectedDate: webCourseToday(now),
    courses: [],
    courseCursor: null,
    schedules: [],
    scheduleCursor: null,
    courseDetails: {},
    scheduleDetails: {},
    calendar: null,
    library: [],
    libraryCursor: null,
    libraryTotal: null,
    search: '',
    category: 'ALL',
    courseDraft: null,
    scheduleDraft: null,
    previews: {},
    reads: {},
    readMessage: null,
    operation: idle(),
    deletion: null,
  };
}
const preview = (stop: WebCourseStop): CoursePlacePreview =>
  stop.availability === 'REMOVED'
    ? { displayName: '삭제된 장소', address: null, thumbnail: null, removed: true }
    : {
        displayName: 'name' in stop.place ? stop.place.name : stop.place.displayName,
        address:
          'roadAddress' in stop.place
            ? (stop.place.roadAddress ?? stop.place.lotAddress)
            : stop.place.address.displayLabel,
        thumbnail: stop.place.thumbnail?.url ?? null,
        removed: false,
      };
const libraryPreview = (item: SavedPlaceLibraryItem): CoursePlacePreview => ({
  displayName: item.displayName,
  address: item.address.displayLabel,
  thumbnail: item.thumbnail?.url ?? null,
  removed: false,
});
const locked = (operation: CourseOperation): boolean =>
  ['preparing', 'pending', 'unknown'].includes(operation.phase);
const mergeRows = <T>(
  previous: readonly T[],
  incoming: readonly T[],
  id: (row: T) => string,
): T[] => {
  const rows = new Map(previous.map((row) => [id(row), row]));
  incoming.forEach((row) => rows.set(id(row), row));
  return [...rows.values()];
};
const wait = (ms: number, signal: AbortSignal): Promise<void> =>
  new Promise((resolve, reject) => {
    const abort = () => {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
      reject(new Error('Cancelled'));
    };
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', abort);
      resolve();
    }, ms);
    signal.addEventListener('abort', abort, { once: true });
    if (signal.aborted) abort();
  });

/** Owner-scoped process memory. Server projections never replace form fields. */
// The legacy course and schedule endpoints have distinct schema names and no data epoch.
function courseReadProjection(value: { schemaVersion: string; dataEpoch?: string }): string {
  return value.dataEpoch === undefined ? 'legacy' : value.schemaVersion + ':' + value.dataEpoch;
}

export class WebCourseController {
  private state: WebCourseState;
  private active = false;
  private visible = false;
  private selected = false;
  private readonly listeners = new Set<() => void>();
  private readonly reads = new Map<ReadChannel, AbortController>();
  private write: { controller: AbortController; dispatched: boolean } | null = null;
  private deletionGeneration = 0;
  private contextGeneration = 0;
  private navigationGeneration = 0;
  private projectionGeneration = 0;
  private coursePageProjection = 'legacy';
  private schedulePageProjection = 'legacy';
  private readonly courseProjectionGenerations = new Map<string, number>();
  private readonly courseRowGenerations = new Map<string, number>();
  constructor(private readonly port: WebCoursePort) {
    this.state = emptyWebCourseState(port.ownerGeneration(), port.now());
  }
  getSnapshot = (): WebCourseState => this.state;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  private publish(patch: Partial<WebCourseState>): void {
    if (
      (patch.view !== undefined && patch.view !== this.state.view) ||
      (patch.selectedDate !== undefined && patch.selectedDate !== this.state.selectedDate) ||
      (patch.tab !== undefined && patch.tab !== this.state.tab)
    )
      this.navigationGeneration++;
    this.state = { ...this.state, ...patch };
    this.listeners.forEach((listener) => listener());
  }
  private owns(owner = this.state.ownerGeneration): boolean {
    return owner === this.state.ownerGeneration && owner === this.port.ownerGeneration();
  }
  private ready(): boolean {
    return this.owns() && this.active && this.visible && (this.port.isAvailable?.() ?? true);
  }
  isLocked = (): boolean => !this.ready() || locked(this.state.operation);
  private cancelReads(): void {
    this.contextGeneration++;
    const reads = { ...this.state.reads };
    this.reads.forEach((controller, channel) => {
      controller.abort();
      delete reads[channel];
    });
    this.reads.clear();
    this.publish({ reads });
  }
  private cancelFlights(): void {
    this.cancelReads();
    const write = this.write;
    this.write = null;
    if (write !== null) {
      write.controller.abort();
      this.publish({
        operation:
          write.dispatched && this.state.operation.snapshot !== null
            ? {
                ...this.state.operation,
                phase: 'unknown',
                message: '처리 결과를 확인하지 못했어요. 같은 요청으로 다시 시도해주세요.',
              }
            : idle(),
      });
    }
  }
  setContext(owner: number, active: boolean, visible: boolean, selected = visible): void {
    const previousActive = this.active,
      previousVisible = this.visible,
      previousSelected = this.selected;
    if (owner !== this.state.ownerGeneration) {
      this.cancelFlights();
      this.projectionGeneration = 0;
      this.coursePageProjection = 'legacy';
      this.schedulePageProjection = 'legacy';
      this.courseProjectionGenerations.clear();
      this.courseRowGenerations.clear();
      this.state = emptyWebCourseState(owner, this.port.now());
      this.listeners.forEach((listener) => listener());
    }
    this.active = active;
    this.visible = visible;
    this.selected = selected;
    if (!active || !visible) {
      this.cancelFlights();
      return;
    }
    if (
      !previousSelected &&
      selected &&
      this.state.courseDraft === null &&
      this.state.scheduleDraft === null &&
      !locked(this.state.operation)
    ) {
      const today = webCourseToday(this.port.now());
      this.publish({
        view: { kind: 'home' },
        tab: 'calendar',
        selectedDate: today,
        ...(today === this.state.selectedDate ? {} : { schedules: [], scheduleCursor: null }),
      });
    }
    if (!previousActive || !previousVisible) void this.refresh();
  }
  dispose(): void {
    this.active = false;
    this.visible = false;
    this.listeners.clear();
    this.cancelFlights();
    this.courseProjectionGenerations.clear();
    this.courseRowGenerations.clear();
    this.state = emptyWebCourseState(this.port.ownerGeneration(), this.port.now());
  }
  private changedForm(patch: Partial<WebCourseState>): void {
    if (this.isLocked()) return;
    this.publish({
      ...patch,
      operation:
        this.state.operation.phase === 'definite'
          ? { ...idle(), conflict: this.state.operation.conflict }
          : this.state.operation,
    });
  }
  setTab(tab: 'calendar' | 'courses'): void {
    if (!this.ready()) return;
    this.publish({ tab });
    void this.refreshHome();
  }
  selectDate(date: string): void {
    if (!this.ready()) return;
    try {
      parseSavedPlaceScheduleUpdateRequest({ plannedForDate: date });
      webCourseWeekStart(date);
    } catch {
      return;
    }
    this.publish({
      selectedDate: date,
      ...(date === this.state.selectedDate ? {} : { schedules: [], scheduleCursor: null }),
    });
    void this.refreshHome();
  }
  shiftWeek(amount: -7 | 7): void {
    try {
      this.selectDate(webCourseShiftDate(this.state.selectedDate, amount));
    } catch {
      /* Closed date range. */
    }
  }
  today(): void {
    this.selectDate(webCourseToday(this.port.now()));
  }

  private async read<K extends WebCourseReadKind>(
    request: WebCourseReadRequest<K>,
    onNotFound?: () => void,
  ): Promise<WebCourseReadValues[K] | null> {
    if (!this.ready()) return null;
    const channel = request.kind;
    this.reads.get(channel)?.abort();
    const controller = new AbortController(),
      owner = this.state.ownerGeneration;
    this.reads.set(channel, controller);
    this.publish({ reads: { ...this.state.reads, [channel]: 'loading' }, readMessage: null });
    const current = () =>
      this.ready() &&
      this.owns(owner) &&
      this.reads.get(channel) === controller &&
      !controller.signal.aborted;
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        let result: WebCourseRequestResult<WebCourseReadValues[K]>;
        try {
          result = await this.port.read(request, controller.signal);
        } catch {
          result = { kind: 'transport', reason: 'network', outcomeUnknown: false };
        }
        if (!current()) return null;
        if (result.kind === 'success') {
          this.publish({ reads: { ...this.state.reads, [channel]: 'ready' } });
          return result.value;
        }
        const transient =
          (result.kind === 'transport' &&
            (result.reason === 'network' || result.reason === 'timeout')) ||
          (result.kind === 'problem' && result.problem.status === 503);
        if (transient && attempt === 0) {
          await wait(1_000, controller.signal);
          if (!current()) return null;
          continue;
        }
        if (result.kind === 'problem' && result.problem.status === 404) onNotFound?.();
        this.publish({
          reads: { ...this.state.reads, [channel]: 'error' },
          readMessage:
            result.kind === 'auth'
              ? '로그인 상태를 확인해주세요.'
              : result.kind === 'problem' && result.problem.status === 404
                ? '찾을 수 없는 코스 또는 일정이에요.'
                : result.kind === 'problem' && result.problem.status === 503
                  ? '지금은 일정을 이용할 수 없어요. 잠시 후 다시 확인해주세요.'
                  : '최신 정보를 불러오지 못했어요. 작성한 내용은 보관돼요.',
        });
        return null;
      }
      return null;
    } catch {
      return null;
    } finally {
      if (this.reads.get(channel) === controller) this.reads.delete(channel);
    }
  }

  private courseRows(
    rows: readonly WebCourseListRow[],
    requestGeneration?: number,
    details = this.state.courseDetails,
  ): WebCourseListRow[] {
    return rows
      .map((row) => {
        const course = details[row.courseId],
          courseGeneration = this.courseProjectionGenerations.get(row.courseId) ?? 0;
        const rowGeneration = requestGeneration ?? this.courseRowGenerations.get(row.courseId) ?? 0;
        if (
          course === undefined ||
          courseReadProjection(course) !== this.coursePageProjection ||
          course.revision < row.revision ||
          (course.revision === row.revision && courseGeneration < rowGeneration)
        ) {
          this.courseRowGenerations.set(row.courseId, rowGeneration);
          return row;
        }
        this.courseRowGenerations.set(row.courseId, courseGeneration);
        const photo = course.stops.find(
          (stop) => stop.availability === 'ACTIVE' && stop.place.thumbnail !== null,
        );
        const representative =
          photo?.availability === 'ACTIVE'
            ? photo.place
            : course.stops.flatMap((stop) =>
                stop.availability === 'ACTIVE' &&
                'primarySource' in stop.place &&
                stop.place.primarySource !== null
                  ? [stop.place]
                  : [],
              )[0];
        return {
          ...row,
          name: course.name,
          revision: course.revision,
          stopCount: course.stops.length,
          hasRemovedStops: course.stops.some((stop) => stop.availability === 'REMOVED'),
          linkedScheduleCount: course.linkedScheduleCount,
          representativeThumbnail: photo?.availability === 'ACTIVE' ? photo.place.thumbnail : null,
          ...('representativeSource' in row
            ? {
                representativeSource:
                  representative && 'primarySource' in representative
                    ? representative.primarySource
                    : null,
              }
            : {}),
          updatedAt: course.updatedAt,
        };
      })
      .sort((a, b) =>
        a.updatedAt > b.updatedAt
          ? -1
          : a.updatedAt < b.updatedAt
            ? 1
            : a.courseId > b.courseId
              ? -1
              : 1,
      );
  }
  private scheduleProjection(
    incoming: readonly WebScheduleDetail[],
    requestGeneration: number,
    incomingCourse?: WebCourseDetail,
  ): Pick<WebCourseState, 'courseDetails' | 'scheduleDetails' | 'schedules' | 'courses'> {
    const courseDetails = { ...this.state.courseDetails };
    const scheduleDetails = { ...this.state.scheduleDetails };
    for (const value of incoming) {
      const previous = scheduleDetails[value.scheduleId];
      scheduleDetails[value.scheduleId] =
        previous !== undefined &&
        courseReadProjection(previous) === courseReadProjection(value) &&
        previous.revision > value.revision
          ? previous
          : value;
    }
    const parents = [
      ...incoming.map((row) => row.course),
      ...(incomingCourse === undefined ? [] : [incomingCourse]),
    ];
    for (const course of parents) {
      const previous = courseDetails[course.courseId];
      const previousGeneration = this.courseProjectionGenerations.get(course.courseId) ?? 0;
      // Card projections and linked counts can change without a course revision.
      if (
        previous === undefined ||
        (courseReadProjection(previous) !== courseReadProjection(course)
          ? requestGeneration >= previousGeneration
          : course.revision > previous.revision ||
            (course.revision === previous.revision && requestGeneration >= previousGeneration))
      ) {
        courseDetails[course.courseId] = course;
        this.courseProjectionGenerations.set(
          course.courseId,
          Math.max(requestGeneration, previousGeneration),
        );
      }
    }
    for (const [id, row] of Object.entries(scheduleDetails)) {
      const course = courseDetails[row.course.courseId];
      if (
        course &&
        courseReadProjection(course) === courseReadProjection(row.course) &&
        course !== row.course
      )
        scheduleDetails[id] = { ...row, course };
    }
    return {
      courseDetails,
      scheduleDetails,
      courses: this.courseRows(this.state.courses, undefined, courseDetails),
      schedules: this.state.schedules
        .map((row) => {
          const projected = scheduleDetails[row.scheduleId];
          return projected && courseReadProjection(projected) === this.schedulePageProjection
            ? projected
            : row;
        })
        .filter((row) => row.plannedForDate === this.state.selectedDate)
        .sort(compareSavedPlaceScheduleOrder),
    };
  }
  async refreshHome(): Promise<void> {
    if (!this.ready()) return;
    const date = this.state.selectedDate,
      owner = this.state.ownerGeneration,
      generation = this.contextGeneration;
    const weekStart = webCourseWeekStart(date),
      projectionGeneration = ++this.projectionGeneration;
    await Promise.all([
      this.read({ kind: 'courses', limit: 20 }).then((value) => {
        if (
          value !== null &&
          this.ready() &&
          this.owns(owner) &&
          generation === this.contextGeneration
        ) {
          this.coursePageProjection = courseReadProjection(value);
          this.publish({
            courses: this.courseRows(value.items, projectionGeneration),
            courseCursor: value.page.nextCursor,
          });
        }
      }),
      this.read({ kind: 'schedules', plannedForDate: date, limit: 20 }).then((value) => {
        if (
          value !== null &&
          this.ready() &&
          this.owns(owner) &&
          generation === this.contextGeneration &&
          this.state.selectedDate === date
        ) {
          this.schedulePageProjection = courseReadProjection(value);
          const projection = this.scheduleProjection(value.items, projectionGeneration);
          const items = value.items.map((item) => projection.scheduleDetails[item.scheduleId]!);
          this.publish({
            ...projection,
            schedules: items
              .filter((item) => item.plannedForDate === date)
              .sort(compareSavedPlaceScheduleOrder),
            scheduleCursor: value.page.nextCursor,
          });
        }
      }),
      this.read({ kind: 'calendar', weekStart }).then((value) => {
        if (
          value !== null &&
          this.ready() &&
          this.owns(owner) &&
          generation === this.contextGeneration &&
          webCourseWeekStart(this.state.selectedDate) === weekStart
        )
          this.publish({ calendar: value });
      }),
    ]);
  }
  async appendCourses(): Promise<void> {
    const cursor = this.state.courseCursor,
      owner = this.state.ownerGeneration,
      generation = this.contextGeneration;
    if (cursor === null || this.state.reads.courses === 'loading') return;
    const projectionGeneration = ++this.projectionGeneration;
    const value = await this.read({ kind: 'courses', cursor, limit: 20 });
    if (
      value !== null &&
      this.ready() &&
      this.owns(owner) &&
      generation === this.contextGeneration
    ) {
      if (courseReadProjection(value) !== this.coursePageProjection) {
        await this.refreshHome();
        return;
      }
      this.publish({
        courses: mergeRows(
          this.state.courses,
          this.courseRows(value.items, projectionGeneration),
          (row) => row.courseId,
        ).sort((a, b) =>
          a.updatedAt > b.updatedAt
            ? -1
            : a.updatedAt < b.updatedAt
              ? 1
              : a.courseId > b.courseId
                ? -1
                : 1,
        ),
        courseCursor: value.page.nextCursor,
      });
    }
  }
  async appendSchedules(): Promise<void> {
    const cursor = this.state.scheduleCursor,
      date = this.state.selectedDate,
      owner = this.state.ownerGeneration,
      generation = this.contextGeneration;
    if (cursor === null || this.state.reads.schedules === 'loading') return;
    const projectionGeneration = ++this.projectionGeneration;
    const value = await this.read({ kind: 'schedules', plannedForDate: date, cursor, limit: 20 });
    if (
      value !== null &&
      this.ready() &&
      this.owns(owner) &&
      generation === this.contextGeneration &&
      this.state.selectedDate === date
    ) {
      if (courseReadProjection(value) !== this.schedulePageProjection) {
        await this.refreshHome();
        return;
      }
      const projection = this.scheduleProjection(value.items, projectionGeneration);
      const items = value.items.map((item) => projection.scheduleDetails[item.scheduleId]!);
      this.publish({
        ...projection,
        schedules: mergeRows(projection.schedules, items, (row) => row.scheduleId)
          .filter((item) => item.plannedForDate === date)
          .sort(compareSavedPlaceScheduleOrder),
        scheduleCursor: value.page.nextCursor,
      });
    }
  }
  async loadCourse(courseId: string): Promise<WebCourseDetail | null> {
    const owner = this.state.ownerGeneration,
      generation = this.contextGeneration,
      projectionGeneration = ++this.projectionGeneration;
    const value = await this.read({ kind: 'course', courseId }, () => {
      this.cancelReads();
      const courseDetails = { ...this.state.courseDetails };
      delete courseDetails[courseId];
      this.publish({
        courseDetails,
        courses: this.state.courses.filter((row) => row.courseId !== courseId),
        scheduleDetails: Object.fromEntries(
          Object.entries(this.state.scheduleDetails).filter(
            ([, row]) => row.course.courseId !== courseId,
          ),
        ),
        schedules: this.state.schedules.filter((row) => row.course.courseId !== courseId),
        calendar: null,
      });
    });
    if (!this.ready() || !this.owns(owner) || generation !== this.contextGeneration) return null;
    if (value === null) return null;
    const projection = this.scheduleProjection([], projectionGeneration, value);
    const cached = projection.courseDetails[courseId];
    const current =
      cached && courseReadProjection(cached) === courseReadProjection(value) ? cached : value;
    this.publish({
      ...projection,
      previews: {
        ...this.state.previews,
        ...Object.fromEntries(current.stops.map((stop) => [stop.cardId, preview(stop)])),
      },
    });
    return current;
  }
  async loadSchedule(scheduleId: string): Promise<WebScheduleDetail | null> {
    const owner = this.state.ownerGeneration,
      generation = this.contextGeneration,
      projectionGeneration = ++this.projectionGeneration;
    const value = await this.read({ kind: 'schedule', scheduleId }, () => {
      const courseId =
        this.state.scheduleDetails[scheduleId]?.course.courseId ??
        this.state.schedules.find((row) => row.scheduleId === scheduleId)?.course.courseId;
      this.cancelReads();
      const courseDetails = { ...this.state.courseDetails };
      if (courseId !== undefined) delete courseDetails[courseId];
      this.publish({
        courseDetails,
        courses: this.state.courses.filter((row) => row.courseId !== courseId),
        scheduleDetails: Object.fromEntries(
          Object.entries(this.state.scheduleDetails).filter(
            ([id, row]) => id !== scheduleId && row.course.courseId !== courseId,
          ),
        ),
        schedules: this.state.schedules.filter((row) => row.scheduleId !== scheduleId),
        calendar: null,
      });
    });
    if (!this.ready() || !this.owns(owner) || generation !== this.contextGeneration) return null;
    if (value === null) return null;
    const projection = this.scheduleProjection([value], projectionGeneration);
    const current = projection.scheduleDetails[scheduleId]!;
    this.publish({
      ...projection,
      previews: {
        ...this.state.previews,
        ...Object.fromEntries(current.course.stops.map((stop) => [stop.cardId, preview(stop)])),
      },
    });
    return current;
  }
  async refresh(): Promise<void> {
    const view = this.state.view;
    await Promise.all([
      this.refreshHome(),
      view.kind === 'course'
        ? this.loadCourse(view.courseId)
        : view.kind === 'schedule'
          ? this.loadSchedule(view.scheduleId)
          : this.state.courseDraft?.courseId !== null &&
              this.state.courseDraft?.courseId !== undefined
            ? this.loadCourse(this.state.courseDraft.courseId)
            : this.state.scheduleDraft?.scheduleId
              ? this.loadSchedule(this.state.scheduleDraft.scheduleId)
              : this.state.scheduleDraft !== null
                ? this.loadCourse(this.state.scheduleDraft.courseId)
                : Promise.resolve(null),
      view.kind === 'places' ? this.loadLibrary() : Promise.resolve(),
    ]);
  }
  private canStartMutation(): boolean {
    if (this.isLocked()) return false;
    if (this.state.courseDraft !== null || this.state.scheduleDraft !== null) {
      this.cancelDeletion();
      this.resumeDraft();
      return false;
    }
    return true;
  }
  openCourse(courseId: string): void {
    if (this.isLocked()) return;
    this.publish({ view: { kind: 'course', courseId }, deletion: null });
    void this.loadCourse(courseId);
  }
  openSchedule(scheduleId: string): void {
    if (this.isLocked()) return;
    this.publish({ view: { kind: 'schedule', scheduleId }, deletion: null });
    void this.loadSchedule(scheduleId);
  }
  createCourse(): void {
    if (!this.canStartMutation()) return;
    this.publish({
      courseDraft: {
        courseId: null,
        expectedRevision: null,
        name: '',
        cardIds: [],
        initialName: '',
        initialCardIds: [],
        returnScheduleId: null,
      },
      view: { kind: 'places' },
      operation: idle(),
      search: '',
      category: 'ALL',
      library: [],
      libraryCursor: null,
    });
    void this.loadLibrary();
  }
  async editCourseFromSchedule(scheduleId: string): Promise<void> {
    if (!this.canStartMutation()) return;
    const navigation = this.navigationGeneration;
    const schedule = await this.loadSchedule(scheduleId);
    if (schedule !== null && navigation === this.navigationGeneration && !this.isLocked())
      this.editCourse(schedule.course.courseId, scheduleId);
  }
  editCourse(courseId: string, returnScheduleId: string | null = null): void {
    if (!this.canStartMutation()) return;
    const course =
      this.state.courseDetails[courseId] ??
      (returnScheduleId === null
        ? undefined
        : this.state.scheduleDetails[returnScheduleId]?.course);
    if (course === undefined) return;
    this.publish({
      courseDraft: {
        courseId,
        expectedRevision: course.revision,
        name: course.name,
        cardIds: course.stops.map((stop) => stop.cardId),
        initialName: course.name,
        initialCardIds: course.stops.map((stop) => stop.cardId),
        returnScheduleId,
      },
      view: { kind: 'order' },
      operation: idle(),
      previews: {
        ...this.state.previews,
        ...Object.fromEntries(course.stops.map((stop) => [stop.cardId, preview(stop)])),
      },
    });
    void this.loadCourse(courseId);
  }
  setCourseName(name: string): void {
    const draft = this.state.courseDraft;
    if (draft !== null) this.changedForm({ courseDraft: { ...draft, name } });
  }
  togglePlace(cardId: string): void {
    const draft = this.state.courseDraft;
    if (draft === null || this.isLocked()) return;
    const selected = draft.cardIds.includes(cardId);
    if (
      !selected &&
      (draft.cardIds.length >= 10 || !this.state.library.some((item) => item.cardId === cardId))
    )
      return;
    if (selected && this.state.previews[cardId]?.removed && !draft.initialCardIds.includes(cardId))
      return;
    const ids = selected ? draft.cardIds.filter((id) => id !== cardId) : [...draft.cardIds, cardId];
    this.changedForm({ courseDraft: { ...draft, cardIds: ids } });
  }
  movePlace(cardId: string, to: number): void {
    const draft = this.state.courseDraft;
    if (draft === null || this.isLocked() || to < 0 || to >= draft.cardIds.length) return;
    const from = draft.cardIds.indexOf(cardId);
    if (from < 0) return;
    const ids = [...draft.cardIds];
    ids.splice(from, 1);
    ids.splice(to, 0, cardId);
    this.changedForm({ courseDraft: { ...draft, cardIds: ids } });
  }
  showPlaces(): void {
    if (this.isLocked() || this.state.courseDraft === null) return;
    this.publish({ view: { kind: 'places' } });
    void this.loadLibrary();
  }
  showOrder(): void {
    if (
      this.isLocked() ||
      this.state.courseDraft === null ||
      this.state.courseDraft.cardIds.length < 1
    )
      return;
    this.publish({ view: { kind: 'order' } });
  }
  setSearch(search: string): void {
    if (this.ready())
      this.publish({ search, ...(search === this.state.search ? {} : { libraryCursor: null }) });
  }
  setCategory(category: SavedPlaceLibraryQueryCategory): void {
    if (!this.ready()) return;
    this.publish({ category, libraryCursor: null });
    void this.loadLibrary();
  }
  async loadLibrary(append = false): Promise<void> {
    if (!this.ready()) return;
    const cursor = append ? this.state.libraryCursor : null;
    if (append && cursor === null) return;
    this.reads.get('library')?.abort();
    const controller = new AbortController(),
      owner = this.state.ownerGeneration;
    this.reads.set('library', controller);
    this.publish({ reads: { ...this.state.reads, library: 'loading' }, readMessage: null });
    const query = {
      q: this.state.search,
      category: this.state.category,
      limit: 20,
      ...(cursor === null ? {} : { cursor }),
    };
    const current = () =>
      this.ready() &&
      this.owns(owner) &&
      this.reads.get('library') === controller &&
      !controller.signal.aborted;
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        const result = await this.port.library(query, controller.signal);
        if (!current()) return;
        if (result.kind === 'success') {
          this.publish({
            library: append
              ? mergeRows(this.state.library, result.value.items, (row) => row.cardId)
              : result.value.items,
            libraryCursor:
              query.q === this.state.search && query.category === this.state.category
                ? result.value.page.nextCursor
                : null,
            libraryTotal: result.value.library.activeTotal,
            previews: {
              ...this.state.previews,
              ...Object.fromEntries(
                result.value.items.map((item) => [item.cardId, libraryPreview(item)]),
              ),
            },
            reads: { ...this.state.reads, library: 'ready' },
          });
          return;
        }
        const transient =
          (result.kind === 'problem' && result.problem.status === 503) ||
          (result.kind === 'transport' &&
            'reason' in result &&
            (result.reason === 'network' || result.reason === 'timeout'));
        if (attempt === 0 && transient) {
          await wait(1_000, controller.signal);
          if (!current()) return;
          continue;
        }
        this.publish({
          reads: { ...this.state.reads, library: 'error' },
          readMessage: '저장 장소를 불러오지 못했어요. 선택은 보관돼요.',
        });
        return;
      }
    } catch {
      if (current())
        this.publish({
          reads: { ...this.state.reads, library: 'error' },
          readMessage: '저장 장소를 불러오지 못했어요. 선택은 보관돼요.',
        });
    } finally {
      if (this.reads.get('library') === controller) this.reads.delete('library');
    }
  }

  registerCourse(courseId: string): void {
    const course = this.state.courseDetails[courseId];
    if (!this.canStartMutation() || course === undefined || !course.canSchedule) return;
    const today = webCourseToday(this.port.now()),
      date = this.state.selectedDate < today ? today : this.state.selectedDate;
    this.publish({
      scheduleDraft: {
        courseId,
        scheduleId: null,
        expectedRevision: course.revision,
        plannedForDate: date,
        startTime: null,
        initialDate: date,
        initialTime: null,
      },
      view: { kind: 'date' },
      operation: idle(),
    });
    void this.loadCourse(courseId);
  }
  editSchedule(scheduleId: string): void {
    const schedule = this.state.scheduleDetails[scheduleId];
    if (!this.canStartMutation() || schedule === undefined) return;
    this.publish({
      scheduleDraft: {
        courseId: schedule.course.courseId,
        scheduleId,
        expectedRevision: schedule.revision,
        plannedForDate: schedule.plannedForDate,
        startTime: schedule.startTime,
        initialDate: schedule.plannedForDate,
        initialTime: schedule.startTime,
      },
      view: { kind: 'date' },
      operation: idle(),
    });
    void this.loadSchedule(scheduleId);
  }
  setScheduleDate(plannedForDate: string): void {
    const draft = this.state.scheduleDraft;
    if (draft !== null) this.changedForm({ scheduleDraft: { ...draft, plannedForDate } });
  }
  setScheduleTime(startTime: string | null): void {
    const draft = this.state.scheduleDraft;
    if (draft !== null)
      this.changedForm({
        scheduleDraft: { ...draft, startTime: startTime === '' ? null : startTime },
      });
  }

  async saveCourse(): Promise<void> {
    const draft = this.state.courseDraft;
    if (draft === null || this.isLocked()) return;
    try {
      parseSavedPlaceCourseWriteRequest({ name: draft.name, cardIds: draft.cardIds });
    } catch {
      this.publish({
        operation: {
          ...idle(),
          conflict: this.state.operation.conflict,
          phase: 'definite',
          message: '코스 이름(1~80자)과 서로 다른 장소 1~10곳을 확인해주세요.',
        },
      });
      return;
    }
    const body = { name: draft.name, cardIds: [...draft.cardIds] };
    const course = draft.courseId === null ? undefined : this.state.courseDetails[draft.courseId];
    if (draft.courseId !== null && course === undefined) return;
    if (
      draft.courseId !== null &&
      this.state.operation.conflict &&
      this.state.reads.course !== 'ready'
    )
      return;
    const expectedRevision =
      this.state.operation.conflict && course !== undefined
        ? course.revision
        : draft.expectedRevision;
    if (expectedRevision !== draft.expectedRevision)
      this.publish({ courseDraft: { ...draft, expectedRevision } });
    await this.submit(
      draft.courseId === null
        ? { action: 'CREATE_COURSE', body }
        : {
            action: 'UPDATE_COURSE',
            courseId: draft.courseId,
            expectedRevision: expectedRevision!,
            body,
          },
    );
  }
  async saveSchedule(): Promise<void> {
    const draft = this.state.scheduleDraft;
    if (draft === null || this.isLocked()) return;
    const course = this.state.courseDetails[draft.courseId];
    const schedule =
      draft.scheduleId === null ? undefined : this.state.scheduleDetails[draft.scheduleId];
    if (course === undefined || (draft.scheduleId !== null && schedule === undefined)) return;
    try {
      parseSavedPlaceScheduleUpdateRequest({
        plannedForDate: draft.plannedForDate,
        startTime: draft.startTime,
      });
      if (draft.plannedForDate < webCourseToday(this.port.now()))
        throw new Error('Past target date');
      if (draft.scheduleId === null && !course.canSchedule) throw new Error('Removed stops');
    } catch {
      this.publish({
        operation: {
          ...idle(),
          conflict: this.state.operation.conflict,
          phase: 'definite',
          message:
            '오늘 이후 날짜와 선택 시간을 확인해주세요. 삭제된 장소가 있는 코스는 새로 등록할 수 없어요.',
        },
      });
      return;
    }
    const channel = draft.scheduleId === null ? 'course' : 'schedule';
    if (this.state.operation.conflict && this.state.reads[channel] !== 'ready') return;
    const expectedRevision = this.state.operation.conflict
      ? (schedule?.revision ?? course.revision)
      : draft.expectedRevision;
    if (expectedRevision !== draft.expectedRevision)
      this.publish({ scheduleDraft: { ...draft, expectedRevision } });
    const body = { plannedForDate: draft.plannedForDate, startTime: draft.startTime };
    await this.submit(
      draft.scheduleId === null
        ? {
            action: 'CREATE_SCHEDULE',
            body: { ...body, courseId: course.courseId, expectedCourseRevision: expectedRevision },
          }
        : {
            action: 'UPDATE_SCHEDULE',
            scheduleId: draft.scheduleId,
            courseId: course.courseId,
            expectedRevision,
            body,
          },
    );
  }
  async askDeleteCourse(courseId: string): Promise<void> {
    if (!this.canStartMutation()) return;
    const generation = ++this.deletionGeneration,
      view = this.state.view;
    const course = await this.loadCourse(courseId);
    if (
      course !== null &&
      generation === this.deletionGeneration &&
      this.state.view === view &&
      this.canStartMutation()
    )
      this.publish({
        deletion: {
          kind: 'course',
          courseId,
          revision: course.revision,
          count: course.linkedScheduleCount,
        },
      });
  }
  async askDeleteSchedule(scheduleId: string): Promise<void> {
    if (!this.canStartMutation()) return;
    const generation = ++this.deletionGeneration,
      view = this.state.view;
    const schedule = await this.loadSchedule(scheduleId);
    if (
      schedule !== null &&
      generation === this.deletionGeneration &&
      this.state.view === view &&
      this.canStartMutation()
    )
      this.publish({
        deletion: {
          kind: 'schedule',
          scheduleId,
          courseId: schedule.course.courseId,
          revision: schedule.revision,
        },
      });
  }
  cancelDeletion(): void {
    this.deletionGeneration++;
    this.publish({ deletion: null });
  }
  async confirmDeletion(): Promise<void> {
    if (!this.canStartMutation()) return;
    const deletion = this.state.deletion;
    if (deletion === null) return;
    this.publish({ deletion: null });
    await this.submit(
      deletion.kind === 'course'
        ? {
            action: 'DELETE_COURSE',
            courseId: deletion.courseId,
            expectedRevision: deletion.revision,
            expectedLinkedScheduleCount: deletion.count,
          }
        : {
            action: 'DELETE_SCHEDULE',
            scheduleId: deletion.scheduleId,
            courseId: deletion.courseId,
            expectedRevision: deletion.revision,
          },
    );
  }
  private async submit(input: WebCourseMutationInput): Promise<void> {
    if (this.isLocked()) return;
    const flight = { controller: new AbortController(), dispatched: false },
      owner = this.state.ownerGeneration;
    this.write = flight;
    this.publish({ operation: { ...idle(), phase: 'preparing' } });
    try {
      const key = await this.port.key();
      if (!this.ready() || !this.owns(owner) || this.write !== flight) return;
      const snapshot = prepareWebCourseMutation(input, key);
      this.publish({
        operation: { phase: 'pending', snapshot, message: null, receipt: null, conflict: false },
      });
      await this.dispatch(snapshot, flight, owner);
    } catch {
      if (this.ready() && this.owns(owner) && this.write === flight)
        this.publish({
          operation: {
            ...idle(),
            phase: 'definite',
            message: '입력을 확인하고 다시 저장해주세요. 작성한 내용은 보관돼요.',
          },
        });
    } finally {
      if (this.write === flight) this.write = null;
    }
  }
  async retryMutation(): Promise<void> {
    const snapshot = this.state.operation.snapshot;
    if (
      !this.ready() ||
      this.state.operation.phase !== 'unknown' ||
      snapshot === null ||
      this.write !== null
    )
      return;
    const flight = { controller: new AbortController(), dispatched: true },
      owner = this.state.ownerGeneration;
    this.write = flight;
    this.publish({ operation: { ...this.state.operation, phase: 'pending', message: null } });
    try {
      await this.dispatch(snapshot, flight, owner);
    } finally {
      if (this.write === flight) this.write = null;
    }
  }
  private async dispatch(
    snapshot: WebCourseMutationSnapshot,
    flight: { controller: AbortController; dispatched: boolean },
    owner: number,
  ): Promise<void> {
    const priorUnknown = flight.dispatched;
    let dispatched = false,
      result: WebCourseMutationResult;
    try {
      result = await this.port.mutate(snapshot, flight.controller.signal, () => {
        if (this.write === flight && this.owns(owner) && !flight.controller.signal.aborted) {
          dispatched = true;
          flight.dispatched = true;
        }
      });
    } catch {
      result = { kind: 'transport', reason: 'network', outcomeUnknown: true };
    }
    if (
      !this.ready() ||
      !this.owns(owner) ||
      this.write !== flight ||
      flight.controller.signal.aborted
    )
      return;
    this.write = null;
    if (result.kind === 'success') {
      this.saved(result.value);
      return;
    }
    if (
      result.kind === 'problem' &&
      result.problem.status === 404 &&
      snapshot.action.startsWith('DELETE_')
    ) {
      this.cancelFlights();
      const course = snapshot.action === 'DELETE_COURSE',
        courseId = snapshot.courseId!,
        targetId = snapshot.targetId!;
      const courseDetails = { ...this.state.courseDetails },
        scheduleDetails = { ...this.state.scheduleDetails };
      delete courseDetails[courseId];
      for (const [id, value] of Object.entries(scheduleDetails))
        if (value.course.courseId === courseId) delete scheduleDetails[id];
      this.publish({
        view: { kind: 'home' },
        reads: {},
        courseDetails,
        scheduleDetails,
        calendar: null,
        courses: this.state.courses.filter((row) => row.courseId !== courseId),
        schedules: this.state.schedules.filter((row) =>
          course ? row.course.courseId !== courseId : row.scheduleId !== targetId,
        ),
      });
    }
    const reconcile =
      result.kind === 'problem' &&
      (result.problem.status === 409 ||
        (result.problem.status === 404 &&
          !snapshot.action.startsWith('DELETE_') &&
          snapshot.action !== 'CREATE_COURSE'));
    const unknown =
      (priorUnknown && (!dispatched || result.kind === 'auth')) ||
      (result.kind === 'transport' && result.outcomeUnknown) ||
      (result.kind === 'problem' && result.problem.status >= 500);
    this.publish({
      operation: {
        phase: unknown ? 'unknown' : 'definite',
        snapshot: unknown ? snapshot : null,
        receipt: null,
        conflict: reconcile,
        message: unknown
          ? '처리 결과를 확인하지 못했어요. 같은 요청으로 다시 시도해주세요.'
          : result.kind === 'auth'
            ? '로그인 상태를 확인해주세요. 작성한 내용은 보관돼요.'
            : result.kind === 'problem' && result.problem.status === 409
              ? '서버의 최신 정보가 바뀌었어요. 작성 내용은 보관돼요. 최신 정보를 확인하고 다시 저장해주세요.'
              : result.kind === 'problem' && result.problem.status === 404
                ? '코스·일정 또는 장소를 찾지 못했어요. 작성 내용은 보관돼요. 최신 정보를 확인해주세요.'
                : '저장하지 못했어요. 입력을 확인하고 다시 시도해주세요.',
      },
    });
    if (
      result.kind === 'problem' &&
      result.problem.status === 404 &&
      snapshot.action.startsWith('DELETE_')
    )
      void this.refreshHome();
    if (reconcile && result.kind === 'problem') {
      if (result.problem.status === 404) {
        this.cancelFlights();
        this.publish({ reads: {} });
      }
      if (snapshot.action.endsWith('COURSE') && snapshot.targetId !== null)
        await this.loadCourse(snapshot.targetId);
      else if (snapshot.action === 'CREATE_SCHEDULE' && snapshot.courseId !== null)
        await this.loadCourse(snapshot.courseId);
      else if (snapshot.targetId !== null) await this.loadSchedule(snapshot.targetId);
    }
  }
  private saved(receipt: SavedPlaceCourseMutationReceipt): void {
    this.cancelFlights();
    const oldDraft = this.state.courseDraft,
      scheduleDraft = this.state.scheduleDraft,
      parked = this.state.view.kind === 'home';
    const patch: { -readonly [P in keyof WebCourseState]?: WebCourseState[P] } = {
      operation: { phase: 'saved', snapshot: null, receipt, message: '저장 완료', conflict: false },
      deletion: null,
    };
    switch (receipt.action) {
      case 'CREATE_COURSE': {
        const today = webCourseToday(this.port.now()),
          date = this.state.selectedDate < today ? today : this.state.selectedDate;
        patch.courseDraft = null;
        patch.scheduleDraft = {
          courseId: receipt.result.courseId,
          scheduleId: null,
          expectedRevision: receipt.result.revision,
          plannedForDate: date,
          startTime: null,
          initialDate: date,
          initialTime: null,
        };
        patch.view = { kind: 'date' };
        break;
      }
      case 'UPDATE_COURSE': {
        const courseId = receipt.result.courseId,
          details = { ...this.state.courseDetails };
        delete details[courseId];
        patch.courseDetails = details;
        patch.courses = this.state.courses.filter((row) => row.courseId !== courseId);
        patch.scheduleDetails = Object.fromEntries(
          Object.entries(this.state.scheduleDetails).filter(
            ([, row]) => row.course.courseId !== courseId,
          ),
        );
        patch.schedules = this.state.schedules.filter((row) => row.course.courseId !== courseId);
        patch.courseDraft = null;
        patch.view = oldDraft?.returnScheduleId
          ? { kind: 'schedule', scheduleId: oldDraft.returnScheduleId }
          : { kind: 'course', courseId };
        break;
      }
      case 'CREATE_SCHEDULE':
      case 'UPDATE_SCHEDULE':
        if (receipt.action === 'CREATE_SCHEDULE') {
          const courseId = receipt.result.courseId,
            details = { ...this.state.courseDetails };
          delete details[courseId];
          patch.courseDetails = details;
          patch.courses = this.state.courses.filter((row) => row.courseId !== courseId);
          patch.scheduleDetails = Object.fromEntries(
            Object.entries(this.state.scheduleDetails).filter(
              ([, row]) => row.course.courseId !== courseId,
            ),
          );
          patch.schedules = [];
          patch.scheduleCursor = null;
          patch.calendar = null;
        }
        if (receipt.action === 'UPDATE_SCHEDULE') {
          const details = { ...this.state.scheduleDetails };
          delete details[receipt.result.scheduleId];
          patch.scheduleDetails = details;
          patch.schedules = this.state.schedules.filter(
            (row) => row.scheduleId !== receipt.result.scheduleId,
          );
          patch.calendar = null;
        }
        patch.scheduleDraft = null;
        patch.view = { kind: 'schedule', scheduleId: receipt.result.scheduleId };
        break;
      case 'DELETE_COURSE': {
        const details = { ...this.state.courseDetails };
        delete details[receipt.result.courseId];
        patch.courseDetails = details;
        patch.courses = this.state.courses.filter(
          (row) => row.courseId !== receipt.result.courseId,
        );
        patch.schedules = this.state.schedules.filter(
          (row) => row.course.courseId !== receipt.result.courseId,
        );
        patch.scheduleDetails = Object.fromEntries(
          Object.entries(this.state.scheduleDetails).filter(
            ([, row]) => row.course.courseId !== receipt.result.courseId,
          ),
        );
        patch.calendar = null;
        patch.view = { kind: 'home' };
        patch.courseDraft = null;
        patch.scheduleDraft = null;
        break;
      }
      case 'DELETE_SCHEDULE': {
        const courseId = receipt.result.courseId,
          details = { ...this.state.courseDetails };
        delete details[courseId];
        patch.courseDetails = details;
        patch.courses = this.state.courses.filter((row) => row.courseId !== courseId);
        patch.scheduleDetails = Object.fromEntries(
          Object.entries(this.state.scheduleDetails).filter(
            ([, row]) => row.course.courseId !== courseId,
          ),
        );
        patch.schedules = this.state.schedules.filter(
          (row) => row.scheduleId !== receipt.result.scheduleId,
        );
        patch.calendar = null;
        patch.reads = { ...this.state.reads, courses: 'loading' };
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
    const course = this.state.courseDraft,
      schedule = this.state.scheduleDraft;
    return (
      (course !== null &&
        (course.name !== course.initialName ||
          course.cardIds.join(',') !== course.initialCardIds.join(','))) ||
      (schedule !== null &&
        (schedule.plannedForDate !== schedule.initialDate ||
          schedule.startTime !== schedule.initialTime))
    );
  }
  backKind(): 'root' | 'inside' | 'discard' | 'pending' {
    if (locked(this.state.operation)) return 'pending';
    if (this.state.view.kind === 'order') return 'inside';
    if (this.hasUnsavedChanges()) return 'discard';
    return this.state.view.kind === 'home' ? 'root' : 'inside';
  }
  back(): void {
    if (locked(this.state.operation)) {
      this.returnFromOperation();
      return;
    }
    if (this.state.view.kind === 'order') {
      this.showPlaces();
      return;
    }
    if (this.hasUnsavedChanges()) return;
    this.discardAndReturn();
  }
  discardAndReturn(): void {
    if (locked(this.state.operation)) return;
    const course = this.state.courseDraft,
      schedule = this.state.scheduleDraft;
    const view: CourseView = course?.returnScheduleId
      ? { kind: 'schedule', scheduleId: course.returnScheduleId }
      : course?.courseId
        ? { kind: 'course', courseId: course.courseId }
        : schedule?.scheduleId
          ? { kind: 'schedule', scheduleId: schedule.scheduleId }
          : schedule?.courseId
            ? { kind: 'course', courseId: schedule.courseId }
            : { kind: 'home' };
    this.publish({
      view,
      courseDraft: null,
      scheduleDraft: null,
      deletion: null,
      operation: idle(),
    });
    void this.refresh();
  }
  returnFromOperation(): void {
    this.publish({ view: { kind: 'home' }, deletion: null });
    void this.refreshHome();
  }
  resumeDraft(): void {
    if (!this.ready()) return;
    this.publish({
      view:
        this.state.courseDraft !== null
          ? { kind: 'order' }
          : this.state.scheduleDraft !== null
            ? { kind: 'date' }
            : { kind: 'home' },
    });
  }
}
