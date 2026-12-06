import { describe, expect, it } from 'vitest';

import { AUTH_STATE_KINDS, callbackOutcomeState, terminalWebSessionState } from './auth-state';

describe('Web auth closed state union', () => {
  it('matches the exact R40 top-level states', () => {
    expect(AUTH_STATE_KINDS).toEqual([
      'bootstrapping',
      'anonymous',
      'policy-required',
      'redirecting',
      'authenticated',
      'refreshing',
      'logging-out',
      'withdrawing',
      'deletion-pending',
      'deleted-provider-action-required',
      'retryable-error',
      'terminal-error',
    ]);
  });

  it('keeps callback outcomes inside the closed state union', () => {
    expect(callbackOutcomeState('cancelled')).toEqual({
      kind: 'anonymous',
      reason: 'cancelled',
    });
    expect(callbackOutcomeState('deletion-pending')).toEqual({
      kind: 'deletion-pending',
    });
    expect(callbackOutcomeState('retryable-error').kind).toBe('retryable-error');
    expect(callbackOutcomeState('terminal-error').kind).toBe('terminal-error');
  });

  it('returns every terminal Web refresh cleanup to an anonymous session state', () => {
    for (const code of [
      'AUTH_REFRESH_MISSING',
      'AUTH_REFRESH_INVALID',
      'AUTH_REFRESH_EXPIRED',
      'AUTH_REFRESH_AMBIGUOUS_EXPIRED',
      'AUTH_SESSION_REVOKED',
      'AUTH_REFRESH_REUSED',
    ] as const) {
      expect(terminalWebSessionState(code)).toEqual({
        kind: 'anonymous',
        reason: 'session-ended',
      });
    }
    expect(terminalWebSessionState('AUTH_ACCOUNT_DISABLED')).toBeNull();
    expect(terminalWebSessionState('AUTH_INTERNAL_RETRYABLE')).toBeNull();
  });
});
