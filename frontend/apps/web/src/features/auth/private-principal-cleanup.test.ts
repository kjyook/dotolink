import { describe, expect, it, vi } from 'vitest';

import { PrivatePrincipalCleanupRegistry } from './private-principal-cleanup';

describe('private principal cleanup registry', () => {
  it('deduplicates by owner and runs every cleanup once', () => {
    const registry = new PrivatePrincipalCleanupRegistry();
    const owner = {};
    const replaced = vi.fn();
    const current = vi.fn();
    const other = vi.fn();
    registry.register(owner, replaced);
    registry.register(owner, current);
    registry.register({}, other);

    registry.runAll();
    registry.runAll();

    expect(replaced).not.toHaveBeenCalled();
    expect(current).toHaveBeenCalledTimes(1);
    expect(other).toHaveBeenCalledTimes(1);
  });

  it('continues closing other private boundaries if one cleanup throws', () => {
    const registry = new PrivatePrincipalCleanupRegistry();
    const completed = vi.fn();
    registry.register({}, () => {
      throw new Error('cleanup failed');
    });
    registry.register({}, completed);

    expect(() => registry.runAll()).not.toThrow();
    expect(completed).toHaveBeenCalledTimes(1);
  });

  it('unregisters an unmounted owner without deleting a newer replacement', () => {
    const registry = new PrivatePrincipalCleanupRegistry();
    const owner = {};
    const stale = vi.fn();
    const current = vi.fn();
    const unregisterStale = registry.register(owner, stale);
    const unregisterCurrent = registry.register(owner, current);

    unregisterStale();
    registry.runAll();
    unregisterCurrent();

    expect(stale).not.toHaveBeenCalled();
    expect(current).toHaveBeenCalledTimes(1);
  });
});
