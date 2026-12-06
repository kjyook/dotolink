import {
  SAVED_PLACE_CARD_MAX_ITEMS,
  SAVED_PLACE_CARD_MAX_REVISION,
  SAVED_PLACE_CARD_OUTCOMES,
  SAVED_PLACE_CARD_PROBLEM_CODES,
  SAVED_PLACE_CARD_PROBLEM_RETRYABLE,
  SAVED_PLACE_CARD_PROBLEM_STATUS,
  savedPlaceCardProblemTitle,
  SAVED_PLACE_CARD_PROBLEM_TYPE,
  SAVED_PLACE_CARD_PROOF_MAX_BYTES,
  SAVED_PLACE_CARD_REQUEST_MAX_BYTES,
  SAVED_PLACE_CARD_SCHEMA_VERSION,
  type SavedPlaceCardBatchItem,
  type SavedPlaceCardBatchOutcome,
  type SavedPlaceCardBatchRequest,
  type SavedPlaceCardBatchResponse,
  type SavedPlaceCardProblem,
  type SavedPlaceCardProblemCode,
} from "./types";

export class SavedPlaceCardContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceCardContractViolation";
  }
}

const fail = (message: string): never => {
  throw new SavedPlaceCardContractViolation(message);
};

const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_V4_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const KEY_ID_PATTERN = /^[A-Za-z0-9_-]{1,32}$/;
const BASE64_URL_PATTERN = /^[A-Za-z0-9_-]+$/;
const BASE64_URL_ALPHABET =
  "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

// Stable union of Java/ECMAScript/Unicode blank code points. This explicit set
// keeps public request acceptance identical across the Backend and Shared.
const isContractWhitespace = (codePoint: number): boolean =>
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

const isContractBlank = (value: string): boolean =>
  value.length === 0 ||
  [...value].every((character) =>
    isContractWhitespace(character.codePointAt(0) ?? -1),
  );

const exactObject = (
  value: unknown,
  label: string,
  keys: readonly string[],
): Record<string, unknown> => {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return fail(`${label} must be an object`);
  }
  const record = value as Record<string, unknown>;
  const actual = Object.keys(record);
  if (
    actual.length !== keys.length ||
    actual.some((key) => !keys.includes(key)) ||
    keys.some((key) => !Object.hasOwn(record, key))
  ) {
    return fail(`${label} must contain the exact contract fields`);
  }
  return record;
};

const requireString = (value: unknown, label: string): string => {
  if (typeof value !== "string") return fail(`${label} must be a string`);
  return value;
};

const requireInteger = (value: unknown, label: string): number => {
  if (typeof value !== "number" || !Number.isInteger(value)) {
    return fail(`${label} must be an integer`);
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

const utf8ByteLength = (value: string): number => {
  let bytes = 0;
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code <= 0x7f) bytes += 1;
    else if (code <= 0x7ff) bytes += 2;
    else if (code >= 0xd800 && code <= 0xdbff) {
      const next = value.charCodeAt(index + 1);
      if (next < 0xdc00 || next > 0xdfff) {
        return fail("string is not well-formed Unicode");
      }
      bytes += 4;
      index += 1;
    } else if (code >= 0xdc00 && code <= 0xdfff) {
      return fail("string is not well-formed Unicode");
    } else bytes += 3;
  }
  return bytes;
};

const canonicalBase64UrlDecodedLength = (value: string): number | null => {
  if (!BASE64_URL_PATTERN.test(value) || value.length % 4 === 1) return null;
  const remainder = value.length % 4;
  const last = BASE64_URL_ALPHABET.indexOf(value.at(-1) ?? "");
  if (last < 0 || (remainder === 2 && (last & 0x0f) !== 0)) return null;
  if (remainder === 3 && (last & 0x03) !== 0) return null;
  return Math.floor((value.length * 6) / 8);
};

export const parseCanonicalSaveProof = (value: unknown): string => {
  const proof = requireString(value, "request.saveProof");
  if (
    proof.length === 0 ||
    utf8ByteLength(proof) > SAVED_PLACE_CARD_PROOF_MAX_BYTES ||
    [...proof].some((character) => character.codePointAt(0)! > 0x7f)
  ) {
    return fail("request.saveProof exceeds the ASCII envelope");
  }
  const segments = proof.split(".");
  if (
    segments.length !== 4 ||
    segments[0] !== "ppsp1" ||
    !KEY_ID_PATTERN.test(segments[1] ?? "")
  ) {
    return fail("request.saveProof has invalid outer grammar");
  }
  const nonce = segments[2] ?? "";
  const ciphertext = segments[3] ?? "";
  const nonceBytes = canonicalBase64UrlDecodedLength(nonce);
  const ciphertextBytes = canonicalBase64UrlDecodedLength(ciphertext);
  if (
    nonce.length !== 16 ||
    nonceBytes !== 12 ||
    ciphertextBytes === null ||
    ciphertextBytes < 17 ||
    ciphertextBytes > 98_320
  ) {
    return fail("request.saveProof has invalid canonical base64url segments");
  }
  return proof;
};

