import { describe, expect, it, vi } from 'vitest';

import { SavedPlaceSessionReloadAuthority } from './saved-place-session-reload';

function authority(
  overrides: {
    readonly begin?: () => boolean;
    readonly epoch?: () => number;
    readonly active?: () => boolean;
    readonly random?: () => number;
    readonly reload?: () => Promise<boolean>;
    readonly wait?: (delayMs: number) => Promise<void>;
  } = {},
) {
  const finish = vi.fn();
  const reload = vi.fn(overrides.reload ?? (async () => true));
  const wait = vi.fn(overrides.wait ?? (async () => undefined));
  return {
    finish,
    reload,
    wait,
    authority: new SavedPlaceSessionReloadAuthority({
      begin: overrides.begin ?? (() => true),
      finish,
      currentPrincipalEpoch: overrides.epoch ?? (() => 7),
      principalActive: overrides.active ?? (() => true),
      random: overrides.random ?? (() => 0.5),
      reload,
      wait,
    }),
  };
}

describe('saved-place Web session reload authority', () => {
  it('returns authority only for a completed reload of the same active principal epoch', async () => {
    const current = authority();

    await expect(current.authority.reload(7)).resolves.toBe('reloaded');
    expect(current.wait).toHaveBeenCalledWith(250);
    expect(current.reload).toHaveBeenCalledTimes(1);
    expect(current.finish).toHaveBeenCalledTimes(1);
  });

  it('does not reload or authorize when another auth action owns the surface', async () => {
    const current = authority({ begin: () => false });

    await expect(current.authority.reload(7)).resolves.toBe('not-started');
    expect(current.wait).not.toHaveBeenCalled();
    expect(current.reload).not.toHaveBeenCalled();
    expect(current.finish).not.toHaveBeenCalled();
  });

  it('rejects reload failure and principal loss without authorizing a save retry', async () => {
    const failed = authority({ reload: async () => false });
    await expect(failed.authority.reload(7)).resolves.toBe('failed');

    let epoch = 7;
    const changed = authority({
      epoch: () => epoch,
      reload: async () => {
        epoch = 8;
        return true;
      },
    });
    await expect(changed.authority.reload(7)).resolves.toBe('failed');
  });

  it('rejects a concurrent duplicate while the first reload is pending', async () => {
    let settle!: (value: boolean) => void;
    const current = authority({
      reload: () =>
        new Promise<boolean>((resolve) => {
          settle = resolve;
        }),
    });

    const first = current.authority.reload(7);
    await expect(current.authority.reload(7)).resolves.toBe('not-started');
    settle(true);
    await expect(first).resolves.toBe('reloaded');
    expect(current.reload).toHaveBeenCalledTimes(1);
  });

  it('waits with bounded jitter and rechecks the principal before calling reload', async () => {
    let epoch = 7;
    const current = authority({
      epoch: () => epoch,
      random: () => 0.999,
      wait: async () => {
        epoch = 8;
      },
    });

    await expect(current.authority.reload(7)).resolves.toBe('failed');
    expect(current.wait).toHaveBeenCalledWith(300);
    expect(current.reload).not.toHaveBeenCalled();
    expect(current.finish).toHaveBeenCalledTimes(1);
  });
});
