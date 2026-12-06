export const SAVED_PLACE_COURSE_SCHEMAS = {
  course: "pinpop-saved-place-course.v1",
  courses: "pinpop-saved-place-courses.v1",
  schedule: "pinpop-saved-place-schedule.v1",
  schedules: "pinpop-saved-place-schedules.v1",
  calendar: "pinpop-saved-place-schedule-calendar.v1",
  mutation: "pinpop-saved-place-course-mutation.v1",
} as const;
export const SAVED_PLACE_COURSE_TIME_ZONE = "Asia/Seoul" as const;
export const SAVED_PLACE_COURSE_MAX_BYTES = {
  request: 4096, success: 4 * 1024 * 1024, receipt: 4096, problem: 4096, calendar: 4096,
} as const;
export const SAVED_PLACE_COURSE_PROBLEM_TYPE = "https://pinpop.example/problems/saved-place-course" as const;
export const SAVED_PLACE_COURSE_PROBLEM_TITLE = "Saved place course request failed" as const;
export const SAVED_PLACE_COURSE_PROBLEM_STATUS = {
  COURSE_REQUEST_INVALID: 400, COURSE_CURSOR_INVALID: 400,
  COURSE_REQUEST_TOO_LARGE: 413, COURSE_UNSUPPORTED_MEDIA_TYPE: 415,
  COURSE_SCHEDULE_DATE_INVALID: 422, COURSE_NOT_FOUND: 404,
  COURSE_PRECONDITION_REQUIRED: 428, COURSE_REVISION_CONFLICT: 409,
  COURSE_LINKED_COUNT_CONFLICT: 409, COURSE_REMOVED_PLACE_CONFLICT: 409,
  COURSE_IDEMPOTENCY_CONFLICT: 409, COURSE_LIMIT_EXHAUSTED: 409,
  COURSE_TEMPORARILY_UNAVAILABLE: 503, COURSE_INTERNAL_ERROR: 500,
} as const;
export type SavedPlaceCourseProblemCode = keyof typeof SAVED_PLACE_COURSE_PROBLEM_STATUS;
export type SavedPlaceCourseProblem = {
  readonly type: typeof SAVED_PLACE_COURSE_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_COURSE_PROBLEM_TITLE;
  readonly status: number;
  readonly code: SavedPlaceCourseProblemCode;
  readonly retryable: boolean;
};
export const SAVED_PLACE_COURSE_MUTATION_STATUS = {
  CREATE_COURSE: 201, UPDATE_COURSE: 200, DELETE_COURSE: 200,
  CREATE_SCHEDULE: 201, UPDATE_SCHEDULE: 200, DELETE_SCHEDULE: 200,
} as const;
export type SavedPlaceCourseMutationAction = keyof typeof SAVED_PLACE_COURSE_MUTATION_STATUS;
export type SavedPlaceCourseWriteRequest = {
  readonly name: string; readonly cardIds: readonly string[];
};
export type SavedPlaceScheduleCreateRequest = {
  readonly courseId: string; readonly expectedCourseRevision: number;
  readonly plannedForDate: string; readonly startTime: string | null;
};
export type SavedPlaceScheduleUpdateRequest = {
  readonly plannedForDate: string; readonly startTime: string | null;
};
export type SavedPlaceCourseMutationMetadata = {
  readonly key: string; readonly expectedRevision: number | null;
  readonly expectedLinkedScheduleCount: number | null;
};
export type SavedPlaceCourseAddress =
  | { readonly kind: "KAKAO"; readonly displayLabel: string | null; readonly road: string | null; readonly lot: string | null }
  | { readonly kind: "USER_CONFIRMED"; readonly displayLabel: string };
export type SavedPlaceCourseThumbnail = { readonly kind: "SOURCE_PREVIEW"; readonly url: string };
export type SavedPlaceCoursePlace = {
  readonly displayName: string; readonly address: SavedPlaceCourseAddress;
  readonly category: { readonly displayLabel: string | null; readonly name: string | null; readonly groupCode: string | null; readonly groupName: string | null };
  readonly thumbnail: SavedPlaceCourseThumbnail | null;
};
export type SavedPlaceCourseStop =
  | { readonly ordinal: number; readonly cardId: string; readonly availability: "ACTIVE"; readonly place: SavedPlaceCoursePlace }
  | { readonly ordinal: number; readonly cardId: string; readonly availability: "REMOVED"; readonly place: null };
