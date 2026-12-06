import {
  SAVED_PLACE_CARD_LIBRARY_CURSOR_MAX_BYTES,
  SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS,
  SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES,
  SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_BYTES,
  SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_LIMIT,
  type SavedPlaceCardLibraryExecutionFilter,
  type SavedPlaceCardLibraryQueryCategory,
  type SavedPlaceCardLibraryQueryV2Input,
} from "./types";

export class SavedPlaceCardLibraryV2ContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceCardLibraryV2ContractViolation";
  }
}

export const failSavedPlaceCardLibraryV2Contract = (message: string): never => {
  throw new SavedPlaceCardLibraryV2ContractViolation(message);
};

export const assertWellFormedUnicode = (
  value: unknown,
  label: string,
): string => {
  if (typeof value !== "string") {
    return failSavedPlaceCardLibraryV2Contract(`${label} must be a string`);
  }
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code >= 0xd800 && code <= 0xdbff) {
      const next = value.charCodeAt(index + 1);
      if (!(next >= 0xdc00 && next <= 0xdfff)) {
        return failSavedPlaceCardLibraryV2Contract(
          `${label} must be well-formed Unicode scalar text`,
        );
      }
      index += 1;
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      return failSavedPlaceCardLibraryV2Contract(
        `${label} must be well-formed Unicode scalar text`,
      );
    }
  }
  return value;
};

export const utf8Bytes = (value: string, label: string): readonly number[] => {
  const candidate = assertWellFormedUnicode(value, label);
  const output: number[] = [];
  for (const character of candidate) {
    const codePoint = character.codePointAt(0);
    if (codePoint === undefined) {
      return failSavedPlaceCardLibraryV2Contract(`${label} is invalid`);
    }
    if (codePoint <= 0x7f) output.push(codePoint);
    else if (codePoint <= 0x7ff) {
      output.push(
        0xc0 | (codePoint >> 6),
        0x80 | (codePoint & 0x3f),
      );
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
  return output;
};

export const utf8Length = (value: string, label: string): number =>
  utf8Bytes(value, label).length;

const isLibraryWhitespace = (codePoint: number): boolean =>
  (codePoint >= 0x0009 && codePoint <= 0x000d) ||
  (codePoint >= 0x001c && codePoint <= 0x0020) ||
  codePoint === 0x0085 ||
  codePoint === 0x00a0 ||
  codePoint === 0x1680 ||
  (codePoint >= 0x2000 && codePoint <= 0x200a) ||
  codePoint === 0x2028 ||
  codePoint === 0x2029 ||
  codePoint === 0x202f ||
  codePoint === 0x205f ||
  codePoint === 0x3000 ||
  codePoint === 0xfeff;

export const normalizeSavedPlaceCardLibrarySearchV1 = (
  value: string,
): string => {
  const normalized = assertWellFormedUnicode(value, "search text").normalize("NFKC");
  let output = "";
  let pendingSpace = false;
  for (const character of normalized) {
    const codePoint = character.codePointAt(0);
    if (codePoint === undefined) {
      return failSavedPlaceCardLibraryV2Contract("search text is invalid");
    }
    if (isLibraryWhitespace(codePoint)) {
      pendingSpace = output.length > 0;
      continue;
    }
    if (pendingSpace) output += " ";
    pendingSpace = false;
    output += codePoint >= 0x41 && codePoint <= 0x5a
      ? String.fromCharCode(codePoint + 0x20)
      : character;
  }
  return output;
};

const validateSearch = (value: unknown): string => {
  const normalized = normalizeSavedPlaceCardLibrarySearchV1(
    assertWellFormedUnicode(value, "query.q"),
  );
  const scalarCount = [...normalized].length;
  const byteCount = utf8Length(normalized, "query.q");
  if (
    normalized.includes("\0") ||
    scalarCount < 2 ||
    scalarCount > 64 ||
    byteCount < 2 ||
    byteCount > 256
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      "query.q is outside the normalized search contract",
    );
  }
  return normalized;
};

const BASE64URL = /^[A-Za-z0-9_-]+$/;
const BASE64URL_ALPHABET =
  "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
const KID = /^[A-Za-z0-9_-]{1,32}$/;

const canonicalBase64UrlDecodedLength = (value: string): number | null => {
  if (!BASE64URL.test(value) || value.length % 4 === 1) return null;
  const remainder = value.length % 4;
  const last = BASE64URL_ALPHABET.indexOf(value.at(-1) ?? "");
  if (
    last < 0 ||
    (remainder === 2 && (last & 0x0f) !== 0) ||
    (remainder === 3 && (last & 0x03) !== 0)
  ) return null;
  return Math.floor((value.length * 6) / 8);
};

export const validateSavedPlaceCardLibraryCursorV2 = (
  value: unknown,
  label = "cursor",
): string => {
  const candidate = assertWellFormedUnicode(value, label);
  if (
    candidate.length < 1 ||
    candidate.length > SAVED_PLACE_CARD_LIBRARY_CURSOR_MAX_BYTES ||
    [...candidate].some(
      (character) => (character.codePointAt(0) ?? 0x80) > 0x7f,
    )
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} exceeds the ASCII cursor envelope`,
    );
  }
  const segments = candidate.split(".");
  if (
    segments.length !== 4 ||
    segments[0] !== "ppcq2" ||
    !KID.test(segments[1] ?? "") ||
    canonicalBase64UrlDecodedLength(segments[2] ?? "") !== 12 ||
    canonicalBase64UrlDecodedLength(segments[3] ?? "") !== 61
  ) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} has invalid outer cursor grammar`,
    );
  }
  return candidate;
};

