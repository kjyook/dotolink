import { describe, expect, it, vi } from 'vitest';

import { policyLinks, snapshotAuthCallbackEntry, validateKakaoAuthorizationUrl } from './auth-url';

describe('auth callback entry fragment', () => {
  it('snapshots only an exact closed callback outcome and immediately sanitizes the URL', () => {
    const replaceState = vi.fn();
    expect(
      snapshotAuthCallbackEntry(
        {
          pathname: '/me',
          search: '?state=discarded',
          hash: '#auth=signup-policy-required',
        } as Location,
        { state: { next: true }, replaceState } as unknown as History,
      ),
    ).toBe('signup-policy-required');
    expect(replaceState).toHaveBeenCalledWith({ next: true }, '', '/me');
  });

  it('discards missing, encoded, unknown and query-carried outcomes', () => {
    for (const hash of [
      '',
      '#auth=%63ancelled',
      '#auth=unknown',
      '#auth=cancelled&state=secret',
      '#state=secret',
    ]) {
      const replaceState = vi.fn();
      expect(
        snapshotAuthCallbackEntry(
          { pathname: '/me', search: '?auth=cancelled', hash } as Location,
          { state: null, replaceState } as unknown as History,
        ),
      ).toBeNull();
      expect(replaceState).toHaveBeenCalledWith(null, '', '/me');
    }
  });

  it('accepts the remaining exact callback outcomes without decoding', () => {
    for (const outcome of [
      'deletion-pending',
      'cancelled',
      'retryable-error',
      'terminal-error',
    ] as const) {
      const replaceState = vi.fn();
      expect(
        snapshotAuthCallbackEntry(
          { pathname: '/archive', search: '', hash: `#auth=${outcome}` } as Location,
          { state: { next: true }, replaceState } as unknown as History,
        ),
      ).toBe(outcome);
    }
  });

  it('accepts the Web-only verified-login UI marker', () => {
    const replaceState = vi.fn();
    expect(
      snapshotAuthCallbackEntry(
        { pathname: '/', search: '', hash: '#auth=login-completed' } as Location,
        { state: null, replaceState } as unknown as History,
      ),
    ).toBe('login-completed');
    expect(replaceState).toHaveBeenCalledWith(null, '', '/');
  });

  it('does not preserve raw query or fragment bytes in browser history', () => {
    const replaceState = vi.fn();
    snapshotAuthCallbackEntry(
      { pathname: '/', search: '?code=provider-code', hash: '#state=provider-state' } as Location,
      { state: { next: true }, replaceState } as unknown as History,
    );
    expect(replaceState).toHaveBeenCalledWith({ next: true }, '', '/');
  });
});

describe('trusted navigation targets', () => {
  it('checks only the approved Kakao URL envelope and preserves original bytes', () => {
    const target = 'https://kauth.kakao.com/oauth/authorize?client_id=a&scope=profile_nickname';
    expect(validateKakaoAuthorizationUrl(target)).toBe(target);
  });

  it('rejects unsafe Kakao envelopes without interpreting query fields', () => {
    for (const target of [
      'http://kauth.kakao.com/oauth/authorize?a=1',
      'https://evil.example/oauth/authorize?a=1',
      'https://kauth.kakao.com:444/oauth/authorize?a=1',
      'https://user@kauth.kakao.com/oauth/authorize?a=1',
      'https://kauth.kakao.com/oauth/authorize/extra?a=1',
      'https://kauth.kakao.com/oauth/authorize?a=1#secret',
      `https://kauth.kakao.com/oauth/authorize?x=${'a'.repeat(2_048)}`,
    ]) {
      expect(() => validateKakaoAuthorizationUrl(target)).toThrow(
        'invalid Kakao authorization target',
      );
    }
  });

  it('composes policy links from the current exact origin and fixed paths', () => {
    expect(
      policyLinks(
        {
          termsVersion: 'terms-v1',
          privacyVersion: 'privacy-v1',
          termsPath: '/legal/terms/terms-v1',
          privacyPath: '/legal/privacy/privacy-v1',
        },
        'https://pinpop.example',
      ),
    ).toEqual({
      terms: 'https://pinpop.example/legal/terms/terms-v1',
      privacy: 'https://pinpop.example/legal/privacy/privacy-v1',
    });
  });

  it('allows loopback HTTP but rejects non-loopback HTTP and malformed origins', () => {
    const policy = {
      termsVersion: 'terms-v1',
      privacyVersion: 'privacy-v1',
      termsPath: '/legal/terms/terms-v1',
      privacyPath: '/legal/privacy/privacy-v1',
    } as const;
    expect(policyLinks(policy, 'http://localhost:3000').terms).toBe(
      'http://localhost:3000/legal/terms/terms-v1',
    );
    expect(() => policyLinks(policy, 'http://pinpop.example')).toThrow('invalid Web origin');
    expect(() => policyLinks(policy, '')).toThrow('invalid Web origin');
  });
});
