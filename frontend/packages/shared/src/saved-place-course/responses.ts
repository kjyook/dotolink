import {
  SAVED_PLACE_COURSE_SCHEMAS as S, SAVED_PLACE_COURSE_TIME_ZONE as ZONE,
  SAVED_PLACE_COURSE_MUTATION_STATUS, SAVED_PLACE_COURSE_PROBLEM_STATUS,
  SAVED_PLACE_COURSE_PROBLEM_TYPE, SAVED_PLACE_COURSE_PROBLEM_TITLE,
  type SavedPlaceCourseDetail, type SavedPlaceCourseList, type SavedPlaceCourseListRow,
  type SavedPlaceCourseMutationAction, type SavedPlaceCourseMutationReceipt,
  type SavedPlaceCoursePage, type SavedPlaceCoursePlace, type SavedPlaceCourseStop,
  type SavedPlaceCourseThumbnail, type SavedPlaceCourseProblem, type SavedPlaceCourseProblemCode,
  type SavedPlaceScheduleDetail, type SavedPlaceScheduleList, type SavedPlaceScheduleCalendar,
} from "./types";
import { audit, boolean, boundedText, date, fail, integer, list, literal, name, nullableText, record, time, timestamp, unique, uuid, weekDates } from "./validation";
import { opaqueSavedPlaceCourseCursor } from "./requests";
import { decodeSavedPlaceCourseJson } from "./json";

