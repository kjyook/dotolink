import { parseLegacyNeutralSavedPlaceCard, type LegacyNeutralSavedPlaceCard } from "../saved-place-card/neutral";
import { audit, date, fail, integer, list, literal, name, record, time, unique, uuid } from "./validation";
import { decodeSavedPlaceCourseJson, encodeSavedPlaceCourseJson } from "./json";
import { buildSavedPlaceCourseMutationHeaders, opaqueSavedPlaceCourseCursor, parseSavedPlaceCourseWriteRequest,
  parseSavedPlaceScheduleCreateRequest, parseSavedPlaceScheduleUpdateRequest, parseSavedPlaceCourseListQuery, parseSavedPlaceScheduleListQuery, parseSavedPlaceScheduleCalendarQuery } from "./requests";
import { parseSavedPlaceCourseList, parseSavedPlaceCourseMutationReceipt, parseSavedPlaceCoursePlace, parseSavedPlaceCourseProblem,
  parseSavedPlaceCourseThumbnail, parseSavedPlaceScheduleCalendar, compareSavedPlaceScheduleOrder,
  type SavedPlaceCourseReceiptExpectation } from "./responses";
import { SAVED_PLACE_COURSE_SCHEMAS as S, SAVED_PLACE_COURSE_TIME_ZONE as ZONE,
  type SavedPlaceCourseList, type SavedPlaceCourseMutationReceipt, type SavedPlaceCoursePlace,
  type SavedPlaceCourseThumbnail, type SavedPlaceScheduleCalendar,
  type SavedPlaceCourseMutationAction, type SavedPlaceCourseMutationMetadata } from "./types";

export const LEGACY_NEUTRAL_COURSE_SCHEMA = "saved-place-course.neutral.v1" as const;
export const LEGACY_NEUTRAL_COURSE_HEADERS = { "X-PinPop-Place-Contract": "neutral-v1" } as const;
type Envelope = { readonly schemaVersion: typeof LEGACY_NEUTRAL_COURSE_SCHEMA; readonly dataEpoch: string };
export type LegacyNeutralCoursePlace = (LegacyNeutralSavedPlaceCard & { readonly thumbnail: SavedPlaceCourseThumbnail | null })
  | (SavedPlaceCoursePlace & { readonly origin: "USER_CONFIRMED"; readonly providerCategoryRaw: null; readonly libraryCategory: "OTHER"; readonly displayCategoryLabel: "기타" });
export type LegacyNeutralCourseStop = { readonly ordinal: number; readonly cardId: string } & (
  { readonly availability: "ACTIVE"; readonly place: LegacyNeutralCoursePlace } | { readonly availability: "REMOVED"; readonly place: null });
