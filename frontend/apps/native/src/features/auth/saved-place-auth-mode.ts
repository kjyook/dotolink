import type { NativeAuthState } from './auth-runtime';

export type NativeSavedPlaceLibraryAuthMode =
  'loading' | 'authenticated' | 'login' | 'policy' | 'terminal';

export function projectNativeSavedPlaceLibraryAuthMode(
  state: NativeAuthState,
  runtimeActive: boolean,
): NativeSavedPlaceLibraryAuthMode {
  if (!runtimeActive) return 'loading';
  if (state.phase === 'authenticated' || state.phase === 'refreshing') return 'authenticated';
  if (state.phase === 'anonymous') return 'login';
  if (state.phase === 'policy-required' || state.phase === 'signup-policy-required') {
    return 'policy';
  }
  if (
    state.phase === 'terminal-error' ||
    state.phase === 'retryable-error' ||
    state.phase === 'storage-unavailable' ||
    state.phase === 'deletion-pending'
  ) {
    return 'terminal';
  }
  return 'loading';
}
