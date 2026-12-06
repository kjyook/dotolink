import { beforeEach, describe, expect, it, vi } from 'vitest';

const motion = vi.hoisted(() => ({
  resolveInitial: undefined as undefined | ((value: boolean) => void),
  reduceChanged: undefined as undefined | ((value: boolean) => void),
  appChanged: undefined as undefined | ((value: string) => void),
  removeReduce: vi.fn(),
  removeApp: vi.fn(),
  start: vi.fn(),
  stop: vi.fn(),
  timing: vi.fn(),
}));
vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  const { hooks } = await import('../../features/map/native-sheet-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
  };
});
vi.mock('react-native', () => ({
  AccessibilityInfo: {
    isReduceMotionEnabled: () =>
      new Promise<boolean>((resolve) => {
        motion.resolveInitial = resolve;
      }),
    addEventListener: (_event: string, callback: (value: boolean) => void) => {
      motion.reduceChanged = callback;
      return { remove: motion.removeReduce };
    },
  },
  AppState: {
    currentState: 'active',
    addEventListener: (_event: string, callback: (value: string) => void) => {
      motion.appChanged = callback;
      return { remove: motion.removeApp };
    },
  },
  Animated: {
    Value: class {
      setValue = vi.fn();
    },
    timing: motion.timing,
    delay: vi.fn(),
    sequence: vi.fn(),
    loop: () => ({ start: motion.start, stop: motion.stop }),
  },
  Easing: { linear: 'linear' },
  StyleSheet: { create: (value: unknown) => value },
  View: 'view',
}));

import { hooks } from '../../features/map/native-sheet-test-support';
import { useSkeletonMotion } from './loading-skeleton';

describe('skeleton motion lifecycle', () => {
  beforeEach(() => {
    hooks.reset();
    vi.clearAllMocks();
  });

  it('starts only after accessibility settings resolve and stops on background, reduced motion and unmount', async () => {
    const render = () => hooks.render(() => useSkeletonMotion());
    expect(render()).toBeNull();
    expect(motion.start).not.toHaveBeenCalled();
    motion.resolveInitial!(false);
    await Promise.resolve();
    expect(render()).not.toBeNull();
    expect(motion.timing).toHaveBeenCalledWith(
      expect.anything(),
      expect.objectContaining({ useNativeDriver: true, isInteraction: false }),
    );
    motion.appChanged!('background');
    expect(render()).toBeNull();
    expect(motion.stop).toHaveBeenCalledTimes(1);
    motion.appChanged!('active');
    expect(render()).not.toBeNull();
    motion.reduceChanged!(true);
    expect(render()).toBeNull();
    expect(motion.stop).toHaveBeenCalledTimes(2);
    motion.reduceChanged!(false);
    render();
    hooks.reset();
    expect(motion.stop).toHaveBeenCalledTimes(3);
    expect(motion.removeReduce).toHaveBeenCalledOnce();
    expect(motion.removeApp).toHaveBeenCalledOnce();
  });

  it('does not let a stale initial setting undo a newer reduced-motion event', async () => {
    const render = () => hooks.render(() => useSkeletonMotion());
    render();
    motion.reduceChanged!(true);
    motion.resolveInitial!(false);
    await Promise.resolve();
    expect(render()).toBeNull();
    expect(motion.start).not.toHaveBeenCalled();
  });

  it('honors the detail motion preference and pauses when its surface becomes hidden', () => {
    expect(hooks.render(() => useSkeletonMotion(true))).toBeNull();
    expect(hooks.render(() => useSkeletonMotion(false))).not.toBeNull();
    expect(hooks.render(() => useSkeletonMotion(false, false))).toBeNull();
    expect(motion.stop).toHaveBeenCalledOnce();
  });
});
