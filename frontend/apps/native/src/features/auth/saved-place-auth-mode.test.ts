import { describe, expect, it } from 'vitest';

import { projectNativeSavedPlaceLibraryAuthMode } from './saved-place-auth-mode';

describe('Native saved-place Auth presentation mode', () => {
  it('keeps an established active runtime usable during a same-lineage access refresh', () => {
    expect(projectNativeSavedPlaceLibraryAuthMode({ phase: 'refreshing' }, true)).toBe(
      'authenticated',
    );
  });

  it('does not expose private content during cold boot or foreground revalidation', () => {
    expect(projectNativeSavedPlaceLibraryAuthMode({ phase: 'refreshing' }, false)).toBe('loading');
    expect(projectNativeSavedPlaceLibraryAuthMode({ phase: 'bootstrapping' }, false)).toBe(
      'loading',
    );
  });

  it('keeps principal-invalidating and terminal states non-authenticated', () => {
    expect(
      projectNativeSavedPlaceLibraryAuthMode({ phase: 'anonymous', notice: 'none' }, true),
    ).toBe('login');
    expect(
      projectNativeSavedPlaceLibraryAuthMode(
        { phase: 'terminal-error', reason: 'account-unavailable' },
        true,
      ),
    ).toBe('terminal');
  });
});
