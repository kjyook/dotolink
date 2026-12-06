import { describe, expect, it, vi } from 'vitest';
import { weekRemaining } from './copy';
import { playHaptic, resetHapticsForTest } from './haptics';
import { HubEntryRegistry, PlaygroundResetRegistry } from './registries';
import { scratchLayout } from './scratch-layout';
import { readTenSlot, TEN_SLOT_KEY, TenSlotStore } from './ten-slot';
import { memoryStorage, PLAY, stateBody } from './playground-test-support';

describe('scratch layout', () => {
  it('shows the winning symbol exactly three times and no triple on a loss', () => {
    for (const prize of [5, 10, 30, 100] as const) {
      const cells = scratchLayout('11111111-1111-4111-8111-111111111111', prize);
      const counts = cells.reduce<Record<string, number>>((all, s) => ({ ...all, [s]: (all[s] ?? 0) + 1 }), {});
      expect(cells).toHaveLength(9);
      expect(Object.values(counts).filter((n) => n === 3)).toHaveLength(1);
    }
    const loss = scratchLayout('22222222-2222-4222-8222-222222222222', 0);
    expect(Math.max(...Object.values(loss.reduce<Record<string, number>>((all, s) => ({ ...all, [s]: (all[s] ?? 0) + 1 }), {})))).toBe(2);
    expect(scratchLayout('x', 30)).toEqual(scratchLayout('x', 30));
  });
});

describe('Ten slot', () => {
  it('reads only a well-formed slot', () => {
    const good = { playId: PLAY, finishRequestId: PLAY, startedAt: 'a', finishDeadline: 'b', moves: [[0, 0, 0, 1, 0, 1]] };
    expect(readTenSlot(JSON.stringify(good))).toEqual(good);
    expect(readTenSlot(JSON.stringify({ ...good, playId: 'nope' }))).toBeNull();
    expect(readTenSlot(JSON.stringify({ ...good, moves: [[0, -1, 0, 1, 0, 1]] }))).toBeNull();
    expect(readTenSlot('{')).toBeNull();
    expect(readTenSlot(null)).toBeNull();
  });
  it('never lets a write queued before clear resurrect the slot', async () => {
    const storage = memoryStorage();
    const store = new TenSlotStore(async () => storage);
    const slot = { playId: PLAY, finishRequestId: PLAY, startedAt: 'a', finishDeadline: 'b', moves: [] };
    const pending = store.save(slot);
    await store.clear();
    await pending;
    expect(storage.data[TEN_SLOT_KEY]).toBeUndefined();
    expect(await store.load()).toBeNull();
    // A save issued after the clear belongs to the next play and is kept.
    expect(await store.save(slot)).toBe(true);
    expect(await store.load()).toEqual(slot);
    const broken = new TenSlotStore(async () => ({ ...storage, setItem: () => Promise.reject(new Error('disk full')) }));
    expect(await broken.save(slot)).toBe(false);
  });
});

describe('registries', () => {
  it('runs every reset clearer even when one fails', async () => {
    const registry = new PlaygroundResetRegistry();
    const calls: string[] = [];
    registry.register(() => {
      calls.push('a');
      throw new Error('boom');
    });
    registry.register(async () => void calls.push('b'));
    await registry.reset();
    expect(calls.sort()).toEqual(['a', 'b']);
  });
  it('stops at the first hub hook that claims the entry', () => {
    const registry = new HubEntryRegistry();
    const second = vi.fn(() => true);
    registry.register(() => true);
    registry.register(second);
    registry.enter(stateBody() as never);
    expect(second).not.toHaveBeenCalled();
  });
});

describe('haptics guard', () => {
  it('is a no-op without the native module and survives a rejecting call', async () => {
    resetHapticsForTest(null);
    expect(() => playHaptic('pop')).not.toThrow();
    const impactAsync = vi.fn(() => Promise.reject(new Error('no taptic')));
    const notificationAsync = vi.fn(() => Promise.resolve());
    resetHapticsForTest({
      impactAsync,
      notificationAsync,
      ImpactFeedbackStyle: { Light: 'light' },
      NotificationFeedbackType: { Success: 'success', Warning: 'warning' },
    } as never);
    playHaptic('pop');
    playHaptic('win');
    playHaptic('lose');
    await Promise.resolve();
    expect(impactAsync).toHaveBeenCalledWith('light');
    expect(notificationAsync.mock.calls).toEqual([['success'], ['warning']]);
    resetHapticsForTest(undefined);
  });
});

describe('week remaining', () => {
  it('counts down to the next Monday 00:00 KST', () => {
    // Sunday 2026-11-22 23:00 KST = 14:00Z → one hour left.
    expect(weekRemaining(Date.parse('2026-11-22T14:00:00Z'))).toBe('1시간 남음');
    // Monday 00:00 KST exactly starts a new week of seven days.
    expect(weekRemaining(Date.parse('2026-11-22T15:00:00Z'))).toBe('7일 0시간 남음');
  });
});
