import { describe, expect, it } from 'vitest';

import {
  NativeAuthUrlViolation,
  createNativePolicyLinks,
  formatCanonicalInstant,
  parseCanonicalInstantEpochNanoseconds,
  parseNativeAuthLink,
  isNativeAuthCallback,
  requireNormalizedOrigin,
  validateKakaoAuthorizationUrl,
} from './auth-url';

const OPAQUE = 'cGlucG9wLWZpeHR1cmUtYWNjZXNzAAAAAAAAAAAAAAA';
const LINK_ORIGIN = 'https://native.pinpop.example';

describe('Native auth URL boundary', () => {
  it('accepts only the exact membership-ticket fragment', () => {
    expect(
      parseNativeAuthLink(
        `${LINK_ORIGIN}/auth/kakao/native#ticket=pp_nt_v1.${OPAQUE}&return=me`,
        LINK_ORIGIN + '/auth/kakao/native',
      ),
    ).toEqual({
      kind: 'membership-ticket',
      ticket: `pp_nt_v1.${OPAQUE}`,
      returnTarget: 'me',
    });
  });

  it('accepts the exact ordered signup continuation and preserves its timestamp bytes', () => {
    const value =
      `${LINK_ORIGIN}/auth/kakao/native#outcome=signup-policy-required` +
      `&signup_ticket=pp_sc_v1.${OPAQUE}` +
      '&expires_at=2026-08-15T07%3A40%3A00.123456789Z&return=archive';
    expect(parseNativeAuthLink(value, LINK_ORIGIN + '/auth/kakao/native')).toEqual({
      kind: 'signup-policy-required',
      ticket: `pp_sc_v1.${OPAQUE}`,
      expiresAt: '2026-08-15T07:40:00.123456789Z',
      expiresAtEpochNanoseconds: 1_786_779_600_123_456_789n,
      returnTarget: 'archive',
    });
  });

  it.each([
    `${LINK_ORIGIN}/auth/kakao/native?ticket=x#ticket=pp_nt_v1.${OPAQUE}&return=me`,
    `${LINK_ORIGIN}/auth/kakao/native#return=me&ticket=pp_nt_v1.${OPAQUE}`,
    `${LINK_ORIGIN}/auth/kakao/native#ticket=pp_nt_v1.${OPAQUE}&return=me&return=me`,
    `${LINK_ORIGIN}/auth/kakao/native#ticket=pp_nt_v1.${OPAQUE}&expires_at=2026-08-15T07%3A40%3A00Z&return=me`,
    `${LINK_ORIGIN}/auth/kakao/native#outcome=signup-policy-required&signup_ticket=pp_sc_v1.${OPAQUE}&expires_at=2026-08-15T07%3a40%3a00Z&return=me`,
    `${LINK_ORIGIN}/auth/kakao/native#outcome=signup-policy-required&signup_ticket=pp_sc_v1.${OPAQUE}&expires_at=2026-08-15T07%3A40%3A00.000Z&return=me`,
    `https://evil.example/auth/kakao/native#ticket=pp_nt_v1.${OPAQUE}&return=me`,
  ])('rejects malformed, widened or non-canonical links', (value) => {
    expect(() => parseNativeAuthLink(value, LINK_ORIGIN + '/auth/kakao/native')).toThrow(
      NativeAuthUrlViolation,
    );
  });

  it('parses canonical Instant precision without Date truncation', () => {
    expect(parseCanonicalInstantEpochNanoseconds('2026-08-15T07:40:00.000000001Z')).toBe(
      1_786_779_600_000_000_001n,
    );
    expect(() => parseCanonicalInstantEpochNanoseconds('2026-02-30T00:00:00Z')).toThrow();
    expect(() => parseCanonicalInstantEpochNanoseconds('2026-08-15T07:40:00+00:00')).toThrow();
  });

  it('serializes whole-second JavaScript time without the non-canonical .000 group', () => {
    expect(formatCanonicalInstant(Date.parse('2026-08-15T07:30:00Z'))).toBe('2026-08-15T07:30:00Z');
    expect(formatCanonicalInstant(Date.parse('2026-08-15T07:30:00.123Z'))).toBe(
      '2026-08-15T07:30:00.123Z',
    );
  });

  it('validates only the Kakao authorization envelope and keeps provider query opaque', () => {
    const url =
      'https://kauth.kakao.com/oauth/authorize?state=opaque&code_challenge=opaque&x=future';
    expect(validateKakaoAuthorizationUrl(url)).toBe(url);
    expect(() =>
      validateKakaoAuthorizationUrl(url.replace('kauth.kakao.com', 'evil.example')),
    ).toThrow();
    expect(() => validateKakaoAuthorizationUrl(`${url}#credential`)).toThrow();
  });

  it('builds policy links only from exact Backend-owned relative paths', () => {
    expect(
      createNativePolicyLinks(
        {
          termsVersion: '2026-08-01',
          privacyVersion: '2026-08-01',
          termsPath: '/legal/terms/2026-08-01',
          privacyPath: '/legal/privacy/2026-08-01',
        },
        'https://pinpop.example',
      ),
    ).toEqual({
      terms: 'https://pinpop.example/legal/terms/2026-08-01',
      privacy: 'https://pinpop.example/legal/privacy/2026-08-01',
    });
  });

  it('allows loopback HTTP only as a normalized development origin', () => {
    expect(requireNormalizedOrigin('http://127.0.0.1:8080', 'api')).toBe('http://127.0.0.1:8080');
    expect(() => requireNormalizedOrigin('http://pinpop.example', 'api')).toThrow();
    expect(() => requireNormalizedOrigin('https://pinpop.example/path', 'api')).toThrow();
    expect(() => requireNormalizedOrigin('https://pinpop.example:8443', 'link')).toThrow();
  });
});

describe('exact local Native callback envelope', () => {
  const callback = 'pinpop-dev://auth/kakao/callback';
  const fragment = '#outcome=cancelled&return=me';
  it('shares the cold/warm prefilter and parser with the AuthSession success path', () => {
    expect(isNativeAuthCallback(callback + fragment, callback)).toBe(true);
    expect(parseNativeAuthLink(callback + fragment, callback)).toEqual({
      kind: 'outcome',
      outcome: 'cancelled',
      returnTarget: 'me',
    });
    expect(
      parseNativeAuthLink(`${callback}#ticket=pp_nt_v1.${OPAQUE}&return=me`, callback).kind,
    ).toBe('membership-ticket');
  });
  it('rejects the Web-only login-completed marker', () => {
    expect(() =>
      parseNativeAuthLink(`${callback}#outcome=login-completed&return=me`, callback),
    ).toThrow(NativeAuthUrlViolation);
  });
  it.each([
    'other://auth/kakao/callback',
    'pinpop-dev://other/kakao/callback',
    'pinpop-dev://auth/kakao/native',
    'pinpop-dev://auth:80/kakao/callback',
    'pinpop-dev://auth:/kakao/callback',
    'pinpop-dev://user@auth/kakao/callback',
    'pinpop-dev://auth/kakao/callback?',
    'pinpop-dev://auth/kakao/callback?x=1',
    'pinpop-dev://auth/kakao/../kakao/callback',
    'pinpop-dev://auth/kakao/%63allback',
    'PINPOP-DEV://auth/kakao/callback',
    'pinpop-dev://AUTH/kakao/callback',
  ])('refuses alternate envelopes even when their origin is null', (envelope) => {
    expect(isNativeAuthCallback(envelope + fragment, callback)).toBe(false);
    expect(() => parseNativeAuthLink(envelope + fragment, callback)).toThrow();
  });
});
