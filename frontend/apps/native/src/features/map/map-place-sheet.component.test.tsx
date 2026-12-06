import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { frames, hooks, elements, renderedText } from './native-sheet-test-support';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('./native-sheet-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useMemo: hooks.useMemo.bind(hooks),
    useCallback: (value: unknown, deps: unknown[]) => hooks.useMemo(() => value, deps),
    useEffect: hooks.useEffect.bind(hooks),
    useLayoutEffect: hooks.useEffect.bind(hooks),
  };
});
const native = vi.hoisted(() => ({
  fontScale: 1,
  focus: vi.fn(),
  reduceMotion: false,
  animations: [] as Array<{
    children: Array<{ finish: () => void }>;
    callback?: (result: { finished: boolean }) => void;
  }>,
}));
vi.mock('react-native', () => {
  class Value {
    value: number;
    listeners = new Map<string, (state: { value: number }) => void>();
    nextListener = 0;
    constructor(value: number) {
      this.value = value;
    }
    setValue(value: number) {
      this.value = value;
      this.listeners.forEach((listener) => listener({ value }));
    }
    addListener(listener: (state: { value: number }) => void) {
      const id = String(++this.nextListener);
      this.listeners.set(id, listener);
      return id;
    }
    removeListener(id: string) {
      this.listeners.delete(id);
    }
    interpolate(config: unknown) {
      return { animatedValue: this, config };
    }
  }
  const timing = (value: Value, config: { toValue: number }) => ({
    finish: () => value.setValue(config.toValue),
    start: () => undefined,
    stop: () => undefined,
  });
  return {
    View: 'view',
    Image: 'image',
    Pressable: 'button',
    ScrollView: 'scroll',
    StyleSheet: { create: (value: unknown) => value, absoluteFill: { position: 'absolute' } },
    AccessibilityInfo: {
      setAccessibilityFocus: native.focus,
      isReduceMotionEnabled: () => ({
        then: (resolve: (value: boolean) => void) => resolve(native.reduceMotion),
      }),
      addEventListener: () => ({ remove: () => undefined }),
    },
    Animated: {
      View: 'animated-view',
      Value,
      timing,
      parallel: (children: Array<{ finish: () => void }>) => {
        const animation = {
          children,
          callback: undefined as ((result: { finished: boolean }) => void) | undefined,
          start(callback?: (result: { finished: boolean }) => void) {
            animation.callback = callback;
            native.animations.push(animation);
          },
          stop() {
            const index = native.animations.indexOf(animation);
            if (index >= 0) native.animations.splice(index, 1);
            animation.callback?.({ finished: false });
          },
        };
        return animation;
      },
    },
    Easing: { cubic: (value: number) => value, out: (easing: unknown) => easing },
    findNodeHandle: () => 42,
    useWindowDimensions: () => ({ width: 390, height: 844, fontScale: native.fontScale }),
    PanResponder: { create: (handlers: unknown) => ({ panHandlers: handlers }) },
  };
});
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
vi.mock('./place-sheet-icon', () => ({ PlaceSheetIcon: 'icon' }));
import { MapPlaceSheet, type RenderMapPlaceDetailProps } from './map-place-sheet';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { countOf, hangulValues, shownStrings, untranslated } from '../saved-place-card-detail/english-mode.test-support';
import { englishCopy } from './copy.en';

const preview = {
  displayName: '느린 오후에 들르는 긴 장소 이름',
  displayCategoryLabel: '음식점 · 양식',
  libraryCategory: 'FOOD',
  displayKeywords: ['햇살', '파스타'],
} as const;
const event = { nativeEvent: {} };
const gesture = (dy: number, dx = 0) => ({ dy, dx });
function setup(
  keywords: Parameters<
    typeof MapPlaceSheet
  >[0]['preview']['displayKeywords'] = preview.displayKeywords,
  onWalkingRouteRequest?: () => void,
  options: Readonly<{
    onDetailWalkingRouteRequest?: (cardId: string) => void;
    onVisibleHeightChange?: (height: number) => void;
    accessibilityViewIsModal?: boolean;
    walkingRouteControlRef?: { current: any };
    focusReturnRef?: { current: any };
  }> = {},
) {
  const close = vi.fn();
  const expanded = vi.fn();
  let detail: RenderMapPlaceDetailProps | undefined;
  const renderDetail = vi.fn((props: RenderMapPlaceDetailProps) => {
    detail = props;
    return null;
  });
  const render = () =>
    hooks.render(() =>
      MapPlaceSheet({
        cardId: 'card',
        preview: { ...preview, displayKeywords: keywords },
        onClose: close,
        onExpandedChange: expanded,
        onWalkingRouteRequest,
        onDetailWalkingRouteRequest: options.onDetailWalkingRouteRequest,
        accessibilityViewIsModal: options.accessibilityViewIsModal,
        onVisibleHeightChange: options.onVisibleHeightChange,
        walkingRouteControlRef: options.walkingRouteControlRef,
        focusReturnRef: options.focusReturnRef,
        renderDetail,
      }),
    );
  return {
    render,
    renderDetail,
    close,
    expanded,
    get detail() {
      return detail!;
    },
  };
}
const handleButton = (tree: unknown) =>
  elements(tree, (node) => node.type === 'button' && node.props.accessibilityState)[0]!;
