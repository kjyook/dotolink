import { beforeEach, describe, expect, it, vi } from 'vitest';

describe('auth callback entry bootstrap', () => {
  beforeEach(() => {
    vi.resetModules();
  });

  it('sanitizes once and transfers only the allowlisted outcome once', async () => {
    const { initializeAuthCallbackEntry, takeInitialAuthCallbackOutcome } =
      await import('./auth-callback-entry-bootstrap');
    const replaceState = vi.fn();
    const location = {
      pathname: '/archive',
      search: '?discarded=1',
      hash: '#auth=cancelled',
    } as Location;
    const history = { state: { next: true }, replaceState } as unknown as History;

    initializeAuthCallbackEntry(location, history);
    initializeAuthCallbackEntry(
      { pathname: '/me', search: '', hash: '#auth=terminal-error' } as Location,
      history,
    );

    expect(replaceState).toHaveBeenCalledTimes(1);
    expect(replaceState).toHaveBeenCalledWith({ next: true }, '', '/archive');
    expect(takeInitialAuthCallbackOutcome()).toBe('cancelled');
    expect(takeInitialAuthCallbackOutcome()).toBeNull();
  });

  it('fails closed if the hydration consumer runs before instrumentation', async () => {
    const { takeInitialAuthCallbackOutcome } = await import('./auth-callback-entry-bootstrap');

    expect(() => takeInitialAuthCallbackOutcome()).toThrow(
      'auth callback entry bootstrap unavailable',
    );
  });
});
