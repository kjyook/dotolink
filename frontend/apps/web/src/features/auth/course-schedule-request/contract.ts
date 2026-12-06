import type { AuthProblem } from '@pinpop/shared/auth';
import {
  SavedPlaceCourseContractViolation,
  buildSavedPlaceCourseMutationHeaders,
  encodeSavedPlaceCourseJson,
  parseSavedPlaceCourseWriteRequest,
  parseSavedPlaceScheduleCreateRequest,
  parseSavedPlaceScheduleUpdateRequest,
  type SavedPlaceCourseDetail,
  type NeutralCourseDetail,
  type NeutralScheduleDetail,
  type parseTikTokCourseDetail,
  type parseTikTokCourseList,
  type parseTikTokScheduleDetail,
  type parseTikTokScheduleList,
  type parseNeutralCourseList,
  type parseNeutralScheduleList,
  type parseNeutralCourseProblem,
  type SavedPlaceCourseList,
  type SavedPlaceCourseMutationAction,
  type SavedPlaceCourseMutationReceipt,
  type SavedPlaceCourseProblem,
  type SavedPlaceCourseWriteRequest,
  type SavedPlaceScheduleCalendar,
  type SavedPlaceScheduleCreateRequest,
  type SavedPlaceScheduleDetail,
  type SavedPlaceScheduleList,
  type SavedPlaceScheduleUpdateRequest,
} from '@pinpop/shared/saved-place-course';

export type WebCourseDetail =
  SavedPlaceCourseDetail | NeutralCourseDetail | ReturnType<typeof parseTikTokCourseDetail>;
export type WebScheduleDetail = (
  | Omit<SavedPlaceScheduleDetail, 'course'>
  | Omit<NeutralScheduleDetail, 'course'>
  | Omit<ReturnType<typeof parseTikTokScheduleDetail>, 'course'>
) & { readonly course: WebCourseDetail };
export type WebCourseStop = WebCourseDetail['stops'][number];
export type WebCourseListRow = WebCourseReadValues['courses']['items'][number];

export type WebCourseReadValues = {
  courses:
    | SavedPlaceCourseList
    | ReturnType<typeof parseNeutralCourseList>
    | ReturnType<typeof parseTikTokCourseList>;
  course: WebCourseDetail;
  schedules:
    | SavedPlaceScheduleList
    | ReturnType<typeof parseNeutralScheduleList>
    | ReturnType<typeof parseTikTokScheduleList>;
  schedule: WebScheduleDetail;
  calendar: SavedPlaceScheduleCalendar;
};
export type WebCourseReadKind = keyof WebCourseReadValues;
type ReadRequests = {
  courses: Readonly<{ kind: 'courses'; cursor?: string | null; limit?: number }>;
  course: Readonly<{ kind: 'course'; courseId: string }>;
  schedules: Readonly<{
    kind: 'schedules';
    plannedForDate: string;
    cursor?: string | null;
    limit?: number;
  }>;
  schedule: Readonly<{ kind: 'schedule'; scheduleId: string }>;
  calendar: Readonly<{ kind: 'calendar'; weekStart: string }>;
};
export type WebCourseReadRequest<K extends WebCourseReadKind = WebCourseReadKind> =
  ReadRequests[K] & Readonly<{ kind: K }>;
export type WebCourseRequestResult<T> =
  | Readonly<{ kind: 'success'; value: T }>
  | Readonly<{
      kind: 'problem';
      problem: SavedPlaceCourseProblem | ReturnType<typeof parseNeutralCourseProblem>;
    }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null }>
  | Readonly<{
      kind: 'transport';
      reason: 'network' | 'timeout' | 'contract' | 'aborted' | 'unavailable';
      outcomeUnknown: boolean;
    }>;