const handle = (tree: unknown) =>
  elements(tree, (node) => node.type === 'view' && node.props.onMoveShouldSetPanResponder)[0]!;
const body = (tree: unknown) =>
  elements(tree, (node) => node.type === 'view' && node.props.onMoveShouldSetPanResponder)[1]!;
const sheet = (tree: unknown) =>
  elements(tree, (node) => typeof node.props.testID === 'string')[0]!;
const sheetHeight = (tree: unknown) => sheet(tree).props.style[1].height.value as number;
const finishAnimation = () => {
  const animation = native.animations.shift();
  if (!animation) throw new Error('Expected a pending sheet animation');
  animation.children.forEach((child) => child.finish());
  animation.callback?.({ finished: true });
};
beforeEach(() => {
  hooks.reset();
  frames.pending.clear();
  vi.stubGlobal('requestAnimationFrame', frames.request.bind(frames));
  vi.stubGlobal('cancelAnimationFrame', frames.cancel.bind(frames));
  native.fontScale = 1;
  native.reduceMotion = false;
  native.animations.length = 0;
  vi.clearAllMocks();
});
afterEach(() => hooks.reset());
describe('Native map place sheet input ownership', () => {
  it('large text/reduced motion detail directions collapse once and reject hidden/unmounted callbacks', () => {
    native.fontScale = 2;
    native.reduceMotion = true;
    const start = vi.fn();
    const subject = setup(undefined, undefined, { onDetailWalkingRouteRequest: start });
    let tree = subject.render();
    handleButton(tree).props.onPress();
    tree = subject.render();
    const click = subject.detail.onStartDirections!;
    click('wrong-card');
    expect(start).not.toHaveBeenCalled();
    click('card');
    click('card');
    subject.render();
    expect(subject.expanded).toHaveBeenLastCalledWith(false);
    expect(start).toHaveBeenCalledExactlyOnceWith('card');
    click('card');
    hooks.reset();
    click('card');
    expect(start).toHaveBeenCalledOnce();
  });
  it('keeps the ordinary sheet modal by default', () => {
    expect(sheet(setup().render()).props.accessibilityViewIsModal).toBe(true);
  });
  it('can expose a visible sibling route panel to accessibility', () => {
    expect(
      sheet(setup(preview.displayKeywords, vi.fn(), { accessibilityViewIsModal: false }).render())
        .props.accessibilityViewIsModal,
    ).toBe(false);
  });
  it('offers one explicit accessible walking-route CTA from the saved-place summary', () => {
    const requestRoute = vi.fn();
    const subject = setup(preview.displayKeywords, requestRoute);
    const tree = subject.render();
    const route = elements(
      tree,
      (node) => node.type === 'button' && node.props.accessibilityLabel === '도보 길찾기',
    )[0]!;
    expect(route.props.accessibilityHint).toContain('현재 위치');
    expect(route.props.style.minHeight).toBe(48);
    route.props.onPress();
    expect(requestRoute).toHaveBeenCalledOnce();
  });
  it('reports the rendered sheet height and exposes stable route focus targets', () => {
    const visibleHeight = vi.fn();
    const routeControl = { current: null };
    const focusReturn = { current: null };
    const subject = setup(preview.displayKeywords, vi.fn(), {
      onVisibleHeightChange: visibleHeight,
      walkingRouteControlRef: routeControl,
      focusReturnRef: focusReturn,
    });
    const tree = subject.render();
    sheet(tree).props.onLayout({ nativeEvent: { layout: { height: 574 } } });

    expect(visibleHeight).toHaveBeenCalledWith(574);
    expect(routeControl.current).toMatchObject({ testNode: '도보 길찾기' });
    expect(focusReturn.current).toMatchObject({ testNode: '상세 펼치기' });
  });
  it('shows a safe visible empty state when no keywords were saved', () => {
    const subject = setup([]);
    const tree = subject.render();
    expect(renderedText(tree)).toContain('키워드 없음');
    expect(elements(tree, (node) => node.type === 'scroll')[0]!.props.scrollEnabled).toBe(false);
    expect(subject.renderDetail).not.toHaveBeenCalled();
  });
  it('cancels pending summary focus when expanding or unmounting', () => {
    const subject = setup();
    let tree = subject.render();
    frames.tick();
    handleButton(tree).props.onPress();
    tree = subject.render();
    frames.flush();
    expect(native.focus).not.toHaveBeenCalled();
    subject.detail.onCollapse();
    subject.render();
    hooks.reset();
    frames.flush();
    expect(native.focus).not.toHaveBeenCalled();
  });
  it('does not create detail at summary; keeps the detail slot mounted and hidden across collapse/re-expand', () => {
    const subject = setup();
    let tree = subject.render();
    expect(subject.renderDetail).not.toHaveBeenCalled();
    expect(sheet(tree).props.testID).toBe('map-place-sheet-summary');
    handleButton(tree).props.onPress();
    tree = subject.render();
    expect(subject.detail.visible).toBe(true);
    const detailCard = subject.detail.cardId;
    subject.detail.onCollapse();
    tree = subject.render();
    expect(subject.detail.visible).toBe(false);
    expect(
      elements(tree, (node) => node.props.importantForAccessibility === 'no-hide-descendants'),
    ).toHaveLength(1);
    handleButton(tree).props.onPress();
    tree = subject.render();
    expect(subject.detail.visible).toBe(true);
    expect(subject.detail.cardId).toBe(detailCard);
    expect(subject.close).not.toHaveBeenCalled();
    subject.detail.onCollapse();
    subject.render();
    expect(native.focus).not.toHaveBeenCalled();
    frames.flush();
    expect(native.focus).toHaveBeenCalledWith(42);
  });
  it('captures handle movement without clicking and commits only dominant vertical drags at 36 pixels', () => {
    const subject = setup();
    let tree = subject.render();
    // Pressable owns and replaces responder callbacks; its parent must own dragging.
    expect(handleButton(tree).props.onMoveShouldSetPanResponder).toBeUndefined();
    const input = handle(tree).props;
    expect(input.onMoveShouldSetPanResponder(event, gesture(-20, 30))).toBe(true);
    input.onPanResponderRelease(event, gesture(-20, 80));
    expect(subject.renderDetail).not.toHaveBeenCalled();
    expect(input.onMoveShouldSetPanResponder(event, gesture(-10))).toBe(false);
    expect(input.onMoveShouldSetPanResponder(event, gesture(-40))).toBe(true);
    expect(input.onPanResponderTerminationRequest()).toBe(false);
    input.onPanResponderGrant();
    input.onPanResponderMove(event, gesture(-120));
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(424);
    expect(sheet(tree).props.testID).toBe('map-place-sheet-summary');
    expect(subject.renderDetail).not.toHaveBeenCalled();
    input.onPanResponderTerminate();
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(424);
    finishAnimation();
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(304);
    expect(sheet(tree).props.testID).toBe('map-place-sheet-summary');
    input.onPanResponderRelease(event, gesture(-35));
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(304);
    expect(subject.renderDetail).not.toHaveBeenCalled();
    input.onPanResponderGrant();
    input.onPanResponderMove(event, gesture(-120));
    input.onPanResponderRelease(event, gesture(-36));
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(424);
    expect(sheet(tree).props.testID).toBe('map-place-sheet-detail');
    expect(subject.detail.visible).toBe(true);
    expect(native.animations).toHaveLength(1);
    finishAnimation();
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(844);
    const expandedInput = handle(tree).props;
    expandedInput.onPanResponderGrant();
    expandedInput.onPanResponderMove(event, gesture(180));
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(664);
    expect(sheet(tree).props.testID).toBe('map-place-sheet-detail');
    expandedInput.onPanResponderRelease(event, gesture(35));
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(664);
    finishAnimation();
    tree = subject.render();
    expect(sheetHeight(tree)).toBe(844);
    expect(sheet(tree).props.testID).toBe('map-place-sheet-detail');
    handle(tree).props.onPanResponderRelease(event, gesture(40));
    tree = subject.render();
    expect(sheet(tree).props.testID).toBe('map-place-sheet-summary');
    expect(subject.close).not.toHaveBeenCalled();
  });
  it('gives overflowing summary text its scroll first at 200% while keeping handle and expand controls reachable', () => {
    native.fontScale = 2;
    const subject = setup();
    let tree = subject.render();
    const scroll = elements(tree, (node) => node.type === 'scroll')[0]!;
    scroll.props.onLayout({ nativeEvent: { layout: { height: 200 } } });
    scroll.props.onContentSizeChange(300, 620);
    tree = subject.render();
    expect(elements(tree, (node) => node.type === 'scroll')[0]!.props.scrollEnabled).toBe(true);
    expect(body(tree).props.onMoveShouldSetPanResponder(event, gesture(-80))).toBe(false);
    expect(handle(tree).props.onMoveShouldSetPanResponder(event, gesture(-80))).toBe(true);
    expect(sheetHeight(tree)).toBe(574);
    const expand = elements(
      tree,
      (node) => node.type === 'button' && !node.props.accessibilityLabel,
    )[0]!;
    expect(expand.props.style.minHeight).toBe(48);
    expand.props.onPress();
    tree = subject.render();
    expect(subject.detail.visible).toBe(true);
  });
  it('scrolls expanded content first and blocks parent dragging while nested overlays are open', () => {
    const subject = setup();
    let tree = subject.render();
    handleButton(tree).props.onPress();
    tree = subject.render();
    subject.detail.onScrollOffset(80);
    expect(body(tree).props.onMoveShouldSetPanResponder(event, gesture(80))).toBe(false);
    subject.detail.onScrollOffset(0);
    expect(body(tree).props.onMoveShouldSetPanResponder(event, gesture(-80))).toBe(false);
    expect(body(tree).props.onMoveShouldSetPanResponder(event, gesture(80))).toBe(true);
    subject.detail.onOverlayChange(true);
    expect(handle(tree).props.onMoveShouldSetPanResponder(event, gesture(80))).toBe(false);
    subject.detail.onOverlayChange(false);
    body(tree).props.onPanResponderRelease(event, gesture(80));
    tree = subject.render();
    expect(subject.detail.visible).toBe(false);
    expect(subject.close).not.toHaveBeenCalled();
  });
});

