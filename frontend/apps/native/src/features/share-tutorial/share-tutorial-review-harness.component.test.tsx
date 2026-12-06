import { beforeEach, describe, expect, it, vi } from 'vitest';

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
    reducerIndex: 0,
    reducerSlots: [] as unknown[],
    refIndex: 0,
    refSlots: [] as Array<{ current: unknown }>,
    beginRender() {
      runtime.effectIndex = 0;
      runtime.pendingEffects = [];
      runtime.reducerIndex = 0;
      runtime.refIndex = 0;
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
      for (const effect of runtime.effectSlots) {
        effect.cleanup?.();
      }
      runtime.effectSlots = [];
      runtime.reducerSlots = [];
      runtime.refSlots = [];
      runtime.beginRender();
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = runtime.effectIndex++;
      const previous = runtime.effectSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (!unchanged) {
        runtime.pendingEffects.push({ deps, effect, index });
      }
    },
    useReducer<State, Action>(
      reducer: (state: State, action: Action) => State,
      initialState: State,
    ) {
      const index = runtime.reducerIndex++;
      if (!(index in runtime.reducerSlots)) {
        runtime.reducerSlots[index] = initialState;
      }
      const dispatch = (action: Action) => {
        runtime.reducerSlots[index] = reducer(runtime.reducerSlots[index] as State, action);
      };
      return [runtime.reducerSlots[index] as State, dispatch] as const;
    },
    useRef<Value>(initialValue: Value) {
      const index = runtime.refIndex++;
      runtime.refSlots[index] ??= { current: initialValue };
      return runtime.refSlots[index] as { current: Value };
    },
  };
  return runtime;
});

const nativeHarness = vi.hoisted(() => {
  const runtime = {
    focusedTargets: [] as number[],
    reset() {
      runtime.focusedTargets = [];
    },
  };
  return runtime;
});

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useEffect: hooks.useEffect,
    useReducer: hooks.useReducer,
    useRef: hooks.useRef,
  };
});

vi.mock('react-native', () => ({
  AccessibilityInfo: {
    setAccessibilityFocus: (target: number) => nativeHarness.focusedTargets.push(target),
  },
  ScrollView: 'mock-scroll-view',
  StyleSheet: {
    create: <Value,>(value: Value) => value,
  },
  View: 'mock-view',
  findNodeHandle: (node: unknown) => (node === null ? null : 73),
}));

vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 47 }),
}));

vi.mock('@pinpop/design-system/native', () => ({
  nativeLightTokens: {
    color: { borderSubtle: 'border' },
    radius: { lg: 16 },
    spacing: { lg: 24, sm: 8, xl: 32 },
  },
}));

vi.mock('../../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));

vi.mock('./share-tutorial-screen', () => ({
  ShareTutorialScreen: 'mock-share-tutorial-screen',
}));

import {
  ShareTutorialReviewHarness,
  type ShareTutorialReviewHarnessProps,
} from './share-tutorial-review-harness';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function findOne(root: unknown, predicate: (element: TestElement) => boolean): TestElement {
  const matches: TestElement[] = [];
  const visit = (node: unknown) => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) {
      return;
    }
    if (predicate(node)) {
      matches.push(node);
    }
    visit(node.props.children);
  };
  visit(root);
  expect(matches).toHaveLength(1);
  return matches[0]!;
}

const renderHarness = ShareTutorialReviewHarness as unknown as (
  props: ShareTutorialReviewHarnessProps,
) => TestElement;

function render(props: ShareTutorialReviewHarnessProps) {
  hooks.beginRender();
  return renderHarness(props);
}

describe('share tutorial review return focus', () => {
  beforeEach(() => {
    hooks.reset();
    nativeHarness.reset();
  });

  it('focuses the rendered return heading after the tutorial exits', () => {
    const props: ShareTutorialReviewHarnessProps = {
      renderResultPreview: () => null,
    };
    const presenting = render(props);
    hooks.flushEffects();

    const tutorial = findOne(
      presenting,
      (element) => element.type === 'mock-share-tutorial-screen',
    );
    (tutorial.props.onExit as () => void)();

    const returned = render(props);
    const heading = findOne(
      returned,
      (element) => element.props.testID === 'share-tutorial-review-return-heading',
    );
    hooks.refSlots[0]!.current = { nativeTag: 73 };
    (heading.props.onLayout as () => void)();
    (heading.props.onLayout as () => void)();

    expect(heading.props.accessible).toBe(true);
    expect(heading.props.accessibilityRole).toBe('header');
    expect(nativeHarness.focusedTargets).toEqual([73]);

    const scroll = findOne(returned, (element) => element.type === 'mock-scroll-view');
    expect(scroll.props.contentContainerStyle).toContainEqual({
      paddingBottom: 34,
      paddingTop: 47,
    });

    const restart = findOne(
      returned,
      (element) => element.props.testID === 'share-tutorial-review-restart',
    );
    (restart.props.onPress as () => void)();

    const presentingAgain = render(props);
    const tutorialAgain = findOne(
      presentingAgain,
      (element) => element.type === 'mock-share-tutorial-screen',
    );
    (tutorialAgain.props.onExit as () => void)();

    const returnedAgain = render(props);
    const headingAgain = findOne(
      returnedAgain,
      (element) => element.props.testID === 'share-tutorial-review-return-heading',
    );
    hooks.refSlots[0]!.current = { nativeTag: 73 };
    (headingAgain.props.onLayout as () => void)();

    expect(nativeHarness.focusedTargets).toEqual([73, 73]);
  });
});
