import {
  normalizeSavedPlaceCardLibrarySearchV1,
} from "../saved-place-card-query-v2/normalization";

import {
  SAVED_PLACE_MAP_PREVIEW_ACCEPT,
  SAVED_PLACE_MAP_PREVIEW_CURSOR_MAX_BYTES,
  SAVED_PLACE_MAP_PREVIEW_ENDPOINT,
  SAVED_PLACE_MAP_PREVIEW_LIBRARY_CATEGORIES,
  SAVED_PLACE_MAP_PREVIEW_METHOD,
  SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_CODES,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_RETRYABLE,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_STATUS,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE,
  SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE,
  SAVED_PLACE_MAP_PREVIEW_REQUEST_CACHE,
  SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
  SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
  SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION,
  type SavedPlaceMapPreviewDisplayKeywords,
  type SavedPlaceMapPreviewItem,
  type SavedPlaceMapPreviewLibraryCategory,
  type SavedPlaceMapPreviewProblem,
  type SavedPlaceMapPreviewProblemCode,
  type SavedPlaceMapPreviewRequest,
  type SavedPlaceMapPreviewResponse,
  type SavedPlaceMapPreviewV2Item,
  type SavedPlaceMapPreviewV2Response,
} from "./types";

const UUID =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u;
const SCALE_15_DECIMAL = /^-?(?:0|[1-9][0-9]{0,2})\.[0-9]{15}$/u;
const ZERO_DECIMAL = "0.000000000000000";
const LONGITUDE_MIN = "-180.000000000000000";
const LONGITUDE_MAX = "180.000000000000000";
const LATITUDE_MIN = "-90.000000000000000";
const LATITUDE_MAX = "90.000000000000000";

export class SavedPlaceMapPreviewContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceMapPreviewContractViolation";
  }
}

const fail = (message: string): never => {
  throw new SavedPlaceMapPreviewContractViolation(message);
};

