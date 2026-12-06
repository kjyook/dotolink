import { createElement } from 'react';
import { createNativeStyleInteropProbe } from '../../components/ui/native-style-interop.test-helper';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const hookHarness = vi.hoisted(() => {
  const runtime = {
    reducerState: undefined as unknown,
    stateCursor: 0,
    stateValues: [] as unknown[],
    beginRender() {
      runtime.stateCursor = 0;
    },
    reset() {
      runtime.reducerState = undefined;
      runtime.stateCursor = 0;
      runtime.stateValues = [];
    },
    useCallback<Value>(callback: Value) {
      return callback;
    },
    useEffect() {
      return undefined;
    },
    useReducer<State, Action>(
      reducer: (state: State, action: Action) => State,
      initialState: State,
    ) {
      runtime.reducerState ??= initialState;
      const dispatch = (action: Action) => {
        runtime.reducerState = reducer(runtime.reducerState as State, action);
      };
      return [runtime.reducerState as State, dispatch] as const;
    },
    useRef<Value>(initialValue: Value) {
      return { current: initialValue };
    },
    useState<Value>(initialValue: Value | (() => Value)) {
      const index = runtime.stateCursor;
      runtime.stateCursor += 1;
      if (index >= runtime.stateValues.length) {
        runtime.stateValues[index] =
          typeof initialValue === 'function' ? (initialValue as () => Value)() : initialValue;
      }
      const setValue = (nextValue: Value | ((current: Value) => Value)) => {
        const current = runtime.stateValues[index] as Value;
        runtime.stateValues[index] =
          typeof nextValue === 'function'
            ? (nextValue as (current: Value) => Value)(current)
            : nextValue;
      };
      return [runtime.stateValues[index] as Value, setValue] as const;
    },
  };
  return runtime;
});

const nativeHarness = vi.hoisted(() => ({
  fontScale: 1,
  reset() {
    nativeHarness.fontScale = 1;
  },
}));

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useCallback: hookHarness.useCallback,
    useEffect: hookHarness.useEffect,
    useReducer: hookHarness.useReducer,
    useRef: hookHarness.useRef,
    useState: hookHarness.useState,
  };
});

vi.mock('react-native', () => {
  class MockAnimatedValue {
    interpolate() {
      return 1;
    }

    setValue() {}

    stopAnimation() {}
  }

  return {
    AccessibilityInfo: {
      addEventListener: () => ({ remove: vi.fn() }),
      announceForAccessibility: vi.fn(),
      isReduceMotionEnabled: () => Promise.resolve(true),
      setAccessibilityFocus: vi.fn(),
    },
    Animated: {
      Value: MockAnimatedValue,
      View: 'mock-animated-view',
      loop: () => ({ start: vi.fn(), stop: vi.fn() }),
      sequence: () => ({}),
      timing: () => ({ start: vi.fn(), stop: vi.fn() }),
    },
    AppState: {
      addEventListener: () => ({ remove: vi.fn() }),
      currentState: 'active',
    },
    BackHandler: {
      addEventListener: () => ({ remove: vi.fn() }),
    },
    Easing: {
      inOut: () => undefined,
      linear: 'linear',
      quad: 'quad',
    },
    Image: 'mock-image',
    Pressable: 'mock-pressable',
    ScrollView: 'mock-scroll-view',
    StatusBar: 'mock-status-bar',
    StyleSheet: {
      create: <Value,>(value: Value) => value,
    },
    View: 'mock-view',
    findNodeHandle: () => null,
    useWindowDimensions: () => ({
      fontScale: nativeHarness.fontScale,
      height: 852,
      scale: 3,
      width: 393,
    }),
  };
});

vi.mock('../../components/ui/image-scrim', () => ({ ImageScrim: 'mock-image-scrim' }));
vi.mock('../../components/ui/pill-action', () => ({ PillAction: 'mock-button' }));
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

import { ShareTutorialScreen, type ShareTutorialScreenProps } from './share-tutorial-screen';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function resolveTree(node: unknown): unknown {
  if (Array.isArray(node)) {
    return node.map(resolveTree);
  }
  if (!isTestElement(node)) {
    return node;
  }
  if (typeof node.type === 'function') {
    return resolveTree(node.type(node.props));
  }
  return {
    ...node,
    props: {
      ...node.props,
      children: resolveTree(node.props.children),
    },
  };
}

function findAll(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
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
  return matches;
}

function findByTestId(root: unknown, testID: string): TestElement {
  const matches = findAll(root, (element) => element.props.testID === testID);
  expect(matches).toHaveLength(1);
  return matches[0]!;
}