describe('map place summary in English mode', () => {
  afterEach(() => restoreKoreanMode());
  const shown = (tree: unknown) => shownStrings(tree, { textHosts: ['text'] });

  it('shows the summary in English and keeps the place name, category and keywords as written', () => {
    // 키워드는 공통 사전에 있는 문구와 같은 값이다.
    const lookalikes = ['카페', '저장됨'] as const;
    const korean = shown(setup(lookalikes, vi.fn()).render());
    hooks.reset();
    installEnglishMode([englishCopy]);
    const english = shown(setup(lookalikes, vi.fn()).render());

    expect(untranslated(english, hangulValues([preview, lookalikes]))).toEqual([]);
    expect(english).toEqual(
      expect.arrayContaining(['Place summary', 'Saved by me', 'Walking directions', 'Expand details', 'Close place sheet']),
    );
    for (const content of [preview.displayName, preview.displayCategoryLabel, '#카페', '#저장됨']) {
      expect(countOf(korean, content)).toBe(1);
      expect(countOf(english, content)).toBe(1);
    }
  });

  it('keeps a category the provider sent as written and translates the fallback label', () => {
    const category = (label: string) => {
      hooks.reset();
      const subject = setup([], vi.fn());
      Object.assign(preview, { displayCategoryLabel: label });
      try { return shown(subject.render()); } finally { Object.assign(preview, { displayCategoryLabel: '음식점 · 양식' }); }
    };
    installEnglishMode([englishCopy]);

    // `호텔`은 provider가 준 원문이다. `카페`는 원문이 없을 때 Shared가 넣는 표시 값이다.
    expect(category('호텔')).toContain('호텔');
    expect(category('호텔')).not.toContain('Hotel');
    expect(category('카페')).toContain('Cafe');
  });

  it('shows the empty keyword state in English', () => {
    installEnglishMode([englishCopy]);
    expect(shown(setup([]).render())).toContain('No keywords');
  });
});
