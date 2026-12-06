import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { hooks, elements } from '../features/map/native-sheet-test-support';
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: hooks.useState.bind(hooks),
  useRef: hooks.useRef.bind(hooks),
  useEffect: hooks.useEffect.bind(hooks),
  useMemo: hooks.useMemo.bind(hooks),
  useCallback: (fn: unknown, deps: unknown[]) => hooks.useMemo(() => fn, deps),
}));
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'button',
  StyleSheet: { create: (v: unknown) => v, absoluteFill: {} },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 24, bottom: 24, left: 0, right: 0 }),
}));
vi.mock('react-native-gesture-handler', () => ({
  GestureHandlerRootView: 'gesture-root',
  State: { END: 5, CANCELLED: 3, FAILED: 1 },
}));
const handlers = vi.hoisted(() => ({
  handleOnStart: vi.fn(),
  handleOnChange: vi.fn(),
  handleOnEnd: vi.fn(),
  handleOnFinalize: vi.fn(),
}));
vi.mock('@gorhom/bottom-sheet', () => ({
  default: 'bottom-sheet',
  BottomSheetFooter: 'library-footer',
  useGestureEventsHandlersDefault: () => handlers,
}));
vi.mock('react-native-reanimated', () => ({
  default: { View: 'animated-view' },
  ReduceMotion: { System: 'system' },
  runOnJS: (fn: unknown) => fn,
  useAnimatedStyle: (fn: () => unknown) => fn(),
  useSharedValue: (v: number) => hooks.useRef({ value: v }).current,
}));
import { AndroidNativeMapSheet } from './native-map-sheet-android';
import { NativeMapSheetFooterSlot } from '../components/layout/native-map-sheet-footer';
import { androidMapSummaryGeometry } from '../components/layout/map-sheet-geometry';
beforeEach(() => {
  hooks.reset();
  vi.clearAllMocks();
});
afterEach(() => hooks.reset());
const find = (tree: unknown, id: string) => elements(tree, (n) => n.props.testID === id)[0]!;
const sheet = (tree: unknown) => elements(tree, (n) => n.type === 'bottom-sheet')[0]!;
function setup() {
  const close = vi.fn(),
    change = vi.fn(),
    presented = vi.fn(),
    restore = vi.fn();
  let props = {
    children: <view>지도</view>,
    content: <view>요약</view>,
    active: true,
    selected: true,
    covered: false,
    expanded: false,
    presentationRevision: 1,
    focusRevision: 1 as number | null,
    collapseRevision: 0,
    onPresented: presented,
    onVisibleHeightChange: vi.fn(),
    onExpandedChange: change,
    onClose: close,
  };
  const render = () => {
    const tree = hooks.render(() => AndroidNativeMapSheet(props));
    sheet(tree).props.ref.current = { snapToIndex: restore };
    return tree;
  };
  let tree = render();
  find(tree, 'android-map-sheet-frame').props.onLayout({
    nativeEvent: { layout: { width: 390, height: 700 } },
  });
  tree = render();
  return {
    close,
    change,
    presented,
    restore,
    render,
    update: (next: Partial<typeof props>) => {
      props = { ...props, ...next };
      return render();
    },
  };
}
function pan(tree: unknown, target: number, state = 5) {
  const p = sheet(tree).props,
    h = p.gestureEventsHandlersHook();
  h.handleOnStart(0, { state: 2 });
  h.handleOnEnd(0, { state });
  p.onAnimate(p.index, target);
  p.onChange(target, target < 0 ? 700 : 700 - p.snapPoints[target]);
}
it('uses a retained local nonmodal sheet without importing or rendering an iOS window overlay', () => {
  const s = setup();
  let tree = s.render();
  expect(elements(tree, (n) => n.type === 'gesture-root')).toHaveLength(1);
  expect(sheet(tree).props).toMatchObject({
    index: 0,
    enableDynamicSizing: false,
    enableOverDrag: false,
    enablePanDownToClose: true,
  });
  expect(sheet(tree).props.snapPoints[1]).toBeLessThanOrEqual(684);
  expect(sheet(tree).props.containerHeight).toBeUndefined();
  tree = s.update({ expanded: true });
  expect(sheet(tree).key).toBeNull();
  expect(sheet(tree).props.enablePanDownToClose).toBe(false);
  const handle = sheet(tree).props.handleComponent();
  expect(handle.props.style.minHeight).toBeGreaterThanOrEqual(44);
  expect(handle.props.accessibilityState.expanded).toBe(true);
  handle.props.onPress();
  expect(s.change).toHaveBeenLastCalledWith(false);
  tree = s.update({ active: false });
  expect(find(tree, 'android-map-summary-window').props.pointerEvents).toBe('none');
  expect(sheet(tree).props.index).toBe(-1);
  expect(renderedMap(tree)).toBe('지도');
});
function renderedMap(tree: unknown) {
  return find(tree, 'android-map-sheet-frame').props.children.props.children;
}
it('commits only completed library gestures, restores cancellation and never skips compact on a downward flick', () => {
  const s = setup();
  let tree = s.render();
  pan(tree, 1);
  expect(s.change).toHaveBeenLastCalledWith(true);
  tree = s.update({ expanded: true });
  pan(tree, 0);
  expect(s.change).toHaveBeenLastCalledWith(false);
  pan(tree, -1);
  expect(s.close).not.toHaveBeenCalled();
  tree = s.update({ expanded: false });
  s.change.mockClear();
  pan(tree, 1, 3);
  expect(s.change).not.toHaveBeenCalled();
  expect(s.restore).toHaveBeenCalledWith(0);
  pan(tree, -1);
  expect(s.close).toHaveBeenCalledOnce();
  pan(tree, -1);
  expect(s.close).toHaveBeenCalledOnce();
});
it('rejects geometry/programmatic/covered/stale callbacks and freezes the measured compact focus once', () => {
  const s = setup();
  let tree = s.render();
  const old = sheet(tree).props;
  old.onChange(1, 700 - old.snapPoints[1]);
  expect(s.change).not.toHaveBeenCalled();
  expect(s.presented).not.toHaveBeenCalled();
  const slot = elements(tree, (n) => n.type === NativeMapSheetFooterSlot.Provider)[0]!.props.value;
  slot('summary', <view>확장</view>, 500, 230);
  tree = s.render();
  expect(s.presented).toHaveBeenCalledExactlyOnceWith(1, 274);
  slot('summary', <view>변경</view>, 520, 250);
  tree = s.render();
  expect(s.presented).toHaveBeenCalledTimes(1);
  const beforeCover = sheet(tree).props;
  s.update({ covered: true });
  beforeCover.onChange(-1, 700);
  expect(s.close).not.toHaveBeenCalled();
  tree = s.update({ covered: false, presentationRevision: 2, focusRevision: 2 });
  old.onChange(-1, 700);
  expect(s.close).not.toHaveBeenCalled();
  expect(sheet(tree).props.snapPoints[0]).toBe(240);
});
it.each([
  [320, 568],
  [390, 844],
  [430, 932],
  [844, 320],
])('bounds measured accessible content in a %sx%s local frame', (width, height) => {
  const [compact, expanded] = androidMapSummaryGeometry({
    width,
    height,
    bottomInset: 24,
    minimumContentHeight: height * 0.7,
    contentHeight: 1300,
  });
  expect(compact).toBeGreaterThan(0);
  expect(expanded).toBeGreaterThan(compact!);
  expect(expanded).toBeLessThanOrEqual(height - 16);
});
