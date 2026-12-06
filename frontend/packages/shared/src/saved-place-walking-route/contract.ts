import {
  SAVED_PLACE_WALKING_ROUTE_ACCEPT,
  SAVED_PLACE_WALKING_ROUTE_CONTENT_TYPE,
  SAVED_PLACE_WALKING_ROUTE_DEFAULT_DEADLINE_MS,
  SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS,
  SAVED_PLACE_WALKING_ROUTE_ENDPOINT,
  SAVED_PLACE_WALKING_ROUTE_METHOD,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_CODES,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_RETRYABLE,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_STATUS,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE,
  SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE,
  SAVED_PLACE_WALKING_ROUTE_REDIRECT,
  SAVED_PLACE_WALKING_ROUTE_REQUEST_CACHE,
  SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
  SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION,
  type SavedPlaceWalkingRouteAttribution,
  type SavedPlaceWalkingRouteContractLimits,
  type SavedPlaceWalkingRouteCoordinate,
  type SavedPlaceWalkingRouteLineString,
  type SavedPlaceWalkingRoutePosition,
  type SavedPlaceWalkingRouteProblem,
  type SavedPlaceWalkingRouteProblemCode,
  type SavedPlaceWalkingRouteRequest,
  type SavedPlaceWalkingRouteResponse,
  type SavedPlaceWalkingRouteResult,
  type SavedPlaceWalkingRouteTransportRequest,
} from "./types";

export class SavedPlaceWalkingRouteContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceWalkingRouteContractViolation";
  }
}

const fail = (message: string): never => {
  throw new SavedPlaceWalkingRouteContractViolation(message);
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/u;
const LIMIT_KEYS = [
  "requestBodyMaxBytes",
  "successBodyMaxBytes",
  "problemBodyMaxBytes",
  "geometryCoordinateMax",
  "attributionDisplayTextMaxBytes",
] as const satisfies readonly (keyof SavedPlaceWalkingRouteContractLimits)[];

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
    if (code >= 0xd800 && code <= 0xdbff) {
      const low = value.charCodeAt(index + 1);
      if (low < 0xdc00 || low > 0xdfff) {
        return fail(`${label} must contain well-formed Unicode`);
      }
      index += 1;
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      return fail(`${label} must contain well-formed Unicode`);
    }
  }
  return value;
};

export const savedPlaceWalkingRouteUtf8Length = (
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

const positiveSafeInteger = (value: unknown, label: string): number => {
  if (!Number.isSafeInteger(value) || (value as number) <= 0) {
    return fail(`${label} must be a positive safe integer`);
  }
  return value as number;
};

export const resolveSavedPlaceWalkingRouteContractLimits = (
  overrides: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteContractLimits => {
  if (
    typeof overrides !== "object" ||
    overrides === null ||
    Array.isArray(overrides)
  ) {
    return fail("contract limits must be an object");
  }
  const ownKeys = Reflect.ownKeys(overrides);
  if (
    ownKeys.some(
      (key) =>
        typeof key !== "string" ||
        !LIMIT_KEYS.includes(key as keyof SavedPlaceWalkingRouteContractLimits),
    )
  ) {
    return fail("contract limits contain an unknown field");
  }
  const resolved = {
    ...SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS,
    ...overrides,
  };
  const limits = Object.freeze({
    requestBodyMaxBytes: positiveSafeInteger(
      resolved.requestBodyMaxBytes,
      "requestBodyMaxBytes",
    ),
    successBodyMaxBytes: positiveSafeInteger(
      resolved.successBodyMaxBytes,
      "successBodyMaxBytes",
    ),
    problemBodyMaxBytes: positiveSafeInteger(
      resolved.problemBodyMaxBytes,
      "problemBodyMaxBytes",
    ),
    geometryCoordinateMax: positiveSafeInteger(
      resolved.geometryCoordinateMax,
      "geometryCoordinateMax",
    ),
    attributionDisplayTextMaxBytes: positiveSafeInteger(
      resolved.attributionDisplayTextMaxBytes,
      "attributionDisplayTextMaxBytes",
    ),
  });
  if (limits.geometryCoordinateMax < 2) {
    return fail("geometryCoordinateMax must allow at least two positions");
  }
  return limits;
};

export const validateSavedPlaceWalkingRouteCardId = (
  value: unknown,
): string => {
  const candidate = assertWellFormedText(value, "cardId");
  return UUID.test(candidate)
    ? candidate
    : fail("cardId must be a canonical lowercase UUID");
};

const coordinate = (value: unknown, axis: "longitude" | "latitude"): number => {
  const minimum = axis === "longitude" ? -180 : -90;
  const maximum = axis === "longitude" ? 180 : 90;
  if (
    typeof value !== "number" ||
    !Number.isFinite(value) ||
    Object.is(value, -0) ||
    value < minimum ||
    value > maximum
  ) {
    return fail(
      `${axis} must be a finite, range-valid non-negative-zero number`,
    );
  }
  return value;
};

export const validateSavedPlaceWalkingRoutePosition = (
  value: unknown,
  label = "position",
): SavedPlaceWalkingRoutePosition => {
  const root = exactObject(value, label, ["longitude", "latitude"]);
  return Object.freeze({
    longitude: coordinate(root["longitude"], "longitude"),
    latitude: coordinate(root["latitude"], "latitude"),
  });
};

const safeInteger = (value: unknown, label: string): number => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 0) {
    return fail(`${label} must be a non-negative JavaScript-safe integer`);
  }
  return value;
};