const enumValue = <T extends string>(
  value: unknown,
  allowed: readonly T[],
  label: string,
): T => {
  if (typeof value !== "string" || !allowed.includes(value as T)) {
    return failSavedPlaceCardLibraryV2Contract(
      `${label} is outside the closed contract`,
    );
  }
  return value as T;
};

const percentEncode = (value: string): string => {
  const hex = "0123456789ABCDEF";
  let output = "";
  for (const byte of utf8Bytes(value, "query value")) {
    const unreserved =
      (byte >= 0x41 && byte <= 0x5a) ||
      (byte >= 0x61 && byte <= 0x7a) ||
      (byte >= 0x30 && byte <= 0x39) ||
      byte === 0x2d ||
      byte === 0x2e ||
      byte === 0x5f ||
      byte === 0x7e;
    if (unreserved) output += String.fromCharCode(byte);
    else {
      output += `%${hex[(byte >> 4) & 0x0f] ?? ""}${hex[byte & 0x0f] ?? ""}`;
    }
  }
  return output;
};

const queryMember = (
  record: Record<PropertyKey, unknown>,
  key: "q" | "category" | "execution" | "cursor" | "limit",
): unknown => {
  const descriptor = Object.getOwnPropertyDescriptor(record, key);
  if (descriptor === undefined) {
    return undefined;
  }
  if (!("value" in descriptor)) {
    return failSavedPlaceCardLibraryV2Contract(
      `query.${key} must be a data property`,
    );
  }
  if (descriptor.value === null || descriptor.value === undefined) return undefined;
  return descriptor.value;
};

export const buildSavedPlaceCardLibraryQueryV2 = (
  input: SavedPlaceCardLibraryQueryV2Input,
): string => {
  if (typeof input !== "object" || input === null || Array.isArray(input)) {
    return failSavedPlaceCardLibraryV2Contract("query must be a non-array object");
  }
  const record = input as Record<PropertyKey, unknown>;
  const allowed = new Set<PropertyKey>([
    "includeUserConfirmed",
    "includeMapSaved",
    "q",
    "category",
    "execution",
    "cursor",
    "limit",
  ]);
  if (Reflect.ownKeys(record).some((key) => !allowed.has(key))) {
    return failSavedPlaceCardLibraryV2Contract("query contains an unknown own key");
  }

  const parts: string[] = [];
  const q = queryMember(record, "q");
  if (q !== undefined) parts.push(`q=${percentEncode(validateSearch(q))}`);

  const category = queryMember(record, "category");
  if (category !== undefined) {
    parts.push(
      `category=${percentEncode(enumValue<SavedPlaceCardLibraryQueryCategory>(
        category,
        SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES,
        "query.category",
      ))}`,
    );
  }

  const execution = queryMember(record, "execution");
  if (execution !== undefined) {
    parts.push(
      `execution=${percentEncode(enumValue<SavedPlaceCardLibraryExecutionFilter>(
        execution,
        SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS,
        "query.execution",
      ))}`,
    );
  }

  const cursor = queryMember(record, "cursor");
  if (cursor !== undefined) {
    parts.push(
      `cursor=${percentEncode(
        validateSavedPlaceCardLibraryCursorV2(cursor, "query.cursor"),
      )}`,
    );
  }

  const limit = queryMember(record, "limit");
  if (limit !== undefined) {
    if (
      typeof limit !== "number" ||
      !Number.isInteger(limit) ||
      Object.is(limit, -0) ||
      limit < 1 ||
      limit > SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_LIMIT
    ) {
      return failSavedPlaceCardLibraryV2Contract(
        "query.limit is outside the closed contract",
      );
    }
    parts.push(`limit=${String(limit)}`);
  }

  if (record.includeUserConfirmed !== undefined) {
    if (record.includeUserConfirmed !== true) return failSavedPlaceCardLibraryV2Contract("includeUserConfirmed must be true when present");
    parts.push("includeUserConfirmed=true");
  }
  if (record.includeMapSaved !== undefined) {
    if (record.includeMapSaved !== true) return failSavedPlaceCardLibraryV2Contract("includeMapSaved must be true when present");
    parts.push("includeMapSaved=true");
  }
  const output = parts.join("&");
  if (output.length > SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_BYTES) {
    return failSavedPlaceCardLibraryV2Contract("query exceeds the raw byte cap");
  }
  return output;
};
