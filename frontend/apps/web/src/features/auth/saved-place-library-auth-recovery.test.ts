import { describe, expect, it, vi } from 'vitest';

import { SavedPlaceLibraryAuthRecoveryAuthority } from './saved-place-library-auth-recovery';

describe('saved-place library auth recovery authority', () => {
  it('coalesces parallel recovery for the same principal epoch', async () => {
    let settle!: (value: boolean) => void;
    const recover = vi.fn(
      () =>
        new Promise<boolean>((resolve) => {
          settle = resolve;
        }),
    );
    const authority = new SavedPlaceLibraryAuthRecoveryAuthority();

    const detail = authority.run(7, recover);
    const favorite = authority.run(7, recover);
    const visit = authority.run(7, recover);

    expect(recover).toHaveBeenCalledOnce();
    expect(favorite).toBe(detail);
    expect(visit).toBe(detail);

    settle(true);
    await expect(Promise.all([detail, favorite, visit])).resolves.toEqual([true, true, true]);
  });

  it('does not lend an active recovery to a different principal epoch', async () => {
    let settle!: (value: boolean) => void;
    const authority = new SavedPlaceLibraryAuthRecoveryAuthority();
    const active = authority.run(
      7,
      () =>
        new Promise<boolean>((resolve) => {
          settle = resolve;
        }),
    );
    const staleRecovery = vi.fn(async () => true);

    await expect(authority.run(8, staleRecovery)).resolves.toBe(false);
    expect(staleRecovery).not.toHaveBeenCalled();

    settle(true);
    await expect(active).resolves.toBe(true);
  });

  it('releases the single-flight slot after failure', async () => {
    const authority = new SavedPlaceLibraryAuthRecoveryAuthority();

    await expect(authority.run(7, async () => false)).resolves.toBe(false);
    await expect(authority.run(7, async () => true)).resolves.toBe(true);
  });
});
