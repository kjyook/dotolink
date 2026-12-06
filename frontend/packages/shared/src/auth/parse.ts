/**
 * Strict fail-closed parsers for the auth v1 wire contract.
 *
 * Every parser accepts exactly the approved field set. Unknown, missing or
 * wrongly-typed input is rejected before a caller can act on it, so a drifting
 * server or a hostile response cannot widen the client contract.
 *
 * Duplicate JSON members are the one violation an object-level parser cannot
 * see, because the platform collapses them while decoding. Callers reach that
 * check through {@link decodeAuthJson}, which works on the raw bytes.
 */

import {
  ACCOUNT_DELETION_STATES,
  AUTH_ACCESS_TOKEN_PREFIX,
  AUTH_CHANNELS,
  AUTH_NATIVE_TICKET_PREFIX,
  AUTH_REFRESH_REQUEST_ID_PREFIX,
  AUTH_REFRESH_TOKEN_PREFIX,
  AUTH_SIGNUP_TICKET_PREFIX,
  AUTH_PROBLEM_CODES,
  AUTH_PROBLEM_RETRYABLE,
  AUTH_PROBLEM_STATUS,
  AUTH_PROBLEM_TITLE,
  AUTH_PROBLEM_TYPE,
  AUTH_PROVIDERS,
  AUTH_RETURN_TARGETS,
  AUTH_SCHEMA_VERSION,
  AUTH_SIGNUP_CONTINUATION_STATES,
  type AccountDeletionAccepted,
  type AccountDeletionProviderActionRequired,
  type AppleLoginAttemptCreated,
  type AppleLoginCompleteRequest,
  type AppleLoginCompleted,
  type NativeLoginAttemptRequest,
  type KakaoNativeCapabilities,
  type KakaoNativeLoginAttemptCreated,
  type KakaoNativeLoginCompleteRequest,
  type KakaoNativeLoginCompleted,
  type AccountDeletionRequest,
  type AuthBootstrap,
  type AuthPolicyAcceptance,
  type AuthPolicyMetadata,
  type AuthProblem,
  type AuthProblemCode,
  type AuthProvider,
  type AuthReturnTarget,
  type AuthenticatedAccount,
  type LoginAttemptCreated,
  type LoginAttemptRequest,
  type NativeRefreshRequest,
  type NativeSessionTokens,
  type NativeTicketExchangeRequest,
  type SignupCancelRequest,
  type SignupCompleteRequest,
  type SignupContinuationState,
} from "./types";

/** Thrown for every contract violation. Carries no response payload. */
export class AuthContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "AuthContractViolation";
  }
}

const fail = (message: string): never => {
  throw new AuthContractViolation(message);
};

/**
 * Decode UTF-8 without replacement characters.
 *
 * `Response.text()` and other forgiving decoders replace malformed input with
 * U+FFFD before a JSON parser can see it. Auth JSON must reject that byte
 * sequence instead, both to preserve the approved UTF-8 boundary and to keep
 * TypeScript consumers aligned with a strict Java decoder. This implementation
 * is intentionally local and pure so the shared package does not depend on a
 * browser, Node or React Native text-decoding global.
 */
const decodeUtf8Fatal = (bytes: Uint8Array, label: string): string => {
  let text = "";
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
    if (first === undefined) {
      return fail(`${label} is not valid UTF-8`);
    }
    if (first <= 0x7f) {
      text += String.fromCharCode(first);
      index += 1;
      continue;
    }

    if (first >= 0xc2 && first <= 0xdf) {
      const second = continuation(1);
      text += String.fromCodePoint(((first & 0x1f) << 6) | (second & 0x3f));
      index += 2;
      continue;
    }

    if (first >= 0xe0 && first <= 0xef) {
      const second = continuation(1);
      const third = continuation(2);
      if (
        (first === 0xe0 && second < 0xa0) ||
        (first === 0xed && second > 0x9f)
      ) {
        return fail(`${label} is not valid UTF-8`);
      }
      text += String.fromCodePoint(
        ((first & 0x0f) << 12) | ((second & 0x3f) << 6) | (third & 0x3f),
      );
      index += 3;
      continue;
    }

    if (first >= 0xf0 && first <= 0xf4) {
      const second = continuation(1);
      const third = continuation(2);
      const fourth = continuation(3);
      if (
        (first === 0xf0 && second < 0x90) ||
        (first === 0xf4 && second > 0x8f)
      ) {
        return fail(`${label} is not valid UTF-8`);
      }
      text += String.fromCodePoint(
        ((first & 0x07) << 18) |
          ((second & 0x3f) << 12) |
          ((third & 0x3f) << 6) |
          (fourth & 0x3f),
      );
      index += 4;
      continue;
    }

    return fail(`${label} is not valid UTF-8`);
  }

  return text;
};

