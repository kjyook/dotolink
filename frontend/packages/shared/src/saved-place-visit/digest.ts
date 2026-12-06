import type {
  SavedPlaceVisitMutationDigestInput,
  SavedPlaceVisitPlanEtag,
} from "./types";

const UUID =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4 =
  /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;
const MAX_SAFE = 9_007_199_254_740_991;

const utf8 = (value: string): Uint8Array => {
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

export const frameSavedPlaceVisitDigestSlots = (
  slots: readonly (string | null)[],
): Uint8Array => {
  const framed: number[] = [];
  for (const slot of slots) {
    if (slot === null) {
      framed.push(0);
      continue;
    }
    const bytes = utf8(slot);
    if (bytes.length > 0xffff_ffff) {
      throw new RangeError("saved-place visit digest slot is too large");
    }
    framed.push(
      1,
      (bytes.length >>> 24) & 0xff,
      (bytes.length >>> 16) & 0xff,
      (bytes.length >>> 8) & 0xff,
      bytes.length & 0xff,
      ...bytes,
    );
  }
  return Uint8Array.from(framed);
};

export const savedPlaceVisitIdempotencyKeyDigestSlots = (
  canonicalKey: string,
): readonly string[] => {
  if (!UUID_V4.test(canonicalKey)) {
    throw new TypeError("idempotency key must be a canonical lowercase UUID v4");
  }
  return ["pinpop.saved-place-visit.idempotency-key.v1", canonicalKey];
};

const requireUuid = (value: string, label: string): string => {
  if (!UUID.test(value)) throw new TypeError(`${label} must be a canonical UUID`);
  return value;
};

const requireDate = (value: string): string => {
  const match = DATE.exec(value);
  if (match === null) throw new TypeError("plannedForDate must be canonical");
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const leap = year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
  const monthDays = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
  if (
    year < 1970 ||
    year > 9999 ||
    month < 1 ||
    month > 12 ||
    day < 1 ||
    day > (monthDays[month - 1] ?? 0)
  ) {
    throw new TypeError("plannedForDate is outside the finite date contract");
  }
  return value;
};

const etagSlots = (
  etag: SavedPlaceVisitPlanEtag | null,
): readonly ["ABSENT", null, null] | readonly ["PRESENT", string, string] => {
  if (etag === null) return ["ABSENT", null, null];
  requireUuid(etag.planId, "ifMatch.planId");
  if (
    !Number.isSafeInteger(etag.revision) ||
    etag.revision < 1 ||
    etag.revision > MAX_SAFE
  ) {
    throw new TypeError("ifMatch.revision is outside the safe integer contract");
  }
  return ["PRESENT", etag.planId, String(etag.revision)];
};

export const savedPlaceVisitMutationRequestDigestSlots = (
  input: SavedPlaceVisitMutationDigestInput,
): readonly (string | null)[] => {
  requireUuid(input.ownerId, "ownerId");
  requireUuid(input.cardId, "cardId");

  if (input.action === "UPSERT_PLAN") {
    const [state, planId, revision] = etagSlots(input.ifMatch);
    return [
      "pinpop.saved-place-visit.mutation-request.v1",
      input.action,
      input.ownerId,
      input.cardId,
      "PLANNED_FOR_DATE",
      requireDate(input.plannedForDate),
      state,
      planId,
      revision,
    ];
  }
  if (input.action === "CANCEL_PLAN") {
    const [state, planId, revision] = etagSlots(input.ifMatch);
    return [
      "pinpop.saved-place-visit.mutation-request.v1",
      input.action,
      input.ownerId,
      input.cardId,
      "NO_BODY",
      null,
      state,
      planId,
      revision,
    ];
  }
  if (input.completionMethod !== "USER_CONFIRMED") {
    throw new TypeError("completionMethod is outside the closed contract");
  }
  return [
    "pinpop.saved-place-visit.mutation-request.v1",
    input.action,
    input.ownerId,
    input.cardId,
    "COMPLETION_METHOD",
    input.completionMethod,
    "ABSENT",
    null,
    null,
  ];
};
