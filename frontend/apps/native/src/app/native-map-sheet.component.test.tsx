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
  Platform: { OS: 'ios' },
  StyleSheet: {
    create: (v: unknown) => v,
    absoluteFill: { position: 'absolute', left: 0, right: 0, top: 0, bottom: 0 },
  },
  useWindowDimensions: () => ({ width: 390, height: 844 }),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../components/layout/app-overlay-layer', () => ({
  AppOverlayPortal: 'app-overlay-portal',
}));
vi.mock('react-native-gesture-handler', () => ({ GestureHandlerRootView: 'gesture-root' }));
const defaultGestures = vi.hoisted(() => ({
  handleOnStart: vi.fn(),
  handleOnChange: vi.fn(),
  handleOnEnd: vi.fn(),
  handleOnFinalize: vi.fn(),
}));
vi.mock('@gorhom/bottom-sheet', () => ({
  default: 'bottom-sheet',
  BottomSheetFooter: 'library-footer',
  useGestureEventsHandlersDefault: () => defaultGestures,
}));
vi.mock('react-native-reanimated', () => {
  const fade = { duration: () => fade, reduceMotion: () => fade };
  return {
    default: { View: 'animated-view' },
    FadeIn: fade,
    ReduceMotion: { System: 'system' },
    runOnJS: (fn: (...args: any[]) => unknown) => fn,
    useSharedValue: (v: number) => hooks.useRef({ value: v }).current,
    useAnimatedStyle: (fn: () => unknown) => fn(),
  };
});
import { IOSNativeMapSheet } from './native-map-sheet-ios';
const summaryHeight = 350 / 1.5 + 308 + 34;
const focusHeight = summaryHeight - 100;
const sheet = (tree: unknown) => elements(tree, (n) => n.type === 'bottom-sheet')[0]!;
const node = (tree: unknown, id: string) => elements(tree, (n) => n.props.testID === id)[0]!;
function pan(tree: unknown, target: number) {
  const p = sheet(tree).props;
  const handlers = p.gestureEventsHandlersHook();
  handlers.handleOnStart(0, {});
  handlers.handleOnEnd(0, {});
  p.onAnimate(p.index, target);
  handlers.handleOnFinalize(0, {});
}
beforeEach(() => hooks.reset());
afterEach(() => hooks.reset());
function setup() {
  const close = vi.fn(),
    expanded = vi.fn(),
    presented = vi.fn();
  let props = {
    children: <view>지도</view>,
    content: <view>목록</view>,
    footer: <view>푸터</view>,
    active: true,
    secondaryPageCovered: false,
    covered: false,
    selected: false,
    searching: false,
    expanded: false,
    presentationRevision: 0,
    focusRevision: null as number | null,
    collapseRevision: 0,
    onPresented: presented,
    onVisibleHeightChange: vi.fn(),
    onExpandedChange: expanded,
    onClose: close,
  };
  const snap = vi.fn();
  const render = () => {
    const tree = hooks.render(() => IOSNativeMapSheet(props));
    sheet(tree).props.ref.current = { snapToIndex: snap };
    return tree;
  };
  return {
    render,
    close,
    expanded,
    presented,
    height: props.onVisibleHeightChange,
    update: (patch: Partial<typeof props>) => {
      props = { ...props, ...patch };
      return render();
    },
    layout: () => {
      let tree = render();
      node(tree, 'native-map-sheet-map-frame').props.onLayout({
        nativeEvent: { layout: { height: 744 } },
      });
      node(tree, 'native-map-sheet-footer').props.onLayout({
        nativeEvent: { layout: { height: 100 } },
      });
      return render();
    },
  };
}
it('keeps one nonmodal library sheet in the app portal below UIKit presentations', () => {
  const s = setup();
  let tree = s.layout();
  const first = sheet(tree);
  expect(first.key).toBeNull();
  expect(first.props).toMatchObject({
    index: 0,
    animateOnMount: false,
    enableDynamicSizing: false,
    enableOverDrag: false,
    enablePanDownToClose: false,
    keyboardBehavior: 'extend',
    topInset: 0,
    keyboardBlurBehavior: 'restore',
    enableBlurKeyboardOnGesture: true,
  });
  expect(first.props.snapPoints).toEqual([186, 758.32]);
  expect(first.props.containerHeight).toBeUndefined();
  // Geometry caps the safe top while library callbacks and animatedPosition
  // share the full-window origin (no hosting-container top offset).
  expect(first.props.topInset).toBe(0);
  expect(first.props.snapPoints[1]).toBeLessThanOrEqual(844 - 59 - 16);
  expect(elements(tree, (n) => n.type === 'app-overlay-portal')).toHaveLength(1);
  expect(elements(tree, (n) => n.type === 'window-overlay')).toHaveLength(0);
  pan(tree, 1);
  first.props.onChange(1, 844 - first.props.snapPoints[1]);
  expect(s.expanded).toHaveBeenLastCalledWith(true);
  tree = s.update({ selected: true, expanded: true, presentationRevision: 1, focusRevision: 1 });
  expect(sheet(tree).type).toBe(first.type);
  expect(sheet(tree).key).toBe(first.key);
  expect(sheet(tree).props.snapPoints).toEqual([168.8, summaryHeight]);
  expect(sheet(tree).props.enablePanDownToClose).toBe(true);
  expect(node(tree, 'native-map-sheet-footer').props).toMatchObject({
    pointerEvents: 'none',
    accessibilityElementsHidden: true,
  });
  expect(node(tree, 'native-map-sheet-footer').props.style).toContainEqual({
    zIndex: 0,
    opacity: 1,
  });
  expect(s.presented).toHaveBeenLastCalledWith(1, focusHeight);
  // Replaced list completions cannot fold or close the current summary.
  s.expanded.mockClear();
  first.props.onChange(0, 659.6);
  first.props.onChange(-1, 844);
  expect(s.expanded).not.toHaveBeenCalled();
  expect(s.close).not.toHaveBeenCalled();
});
it('freezes the focus target before animation and never reads animated frames into camera geometry', () => {
  const s = setup();
  s.layout();
  let tree = s.update({
    selected: true,
    expanded: true,
    presentationRevision: 1,
    focusRevision: 1,
  });
  expect(s.presented).toHaveBeenCalledExactlyOnceWith(1, focusHeight);
  const animated = sheet(tree).props.animatedPosition;
  for (const top of [600, 520, 470, 422]) {
    animated.value = top;
    tree = s.render();
  }
  expect(s.presented).toHaveBeenCalledOnce();
  expect(s.height).toHaveBeenLastCalledWith(focusHeight);
  pan(tree, 0);
  sheet(tree).props.onChange(0, 675.2);
  expect(s.expanded).toHaveBeenLastCalledWith(false);
  tree = s.update({ expanded: false });
  expect(s.presented).toHaveBeenCalledOnce();
  tree = s.update({ focusRevision: 2, presentationRevision: 2, expanded: true });
  expect(s.presented).toHaveBeenLastCalledWith(2, focusHeight);
  const old = sheet(tree);
  s.update({ active: false });
  old.props.onChange(-1, 844);
  expect(s.close).not.toHaveBeenCalled();
  expect(sheet(s.render()).props.index).toBe(1);
  const hiddenWindow = node(s.render(), 'native-map-sheet-window');
  expect(hiddenWindow.props.pointerEvents).toBe('none');
  expect(hiddenWindow.props.accessibilityElementsHidden).toBe(true);
  expect(Object.assign({}, ...hiddenWindow.props.style)).toMatchObject({ opacity: 0 });
});
it('ignores a previous-mode position, accepts current close, and survives Strict effect replay', () => {
  const s = setup();
  s.layout();
  let tree = s.update({
    selected: true,
    expanded: true,
    focusRevision: 1,
    presentationRevision: 1,
  });
  sheet(tree).props.onChange(0, 659.6);
  expect(s.expanded).not.toHaveBeenCalled();
  hooks.replayEffects();
  tree = s.render();
  pan(tree, -1);
  sheet(tree).props.onChange(-1, 844);
  sheet(tree).props.onChange(-1, 844);
  expect(s.close).toHaveBeenCalledOnce();
});

