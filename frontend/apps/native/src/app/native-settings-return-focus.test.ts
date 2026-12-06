import type { View } from 'react-native';
import { beforeEach, describe, expect, it, vi } from 'vitest';
const native = vi.hoisted(() => ({
  state: 'active' as string | null,
  queued: [] as (() => void)[],
  schedule: vi.fn(),
  handle: vi.fn(),
  focus: vi.fn(),
}));
vi.mock('react-native', () => ({
  AppState: {
    get currentState() {
      return native.state;
    },
  },
  InteractionManager: { runAfterInteractions: native.schedule },
  findNodeHandle: native.handle,
  AccessibilityInfo: { setAccessibilityFocus: native.focus },
}));
import { deferNativeSettingsReturnFocus } from './map-entry-epoch';
const view = {} as View;
const settle = async () => {
  await vi.dynamicImportSettled();
};
beforeEach(() => {
  native.state = 'active';
  native.queued = [];
  native.schedule.mockReset().mockImplementation((task: () => void) => {
    native.queued.push(task);
    return { cancel: vi.fn() };
  });
  native.handle.mockReset().mockReturnValue(42);
  native.focus.mockReset();
});
describe('best-effort Settings Back focus', () => {
  it('waits for interactions and resolves the currently mounted target once', async () => {
    const target = vi.fn(() => view);
    deferNativeSettingsReturnFocus(target);
    await settle();
    expect(target).not.toHaveBeenCalled();
    expect(native.focus).not.toHaveBeenCalled();
    native.queued.shift()!();
    expect(target).toHaveBeenCalledOnce();
    expect(native.handle).toHaveBeenCalledExactlyOnceWith(view);
    expect(native.focus).toHaveBeenCalledExactlyOnceWith(42);
  });
  it.each([null, 'inactive', 'background'])(
    'skips focus if foreground becomes %s before completion',
    async (state) => {
      const target = vi.fn(() => view);
      deferNativeSettingsReturnFocus(target);
      await settle();
      native.state = state;
      native.queued.shift()!();
      expect(target).not.toHaveBeenCalled();
      expect(native.focus).not.toHaveBeenCalled();
    },
  );
  it.each(['target', 'handle'])('skips a missing %s', async (missing) => {
    if (missing === 'handle') native.handle.mockReturnValue(null);
    deferNativeSettingsReturnFocus(() => (missing === 'target' ? null : view));
    await settle();
    native.queued.shift()!();
    expect(native.focus).not.toHaveBeenCalled();
  });
  it.each(['schedule', 'target', 'handle', 'focus'])(
    'contains an exception at %s without retrying navigation or focus',
    async (where) => {
      const fail = () => {
        throw Error('Synthetic detached native view');
      };
      if (where === 'schedule') native.schedule.mockImplementation(fail);
      if (where === 'handle') native.handle.mockImplementation(fail);
      if (where === 'focus') native.focus.mockImplementation(fail);
      expect(() =>
        deferNativeSettingsReturnFocus(where === 'target' ? fail : () => view),
      ).not.toThrow();
      await settle();
      expect(() => native.queued.splice(0).forEach((task) => task())).not.toThrow();
      expect(native.schedule).toHaveBeenCalledOnce();
      expect(native.focus.mock.calls.length).toBeLessThanOrEqual(1);
    },
  );
});
