import {
  SAVED_PLACE_VISIT_EXECUTION_STATUSES,
  SAVED_PLACE_VISIT_MAX_SAFE_INTEGER,
  SAVED_PLACE_VISIT_PLAN_SCHEMA_VERSION,
  SAVED_PLACE_VISIT_PROBLEM_CODES,
  SAVED_PLACE_VISIT_PROBLEM_MAX_BYTES,
  SAVED_PLACE_VISIT_PROBLEM_RETRYABLE,
  SAVED_PLACE_VISIT_PROBLEM_STATUS,
  SAVED_PLACE_VISIT_PROBLEM_TITLE,
  SAVED_PLACE_VISIT_PROBLEM_TYPE,
  SAVED_PLACE_VISIT_RECORD_SCHEMA_VERSION,
  SAVED_PLACE_VISIT_REQUEST_MAX_BYTES,
  SAVED_PLACE_VISIT_STATE_SCHEMA_VERSION,
  SAVED_PLACE_VISIT_SUCCESS_MAX_BYTES,
  type SavedPlaceVisitActivePlan,
  type SavedPlaceVisitExecutionStatus,
  type SavedPlaceVisitIfMatchRequirement,
  type SavedPlaceVisitPlan,
  type SavedPlaceVisitPlanEtag,
  type SavedPlaceVisitPlanRequest,
  type SavedPlaceVisitPlanResponse,
  type SavedPlaceVisitProblem,
  type SavedPlaceVisitProblemCode,
  type SavedPlaceVisitRecordRequest,
  type SavedPlaceVisitRecordResponse,
  type SavedPlaceVisitStateResponse,
} from "./types";

export class SavedPlaceVisitContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceVisitContractViolation";
  }
}

const fail = (message: string): never => {
  throw new SavedPlaceVisitContractViolation(message);
};

const UUID =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 =
  /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const ETAG =
  /^"ppvp1\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.([1-9][0-9]*)"$/;
const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;
const TIMESTAMP =
  /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})\.(\d{6})Z$/;