it('retains the summary tree and detent while a foreground modal owns input and accessibility', () => {
  const s = setup();
  s.layout();
  s.update({ selected: true, expanded: true });
  const tree = s.update({ covered: true });
  expect(node(tree, 'native-map-sheet-window').props).toMatchObject({
    pointerEvents: 'none',
    accessibilityElementsHidden: true,
  });
  expect(sheet(tree).props).toMatchObject({
    index: 1,
    enableContentPanningGesture: false,
    enableHandlePanningGesture: false,
  });
  expect(elements(tree, (n) => n.type === 'view' && n.props.children === '목록')).toHaveLength(1);
  sheet(tree).props.onChange(-1, 844);
  expect(s.close).not.toHaveBeenCalled();
});

it('anchors search below the visible map, keeps footer mounted behind dismissal, and reserves only the root page', () => {
  const s = setup();
  let tree = s.layout();
  const footerType = node(tree, 'native-map-sheet-footer').type;
  const reserve = node(tree, 'map-footer-layout-reservation');
  expect(reserve.props).toMatchObject({ pointerEvents: 'none', accessibilityElementsHidden: true });
  tree = s.update({ expanded: true, searching: true });
  expect(sheet(tree).props.snapPoints).toEqual([186, 641.44]);
  expect(sheet(tree).props.keyboardBehavior).toBe('extend');
  // Unlike interactive mode, this highest detent is not offset by keyboard height.
  expect(844 - sheet(tree).props.snapPoints[1]).toBeCloseTo(844 * 0.24);
  expect(node(tree, 'native-map-sheet-footer').props.style).toContainEqual({
    zIndex: 2,
    opacity: 0,
  });
  tree = s.update({ selected: true, searching: false, presentationRevision: 1 });
  expect(node(tree, 'native-map-sheet-footer').type).toBe(footerType);
  expect(node(tree, 'native-map-sheet-footer').props.style).toContainEqual({
    zIndex: 0,
    opacity: 1,
  });
  tree = s.update({ selected: false, expanded: false, presentationRevision: 2 });
  expect(node(tree, 'native-map-sheet-footer').type).toBe(footerType);
  expect(node(tree, 'native-map-sheet-footer').props.pointerEvents).toBe('auto');
});

