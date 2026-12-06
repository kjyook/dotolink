import { describe, expect, it, vi } from 'vitest';
const focusNative = vi.hoisted(() => ({
  state: 'active' as string | null,
  queued: [] as (() => void)[],
  focus: vi.fn(),
}));
vi.mock('react-native', () => ({
  AppState: {
    get currentState() {
      return focusNative.state;
    },
  },
  InteractionManager: { runAfterInteractions: (fn: () => void) => focusNative.queued.push(fn) },
  findNodeHandle: () => 1,
  AccessibilityInfo: { setAccessibilityFocus: focusNative.focus },
}));

import {
  deferNativeSettingsReturnFocus,
  advanceMapEntryEpoch,
  createMapEntryEpochCoordinator,
  createMapEntryEpochState,
  createMapHomeEntryEpochCoordinator,
} from './map-entry-epoch';

describe('Native logical map-entry epoch', () => {
  it('counts first activation and every non-map to map transition exactly once', () => {
    const initial = createMapEntryEpochState();
    const firstEntry = advanceMapEntryEpoch(initial, true);
    const firstRerender = advanceMapEntryEpoch(firstEntry, true);
    const away = advanceMapEntryEpoch(firstRerender, false);
    const secondEntry = advanceMapEntryEpoch(away, true);

    expect(firstEntry).toEqual({ active: true, epoch: 1 });
    expect(firstRerender).toBe(firstEntry);
    expect(away).toEqual({ active: false, epoch: 1 });
    expect(secondEntry).toEqual({ active: true, epoch: 2 });
  });

  it('does not confuse a renderer remount or provider retry with a route entry', () => {
    const entry = advanceMapEntryEpoch(createMapEntryEpochState(), true);

    expect(advanceMapEntryEpoch(entry, true)).toBe(entry);
    expect(advanceMapEntryEpoch(entry, true)).toBe(entry);
    expect(entry.epoch).toBe(1);
  });

  it('does not count an aborted non-map render as a committed route transition', () => {
    const coordinator = createMapEntryEpochCoordinator();

    expect(coordinator.preview(true)).toEqual({ active: true, epoch: 1 });
    coordinator.commit(true);

    // React may render this projection and discard it before layout effects.
    expect(coordinator.preview(false)).toEqual({ active: false, epoch: 1 });
    expect(coordinator.current()).toEqual({ active: true, epoch: 1 });

    expect(coordinator.preview(true)).toEqual({ active: true, epoch: 1 });
    coordinator.commit(true);
    expect(coordinator.current()).toEqual({ active: true, epoch: 1 });
  });

  it('counts only committed leave-and-return transitions', () => {
    const coordinator = createMapEntryEpochCoordinator();

    coordinator.commit(true);
    coordinator.commit(false);
    expect(coordinator.preview(true)).toEqual({ active: true, epoch: 2 });
    coordinator.commit(true);

    expect(coordinator.current()).toEqual({ active: true, epoch: 2 });
  });
});

describe('genuine map-home entry', () => {
  it('arms only on the first committed product presentation and preserves covers/resume', () => {
    const root = createMapHomeEntryEpochCoordinator();
    root.commit(true, false);
    expect(root.current().epoch).toBe(0);
    expect(root.preview(true, true).epoch).toBe(1);
    expect(root.current().epoch).toBe(0); // discarded render has no authority
    root.commit(true, true);
    root.commit(true, false); // notification/settings/detail/foreground cover
    root.commit(true, true);
    expect(root.current().epoch).toBe(1);
    root.preview(false, false); // aborted route departure
    root.commit(true, true);
    expect(root.current().epoch).toBe(1);
    root.commit(false, false);
    root.commit(true, true);
    expect(root.current().epoch).toBe(2);
  });
});

it.each(['active', 'background', null])(
  'deferred Settings return focus requires current foreground: %s',
  async (state) => {
    focusNative.state = state;
    focusNative.focus.mockClear();
    focusNative.queued = [];
    deferNativeSettingsReturnFocus(() => ({}) as any);
    await vi.dynamicImportSettled();
    focusNative.queued.forEach((fn) => fn());
    expect(focusNative.focus).toHaveBeenCalledTimes(state === 'active' ? 1 : 0);
  },
);
it('does not focus an origin that unmounted or changed principal before deferral', async () => {
  focusNative.state = 'active';
  focusNative.focus.mockClear();
  focusNative.queued = [];
  let current = true;
  deferNativeSettingsReturnFocus(() => (current ? ({} as any) : null));
  await vi.dynamicImportSettled();
  current = false;
  focusNative.queued.forEach((fn) => fn());
  expect(focusNative.focus).not.toHaveBeenCalled();
});