function findPathByTestId(root: unknown, testID: string): TestElement[] {
  const visit = (node: unknown, path: TestElement[]): TestElement[] | null => {
    if (Array.isArray(node)) {
      for (const child of node) {
        const match = visit(child, path);
        if (match) return match;
      }
      return null;
    }
    if (!isTestElement(node)) return null;

    const nextPath = [...path, node];
    if (node.props.testID === testID) return nextPath;
    return visit(node.props.children, nextPath);
  };

  const path = visit(root, []);
  expect(path).not.toBeNull();
  return path!;
}

function flattenStyle(style: unknown): Record<string, unknown> {
  if (Array.isArray(style)) {
    return style.reduce<Record<string, unknown>>(
      (result, entry) => Object.assign(result, flattenStyle(entry)),
      {},
    );
  }
  return typeof style === 'object' && style !== null ? (style as Record<string, unknown>) : {};
}

function textContent(root: unknown): string {
  if (typeof root === 'string' || typeof root === 'number') {
    return String(root);
  }
  if (Array.isArray(root)) {
    return root.map(textContent).join('');
  }
  return isTestElement(root) ? textContent(root.props.children) : '';
}

const onExit = vi.fn();
const props: ShareTutorialScreenProps = {
  onExit,
  renderResultPreview: ({ onShare }) =>
    createElement('mock-button', {
      accessibilityLabel: '연습 완료하기',
      onPress: onShare,
      testID: 'mock-result-complete-action',
    }),
  socialBackground: { kind: 'bundled-video', posterSource: 102, source: 101 },
};

function renderAtScale(fontScale: number) {
  nativeHarness.fontScale = fontScale;
  hookHarness.beginRender();
  return resolveTree(ShareTutorialScreen(props));
}

function press(root: unknown, testID: string) {
  const action = findByTestId(root, testID);
  (action.props.onPress as () => void)();
}

function expectExitOnlyTopChrome(root: unknown) {
  const topBar = findByTestId(root, 'share-tutorial-top-bar');
  expect(textContent(topBar).trim()).toBe('나가기');
  const exit = findByTestId(topBar, 'share-tutorial-exit');
  expect(exit.props.accessibilityLabel).toBe('공유 방법 연습 나가기');
  const style = exit.props.style as (state: { readonly pressed: boolean }) => unknown;
  expect(flattenStyle(style({ pressed: false }))).toMatchObject({ minHeight: 44, minWidth: 44 });
}