export type LegacyNeutralCourseDetail = Envelope & {
  readonly courseId: string; readonly name: string; readonly revision: number; readonly stops: readonly LegacyNeutralCourseStop[];
  readonly linkedScheduleCount: number; readonly canSchedule: boolean; readonly createdAt: string; readonly updatedAt: string;
};
export type LegacyNeutralScheduleDetail = Envelope & {
  readonly scheduleId: string; readonly revision: number; readonly plannedForDate: string; readonly startTime: string | null;
  readonly timeZone: typeof ZONE; readonly course: LegacyNeutralCourseDetail; readonly createdAt: string; readonly updatedAt: string;
};
const envelope = (input: Record<string, unknown>, expectedEpoch?: string): Envelope => {
  const dataEpoch = uuid(input.dataEpoch);
  if (expectedEpoch !== undefined) literal(dataEpoch, uuid(expectedEpoch));
  return { schemaVersion: literal(input.schemaVersion, LEGACY_NEUTRAL_COURSE_SCHEMA), dataEpoch };
};
const place = (value: unknown, cardId: string, epoch: string): LegacyNeutralCoursePlace => {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return fail("Expected a course place");
  if (Reflect.get(value, "origin") === "NAVER") {
    const { thumbnail, ...core } = value as Record<string, unknown>;
    const parsed = parseLegacyNeutralSavedPlaceCard(core);
    literal(parsed.cardId, cardId); literal(parsed.dataEpoch, epoch);
    return { ...parsed, thumbnail: parseSavedPlaceCourseThumbnail(thumbnail) };
  }
  const input = record(value, ["displayName", "address", "category", "thumbnail", "origin", "providerCategoryRaw", "libraryCategory", "displayCategoryLabel"]);
  const parsed = parseSavedPlaceCoursePlace({ displayName: input.displayName, address: input.address, category: input.category, thumbnail: input.thumbnail });
  if (parsed.address.kind !== "USER_CONFIRMED") return fail("Personal course place has provider projection");
  return { ...parsed, origin: literal(input.origin, "USER_CONFIRMED"), providerCategoryRaw: literal(input.providerCategoryRaw, null), libraryCategory: literal(input.libraryCategory, "OTHER"), displayCategoryLabel: literal(input.displayCategoryLabel, "기타") };
};
export const parseLegacyNeutralCourseDetail = (value: unknown, expectedEpoch?: string, expectedCourseId?: string): LegacyNeutralCourseDetail => {
  const input = record(value, ["schemaVersion", "dataEpoch", "courseId", "name", "revision", "stops", "linkedScheduleCount", "canSchedule", "createdAt", "updatedAt"]);
  const context = envelope(input, expectedEpoch), courseId = uuid(input.courseId), normalized = name(input.name);
  literal(normalized, input.name as string);
  if (expectedCourseId !== undefined) literal(courseId, uuid(expectedCourseId));
  const stops = list(input.stops, 1, 10).map((value, index): LegacyNeutralCourseStop => {
    const stop = record(value, ["ordinal", "cardId", "availability", "place"]);
    const ordinal = literal(integer(stop.ordinal, 0, 9), index), cardId = uuid(stop.cardId);
    if (stop.availability === "REMOVED") return { ordinal, cardId, availability: "REMOVED", place: literal(stop.place, null) };
    return { ordinal, cardId, availability: literal(stop.availability, "ACTIVE"), place: place(stop.place, cardId, context.dataEpoch) };
  });
  unique(stops.map(stop => stop.cardId));
  return { ...context, courseId, name: normalized, revision: integer(input.revision, 1), stops,
    linkedScheduleCount: integer(input.linkedScheduleCount), canSchedule: literal(input.canSchedule, stops.every(stop => stop.availability === "ACTIVE")), ...audit(input.createdAt, input.updatedAt) };
};
export const parseLegacyNeutralCourseList = (value: unknown, expectedEpoch?: string): Omit<SavedPlaceCourseList, "schemaVersion"> & Envelope => {
  const input = record(value, ["schemaVersion", "dataEpoch", "items", "page"]), context = envelope(input, expectedEpoch);
  const parsed = parseSavedPlaceCourseList({ schemaVersion: S.courses, items: input.items, page: input.page });
  return { ...parsed, ...context };
};
export const parseLegacyNeutralScheduleDetail = (value: unknown, expectedEpoch?: string, expectedScheduleId?: string): LegacyNeutralScheduleDetail => {
  const input = record(value, ["schemaVersion", "dataEpoch", "scheduleId", "revision", "plannedForDate", "startTime", "timeZone", "course", "createdAt", "updatedAt"]);
  const context = envelope(input, expectedEpoch), scheduleId = uuid(input.scheduleId);
  if (expectedScheduleId !== undefined) literal(scheduleId, uuid(expectedScheduleId));
  return { ...context, scheduleId, revision: integer(input.revision, 1), plannedForDate: date(input.plannedForDate), startTime: time(input.startTime),
    timeZone: literal(input.timeZone, ZONE), course: parseLegacyNeutralCourseDetail(input.course, context.dataEpoch), ...audit(input.createdAt, input.updatedAt) };
};
export const parseLegacyNeutralScheduleList = (value: unknown, expectedEpoch?: string) => {
  const input = record(value, ["schemaVersion", "dataEpoch", "plannedForDate", "timeZone", "items", "page"]), context = envelope(input, expectedEpoch);
  const plannedForDate = date(input.plannedForDate), items = list(input.items, 0, 50).map(value => parseLegacyNeutralScheduleDetail(value, context.dataEpoch));
  unique(items.map(item => item.scheduleId));
  items.forEach((item, index) => { literal(item.plannedForDate, plannedForDate); const previous = items[index - 1]; if (previous && compareSavedPlaceScheduleOrder(previous, item) >= 0) fail("Schedules are not in keyset order"); });
  const page = record(input.page, ["limit", "nextCursor"]), limit = integer(page.limit, 1, 50);
  const nextCursor = page.nextCursor === null ? null : opaqueSavedPlaceCourseCursor(page.nextCursor);
  if (items.length > limit || nextCursor !== null && items.length !== limit) return fail("Page bounds are inconsistent");
  return { ...context, plannedForDate, timeZone: literal(input.timeZone, ZONE), items, page: { limit, nextCursor } };
};
export const parseLegacyNeutralScheduleCalendar = (value: unknown, expectedEpoch?: string): Omit<SavedPlaceScheduleCalendar, "schemaVersion"> & Envelope => {
  const input = record(value, ["schemaVersion", "dataEpoch", "timeZone", "weekStart", "days"]), context = envelope(input, expectedEpoch);
  return { ...parseSavedPlaceScheduleCalendar({ schemaVersion: S.calendar, timeZone: input.timeZone, weekStart: input.weekStart, days: input.days }), ...context };
};
export type LegacyNeutralCourseReceipt = SavedPlaceCourseMutationReceipt extends infer R ? R extends SavedPlaceCourseMutationReceipt ? Omit<R, "schemaVersion"> & Envelope : never : never;
export const parseLegacyNeutralCourseMutationReceipt = (value: unknown, expectedEpoch?: string, expected?: SavedPlaceCourseReceiptExpectation): LegacyNeutralCourseReceipt => {
  const input = record(value, ["schemaVersion", "dataEpoch", "action", "result"]), context = envelope(input, expectedEpoch);
  return { ...parseSavedPlaceCourseMutationReceipt({ schemaVersion: S.mutation, action: input.action, result: input.result }, expected), ...context };
};
const PROBLEMS = { PLACE_CONTRACT_REQUIRED: 409, PLACE_DATA_EPOCH_EXPIRED: 410, PLACE_CAPABILITY_UNAVAILABLE: 503 } as const;
export const parseLegacyNeutralCourseProblem = (value: unknown) => {
  const input = record(value, ["type", "title", "status", "code", "retryable"]);
  if (typeof input.code !== "string" || !Object.hasOwn(PROBLEMS, input.code)) return parseSavedPlaceCourseProblem(input);
  const code = input.code as keyof typeof PROBLEMS;
  return { type: literal(input.type, "https://pinpop.example/problems/saved-place-course"), title: literal(input.title, "Saved place course request failed"), code, status: literal(input.status, PROBLEMS[code]), retryable: literal(input.retryable, false) };
};
export const decodeLegacyNeutralCourseDetail = (bytes: Uint8Array | string, epoch?: string, id?: string) => parseLegacyNeutralCourseDetail(decodeSavedPlaceCourseJson(bytes, "success"), epoch, id);
export const decodeLegacyNeutralCourseList = (bytes: Uint8Array | string, epoch?: string) => parseLegacyNeutralCourseList(decodeSavedPlaceCourseJson(bytes, "success"), epoch);
export const decodeLegacyNeutralScheduleDetail = (bytes: Uint8Array | string, epoch?: string, id?: string) => parseLegacyNeutralScheduleDetail(decodeSavedPlaceCourseJson(bytes, "success"), epoch, id);
export const decodeLegacyNeutralScheduleList = (bytes: Uint8Array | string, epoch?: string) => parseLegacyNeutralScheduleList(decodeSavedPlaceCourseJson(bytes, "success"), epoch);
export const decodeLegacyNeutralScheduleCalendar = (bytes: Uint8Array | string, epoch?: string) => parseLegacyNeutralScheduleCalendar(decodeSavedPlaceCourseJson(bytes, "calendar"), epoch);
export const decodeLegacyNeutralCourseMutationReceipt = (bytes: Uint8Array | string, epoch?: string, expected?: SavedPlaceCourseReceiptExpectation) => parseLegacyNeutralCourseMutationReceipt(decodeSavedPlaceCourseJson(bytes, "receipt"), epoch, expected);
export const buildLegacyNeutralCourseMutationRequest = (action: SavedPlaceCourseMutationAction, input: unknown, metadata: SavedPlaceCourseMutationMetadata, targetId?: string) => {
  const headers: Record<string, string> = { ...buildSavedPlaceCourseMutationHeaders(action, metadata), ...LEGACY_NEUTRAL_COURSE_HEADERS };
  const create = action.startsWith("CREATE_"), remove = action.startsWith("DELETE_"), course = action.endsWith("COURSE");
  if (create ? targetId !== undefined : targetId === undefined) return fail("Invalid mutation target");
  const path = (course ? "/api/v1/saved-place-courses" : "/api/v1/saved-place-schedules") + (targetId === undefined ? "" : "/" + uuid(targetId));
  let body: Uint8Array | undefined;
  if (remove) { if (input !== undefined) return fail("Delete has no body"); }
  else body = encodeSavedPlaceCourseJson(course ? parseSavedPlaceCourseWriteRequest(input) : create ? parseSavedPlaceScheduleCreateRequest(input) : parseSavedPlaceScheduleUpdateRequest(input), "request");
  if (body !== undefined) headers["Content-Type"] = "application/json";
  return { path, method: remove ? "DELETE" as const : create ? "POST" as const : "PUT" as const, headers, ...(body === undefined ? {} : { body }) };
};

export const buildLegacyNeutralCourseReadRequest = (kind: "COURSE" | "COURSES" | "SCHEDULE" | "SCHEDULES" | "CALENDAR", input: unknown) => {
  let path: string;
  const query = (fields: Record<string, unknown>) => Object.entries(fields).filter(([, value]) => value !== null).map(([key, value]) => encodeURIComponent(key) + "=" + encodeURIComponent(String(value))).join("&");
  switch (kind) {
    case "COURSE": path = "/api/v1/saved-place-courses/" + uuid(input); break;
    case "SCHEDULE": path = "/api/v1/saved-place-schedules/" + uuid(input); break;
    case "COURSES": path = "/api/v1/saved-place-courses?" + query(parseSavedPlaceCourseListQuery(input)); break;
    case "SCHEDULES": path = "/api/v1/saved-place-schedules?" + query(parseSavedPlaceScheduleListQuery(input)); break;
    case "CALENDAR": path = "/api/v1/saved-place-schedules/calendar?" + query(parseSavedPlaceScheduleCalendarQuery(input)); break;
    default: return fail("Unknown course read");
  }
  return { path, method: "GET" as const, headers: LEGACY_NEUTRAL_COURSE_HEADERS };
};
