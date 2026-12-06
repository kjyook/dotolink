import { vi } from 'vitest';
import {
  SAVED_PLACE_COURSE_PROBLEM_STATUS,
  SAVED_PLACE_COURSE_PROBLEM_TITLE,
  SAVED_PLACE_COURSE_PROBLEM_TYPE,
  savedPlaceCourseWeekDates,
  compareSavedPlaceScheduleOrder,
  type SavedPlaceCourseDetail,
  type SavedPlaceCourseMutationReceipt,
  type SavedPlaceCourseProblemCode,
  type SavedPlaceScheduleDetail,
} from '@pinpop/shared/saved-place-course';
import type {
  SavedPlaceLibraryItem,
  SavedPlaceLibraryResponse,
} from '@pinpop/shared/saved-place-library-ux';
import type {
  WebCourseMutationResult,
  WebCourseMutationSnapshot,
  WebCourseReadKind,
  WebCourseReadRequest,
  WebCourseReadValues,
  WebCourseRequestResult,
} from '../auth';
import { WebCourseController, type WebCoursePort } from './course-controller';

export const COURSE_ID = '19500000-0000-4000-8000-000000000001';
export const CARD_IDS = [
  '19500000-0000-4000-8000-000000000011',
  '19500000-0000-4000-8000-000000000012',
] as const;
export const SCHEDULE_IDS = [
  '19500000-0000-4000-8000-000000000021',
  '19500000-0000-4000-8000-000000000022',
] as const;
export const TODAY = '2026-10-04';
export const NOW = Date.parse(TODAY + 'T00:00:00Z');
export const AUDIT = '2026-10-03T00:00:00.000000Z';
export const LIBRARY_ITEMS: readonly SavedPlaceLibraryItem[] = CARD_IDS.map((cardId, index) => ({
  cardId,
  displayName: '저장 장소 ' + (index + 1),
  region: { status: 'AVAILABLE', code: 'SEOUL', label: '서울', reason: null },
  address: {
    displayLabel: '서울 성동구 ' + (index + 1),
    road: '서울 성동구 ' + (index + 1),
    lot: null,
  },
  category: { displayLabel: '카페', name: '카페', groupCode: 'CE7', groupName: '카페' },
  lastSavedAt: '2026-10-03T00:00:00Z',
  thumbnail: null,
  libraryCategory: 'CAFE',
  displayCategoryLabel: '카페',
  displayKeywords: [],
  executionStatus: 'PENDING',
  visitCount: 0,
  lastVisitedAt: null,
  nextPlannedForDate: null,
  favorite: false,
  keywordCount: 0,
  hasAdditionalKeywords: false,
  revision: 1,
}));
export function courseDetail(
  overrides: Partial<SavedPlaceCourseDetail> = {},
): SavedPlaceCourseDetail {
  return {
    schemaVersion: 'pinpop-saved-place-course.v1',
    courseId: COURSE_ID,
    name: '성수 코스',
    revision: 1,
    stops: LIBRARY_ITEMS.map((item, ordinal) => ({
      ordinal,
      cardId: item.cardId,
      availability: 'ACTIVE',
      place: {
        displayName: item.displayName,
        address: {
          kind: 'KAKAO',
          displayLabel: item.address.displayLabel,
          road: item.address.road ?? null,
          lot: null,
        },
        category: item.category,
        thumbnail: null,
      },
    })),
    linkedScheduleCount: 2,
    canSchedule: true,
    createdAt: AUDIT,
    updatedAt: AUDIT,
    ...overrides,
  };
}
export function scheduleDetail(
  id: string = SCHEDULE_IDS[0],
  overrides: Partial<SavedPlaceScheduleDetail> = {},
): SavedPlaceScheduleDetail {
  return {
    schemaVersion: 'pinpop-saved-place-schedule.v1',
    scheduleId: id,
    revision: 1,
    plannedForDate: TODAY,
    startTime: null,
    timeZone: 'Asia/Seoul',
    course: courseDetail(),
    createdAt: AUDIT,
    updatedAt: AUDIT,
    ...overrides,
  };
}
export const featureProblem = (
  code: SavedPlaceCourseProblemCode,
): Extract<WebCourseMutationResult, { kind: 'problem' }> => ({
  kind: 'problem',
  problem: {
    type: SAVED_PLACE_COURSE_PROBLEM_TYPE,
    title: SAVED_PLACE_COURSE_PROBLEM_TITLE,
    status: SAVED_PLACE_COURSE_PROBLEM_STATUS[code],
    code,
    retryable: code === 'COURSE_TEMPORARILY_UNAVAILABLE',
  },
});
export const lostResult: WebCourseMutationResult = {
  kind: 'transport',
  reason: 'network',
  outcomeUnknown: true,
};
export const tick = async (): Promise<void> => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
};

