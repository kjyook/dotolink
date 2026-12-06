import {
  AUTH_CALLBACK_OUTCOMES,
  AUTH_NATIVE_TICKET_PREFIX,
  AUTH_RETURN_TARGETS,
  AUTH_SIGNUP_TICKET_PREFIX,
  type AuthCallbackOutcome,
  type AuthPolicyMetadata,
  type AuthReturnTarget,
} from '@pinpop/shared';

const KAKAO_AUTHORIZE_MAX_BYTES = 2_048;
const NATIVE_LINK_MAX_BYTES = 4_096;
const CALLBACK_PATH = '/auth/kakao/native';
const CANONICAL_32_BYTE_BASE64URL = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;

export type NativeAuthLink =
  | {
      readonly kind: 'membership-ticket';
      readonly ticket: string;
      readonly returnTarget: AuthReturnTarget;
    }
  | {
      readonly kind: 'signup-policy-required';
      readonly ticket: string;
      readonly expiresAt: string;
      readonly expiresAtEpochNanoseconds: bigint;
      readonly returnTarget: AuthReturnTarget;
    }
  | {
      readonly kind: 'outcome';
      readonly outcome: Exclude<AuthCallbackOutcome, 'signup-policy-required'>;
      readonly returnTarget: AuthReturnTarget;
    };

export class NativeAuthUrlViolation extends Error {
  constructor() {
    super('Invalid Native authentication URL');
    this.name = 'NativeAuthUrlViolation';
  }
}

function fail(): never {
  throw new NativeAuthUrlViolation();
}

function utf8Length(value: string): number {
  return new TextEncoder().encode(value).byteLength;
}

function isLoopback(hostname: string): boolean {
  return hostname === 'localhost' || hostname === '127.0.0.1' || hostname === '[::1]';
}

export function requireNormalizedOrigin(candidate: string, kind: 'api' | 'link' | 'web'): string {
  let parsed: URL;
  try {
    parsed = new URL(candidate);
  } catch {
    return fail();
  }

  const loopback = isLoopback(parsed.hostname);
  if (
    candidate.length === 0 ||
    parsed.origin !== candidate ||
    parsed.pathname !== '/' ||
    parsed.search !== '' ||
    parsed.hash !== '' ||
    parsed.username !== '' ||
    parsed.password !== '' ||
    (parsed.protocol !== 'https:' && !(loopback && parsed.protocol === 'http:')) ||
    (kind === 'link' && !loopback && (parsed.protocol !== 'https:' || parsed.port !== ''))
  ) {
    return fail();
  }
  return parsed.origin;
}

export const localNativeAuthCallbackUri = 'pinpop-dev://auth/kakao/callback';

export function requireNativeCallbackUri(value: string): string {
  if (value === localNativeAuthCallbackUri) return value;
  if (!value.endsWith(CALLBACK_PATH)) return fail();
  const origin = value.slice(0, -CALLBACK_PATH.length);
  requireNormalizedOrigin(origin, 'link');
  if (!value.startsWith('https://')) return fail();
  return value;
}

export function resolveNativeCallbackUri(
  configured: string | undefined,
  legacy: string | undefined,
): string {
  const fallback = legacy ? requireNormalizedOrigin(legacy, 'link') + CALLBACK_PATH : null;
  if (!configured) return fallback ?? fail();
  const callback = requireNativeCallbackUri(configured);
  if (fallback !== null && fallback !== callback) return fail();
  return callback;
}

export function isNativeAuthCallback(value: string, callbackUri: string): boolean {
  try {
    if (callbackUri !== localNativeAuthCallbackUri) {
      if (!callbackUri.endsWith(CALLBACK_PATH)) return false;
      requireNormalizedOrigin(callbackUri.slice(0, -CALLBACK_PATH.length), 'link');
    }
    const parsed = new URL(value);
    // Compare the entire envelope, including the custom scheme authority. A null
    // URL.origin does not establish ownership of a custom-scheme callback.
    return (
      value.slice(0, value.indexOf('#')) === callbackUri &&
      parsed.search === '' &&
      parsed.username === '' &&
      parsed.password === '' &&
      parsed.hash.length > 1
    );
  } catch {
    return false;
  }
}

export function validateKakaoAuthorizationUrl(value: string): string {
  if (utf8Length(value) > KAKAO_AUTHORIZE_MAX_BYTES) return fail();

  let parsed: URL;
  try {
    parsed = new URL(value);
  } catch {
    return fail();
  }

  if (
    parsed.protocol !== 'https:' ||
    parsed.hostname !== 'kauth.kakao.com' ||
    parsed.port !== '' ||
    parsed.pathname !== '/oauth/authorize' ||
    parsed.username !== '' ||
    parsed.password !== '' ||
    parsed.hash !== ''
  ) {
    return fail();
  }

  // Query bytes are Backend authority. Native validates only the navigation envelope.
  return value;
}

export interface NativePolicyLinks {
  readonly terms: string;
  readonly privacy: string;
}

export function createNativePolicyLinks(
  policy: AuthPolicyMetadata,
  configuredWebOrigin: string,
): NativePolicyLinks {
  const origin = requireNormalizedOrigin(configuredWebOrigin, 'web');
  const expectedTerms = `/legal/terms/${policy.termsVersion}`;
  const expectedPrivacy = `/legal/privacy/${policy.privacyVersion}`;
  if (policy.termsPath !== expectedTerms || policy.privacyPath !== expectedPrivacy) return fail();

  const create = (path: string): string => {
    const target = new URL(path, origin);
    if (
      target.origin !== origin ||
      target.pathname !== path ||
      target.search !== '' ||
      target.hash !== '' ||
      target.username !== '' ||
      target.password !== ''
    ) {
      return fail();
    }
    return target.href;
  };

  return { terms: create(policy.termsPath), privacy: create(policy.privacyPath) };
}