export type SavedPlaceCourseDetail = {
  readonly schemaVersion: typeof SAVED_PLACE_COURSE_SCHEMAS.course;
  readonly courseId: string; readonly name: string; readonly revision: number;
  readonly stops: readonly SavedPlaceCourseStop[]; readonly linkedScheduleCount: number;
  readonly canSchedule: boolean; readonly createdAt: string; readonly updatedAt: string;
};
export type SavedPlaceCourseListRow = {
  readonly courseId: string; readonly name: string; readonly revision: number;
  readonly stopCount: number; readonly hasRemovedStops: boolean; readonly linkedScheduleCount: number;
  readonly representativeThumbnail: SavedPlaceCourseThumbnail | null; readonly updatedAt: string;
};
export type SavedPlaceCoursePage = { readonly limit: number; readonly nextCursor: string | null };
export type SavedPlaceCourseList = {
  readonly schemaVersion: typeof SAVED_PLACE_COURSE_SCHEMAS.courses;
  readonly items: readonly SavedPlaceCourseListRow[]; readonly page: SavedPlaceCoursePage;
};
export type SavedPlaceScheduleDetail = {
  readonly schemaVersion: typeof SAVED_PLACE_COURSE_SCHEMAS.schedule;
  readonly scheduleId: string; readonly revision: number; readonly plannedForDate: string;
  readonly startTime: string | null; readonly timeZone: typeof SAVED_PLACE_COURSE_TIME_ZONE;
  readonly course: SavedPlaceCourseDetail; readonly createdAt: string; readonly updatedAt: string;
};
export type SavedPlaceScheduleList = {
  readonly schemaVersion: typeof SAVED_PLACE_COURSE_SCHEMAS.schedules;
  readonly plannedForDate: string; readonly timeZone: typeof SAVED_PLACE_COURSE_TIME_ZONE;
  readonly items: readonly SavedPlaceScheduleDetail[]; readonly page: SavedPlaceCoursePage;
};
export type SavedPlaceScheduleCalendar = {
  readonly schemaVersion: typeof SAVED_PLACE_COURSE_SCHEMAS.calendar;
  readonly timeZone: typeof SAVED_PLACE_COURSE_TIME_ZONE; readonly weekStart: string;
  readonly days: readonly { readonly date: string; readonly scheduleCount: number }[];
};
type MutationResults = {
  CREATE_COURSE: { readonly courseId: string; readonly revision: 1 };
  UPDATE_COURSE: { readonly courseId: string; readonly revision: number };
  DELETE_COURSE: { readonly courseId: string; readonly deletedScheduleCount: number };
  CREATE_SCHEDULE: { readonly courseId: string; readonly scheduleId: string; readonly revision: 1 };
  UPDATE_SCHEDULE: { readonly courseId: string; readonly scheduleId: string; readonly revision: number };
  DELETE_SCHEDULE: { readonly courseId: string; readonly scheduleId: string };
};
export type SavedPlaceCourseMutationReceipt = {
  [A in SavedPlaceCourseMutationAction]: {
    readonly schemaVersion: typeof SAVED_PLACE_COURSE_SCHEMAS.mutation;
    readonly action: A; readonly result: MutationResults[A];
  }
}[SavedPlaceCourseMutationAction];
export type SavedPlaceCourseCursor = {
  readonly v: 1; readonly kind: "COURSES"; readonly ownerBinding: string;
  readonly limit: number; readonly updatedAt: string; readonly courseId: string;
};
export type SavedPlaceScheduleCursor = {
  readonly v: 1; readonly kind: "SCHEDULES"; readonly ownerBinding: string;
  readonly limit: number; readonly plannedForDate: string;
  readonly startTime: string | null; readonly scheduleId: string;
};