const canonicalName = (value: unknown): string => {
  const normalized = name(value);
  if (normalized !== value) return fail("Response name is not normalized");
  return normalized;
};
export const parseSavedPlaceCourseThumbnail = (value: unknown): SavedPlaceCourseThumbnail | null => {
  if (value === null) return null;
  const input = record(value, ["kind", "url"]);
  const url = boundedText(input.url, 4096);
  // Match the persisted library preview reader, including its Meta CDN allowlist.
  if (/[\u0000-\u001f\u007f-\u009f\p{Z}"<>\\^\x60{|}\[\]]/u.test(url) || /%(?![0-9A-Fa-f]{2})/.test(url)) return fail("Invalid preview URL");
  const match = /^https:\/\/([^/?#:]+)(?::443)?\/[^#]*(?:\?[^#]*)?$/i.exec(url);
  const host = (match?.[1] ?? "").toLowerCase();
  if (!match || !(host === "cdninstagram.com" || host.endsWith(".cdninstagram.com") || host === "fbcdn.net" || host.endsWith(".fbcdn.net")) || host.includes("@")) return fail("Expected a persisted Meta preview URL");
  return { kind: literal(input.kind, "SOURCE_PREVIEW"), url };
};
export const parseSavedPlaceCoursePlace = (value: unknown): SavedPlaceCoursePlace => {
  const input = record(value, ["displayName", "address", "category", "thumbnail"]);
  const rawAddress = record(input.address, ["kind", "displayLabel"], ["road", "lot"]);
  let address: SavedPlaceCoursePlace["address"];
  if (rawAddress.kind === "USER_CONFIRMED") {
    const value = record(input.address, ["kind", "displayLabel"]);
    address = { kind: "USER_CONFIRMED", displayLabel: boundedText(value.displayLabel, 1024) };
  } else {
    const value = record(input.address, ["kind", "displayLabel", "road", "lot"]);
    const road = nullableText(value.road, 1024), lot = nullableText(value.lot, 1024), displayLabel = nullableText(value.displayLabel, 1024);
    if (displayLabel !== (road ?? lot)) return fail("Address fallback is inconsistent");
    address = { kind: literal(value.kind, "KAKAO"), displayLabel, road, lot };
  }
  const rawCategory = record(input.category, ["displayLabel", "name", "groupCode", "groupName"]);
  const category = {
    displayLabel: nullableText(rawCategory.displayLabel, 1024), name: nullableText(rawCategory.name, 1024),
    groupCode: nullableText(rawCategory.groupCode, 64), groupName: nullableText(rawCategory.groupName, 256),
  };
  if (category.displayLabel !== (category.groupName ?? category.name)) return fail("Category fallback is inconsistent");
  const photo = parseSavedPlaceCourseThumbnail(input.thumbnail);
  if (address.kind === "USER_CONFIRMED" && (photo !== null || Object.values(category).some(value => value !== null))) return fail("Personal place has provider projection");
  return { displayName: boundedText(input.displayName, 1024), address, category, thumbnail: photo };
};
const stop = (value: unknown, index: number): SavedPlaceCourseStop => {
  const input = record(value, ["ordinal", "cardId", "availability", "place"]);
  const ordinal = literal(integer(input.ordinal, 0, 9), index), cardId = uuid(input.cardId);
  if (input.availability === "REMOVED") return { ordinal, cardId, availability: "REMOVED", place: literal(input.place, null) };
  return { ordinal, cardId, availability: literal(input.availability, "ACTIVE"), place: parseSavedPlaceCoursePlace(input.place) };
};
export const parseSavedPlaceCourseDetail = (value: unknown, expectedCourseId?: string): SavedPlaceCourseDetail => {
  const input = record(value, ["schemaVersion", "courseId", "name", "revision", "stops", "linkedScheduleCount", "canSchedule", "createdAt", "updatedAt"]);
  const courseId = uuid(input.courseId), stops = list(input.stops, 1, 10).map(stop);
  unique(stops.map(stop => stop.cardId));
  if (expectedCourseId !== undefined) literal(courseId, uuid(expectedCourseId));
  return {
    schemaVersion: literal(input.schemaVersion, S.course), courseId, name: canonicalName(input.name), revision: integer(input.revision, 1),
    stops, linkedScheduleCount: integer(input.linkedScheduleCount), canSchedule: literal(input.canSchedule, stops.every(stop => stop.availability === "ACTIVE")),
    ...audit(input.createdAt, input.updatedAt),
  };
};
const page = (value: unknown, itemCount: number): SavedPlaceCoursePage => {
  const input = record(value, ["limit", "nextCursor"]);
  const limit = integer(input.limit, 1, 50);
  const nextCursor = input.nextCursor === null ? null : opaqueSavedPlaceCourseCursor(input.nextCursor);
  if (itemCount > limit || nextCursor !== null && itemCount !== limit) return fail("Page bounds are inconsistent");
  return { limit, nextCursor };
};
const courseRow = (value: unknown, readThumbnail = parseSavedPlaceCourseThumbnail): SavedPlaceCourseListRow => {
  const input = record(value, ["courseId", "name", "revision", "stopCount", "hasRemovedStops", "linkedScheduleCount", "representativeThumbnail", "updatedAt"]);
  return {
    courseId: uuid(input.courseId), name: canonicalName(input.name), revision: integer(input.revision, 1), stopCount: integer(input.stopCount, 1, 10),
    hasRemovedStops: boolean(input.hasRemovedStops), linkedScheduleCount: integer(input.linkedScheduleCount),
    representativeThumbnail: readThumbnail(input.representativeThumbnail), updatedAt: timestamp(input.updatedAt),
  };
};
export const parseSavedPlaceCourseList = (value: unknown): SavedPlaceCourseList =>
  readCourses(value, courseRow);
export const readSavedPlaceCourseList = <Source>(value: unknown, read: (value: unknown) => {
  fields: unknown; parseThumbnail: typeof parseSavedPlaceCourseThumbnail; source: Source;
}) => readCourses(value, value => {
  const row = read(value);
  return {...courseRow(row.fields, row.parseThumbnail), representativeSource: row.source};
});
function readCourses<Row extends SavedPlaceCourseListRow>(value: unknown, read: (value: unknown) => Row) {
  const input = record(value, ["schemaVersion", "items", "page"]);
  const items = list(input.items, 0, 50).map(value => read(value));
  unique(items.map(item => item.courseId));
  items.forEach((item, index) => {
    const previous = items[index - 1];
    if (previous && (previous.updatedAt < item.updatedAt || previous.updatedAt === item.updatedAt && previous.courseId <= item.courseId)) fail("Courses are not in keyset order");
  });
  return { schemaVersion: literal(input.schemaVersion, S.courses), items, page: page(input.page, items.length) };
};
export const parseSavedPlaceScheduleDetail = (value: unknown, expectedScheduleId?: string): SavedPlaceScheduleDetail => {
  const input = record(value, ["schemaVersion", "scheduleId", "revision", "plannedForDate", "startTime", "timeZone", "course", "createdAt", "updatedAt"]);
  const scheduleId = uuid(input.scheduleId);
  if (expectedScheduleId !== undefined) literal(scheduleId, uuid(expectedScheduleId));
  return {
    schemaVersion: literal(input.schemaVersion, S.schedule), scheduleId, revision: integer(input.revision, 1), plannedForDate: date(input.plannedForDate),
    startTime: time(input.startTime), timeZone: literal(input.timeZone, ZONE), course: parseSavedPlaceCourseDetail(input.course), ...audit(input.createdAt, input.updatedAt),
  };
};
export const compareSavedPlaceScheduleOrder = (left: Pick<SavedPlaceScheduleDetail, "startTime" | "scheduleId">, right: Pick<SavedPlaceScheduleDetail, "startTime" | "scheduleId">): number => {
  if (left.startTime === null && right.startTime !== null) return 1;
  if (left.startTime !== null && right.startTime === null) return -1;
  if (left.startTime !== right.startTime) return left.startTime! < right.startTime! ? -1 : 1;
  return left.scheduleId < right.scheduleId ? -1 : left.scheduleId > right.scheduleId ? 1 : 0;
};
export const parseSavedPlaceScheduleList = (value: unknown): SavedPlaceScheduleList => {
  const input = record(value, ["schemaVersion", "plannedForDate", "timeZone", "items", "page"]);
  const plannedForDate = date(input.plannedForDate), items = list(input.items, 0, 50).map(value => parseSavedPlaceScheduleDetail(value));
  unique(items.map(item => item.scheduleId));
  items.forEach((item, index) => {
    literal(item.plannedForDate, plannedForDate);
    const previous = items[index - 1];
    if (previous && compareSavedPlaceScheduleOrder(previous, item) >= 0) fail("Schedules are not in keyset order");
  });
  return { schemaVersion: literal(input.schemaVersion, S.schedules), plannedForDate, timeZone: literal(input.timeZone, ZONE), items, page: page(input.page, items.length) };
};
export const parseSavedPlaceScheduleCalendar = (value: unknown): SavedPlaceScheduleCalendar => {
  const input = record(value, ["schemaVersion", "timeZone", "weekStart", "days"]);
  const dates = weekDates(input.weekStart);
  const days = list(input.days, 7, 7).map((value, index) => {
    const day = record(value, ["date", "scheduleCount"]);
    return { date: literal(date(day.date), dates[index]!), scheduleCount: integer(day.scheduleCount) };
  });
  return { schemaVersion: literal(input.schemaVersion, S.calendar), timeZone: literal(input.timeZone, ZONE), weekStart: dates[0]!, days };
};
export type SavedPlaceCourseReceiptExpectation = {
  readonly action?: SavedPlaceCourseMutationAction; readonly targetId?: string;
  readonly courseId?: string; readonly status?: number;
};
export const parseSavedPlaceCourseMutationReceipt = (value: unknown, expected: SavedPlaceCourseReceiptExpectation = {}): SavedPlaceCourseMutationReceipt => {
  const input = record(value, ["schemaVersion", "action", "result"]);
  const schemaVersion = literal(input.schemaVersion, S.mutation);
  if (typeof input.action !== "string" || !Object.hasOwn(SAVED_PLACE_COURSE_MUTATION_STATUS, input.action)) return fail("Unknown receipt action");
  const action = input.action as SavedPlaceCourseMutationAction;
  if (expected.action !== undefined) literal(action, expected.action);
  if (expected.status !== undefined) literal(expected.status, SAVED_PLACE_COURSE_MUTATION_STATUS[action]);
  const fields = action === "DELETE_COURSE" ? ["courseId", "deletedScheduleCount"] : action === "DELETE_SCHEDULE" ? ["courseId", "scheduleId"] : action.endsWith("COURSE") ? ["courseId", "revision"] : ["courseId", "scheduleId", "revision"];
  const result = record(input.result, fields), courseId = uuid(result.courseId);
  if (expected.courseId !== undefined) literal(courseId, uuid(expected.courseId));
  if (expected.targetId !== undefined) {
    if (action.startsWith("CREATE_")) return fail("Create receipt has no target ID");
    literal(action.endsWith("COURSE") ? courseId : uuid(result.scheduleId), uuid(expected.targetId));
  }
  switch (action) {
    case "CREATE_COURSE": return { schemaVersion, action, result: { courseId, revision: literal(result.revision, 1) } };
    case "UPDATE_COURSE": return { schemaVersion, action, result: { courseId, revision: integer(result.revision, 1) } };
    case "DELETE_COURSE": return { schemaVersion, action, result: { courseId, deletedScheduleCount: integer(result.deletedScheduleCount) } };
    case "CREATE_SCHEDULE": return { schemaVersion, action, result: { courseId, scheduleId: uuid(result.scheduleId), revision: literal(result.revision, 1) } };
    case "UPDATE_SCHEDULE": return { schemaVersion, action, result: { courseId, scheduleId: uuid(result.scheduleId), revision: integer(result.revision, 1) } };
    case "DELETE_SCHEDULE": return { schemaVersion, action, result: { courseId, scheduleId: uuid(result.scheduleId) } };
  }
};
export const parseSavedPlaceCourseProblem = (value: unknown): SavedPlaceCourseProblem => {
  const input = record(value, ["type", "title", "status", "code", "retryable"]);
  if (typeof input.code !== "string" || !Object.hasOwn(SAVED_PLACE_COURSE_PROBLEM_STATUS, input.code)) return fail("Unknown feature problem code");
  const code = input.code as SavedPlaceCourseProblemCode;
  return { type: literal(input.type, SAVED_PLACE_COURSE_PROBLEM_TYPE), title: literal(input.title, SAVED_PLACE_COURSE_PROBLEM_TITLE), status: literal(input.status, SAVED_PLACE_COURSE_PROBLEM_STATUS[code]), code, retryable: literal(input.retryable, code === "COURSE_TEMPORARILY_UNAVAILABLE") };
};
export const decodeSavedPlaceCourseDetail = (input: Uint8Array | string, courseId?: string) => parseSavedPlaceCourseDetail(decodeSavedPlaceCourseJson(input, "success"), courseId);
export const decodeSavedPlaceCourseList = (input: Uint8Array | string) => parseSavedPlaceCourseList(decodeSavedPlaceCourseJson(input, "success"));
export const decodeSavedPlaceScheduleDetail = (input: Uint8Array | string, scheduleId?: string) => parseSavedPlaceScheduleDetail(decodeSavedPlaceCourseJson(input, "success"), scheduleId);
export const decodeSavedPlaceScheduleList = (input: Uint8Array | string) => parseSavedPlaceScheduleList(decodeSavedPlaceCourseJson(input, "success"));
export const decodeSavedPlaceScheduleCalendar = (input: Uint8Array | string) => parseSavedPlaceScheduleCalendar(decodeSavedPlaceCourseJson(input, "calendar"));
export const decodeSavedPlaceCourseMutationReceipt = (input: Uint8Array | string, expected?: SavedPlaceCourseReceiptExpectation) => parseSavedPlaceCourseMutationReceipt(decodeSavedPlaceCourseJson(input, "receipt"), expected);
export const decodeSavedPlaceCourseProblem = (input: Uint8Array | string) => parseSavedPlaceCourseProblem(decodeSavedPlaceCourseJson(input, "problem"));
