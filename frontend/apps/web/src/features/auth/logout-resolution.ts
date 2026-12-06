import type { AuthenticatedAccount } from '@pinpop/shared';

import { isAuthProblem, isOutcomeUnknownTransportFailure } from './auth-api';
import { terminalWebSessionState } from './auth-state';

export type WebLogoutScope = 'current' | 'all';
export type WebLogoutPhase = 'request' | 'checking';

export type WebLogoutResult =
  { readonly kind: 'signed-out' } | { readonly kind: 'failed'; readonly failure: unknown };

export interface WebLogoutDependencies {
  readonly logout: (scope: WebLogoutScope) => Promise<void>;
  readonly me: () => Promise<AuthenticatedAccount>;
  readonly recover: () => Promise<AuthenticatedAccount>;
  readonly onPhase: (phase: WebLogoutPhase) => void;
}

function accessNeedsRefresh(failure: unknown): boolean {
  return (
    isAuthProblem(failure, 'AUTH_ACCESS_MISSING') ||
    isAuthProblem(failure, 'AUTH_ACCESS_EXPIRED') ||
    isAuthProblem(failure, 'AUTH_ACCESS_INVALID')
  );
}

function confirmsSessionEnded(failure: unknown): boolean {
  return isAuthProblem(failure) && terminalWebSessionState(failure.problem.code) !== null;
}

async function probeSession(
  dependencies: WebLogoutDependencies,
): Promise<'active' | 'signed-out' | { readonly failure: unknown }> {
  try {
    await dependencies.me();
    return 'active';
  } catch (failure) {
    if (confirmsSessionEnded(failure)) return 'signed-out';
    if (!accessNeedsRefresh(failure)) return { failure };
  }

  try {
    await dependencies.recover();
    return 'active';
  } catch (failure) {
    return confirmsSessionEnded(failure) ? 'signed-out' : { failure };
  }
}

async function requestLogout(
  dependencies: WebLogoutDependencies,
  scope: WebLogoutScope,
  resolveUnknownOutcome: boolean,
): Promise<WebLogoutResult> {
  dependencies.onPhase('request');
  try {
    await dependencies.logout(scope);
    return { kind: 'signed-out' };
  } catch (failure) {
    if (!resolveUnknownOutcome || !isOutcomeUnknownTransportFailure(failure)) {
      return { kind: 'failed', failure };
    }
  }

  dependencies.onPhase('checking');
  const probe = await probeSession(dependencies);
  if (probe === 'signed-out') return { kind: 'signed-out' };
  if (probe !== 'active') return { kind: 'failed', failure: probe.failure };

  // Logout is idempotent. A single verified-active session may replay the
  // mutation once, but another unknown response is surfaced for explicit
  // recovery instead of starting an unbounded request loop.
  return requestLogout(dependencies, scope, false);
}

/**
 * Runs the current/all-session logout contract without assuming that a lost
 * mutation response means success. Error recovery probes the session first;
 * only a verified-active session is allowed one idempotent logout retry.
 */
export async function runWebLogout(
  dependencies: WebLogoutDependencies,
  scope: WebLogoutScope,
  mode: 'initial' | 'retry',
): Promise<WebLogoutResult> {
  if (mode === 'retry') {
    dependencies.onPhase('checking');
    const probe = await probeSession(dependencies);
    if (probe === 'signed-out') return { kind: 'signed-out' };
    if (probe !== 'active') return { kind: 'failed', failure: probe.failure };
  }
  return requestLogout(dependencies, scope, mode === 'initial');
}