/**
 * Read one JSON string literal starting at the opening quote and return its
 * decoded value with the index just past the closing quote.
 *
 * The text has already survived `JSON.parse`, so every escape here is
 * well-formed and the only job is to decode it the same way the platform did.
 * Decoding matters because `"a"` and `"a"` are the same member name.
 */
const readJsonString = (
  text: string,
  open: number,
): { readonly value: string; readonly next: number } => {
  let value = "";
  let index = open + 1;
  while (index < text.length) {
    const char = text[index];
    if (char === '"') {
      return { value, next: index + 1 };
    }
    if (char !== "\\") {
      value += char;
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
    const simple: Record<string, string> = {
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

/**
 * Reject a JSON document that names the same member twice in any object.
 *
 * `JSON.parse` keeps the last occurrence and drops the rest, so a payload whose
 * final duplicate is canonical becomes indistinguishable from a conforming one
 * by the time an object-level parser sees it. The approved contract requires
 * duplicate JSON fields to fail closed, and a Java consumer reading the same
 * bytes may keep the first occurrence instead, so the two sides would disagree
 * about a document both accepted. Only a grammar walk before object decoding
 * can catch that, so callers enter this check through the raw-byte boundary.
 *
 * The scan is a JSON-grammar walk, not a pattern match: a member name can appear
 * inside a string value, and a substring search would reject valid documents.
 */
const requireUniqueJsonMembers = (text: string, label: string): void => {
  interface Frame {
    readonly isObject: boolean;
    readonly members: Set<string>;
    expectMember: boolean;
  }
  const stack: Frame[] = [];
  let index = 0;
  while (index < text.length) {
    const char = text[index];
    if (char === '"') {
      const { value, next } = readJsonString(text, index);
      const frame = stack[stack.length - 1];
      if (frame?.isObject === true && frame.expectMember) {
        if (frame.members.has(value)) {
          fail(`${label} contains a duplicate member name`);
        }
        frame.members.add(value);
      }
      index = next;
      continue;
    }
    if (char === "{" || char === "[") {
      stack.push({
        isObject: char === "{",
        members: new Set<string>(),
        expectMember: char === "{",
      });
    } else if (char === "}" || char === "]") {
      stack.pop();
    } else if (char === ":") {
      const frame = stack[stack.length - 1];
      if (frame !== undefined) {
        frame.expectMember = false;
      }
    } else if (char === ",") {
      const frame = stack[stack.length - 1];
      if (frame !== undefined) {
        frame.expectMember = frame.isObject;
      }
    }
    index += 1;
  }
};

/** Approved byte maxima, by body class. */
const BODY_MAX_BYTES = { success: 32 * 1024, problem: 8 * 1024 } as const;

/**
 * Decode an auth body from its raw bytes.
 *
 * Callers that hand the platform's already-decoded value to a parser skip the
 * duplicate-member check, because the platform has collapsed duplicates by then.
 * Decoding through here first keeps that check available, so prefer
 * `parseAuthProblem(decodeAuthJson(bytes, "problem"), status)` over
 * `response.json()` or `Response.text()`.
 *
 * The body class picks which approved maximum applies, and the length is checked
 * before anything else touches the bytes. A padded body is out of contract
 * however canonical it looks once parsed, and refusing it first means a hostile
 * response cannot make a client decode and scan megabytes to find that out.
 *
 * The two classes are the approved response maxima. Requests are bounded per
 * endpoint and far more tightly, and the server owns that rejection, so neither
 * class stands in for a request bound.
 */
export const decodeAuthJson = (
  bytes: Uint8Array,
  body: "success" | "problem",
  label = "Auth JSON body",
): unknown => {
  const max = BODY_MAX_BYTES[body];
  if (bytes.length > max) {
    return fail(`${label} must be at most ${String(max)} bytes`);
  }
  const text = decodeUtf8Fatal(bytes, label);
  let decoded: unknown;
  try {
    decoded = JSON.parse(text);
  } catch {
    return fail(`${label} is not well-formed JSON`);
  }
  requireUniqueJsonMembers(text, label);
  return decoded;
};

const isPlainObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/** Accept an object whose key set is exactly `keys`, in any order. */
const exactObject = (
  value: unknown,
  keys: readonly string[],
  label: string,
): Record<string, unknown> => {
  if (!isPlainObject(value)) {
    return fail(`${label} must be a JSON object`);
  }
  const actual = Object.keys(value).sort();
  const expected = [...keys].sort();
  if (actual.length !== expected.length) {
    return fail(
      `${label} must have exactly ${String(expected.length)} fields, received ${String(actual.length)}`,
    );
  }
  for (let index = 0; index < expected.length; index += 1) {
    if (actual[index] !== expected[index]) {
      return fail(`${label} has an unknown or missing field`);
    }
  }
  return value;
};

const requireString = (value: unknown, label: string): string => {
  if (typeof value !== "string") {
    return fail(`${label} must be a string`);
  }
  return value;
};

const requireNonBlankString = (value: unknown, label: string): string => {
  const text = requireString(value, label);
  if (text.length === 0 || text.trim() !== text) {
    return fail(
      `${label} must be a nonblank string without surrounding whitespace`,
    );
  }
  return text;
};

const requireBoolean = (value: unknown, label: string): boolean => {
  if (typeof value !== "boolean") {
    return fail(`${label} must be a boolean`);
  }
  return value;
};

const requireLiteral = <T extends string>(
  value: unknown,
  expected: T,
  label: string,
): T => {
  if (value !== expected) {
    return fail(`${label} must be exactly ${expected}`);
  }
  return expected;
};

const requireMember = <T extends string>(
  value: unknown,
  allowed: readonly T[],
  label: string,
): T => {
  const text = requireString(value, label);
  const match = allowed.find((candidate) => candidate === text);
  if (match === undefined) {
    return fail(`${label} must be one of ${allowed.join("|")}`);
  }
  return match;
};

const SCHEMA_VERSION = AUTH_SCHEMA_VERSION;

const requireSchemaVersion = (
  value: unknown,
  label: string,
): typeof SCHEMA_VERSION =>
  requireLiteral(value, SCHEMA_VERSION, `${label}.schemaVersion`);

const requireProvider = (value: unknown, label: string): AuthProvider =>
  requireMember(value, AUTH_PROVIDERS, `${label}.provider`);

/** Version grammar shared by policy metadata and acceptance payloads. */
const VERSION_PATTERN = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/u;

const requireVersion = (value: unknown, label: string): string => {
  const text = requireString(value, label);
  if (!VERSION_PATTERN.test(text)) {
    return fail(`${label} must match the approved version grammar`);
  }
  return text;
};

/** UTC RFC 3339 instant with a literal `Z`; offsets and local times are rejected. */
const TIMESTAMP_PATTERN =
  /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d{1,9})?Z$/u;

const daysInMonth = (year: number, month: number): number => {
  if (month === 2) {
    const leap = (year % 4 === 0 && year % 100 !== 0) || year % 400 === 0;
    return leap ? 29 : 28;
  }
  return month === 4 || month === 6 || month === 9 || month === 11 ? 30 : 31;
};

/**
 * Validate the calendar and clock components directly.
 *
 * `Date.parse` cannot be trusted here: it silently normalizes an out-of-range
 * day or hour to a different instant, so `2026-02-29T…` would be accepted and
 * then mean 2026-03-01. Leap seconds are rejected because the server serializes
 * instants that never carry `:60`.
 */
const requireTimestamp = (value: unknown, label: string): string => {
  const text = requireString(value, label);
  const parts = TIMESTAMP_PATTERN.exec(text);
  if (parts === null) {
    return fail(`${label} must be a UTC RFC 3339 timestamp ending in Z`);
  }
  const [, year, month, day, hour, minute, second] = parts as unknown as [
    string,
    string,
    string,
    string,
    string,
    string,
    string,
  ];
  const y = Number(year);
  const mo = Number(month);
  const d = Number(day);
  const h = Number(hour);
  const mi = Number(minute);
  const s = Number(second);
  if (mo < 1 || mo > 12) {
    return fail(`${label} must have a month between 01 and 12`);
  }
  if (d < 1 || d > daysInMonth(y, mo)) {
    return fail(`${label} must have a day that exists in its month`);
  }
  if (h > 23 || mi > 59 || s > 59) {
    return fail(`${label} must have a valid time of day without a leap second`);
  }
  return text;
};

/**
 * 43-char unpadded base64url encoding exactly 32 bytes.
 *
 * 43 characters carry 258 bits, so the final character's low two bits are
 * unused and a canonical encoder always leaves them zero. Accepting a nonzero
 * remainder would admit several distinct strings that decode to the same 32
 * bytes, and a server or a Java consumer that re-encodes would produce a
 * different string for the same credential.
 */
const BASE64URL_32_PATTERN = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/u;

const requireBase64Url32 = (value: unknown, label: string): string => {
  const text = requireString(value, label);
  if (!BASE64URL_32_PATTERN.test(text)) {
    return fail(`${label} must be canonical 43-char unpadded base64url`);
  }
  return text;
};

/** 22-char unpadded base64url encoding exactly 16 bytes; four unused bits. */
const BASE64URL_16_PATTERN = /^[A-Za-z0-9_-]{21}[AQgw]$/u;

const requirePrefixedOpaque = (
  value: unknown,
  prefix: string,
  label: string,
): string => {
  const text = requireString(value, label);
  if (!text.startsWith(prefix)) {
    return fail(`${label} must start with ${prefix}`);
  }
  requireBase64Url32(text.slice(prefix.length), label);
  return text;
};

const parsePolicyMetadata = (
  value: unknown,
  label: string,
): AuthPolicyMetadata => {
  const object = exactObject(
    value,
    ["termsVersion", "privacyVersion", "termsPath", "privacyPath"],
    label,
  );
  const termsVersion = requireVersion(
    object.termsVersion,
    `${label}.termsVersion`,
  );
  const privacyVersion = requireVersion(
    object.privacyVersion,
    `${label}.privacyVersion`,
  );
  const termsPath = requireString(object.termsPath, `${label}.termsPath`);
  const privacyPath = requireString(object.privacyPath, `${label}.privacyPath`);
  if (termsPath !== `/legal/terms/${termsVersion}`) {
    return fail(`${label}.termsPath must match the approved terms path`);
  }
  if (privacyPath !== `/legal/privacy/${privacyVersion}`) {
    return fail(`${label}.privacyPath must match the approved privacy path`);
  }
  return {
    termsVersion,
    privacyVersion,
    termsPath,
    privacyPath,
  };
};

/** Public initialization handshake. Discriminated on `enabled`. */
const parseProviderBootstrap = (
  value: unknown, expectedProvider: AuthProvider,
): AuthBootstrap => {
  const label = "AuthBootstrap";
  const object = exactObject(
    value,
    ["schemaVersion", "provider", "enabled", "policy", "channelReady"],
    label,
  );
  const schemaVersion = requireSchemaVersion(object.schemaVersion, label);
  const provider = requireLiteral(object.provider, expectedProvider, `${label}.provider`);
  const enabled = requireBoolean(object.enabled, `${label}.enabled`);
  if (!enabled) {
    if (object.policy !== null) {
      return fail(`${label}.policy must be null while disabled`);
    }
    if (object.channelReady !== false) {
      return fail(`${label}.channelReady must be false while disabled`);
    }
    return {
      schemaVersion,
      provider,
      enabled: false,
      policy: null,
      channelReady: false,
    };
  }
  return {
    schemaVersion,
    provider,
    enabled: true,
    policy: parsePolicyMetadata(object.policy, `${label}.policy`),
    channelReady: requireBoolean(object.channelReady, `${label}.channelReady`),
  };
};

/** Kakao endpoint remains provider-specific. */
export const parseAuthBootstrap = (value: unknown): AuthBootstrap =>
  parseProviderBootstrap(value, "kakao");

export const parseAppleAuthBootstrap = (value: unknown): AuthBootstrap =>
  parseProviderBootstrap(value, "apple");

const AUTHORIZE_URL_MAX_BYTES = 2048;

/** UTF-8 byte length without depending on a platform encoder. */
const utf8Length = (text: string): number => {
  let bytes = 0;
  for (const character of text) {
    const point = character.codePointAt(0) ?? 0;
    bytes += point < 0x80 ? 1 : point < 0x800 ? 2 : point < 0x10000 ? 3 : 4;
  }
  return bytes;
};

/**
 * Backend-owned opaque navigation target.
 *
 * Shared deliberately does not parse or canonicalize its scheme, host, path or
 * query. Web and Native validate the trusted Kakao HTTPS envelope immediately
 * before navigation with their platform standard URL parser.
 */
const requireOpaqueAuthorizationTarget = (
  value: unknown,
  label: string,
): string => {
  const text = requireNonBlankString(value, label);
  if (utf8Length(text) > AUTHORIZE_URL_MAX_BYTES) {
    return fail(
      `${label} must not exceed ${String(AUTHORIZE_URL_MAX_BYTES)} bytes`,
    );
  }
  return text;
};

/**
 * Login attempt result. No standalone state, PKCE verifier, policy or ordering
 * field may accompany the authorization URL.
 */
export const parseLoginAttemptCreated = (
  value: unknown,
): LoginAttemptCreated => {
  const label = "LoginAttemptCreated";
  const object = exactObject(value, ["authorizationUrl", "expiresAt"], label);
  return {
    authorizationUrl: requireOpaqueAuthorizationTarget(
      object.authorizationUrl,
      `${label}.authorizationUrl`,
    ),
    expiresAt: requireTimestamp(object.expiresAt, `${label}.expiresAt`),
  };
};

/** Strict discriminated union; neither variant carries credential or identity. */
export const parseSignupContinuationState = (
  value: unknown,
): SignupContinuationState => {
  const label = "SignupContinuationState";
  if (!isPlainObject(value)) {
    return fail(`${label} must be a JSON object`);
  }
  const state = requireMember(
    value.state,
    AUTH_SIGNUP_CONTINUATION_STATES,
    `${label}.state`,
  );
  if (state === "signup-policy-required") {
    const object = exactObject(
      value,
      ["schemaVersion", "state", "policy", "expiresAt"],
      label,
    );
    return {
      schemaVersion: requireSchemaVersion(object.schemaVersion, label),
      state,
      policy: parsePolicyMetadata(object.policy, `${label}.policy`),
      expiresAt: requireTimestamp(object.expiresAt, `${label}.expiresAt`),
    };
  }
  const object = exactObject(
    value,
    ["schemaVersion", "state", "replayExpiresAt"],
    label,
  );
  return {
    schemaVersion: requireSchemaVersion(object.schemaVersion, label),
    state,
    replayExpiresAt: requireTimestamp(
      object.replayExpiresAt,
      `${label}.replayExpiresAt`,
    ),
  };
};

/**
 * Authenticated account projection. Any email, name, provider subject, user ID,
 * session ID or credential field is a contract violation, not an extra field to
 * ignore.
 */
export const parseAuthenticatedAccount = (
  value: unknown,
): AuthenticatedAccount => {
  const label = "AuthenticatedAccount";
  const object = exactObject(
    value,
    ["schemaVersion", "state", "provider", "policyAcceptanceRequired"],
    label,
  );
  return {
    schemaVersion: requireSchemaVersion(object.schemaVersion, label),
    state: requireLiteral(object.state, "authenticated", `${label}.state`),
    provider: requireProvider(object.provider, label),
    policyAcceptanceRequired: requireBoolean(
      object.policyAcceptanceRequired,
      `${label}.policyAcceptanceRequired`,
    ),
  };
};

/**
 * The only response DTO allowed to carry raw PinPop credentials. Native
 * transport only. Several request DTOs below carry them too, so a consumer
 * deciding what to redact reads the enumeration in the `types.ts` header rather
 * than treating this one boundary as the whole set.
 */
export const parseNativeSessionTokens = (
  value: unknown,
): NativeSessionTokens => {
  const label = "NativeSessionTokens";
  const object = exactObject(
    value,
    [
      "kind",
      "accessToken",
      "accessExpiresAt",
      "refreshToken",
      "refreshIdleExpiresAt",
      "sessionAbsoluteExpiresAt",
    ],
    label,
  );
  return {
    kind: requireLiteral(object.kind, "session-issued", `${label}.kind`),
    accessToken: requirePrefixedOpaque(
      object.accessToken,
      "pp_at_v1.",
      `${label}.accessToken`,
    ),
    accessExpiresAt: requireTimestamp(
      object.accessExpiresAt,
      `${label}.accessExpiresAt`,
    ),
    refreshToken: requirePrefixedOpaque(
      object.refreshToken,
      "pp_rt_v1.",
      `${label}.refreshToken`,
    ),
    refreshIdleExpiresAt: requireTimestamp(
      object.refreshIdleExpiresAt,
      `${label}.refreshIdleExpiresAt`,
    ),
    sessionAbsoluteExpiresAt: requireTimestamp(
      object.sessionAbsoluteExpiresAt,
      `${label}.sessionAbsoluteExpiresAt`,
    ),
  };
};

/**
 * Exact five-field problem body. `detail`, `instance` and nulls are rejected.
 *
 * `observedStatus` is the HTTP status the response actually arrived with. The
 * contract requires the body to repeat it exactly, so a mismatch is server
 * drift and is refused rather than acted on. Passing it keeps this function
 * pure — it is a number the caller already holds, not a transport dependency.
 */
export const parseAuthProblem = (
  value: unknown,
  observedStatus: number,
): AuthProblem => {
  const label = "AuthProblem";
  const object = exactObject(
    value,
    ["type", "title", "status", "code", "retryable"],
    label,
  );
  const status = object.status;
  if (
    typeof status !== "number" ||
    !Number.isInteger(status) ||
    status < 100 ||
    status > 599
  ) {
    return fail(`${label}.status must be an integer HTTP status`);
  }
  if (status !== observedStatus) {
    return fail(
      `${label}.status must equal the observed HTTP status ${String(observedStatus)}`,
    );
  }
  const code = requireMember(
    object.code,
    AUTH_PROBLEM_CODES,
    `${label}.code`,
  ) as AuthProblemCode;
  // Agreeing with the response is not enough: the code itself pins the status,
  // so a body and a response that agree on a status the code never uses is
  // still drift, and acting on it would run the wrong recovery.
  const canonicalStatus = AUTH_PROBLEM_STATUS[code];
  if (canonicalStatus === null) {
    return fail(`${label}.code is a callback outcome and has no problem body`);
  }
  if (status !== canonicalStatus) {
    return fail(
      `${label}.status must be ${String(canonicalStatus)} for ${code}`,
    );
  }
  const retryable = requireBoolean(object.retryable, `${label}.retryable`);
  // A body whose retryability disagrees with the approved contract is drift, not
  // an instruction. Accepting it would let a terminal credential failure be
  // retried forever by a client that branches on the wire value.
  if (retryable !== AUTH_PROBLEM_RETRYABLE[code]) {
    return fail(
      `${label}.retryable must be ${String(AUTH_PROBLEM_RETRYABLE[code])} for ${code}`,
    );
  }
  return {
    type: requireLiteral(object.type, AUTH_PROBLEM_TYPE, `${label}.type`),
    title: requireLiteral(object.title, AUTH_PROBLEM_TITLE, `${label}.title`),
    status,
    code,
    retryable,
  };
};

const parsePolicyAcceptanceValue = (
  value: unknown,
  label: string,
): AuthPolicyAcceptance => {
  const object = exactObject(
    value,
    ["termsVersion", "privacyVersion", "accepted"],
    label,
  );
  if (object.accepted !== true) {
    return fail(`${label}.accepted must be literal true`);
  }
  return {
    termsVersion: requireVersion(object.termsVersion, `${label}.termsVersion`),
    privacyVersion: requireVersion(
      object.privacyVersion,
      `${label}.privacyVersion`,
    ),
    accepted: true,
  };
};

export const parseAuthPolicyAcceptance = (
  value: unknown,
): AuthPolicyAcceptance =>
  parsePolicyAcceptanceValue(value, "AuthPolicyAcceptance");

const requireChannel = (value: unknown, label: string): "web" | "native" =>
  requireMember(value, AUTH_CHANNELS, `${label}.channel`);

const requireReturnTarget = (value: unknown, label: string): AuthReturnTarget =>
  requireMember(value, AUTH_RETURN_TARGETS, `${label}.returnTarget`);

/** Login-only request. There is no reauthentication or second-OAuth shape. */
export const parseLoginAttemptRequest = (
  value: unknown,
): LoginAttemptRequest => {
  const label = "LoginAttemptRequest";
  if (!isPlainObject(value)) {
    return fail(`${label} must be a JSON object`);
  }
  const channel = requireChannel(value.channel, label);
  if (channel === "web") {
    const object = exactObject(value, ["channel", "returnTarget"], label);
    return {
      channel,
      returnTarget: requireReturnTarget(object.returnTarget, label),
    };
  }
  const object = exactObject(
    value,
    ["channel", "returnTarget", "nativeTicketChallenge"],
    label,
  );
  return {
    channel,
    returnTarget: requireReturnTarget(object.returnTarget, label),
    nativeTicketChallenge: requireBase64Url32(
      object.nativeTicketChallenge,
      `${label}.nativeTicketChallenge`,
    ),
  };
};

/**
 * Signup completion. The Web finalize and Web replay shapes are mutually
 * exclusive; a mixed body is rejected without mutation.
 */
export const parseSignupCompleteRequest = (
  value: unknown,
): SignupCompleteRequest => {
  const label = "SignupCompleteRequest";
  if (!isPlainObject(value)) {
    return fail(`${label} must be a JSON object`);
  }
  const channel = requireChannel(value.channel, label);
  if (channel === "native") {
    const object = exactObject(
      value,
      ["channel", "signupTicket", "verifier", "policyAcceptance"],
      label,
    );
    return {
      channel,
      signupTicket: requirePrefixedOpaque(
        object.signupTicket,
        "pp_sc_v1.",
        `${label}.signupTicket`,
      ),
      verifier: requireBase64Url32(object.verifier, `${label}.verifier`),
      policyAcceptance: parsePolicyAcceptanceValue(
        object.policyAcceptance,
        `${label}.policyAcceptance`,
      ),
    };
  }
  const hasMode = Object.prototype.hasOwnProperty.call(value, "mode");
  const hasAcceptance = Object.prototype.hasOwnProperty.call(
    value,
    "policyAcceptance",
  );
  if (hasMode && hasAcceptance) {
    return fail(`${label} cannot mix replay mode with a policy acceptance`);
  }
  if (hasMode) {
    const object = exactObject(value, ["channel", "mode"], label);
    return {
      channel,
      mode: requireLiteral(object.mode, "replay", `${label}.mode`),
    };
  }
  const object = exactObject(value, ["channel", "policyAcceptance"], label);
  return {
    channel,
    policyAcceptance: parsePolicyAcceptanceValue(
      object.policyAcceptance,
      `${label}.policyAcceptance`,
    ),
  };
};

export const parseSignupCancelRequest = (
  value: unknown,
): SignupCancelRequest => {
  const label = "SignupCancelRequest";
  if (!isPlainObject(value)) {
    return fail(`${label} must be a JSON object`);
  }
  const channel = requireChannel(value.channel, label);
  if (channel === "web") {
    exactObject(value, ["channel"], label);
    return { channel };
  }
  const object = exactObject(
    value,
    ["channel", "signupTicket", "verifier"],
    label,
  );
  return {
    channel,
    signupTicket: requirePrefixedOpaque(
      object.signupTicket,
      "pp_sc_v1.",
      `${label}.signupTicket`,
    ),
    verifier: requireBase64Url32(object.verifier, `${label}.verifier`),
  };
};

export const parseNativeTicketExchangeRequest = (
  value: unknown,
): NativeTicketExchangeRequest => {
  const label = "NativeTicketExchangeRequest";
  const object = exactObject(value, ["ticket", "verifier"], label);
  return {
    ticket: requirePrefixedOpaque(
      object.ticket,
      "pp_nt_v1.",
      `${label}.ticket`,
    ),
    verifier: requireBase64Url32(object.verifier, `${label}.verifier`),
  };
};

/**
 * Native refresh. A missing or malformed field is a request-shape rejection that
 * preserves every local credential; it is never a refresh-invalid outcome.
 */
export const parseNativeRefreshRequest = (
  value: unknown,
): NativeRefreshRequest => {
  const label = "NativeRefreshRequest";
  const object = exactObject(value, ["refreshToken", "requestId"], label);
  const requestId = requireString(object.requestId, `${label}.requestId`);
  if (
    !requestId.startsWith("pp_rq_v1.") ||
    !BASE64URL_16_PATTERN.test(requestId.slice("pp_rq_v1.".length))
  ) {
    return fail(
      `${label}.requestId must be pp_rq_v1 plus canonical 22-char base64url`,
    );
  }
  return {
    refreshToken: requirePrefixedOpaque(
      object.refreshToken,
      "pp_rt_v1.",
      `${label}.refreshToken`,
    ),
    requestId,
  };
};

export const parseAccountDeletionRequest = (
  value: unknown,
): AccountDeletionRequest => {
  const label = "AccountDeletionRequest";
  const object = exactObject(value, ["confirmed"], label);
  if (object.confirmed !== true) {
    return fail(`${label}.confirmed must be literal true`);
  }
  return { confirmed: true };
};

/**
 * Withdrawal `202` body. Only ever called for a `202`; a `204` carries no body
 * and is recognised by its status alone.
 */
export const parseAccountDeletionAccepted = (
  value: unknown,
): AccountDeletionAccepted => {
  const label = "AccountDeletionAccepted";
  const object = exactObject(value, ["state"], label);
  return {
    state: requireMember(
      object.state,
      ACCOUNT_DELETION_STATES,
      `${label}.state`,
    ),
  };
};

export const parseAppleLoginAttemptRequest = (value: unknown) => {
  const parsed = parseLoginAttemptRequest(value);
  if (parsed.channel !== "native") return fail("Apple login requires native channel");
  return parsed;
};

export const parseAppleLoginAttemptCreated = (value: unknown): AppleLoginAttemptCreated => {
  const label = "AppleLoginAttemptCreated";
  const object = exactObject(value, ["schemaVersion", "provider", "state", "nonce", "expiresAt"], label);
  return {
    schemaVersion: requireSchemaVersion(object.schemaVersion, label),
    provider: requireLiteral(object.provider, "apple", `${label}.provider`),
    state: requireBase64Url32(object.state, `${label}.state`),
    nonce: requireBase64Url32(object.nonce, `${label}.nonce`),
    expiresAt: requireTimestamp(object.expiresAt, `${label}.expiresAt`),
  };
};

export const parseAppleLoginCompleteRequest = (value: unknown): AppleLoginCompleteRequest => {
  const label = "AppleLoginCompleteRequest";
  const object = exactObject(value, ["state", "verifier", "authorizationCode", "identityToken"], label);
  const authorizationCode = requireString(object.authorizationCode, `${label}.authorizationCode`);
  const identityToken = requireString(object.identityToken, `${label}.identityToken`);
  if (!/^[\x21-\x7e]{1,2048}$/u.test(authorizationCode)) return fail("Invalid Apple code shape");
  if (identityToken.length > 16 * 1024 || !/^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/u.test(identityToken)) {
    return fail("Invalid Apple identity token shape");
  }
  return {
    state: requireBase64Url32(object.state, `${label}.state`),
    verifier: requireBase64Url32(object.verifier, `${label}.verifier`),
    authorizationCode,
    identityToken,
  };
};

export const parseAppleLoginCompleted = (value: unknown): AppleLoginCompleted => {
  const label = "AppleLoginCompleted";
  if (!isPlainObject(value)) return fail(`${label} must be an object`);
  const kind = requireMember(value.kind, ["membership-ticket", "signup-policy-required"] as const, `${label}.kind`);
  const tokenField = kind === "membership-ticket" ? "ticket" : "signupTicket";
  const object = exactObject(value, ["schemaVersion", "kind", tokenField, "expiresAt", "returnTarget"], label);
  const base = {
    schemaVersion: requireSchemaVersion(object.schemaVersion, label),
    expiresAt: requireTimestamp(object.expiresAt, `${label}.expiresAt`),
    returnTarget: requireReturnTarget(object.returnTarget, label),
  };
  return kind === "membership-ticket"
    ? { schemaVersion: base.schemaVersion, kind, ticket: requirePrefixedOpaque(object.ticket, AUTH_NATIVE_TICKET_PREFIX, `${label}.ticket`), expiresAt: base.expiresAt, returnTarget: base.returnTarget }
    : { schemaVersion: base.schemaVersion, kind, signupTicket: requirePrefixedOpaque(object.signupTicket, AUTH_SIGNUP_TICKET_PREFIX, `${label}.signupTicket`), expiresAt: base.expiresAt, returnTarget: base.returnTarget };
};

export const parseAccountDeletionProviderActionRequired = (value: unknown): AccountDeletionProviderActionRequired => {
  const label = "AccountDeletionProviderActionRequired";
  const object = exactObject(value, ["state"], label);
  return { state: requireLiteral(object.state, "deleted-provider-action-required", `${label}.state`) };
};


export const parseKakaoNativeCapabilities = (value: unknown): KakaoNativeCapabilities => {
  const label = "KakaoNativeCapabilities";
  const object = exactObject(value, ["schemaVersion", "provider", "enabled"], label);
  if (typeof object.enabled !== "boolean") return fail("Invalid native capability");
  return { schemaVersion: requireSchemaVersion(object.schemaVersion, label),
    provider: requireLiteral(object.provider, "kakao", label), enabled: object.enabled };
};
export const parseKakaoNativeLoginAttemptRequest = (value: unknown): NativeLoginAttemptRequest => {
  const request = parseLoginAttemptRequest(value);
  if (request.channel !== "native") return fail("Kakao SDK requires native channel");
  return request;
};
export const parseKakaoNativeLoginAttemptCreated = (value: unknown): KakaoNativeLoginAttemptCreated => {
  const label = "KakaoNativeLoginAttemptCreated";
  const object = exactObject(value, ["schemaVersion", "provider", "state", "authorizationUrl", "expiresAt"], label);
  return { schemaVersion: requireSchemaVersion(object.schemaVersion, label),
    provider: requireLiteral(object.provider, "kakao", label),
    state: requireBase64Url32(object.state, label),
    authorizationUrl: requireOpaqueAuthorizationTarget(object.authorizationUrl, label),
    expiresAt: requireTimestamp(object.expiresAt, label) };
};
export const parseKakaoNativeLoginCompleteRequest = (value: unknown): KakaoNativeLoginCompleteRequest => {
  const label = "KakaoNativeLoginCompleteRequest";
  const object = exactObject(value, ["state", "verifier", "accessToken"], label);
  const accessToken = requireString(object.accessToken, label);
  if (!/^[\x21-\x7e]{1,2048}$/u.test(accessToken)) return fail("Invalid Kakao credential shape");
  return { state: requireBase64Url32(object.state, label), verifier: requireBase64Url32(object.verifier, label), accessToken };
};
export const parseKakaoNativeLoginCompleted = (value: unknown): KakaoNativeLoginCompleted => parseAppleLoginCompleted(value);
