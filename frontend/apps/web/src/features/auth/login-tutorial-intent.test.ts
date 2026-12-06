import { describe, expect, it } from 'vitest';

import { LoginTutorialIntentAuthority } from './login-tutorial-intent';

describe('Web login tutorial intent authority', () => {
  it('survives retryable recovery and is consumed exactly once by the verified principal', () => {
    const intent = new LoginTutorialIntentAuthority('login-completed');

    // A 503/network response makes no terminal decision and therefore does not discard.
    expect(intent.consumeForVerifiedPrincipal()).toBe(true);
    expect(intent.consumeForVerifiedPrincipal()).toBe(false);
  });

  it('cannot survive a terminal session outcome', () => {
    const intent = new LoginTutorialIntentAuthority('login-completed');

    intent.discard();

    expect(intent.consumeForVerifiedPrincipal()).toBe(false);
  });

  it('discards an older completion before a new login context starts or fails', () => {
    const intent = new LoginTutorialIntentAuthority('signup-policy-required');

    intent.discard();

    // Neither a failed new start nor a later ambient session may re-arm the older context.
    expect(intent.consumeForVerifiedPrincipal()).toBe(false);
    expect(intent.consumeForVerifiedPrincipal()).toBe(false);
  });
});