export function webCourseFixture() {
  const store = {
    owner: 1,
    courseAlive: true,
    course: courseDetail(),
    schedules: SCHEDULE_IDS.map((id) => scheduleDetail(id)),
    keyCount: 0,
    mutationDispatch: true,
    nextMutation: [] as Array<WebCourseMutationResult | 'lost-success'>,
    nextRead: new Map<
      WebCourseReadKind,
      WebCourseRequestResult<WebCourseReadValues[WebCourseReadKind]>
    >(),
    libraryItems: [...LIBRARY_ITEMS],
    libraryCursor: null as string | null,
  };
  const receipts = new Map<string, SavedPlaceCourseMutationReceipt>();
  const freshCourse = () => ({ ...store.course, linkedScheduleCount: store.schedules.length });
  const read = vi.fn(
    async (
      request: WebCourseReadRequest,
      signal: AbortSignal,
    ): Promise<WebCourseRequestResult<WebCourseReadValues[WebCourseReadKind]>> => {
      void signal;
      const override = store.nextRead.get(request.kind);
      if (override !== undefined) return override;
      if (request.kind === 'course' && !store.courseAlive)
        return featureProblem('COURSE_NOT_FOUND');
      const course = freshCourse();
      const schedules = store.schedules.map((row) => ({ ...row, course }));
      let value: WebCourseReadValues[WebCourseReadKind];
      switch (request.kind) {
        case 'course':
          value = course;
          break;
        case 'schedule':
          value =
            schedules.find((row) => row.scheduleId === request.scheduleId) ??
            scheduleDetail(request.scheduleId, { course });
          break;
        case 'courses':
          value = {
            schemaVersion: 'pinpop-saved-place-courses.v1',
            items: store.courseAlive
              ? [
                  {
                    courseId: course.courseId,
                    name: course.name,
                    revision: course.revision,
                    stopCount: course.stops.length,
                    hasRemovedStops: !course.canSchedule,
                    linkedScheduleCount: schedules.length,
                    representativeThumbnail: null,
                    updatedAt: course.updatedAt,
                  },
                ]
              : [],
            page: { limit: request.limit ?? 20, nextCursor: null },
          };
          break;
        case 'schedules':
          value = {
            schemaVersion: 'pinpop-saved-place-schedules.v1',
            plannedForDate: request.plannedForDate,
            timeZone: 'Asia/Seoul',
            items: schedules
              .filter((row) => row.plannedForDate === request.plannedForDate)
              .sort(compareSavedPlaceScheduleOrder),
            page: { limit: request.limit ?? 20, nextCursor: null },
          };
          break;
        case 'calendar':
          value = {
            schemaVersion: 'pinpop-saved-place-schedule-calendar.v1',
            timeZone: 'Asia/Seoul',
            weekStart: request.weekStart,
            days: savedPlaceCourseWeekDates(request.weekStart).map((date) => ({
              date,
              scheduleCount: schedules.filter((row) => row.plannedForDate === date).length,
            })),
          };
          break;
      }
      return { kind: 'success', value };
    },
  );
  const mutate = vi.fn(
    async (
      snapshot: WebCourseMutationSnapshot,
      signal: AbortSignal,
    ): Promise<WebCourseMutationResult> => {
      const failure = store.nextMutation.shift();
      if (failure !== undefined && failure !== 'lost-success') return failure;
      void signal;
      const key = snapshot.headers['Idempotency-Key']!;
      const old = receipts.get(key);
      if (old !== undefined) return { kind: 'success', value: old };
      const body =
        snapshot.body === undefined ? null : (JSON.parse(snapshot.body) as Record<string, unknown>);
      let receipt: SavedPlaceCourseMutationReceipt;
      switch (snapshot.action) {
        case 'CREATE_COURSE':
          store.courseAlive = true;
          store.course = {
            ...store.course,
            name: body!.name as string,
            revision: 1,
            stops: (body!.cardIds as string[]).map((id, ordinal) => ({
              ...store.course.stops.find((stop) => stop.cardId === id)!,
              ordinal,
            })),
          };
          receipt = {
            schemaVersion: 'pinpop-saved-place-course-mutation.v1',
            action: snapshot.action,
            result: { courseId: store.course.courseId, revision: 1 },
          };
          break;
        case 'UPDATE_COURSE': {
          const ids = body!.cardIds as string[];
          store.course = {
            ...store.course,
            name: body!.name as string,
            revision: store.course.revision + 1,
            stops: ids.map((id, ordinal) => ({
              ...store.course.stops.find((stop) => stop.cardId === id)!,
              ordinal,
            })),
          };
          receipt = {
            schemaVersion: 'pinpop-saved-place-course-mutation.v1',
            action: snapshot.action,
            result: { courseId: store.course.courseId, revision: store.course.revision },
          };
          break;
        }
        case 'DELETE_COURSE':
          receipt = {
            schemaVersion: 'pinpop-saved-place-course-mutation.v1',
            action: snapshot.action,
            result: {
              courseId: store.course.courseId,
              deletedScheduleCount: store.schedules.length,
            },
          };
          store.courseAlive = false;
          store.schedules = [];
          break;
        case 'CREATE_SCHEDULE': {
          const id =
            '19500000-0000-4000-8000-' + String(100 + store.schedules.length).padStart(12, '0');
          store.schedules.push(
            scheduleDetail(id, {
              plannedForDate: body!.plannedForDate as string,
              startTime: body!.startTime as string | null,
            }),
          );
          receipt = {
            schemaVersion: 'pinpop-saved-place-course-mutation.v1',
            action: snapshot.action,
            result: { courseId: store.course.courseId, scheduleId: id, revision: 1 },
          };
          break;
        }
        case 'UPDATE_SCHEDULE': {
          store.schedules = store.schedules.map((row) =>
            row.scheduleId === snapshot.targetId
              ? {
                  ...row,
                  revision: row.revision + 1,
                  plannedForDate: body!.plannedForDate as string,
                  startTime: body!.startTime as string | null,
                }
              : row,
          );
          receipt = {
            schemaVersion: 'pinpop-saved-place-course-mutation.v1',
            action: snapshot.action,
            result: {
              courseId: store.course.courseId,
              scheduleId: snapshot.targetId!,
              revision: store.schedules.find((row) => row.scheduleId === snapshot.targetId)!
                .revision,
            },
          };
          break;
        }
        case 'DELETE_SCHEDULE':
          store.schedules = store.schedules.filter((row) => row.scheduleId !== snapshot.targetId);
          receipt = {
            schemaVersion: 'pinpop-saved-place-course-mutation.v1',
            action: snapshot.action,
            result: { courseId: store.course.courseId, scheduleId: snapshot.targetId! },
          };
          break;
      }
      receipts.set(key, receipt);
      return failure === 'lost-success' ? lostResult : { kind: 'success', value: receipt };
    },
  );
  const key = vi.fn(
    async () => '19500000-0000-4000-8000-' + String(++store.keyCount + 500).padStart(12, '0'),
  );
  const library = vi.fn<WebCoursePort['library']>(async (query) => {
    const items = store.libraryItems.filter(
      (item) =>
        (query.category === 'ALL' ||
          query.category === undefined ||
          item.libraryCategory === query.category) &&
        (query.q === undefined || query.q === null || item.displayName.includes(query.q)),
    );
    const value: SavedPlaceLibraryResponse = {
      schemaVersion: 'pinpop-saved-place-library.v1',
      query: {
        category: query.category ?? 'ALL',
        favoriteOnly: false,
        execution: 'ALL',
        sort: 'RECENT',
        timeZone: 'Asia/Seoul',
        weekStart: '2026-09-28',
        weekEndExclusive: '2026-10-05',
      },
      library: { activeTotal: store.libraryItems.length },
      counts: { total: items.length, pending: items.length, thisWeek: 0, visited: 0 },
      items,
      page: { limit: 20, nextCursor: store.libraryCursor },
    };
    return { kind: 'success', value };
  });
  const controller = new WebCourseController({
    ownerGeneration: () => store.owner,
    now: () => NOW,
    read: read as WebCoursePort['read'],
    mutate: (snapshot, signal, onDispatched) => {
      if (store.mutationDispatch) onDispatched();
      return mutate(snapshot, signal);
    },
    key,
    library,
  });
  controller.setContext(1, true, true);
  return { store, controller, read, mutate, key, library, receipts };
}
