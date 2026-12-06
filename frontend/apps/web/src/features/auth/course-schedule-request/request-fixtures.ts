import {
  savedPlaceCourseWeekDates,
  type SavedPlaceCourseDetail,
  type SavedPlaceCourseMutationReceipt,
  type SavedPlaceScheduleDetail,
} from '@pinpop/shared/saved-place-course';
import {
  prepareWebCourseMutation,
  type WebCourseMutationInput,
  type WebCourseReadRequest,
} from './contract';

// Synthetic response fixtures are private to tests and are never exported by the feature.
export const COURSE_TEST_ID = '19500000-0000-4000-8000-000000000001';
export const COURSE_TEST_CARD = '19500000-0000-4000-8000-000000000011';
export const COURSE_TEST_SCHEDULE = '19500000-0000-4000-8000-000000000021';
export const COURSE_TEST_KEY = '19500000-0000-4000-8000-000000000051';
export const COURSE_TEST_DATE = '2026-10-04';
const audit = '2026-10-03T00:00:00.000000Z';
export const courseTestDetail: SavedPlaceCourseDetail = {
  schemaVersion: 'pinpop-saved-place-course.v1',
  courseId: COURSE_TEST_ID,
  name: '직접 코스',
  revision: 2,
  stops: [
    {
      ordinal: 0,
      cardId: COURSE_TEST_CARD,
      availability: 'ACTIVE',
      place: {
        displayName: '현재 장소',
        address: { kind: 'KAKAO', displayLabel: '서울 성동구', road: '서울 성동구', lot: null },
        category: { displayLabel: '카페', name: '카페', groupCode: 'CE7', groupName: '카페' },
        thumbnail: null,
      },
    },
  ],
  linkedScheduleCount: 1,
  canSchedule: true,
  createdAt: audit,
  updatedAt: audit,
};
export const scheduleTestDetail: SavedPlaceScheduleDetail = {
  schemaVersion: 'pinpop-saved-place-schedule.v1',
  scheduleId: COURSE_TEST_SCHEDULE,
  revision: 2,
  plannedForDate: COURSE_TEST_DATE,
  startTime: null,
  timeZone: 'Asia/Seoul',
  course: courseTestDetail,
  createdAt: audit,
  updatedAt: audit,
};
export const courseTestReads: ReadonlyArray<
  Readonly<{ request: WebCourseReadRequest; path: string; value: unknown }>
> = [
  {
    request: { kind: 'courses', limit: 20 },
    path: '/api/v1/saved-place-courses?limit=20',
    value: {
      schemaVersion: 'pinpop-saved-place-courses.v1',
      items: [
        {
          courseId: COURSE_TEST_ID,
          name: '직접 코스',
          revision: 2,
          stopCount: 1,
          hasRemovedStops: false,
          linkedScheduleCount: 1,
          representativeThumbnail: null,
          updatedAt: audit,
        },
      ],
      page: { limit: 20, nextCursor: null },
    },
  },
  {
    request: { kind: 'course', courseId: COURSE_TEST_ID },
    path: '/api/v1/saved-place-courses/' + COURSE_TEST_ID,
    value: courseTestDetail,
  },
  {
    request: { kind: 'schedules', plannedForDate: COURSE_TEST_DATE },
    path: '/api/v1/saved-place-schedules?plannedForDate=2026-10-04&limit=20',
    value: {
      schemaVersion: 'pinpop-saved-place-schedules.v1',
      plannedForDate: COURSE_TEST_DATE,
      timeZone: 'Asia/Seoul',
      items: [scheduleTestDetail],
      page: { limit: 20, nextCursor: null },
    },
  },
  {
    request: { kind: 'schedule', scheduleId: COURSE_TEST_SCHEDULE },
    path: '/api/v1/saved-place-schedules/' + COURSE_TEST_SCHEDULE,
    value: scheduleTestDetail,
  },
  {
    request: { kind: 'calendar', weekStart: '2026-09-28' },
    path: '/api/v1/saved-place-schedules/calendar?weekStart=2026-09-28',
    value: {
      schemaVersion: 'pinpop-saved-place-schedule-calendar.v1',
      weekStart: '2026-09-28',
      timeZone: 'Asia/Seoul',
      days: savedPlaceCourseWeekDates('2026-09-28').map((date) => ({
        date,
        scheduleCount: date === COURSE_TEST_DATE ? 1 : 0,
      })),
    },
  },
];
const inputs: readonly WebCourseMutationInput[] = [
  { action: 'CREATE_COURSE', body: { name: '  직접 코스  ', cardIds: [COURSE_TEST_CARD] } },
  {
    action: 'UPDATE_COURSE',
    courseId: COURSE_TEST_ID,
    expectedRevision: 2,
    body: { name: '  직접 코스  ', cardIds: [COURSE_TEST_CARD] },
  },
  {
    action: 'DELETE_COURSE',
    courseId: COURSE_TEST_ID,
    expectedRevision: 2,
    expectedLinkedScheduleCount: 1,
  },
  {
    action: 'CREATE_SCHEDULE',
    body: {
      courseId: COURSE_TEST_ID,
      expectedCourseRevision: 2,
      plannedForDate: COURSE_TEST_DATE,
      startTime: null,
    },
  },
  {
    action: 'UPDATE_SCHEDULE',
    courseId: COURSE_TEST_ID,
    scheduleId: COURSE_TEST_SCHEDULE,
    expectedRevision: 2,
    body: { plannedForDate: COURSE_TEST_DATE, startTime: null },
  },
  {
    action: 'DELETE_SCHEDULE',
    courseId: COURSE_TEST_ID,
    scheduleId: COURSE_TEST_SCHEDULE,
    expectedRevision: 2,
  },
];
export const courseTestMutations = inputs.map((input) => {
  const snapshot = prepareWebCourseMutation(input, COURSE_TEST_KEY);
  const action = input.action;
  const result =
    action === 'CREATE_COURSE'
      ? { courseId: COURSE_TEST_ID, revision: 1 }
      : action === 'UPDATE_COURSE'
        ? { courseId: COURSE_TEST_ID, revision: 3 }
        : action === 'DELETE_COURSE'
          ? { courseId: COURSE_TEST_ID, deletedScheduleCount: 1 }
          : action === 'CREATE_SCHEDULE'
            ? { courseId: COURSE_TEST_ID, scheduleId: COURSE_TEST_SCHEDULE, revision: 1 }
            : action === 'UPDATE_SCHEDULE'
              ? { courseId: COURSE_TEST_ID, scheduleId: COURSE_TEST_SCHEDULE, revision: 3 }
              : { courseId: COURSE_TEST_ID, scheduleId: COURSE_TEST_SCHEDULE };
  const receipt = {
    schemaVersion: 'pinpop-saved-place-course-mutation.v1',
    action,
    result,
  } as SavedPlaceCourseMutationReceipt;
  return { input, snapshot, receipt };
});
export function courseTestResponse(
  value: unknown,
  status = 200,
  headers: Readonly<Record<string, string>> = {},
): Response {
  const body = JSON.stringify(value);
  return new Response(body, {
    status,
    headers: {
      'Content-Type': 'application/json',
      'Content-Length': String(new TextEncoder().encode(body).byteLength),
      'Cache-Control': 'private, no-store, max-age=0',
      Pragma: 'no-cache',
      'X-Content-Type-Options': 'nosniff',
      ...headers,
    },
  });
}