describe('ShareTutorialScreen semantic layout', () => {
  beforeEach(() => {
    hookHarness.reset();
    nativeHarness.reset();
    onExit.mockReset();
  });

  it.each([1, 2])(
    'keeps all six stages reachable through only their core actions at font scale %s',
    (fontScale) => {
      const introduction = renderAtScale(fontScale);
      expect(findByTestId(introduction, 'share-tutorial-introduction-scroll')).toBeDefined();
      expect(textContent(introduction)).toContain('DotoLink');
      expect(textContent(introduction)).toContain('실제 게시물이나 장소는 저장되지 않아요.');
      expectExitOnlyTopChrome(introduction);

      press(introduction, 'share-tutorial-start-action');
      const social = renderAtScale(fontScale);
      expect(findByTestId(social, 'share-tutorial-social-scroll')).toBeDefined();
      expect(
        findByTestId(social, 'share-tutorial-social-share-action').props.accessibilityRole,
      ).toBe('button');
      expect(textContent(social)).toContain('연습용 콘텐츠');
      expectExitOnlyTopChrome(social);

      press(social, 'share-tutorial-social-share-action');
      const sourceSheet = renderAtScale(fontScale);
      expect(textContent(sourceSheet)).toContain('앱으로 보내볼까요?');
      expect(textContent(sourceSheet)).not.toContain('DotoLink 연습');
      expect(
        findByTestId(sourceSheet, 'share-tutorial-inactive-backdrop').props.pointerEvents,
      ).toBe('none');
      expect(
        flattenStyle(findByTestId(sourceSheet, 'share-tutorial-inactive-backdrop').props.style),
      ).toMatchObject({ top: 0 });
      expectExitOnlyTopChrome(sourceSheet);

      press(sourceSheet, 'share-tutorial-source-share-action');
      const chooser = renderAtScale(fontScale);
      expect(textContent(chooser)).toContain('DotoLink');
      expect(textContent(chooser)).toContain('연습용 콘텐츠');
      expect(
        flattenStyle(findByTestId(chooser, 'share-tutorial-inactive-backdrop').props.style),
      ).toMatchObject({ top: 0 });
      expectExitOnlyTopChrome(chooser);

      press(chooser, 'share-tutorial-pinpop-target');
      const result = renderAtScale(fontScale);
      expect(findByTestId(result, 'mock-result-complete-action')).toBeDefined();
      expect(findByTestId(result, 'share-tutorial-result-stage-base').props).toMatchObject({
        accessibilityElementsHidden: false,
        importantForAccessibility: 'auto',
        pointerEvents: 'auto',
      });
      expect(findByTestId(result, 'share-tutorial-exit-action').props.accessibilityLabel).toBe(
        '공유 방법 연습 나가기',
      );

      press(result, 'mock-result-complete-action');
      const completion = renderAtScale(fontScale);
      expect(findByTestId(completion, 'share-tutorial-complete').props.accessibilityRole).toBe(
        'header',
      );
      expect(
        findByTestId(completion, 'share-tutorial-completion-confetti').props.pointerEvents,
      ).toBe('none');
      expect(findByTestId(completion, 'share-tutorial-result-stage-base').props).toMatchObject({
        accessibilityElementsHidden: true,
        importantForAccessibility: 'no-hide-descendants',
        pointerEvents: 'none',
      });
      expect(findByTestId(completion, 'share-tutorial-repeat-action')).toBeDefined();

      press(completion, 'share-tutorial-repeat-action');
      const repeated = renderAtScale(fontScale);
      expect(findByTestId(repeated, 'share-tutorial-social-share-action')).toBeDefined();
    },
  );

  it('keeps tutorial touch geometry and paint through the installed iOS style resolver', () => {
    const resolve = createNativeStyleInteropProbe();
    let screen = renderAtScale(1);
    for (const id of [
      'share-tutorial-start-action',
      'share-tutorial-social-share-action',
      'share-tutorial-source-share-action',
      'share-tutorial-pinpop-target',
    ]) {
      const targets = findAll(screen, (element) => element.type === 'mock-pressable');
      for (const target of targets) {
        const callback = target.props.style as (state: { pressed: boolean }) => unknown;
        if (typeof callback !== 'function') continue;
        const native = resolve(target.props);
        expect(native.style).toMatchObject(flattenStyle(callback({ pressed: false })));
        expect(resolve(target.props, true).style.opacity).toBe(0.7);
      }
      press(screen, id);
      screen = renderAtScale(1);
    }
  });

  it('keeps Stage 3 and Stage 4 decoys inert while their one target stays actionable', () => {
    const introduction = renderAtScale(1);
    press(introduction, 'share-tutorial-start-action');
    const social = renderAtScale(1);
    press(social, 'share-tutorial-social-share-action');
    const sourceSheet = renderAtScale(1);

    const sourcePressables = findAll(sourceSheet, (element) => element.type === 'mock-pressable');
    expect(sourcePressables.map((element) => element.props.testID).filter(Boolean)).toEqual([
      'share-tutorial-exit',
      'share-tutorial-source-share-action',
    ]);

    press(sourceSheet, 'share-tutorial-source-share-action');
    const chooser = renderAtScale(1);
    const chooserPressables = findAll(chooser, (element) => element.type === 'mock-pressable');
    expect(chooserPressables.map((element) => element.props.testID).filter(Boolean)).toEqual([
      'share-tutorial-exit',
      'share-tutorial-pinpop-target',
    ]);
  });

  it('keeps responsive copy untruncated and exit available at 200% text scale', () => {
    const introduction = renderAtScale(2);
    const textNodes = findAll(
      introduction,
      (element) =>
        element.type === 'mock-text' &&
        ['마음에 든 장소, 공유 한 번으로.', '인스타그램에서 발견한 장소를'].some((copy) =>
          textContent(element).replace(/\s+/g, ' ').includes(copy),
        ),
    );

    expect(textNodes).toHaveLength(2);
    for (const node of textNodes) {
      expect(node.props.numberOfLines).toBeUndefined();
      expect(node.props).toMatchObject({
        lineBreakStrategyIOS: 'hangul-word',
        textBreakStrategy: 'balanced',
      });
    }
    expectExitOnlyTopChrome(introduction);
  });

  it('routes explicit exit to the caller without advancing the reducer', () => {
    const introduction = renderAtScale(1);
    press(introduction, 'share-tutorial-exit');

    expect(onExit).toHaveBeenCalledOnce();
    expect(findByTestId(renderAtScale(1), 'share-tutorial-start-action')).toBeDefined();
  });
});