const exactObject = (
  value: unknown,
  label: string,
  keys: readonly string[],
  ordered: boolean,
): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${label} must be an object`);
  }
  const record = value as Record<string, unknown>;
  const actual = Object.keys(record);
  if (
    actual.length !== keys.length ||
    keys.some((key) => !Object.hasOwn(record, key)) ||
    actual.some((key) => !keys.includes(key)) ||
    (ordered && actual.some((key, index) => key !== keys[index]))
  ) {
    return fail(`${label} must contain the exact contract fields`);
  }
  return record;
};

const requireString = (value: unknown, label: string): string => {
  if (typeof value !== "string") return fail(`${label} must be a string`);
  return value;
};

const requireUuid = (value: unknown, label: string): string => {
  const candidate = requireString(value, label);
  if (!UUID.test(candidate)) {
    return fail(`${label} must be a canonical lowercase UUID`);
  }
  return candidate;
};

const requireSafeInteger = (
  value: unknown,
  label: string,
  minimum: number,
): number => {
  if (
    typeof value !== "number" ||
    !Number.isSafeInteger(value) ||
    value < minimum ||
    value > SAVED_PLACE_VISIT_MAX_SAFE_INTEGER
  ) {
    return fail(`${label} is outside the safe integer contract`);
  }
  return value;
};

const requireEnum = <Value extends string>(
  value: unknown,
  label: string,
  allowed: readonly Value[],
): Value => {
  if (typeof value !== "string" || !allowed.includes(value as Value)) {
    return fail(`${label} is outside the closed set`);
  }
  return value as Value;
};

const daysInMonth = (year: number, month: number): number => {
  if (month === 2) {
    const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
    return leap ? 29 : 28;
  }
  return [4, 6, 9, 11].includes(month) ? 30 : 31;
};

const requireDate = (value: unknown, label: string): string => {
  const candidate = requireString(value, label);
  const match = DATE.exec(candidate);
  if (match === null) return fail(`${label} must be a canonical date`);
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  if (
    year < 1970 ||
    year > 9999 ||
    month < 1 ||
    month > 12 ||
    day < 1 ||
    day > daysInMonth(year, month)
  ) {
    return fail(`${label} is outside the finite date contract`);
  }
  return candidate;
};

const requireTimestamp = (value: unknown, label: string): string => {
  const candidate = requireString(value, label);
  const match = TIMESTAMP.exec(candidate);
  if (match === null || Number(match[1]) < 1970) {
    return fail(`${label} must be a canonical microsecond UTC instant`);
  }
  const millisecondInstant = `${candidate.slice(0, 23)}Z`;
  const parsed = new Date(millisecondInstant);
  if (
    !Number.isFinite(parsed.valueOf()) ||
    parsed.toISOString() !== millisecondInstant
  ) {
    return fail(`${label} must be a valid canonical UTC instant`);
  }
  return candidate;
};

const bytesEqual = (left: Uint8Array, right: Uint8Array): boolean =>
  left.length === right.length && left.every((byte, index) => byte === right[index]);

const encodeUtf8 = (value: string): Uint8Array => {
  const output: number[] = [];
  for (const character of value) {
    const codePoint = character.codePointAt(0);
    if (codePoint === undefined) continue;
    if (codePoint <= 0x7f) output.push(codePoint);
    else if (codePoint <= 0x7ff) {
      output.push(0xc0 | (codePoint >> 6), 0x80 | (codePoint & 0x3f));
    } else if (codePoint <= 0xffff) {
      output.push(
        0xe0 | (codePoint >> 12),
        0x80 | ((codePoint >> 6) & 0x3f),
        0x80 | (codePoint & 0x3f),
      );
    } else {
      output.push(
        0xf0 | (codePoint >> 18),
        0x80 | ((codePoint >> 12) & 0x3f),
        0x80 | ((codePoint >> 6) & 0x3f),
        0x80 | (codePoint & 0x3f),
      );
    }
  }
  return Uint8Array.from(output);
};

const decodeUtf8Fatal = (bytes: Uint8Array): string => {
  let text = "";
  let index = 0;
  const continuation = (offset: number): number => {
    const byte = bytes[index + offset];
    if (byte === undefined || byte < 0x80 || byte > 0xbf) {
      return fail("saved-place visit body is not valid UTF-8");
    }
    return byte;
  };

  while (index < bytes.length) {
    const first = bytes[index];
    if (first === undefined) return fail("saved-place visit body is not valid UTF-8");
    if (first <= 0x7f) {
      text += String.fromCharCode(first);
      index += 1;
    } else if (first >= 0xc2 && first <= 0xdf) {
      const second = continuation(1);
      text += String.fromCodePoint(((first & 0x1f) << 6) | (second & 0x3f));
      index += 2;
    } else if (first >= 0xe0 && first <= 0xef) {
      const second = continuation(1);
      const third = continuation(2);
      if (
        (first === 0xe0 && second < 0xa0) ||
        (first === 0xed && second > 0x9f)
      ) {
        return fail("saved-place visit body is not valid UTF-8");
      }
      text += String.fromCodePoint(
        ((first & 0x0f) << 12) | ((second & 0x3f) << 6) | (third & 0x3f),
      );
      index += 3;
    } else if (first >= 0xf0 && first <= 0xf4) {
      const second = continuation(1);
      const third = continuation(2);
      const fourth = continuation(3);
      if (
        (first === 0xf0 && second < 0x90) ||
        (first === 0xf4 && second > 0x8f)
      ) {
        return fail("saved-place visit body is not valid UTF-8");
      }
      text += String.fromCodePoint(
        ((first & 0x07) << 18) |
          ((second & 0x3f) << 12) |
          ((third & 0x3f) << 6) |
          (fourth & 0x3f),
      );
      index += 4;
    } else return fail("saved-place visit body is not valid UTF-8");
  }
  if (text.startsWith("\ufeff")) return fail("saved-place visit body has a BOM");
  return text;
};

const readJsonString = (
  text: string,
  open: number,
): { readonly value: string; readonly next: number } => {
  let value = "";
  let index = open + 1;
  while (index < text.length) {
    const character = text[index];
    if (character === '"') return { value, next: index + 1 };
    if (character !== "\\") {
      value += character;
      index += 1;
      continue;
    }
    const escape = text[index + 1];
    if (escape === "u") {
      value += String.fromCharCode(
        Number.parseInt(text.slice(index + 2, index + 6), 16),
      );
      index += 6;
      continue;
    }
    const simple: Readonly<Record<string, string>> = {
      '"': '"',
      "\\": "\\",
      "/": "/",
      b: "\b",
      f: "\f",
      n: "\n",
      r: "\r",
      t: "\t",
    };
    value += simple[escape ?? ""] ?? escape ?? "";
    index += 2;
  }
  return { value, next: index };
};

const requireUniqueJsonMembers = (text: string): void => {
  interface Frame {
    readonly object: boolean;
    readonly members: Set<string>;
    expectMember: boolean;
  }
  const stack: Frame[] = [];
  let index = 0;
  while (index < text.length) {
    const character = text[index];
    if (character === '"') {
      const parsed = readJsonString(text, index);
      const frame = stack.at(-1);
      if (frame?.object === true && frame.expectMember) {
        if (frame.members.has(parsed.value)) {
          return fail("saved-place visit JSON contains a duplicate member");
        }
        frame.members.add(parsed.value);
      }
      index = parsed.next;
      continue;
    }
    if (character === "{" || character === "[") {
      stack.push({
        object: character === "{",
        members: new Set<string>(),
        expectMember: character === "{",
      });
    } else if (character === "}" || character === "]") stack.pop();
    else if (character === ":") {
      const frame = stack.at(-1);
      if (frame !== undefined) frame.expectMember = false;
    } else if (character === ",") {
      const frame = stack.at(-1);
      if (frame !== undefined) frame.expectMember = frame.object;
    }
    index += 1;
  }
};

export type SavedPlaceVisitBodyKind = "request" | "success" | "problem";

/** Shared bounded wire decoder; retains fatal UTF-8 and duplicate-member rejection. */
export const decodeSavedPlaceContractJson = (bytes: Uint8Array, maxBytes: number): unknown => {
  if (!Number.isSafeInteger(maxBytes) || maxBytes < 1 || bytes.length > maxBytes) {
    return fail("saved-place body exceeds its cap");
  }
  const text = decodeUtf8Fatal(bytes);
  requireUniqueJsonMembers(text);
  try { return JSON.parse(text) as unknown; }
  catch { return fail("saved-place body is not one JSON document"); }
};

export const decodeSavedPlaceVisitJson = (
  bytes: Uint8Array,
  bodyKind: SavedPlaceVisitBodyKind,
): unknown => {
  const cap =
    bodyKind === "request"
      ? SAVED_PLACE_VISIT_REQUEST_MAX_BYTES
      : bodyKind === "success"
        ? SAVED_PLACE_VISIT_SUCCESS_MAX_BYTES
        : SAVED_PLACE_VISIT_PROBLEM_MAX_BYTES;
  if (bytes.length > cap) return fail(`saved-place visit ${bodyKind} exceeds its cap`);
  const text = decodeUtf8Fatal(bytes);
  requireUniqueJsonMembers(text);
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return fail("saved-place visit body is not one JSON document");
  }
};

const requireCanonicalBytes = (
  input: Uint8Array,
  value: unknown,
  label: string,
): void => {
  const canonical = encodeUtf8(JSON.stringify(value));
  if (!bytesEqual(input, canonical)) {
    return fail(`${label} must use canonical JSON bytes`);
  }
};

export const parseSavedPlaceVisitCardId = (value: string): string =>
  requireUuid(value, "cardId");

export const parseSavedPlaceVisitIdempotencyKey = (
  occurrences: readonly string[],
): string => {
  if (occurrences.length !== 1 || !UUID_V4.test(occurrences[0] ?? "")) {
    return fail("Idempotency-Key must occur once as a canonical lowercase UUID v4");
  }
  return occurrences[0]!;
};

export const parseSavedPlaceVisitPlanEtag = (
  value: string,
): SavedPlaceVisitPlanEtag => {
  const match = ETAG.exec(value);
  if (match === null) return fail("ETag is outside the strong visit-plan grammar");
  const revision = Number(match[2]);
  if (!Number.isSafeInteger(revision) || revision > SAVED_PLACE_VISIT_MAX_SAFE_INTEGER) {
    return fail("ETag revision is outside the safe integer contract");
  }
  return { planId: match[1]!, revision };
};

export const formatSavedPlaceVisitPlanEtag = (
  planId: string,
  revision: number,
): string => {
  requireUuid(planId, "planId");
  requireSafeInteger(revision, "revision", 1);
  return `"ppvp1.${planId}.${String(revision)}"`;
};

export const parseSavedPlaceVisitIfMatch = (
  occurrences: readonly string[],
  requirement: SavedPlaceVisitIfMatchRequirement,
): SavedPlaceVisitPlanEtag | null => {
  if (requirement === "FORBIDDEN") {
    if (occurrences.length !== 0) return fail("If-Match is forbidden");
    return null;
  }
  if (occurrences.length === 0) {
    if (requirement === "REQUIRED") return fail("If-Match is required");
    return null;
  }
  if (occurrences.length !== 1) return fail("If-Match must have one occurrence");
  return parseSavedPlaceVisitPlanEtag(occurrences[0]!);
};

export const parseSavedPlaceVisitJsonContentType = (
  occurrences: readonly string[],
): void => {
  if (occurrences.length !== 1) return fail("Content-Type must occur exactly once");
  const parts = occurrences[0]!.split(";").map((part) => part.trim());
  if (parts.length < 1 || parts.length > 2 || parts[0]!.toLowerCase() !== "application/json") {
    return fail("Content-Type must be application/json");
  }
  if (
    parts.length === 2 &&
    !/^charset[\t ]*=[\t ]*utf-8$/i.test(parts[1] ?? "")
  ) {
    return fail("Content-Type has an unsupported parameter");
  }
};

export const requireSavedPlaceVisitAbsentHeaders = (
  ...occurrenceLists: readonly (readonly string[])[]
): void => {
  if (occurrenceLists.some((occurrences) => occurrences.length !== 0)) {
    return fail("header must be absent");
  }
};

export const parseSavedPlaceVisitPlanRequest = (
  bytes: Uint8Array,
): SavedPlaceVisitPlanRequest => {
  const record = exactObject(
    decodeSavedPlaceVisitJson(bytes, "request"),
    "plan request",
    ["plannedForDate"],
    false,
  );
  return { plannedForDate: requireDate(record["plannedForDate"], "plannedForDate") };
};

export const parseSavedPlaceVisitRecordRequest = (
  bytes: Uint8Array,
): SavedPlaceVisitRecordRequest => {
  const record = exactObject(
    decodeSavedPlaceVisitJson(bytes, "request"),
    "visit request",
    ["completionMethod"],
    false,
  );
  if (record["completionMethod"] !== "USER_CONFIRMED") {
    return fail("completionMethod is outside the closed contract");
  }
  return { completionMethod: "USER_CONFIRMED" };
};

export const requireSavedPlaceVisitZeroBody = (bytes: Uint8Array): void => {
  if (bytes.length !== 0) return fail("request body must have zero bytes");
};

const parsePlan = (
  value: unknown,
  expectedStatus: "SCHEDULED" | "CANCELLED",
  ordered = true,
): SavedPlaceVisitPlan => {
  const record = exactObject(
    value,
    "plan",
    ["planId", "status", "plannedForDate", "revision"],
    ordered,
  );
  if (record["status"] !== expectedStatus) return fail("plan status is invalid for operation");
  return {
    planId: requireUuid(record["planId"], "plan.planId"),
    status: expectedStatus,
    plannedForDate: requireDate(record["plannedForDate"], "plan.plannedForDate"),
    revision: requireSafeInteger(
      record["revision"],
      "plan.revision",
      expectedStatus === "CANCELLED" ? 2 : 1,
    ),
  };
};

const requireObservedPlanEtag = (
  occurrences: readonly string[],
  plan: SavedPlaceVisitPlan,
): void => {
  if (
    occurrences.length !== 1 ||
    occurrences[0] !== formatSavedPlaceVisitPlanEtag(plan.planId, plan.revision)
  ) {
    return fail("observed ETag does not match the plan identity and revision");
  }
};

const parsePlanResponseValue = (
  value: unknown,
  ordered: boolean,
): SavedPlaceVisitPlanResponse => {
  const record = exactObject(
    value,
    "plan response",
    ["schemaVersion", "plan"],
    ordered,
  );
  if (record["schemaVersion"] !== SAVED_PLACE_VISIT_PLAN_SCHEMA_VERSION) {
    return fail("plan response schemaVersion is invalid");
  }
  const planRecord = exactObject(
    record["plan"],
    "plan",
    ["planId", "status", "plannedForDate", "revision"],
    ordered,
  );
  if (planRecord["status"] !== "SCHEDULED" && planRecord["status"] !== "CANCELLED") {
    return fail("plan response cannot expose a completed plan");
  }
  return {
    schemaVersion: SAVED_PLACE_VISIT_PLAN_SCHEMA_VERSION,
    plan: parsePlan(record["plan"], planRecord["status"], ordered),
  };
};

export const encodeSavedPlaceVisitPlanResponse = (
  value: SavedPlaceVisitPlanResponse,
): Uint8Array => encodeUtf8(JSON.stringify(parsePlanResponseValue(value, false)));

export const parseSavedPlaceVisitPlanResponse = (
  bytes: Uint8Array,
  operation: "PUT" | "DELETE",
  observedEtagOccurrences: readonly string[],
): SavedPlaceVisitPlanResponse => {
  const value = decodeSavedPlaceVisitJson(bytes, "success");
  const parsed = parsePlanResponseValue(value, true);
  const expectedStatus = operation === "PUT" ? "SCHEDULED" : "CANCELLED";
  if (parsed.plan.status !== expectedStatus) {
    return fail("plan status is invalid for operation");
  }
  requireObservedPlanEtag(observedEtagOccurrences, parsed.plan);
  requireCanonicalBytes(bytes, parsed, "plan response");
  return parsed;
};

export const encodeSavedPlaceVisitRecordResponse = (
  value: SavedPlaceVisitRecordResponse,
): Uint8Array => encodeUtf8(JSON.stringify(value));

export const parseSavedPlaceVisitRecordResponse = (
  bytes: Uint8Array,
  observedEtagOccurrences: readonly string[],
): SavedPlaceVisitRecordResponse => {
  requireSavedPlaceVisitAbsentHeaders(observedEtagOccurrences);
  const value = decodeSavedPlaceVisitJson(bytes, "success");
  const record = exactObject(value, "visit response", ["schemaVersion", "visit"], true);
  if (record["schemaVersion"] !== SAVED_PLACE_VISIT_RECORD_SCHEMA_VERSION) {
    return fail("visit response schemaVersion is invalid");
  }
  const visit = exactObject(
    record["visit"],
    "visit",
    ["visitId", "visitCount", "lastVisitedAt", "executionStatus", "completedPlanRevision"],
    true,
  );
  if (visit["executionStatus"] !== "VISITED") {
    return fail("visit executionStatus must be VISITED");
  }
  const completedPlanRevision =
    visit["completedPlanRevision"] === null
      ? null
      : requireSafeInteger(visit["completedPlanRevision"], "visit.completedPlanRevision", 2);
  const parsed: SavedPlaceVisitRecordResponse = {
    schemaVersion: SAVED_PLACE_VISIT_RECORD_SCHEMA_VERSION,
    visit: {
      visitId: requireUuid(visit["visitId"], "visit.visitId"),
      visitCount: requireSafeInteger(visit["visitCount"], "visit.visitCount", 1),
      lastVisitedAt: requireTimestamp(visit["lastVisitedAt"], "visit.lastVisitedAt"),
      executionStatus: "VISITED",
      completedPlanRevision,
    },
  };
  requireCanonicalBytes(bytes, parsed, "visit response");
  return parsed;
};

const parseActivePlan = (value: unknown): SavedPlaceVisitActivePlan => {
  const plan = parsePlan(value, "SCHEDULED");
  return { ...plan, status: "SCHEDULED" };
};

export const encodeSavedPlaceVisitStateResponse = (
  value: SavedPlaceVisitStateResponse,
): Uint8Array => encodeUtf8(JSON.stringify(value));

export const parseSavedPlaceVisitStateResponse = (
  bytes: Uint8Array,
  observedEtagOccurrences: readonly string[],
): SavedPlaceVisitStateResponse => {
  requireSavedPlaceVisitAbsentHeaders(observedEtagOccurrences);
  const value = decodeSavedPlaceVisitJson(bytes, "success");
  const record = exactObject(
    value,
    "state response",
    [
      "schemaVersion",
      "executionStatus",
      "visitCount",
      "lastVisitedAt",
      "nextPlannedForDate",
      "activePlan",
    ],
    true,
  );
  if (record["schemaVersion"] !== SAVED_PLACE_VISIT_STATE_SCHEMA_VERSION) {
    return fail("state response schemaVersion is invalid");
  }
  const executionStatus = requireEnum<SavedPlaceVisitExecutionStatus>(
    record["executionStatus"],
    "state.executionStatus",
    SAVED_PLACE_VISIT_EXECUTION_STATUSES,
  );
  const visitCount = requireSafeInteger(record["visitCount"], "state.visitCount", 0);
  const lastVisitedAt =
    record["lastVisitedAt"] === null
      ? null
      : requireTimestamp(record["lastVisitedAt"], "state.lastVisitedAt");
  const nextPlannedForDate =
    record["nextPlannedForDate"] === null
      ? null
      : requireDate(record["nextPlannedForDate"], "state.nextPlannedForDate");
  const activePlan =
    record["activePlan"] === null ? null : parseActivePlan(record["activePlan"]);
  if ((visitCount === 0) !== (lastVisitedAt === null)) {
    return fail("state count and lastVisitedAt are inconsistent");
  }
  if ((activePlan === null) !== (nextPlannedForDate === null)) {
    return fail("state activePlan and nextPlannedForDate are inconsistent");
  }
  if (activePlan !== null && activePlan.plannedForDate !== nextPlannedForDate) {
    return fail("state active plan date does not match nextPlannedForDate");
  }
  if (executionStatus === "PENDING" && visitCount !== 0) {
    return fail("PENDING state cannot contain visits");
  }
  if (executionStatus === "VISITED" && visitCount === 0) {
    return fail("VISITED state requires a visit");
  }
  if (executionStatus === "THIS_WEEK" && activePlan === null) {
    return fail("THIS_WEEK state requires an active plan");
  }
  const parsed: SavedPlaceVisitStateResponse = {
    schemaVersion: SAVED_PLACE_VISIT_STATE_SCHEMA_VERSION,
    executionStatus,
    visitCount,
    lastVisitedAt,
    nextPlannedForDate,
    activePlan,
  };
  requireCanonicalBytes(bytes, parsed, "state response");
  return parsed;
};

export const encodeSavedPlaceVisitProblem = (
  value: SavedPlaceVisitProblem,
): Uint8Array => encodeUtf8(JSON.stringify(value));

export const parseSavedPlaceVisitProblem = (
  bytes: Uint8Array,
  observedStatus: number,
  observedEtagOccurrences: readonly string[],
): SavedPlaceVisitProblem => {
  requireSavedPlaceVisitAbsentHeaders(observedEtagOccurrences);
  const value = decodeSavedPlaceVisitJson(bytes, "problem");
  const record = exactObject(
    value,
    "problem",
    ["type", "title", "status", "code", "retryable"],
    true,
  );
  const code = requireEnum<SavedPlaceVisitProblemCode>(
    record["code"],
    "problem.code",
    SAVED_PLACE_VISIT_PROBLEM_CODES,
  );
  const status = requireSafeInteger(record["status"], "problem.status", 1);
  if (
    record["type"] !== SAVED_PLACE_VISIT_PROBLEM_TYPE ||
    record["title"] !== SAVED_PLACE_VISIT_PROBLEM_TITLE ||
    typeof record["retryable"] !== "boolean" ||
    status !== observedStatus ||
    status !== SAVED_PLACE_VISIT_PROBLEM_STATUS[code] ||
    record["retryable"] !== SAVED_PLACE_VISIT_PROBLEM_RETRYABLE[code]
  ) {
    return fail("problem status/code/retryable tuple is invalid");
  }
  const parsed: SavedPlaceVisitProblem = {
    type: SAVED_PLACE_VISIT_PROBLEM_TYPE,
    title: SAVED_PLACE_VISIT_PROBLEM_TITLE,
    status,
    code,
    retryable: SAVED_PLACE_VISIT_PROBLEM_RETRYABLE[code],
  };
  requireCanonicalBytes(bytes, parsed, "problem");
  return parsed;
};

/** Pure UTF-8 encoding shared by successor contract fixtures and digest frames. */
export const savedPlaceContractUtf8 = (value: string): Uint8Array => encodeUtf8(value);
