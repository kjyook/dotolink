import type { NativeAuthState } from './auth-runtime';

/** Matches the account header; login/signup close controls are not page Back. */
export function nativeAuthShowsBack(state: NativeAuthState, residualRecovery = false): boolean {
  if (residualRecovery) return true;
  if (
    [
      'anonymous',
      'opening-browser',
      'waiting-for-link',
      'exchanging-ticket',
      'signup-policy-required',
    ].includes(state.phase)
  )
    return false;
  return (
    state.phase !== 'retryable-error' || (state.reason !== 'browser' && state.reason !== 'link')
  );
}
