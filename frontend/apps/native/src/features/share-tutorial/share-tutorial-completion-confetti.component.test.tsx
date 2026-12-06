vi.mock('../../components/ui/pill-action', () => ({ PillAction: 'mock-button' }));
vi.mock('../../components/ui/image-scrim', () => ({ ImageScrim: 'mock-image-scrim' }));

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const hooks = vi.hoisted(() => {
  interface EffectSlot {
    cleanup?: () => void;
    deps?: readonly unknown[];
  }

  const runtime = {
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    pendingEffects: [] as Array<{
      deps?: readonly unknown[];
      effect: () => void | (() => void);
      index: number;
    }>,
    refIndex: 0,
    refSlots: [] as Array<{ current: unknown }>,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.pendingEffects = [];
      runtime.refIndex = 0;
      runtime.stateIndex = 0;
    },
    flushEffects() {
      for (const pending of runtime.pendingEffects) {
        runtime.effectSlots[pending.index]?.cleanup?.();
        const cleanup = pending.effect();
        runtime.effectSlots[pending.index] = {
          cleanup: typeof cleanup === 'function' ? cleanup : undefined,
          deps: pending.deps,
        };
      }
      runtime.pendingEffects = [];
    },
    reset() {
      for (const effect of runtime.effectSlots) effect.cleanup?.();
      runtime.effectSlots = [];
      runtime.refSlots = [];
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    unmount() {
      for (const effect of runtime.effectSlots) effect.cleanup?.();
      runtime.effectSlots = [];
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = runtime.effectIndex++;
      const previous = runtime.effectSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (!unchanged) runtime.pendingEffects.push({ deps, effect, index });
    },
    useRef<Value>(initialValue: Value) {
      const index = runtime.refIndex++;
      runtime.refSlots[index] ??= { current: initialValue };
      return runtime.refSlots[index] as { current: Value };
    },
    useState<Value>(initialValue: Value | (() => Value)) {
      const index = runtime.stateIndex++;
      if (!(index in runtime.stateSlots)) {
        runtime.stateSlots[index] =
          typeof initialValue === 'function' ? (initialValue as () => Value)() : initialValue;
      }
      const setValue = (next: Value | ((current: Value) => Value)) => {
        const current = runtime.stateSlots[index] as Value;
        runtime.stateSlots[index] =
          typeof next === 'function' ? (next as (current: Value) => Value)(current) : next;
      };
      return [runtime.stateSlots[index] as Value, setValue] as const;
    },
  };
  return runtime;
});

const nativeHarness = vi.hoisted(() => {
  interface TimingRun {
    finish: (finished?: boolean) => void;
  }

  const runtime = {
    appStateListener: undefined as ((state: string) => void) | undefined,
    listenerRemovals: 0,
    reduceMotion: false,
    reduceMotionListener: undefined as ((enabled: boolean) => void) | undefined,
    stopCount: 0,
    timingRuns: [] as TimingRun[],
    values: [] as number[],
    reset() {
      runtime.appStateListener = undefined;
      runtime.listenerRemovals = 0;
      runtime.reduceMotion = false;
      runtime.reduceMotionListener = undefined;
      runtime.stopCount = 0;
      runtime.timingRuns = [];
      runtime.values = [];
    },
  };
  return runtime;
});

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useEffect: hooks.useEffect,
    useRef: hooks.useRef,
    useState: hooks.useState,
  };
});

vi.mock('react-native', () => {
  class MockAnimatedValue {
    interpolate() {
      return 1;
    }

    setValue(value: number) {
      nativeHarness.values.push(value);
    }

    stopAnimation() {
      nativeHarness.stopCount += 1;
    }
  }

  return {
    AccessibilityInfo: {
      addEventListener: (_event: string, listener: (enabled: boolean) => void) => {
        nativeHarness.reduceMotionListener = listener;
        return { remove: () => (nativeHarness.listenerRemovals += 1) };
      },
      isReduceMotionEnabled: () => Promise.resolve(nativeHarness.reduceMotion),
    },
    Animated: {
      Value: MockAnimatedValue,
      View: 'mock-animated-view',
      timing: () => ({
        start: (callback?: (result: { finished: boolean }) => void) => {
          nativeHarness.timingRuns.push({
            finish: (finished = true) => callback?.({ finished }),
          });
        },
      }),
    },
    AppState: {
      addEventListener: (_event: string, listener: (state: string) => void) => {
        nativeHarness.appStateListener = listener;
        return { remove: () => (nativeHarness.listenerRemovals += 1) };
      },
      currentState: 'active',
    },
    Easing: { linear: 'linear' },
    Image: 'mock-image',
    Pressable: 'mock-pressable',
    ScrollView: 'mock-scroll-view',
    StatusBar: 'mock-status-bar',
    StyleSheet: { create: <Value,>(value: Value) => value },
    View: 'mock-view',
    useWindowDimensions: () => ({ fontScale: 1, height: 1366, scale: 2, width: 1024 }),
  };
});

vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 47 }),
}));

vi.mock('@pinpop/design-system/native', () => ({
  nativeLightTokens: {
    color: {
      borderSubtle: 'border-subtle',
      contentPrimary: 'content-primary',
      focusRing: 'focus-ring',
      primary: 'primary',
      successContent: 'success-content',
      successSurface: 'success-surface',
      surface: 'surface',
    },
    radius: { full: 999, lg: 20, md: 12 },
    spacing: { lg: 24, md: 16, sm: 8, xl: 32, xs: 4, xxl: 48 },
  },
}));

vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));

vi.mock('./share-tutorial-icon-assets', () => ({
  SHARE_TUTORIAL_ICON_SOURCES: new Proxy({}, { get: () => 1 }),
}));

vi.mock('./share-tutorial-app-icon-assets', () => ({
  SHARE_TUTORIAL_APP_ICON_SOURCES: new Proxy({}, { get: () => 2 }),
}));

vi.mock('./share-tutorial-social-background', () => ({
  ShareTutorialSocialBackgroundLayer: 'mock-social-background-layer',
}));

import { CompletionConfettiBurst } from './share-tutorial-screen';

function renderConfetti() {
  hooks.beginRender();
  const tree = CompletionConfettiBurst();
  hooks.flushEffects();
  return tree;
}

describe('completion confetti lifecycle', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    hooks.reset();
    nativeHarness.reset();
  });

  afterEach(() => {
    hooks.unmount();
    vi.useRealTimers();
  });

  it('runs one foreground loop, restarts after completion, and pauses in background', async () => {
    renderConfetti();
    await Promise.resolve();
    renderConfetti();

    expect(nativeHarness.timingRuns).toHaveLength(1);
    renderConfetti();
    expect(nativeHarness.timingRuns).toHaveLength(1);

    nativeHarness.timingRuns[0]!.finish();
    expect(vi.getTimerCount()).toBe(1);
    await vi.advanceTimersByTimeAsync(420);
    expect(nativeHarness.timingRuns).toHaveLength(2);

    nativeHarness.appStateListener?.('background');
    renderConfetti();
    nativeHarness.timingRuns[1]!.finish();
    expect(vi.getTimerCount()).toBe(0);

    nativeHarness.appStateListener?.('active');
    renderConfetti();
    expect(nativeHarness.timingRuns).toHaveLength(3);

    nativeHarness.reduceMotionListener?.(true);
    renderConfetti();
    expect(nativeHarness.timingRuns).toHaveLength(3);
    expect(nativeHarness.stopCount).toBeGreaterThan(0);
    expect(nativeHarness.values).toContain(0.52);
  });

  it('stays static when reduced motion is already enabled and removes both listeners', async () => {
    nativeHarness.reduceMotion = true;
    renderConfetti();
    await Promise.resolve();
    renderConfetti();

    expect(nativeHarness.timingRuns).toHaveLength(0);
    expect(nativeHarness.values).toContain(0.52);

    hooks.unmount();
    expect(nativeHarness.listenerRemovals).toBe(2);
  });

  it('positions the burst from its measured rendered layer instead of the wider window', () => {
    const initialTree = renderConfetti();
    const initialPieces = initialTree.props.children as Array<{ props: { style: unknown[] } }>;
    expect((initialPieces[0]!.props.style[1] as { opacity: number }).opacity).toBe(0);

    initialTree.props.onLayout({
      nativeEvent: { layout: { height: 852, width: 480 } },
    });
    const measuredTree = renderConfetti();
    const pieces = measuredTree.props.children as Array<{ props: { style: unknown[] } }>;
    const firstPiecePosition = pieces[0]!.props.style[1] as { left: number; top: number };

    expect(firstPiecePosition.left).toBe(Math.round(0.485 * 480 - 2));
    expect(firstPiecePosition.left).toBeLessThan(480);
    expect(firstPiecePosition.top).toBeGreaterThan(0);
  });
});
