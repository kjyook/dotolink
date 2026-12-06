import { SAVED_PLACE_COURSE_MUTATION_STATUS } from "./types";
import type {
  SavedPlaceCourseMutationAction, SavedPlaceCourseMutationMetadata,
  SavedPlaceCourseWriteRequest, SavedPlaceScheduleCreateRequest, SavedPlaceScheduleUpdateRequest,
} from "./types";
import { decimal, fail, integer, key, list, name, record, time, date, unique, uuid, utf8, weekDates } from "./validation";

export const parseSavedPlaceCourseWriteRequest = (value: unknown): SavedPlaceCourseWriteRequest => {
  const input = record(value, ["name", "cardIds"]);
  const cardIds = list(input.cardIds, 1, 10).map(uuid);
  unique(cardIds);
  return { name: name(input.name), cardIds };
};
export const parseSavedPlaceScheduleCreateRequest = (value: unknown): SavedPlaceScheduleCreateRequest => {
  const input = record(value, ["courseId", "expectedCourseRevision", "plannedForDate"], ["startTime"]);
  return {
    courseId: uuid(input.courseId), expectedCourseRevision: integer(input.expectedCourseRevision, 1),
    plannedForDate: date(input.plannedForDate), startTime: Object.hasOwn(input, "startTime") ? time(input.startTime) : null,
  };
};
export const parseSavedPlaceScheduleUpdateRequest = (value: unknown): SavedPlaceScheduleUpdateRequest => {
  const input = record(value, ["plannedForDate"], ["startTime"]);
  return { plannedForDate: date(input.plannedForDate), startTime: Object.hasOwn(input, "startTime") ? time(input.startTime) : null };
};
const KEY = "idempotency-key", REVISION = "x-pinpop-expected-revision", COUNT = "x-pinpop-expected-linked-schedule-count";
export const parseSavedPlaceCourseMutationHeaders = (
  action: SavedPlaceCourseMutationAction | null,
  headers: readonly (readonly [string, string])[],
): SavedPlaceCourseMutationMetadata | null => {
  if (action !== null && !Object.hasOwn(SAVED_PLACE_COURSE_MUTATION_STATUS, action)) return fail("Unknown mutation action");
  const hasRevision = action !== null && (action.startsWith("UPDATE_") || action.startsWith("DELETE_"));
  const allowed = action === null ? [] : [KEY, ...(hasRevision ? [REVISION] : []), ...(action === "DELETE_COURSE" ? [COUNT] : [])];
  const values = new Map<string, string>();
  for (const [name, value] of headers) {
    if (typeof name !== "string" || typeof value !== "string") return fail("Invalid header entry");
    const lower = name.toLowerCase();
    if (![KEY, REVISION, COUNT, "if-match"].includes(lower)) continue;
    if (!allowed.includes(lower) || values.has(lower) || value === "" || value !== value.trim() || value.includes(",")) return fail("Invalid mutation header");
    values.set(lower, value);
  }
  if (action === null) return null;
  const requestKey = values.get(KEY);
  if (requestKey === undefined) return fail("Request key is required");
  const required = (header: string): string => {
    const value = values.get(header);
    if (value === undefined) return fail("Concurrency precondition is required", "COURSE_PRECONDITION_REQUIRED");
    return value;
  };
  return {
    key: key(requestKey), expectedRevision: hasRevision ? decimal(required(REVISION), 1) : null,
    expectedLinkedScheduleCount: action === "DELETE_COURSE" ? decimal(required(COUNT)) : null,
  };
};
export const buildSavedPlaceCourseMutationHeaders = (
  action: SavedPlaceCourseMutationAction,
  metadata: SavedPlaceCourseMutationMetadata,
): Readonly<Record<string, string>> => {
  record(metadata, ["key", "expectedRevision", "expectedLinkedScheduleCount"]);
  const result: Record<string, string> = { "Idempotency-Key": key(metadata.key) };
  if (metadata.expectedRevision !== null) result["X-PinPop-Expected-Revision"] = String(integer(metadata.expectedRevision, 1));
  if (metadata.expectedLinkedScheduleCount !== null) result["X-PinPop-Expected-Linked-Schedule-Count"] = String(integer(metadata.expectedLinkedScheduleCount));
  parseSavedPlaceCourseMutationHeaders(action, Object.entries(result));
  return result;
};
// The client treats a cursor as opaque; payload validation belongs to the owner-scoped server.
export const opaqueSavedPlaceCourseCursor = (value: unknown): string => {
  if (typeof value !== "string" || value.length > 1024 || !/^[A-Za-z0-9_-]+$/.test(value) || value.length % 4 === 1) return fail("Invalid cursor", "COURSE_CURSOR_INVALID");
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
  const tail = alphabet.indexOf(value.at(-1)!);
  if (value.length % 4 === 2 && (tail & 15) !== 0 || value.length % 4 === 3 && (tail & 3) !== 0) return fail("Noncanonical cursor", "COURSE_CURSOR_INVALID");
  return value;
};
export const parseSavedPlaceCourseRawQuery = (raw: string): Readonly<Record<string, string>> => {
  if (utf8(raw).length > 2048) return fail("Query exceeds its byte bound");
  if (raw === "") return {};
  const output: Record<string, string> = Object.create(null) as Record<string, string>;
  for (const pair of raw.split("&")) {
    const separator = pair.indexOf("=");
    if (separator <= 0) return fail("Invalid query pair");
    let name: string, value: string;
    try {
      name = decodeURIComponent(pair.slice(0, separator).replace(/\+/g, " "));
      value = decodeURIComponent(pair.slice(separator + 1).replace(/\+/g, " "));
    } catch { return fail("Invalid query encoding"); }
    if (name === "" || value === "" || Object.hasOwn(output, name)) return fail("Empty or duplicate query field");
    output[name] = value;
  }
  return output;
};
const pagination = (input: Record<string, unknown>) => ({
  cursor: Object.hasOwn(input, "cursor") ? opaqueSavedPlaceCourseCursor(input.cursor) : null,
  limit: Object.hasOwn(input, "limit") ? decimal(input.limit, 1, 50) : 20,
});
export const parseSavedPlaceCourseListQuery = (value: unknown) => {
  const input = record(value, [], ["cursor", "limit"]);
  return pagination(input);
};
export const parseSavedPlaceScheduleListQuery = (value: unknown) => {
  const input = record(value, ["plannedForDate"], ["cursor", "limit"]);
  return { plannedForDate: date(input.plannedForDate), ...pagination(input) };
};
export const parseSavedPlaceScheduleCalendarQuery = (value: unknown) => {
  const input = record(value, ["weekStart"]);
  return { weekStart: weekDates(input.weekStart)[0]! };
};
