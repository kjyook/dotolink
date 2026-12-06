import type { WebAuthCallbackOutcome } from '@pinpop/shared';

/**
 * Memory-only ownership for the tutorial that belongs to one completed Web login context.
 * Retryable recovery keeps the authority alive; terminal session outcomes and a new login
 * context discard it before any later ambient principal can be observed.
 */
export class LoginTutorialIntentAuthority {
  private pending: boolean;

  constructor(initialCallbackOutcome: WebAuthCallbackOutcome | null) {
    this.pending =
      initialCallbackOutcome === 'login-completed' ||
      initialCallbackOutcome === 'signup-policy-required';
  }

  discard(): void {
    this.pending = false;
  }

  consumeForVerifiedPrincipal(): boolean {
    if (!this.pending) return false;
    this.pending = false;
    return true;
  }
}
