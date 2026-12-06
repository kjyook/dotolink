import {
  AUTH_PROBLEM_RETRYABLE,
  AUTH_PROBLEM_STATUS,
  AUTH_PROBLEM_TITLE,
  AUTH_PROBLEM_TYPE,
  type AuthProblemCode,
  type AuthenticatedAccount,
} from '@pinpop/shared';
import { describe, expect, it, vi } from 'vitest';

import { AuthApiFailure } from './auth-api';
import { runWebLogout, type WebLogoutPhase } from './logout-resolution';

const ACCOUNT = {
  schemaVersion: '1',
  state: 'authenticated',
  provider: 'kakao',
  policyAcceptanceRequired: false,
} as AuthenticatedAccount;

function problem(code: AuthProblemCode) {
  return new AuthApiFailure('problem', {
    type: AUTH_PROBLEM_TYPE,
    title: AUTH_PROBLEM_TITLE,
    status: AUTH_PROBLEM_STATUS[code] ?? 500,
    code,
    retryable: AUTH_PROBLEM_RETRYABLE[code],
  });
}

describe('Web logout response resolution', () => {
  it('completes without a session probe after an observed success', async () => {
    const phases: WebLogoutPhase[] = [];
    const logout = vi.fn(async () => undefined);
    const me = vi.fn(async () => ACCOUNT);
    const recover = vi.fn(async () => ACCOUNT);

    await expect(
      runWebLogout(
        { logout, me, recover, onPhase: (phase) => phases.push(phase) },
        'current',
        'initial',
      ),
    ).resolves.toEqual({ kind: 'signed-out' });
    expect(phases).toEqual(['request']);
    expect(logout).toHaveBeenCalledTimes(1);
    expect(me).not.toHaveBeenCalled();
    expect(recover).not.toHaveBeenCalled();
  });

  it('probes a lost response and retries once only after verifying an active session', async () => {
    const phases: WebLogoutPhase[] = [];
    const logout = vi
      .fn<() => Promise<void>>()
      .mockRejectedValueOnce(new AuthApiFailure('transport'))
      .mockResolvedValueOnce(undefined);

    await expect(
      runWebLogout(
        {
          logout,
          me: async () => ACCOUNT,
          recover: async () => ACCOUNT,
          onPhase: (phase) => phases.push(phase),
        },
        'current',
        'initial',
      ),
    ).resolves.toEqual({ kind: 'signed-out' });
    expect(phases).toEqual(['request', 'checking', 'request']);
    expect(logout).toHaveBeenCalledTimes(2);
  });

  it('treats terminal refresh proof as signed out without replaying logout', async () => {
    const logout = vi.fn<() => Promise<void>>().mockRejectedValue(new AuthApiFailure('transport'));

    await expect(
      runWebLogout(
        {
          logout,
          me: async () => {
            throw problem('AUTH_ACCESS_MISSING');
          },
          recover: async () => {
            throw problem('AUTH_REFRESH_MISSING');
          },
          onPhase: () => undefined,
        },
        'current',
        'initial',
      ),
    ).resolves.toEqual({ kind: 'signed-out' });
    expect(logout).toHaveBeenCalledTimes(1);
  });

  it('keeps an inconclusive retry as an error and does not issue another mutation', async () => {
    const failure = new AuthApiFailure('transport');
    const logout = vi.fn(async () => undefined);

    await expect(
      runWebLogout(
        {
          logout,
          me: async () => {
            throw failure;
          },
          recover: async () => ACCOUNT,
          onPhase: () => undefined,
        },
        'current',
        'retry',
      ),
    ).resolves.toEqual({ kind: 'failed', failure });
    expect(logout).not.toHaveBeenCalled();
  });

  it('does not loop after a second unknown logout response', async () => {
    const failure = new AuthApiFailure('transport');
    const logout = vi.fn<() => Promise<void>>().mockRejectedValue(failure);

    await expect(
      runWebLogout(
        {
          logout,
          me: async () => ACCOUNT,
          recover: async () => ACCOUNT,
          onPhase: () => undefined,
        },
        'all',
        'initial',
      ),
    ).resolves.toEqual({ kind: 'failed', failure });
    expect(logout).toHaveBeenCalledTimes(2);
  });
});