function encodeRfc3986(value: string): string {
  return encodeURIComponent(value).replace(
    /[!'()*]/g,
    (character) => `%${character.charCodeAt(0).toString(16).toUpperCase()}`,
  );
}

function decodeCanonicalComponent(value: string): string {
  if (value.includes('+')) return fail();
  let decoded: string;
  try {
    decoded = decodeURIComponent(value);
  } catch {
    return fail();
  }
  if (encodeRfc3986(decoded) !== value) return fail();
  return decoded;
}

function exactFragment(
  fragment: string,
  expectedKeys: readonly string[],
): Readonly<Record<string, string>> {
  const pairs = fragment.split('&');
  if (pairs.length !== expectedKeys.length) return fail();
  const result: Record<string, string> = {};
  pairs.forEach((pair, index) => {
    const equals = pair.indexOf('=');
    if (equals <= 0 || pair.indexOf('=', equals + 1) !== -1) return fail();
    const key = pair.slice(0, equals);
    if (key !== expectedKeys[index] || Object.hasOwn(result, key)) return fail();
    result[key] = decodeCanonicalComponent(pair.slice(equals + 1));
  });
  return result;
}

function requireReturnTarget(value: string | undefined): AuthReturnTarget {
  const target = AUTH_RETURN_TARGETS.find((candidate) => candidate === value);
  return target ?? fail();
}

function requireTicket(value: string | undefined, prefix: string): string {
  if (
    value === undefined ||
    !value.startsWith(prefix) ||
    !CANONICAL_32_BYTE_BASE64URL.test(value.slice(prefix.length))
  ) {
    return fail();
  }
  return value;
}

const CANONICAL_INSTANT =
  /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{3}|\d{6}|\d{9}))?Z$/;

export function parseCanonicalInstantEpochNanoseconds(value: string | undefined): bigint {
  if (value === undefined) return fail();
  const match = CANONICAL_INSTANT.exec(value);
  if (match === null) return fail();
  const [, year, month, day, hour, minute, second, fraction = ''] = match;
  if (
    year === undefined ||
    month === undefined ||
    day === undefined ||
    hour === undefined ||
    minute === undefined ||
    second === undefined
  ) {
    return fail();
  }
  if (
    (fraction.length === 3 && fraction === '000') ||
    (fraction.length === 6 && fraction.slice(3) === '000') ||
    (fraction.length === 9 && fraction.slice(6) === '000')
  ) {
    return fail();
  }
  const canonicalSeconds = `${year}-${month}-${day}T${hour}:${minute}:${second}Z`;
  const epochMilliseconds = Date.parse(canonicalSeconds);
  if (!Number.isFinite(epochMilliseconds)) return fail();
  const check = new Date(epochMilliseconds).toISOString().slice(0, 19);
  if (check !== `${year}-${month}-${day}T${hour}:${minute}:${second}`) return fail();
  const nanoseconds = BigInt((fraction + '000000000').slice(0, 9));
  return BigInt(epochMilliseconds) * 1_000_000n + nanoseconds;
}

export function formatCanonicalInstant(epochMilliseconds: number): string {
  if (!Number.isFinite(epochMilliseconds) || !Number.isInteger(epochMilliseconds)) return fail();
  const value = new Date(epochMilliseconds).toISOString();
  return value.endsWith('.000Z') ? `${value.slice(0, -5)}Z` : value;
}

export function isNativeSignupExpired(
  expiresAtEpochNanoseconds: bigint,
  nowEpochMilliseconds: number,
): boolean {
  return BigInt(Math.trunc(nowEpochMilliseconds)) * 1_000_000n >= expiresAtEpochNanoseconds;
}

export function parseNativeAuthLink(value: string, callbackUri: string): NativeAuthLink {
  if (utf8Length(value) > NATIVE_LINK_MAX_BYTES) return fail();
  let parsed: URL;
  try {
    parsed = new URL(value);
  } catch {
    return fail();
  }
  if (!isNativeAuthCallback(value, callbackUri)) {
    return fail();
  }

  const fragment = parsed.hash.slice(1);
  if (fragment.startsWith('ticket=')) {
    const fields = exactFragment(fragment, ['ticket', 'return']);
    return {
      kind: 'membership-ticket',
      ticket: requireTicket(fields.ticket, AUTH_NATIVE_TICKET_PREFIX),
      returnTarget: requireReturnTarget(fields.return),
    };
  }
  if (fragment.startsWith('outcome=signup-policy-required&')) {
    const fields = exactFragment(fragment, ['outcome', 'signup_ticket', 'expires_at', 'return']);
    if (fields.outcome !== 'signup-policy-required') return fail();
    return {
      kind: 'signup-policy-required',
      ticket: requireTicket(fields.signup_ticket, AUTH_SIGNUP_TICKET_PREFIX),
      expiresAt: fields.expires_at ?? fail(),
      expiresAtEpochNanoseconds: parseCanonicalInstantEpochNanoseconds(fields.expires_at),
      returnTarget: requireReturnTarget(fields.return),
    };
  }

  const fields = exactFragment(fragment, ['outcome', 'return']);
  const outcome = AUTH_CALLBACK_OUTCOMES.find((candidate) => candidate === fields.outcome);
  if (outcome === undefined || outcome === 'signup-policy-required') return fail();
  return {
    kind: 'outcome',
    outcome,
    returnTarget: requireReturnTarget(fields.return),
  };
}

export const nativeAuthCallbackPath = CALLBACK_PATH;