export type WebCourseMutationInput =
  | Readonly<{ action: 'CREATE_COURSE'; body: SavedPlaceCourseWriteRequest }>
  | Readonly<{
      action: 'UPDATE_COURSE';
      courseId: string;
      expectedRevision: number;
      body: SavedPlaceCourseWriteRequest;
    }>
  | Readonly<{
      action: 'DELETE_COURSE';
      courseId: string;
      expectedRevision: number;
      expectedLinkedScheduleCount: number;
    }>
  | Readonly<{ action: 'CREATE_SCHEDULE'; body: SavedPlaceScheduleCreateRequest }>
  | Readonly<{
      action: 'UPDATE_SCHEDULE';
      scheduleId: string;
      courseId: string;
      expectedRevision: number;
      body: SavedPlaceScheduleUpdateRequest;
    }>
  | Readonly<{
      action: 'DELETE_SCHEDULE';
      scheduleId: string;
      courseId: string;
      expectedRevision: number;
    }>;

/** The form remains separate; only this frozen snapshot grants an exact retry. */
export type WebCourseMutationSnapshot = Readonly<{
  action: SavedPlaceCourseMutationAction;
  method: 'POST' | 'PUT' | 'DELETE';
  path: string;
  body: string | undefined;
  headers: Readonly<Record<string, string>>;
  targetId: string | null;
  courseId: string | null;
  expectedRevision: number | null;
  expectedLinkedScheduleCount: number | null;
}>;

export const webCourseResourceId = (value: string): string => {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value)) {
    throw new SavedPlaceCourseContractViolation('Expected a canonical resource ID');
  }
  return value;
};

export function prepareWebCourseMutation(
  input: WebCourseMutationInput,
  key: string,
): WebCourseMutationSnapshot {
  const action = input.action;
  const method = action.startsWith('CREATE_')
    ? 'POST'
    : action.startsWith('UPDATE_')
      ? 'PUT'
      : 'DELETE';
  let targetId: string | null = null;
  let courseId: string | null = null;
  let payload: unknown;
  switch (input.action) {
    case 'CREATE_COURSE':
      payload = parseSavedPlaceCourseWriteRequest(input.body);
      break;
    case 'UPDATE_COURSE':
      targetId = courseId = webCourseResourceId(input.courseId);
      payload = parseSavedPlaceCourseWriteRequest(input.body);
      break;
    case 'DELETE_COURSE':
      targetId = courseId = webCourseResourceId(input.courseId);
      break;
    case 'CREATE_SCHEDULE':
      payload = parseSavedPlaceScheduleCreateRequest(input.body);
      courseId = input.body.courseId;
      break;
    case 'UPDATE_SCHEDULE':
      targetId = webCourseResourceId(input.scheduleId);
      courseId = webCourseResourceId(input.courseId);
      payload = parseSavedPlaceScheduleUpdateRequest(input.body);
      break;
    case 'DELETE_SCHEDULE':
      targetId = webCourseResourceId(input.scheduleId);
      courseId = webCourseResourceId(input.courseId);
      break;
  }
  if (payload !== undefined) encodeSavedPlaceCourseJson(payload, 'request');
  const expectedRevision = 'expectedRevision' in input ? input.expectedRevision : null;
  const expectedLinkedScheduleCount =
    'expectedLinkedScheduleCount' in input ? input.expectedLinkedScheduleCount : null;
  return Object.freeze({
    action,
    method,
    path:
      (action.endsWith('COURSE')
        ? '/api/v1/saved-place-courses'
        : '/api/v1/saved-place-schedules') + (targetId === null ? '' : '/' + targetId),
    body: payload === undefined ? undefined : JSON.stringify(payload),
    headers: Object.freeze(
      buildSavedPlaceCourseMutationHeaders(action, {
        key,
        expectedRevision,
        expectedLinkedScheduleCount,
      }),
    ),
    targetId,
    courseId,
    expectedRevision,
    expectedLinkedScheduleCount,
  });
}

export type WebCourseMutationResult = WebCourseRequestResult<SavedPlaceCourseMutationReceipt>;