it('keeps navigation available while the map has no loaded list content', () => {
  const s = setup();
  const tree = s.update({ content: null as any });
  expect(sheet(tree).props.index).toBe(-1);
  expect(node(tree, 'native-map-sheet-window').props.pointerEvents).toBe('box-none');
  expect(node(tree, 'native-map-sheet-footer').props.pointerEvents).toBe('auto');
});

it('paints the retained list and footer before secondary Back completes, with input still blocked', () => {
  const s = setup();
  const before = sheet(s.layout());
  const hidden = s.update({ active: false, secondaryPageCovered: true });
  expect(sheet(hidden).props.index).toBe(before.props.index);
  expect(node(hidden, 'native-map-sheet-window').props.pointerEvents).toBe('none');
  expect(node(hidden, 'native-map-sheet-window').props.style).toContainEqual({ opacity: 1 });
  expect(node(hidden, 'native-map-sheet-window').props.accessibilityElementsHidden).toBe(true);
  expect(sheet(hidden).props.enableContentPanningGesture).toBe(false);
  expect(elements(hidden, (n) => n.type === 'view' && n.props.children === '목록')).toHaveLength(1);
  sheet(hidden).props.onChange(-1, 844);
  expect(s.close).not.toHaveBeenCalled();
  // A cancelled edge swipe remains in this state: paint is retained, input is not.
  expect(node(s.render(), 'native-map-sheet-window').props.pointerEvents).toBe('none');
  const restored = s.update({ active: true, secondaryPageCovered: false });
  expect(sheet(restored).key).toBe(before.key);
  expect(sheet(restored).props.index).toBe(before.props.index);
  expect(node(restored, 'native-map-sheet-window').props.style).toContainEqual({ opacity: 1 });
  expect(node(restored, 'native-map-sheet-footer').props.pointerEvents).toBe('auto');
});

it('rejects intermediate programmatic collapse/close while still accepting the next physical drag without an index-1 acknowledgement', () => {
  const s = setup();
  s.layout();
  let tree = s.update({ selected: true, expanded: true, presentationRevision: 1 });
  const restore = vi.fn();
  sheet(tree).props.ref.current = { snapToIndex: restore };
  sheet(tree).props.onChange(0, 844 - sheet(tree).props.snapPoints[0]);
  sheet(tree).props.onChange(-1, 844);
  expect(s.expanded).not.toHaveBeenCalled();
  expect(s.close).not.toHaveBeenCalled();
  expect(restore).toHaveBeenLastCalledWith(1);
  // A snap-height replacement can omit onChange(1); that must never lock dragging.
  pan(tree, 0);
  sheet(tree).props.onChange(0, 844 - sheet(tree).props.snapPoints[0]);
  expect(s.expanded).toHaveBeenLastCalledWith(false);
  tree = s.update({ expanded: false });
  pan(tree, 1);
  sheet(tree).props.onChange(1, 844 - sheet(tree).props.snapPoints[1]);
  expect(s.expanded).toHaveBeenLastCalledWith(true);
});

