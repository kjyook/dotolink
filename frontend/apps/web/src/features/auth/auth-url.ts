import {
  WEB_AUTH_CALLBACK_OUTCOMES,
  type WebAuthCallbackOutcome,
  type AuthPolicyMetadata,
} from '@pinpop/shared';

const KAKAO_AUTHORIZE_MAX_BYTES = 2_048;

export function snapshotAuthCallbackEntry(
  location: Location,
  history: History,
): WebAuthCallbackOutcome | null {
  const hash = location.hash;
  history.replaceState(history.state, '', location.pathname);
  for (const outcome of WEB_AUTH_CALLBACK_OUTCOMES) {
    if (hash === `#auth=${outcome}`) return outcome;
  }
  return null;
}

export function validateKakaoAuthorizationUrl(value: string): string {
  if (new TextEncoder().encode(value).byteLength > KAKAO_AUTHORIZE_MAX_BYTES) {
    throw new Error('invalid Kakao authorization target');
  }

  let parsed: URL;
  try {
    parsed = new URL(value);
  } catch {
    throw new Error('invalid Kakao authorization target');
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
    throw new Error('invalid Kakao authorization target');
  }

  // The Backend owns the query wire. Navigate with the original bytes after the
  // platform URL parser has checked only the approved envelope.
  return value;
}

export interface AuthPolicyLinks {
  readonly terms: string;
  readonly privacy: string;
}

function normalizedPublicOrigin(candidate: string): URL {
  let origin: URL;
  try {
    origin = new URL(candidate);
  } catch {
    throw new Error('invalid Web origin');
  }
  const loopback =
    origin.hostname === 'localhost' ||
    origin.hostname === '127.0.0.1' ||
    origin.hostname === '[::1]';
  if (
    origin.origin !== candidate ||
    origin.pathname !== '/' ||
    origin.search !== '' ||
    origin.hash !== '' ||
    origin.username !== '' ||
    origin.password !== '' ||
    (origin.protocol !== 'https:' && !(loopback && origin.protocol === 'http:'))
  ) {
    throw new Error('invalid Web origin');
  }
  return origin;
}

export function policyLinks(policy: AuthPolicyMetadata, currentOrigin: string): AuthPolicyLinks {
  const origin = normalizedPublicOrigin(currentOrigin);

  const terms = new URL(policy.termsPath, origin);
  const privacy = new URL(policy.privacyPath, origin);
  for (const [target, expectedPath] of [
    [terms, policy.termsPath],
    [privacy, policy.privacyPath],
  ] as const) {
    if (
      target.origin !== origin.origin ||
      target.pathname !== expectedPath ||
      target.search !== '' ||
      target.hash !== '' ||
      target.username !== '' ||
      target.password !== ''
    ) {
      throw new Error('invalid policy target');
    }
  }
  return { terms: terms.href, privacy: privacy.href };
}