export const parseSavedPlaceCardBatchRequest = (
  value: unknown,
): SavedPlaceCardBatchRequest => {
  const record = exactObject(value, "request", [
    "saveProof",
    "selectedCandidateIds",
    "idempotencyKey",
  ]);
  if (!Array.isArray(record["selectedCandidateIds"])) {
    return fail("request.selectedCandidateIds must be an array");
  }
  const selectedCandidateIds = record["selectedCandidateIds"].map(
    (entry, index) => {
      const candidateId = requireString(
        entry,
        `request.selectedCandidateIds[${String(index)}]`,
      );
      if (isContractBlank(candidateId)) {
        return fail("request candidate IDs must be nonblank");
      }
      return candidateId;
    },
  );
  if (
    selectedCandidateIds.length < 1 ||
    selectedCandidateIds.length > SAVED_PLACE_CARD_MAX_ITEMS ||
    new Set(selectedCandidateIds).size !== selectedCandidateIds.length
  ) {
    return fail("request candidate IDs must contain one to ten unique values");
  }
  const idempotencyKey = requireString(
    record["idempotencyKey"],
    "request.idempotencyKey",
  );
  if (!UUID_V4_PATTERN.test(idempotencyKey)) {
    return fail("request.idempotencyKey must be a canonical lowercase UUID v4");
  }
  return {
    saveProof: parseCanonicalSaveProof(record["saveProof"]),
    selectedCandidateIds,
    idempotencyKey,
  };
};

const parseItem = (value: unknown, index: number): SavedPlaceCardBatchItem => {
  const record = exactObject(value, `response.items[${String(index)}]`, [
    "selectionIndex",
    "cardId",
    "outcome",
    "revision",
  ]);
  const selectionIndex = requireInteger(
    record["selectionIndex"],
    `response.items[${String(index)}].selectionIndex`,
  );
  if (selectionIndex !== index) {
    return fail("response selection indexes must be contiguous request order");
  }
  const cardId = requireString(
    record["cardId"],
    `response.items[${String(index)}].cardId`,
  );
  if (!UUID_PATTERN.test(cardId)) {
    return fail("response cardId must be a canonical lowercase UUID");
  }
  const revision = requireInteger(
    record["revision"],
    `response.items[${String(index)}].revision`,
  );
  if (
    !Number.isSafeInteger(revision) ||
    revision < 1 ||
    revision > SAVED_PLACE_CARD_MAX_REVISION
  ) {
    return fail("response revision is outside the JavaScript-safe contract");
  }
  return {
    selectionIndex,
    cardId,
    outcome: requireEnum<SavedPlaceCardBatchOutcome>(
      record["outcome"],
      `response.items[${String(index)}].outcome`,
      SAVED_PLACE_CARD_OUTCOMES,
    ),
    revision,
  };
};

export const parseSavedPlaceCardBatchResponse = (
  value: unknown,
): SavedPlaceCardBatchResponse => {
  const record = exactObject(value, "response", ["schemaVersion", "items"]);
  if (record["schemaVersion"] !== SAVED_PLACE_CARD_SCHEMA_VERSION) {
    return fail("response.schemaVersion is invalid");
  }
  if (!Array.isArray(record["items"])) {
    return fail("response.items must be an array");
  }
  if (
    record["items"].length < 1 ||
    record["items"].length > SAVED_PLACE_CARD_MAX_ITEMS
  ) {
    return fail("response.items is outside the batch bound");
  }
  return {
    schemaVersion: SAVED_PLACE_CARD_SCHEMA_VERSION,
    items: record["items"].map(parseItem),
  };
};

export const parseSavedPlaceCardProblem = (
  value: unknown,
  observedStatus: number,
): SavedPlaceCardProblem => {
  const record = exactObject(value, "problem", [
    "type",
    "title",
    "status",
    "code",
    "retryable",
  ]);
  const code = requireEnum<SavedPlaceCardProblemCode>(
    record["code"],
    "problem.code",
    SAVED_PLACE_CARD_PROBLEM_CODES,
  );
  const status = requireInteger(record["status"], "problem.status");
  if (
    record["type"] !== SAVED_PLACE_CARD_PROBLEM_TYPE ||
    record["title"] !== savedPlaceCardProblemTitle(code) ||
    typeof record["retryable"] !== "boolean" ||
    status !== observedStatus ||
    status !== SAVED_PLACE_CARD_PROBLEM_STATUS[code] ||
    record["retryable"] !== SAVED_PLACE_CARD_PROBLEM_RETRYABLE[code]
  ) {
    return fail("problem status/code/retryable tuple is invalid");
  }
  return {
    type: SAVED_PLACE_CARD_PROBLEM_TYPE,
    title: savedPlaceCardProblemTitle(code),
    status,
    code,
    retryable: SAVED_PLACE_CARD_PROBLEM_RETRYABLE[code],
  };
};

const decodeUtf8Fatal = (bytes: Uint8Array): string => {
  let text = "";
  let index = 0;
  const continuation = (offset: number): number => {
    const byte = bytes[index + offset];
    if (byte === undefined || byte < 0x80 || byte > 0xbf) {
      return fail("saved-place JSON is not valid UTF-8");
    }
    return byte;
  };
  while (index < bytes.length) {
    const first = bytes[index];
    if (first === undefined) return fail("saved-place JSON is not valid UTF-8");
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
        return fail("saved-place JSON is not valid UTF-8");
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
        return fail("saved-place JSON is not valid UTF-8");
      }
      text += String.fromCodePoint(
        ((first & 0x07) << 18) |
          ((second & 0x3f) << 12) |
          ((third & 0x3f) << 6) |
          (fourth & 0x3f),
      );
      index += 4;
    } else return fail("saved-place JSON is not valid UTF-8");
  }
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
          return fail("saved-place JSON contains a duplicate member");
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

export const decodeSavedPlaceCardJson = (
  bytes: Uint8Array,
  body: "request" | "response" | "problem",
): unknown => {
  if (body === "request" && bytes.length > SAVED_PLACE_CARD_REQUEST_MAX_BYTES) {
    return fail("saved-place request exceeds the decoded-body cap");
  }
  const text = decodeUtf8Fatal(bytes);
  requireUniqueJsonMembers(text);
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return fail("saved-place body is not one JSON document");
  }
};
