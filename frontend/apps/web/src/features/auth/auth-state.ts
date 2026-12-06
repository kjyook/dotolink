import {
  projectAuthProblemAction,
  type AuthCallbackOutcome,
  type AuthPolicyMetadata,
  type AuthProblemCode,
  type AuthenticatedAccount,
} from '@pinpop/shared';

export const AUTH_STATE_KINDS = [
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
] as const;

export type AuthStateKind = (typeof AUTH_STATE_KINDS)[number];

export type AuthState =
  | { readonly kind: 'bootstrapping' }
  | {
      readonly kind: 'anonymous';
      readonly reason:
        | 'ready'
        | 'signup-expired'
        | 'signup-closed'
        | 'cancelled'
        | 'signed-out'
        | 'session-ended'
        | 'account-deleted';
    }
  | {
      readonly kind: 'policy-required';
      readonly policy: AuthPolicyMetadata;
      readonly presentation: 'initial' | 'stale';
    }
  | { readonly kind: 'redirecting' }
  | {
      readonly kind: 'authenticated';
      readonly account: AuthenticatedAccount;
      readonly policy: AuthPolicyMetadata | null;
      readonly policyPresentation: 'required' | 'stale' | null;
    }
  | { readonly kind: 'refreshing' }
  | {
      readonly kind: 'logging-out';
      readonly scope: 'current' | 'all';
      readonly phase: 'request' | 'checking' | 'error';
      readonly retryAt: number | null;
    }
  | { readonly kind: 'withdrawing' }
  | { readonly kind: 'deletion-pending' }
  | { readonly kind: 'deleted-provider-action-required' }
  | {
      readonly kind: 'retryable-error';
      readonly reason: 'unavailable' | 'callback' | 'network' | 'security';
      readonly retryAt: number | null;
    }
  | {
      readonly kind: 'terminal-error';
      readonly reason: 'callback' | 'contract' | 'account-disabled' | 'security';
    };

export function callbackOutcomeState(
  outcome: Exclude<AuthCallbackOutcome, 'signup-policy-required'>,
): AuthState {
  if (outcome === 'deletion-pending') return { kind: 'deletion-pending' };
  if (outcome === 'cancelled') return { kind: 'anonymous', reason: 'cancelled' };
  if (outcome === 'retryable-error') {
    return { kind: 'retryable-error', reason: 'callback', retryAt: null };
  }
  return { kind: 'terminal-error', reason: 'callback' };
}

export function terminalWebSessionState(code: AuthProblemCode): AuthState | null {
  const action = projectAuthProblemAction(code, 'web');
  if (action.cleanup !== 'web-all-five-cookies' || code === 'AUTH_ACCOUNT_DISABLED') {
    return null;
  }
  return { kind: 'anonymous', reason: 'session-ended' };
}