export const validateSavedPlaceWalkingRouteAttribution = (
  value: unknown,
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteAttribution => {
  const root = exactObject(value, "route.attribution", ["displayText"]);
  const displayText = assertWellFormedText(
    root["displayText"],
    "route.attribution.displayText",
  );
  const maximum =
    resolveSavedPlaceWalkingRouteContractLimits(
      limits,
    ).attributionDisplayTextMaxBytes;
  if (
    displayText.length === 0 ||
    displayText.trim() !== displayText ||
    savedPlaceWalkingRouteUtf8Length(
      displayText,
      "route.attribution.displayText",
    ) > maximum ||
    /[\u0000-\u001f\u007f-\u009f\u2028\u2029]/u.test(displayText)
  ) {
    return fail(
      "route.attribution.displayText must be bounded safe plain text",
    );
  }
  return Object.freeze({ displayText });
};

export const validateSavedPlaceWalkingRouteLineString = (
  value: unknown,
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteLineString => {
  const root = exactObject(value, "route.geometry", ["type", "coordinates"]);
  if (root["type"] !== "LineString") {
    return fail("route.geometry.type must be LineString");
  }
  const coordinates = root["coordinates"];
  const maximum =
    resolveSavedPlaceWalkingRouteContractLimits(limits).geometryCoordinateMax;
  if (
    !Array.isArray(coordinates) ||
    coordinates.length < 2 ||
    coordinates.length > maximum
  ) {
    return fail("route.geometry.coordinates is outside the configured bound");
  }
  const validated = coordinates.map((candidate, index) => {
    if (!Array.isArray(candidate) || candidate.length !== 2) {
      return fail(`route.geometry.coordinates[${index}] must be a 2D position`);
    }
    return Object.freeze([
      coordinate(candidate[0], "longitude"),
      coordinate(candidate[1], "latitude"),
    ]) as SavedPlaceWalkingRouteCoordinate;
  });
  return Object.freeze({
    type: "LineString",
    coordinates: Object.freeze(validated),
  });
};

export const validateSavedPlaceWalkingRouteRequest = (
  value: unknown,
): SavedPlaceWalkingRouteRequest => {
  const root = exactObject(value, "request", [
    "schemaVersion",
    "cardId",
    "origin",
  ]);
  if (
    root["schemaVersion"] !== SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION
  ) {
    return fail("request.schemaVersion is outside the closed contract");
  }
  return Object.freeze({
    schemaVersion: SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
    cardId: validateSavedPlaceWalkingRouteCardId(root["cardId"]),
    origin: validateSavedPlaceWalkingRoutePosition(
      root["origin"],
      "request.origin",
    ),
  });
};

export const validateSavedPlaceWalkingRouteResponse = (
  value: unknown,
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteResponse => {
  const root = exactObject(value, "response", ["schemaVersion", "route"]);
  if (root["schemaVersion"] !== SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION) {
    return fail("response.schemaVersion is outside the closed contract");
  }
  const route = exactObject(root["route"], "route", [
    "mode",
    "distanceMeters",
    "durationSeconds",
    "geometry",
    "provider",
    "attribution",
  ]);
  if (route["mode"] !== "WALK") return fail("route.mode must be WALK");
  if (route["provider"] !== "KAKAO_MAP") {
    return fail("route.provider must be KAKAO_MAP");
  }
  const validatedRoute: SavedPlaceWalkingRouteResult = Object.freeze({
    mode: "WALK",
    distanceMeters: safeInteger(
      route["distanceMeters"],
      "route.distanceMeters",
    ),
    durationSeconds: safeInteger(
      route["durationSeconds"],
      "route.durationSeconds",
    ),
    geometry: validateSavedPlaceWalkingRouteLineString(
      route["geometry"],
      limits,
    ),
    provider: "KAKAO_MAP",
    attribution: validateSavedPlaceWalkingRouteAttribution(
      route["attribution"],
      limits,
    ),
  });
  return Object.freeze({
    schemaVersion: SAVED_PLACE_WALKING_ROUTE_SCHEMA_VERSION,
    route: validatedRoute,
  });
};

const problemCode = (value: unknown): SavedPlaceWalkingRouteProblemCode => {
  if (
    typeof value !== "string" ||
    !SAVED_PLACE_WALKING_ROUTE_PROBLEM_CODES.includes(
      value as SavedPlaceWalkingRouteProblemCode,
    )
  ) {
    return fail("problem.code is outside the closed contract");
  }
  return value as SavedPlaceWalkingRouteProblemCode;
};

export const validateSavedPlaceWalkingRouteProblem = (
  value: unknown,
  observedStatus: number,
): SavedPlaceWalkingRouteProblem => {
  const root = exactObject(value, "problem", [
    "type",
    "title",
    "status",
    "code",
    "retryable",
  ]);
  const code = problemCode(root["code"]);
  const status = SAVED_PLACE_WALKING_ROUTE_PROBLEM_STATUS[code];
  const retryable = SAVED_PLACE_WALKING_ROUTE_PROBLEM_RETRYABLE[code];
  if (
    root["type"] !== SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE ||
    root["title"] !== SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE ||
    root["status"] !== status ||
    root["retryable"] !== retryable ||
    observedStatus !== status
  ) {
    return fail("problem metadata does not match its code and observed status");
  }
  return Object.freeze({
    type: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TYPE,
    title: SAVED_PLACE_WALKING_ROUTE_PROBLEM_TITLE,
    status,
    code,
    retryable,
  });
};

const decodeUtf8Fatal = (bytes: Uint8Array, label: string): string => {
  let output = "";
  let index = 0;
  const continuation = (offset: number): number => {
    const byte = bytes[index + offset];
    if (byte === undefined || byte < 0x80 || byte > 0xbf) {
      return fail(`${label} is not valid UTF-8`);
    }
    return byte;
  };
  while (index < bytes.length) {
    const first = bytes[index];
    if (first === undefined) return fail(`${label} is not valid UTF-8`);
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
      if (
        (first === 0xe0 && second < 0xa0) ||
        (first === 0xed && second > 0x9f)
      ) {
        return fail(`${label} is not valid UTF-8`);
      }
      output += String.fromCodePoint(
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
        return fail(`${label} is not valid UTF-8`);
      }
      output += String.fromCodePoint(
        ((first & 0x07) << 18) |
          ((second & 0x3f) << 12) |
          ((third & 0x3f) << 6) |
          (fourth & 0x3f),
      );
      index += 4;
    } else {
      return fail(`${label} is not valid UTF-8`);
    }
  }
  return output;
};

const bodyText = (
  body: string | Uint8Array,
  maximumBytes: number,
  label: string,
): string => {
  if (body instanceof Uint8Array && body.length > maximumBytes) {
    return fail(`${label} exceeds its configured byte bound`);
  }
  const text =
    typeof body === "string"
      ? assertWellFormedText(body, label)
      : body instanceof Uint8Array
        ? decodeUtf8Fatal(body, label)
        : fail(`${label} must be a string or Uint8Array`);
  const length =
    typeof body === "string"
      ? savedPlaceWalkingRouteUtf8Length(text, label)
      : body.length;
  if (length > maximumBytes)
    return fail(`${label} exceeds its configured byte bound`);
  if (text.startsWith("\ufeff"))
    return fail(`${label} must not contain a UTF-8 BOM`);
  return text;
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
        return fail("JSON body contains an invalid string token");
      }
    }
    if (text[index] === "\\") index += 1;
    index += 1;
  }
  return fail("JSON body contains an unterminated string token");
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
          return fail("JSON body contains a duplicate object member");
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

