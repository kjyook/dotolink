import { buildSavedPlaceCourseMutationHeaders, NEUTRAL_COURSE_HEADERS, parseNeutralScheduleDetail } from "../saved-place-course";
import { date, integer, list, literal, name, record, unique, uuid } from "../saved-place-course/validation";
import { DAY_ITINERARY_MAX_BYTES as CAP, DAY_ITINERARY_SCHEMAS as SCHEMA,
  type DayItineraryDetail, type DayItineraryMutationAction, type DayItineraryMutationMetadata, type DayItineraryMutationReceipt,
  type DayItineraryStop, type DayItineraryWriteRequest } from "./types";
import { boundJson, clockTime, decodeJson, fail, oneOf } from "./validation";
import { inspectDayTimetable } from "./timetable";

function stops(value: unknown): readonly DayItineraryStop[] {
  const result = list(value, 1, 10).map(value => {
    const row = record(value, ["cardId", "arrivalTime", "stayMinutes", "travelMinutesToNext"]);
    return { cardId: uuid(row.cardId), arrivalTime: clockTime(row.arrivalTime), stayMinutes: integer(row.stayMinutes, 1, 1440), travelMinutesToNext: integer(row.travelMinutesToNext, 0, 1440) };
  });
  unique(result.map(stop => stop.cardId));
  if (inspectDayTimetable(result.map(stop => ({ ...stop, candidateId: stop.cardId }))).length > 0) return fail("Invalid saved timetable");
  return result;
}
export function parseDayItineraryWriteRequest(value: unknown): DayItineraryWriteRequest {
  boundJson(value, CAP.mutation);
  const row = record(value, ["name", "plannedForDate", "stops"]);
  return { name: name(row.name), plannedForDate: date(row.plannedForDate), stops: stops(row.stops) };
}
export function buildDayItineraryMutationRequest(action: DayItineraryMutationAction, value: unknown, metadata: DayItineraryMutationMetadata, scheduleId?: string) {
  oneOf(action, ["CREATE_DAY_ITINERARY", "UPDATE_DAY_ITINERARY"]);
  const create = action === "CREATE_DAY_ITINERARY";
  if (create ? scheduleId !== undefined : scheduleId === undefined) return fail("Invalid itinerary mutation target");
  const headers: Readonly<Record<string, string>> = { ...buildSavedPlaceCourseMutationHeaders(create ? "CREATE_SCHEDULE" : "UPDATE_SCHEDULE", { ...metadata, expectedLinkedScheduleCount: null }), ...NEUTRAL_COURSE_HEADERS, "Content-Type": "application/json" };
  return { path: "/api/v1/day-itineraries" + (scheduleId === undefined ? "" : "/" + uuid(scheduleId)), method: create ? "POST" as const : "PUT" as const,
    headers, body: boundJson(parseDayItineraryWriteRequest(value), CAP.mutation) };
}
export type DayItineraryReceiptExpectation = Readonly<{ action?: DayItineraryMutationAction; courseId?: string; scheduleId?: string; revision?: number }>;
export function parseDayItineraryMutationReceipt(value: unknown, expectedEpoch?: string, expected: DayItineraryReceiptExpectation = {}): DayItineraryMutationReceipt {
  boundJson(value, CAP.receipt);
  const row = record(value, ["schemaVersion", "dataEpoch", "action", "result"]), dataEpoch = uuid(row.dataEpoch);
  if (expectedEpoch !== undefined) literal(dataEpoch, uuid(expectedEpoch));
  const action = oneOf(row.action, ["CREATE_DAY_ITINERARY", "UPDATE_DAY_ITINERARY"]);
  const result = record(row.result, ["courseId", "scheduleId", "revision"]);
  const parsed = { courseId: uuid(result.courseId), scheduleId: uuid(result.scheduleId), revision: integer(result.revision, 1) };
  if (action === "CREATE_DAY_ITINERARY") literal(parsed.revision, 1);
  if (action === "UPDATE_DAY_ITINERARY" && parsed.revision < 2) return fail("Invalid updated revision");
  if (expected.action !== undefined) literal(action, expected.action);
  if (expected.courseId !== undefined) literal(parsed.courseId, uuid(expected.courseId));
  if (expected.scheduleId !== undefined) literal(parsed.scheduleId, uuid(expected.scheduleId));
  if (expected.revision !== undefined) literal(parsed.revision, integer(expected.revision, 1));
  return { schemaVersion: literal(row.schemaVersion, SCHEMA.mutation), dataEpoch, action, result: parsed };
}
export function parseDayItineraryDetail(value: unknown, expectedEpoch?: string, expectedScheduleId?: string): DayItineraryDetail {
  boundJson(value, CAP.detail);
  const row = record(value, ["schemaVersion", "kind", "schedule", "timetable"]);
  const schedule = parseNeutralScheduleDetail(row.schedule, expectedEpoch, expectedScheduleId);
  return { schemaVersion: literal(row.schemaVersion, SCHEMA.detail), ...parseDayItineraryKind(row.kind, row.timetable, schedule) };
}
type TimetableOwner = Readonly<{ startTime: string | null; course: Readonly<{ stops: readonly Readonly<{ cardId: string }>[] }> }>;
/** One rule for the detail and list projections: REUSABLE has no timetable, a day timetable mirrors its course. */
export function parseDayItineraryKind<Schedule extends TimetableOwner>(kindValue: unknown, timetableValue: unknown, schedule: Schedule) {
  const kind = oneOf(kindValue, ["REUSABLE", "DAY_ITINERARY"]);
  let timetable: DayItineraryDetail["timetable"] = null;
  if (kind === "REUSABLE") literal(timetableValue, null);
  else {
    const table = record(timetableValue, ["version", "stops"]), parsed = stops(table.stops);
    if (parsed.length !== schedule.course.stops.length || parsed.some((stop, i) => stop.cardId !== schedule.course.stops[i]!.cardId)) return fail("Timetable differs from course order");
    literal(schedule.startTime, parsed[0]!.arrivalTime);
    timetable = { version: literal(table.version, 1), stops: parsed };
  }
  return { kind, schedule, timetable };
}
export const decodeDayItineraryWriteRequest = (input: Uint8Array | string) => parseDayItineraryWriteRequest(decodeJson(input, CAP.mutation));
export const decodeDayItineraryMutationReceipt = (input: Uint8Array | string, epoch?: string, expected?: DayItineraryReceiptExpectation) =>
  parseDayItineraryMutationReceipt(decodeJson(input, CAP.receipt), epoch, expected);
export const decodeDayItineraryDetail = (input: Uint8Array | string, epoch?: string, id?: string) => parseDayItineraryDetail(decodeJson(input, CAP.detail), epoch, id);
export const buildDayItineraryDetailRequest = (scheduleId: string) => ({ path: "/api/v1/saved-place-schedules/" + uuid(scheduleId) + "?projection=day-itinerary-v1", method: "GET" as const, headers: NEUTRAL_COURSE_HEADERS });