it('routes one owner-bound action slot through the library footer and ignores an old owner cleanup', async () => {
  const { NativeMapSheetFooterSlot, NativeMapSheetFooterContent } =
    await import('../components/layout/native-map-sheet-footer');
  const s = setup();
  let tree = s.update({ selected: true, expanded: true });
  const register = elements(tree, (n) => n.type === NativeMapSheetFooterSlot.Provider)[0]!.props
    .value;
  const first = <view>첫 장소 액션</view>,
    second = <view>새 장소 액션</view>;
  register('first', first);
  tree = s.render();
  expect(
    elements(tree, (n) => n.type === NativeMapSheetFooterContent.Provider)[0]!.props.value,
  ).toBe(first);
  expect(sheet(tree).props.footerComponent).toBeTypeOf('function');
  register('second', second);
  register('first', null);
  tree = s.render();
  expect(
    elements(tree, (n) => n.type === NativeMapSheetFooterContent.Provider)[0]!.props.value,
  ).toBe(second);
  tree = s.update({ selected: false });
  expect(
    elements(tree, (n) => n.type === NativeMapSheetFooterContent.Provider)[0]!.props.value,
  ).toBeNull();
  expect(sheet(tree).props.footerComponent).toBeUndefined();
  expect(node(tree, 'native-map-sheet-footer').props.style).toContainEqual({
    zIndex: 2,
    opacity: 1,
  });
});

it('does not turn a tap or a pan returning to the same snap into later programmatic collapse authority', () => {
  const s = setup();
  s.layout();
  const tree = s.update({ selected: true, expanded: true, presentationRevision: 1 });
  expect(node(tree, 'native-map-sheet-window').props.onTouchStart).toBeUndefined();
  const handlers = sheet(tree).props.gestureEventsHandlersHook();
  expect(handlers.handleOnChange).toBe(defaultGestures.handleOnChange);
  expect(handlers.handleOnEnd).toBe(defaultGestures.handleOnEnd);
  handlers.handleOnStart(0, {});
  handlers.handleOnEnd(0, {});
  // Same-index snaps do not emit the library's onAnimate/onChange acknowledgements.
  handlers.handleOnFinalize(0, {});
  sheet(tree).props.onChange(0, 844 - sheet(tree).props.snapPoints[0]);
  expect(s.expanded).not.toHaveBeenCalled();
  pan(tree, 0);
  // A later keyboard/layout animation invalidates the old pan target.
  sheet(tree).props.onAnimate(1, 0);
  sheet(tree).props.onChange(0, 844 - sheet(tree).props.snapPoints[0]);
  expect(s.expanded).not.toHaveBeenCalled();
});
it('rejects old list callbacks and old pan starts after the same-revision search mode replacement', () => {
  const s = setup();
  const old = sheet(s.layout()).props;
  s.update({ searching: true, expanded: true });
  old.gestureEventsHandlersHook().handleOnStart(0, {});
  old.onAnimate(0, 0);
  old.onChange(0, 844 - old.snapPoints[0]);
  expect(s.expanded).not.toHaveBeenCalled();
  expect(s.close).not.toHaveBeenCalled();
});

it('trims only unused summary room from the current selection measurement and keeps the existing upper cap', async () => {
  const { NativeMapSheetFooterSlot } = await import('../components/layout/native-map-sheet-footer');
  const s = setup();
  s.layout();
  let tree = s.update({ selected: true, expanded: true, presentationRevision: 1 });
  const slot = () =>
    elements(tree, (n) => n.type === NativeMapSheetFooterSlot.Provider)[0]!.props.value;
  slot()('place-a', <view>액션</view>, 480);
  tree = s.render();
  expect(sheet(tree).props.snapPoints[1]).toBe(504); // measured body includes CTA + 16dp; add library handle only.
  tree = s.update({ presentationRevision: 2 });
  expect(sheet(tree).props.snapPoints[1]).toBe(summaryHeight); // previous place cannot size a new selection.
  slot()('place-b', <view>액션</view>, 1000);
  tree = s.render();
  expect(sheet(tree).props.snapPoints[1]).toBe(summaryHeight);
});