const decodeJson = (
  body: string | Uint8Array,
  maximumBytes: number,
  label: string,
): unknown => {
  const text = bodyText(body, maximumBytes, label);
  let value: unknown;
  try {
    value = JSON.parse(text) as unknown;
  } catch {
    return fail(`${label} must contain exactly one JSON document`);
  }
  rejectDuplicateMembers(text);
  return value;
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

export const parseSavedPlaceWalkingRouteRequest = (
  body: string | Uint8Array,
  contentType: string | null = "application/json",
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteRequest => {
  const resolved = resolveSavedPlaceWalkingRouteContractLimits(limits);
  if (parseMediaType(contentType) !== "application/json") {
    return fail("request media type is outside the contract");
  }
  return validateSavedPlaceWalkingRouteRequest(
    decodeJson(body, resolved.requestBodyMaxBytes, "request body"),
  );
};

export const parseSavedPlaceWalkingRouteResponse = (
  body: string | Uint8Array,
  observedStatus = 200,
  contentType: string | null = "application/json",
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteResponse => {
  const resolved = resolveSavedPlaceWalkingRouteContractLimits(limits);
  if (
    observedStatus !== 200 ||
    parseMediaType(contentType) !== "application/json"
  ) {
    return fail("success response metadata is outside the contract");
  }
  return validateSavedPlaceWalkingRouteResponse(
    decodeJson(body, resolved.successBodyMaxBytes, "success body"),
    resolved,
  );
};

export const parseSavedPlaceWalkingRouteProblem = (
  body: string | Uint8Array,
  observedStatus: number,
  contentType: string | null = "application/problem+json",
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): SavedPlaceWalkingRouteProblem => {
  const resolved = resolveSavedPlaceWalkingRouteContractLimits(limits);
  if (parseMediaType(contentType) !== "application/problem+json") {
    return fail("problem response media type is outside the contract");
  }
  return validateSavedPlaceWalkingRouteProblem(
    decodeJson(body, resolved.problemBodyMaxBytes, "problem body"),
    observedStatus,
  );
};

export const buildSavedPlaceWalkingRouteRequest = (
  cardId: unknown,
  origin: unknown,
): SavedPlaceWalkingRouteRequest =>
  validateSavedPlaceWalkingRouteRequest({
    schemaVersion: SAVED_PLACE_WALKING_ROUTE_REQUEST_SCHEMA_VERSION,
    cardId,
    origin,
  });

export const serializeSavedPlaceWalkingRouteRequest = (
  request: unknown,
  limits: Partial<SavedPlaceWalkingRouteContractLimits> = {},
): string => {
  const validated = validateSavedPlaceWalkingRouteRequest(request);
  const body = JSON.stringify(validated);
  const maximum =
    resolveSavedPlaceWalkingRouteContractLimits(limits).requestBodyMaxBytes;
  if (savedPlaceWalkingRouteUtf8Length(body, "request body") > maximum) {
    return fail("request body exceeds its configured byte bound");
  }
  return body;
};

export const buildSavedPlaceWalkingRouteTransportRequest = (
  cardId: unknown,
  origin: unknown,
  options: Readonly<{
    deadlineMs?: number;
    limits?: Partial<SavedPlaceWalkingRouteContractLimits>;
  }> = {},
): SavedPlaceWalkingRouteTransportRequest => {
  const deadlineMs = positiveSafeInteger(
    options.deadlineMs ?? SAVED_PLACE_WALKING_ROUTE_DEFAULT_DEADLINE_MS,
    "deadlineMs",
  );
  const request = buildSavedPlaceWalkingRouteRequest(cardId, origin);
  return Object.freeze({
    method: SAVED_PLACE_WALKING_ROUTE_METHOD,
    path: SAVED_PLACE_WALKING_ROUTE_ENDPOINT,
    accept: SAVED_PLACE_WALKING_ROUTE_ACCEPT,
    contentType: SAVED_PLACE_WALKING_ROUTE_CONTENT_TYPE,
    cache: SAVED_PLACE_WALKING_ROUTE_REQUEST_CACHE,
    redirect: SAVED_PLACE_WALKING_ROUTE_REDIRECT,
    deadlineMs,
    body: serializeSavedPlaceWalkingRouteRequest(request, options.limits),
  });
};