const exactObject = (
  value: unknown,
  label: string,
  keys: readonly string[],
): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${label} must be an object`);
  }
  const record = value as Record<string, unknown>;
  const ownKeys = Reflect.ownKeys(record);
  if (
    ownKeys.length !== keys.length ||
    ownKeys.some((key) => typeof key !== "string" || !keys.includes(key)) ||
    keys.some((key) => !Object.hasOwn(record, key))
  ) {
    return fail(`${label} must contain the exact contract fields`);
  }
  return record;
};

const assertWellFormedText = (value: unknown, label: string): string => {
  if (typeof value !== "string") return fail(`${label} must be a string`);
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code === 0) return fail(`${label} must not contain U+0000`);
    if (code >= 0xd800 && code <= 0xdbff) {
      const low = value.charCodeAt(index + 1);
      if (!Number.isInteger(low) || low < 0xdc00 || low > 0xdfff) {
        return fail(`${label} must contain well-formed Unicode`);
      }
      index += 1;
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      return fail(`${label} must contain well-formed Unicode`);
    }
  }
  return value;
};

export const savedPlaceMapPreviewUtf8Length = (
  value: string,
  label = "text",
): number => {
  const candidate = assertWellFormedText(value, label);
  let length = 0;
  for (const character of candidate) {
    const point = character.codePointAt(0);
    if (point === undefined) return fail(`${label} must contain valid text`);
    length += point <= 0x7f ? 1 : point <= 0x7ff ? 2 : point <= 0xffff ? 3 : 4;
  }
  return length;
};

const boundedText = (
  value: unknown,
  minimum: number,
  maximum: number,
  label: string,
): string => {
  const candidate = assertWellFormedText(value, label);
  const length = savedPlaceMapPreviewUtf8Length(candidate, label);
  if (length < minimum || length > maximum) {
    return fail(`${label} is outside its UTF-8 byte bound`);
  }
  return candidate;
};

const canonicalUuid = (value: unknown, label: string): string => {
  const candidate = assertWellFormedText(value, label);
  return UUID.test(candidate)
    ? candidate
    : fail(`${label} must be a canonical lowercase UUID`);
};

const asciiCursor = (value: unknown, label: string): string => {
  if (typeof value !== "string") return fail(`${label} must be a string`);
  if (value.length === 0 || value.length > SAVED_PLACE_MAP_PREVIEW_CURSOR_MAX_BYTES) {
    return fail(`${label} is outside its ASCII byte bound`);
  }
  for (let index = 0; index < value.length; index += 1) {
    if (value.charCodeAt(index) > 0x7f) {
      return fail(`${label} must contain only ASCII`);
    }
  }
  return value;
};

const decimalMagnitude = (value: string): string => {
  const unsigned = value.startsWith("-") ? value.slice(1) : value;
  const [integer, fraction] = unsigned.split(".");
  if (integer === undefined || fraction === undefined) {
    return fail("coordinate must be a scale-15 decimal string");
  }
  return `${integer.padStart(3, "0")}${fraction}`;
};

export const compareSavedPlaceMapPreviewCoordinates = (
  left: string,
  right: string,
): -1 | 0 | 1 => {
  if (
    !SCALE_15_DECIMAL.test(left) ||
    !SCALE_15_DECIMAL.test(right) ||
    left === `-${ZERO_DECIMAL}` ||
    right === `-${ZERO_DECIMAL}`
  ) {
    return fail("coordinate comparison requires canonical scale-15 decimals");
  }
  const leftNegative = left.startsWith("-");
  const rightNegative = right.startsWith("-");
  if (leftNegative !== rightNegative) return leftNegative ? -1 : 1;
  const leftMagnitude = decimalMagnitude(left);
  const rightMagnitude = decimalMagnitude(right);
  const magnitudeOrder = leftMagnitude === rightMagnitude
    ? 0
    : leftMagnitude < rightMagnitude
      ? -1
      : 1;
  return leftNegative ? (magnitudeOrder === 0 ? 0 : magnitudeOrder === -1 ? 1 : -1) : magnitudeOrder;
};

export const validateSavedPlaceMapPreviewCoordinate = (
  value: unknown,
  axis: "longitude" | "latitude",
): string => {
  if (typeof value !== "string" || !SCALE_15_DECIMAL.test(value)) {
    return fail(`${axis} must be an exponent-free scale-15 decimal string`);
  }
  if (value === `-${ZERO_DECIMAL}`) {
    return fail(`${axis} must not be negative zero`);
  }
  const minimum = axis === "longitude" ? LONGITUDE_MIN : LATITUDE_MIN;
  const maximum = axis === "longitude" ? LONGITUDE_MAX : LATITUDE_MAX;
  if (
    compareSavedPlaceMapPreviewCoordinates(value, minimum) < 0 ||
    compareSavedPlaceMapPreviewCoordinates(value, maximum) > 0
  ) {
    return fail(`${axis} is outside its persisted coordinate range`);
  }
  return value;
};

export const validateSavedPlaceMapPreviewCursor = (value: unknown): string =>
  asciiCursor(value, "cursor");

const parseKeywords = (value: unknown): SavedPlaceMapPreviewDisplayKeywords => {
  if (!Array.isArray(value) || value.length > 3) {
    return fail("item.displayKeywords must contain zero to three entries");
  }
  const keywords = value.map((keyword, index) => {
    const candidate = boundedText(
      keyword,
      1,
      64,
      `item.displayKeywords[${index}]`,
    );
    if (normalizeSavedPlaceCardLibrarySearchV1(candidate).length === 0) {
      return fail("item.displayKeywords contains a normalized-empty value");
    }
    return candidate;
  });
  return Object.freeze(keywords) as SavedPlaceMapPreviewDisplayKeywords;
};

export const validateSavedPlaceMapPreviewItem = (
  value: unknown,
): SavedPlaceMapPreviewItem => {
  const item = exactObject(value, "item", [
    "cardId",
    "displayName",
    "longitude",
    "latitude",
    "libraryCategory",
    "displayCategoryLabel",
    "displayKeywords",
  ]);
  const category = item["libraryCategory"];
  if (
    typeof category !== "string" ||
    !SAVED_PLACE_MAP_PREVIEW_LIBRARY_CATEGORIES.includes(
      category as SavedPlaceMapPreviewLibraryCategory,
    )
  ) {
    return fail("item.libraryCategory is outside the closed contract");
  }
  return Object.freeze({
    cardId: canonicalUuid(item["cardId"], "item.cardId"),
    displayName: boundedText(item["displayName"], 1, 1_024, "item.displayName"),
    longitude: validateSavedPlaceMapPreviewCoordinate(
      item["longitude"],
      "longitude",
    ),
    latitude: validateSavedPlaceMapPreviewCoordinate(
      item["latitude"],
      "latitude",
    ),
    libraryCategory: category as SavedPlaceMapPreviewLibraryCategory,
    displayCategoryLabel: boundedText(
      item["displayCategoryLabel"],
      1,
      1_024,
      "item.displayCategoryLabel",
    ),
    displayKeywords: parseKeywords(item["displayKeywords"]),
  });
};

export const validateSavedPlaceMapPreviewResponse = (
  value: unknown,
): SavedPlaceMapPreviewResponse => {
  const root = exactObject(value, "response", ["schemaVersion", "items", "page"]);
  if (root["schemaVersion"] !== SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION) {
    return fail("response.schemaVersion is outside the closed contract");
  }
  if (!Array.isArray(root["items"]) || root["items"].length > SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT) {
    return fail("response.items is outside the fixed page bound");
  }
  const items = root["items"].map(validateSavedPlaceMapPreviewItem);
  const cardIds = new Set<string>();
  for (const item of items) {
    if (cardIds.has(item.cardId)) {
      return fail("response.items contains a duplicate cardId");
    }
    cardIds.add(item.cardId);
  }

  const page = exactObject(root["page"], "response.page", ["limit", "nextCursor"]);
  if (page["limit"] !== SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT) {
    return fail("response.page.limit must equal 100");
  }
  const nextCursor = page["nextCursor"] === null
    ? null
    : asciiCursor(page["nextCursor"], "response.page.nextCursor");
  if (items.length < SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT && nextCursor !== null) {
    return fail("a short page must terminate with a null cursor");
  }

  return Object.freeze({
    schemaVersion: SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
    items: Object.freeze(items),
    page: Object.freeze({
      limit: SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT,
      nextCursor,
    }),
  });
};

const parseProblemCode = (value: unknown): SavedPlaceMapPreviewProblemCode => {
  if (
    typeof value !== "string" ||
    !SAVED_PLACE_MAP_PREVIEW_PROBLEM_CODES.includes(
      value as SavedPlaceMapPreviewProblemCode,
    )
  ) {
    return fail("problem.code is outside the closed contract");
  }
  return value as SavedPlaceMapPreviewProblemCode;
};

export const validateSavedPlaceMapPreviewProblem = (
  value: unknown,
  observedStatus: number,
): SavedPlaceMapPreviewProblem => {
  const root = exactObject(value, "problem", [
    "type",
    "title",
    "status",
    "code",
    "retryable",
  ]);
  const code = parseProblemCode(root["code"]);
  const status = SAVED_PLACE_MAP_PREVIEW_PROBLEM_STATUS[code];
  const retryable = SAVED_PLACE_MAP_PREVIEW_PROBLEM_RETRYABLE[code];
  if (
    root["type"] !== SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE ||
    root["title"] !== SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE ||
    root["status"] !== status ||
    root["retryable"] !== retryable ||
    observedStatus !== status
  ) {
    return fail("problem metadata does not match its code and observed status");
  }
  return Object.freeze({
    type: SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE,
    title: SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE,
    status,
    code,
    retryable,
  });
};

const decodeUtf8Fatal = (bytes: Uint8Array): string => {
  if (!(bytes instanceof Uint8Array)) return fail("response body must be bytes");
  if (
    bytes.length >= 3 &&
    bytes[0] === 0xef &&
    bytes[1] === 0xbb &&
    bytes[2] === 0xbf
  ) {
    return fail("response body must not contain a UTF-8 BOM");
  }
  let output = "";
  let index = 0;
  const continuation = (offset: number): number => {
    const byte = bytes[index + offset];
    if (byte === undefined || byte < 0x80 || byte > 0xbf) {
      return fail("response body is not valid UTF-8");
    }
    return byte;
  };
  while (index < bytes.length) {
    const first = bytes[index];
    if (first === undefined) return fail("response body is not valid UTF-8");
    if (first <= 0x7f) {
      output += String.fromCharCode(first);
      index += 1;
    } else if (first >= 0xc2 && first <= 0xdf) {
      const second = continuation(1);
      output += String.fromCodePoint(((first & 0x1f) << 6) | (second & 0x3f));
      index += 2;
    } else if (first >= 0xe0 && first <= 0xef) {
      const second = continuation(1);
      const third = continuation(2);
      if ((first === 0xe0 && second < 0xa0) || (first === 0xed && second > 0x9f)) {
        return fail("response body is not valid UTF-8");
      }
      output += String.fromCodePoint(
        ((first & 0x0f) << 12) | ((second & 0x3f) << 6) | (third & 0x3f),
      );
      index += 3;
    } else if (first >= 0xf0 && first <= 0xf4) {
      const second = continuation(1);
      const third = continuation(2);
      const fourth = continuation(3);
      if ((first === 0xf0 && second < 0x90) || (first === 0xf4 && second > 0x8f)) {
        return fail("response body is not valid UTF-8");
      }
      output += String.fromCodePoint(
        ((first & 0x07) << 18) |
          ((second & 0x3f) << 12) |
          ((third & 0x3f) << 6) |
          (fourth & 0x3f),
      );
      index += 4;
    } else {
      return fail("response body is not valid UTF-8");
    }
  }
  return output;
};

const jsonString = (
  text: string,
  open: number,
): Readonly<{ value: string; next: number }> => {
  let index = open + 1;
  while (index < text.length) {
    if (text[index] === '"') {
      const token = text.slice(open, index + 1);
      try {
        return { value: JSON.parse(token) as string, next: index + 1 };
      } catch {
        return fail("response body contains an invalid string token");
      }
    }
    if (text[index] === "\\") index += 1;
    index += 1;
  }
  return fail("response body contains an unterminated string token");
};

const rejectDuplicateMembers = (text: string): void => {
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
      const parsed = jsonString(text, index);
      const frame = stack.at(-1);
      if (frame?.object === true && frame.expectMember) {
        if (frame.members.has(parsed.value)) {
          return fail("response body contains a duplicate object member");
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
    } else if (character === "}" || character === "]") {
      stack.pop();
    } else if (character === ":") {
      const frame = stack.at(-1);
      if (frame !== undefined) frame.expectMember = false;
    } else if (character === ",") {
      const frame = stack.at(-1);
      if (frame !== undefined) frame.expectMember = frame.object;
    }
    index += 1;
  }
};

const decodeJson = (body: string | Uint8Array): unknown => {
  const text = typeof body === "string" ? body : decodeUtf8Fatal(body);
  if (text.startsWith("\ufeff")) {
    return fail("response body must not contain a UTF-8 BOM");
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text) as unknown;
  } catch {
    return fail("response body must contain exactly one JSON document");
  }
  rejectDuplicateMembers(text);
  return parsed;
};

const parseMediaType = (value: string | null): string | null => {
  if (value === null || /[\u0000-\u001f\u007f,]/u.test(value)) return null;
  const parts = value.split(";").map((part) => part.trim());
  if (parts.length === 1) return parts[0]?.toLowerCase() || null;
  if (
    parts.length === 2 &&
    /^charset=(?:utf-8|"utf-8")$/iu.test(parts[1] ?? "")
  ) {
    return parts[0]?.toLowerCase() || null;
  }
  return null;
};

export const parseSavedPlaceMapPreviewResponse = (
  body: string | Uint8Array,
  observedStatus = 200,
  contentType: string | null = "application/json",
): SavedPlaceMapPreviewResponse => {
  if (observedStatus !== 200 || parseMediaType(contentType) !== "application/json") {
    return fail("success response metadata is outside the contract");
  }
  return validateSavedPlaceMapPreviewResponse(decodeJson(body));
};

export const parseSavedPlaceMapPreviewProblem = (
  body: string | Uint8Array,
  observedStatus: number,
  contentType: string | null = "application/problem+json",
): SavedPlaceMapPreviewProblem => {
  if (parseMediaType(contentType) !== "application/problem+json") {
    return fail("problem response media type is outside the contract");
  }
  return validateSavedPlaceMapPreviewProblem(decodeJson(body), observedStatus);
};

const encodeQueryValue = (value: string): string =>
  encodeURIComponent(value).replace(/[!'()*]/gu, (character) =>
    `%${character.charCodeAt(0).toString(16).toUpperCase()}`,
  );

export const buildSavedPlaceMapPreviewRequest = (
  cursor: unknown = null,
): SavedPlaceMapPreviewRequest => {
  const path = cursor === null
    ? SAVED_PLACE_MAP_PREVIEW_ENDPOINT
    : `${SAVED_PLACE_MAP_PREVIEW_ENDPOINT}?cursor=${encodeQueryValue(
        validateSavedPlaceMapPreviewCursor(cursor),
      )}`;
  return Object.freeze({
    method: SAVED_PLACE_MAP_PREVIEW_METHOD,
    path,
    accept: SAVED_PLACE_MAP_PREVIEW_ACCEPT,
    cache: SAVED_PLACE_MAP_PREVIEW_REQUEST_CACHE,
    deadlineMs: SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS,
  });
};

const baseItem = (item: SavedPlaceMapPreviewItem | Record<string, unknown>): SavedPlaceMapPreviewItem =>
  validateSavedPlaceMapPreviewItem({
    cardId: item["cardId"],
    displayName: item["displayName"],
    longitude: item["longitude"],
    latitude: item["latitude"],
    libraryCategory: item["libraryCategory"],
    displayCategoryLabel: item["displayCategoryLabel"],
    displayKeywords: item["displayKeywords"],
  });

export const validateSavedPlaceMapPreviewV2Item = (
  value: unknown,
): SavedPlaceMapPreviewV2Item => {
  const item = exactObject(value, "item", [
    "cardId", "displayName", "longitude", "latitude", "libraryCategory",
    "displayCategoryLabel", "displayKeywords", "displayAddress",
  ]);
  const address = item["displayAddress"] === null
    ? null
    : boundedText(item["displayAddress"], 1, 1_024, "item.displayAddress");
  if (address !== null && normalizeSavedPlaceCardLibrarySearchV1(address) === "") {
    return fail("item.displayAddress must not be normalized-empty");
  }
  return Object.freeze({ ...baseItem(item), displayAddress: address });
};

export const validateSavedPlaceMapPreviewV2Response = (
  value: unknown,
): SavedPlaceMapPreviewV2Response => {
  const root = exactObject(value, "response", ["schemaVersion", "items", "page"]);
  if (root["schemaVersion"] !== SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION) {
    return fail("response.schemaVersion is outside the v2 contract");
  }
  if (!Array.isArray(root["items"]) || root["items"].length > SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT) {
    return fail("response.items is outside the fixed page bound");
  }
  const items = root["items"].map(validateSavedPlaceMapPreviewV2Item);
  // Reuse all v1 identity, pagination and termination rules without relaxing its shape.
  const legacy = validateSavedPlaceMapPreviewResponse({
    schemaVersion: SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
    items: items.map((item) => baseItem(item)),
    page: root["page"],
  });
  return Object.freeze({
    schemaVersion: SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION,
    items: Object.freeze(items),
    page: legacy.page,
  });
};

export const parseSavedPlaceMapPreviewV2Response = (
  body: string | Uint8Array,
  observedStatus = 200,
  contentType: string | null = "application/json",
): SavedPlaceMapPreviewV2Response => {
  if (observedStatus !== 200 || parseMediaType(contentType) !== "application/json") {
    return fail("success response metadata is outside the contract");
  }
  return validateSavedPlaceMapPreviewV2Response(decodeJson(body));
};

export const buildSavedPlaceMapPreviewV2Request = (
  cursor: unknown = null,
  includeUserConfirmed = false,
  includeMapSaved = false,
): SavedPlaceMapPreviewRequest => {
  if (typeof includeUserConfirmed !== "boolean") {
    return fail("includeUserConfirmed must be a boolean");
  }
  if (typeof includeMapSaved !== "boolean") return fail("includeMapSaved must be a boolean");
  const legacy = buildSavedPlaceMapPreviewRequest(cursor);
  return Object.freeze({
    ...legacy,
    path: `${legacy.path}${cursor === null ? "?" : "&"}includeAddress=true${
      includeUserConfirmed ? "&includeUserConfirmed=true" : ""
    }${includeMapSaved ? "&includeMapSaved=true" : ""}`,
  });
};
