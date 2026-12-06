vi.mock('../../components/layout/native-map-scrollables', () => ({
  NativeMapSheetList: 'list',
  NativeMapSheetInput: 'input',
}));
import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';
import { hooks, elements, renderedText } from './native-sheet-test-support';
import { buildSavedPlaceMapPreviewV2Collection } from '@pinpop/shared/saved-place-map-preview';
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('./native-sheet-test-support');
  return {
    ...actual,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useMemo: hooks.useMemo.bind(hooks),
    useCallback: (fn: unknown, deps: unknown[]) => hooks.useMemo(() => fn, deps),
    useEffect: hooks.useEffect.bind(hooks),
  };
});
const native = vi.hoisted(() => ({
  dismiss: vi.fn(),
  reduced: true,
  listeners: [] as ((value: boolean) => void)[],
  animations: [] as any[],
}));
vi.mock('react-native', () => {
  class Value {
    value: number;
    constructor(value: number) {
      this.value = value;
    }
    setValue(value: number) {
      this.value = value;
    }
    stopAnimation(callback?: (value: number) => void) {
      callback?.(this.value);
    }
    interpolate() {
      return this.value;
    }
  }
  return {
    View: 'view',
    FlatList: 'list',
    Image: 'image',
    TextInput: 'input',
    Pressable: 'button',
    Animated: {
      Value,
      View: 'animated',
      timing: (value: Value, options: any) => {
        native.animations.push(options);
        return { start: () => value.setValue(options.toValue), stop: vi.fn() };
      },
    },
    StyleSheet: { create: (value: unknown) => value, absoluteFill: {} },
    Keyboard: { dismiss: native.dismiss },
    PanResponder: { create: (handlers: unknown) => ({ panHandlers: handlers }) },
    AccessibilityInfo: {
      isReduceMotionEnabled: async () => native.reduced,
      addEventListener: (_: string, fn: (value: boolean) => void) => {
        native.listeners.push(fn);
        return {
          remove: () => {
            native.listeners = native.listeners.filter((value) => value !== fn);
          },
        };
      },
    },
    useWindowDimensions: () => ({ width: 390, height: 844, fontScale: 1 }),
  };
});
vi.mock('react-native-svg', () => ({ Svg: 'svg', Circle: 'circle', Path: 'path' }));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
import {
  RecentPlacesDrawer,
  recentPlaceIds,
  recentPlacesSnap,
  type RenderRecentPlaceImages,
  type MapDrawerHistory,
} from './recent-places-drawer';
import { MapSummaryDismissSurface } from './summary-dismiss-surface';
const id = (n: number) => `10000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const collection = buildSavedPlaceMapPreviewV2Collection(
  Array.from({ length: 30 }, (_, index) => ({
    cardId: id(index),
    displayName: index === 0 ? '에르브 카페' : `장소 ${index}`,
    displayAddress: '서울',
    longitude: '126.978000000000000',
    latitude: '37.566500000000000',
    libraryCategory: 'CAFE' as const,
    displayCategoryLabel: '브런치카페',
    displayKeywords: ['브런치', '조용한', '데이트'],
  })),
);
const node = (tree: unknown, testID: string) =>
  elements(tree, (value) => value.props.testID === testID)[0]!;
const list = (tree: unknown) => elements(tree, (value) => value.type === 'list')[0]!;
function setup(nativeSheet = false, history?: MapDrawerHistory) {
  let expanded = false,
    touching = false;
  const selected = vi.fn();
  const searchMode = vi.fn();
  let imageOptions!: Parameters<RenderRecentPlaceImages>[0];
  const decode = vi.fn();
  const images = {
    [id(0)]: {
      cardId: id(0),
      status: 'READY' as const,
      images: [
        {
          id: 'photo1',
          url: 'data:image/jpeg;base64,YQ==',
          label: '장소 사진',
          order: 0,
          width: 10,
          height: 10,
        },
      ],
    },
  };
  const renderTree = () =>
    hooks.render(() =>
      RecentPlacesDrawer({
        collection,
        nativeSheet,
        history,
        expanded,
        mapTouching: touching,
        onExpandedChange: (value) => {
          expanded = value;
        },
        onSelect: selected,
        onSearchModeChange: searchMode,
        generation: 3,
        ownerEpoch: 7,
        viewportHeight: 700,
        renderPlaceImages: (options) => {
          imageOptions = options;
          return options.children(images, decode, {
            sourcePreviewByCardId: {[id(0)]: 'https://example.org/post.jpg'},
            loadingCardIds: [id(1)],
          });
        },
      }),
    );
  const render = () => {
    const tree = renderTree();
    const renderedList = list(tree);
    if (renderedList) renderedList.props.ref.current.scrollToOffset = vi.fn();
    return tree;
  };
  return {
    render,
    selected,
    searchMode,
    decode,
    touch: (value: boolean) => {
      touching = value;
    },
    get imageOptions() {
      return imageOptions;
    },
  };
}
beforeEach(() => {
  hooks.reset();
  native.animations = [];
  native.listeners = [];
  native.reduced = true;
  vi.clearAllMocks();
});
afterEach(() => hooks.reset());
const gesture = (dy: number, vy = 0, dx = 0) => ({ dy, vy, dx });
describe('recent saved places Native drawer', () => {
  it('shows loading while resolving an image and uses the source thumbnail after a photo fails', () => {
    const s = setup();
    const tree = s.render();
    const row = list(tree).props.renderItem({item: id(0)});
    const contentImage = elements(row, n => typeof n.type === 'function' && n.type.name === 'ContentImage')[0]!;
    expect(contentImage.props.fallbackUri).toBe('https://example.org/post.jpg');
    expect(contentImage.props.uri).toBe('data:image/jpeg;base64,YQ==');
    expect(contentImage.props.fallbackMode).toBe('on-error');
    contentImage.props.onError();
    expect(s.decode).toHaveBeenCalledWith(id(0), 'photo1');
    const pendingRow = list(tree).props.renderItem({item: id(1)});
    const pendingImage = elements(pendingRow, n => typeof n.type === 'function' && n.type.name === 'ContentImage')[0]!;
    expect(pendingImage.props.pending).toBe(true);
  });
  it('keeps server recent order, searches name/category/keywords and combines search terms', () => {
    expect(recentPlaceIds(collection, '')).toEqual(collection.orderedCardIds);
    expect(recentPlaceIds(collection, '에르브 조용한')).toEqual([id(0)]);
    expect(recentPlaceIds(collection, '브런치카페')).toHaveLength(30);
    expect(recentPlaceIds(collection, '없는 장소')).toEqual([]);
  });
  it('renders peek with a search icon, without old subtitle/close/chevrons', () => {
    const s = setup(),
      tree = s.render();
    expect(renderedText(tree)).toContain('최근 저장한 장소');
    expect(renderedText(tree)).not.toMatch(/최신 저장순|×|\^/);
    expect(node(tree, 'recent-places-search')).toBeDefined();
    expect(node(tree, 'saved-place-list-sheet').props.style[1].height.value).toBe(182);
    expect(list(tree).props.numColumns).toBe(2);
    expect(s.imageOptions.cardIds).toEqual([id(0), id(1), id(2), id(3), id(4), id(5)]);
  });
  it('expands search horizontally, filters locally, selects the matching card and cancels to peek', () => {
    const s = setup();
    let tree = s.render();
    node(tree, 'recent-places-search').props.onPress();
    tree = s.render();
    expect(list(tree).props.scrollEnabled).toBe(true);
    expect(native.animations.some((animation) => animation.toValue === 1)).toBe(true);
    node(tree, 'recent-places-search-input').props.onChangeText('에르브');
    tree = s.render();
    expect(list(tree).props.data).toEqual([id(0)]);
    const card = list(tree).props.renderItem({ item: id(0) });
    expect(renderedText(card)).toContain('에르브 카페');
    expect(renderedText(card)).not.toContain('추가');
    expect(elements(card, (value) => 'uri' in value.props)[0]!.props.uri).toBe(
      'data:image/jpeg;base64,YQ==',
    );
    card.props.onPress();
    expect(s.selected).toHaveBeenCalledWith(id(0));
    elements(
      tree,
      (value) => value.type === 'button' && renderedText(value) === '취소',
    )[0]!.props.onPress();
    tree = s.render();
    expect(list(tree).props.scrollEnabled).toBe(false);
    expect(list(tree).props.data).toEqual(collection.orderedCardIds);
  });
  it('shows search empty state and contains no external search request', () => {
    const s = setup();
    let tree = s.render();
    node(tree, 'recent-places-search').props.onPress();
    tree = s.render();
    node(tree, 'recent-places-search-input').props.onChangeText('없음');
    tree = s.render();
    expect(list(tree).props.data).toEqual([]);
    expect(renderedText(list(tree).props.ListEmptyComponent)).toContain('검색한 장소가 없어요');
    expect(s.imageOptions.cardIds).toEqual([]);
  });
  it('uses current first image, reports decode failure and bounds image demand to visible cards', () => {
    const s = setup();
    let tree = s.render();
    const image = elements(
      list(tree).props.renderItem({ item: id(0) }),
      (value) => 'uri' in value.props,
    )[0]!;
    image.props.onError();
    expect(s.decode).toHaveBeenCalledWith(id(0), 'photo1');
    list(tree).props.onViewableItemsChanged({
      viewableItems: Array.from({ length: 30 }, (_, n) => ({ item: id(n), isViewable: true })),
    });
    s.render();
    expect(s.imageOptions.cardIds.length).toBeLessThanOrEqual(20);
    s.touch(true);
    tree = s.render();
    expect(node(tree, 'saved-place-list-sheet').props.style[1].height.value).toBe(50);
    expect(s.imageOptions.cardIds).toEqual([]);
    expect(s.imageOptions.active).toBe(false);
    s.touch(false);
    tree = s.render();
    expect(node(tree, 'saved-place-list-sheet').props.style[1].height.value).toBe(182);
  });
  it('follows vertical drag, snaps by distance/velocity, restores on cancel and offers adjustable accessibility actions', () => {
    const s = setup();
    let tree = s.render();
    let handle = node(tree, 'recent-places-drag-handle');
    expect(handle.props.onMoveShouldSetPanResponder({}, gesture(-20, 0, 40))).toBe(false);
    handle.props.onPanResponderGrant();
    handle.props.onPanResponderMove({}, gesture(-100));
    expect(node(tree, 'saved-place-list-sheet').props.style[1].height.value).toBe(282);
    handle.props.onPanResponderRelease({}, gesture(-80));
    tree = s.render();
    expect(list(tree).props.scrollEnabled).toBe(true);
    handle = node(tree, 'recent-places-drag-handle');
    handle.props.onPanResponderGrant();
    handle.props.onPanResponderMove({}, gesture(80));
    handle.props.onPanResponderTerminate();
    tree = s.render();
    expect(list(tree).props.scrollEnabled).toBe(true);
    handle.props.onAccessibilityAction({ nativeEvent: { actionName: 'decrement' } });
    tree = s.render();
    expect(list(tree).props.scrollEnabled).toBe(false);
    expect(recentPlacesSnap(false, -10, -0.6)).toBe(true);
    expect(recentPlacesSnap(true, 10, 0.6)).toBe(false);
  });
  it('does not steal an upward list scroll or a downward scroll away from the top', () => {
    const s = setup();
    let tree = s.render();
    node(tree, 'recent-places-drag-handle').props.onAccessibilityAction({
      nativeEvent: { actionName: 'increment' },
    });
    tree = s.render();
    let body = node(tree, 'recent-places-list-gesture');
    expect(body.props.onMoveShouldSetPanResponderCapture({}, gesture(-50))).toBe(false);
    expect(body.props.onMoveShouldSetPanResponderCapture({}, gesture(50))).toBe(true);
    list(tree).props.onScroll({ nativeEvent: { contentOffset: { y: 100 } } });
    expect(body.props.onMoveShouldSetPanResponderCapture({}, gesture(50))).toBe(false);
  });
  it('uses zero-duration motion with Reduce Motion and clears keyboard/query after map contact', () => {
    const s = setup();
    let tree = s.render();
    node(tree, 'recent-places-search').props.onPress();
    tree = s.render();
    node(tree, 'recent-places-search-input').props.onChangeText('에르브');
    s.render();
    expect(native.animations.every((value) => value.duration === 0)).toBe(true);
    s.touch(true);
    s.render();
    s.touch(false);
    tree = s.render();
    expect(list(tree).props.data).toEqual(collection.orderedCardIds);
    expect(native.dismiss).toHaveBeenCalled();
  });
});
describe('existing compact summary dismissal', () => {
  it('closes on outside tap/downward swipe, restores canceled drag and retains the existing children', () => {
    const close = vi.fn(),
      child = <text>기존 발자국 상세 길찾기</text>;
    const render = () =>
      hooks.render(() =>
        MapSummaryDismissSurface({ children: child, visible: true, onClose: close }),
      );
    let tree = render();
    expect(renderedText(tree)).toContain('기존 발자국 상세 길찾기');
    expect(
      node(tree, 'map-summary-dismiss-surface').props.onMoveShouldSetPanResponder({}, gesture(-80)),
    ).toBe(false);
    node(tree, 'map-summary-dismiss-surface').props.onPanResponderMove({}, gesture(80));
    node(tree, 'map-summary-dismiss-surface').props.onPanResponderTerminate();
    tree = render();
    expect(
      node(tree, 'map-summary-dismiss-surface').props.style[1].transform[0].translateY.value,
    ).toBe(0);
    node(tree, 'map-summary-dismiss-surface').props.onPanResponderRelease({}, gesture(80));
    expect(close).toHaveBeenCalledOnce();
    node(tree, 'map-summary-backdrop').props.onPress();
    expect(close).toHaveBeenCalledTimes(2);
  });
});

it('places the iOS scroll view first, gives its sticky header the search control and delegates edge swipes to the library', () => {
  const s = setup(true);
  let tree = s.render();
  const scroll = list(tree);
  expect(scroll.props.stickyHeaderIndices).toEqual([0]);
  expect(scroll.props.scrollEnabled).toBe(true);
  expect(scroll.props.showsVerticalScrollIndicator).toBe(false);
  expect(elements(tree, (n) => typeof n.props.onPanResponderMove === 'function')).toHaveLength(0);
  let value = node(tree, 'saved-place-list-sheet');
  while (value.type !== 'list') {
    const children = [value.props.children]
      .flat()
      .filter((child: unknown) => child && typeof child === 'object' && 'props' in child);
    expect(children.length).toBeGreaterThan(0);
    value = children[0];
  }
  node(scroll.props.ListHeaderComponent, 'recent-places-search').props.onPress();
  tree = s.render();
  node(list(tree).props.ListHeaderComponent, 'recent-places-search-input').props.onChangeText(
    '에르브',
  );
  tree = s.render();
  expect(list(tree).props.data).toEqual([id(0)]);
  const card = list(tree).props.renderItem({ item: id(0) });
  card.props.onPress();
  expect(s.selected).toHaveBeenCalledExactlyOnceWith(id(0));
});

it('publishes search mode for the library keyboard detent and clears it on cancel or outside fold', () => {
  const s = setup(true);
  let tree = s.render();
  expect(s.searchMode).toHaveBeenLastCalledWith(false);
  node(list(tree).props.ListHeaderComponent, 'recent-places-search').props.onPress();
  tree = s.render();
  expect(s.searchMode).toHaveBeenLastCalledWith(true);
  elements(
    list(tree).props.ListHeaderComponent,
    (n) => n.props.accessibilityRole === 'button' && renderedText(n) === '취소',
  )[0]!.props.onPress();
  tree = s.render();
  expect(s.searchMode).toHaveBeenLastCalledWith(false);
  node(list(tree).props.ListHeaderComponent, 'recent-places-search').props.onPress();
  s.render();
  s.touch(true);
  s.render();
  expect(s.searchMode).toHaveBeenLastCalledWith(false);
});


it('keeps saved places as the default and expands the same sheet when the history tab is selected', () => {
  for (const nativeSheet of [false, true]) {
    hooks.reset();
    let selected = false;
    const render = vi.fn<MapDrawerHistory['render']>(({ header }) => header);
    const s = setup(nativeSheet, {
      get selected() { return selected; },
      select: (value) => { selected = value; },
      render,
    });
    const tree = s.render();
    const header = nativeSheet ? list(tree).props.ListHeaderComponent : tree;
    expect(node(header, 'map-drawer-tab-saved-places').props.accessibilityState).toEqual({ selected: true });
    expect(node(header, 'map-drawer-tab-history').props.accessibilityState).toEqual({ selected: false });
    expect(render).not.toHaveBeenCalled();
    node(header, 'map-drawer-tab-history').props.onPress();
    const historyTree = s.render();
    expect(render).toHaveBeenCalledWith(expect.objectContaining({ active: true, nativeSheet, expanded: true }));
    expect(node(historyTree, 'map-drawer-tab-saved-places').props.accessibilityState).toEqual({ selected: false });
    expect(node(historyTree, 'map-drawer-tab-history').props.accessibilityState).toEqual({ selected: true });
    expect(s.imageOptions.cardIds).toEqual([]);
  }
});
