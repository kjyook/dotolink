import { parseNeutralCoordinate, parseNeutralIdentityChoice, parseNeutralLibraryCategory, parsePublicNeutralCandidate } from "../place-resolution";
import { parseCanonicalSaveProof } from "../saved-place-card/parse";
import { mapTimestamp } from "../map-place-search/wire";
import { boolean, date, integer, list, literal, record, time, unique, uuid } from "../saved-place-course/validation";
import { DAY_ITINERARY_MAX_BYTES as CAP, DAY_ITINERARY_SCHEMAS as SCHEMA, DAY_RECOMMENDATION_ISSUE_CODES,
  type DayConfirmedPlace, type DayRecommendationItem, type DayRecommendationRequest, type DayRecommendationResponse,
  type DayRecommendationScope, type DayRecommendationTimetable, type DaySearchContext } from "./types";
import { boundJson, bounded, clockTime, decodeJson, fail, minuteOfDay, nullableMinutes, oneOf } from "./validation";
import { inspectDayTimetable } from "./timetable";

const scopes = ["MY_PLACES", "ALL_PLACES"] as const;
const nullableUuid = (value: unknown) => value === null ? null : uuid(value);
const candidateId = (value: unknown) => bounded(value, 1024, 1024);
function contexts(value: unknown, expectedEpoch?: string): readonly DaySearchContext[] {
  const parsed = list(value, 0, 3).map(value => {
    const row = record(value, ["searchId", "selectionProof", "expiresAt", "dataEpoch"]);
    const dataEpoch = uuid(row.dataEpoch);
    if (expectedEpoch !== undefined) literal(dataEpoch, uuid(expectedEpoch));
    // Inventory purpose, owner, expiry and rights are verified by the existing server selection boundary.
    return { searchId: uuid(row.searchId), selectionProof: parseCanonicalSaveProof(bounded(row.selectionProof, 32768, 32768)), expiresAt: mapTimestamp(row.expiresAt), dataEpoch };
  });
  unique(parsed.map(context => context.searchId));
  if (new Set(parsed.map(context => context.dataEpoch)).size > 1) return fail("Search contexts have different epochs");
  return parsed;
}
function confirmedPlace(value: unknown): DayConfirmedPlace {
  if (value === null || typeof value !== "object") return fail("Expected a confirmed place");
  const source = Reflect.get(value, "source");
  if (source === "OWNED") { const row = record(value, ["source", "cardId"]); return { source, cardId: uuid(row.cardId) }; }
  if (source === "PUBLIC_DB") { const row = record(value, ["source", "publicPlaceId"]); return { source, publicPlaceId: uuid(row.publicPlaceId) }; }
  const row = record(value, ["source", "searchContextId", "candidateId"], ["identityChoice"]);
  return { source: literal(source, "NAVER"), searchContextId: uuid(row.searchContextId), candidateId: candidateId(row.candidateId),
    ...(row.identityChoice === undefined ? {} : { identityChoice: parseNeutralIdentityChoice(row.identityChoice) }) };
}
export function parseDayRecommendationRequest(value: unknown): DayRecommendationRequest {
  boundJson(value, CAP.recommendationRequest);
  const row = record(value, ["query", "scope"], ["region", "plannedForDate", "startTime", "endTime", "allowExternal", "intent", "confirmedPlaces", "confirmedSearchContexts"]);
  const scope = oneOf(row.scope, scopes), allowExternal = row.allowExternal === undefined ? false : boolean(row.allowExternal);
  const searchContexts = contexts(row.confirmedSearchContexts === undefined ? [] : row.confirmedSearchContexts);
  const places = list(row.confirmedPlaces === undefined ? [] : row.confirmedPlaces, 0, 10).map(confirmedPlace);
  unique(places.map(place => place.source === "OWNED" ? "OWNED:" + place.cardId : place.source === "PUBLIC_DB" ? "PUBLIC_DB:" + place.publicPlaceId : "NAVER:" + place.searchContextId + ":" + place.candidateId));
  if (scope === "MY_PLACES" && !allowExternal && (places.some(place => place.source !== "OWNED") || searchContexts.length > 0)) return fail("External places require consent");
  if (places.some(place => place.source === "NAVER" && !searchContexts.some(context => context.searchId === place.searchContextId))) return fail("Missing search context");
  const startTime = row.startTime === undefined ? undefined : clockTime(row.startTime), endTime = row.endTime === undefined ? undefined : clockTime(row.endTime);
  if (startTime !== undefined && endTime !== undefined && startTime >= endTime) return fail("Invalid day range");
  return { query: bounded(row.query, 500, 2000, true).trim(), scope, allowExternal,
    intent: row.intent === undefined ? "AUTO" : oneOf(row.intent, ["AUTO", "DAY_ITINERARY"] as const),
    ...(row.region === undefined ? {} : { region: bounded(row.region, 80, 320, true).trim() }),
    ...(row.plannedForDate === undefined ? {} : { plannedForDate: date(row.plannedForDate) }),
    ...(startTime === undefined ? {} : { startTime }), ...(endTime === undefined ? {} : { endTime }),
    ...(row.confirmedPlaces === undefined ? {} : { confirmedPlaces: places }),
    ...(row.confirmedSearchContexts === undefined ? {} : { confirmedSearchContexts: searchContexts }) };
}
function item(value: unknown, epoch: string, searchContexts: readonly DaySearchContext[]): DayRecommendationItem {
  const row = record(value, ["candidateId", "source", "cardId", "publicPlaceId", "name", "address", "category", "coordinate", "reason", "businessHoursStatus", "naverCandidate", "searchContextId"]);
  const source = oneOf(row.source, ["OWNED", "PUBLIC_DB", "NAVER"]), cardId = nullableUuid(row.cardId), publicPlaceId = nullableUuid(row.publicPlaceId);
  const naverCandidate = row.naverCandidate === null ? null : parsePublicNeutralCandidate(row.naverCandidate);
  const searchContextId = nullableUuid(row.searchContextId);
  if (source === "OWNED" && cardId === null || source === "PUBLIC_DB" && (publicPlaceId === null || cardId !== null)) return fail("Invalid place identity");
  if (source === "NAVER") {
    if (naverCandidate === null || searchContextId === null || !searchContexts.some(context => context.searchId === searchContextId)) return fail("Missing Naver candidate context");
    literal(naverCandidate.dataEpoch, epoch); literal(naverCandidate.sourceEntryId, null);
    if (naverCandidate.regionMatch === "CONFLICTED") return fail("Conflicted Naver candidate");
    if (publicPlaceId !== null) literal(publicPlaceId, naverCandidate.placeId);
    if (cardId !== null) literal(cardId, naverCandidate.savedCardId);
  } else if (naverCandidate !== null || searchContextId !== null) return fail("Unexpected Naver projection");
  return { candidateId: candidateId(row.candidateId), source, cardId, publicPlaceId, name: bounded(row.name, 1024, 1024),
    address: row.address === null ? null : bounded(row.address, 2048, 2048), category: parseNeutralLibraryCategory(row.category),
    coordinate: parseNeutralCoordinate(row.coordinate), reason: bounded(row.reason, 200),
    businessHoursStatus: literal(row.businessHoursStatus, "UNCONFIRMED"), naverCandidate, searchContextId };
}
function timetable(value: unknown, ids: readonly string[], ready: boolean): DayRecommendationTimetable {
  const row = record(value, ["startTime", "endTime", "stops"]);
  const startTime = time(row.startTime), endTime = time(row.endTime);
  const stops = list(row.stops, 1, 10).map(value => {
    const stop = record(value, ["candidateId", "arrivalTime", "stayMinutes", "travelMinutesToNext"]);
    const id = candidateId(stop.candidateId);
    if (!ids.includes(id)) return fail("Timetable uses an unknown candidate");
    return { candidateId: id, arrivalTime: time(stop.arrivalTime), stayMinutes: nullableMinutes(stop.stayMinutes, 1), travelMinutesToNext: nullableMinutes(stop.travelMinutesToNext, 0) };
  });
  unique(stops.map(stop => stop.candidateId));
  if (startTime !== null && endTime !== null && startTime >= endTime) return fail("Invalid timetable range");
  if (ready) {
    if (startTime === null || endTime === null || stops.length !== ids.length || inspectDayTimetable(stops).length > 0) return fail("Incomplete READY timetable");
    const first = stops[0]!, last = stops.at(-1)!;
    if (minuteOfDay(first.arrivalTime!) < minuteOfDay(startTime) || minuteOfDay(last.arrivalTime!) + last.stayMinutes! > minuteOfDay(endTime)) return fail("Timetable exceeds its day range");
  }
  return { startTime, endTime, stops };
}
export type DayRecommendationExpectation = Readonly<{ dataEpoch?: string; scope?: DayRecommendationScope; allowExternal?: boolean }>;
export function parseDayRecommendationResponse(value: unknown, expected: DayRecommendationExpectation = {}): DayRecommendationResponse {
  boundJson(value, CAP.recommendationResponse);
  const row = record(value, ["schemaVersion", "dataEpoch", "status", "kind", "scope", "items", "timetable", "issues", "searchContexts"]);
  const dataEpoch = uuid(row.dataEpoch), scope = oneOf(row.scope, scopes), kind = oneOf(row.kind, ["PLACE", "DAY_ITINERARY"]);
  if (expected.dataEpoch !== undefined) literal(dataEpoch, uuid(expected.dataEpoch));
  if (expected.scope !== undefined) literal(scope, expected.scope);
  const status = oneOf(row.status, ["READY", "PARTIAL", "NEEDS_INPUT", "EMPTY"]);
  const searchContexts = contexts(row.searchContexts, dataEpoch);
  const items = list(row.items, 0, kind === "PLACE" ? 5 : 10).map(value => item(value, dataEpoch, searchContexts));
  const ids = items.map(item => item.candidateId); unique(ids);
  unique(items.flatMap(item => item.cardId === null ? [] : [item.cardId]));
  if (scope === "MY_PLACES" && expected.allowExternal === false && (items.some(item => item.source !== "OWNED") || searchContexts.length > 0)) return fail("Unexpected external places");
  const issues = list(row.issues, 0, CAP.recommendationResponse).map(value => {
    const issue = record(value, ["code", "message", "candidateIds"]);
    const candidateIds = list(issue.candidateIds, 0, 10).map(candidateId); unique(candidateIds);
    if (candidateIds.some(id => !ids.includes(id))) return fail("Issue uses an unknown candidate");
    return { code: oneOf(issue.code, DAY_RECOMMENDATION_ISSUE_CODES), message: bounded(issue.message, CAP.recommendationResponse, CAP.recommendationResponse), candidateIds };
  });
  if ((status === "READY" || status === "PARTIAL") && items.length === 0 || status === "READY" && issues.length > 0
    || status === "NEEDS_INPUT" && issues.length === 0 || status === "EMPTY" && (items.length !== 0 || issues.length !== 0 || row.timetable !== null)) return fail("Inconsistent recommendation status");
  const parsedTimetable = kind === "PLACE" ? literal(row.timetable, null) : row.timetable === null ? null : timetable(row.timetable, ids, status === "READY");
  if (status === "READY" && kind === "DAY_ITINERARY" && parsedTimetable === null) return fail("Missing READY timetable");
  return { schemaVersion: literal(row.schemaVersion, SCHEMA.recommendation), dataEpoch, status, kind, scope, items, timetable: parsedTimetable, issues, searchContexts };
}
export const decodeDayRecommendationResponse = (input: Uint8Array | string, expected?: DayRecommendationExpectation) =>
  parseDayRecommendationResponse(decodeJson(input, CAP.recommendationResponse), expected);
export const decodeDayRecommendationRequest = (input: Uint8Array | string) => parseDayRecommendationRequest(decodeJson(input, CAP.recommendationRequest));
export const buildDayRecommendationRequest = (value: unknown) => ({ path: "/api/v2/recommendations", method: "POST" as const,
  headers: { "Content-Type": "application/json" }, body: boundJson(parseDayRecommendationRequest(value), CAP.recommendationRequest) });
