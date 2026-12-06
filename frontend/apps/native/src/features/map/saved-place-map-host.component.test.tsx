import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';
import { frames, hooks, elements, renderedText } from './native-sheet-test-support';
import type { NativeSavedPlaceMapHostProps, NativeSavedPlaceMapPort } from './saved-place-map-host';
import type {
  SavedPlaceMapPreviewV2Collection,
  SavedPlaceMapPreviewV2Response,
} from '@pinpop/shared/saved-place-map-preview';
import type { NativeSavedPlaceListFocusPresentation } from './native-saved-place-list-focus';
import type { NativeSavedPlaceWalkingRouteOverlayLayout } from './saved-place-walking-route-layout';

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
    useSyncExternalStore: (
      subscribe: (listener: () => void) => () => void,
      snapshot: () => unknown,
    ) => {
      hooks.useEffect(
        () =>
          subscribe(() => {
            hooks.dirty = true;
          }),
        [subscribe],
      );
      return snapshot();
    },
  };
});
const native = vi.hoisted(() => ({ back: [] as (() => boolean)[], focus: vi.fn() }));
vi.mock('react-native', () => ({
  View: 'view',
  Keyboard: { dismiss: vi.fn() },
  Pressable: 'button',
  ScrollView: 'scroll',
  StyleSheet: { create: (value: unknown) => value },
  findNodeHandle: (value: unknown) => (value ? 41 : null),
  AccessibilityInfo: { setAccessibilityFocus: native.focus },
  BackHandler: {
    addEventListener: (_: string, listener: () => boolean) => {
      native.back.push(listener);
      return {
        remove: () => {
          native.back = native.back.filter((value) => value !== listener);
        },
      };
    },
  },
}));
vi.mock('./recent-places-drawer', () => ({
  RecentPlacesDrawer: 'recent-drawer',
  RECENT_PLACES_MINI_HEIGHT: 50,
  RECENT_PLACES_PEEK_HEIGHT: 182,
}));
vi.mock('./summary-dismiss-surface', () => ({ MapSummaryDismissSurface: 'summary-dismiss' }));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
vi.mock('./map-place-sheet', () => ({ MapPlaceSheet: 'sheet' }));
vi.mock('./saved-place-walking-route-panel', () => ({
  NativeSavedPlaceWalkingRoutePanel: 'walking-route-panel',
}));
import { NativeSavedPlaceMapHost } from './saved-place-map-host';
import {
  createInitialSavedPlaceWalkingRouteState,
  reduceSavedPlaceWalkingRouteState,
} from '@pinpop/shared/saved-place-walking-route';

const id = '10000000-0000-4000-8000-000000000149';
const response = {
  kind: 'success',
  response: {
    schemaVersion: 'pinpop-saved-place-map-preview.v2',
    page: { limit: 100, nextCursor: null },
    items: [
      {
        cardId: id,
        displayName: '비공개 장소',
        displayAddress: '서울 성동구 가상길 1',
        longitude: '126.978000000000000',
        latitude: '37.566500000000000',
        libraryCategory: 'CAFE',
        displayCategoryLabel: '카페',
        displayKeywords: [],
      },
    ],
  },
} as const;

function requestingWalkingRoute() {
  const acquiring = reduceSavedPlaceWalkingRouteState(createInitialSavedPlaceWalkingRouteState(), {
    type: 'START',
    cardId: id,
  });
  return reduceSavedPlaceWalkingRouteState(acquiring, {
    type: 'ORIGIN_ACCEPTED',
    generation: acquiring.generation,
    origin: { longitude: 126.978, latitude: 37.5665 },
  });
}

function readyWalkingRoute(requesting = requestingWalkingRoute()) {
  return reduceSavedPlaceWalkingRouteState(requesting, {
    type: 'REQUEST_SUCCEEDED',
    generation: requesting.generation,
    response: {
      schemaVersion: 'pinpop-saved-place-walking-route.v2',
      route: {
        mode: 'WALK',
        distanceMeters: 1_420,
        durationSeconds: 1_020,
        geometry: {
          type: 'LineString',
          coordinates: [
            [126.978, 37.5665],
            [126.984, 37.571],
          ],
        },
        provider: 'KAKAO_MAP',
        attribution: { displayText: '카카오맵 제공' },
      },
    },
  });
}
type WalkingRouteHostProps = Pick<
  NativeSavedPlaceMapHostProps,
  | 'renderListControlInMap'
  | 'detailDirectionsIntent'
  | 'onDetailWalkingRouteRequest'
  | 'walkingRouteSnapshot'
  | 'onWalkingRouteRequest'
  | 'onWalkingRouteConfirmDisclosure'
  | 'onWalkingRouteCancelDisclosure'
  | 'onWalkingRouteRetry'
  | 'onWalkingRouteClear'
  | 'onWalkingRouteDestinationChange'
  | 'onWalkingRouteRenderFailure'
  | 'renderSummary'
  | 'renderDetail'
  | 'invalidationGeneration'
  | 'PageStack'
  | 'NativeSheet'
  | 'nativeSheetMode'
>;

function setup(
  authenticated = true,
  walkingRouteProps: WalkingRouteHostProps = {},
  reply: SavedPlaceMapPreviewV2Response = response.response,
) {
  let currentWalkingRouteProps = walkingRouteProps;
  let port: NativeSavedPlaceMapPort = {
    settled: true,
    authenticated,
    active: true,
    principalEpoch: 7,
    currentPrincipalEpoch: () => port.principalEpoch,
    foreground: null,
    request: vi.fn(async () => ({ kind: 'success' as const, response: reply })),
  };
  let collection: SavedPlaceMapPreviewV2Collection | null = null;
  let listControl: unknown;
  let interaction: import('./saved-place-map-host').NativeRecentPlacesInteraction | undefined;
  let select: (id: string) => void = () => undefined;
  let routeOverlayLayout: NativeSavedPlaceWalkingRouteOverlayLayout | undefined;
  let loadingPresentation:
    import('./saved-place-map-host').NativeSavedPlaceLoadingPresentation | undefined;
  let listFocus: NativeSavedPlaceListFocusPresentation | undefined;
  let recoverRouteFrame: ((generation: number) => boolean) | undefined;
  let reportMapViewportHeight: ((height: number) => void) | undefined;
  const expanded = vi.fn();
  const sheetOpen = vi.fn();
  const children = (
    value: SavedPlaceMapPreviewV2Collection | null,
    onSelect: (id: string) => void,
    covered: boolean,
    _routeSnapshot?: unknown,
    _onRouteRenderFailure?: unknown,
    overlayLayout?: NativeSavedPlaceWalkingRouteOverlayLayout,
    loading?: import('./saved-place-map-host').NativeSavedPlaceLoadingPresentation,
    focus?: NativeSavedPlaceListFocusPresentation,
    frameRecovery?: (generation: number) => boolean,
    viewportHeightChange?: (height: number) => void,
    control?: unknown,
    recentInteraction?: import('./saved-place-map-host').NativeRecentPlacesInteraction,
  ) => {
    listControl = control;
    interaction = recentInteraction;
    collection = value;
    select = onSelect;
    routeOverlayLayout = overlayLayout;
    loadingPresentation = loading;
    listFocus = focus;
    recoverRouteFrame = frameRecovery;
    reportMapViewportHeight = viewportHeightChange;
    return null;
  };
  const renderTree = () =>
    hooks.render(() =>
      NativeSavedPlaceMapHost({
        port,
        children,
        onExpandedChange: expanded,
        onSheetOpenChange: sheetOpen,
        ...currentWalkingRouteProps,
      }),
    );
  const render = () => {
    const tree = renderTree();
    const shown =
      elements(tree, (node) => node.type === 'recent-drawer')[0] ??
      elements(listControl, (node) => node.type === 'recent-drawer')[0];
    if (shown) shown.props.handleRef.current = { testNode: 'recent handle' };
    return tree;
  };
  return {
    render,
    get interaction() {
      return interaction;
    },
    get listControl() {
      return listControl;
    },
    expanded,
    sheetOpen,
    get collection() {
      return collection;
    },
    get routeOverlayLayout() {
      return routeOverlayLayout;
    },
    get loadingPresentation() {
      return loadingPresentation;
    },
    get listFocus() {
      return listFocus;
    },
    get recoverRouteFrame() {
      return recoverRouteFrame;
    },
    get reportMapViewportHeight() {
      return reportMapViewportHeight;
    },
    select: (value = id) => select(value),
    get port() {
      return port;
    },
    update: (value: Partial<NativeSavedPlaceMapPort>) => {
      port = { ...port, ...value };
      return render();
    },
    updateWalkingRoute: (value: Partial<WalkingRouteHostProps>) => {
      currentWalkingRouteProps = { ...currentWalkingRouteProps, ...value };
      return render();
    },
  };
}
const flush = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
const drawer = (tree: unknown) => elements(tree, (node) => node.type === 'recent-drawer')[0]!;
// Host tests drive the drawer's public callbacks. Gesture/search/card rendering is tested separately.
const button = (tree: unknown, label: string) => {
  const node = drawer(tree);
  if (node && label === '저장 장소 목록 열기')
    return { props: { onPress: () => node.props.onExpandedChange(true) } };
  if (node && label === '저장 장소 목록 닫기')
    return { props: { onPress: () => node.props.onExpandedChange(false) } };
  if (node && label.startsWith('비공개 장소,'))
    return { props: { onPress: () => node.props.onSelect(id) } };
  return elements(tree, (value) => value.props.accessibilityLabel === label)[0]!;
};
beforeEach(() => {
  hooks.reset();
  frames.pending.clear();
  vi.stubGlobal('requestAnimationFrame', frames.request.bind(frames));
  vi.stubGlobal('cancelAnimationFrame', frames.cancel.bind(frames));
  native.back = [];
  vi.clearAllMocks();
});
afterEach(() => hooks.reset());

describe('Native approved saved-place list interactions', () => {
  it('binds native presentation readiness to the current explicit selection and rejects a replaced selection', async () => {
    const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null);
    const subject = setup(true, { NativeSheet: 'native-sheet' as never, renderSummary: summary });
    subject.render();
    await flush();
    subject.render();
    subject.select();
    let tree = subject.render();
    elements(tree, (node) => node.type === 'native-sheet')[0]!.props.onVisibleHeightChange(330);
    tree = subject.render();
    expect(subject.listFocus?.presentationReady).toBe(false);
    const first = elements(tree, (node) => node.type === 'native-sheet')[0]!;
    expect(first.props.focusRevision).toBe(1);
    first.props.onPresented(1);
    subject.render();
    expect(subject.listFocus?.presentationReady).toBe(true);
    subject.select();
    tree = subject.render();
    expect(subject.listFocus?.presentationReady).toBe(false);
    first.props.onPresented(1);
    subject.render();
    expect(subject.listFocus?.presentationReady).toBe(false);
    const second = elements(tree, (node) => node.type === 'native-sheet')[0]!;
    second.props.onPresented(2);
    subject.render();
    expect(subject.listFocus?.presentationReady).toBe(true);
    subject.select();
    tree = subject.render();
    subject.update({ active: false });
    elements(tree, (node) => node.type === 'native-sheet')[0]!.props.onPresented(3);
    subject.render();
    expect(subject.listFocus?.presentationReady).toBe(false);
  });

  it('reports compact summary height for list focus and walking route camera padding', async () => {
    const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null);
    const route = readyWalkingRoute();
    const subject = setup(true, {
      renderSummary: summary,
      walkingRouteSnapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
      onWalkingRouteRequest: vi.fn(),
      onWalkingRouteConfirmDisclosure: vi.fn(),
      onWalkingRouteCancelDisclosure: vi.fn(),
      onWalkingRouteRetry: vi.fn(),
      onWalkingRouteClear: vi.fn(),
    });
    subject.render();
    await flush();
    let tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페').props.onPress();
    subject.render();
    expect(subject.listFocus?.summaryHeight).toBeNull();
    summary.mock.calls.at(-1)![0].onVisibleHeightChange(271);
    tree = subject.render();
    expect(subject.listFocus?.summaryHeight).toBe(271);
    elements(tree, (node) => node.type === 'walking-route-panel')[0]!.props.onLayoutHeight({
      generation: route.generation,
      phase: 'READY',
      height: 176,
    });
    subject.render();
    expect(subject.routeOverlayLayout).toEqual({ panelHeight: 176, sheetHeight: 271 });
  });
  it('opens the common full detail from compact summary, retains it during mutation reload, and returns to the same selection', async () => {
    const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null),
      detail = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderDetail']>>(() => null);
    const subject = setup(true, {
      renderSummary: summary,
      renderDetail: detail,
      invalidationGeneration: 0,
    });
    subject.render();
    await flush();
    subject.render();
    subject.select();
    subject.render();
    expect(summary).toHaveBeenCalled();
    const first = summary.mock.calls.at(-1)![0] as unknown as { cardId: string; onDetail(): void };
    expect(first.cardId).toBe(id);
    first.onDetail();
    subject.render();
    expect(detail).toHaveBeenCalled();
    let detailProps = detail.mock.calls.at(-1)![0] as unknown as {
      cardId: string;
      onClose(): void;
      sheet?: unknown;
    };
    expect(detailProps.cardId).toBe(id);
    subject.updateWalkingRoute({ invalidationGeneration: 1 });
    subject.render();
    expect(subject.sheetOpen).not.toHaveBeenLastCalledWith(false);
    await flush();
    subject.render();
    detailProps = detail.mock.calls.at(-1)![0] as typeof detailProps;
    detailProps.onClose();
    subject.render();
    expect(summary.mock.calls.at(-1)![0]).toMatchObject({ cardId: id });
    subject.update({ active: false });
    subject.render();
  });
  it('closes the list and restores focus on Back while preserving a ready route', async () => {
    const clear = vi.fn();
    const route = readyWalkingRoute();
    const subject = setup(true, {
      walkingRouteSnapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
      onWalkingRouteClear: clear,
    });
    subject.render();
    await flush();
    let tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    frames.flush();
    expect(
      elements(tree, (node) => node.type === 'recent-drawer' && node.props.expanded),
    ).toHaveLength(1);
    expect(subject.listFocus?.intent).toBeNull();

    expect(native.back.at(-1)!()).toBe(true);
    tree = subject.render();
    frames.flush();

    expect(clear).not.toHaveBeenCalled();
    expect(
      elements(tree, (node) => node.type === 'recent-drawer' && node.props.expanded),
    ).toHaveLength(0);
    expect(button(tree, '저장 장소 목록 열기')).toBeDefined();
    expect(drawer(tree).props.expanded).toBe(false);
    expect(subject.port.request).toHaveBeenCalledOnce();
    expect(subject.listFocus?.intent).toBeNull();

    expect(native.back.at(-1)!()).toBe(true);
    expect(clear).toHaveBeenCalledOnce();
  });
  it('starts at peek and expands/collapses without a request or camera intent', async () => {
    const subject = setup();
    subject.render();
    await flush();
    let tree = subject.render();
    expect(drawer(tree).props.expanded).toBe(false);
    expect(drawer(tree).props.collection.orderedCardIds).toEqual([id]);
    drawer(tree).props.onExpandedChange(true);
    tree = subject.render();
    expect(drawer(tree).props.expanded).toBe(true);
    expect(subject.listFocus?.intent).toBeNull();
    expect(native.back.some((callback) => callback())).toBe(true);
    tree = subject.render();
    expect(drawer(tree).props.expanded).toBe(false);
    expect(subject.port.request).toHaveBeenCalledOnce();
  });
  it('only a row press creates the coordinate-free intent and publishes the measured collapsed summary', async () => {
    const subject = setup();
    subject.render();
    await flush();
    let tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페').props.onPress();
    tree = subject.render();
    expect(
      elements(tree, (node) => node.type === 'recent-drawer' && node.props.expanded),
    ).toHaveLength(0);
    const sheet = elements(tree, (node) => node.type === 'sheet')[0]!;
    expect(sheet.props.cardId).toBe(id);
    expect(subject.listFocus?.intent).toMatchObject({ id: 1, cardId: id, principalEpoch: 7 });
    expect(JSON.stringify(subject.listFocus?.intent)).not.toMatch(/longitude|latitude|coordinates/);
    expect(subject.listFocus?.summaryHeight).toBeNull();
    sheet.props.onVisibleHeightChange(347);
    subject.render();
    expect(subject.listFocus?.summaryHeight).toBe(347);
    expect(subject.listFocus?.isCurrent(subject.listFocus.intent!)).toBe(true);
    const first = subject.listFocus?.intent;
    sheet.props.onExpandedChange(true);
    subject.render();
    expect(subject.listFocus?.intent).toEqual(first);
    expect(subject.listFocus?.isCurrent(first!)).toBe(false);
    sheet.props.onExpandedChange(false);
    subject.render();
    expect(subject.listFocus?.intent).toEqual(first);
    sheet.props.onClose();
    subject.render();
    expect(subject.listFocus?.intent).toBeNull();
    subject.select();
    subject.render();
    expect(subject.listFocus?.intent).toMatchObject({ id: 2, cardId: id });
    expect(subject.port.request).toHaveBeenCalledOnce();
  });
  it('opens list-only summary with the small notice and no camera intent or pin', async () => {
    const subject = setup(
      true,
      {},
      {
        ...response.response,
        items: [{ ...response.response.items[0], latitude: '89.000000000000000' }],
      },
    );
    subject.render();
    await flush();
    let tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페, 목록에서만 표시').props.onPress();
    tree = subject.render();
    expect(subject.listFocus?.intent).toBeNull();
    expect(subject.collection?.geoJson.features).toHaveLength(0);
    expect(renderedText(tree)).toContain('이 장소는 지도에 표시할 수 없어요');
    expect(elements(tree, (node) => node.type === 'sheet')).toHaveLength(1);
  });
  it('rejects a stale row press and delayed measurement after background and principal replacement', async () => {
    const subject = setup();
    subject.render();
    await flush();
    let tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    const row = button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페');
    row.props.onPress();
    tree = subject.render();
    const presentation = subject.listFocus!;
    const sheet = elements(tree, (node) => node.type === 'sheet')[0]!;
    subject.update({ active: false });
    row.props.onPress();
    sheet.props.onVisibleHeightChange(347);
    subject.render();
    expect(subject.listFocus?.intent).toBeNull();
    expect(presentation.isCurrent(presentation.intent!)).toBe(false);
    subject.update({ active: true, principalEpoch: 8 });
    row.props.onPress();
    subject.render();
    expect(subject.listFocus?.intent).toBeNull();
  });
  it('closes via backdrop without focus intent and never replays a closed intent', async () => {
    const subject = setup();
    subject.render();
    await flush();
    let tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    drawer(tree).props.onExpandedChange(false);
    tree = subject.render();
    frames.flush();
    expect(subject.listFocus?.intent).toBeNull();
    expect(drawer(tree).props.expanded).toBe(false);
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페').props.onPress();
    tree = subject.render();
    elements(tree, (node) => node.type === 'sheet')[0]!.props.onClose();
    tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페').props.onPress();
    subject.render();
    expect(subject.listFocus?.intent?.id).toBe(2);
  });
  it('rejects an old summary callback when the same place is selected with a new intent', async () => {
    const subject = setup();
    subject.render();
    await flush();
    let tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페').props.onPress();
    tree = subject.render();
    const oldSheet = elements(tree, (node) => node.type === 'sheet')[0]!;
    oldSheet.props.onClose();
    tree = subject.render();
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    button(tree, '비공개 장소, 서울 성동구 가상길 1, 카페').props.onPress();
    tree = subject.render();
    oldSheet.props.onVisibleHeightChange(347);
    tree = subject.render();
    expect(subject.listFocus?.intent?.id).toBe(2);
    expect(subject.listFocus?.summaryHeight).toBeNull();
    elements(tree, (node) => node.type === 'sheet')[0]!.props.onVisibleHeightChange(540);
    subject.render();
    expect(subject.listFocus?.summaryHeight).toBe(540);
  });
});

describe('Native saved map host lifecycle', () => {
  it('exposes the sibling route panel while keeping the ordinary place sheet modal', async () => {
    const idle = createInitialSavedPlaceWalkingRouteState();
    const requesting = requestingWalkingRoute();
    const unavailable = reduceSavedPlaceWalkingRouteState(requesting, {
      type: 'FEATURE_PROBLEM',
      generation: requesting.generation,
      problem: {
        type: 'https://pinpop.example/problems/saved-place-walking-route',
        title: 'Saved place walking route request failed',
        status: 503,
        code: 'WALKING_ROUTE_NOT_ENABLED',
        retryable: false,
      },
    });
    const subject = setup(true, {
      walkingRouteSnapshot: { route: idle, disclosureOpen: false, disclosureStorageFailed: false },
      onWalkingRouteRequest: vi.fn(),
      onWalkingRouteConfirmDisclosure: vi.fn(),
      onWalkingRouteCancelDisclosure: vi.fn(),
      onWalkingRouteRetry: vi.fn(),
      onWalkingRouteClear: vi.fn(),
    });
    subject.render();
    await flush();
    subject.render();
    subject.select();
    let tree = subject.render();
    expect(elements(tree, (node) => node.type === 'sheet')[0]!.props.accessibilityViewIsModal).toBe(
      true,
    );

    for (const route of [requesting, readyWalkingRoute(requesting), unavailable]) {
      tree = subject.updateWalkingRoute({
        walkingRouteSnapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
      });
      expect(elements(tree, (node) => node.type === 'walking-route-panel')).toHaveLength(1);
      expect(
        elements(tree, (node) => node.type === 'sheet')[0]!.props.accessibilityViewIsModal,
      ).toBe(false);
    }

    tree = subject.updateWalkingRoute({
      walkingRouteSnapshot: { route: idle, disclosureOpen: false, disclosureStorageFailed: false },
    });
    expect(elements(tree, (node) => node.type === 'sheet')[0]!.props.accessibilityViewIsModal).toBe(
      true,
    );
  });

  it('publishes route framing only after the current READY panel and sheet are measured', async () => {
    const route = readyWalkingRoute();
    const clear = vi.fn();
    const subject = setup(true, {
      walkingRouteSnapshot: {
        route,
        disclosureOpen: false,
        disclosureStorageFailed: false,
      },
      onWalkingRouteRequest: vi.fn(),
      onWalkingRouteConfirmDisclosure: vi.fn(),
      onWalkingRouteCancelDisclosure: vi.fn(),
      onWalkingRouteRetry: vi.fn(),
      onWalkingRouteClear: clear,
    });
    subject.render();
    await flush();
    subject.render();
    subject.select();
    let tree = subject.render();
    const sheet = elements(tree, (node) => node.type === 'sheet')[0]!;
    sheet.props.walkingRouteControlRef.current = { testNode: '도보 길찾기' };
    sheet.props.focusReturnRef.current = { testNode: '상세 펼치기' };
    sheet.props.onVisibleHeightChange(574);
    tree = subject.render();
    expect(subject.routeOverlayLayout).toBeUndefined();

    let panel = elements(tree, (node) => node.type === 'walking-route-panel')[0]!;
    panel.props.onLayoutHeight({ generation: route.generation - 1, phase: 'READY', height: 176 });
    subject.render();
    expect(subject.routeOverlayLayout).toBeUndefined();

    panel.props.onLayoutHeight({ generation: route.generation, phase: 'READY', height: 176 });
    tree = subject.render();
    expect(subject.routeOverlayLayout).toEqual({ panelHeight: 176, sheetHeight: 574 });
    subject.select();
    tree = subject.render();
    expect(subject.routeOverlayLayout).toEqual({ panelHeight: 176, sheetHeight: 574 });

    panel = elements(tree, (node) => node.type === 'walking-route-panel')[0]!;
    panel.props.onClear();
    expect(clear).toHaveBeenCalledOnce();
    frames.flush();
    expect(native.focus).toHaveBeenCalledWith(41);
  });

  it('closes only the current place sheet when it leaves too little room to frame a ready route', async () => {
    const route = readyWalkingRoute();
    const subject = setup(true, {
      walkingRouteSnapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
      onWalkingRouteConfirmDisclosure: vi.fn(),
      onWalkingRouteCancelDisclosure: vi.fn(),
      onWalkingRouteRetry: vi.fn(),
      onWalkingRouteClear: vi.fn(),
    });
    subject.render();
    await flush();
    subject.render();
    subject.select();
    let tree = subject.render();
    elements(tree, (node) => node.type === 'sheet')[0]!.props.onVisibleHeightChange(574);
    tree = subject.render();
    elements(tree, (node) => node.type === 'walking-route-panel')[0]!.props.onLayoutHeight({
      generation: route.generation,
      phase: 'READY',
      height: 176,
    });
    subject.render();
    expect(subject.routeOverlayLayout).toEqual({ panelHeight: 176, sheetHeight: 574 });
    expect(subject.recoverRouteFrame?.(route.generation - 1)).toBe(false);
    native.focus.mockClear();
    expect(subject.recoverRouteFrame?.(route.generation)).toBe(true);
    tree = subject.render();
    frames.flush();
    expect(elements(tree, (node) => node.type === 'sheet')).toHaveLength(0);
    expect(subject.routeOverlayLayout).toEqual({ panelHeight: 176, sheetHeight: 0 });
    expect(elements(tree, (node) => node.type === 'walking-route-panel')).toHaveLength(1);
    expect(button(tree, '저장 장소 목록 열기')).toBeDefined();
    expect(native.focus).toHaveBeenCalledOnce();
    expect(subject.recoverRouteFrame?.(route.generation)).toBe(false);
  });

  it('passes the measured map viewport to the scrollable route panel', async () => {
    const route = readyWalkingRoute();
    const subject = setup(true, {
      walkingRouteSnapshot: { route, disclosureOpen: false, disclosureStorageFailed: false },
      onWalkingRouteConfirmDisclosure: vi.fn(),
      onWalkingRouteCancelDisclosure: vi.fn(),
      onWalkingRouteRetry: vi.fn(),
      onWalkingRouteClear: vi.fn(),
    });
    subject.render();
    await flush();
    subject.render();
    subject.reportMapViewportHeight?.(400);
    const tree = subject.render();
    const panel = elements(tree, (node) => node.type === 'walking-route-panel')[0]!;
    expect(panel.props.mapViewportHeight).toBe(400);
  });

  it('frames with no bottom occlusion when the sheet closes before the route becomes READY', async () => {
    const requesting = requestingWalkingRoute();
    const subject = setup(true, {
      walkingRouteSnapshot: {
        route: requesting,
        disclosureOpen: false,
        disclosureStorageFailed: false,
      },
      onWalkingRouteRequest: vi.fn(),
      onWalkingRouteConfirmDisclosure: vi.fn(),
      onWalkingRouteCancelDisclosure: vi.fn(),
      onWalkingRouteRetry: vi.fn(),
      onWalkingRouteClear: vi.fn(),
    });
    subject.render();
    await flush();
    subject.render();
    subject.select();
    let tree = subject.render();
    expect(subject.routeOverlayLayout).toBeUndefined();

    elements(tree, (node) => node.type === 'sheet')[0]!.props.onClose();
    tree = subject.render();
    expect(elements(tree, (node) => node.type === 'sheet')).toHaveLength(0);

    const route = readyWalkingRoute(requesting);
    tree = subject.updateWalkingRoute({
      walkingRouteSnapshot: {
        route,
        disclosureOpen: false,
        disclosureStorageFailed: false,
      },
    });
    expect(subject.routeOverlayLayout).toBeUndefined();
    elements(tree, (node) => node.type === 'walking-route-panel')[0]!.props.onLayoutHeight({
      generation: route.generation,
      phase: 'READY',
      height: 176,
    });
    subject.render();

    expect(subject.routeOverlayLayout).toEqual({ panelHeight: 176, sheetHeight: 0 });
  });

  it('returns focus to the walking-route control after cancelling disclosure', async () => {
    const cancel = vi.fn();
    const subject = setup(true, {
      walkingRouteSnapshot: {
        route: createInitialSavedPlaceWalkingRouteState(),
        disclosureOpen: true,
        disclosureStorageFailed: false,
      },
      onWalkingRouteRequest: vi.fn(),
      onWalkingRouteConfirmDisclosure: vi.fn(),
      onWalkingRouteCancelDisclosure: cancel,
      onWalkingRouteRetry: vi.fn(),
      onWalkingRouteClear: vi.fn(),
    });
    subject.render();
    await flush();
    subject.render();
    subject.select();
    const tree = subject.render();
    const sheet = elements(tree, (node) => node.type === 'sheet')[0]!;
    sheet.props.walkingRouteControlRef.current = { testNode: '도보 길찾기' };
    const panel = elements(tree, (node) => node.type === 'walking-route-panel')[0]!;
    panel.props.onCancelDisclosure();

    expect(cancel).toHaveBeenCalledOnce();
    frames.flush();
    expect(native.focus).toHaveBeenCalledWith(41);
  });

  it('lets Back cancel the disclosure, then clear an active route before closing the sheet', () => {
    const cancel = vi.fn();
    const clear = vi.fn();
    const idle = createInitialSavedPlaceWalkingRouteState();
    hooks.render(() =>
      NativeSavedPlaceMapHost({
        children: () => null,
        walkingRouteSnapshot: {
          route: idle,
          disclosureOpen: true,
          disclosureStorageFailed: false,
        },
        onWalkingRouteCancelDisclosure: cancel,
        onWalkingRouteClear: clear,
      }),
    );
    expect(native.back.at(-1)!()).toBe(true);
    expect(cancel).toHaveBeenCalledOnce();
    expect(clear).not.toHaveBeenCalled();

    hooks.render(() =>
      NativeSavedPlaceMapHost({
        children: () => null,
        walkingRouteSnapshot: {
          route: { ...idle, phase: 'ACQUIRING', cardId: id, generation: 1 },
          disclosureOpen: false,
          disclosureStorageFailed: false,
        },
        onWalkingRouteCancelDisclosure: cancel,
        onWalkingRouteClear: clear,
      }),
    );
    expect(native.back.at(-1)!()).toBe(true);
    expect(clear).toHaveBeenCalledOnce();
  });
  it('cancels queued list focus if the app backgrounds before native commit', async () => {
    const subject = setup();
    subject.render();
    await flush();
    subject.render();
    subject.select();
    const tree = subject.render();
    elements(tree, (node) => node.type === 'sheet')[0]!.props.onClose();
    subject.render();
    frames.tick();
    subject.update({ active: false });
    frames.flush();
    expect(native.focus).not.toHaveBeenCalled();
  });
  it.each([{ active: false }, { principalEpoch: 8 }])(
    'cleans up while auth is unsettled: %j',
    async (change) => {
      const subject = setup();
      const request = vi.fn(() => new Promise<typeof response>(() => undefined));
      subject.update({ request });
      await flush();
      const signal = vi.mocked(subject.port.request).mock.calls[0]![1];
      subject.update({ settled: false });
      subject.update(change);
      expect(signal.aborted).toBe(true);
      expect(subject.collection).toBeNull();
    },
  );
  it('waits for settled auth before consuming the same-principal foreground event', async () => {
    const subject = setup();
    subject.render();
    await flush();
    subject.update({ active: false, settled: false, principalEpoch: 8 });
    subject.update({
      active: true,
      foreground: { generation: 1, outcome: 'SAME', principalEpoch: 8 },
    });
    expect(subject.port.request).toHaveBeenCalledOnce();
    subject.update({ settled: true });
    await flush();
    subject.render();
    expect(subject.port.request).toHaveBeenCalledTimes(2);
    expect(subject.collection?.orderedCardIds).toEqual([id]);
    subject.update({ settled: true });
    await flush();
    expect(subject.port.request).toHaveBeenCalledTimes(2);
  });
  it('loads once on authenticated mount, preserves collection across sheet height and restores focus after close', async () => {
    const subject = setup();
    expect(renderedText(subject.render())).not.toContain('불러오는 중');
    expect(subject.loadingPresentation?.loading).toBe(true);
    await flush();
    subject.render();
    const collection = subject.collection;
    expect(collection?.orderedCardIds).toEqual([id]);
    expect(subject.port.request).toHaveBeenCalledOnce();
    subject.select();
    expect(subject.sheetOpen).toHaveBeenLastCalledWith(true);
    let tree = subject.render();
    let sheet = elements(tree, (node) => node.type === 'sheet')[0]!;
    sheet.props.onExpandedChange(true);
    subject.render();
    expect(subject.collection).toBe(collection);
    expect(subject.expanded).toHaveBeenLastCalledWith(true);
    sheet.props.onExpandedChange(false);
    subject.render();
    expect(subject.collection).toBe(collection);
    expect(subject.port.request).toHaveBeenCalledOnce();
    expect(subject.sheetOpen).toHaveBeenLastCalledWith(true);
    sheet.props.onClose();
    expect(subject.sheetOpen).toHaveBeenLastCalledWith(false);
    tree = subject.render();
    expect(elements(tree, (node) => node.type === 'sheet')).toHaveLength(0);
    expect(renderedText(tree)).not.toContain('저장 장소 1');
    expect(
      elements(tree, (node) => node.props.accessibilityLabel === '저장 장소 목록 열기, 1곳'),
    ).toHaveLength(0);
    expect(native.focus).not.toHaveBeenCalled();
    const trigger = button(tree, '저장 장소 목록 열기');
    expect(drawer(tree).props.expanded).toBe(false);
    frames.flush();
    expect(native.focus).toHaveBeenCalledWith(41);
  });
  it('does not auto-load mounted login or a changed principal; explicit retry starts a bare request', async () => {
    const subject = setup(false);
    subject.render();
    expect(subject.loadingPresentation?.notice).toContain('로그인하면');
    subject.update({ authenticated: true, principalEpoch: 8 });
    await flush();
    expect(subject.port.request).not.toHaveBeenCalled();
    subject.render();
    expect(subject.loadingPresentation).toMatchObject({
      notice: null,
      failed: false,
      reloadAvailable: true,
    });
    subject.loadingPresentation!.onRetry();
    await flush();
    subject.render();
    expect(subject.port.request).toHaveBeenCalledOnce();
    expect(vi.mocked(subject.port.request).mock.calls[0]![0].path).toBe(
      '/api/v2/saved-place-map-pins?includeAddress=true',
    );
    subject.update({ principalEpoch: 9 });
    await flush();
    subject.render();
    expect(subject.collection).toBeNull();
    expect(subject.port.request).toHaveBeenCalledOnce();
  });
  it('retries a failed first page once and blocks callbacks after logout or background', async () => {
    const subject = setup();
    const request = vi
      .fn<NativeSavedPlaceMapPort['request']>()
      .mockResolvedValueOnce({ kind: 'failure', reason: 'HTTP' })
      .mockResolvedValue(response);
    subject.update({ request });
    await flush();
    subject.render();
    expect(subject.loadingPresentation).toMatchObject({ loading: false, failed: true });
    expect(subject.collection).toBeNull();
    subject.update({ settled: false });
    expect(subject.loadingPresentation).toMatchObject({
      loading: false,
      failed: false,
      notice: null,
      reloadAvailable: false,
    });
    expect(request).toHaveBeenCalledOnce();
    subject.update({ settled: true });
    expect(subject.loadingPresentation?.failed).toBe(true);
    const retry = subject.loadingPresentation!.onRetry;
    retry();
    subject.render();
    expect(subject.loadingPresentation).toMatchObject({
      loading: true,
      failed: false,
      notice: null,
      reloadAvailable: false,
    });
    retry();
    await flush();
    subject.render();
    expect(request).toHaveBeenCalledTimes(2);
    expect(request.mock.calls[1]![0].path).toBe('/api/v2/saved-place-map-pins?includeAddress=true');
    expect(subject.collection?.orderedCardIds).toEqual([id]);
    expect(subject.loadingPresentation).toMatchObject({ loading: false, failed: false });
    subject.update({ principalEpoch: 8, authenticated: false });
    retry();
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
    expect(subject.collection).toBeNull();
    subject.update({ authenticated: true, active: false });
    retry();
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
  });
  it('does not present a failure or reload prompt during unsettled auth or an in-flight initial load', async () => {
    const subject = setup();
    const request = vi.fn(() => new Promise<typeof response>(() => undefined));
    subject.update({ settled: false, request });
    expect(request).not.toHaveBeenCalled();
    expect(subject.loadingPresentation).toMatchObject({
      loading: false,
      failed: false,
      notice: null,
      reloadAvailable: false,
    });
    subject.update({ settled: true });
    await flush();
    subject.render();
    expect(request).toHaveBeenCalledOnce();
    expect(subject.loadingPresentation).toMatchObject({
      loading: true,
      failed: false,
      notice: null,
      reloadAvailable: false,
    });
  });
  it('clears background, consumes SAME foreground once, and ignores duplicate active or changed outcomes', async () => {
    const subject = setup();
    subject.render();
    await flush();
    subject.render();
    subject.select();
    subject.render();
    subject.update({ active: false, principalEpoch: 8 });
    expect(subject.collection).toBeNull();
    subject.update({ foreground: { generation: 1, outcome: 'SAME', principalEpoch: 8 } });
    expect(subject.port.request).toHaveBeenCalledOnce();
    let tree = subject.update({ active: true });
    await flush();
    tree = subject.render();
    expect(subject.port.request).toHaveBeenCalledTimes(2);
    expect(elements(tree, (node) => node.type === 'sheet')).toHaveLength(0);
    const collection = subject.collection;
    subject.update({ active: true });
    expect(subject.collection).toBe(collection);
    expect(subject.port.request).toHaveBeenCalledTimes(2);
    subject.update({ active: false, principalEpoch: 9 });
    subject.update({ active: true, foreground: { generation: 2, outcome: 'CHANGED' } });
    await flush();
    subject.render();
    expect(subject.port.request).toHaveBeenCalledTimes(2);
    expect(subject.collection).toBeNull();
  });
  it('aborts the active traversal and discards late data after background and unmount', async () => {
    const subject = setup();
    let complete!: (value: typeof response) => void;
    const request = vi.fn(
      () =>
        new Promise<typeof response>((resolve) => {
          complete = resolve;
        }),
    );
    subject.update({ request });
    await flush();
    const signal = vi.mocked(subject.port.request).mock.calls[0]![1];
    subject.update({ active: false });
    expect(signal.aborted).toBe(true);
    complete(response);
    await flush();
    subject.render();
    expect(subject.collection).toBeNull();
    subject.update({
      active: true,
      foreground: { generation: 1, outcome: 'SAME', principalEpoch: 7 },
    });
    await flush();
    const second = vi.mocked(subject.port.request).mock.calls[1]![1];
    hooks.reset();
    await flush();
    expect(second.aborted).toBe(true);
    complete(response);
    await flush();
    expect(request).toHaveBeenCalledTimes(2);
  });
  it('has no count decoration but retains an accessible list and closes its sheet before Back', async () => {
    const subject = setup();
    subject.update({ active: false });
    expect(subject.port.request).not.toHaveBeenCalled();
    subject.update({ active: true });
    await flush();
    let tree = subject.render();
    expect(subject.port.request).toHaveBeenCalledOnce();
    expect(renderedText(tree)).not.toContain('저장 장소 1');
    expect(native.back.at(-1)!()).toBe(false);
    expect(renderedText(tree)).not.toContain('비공개 장소');
    button(tree, '저장 장소 목록 열기').props.onPress();
    tree = subject.render();
    expect(drawer(tree).props.collection.previewByCardId.get(id).displayName).toBe('비공개 장소');
    expect(native.back.at(-1)!()).toBe(true);
    subject.render();
    subject.select();
    subject.render();
    expect(native.back.at(-1)!()).toBe(true);
    subject.render();
    expect(native.back.at(-1)!()).toBe(false);
  });
});

describe('approved address rows', () => {
  it.each([null, '서울 성동구 가상길 1 문화센터 2층 제1전시실 긴 주소 확인용'])(
    'reads name, address and category without a detail request: %s',
    async (displayAddress) => {
      const reply: SavedPlaceMapPreviewV2Response = {
        ...response.response,
        items: [{ ...response.response.items[0], displayAddress }],
      };
      const subject = setup(true, {}, reply);
      subject.render();
      await flush();
      let tree = subject.render();
      button(tree, '저장 장소 목록 열기').props.onPress();
      tree = subject.render();
      const address = displayAddress ?? '주소 정보 없음';
      const row = button(tree, `비공개 장소, ${address}, 카페`);
      expect(drawer(tree).props.collection.previewByCardId.get(id)).toMatchObject({
        displayName: '비공개 장소',
        displayAddress,
        displayCategoryLabel: '카페',
      });
      expect(subject.port.request).toHaveBeenCalledTimes(1);
      expect(subject.listFocus?.intent).toBeNull();
      button(tree, '저장 장소 목록 닫기').props.onPress();
      subject.render();
      expect(subject.port.request).toHaveBeenCalledTimes(1);
    },
  );
});

describe('detail handoff terminal collection selection', () => {
  it('supplements a late terminal selection once without requesting or changing the route destination', async () => {
    const start = vi.fn();
    const destination = vi.fn();
    const subject = setup(true, {
      detailDirectionsIntent: { generation: 1, cardId: id },
      onWalkingRouteRequest: start,
      onWalkingRouteDestinationChange: destination,
    });
    subject.render();
    await flush();
    let tree = subject.render();
    expect(elements(tree, (n) => n.type === 'sheet')[0]?.props.cardId).toBe(id);
    const sheet = elements(tree, (n) => n.type === 'sheet')[0]!;
    sheet.props.onClose();
    tree = subject.render();
    subject.updateWalkingRoute({ detailDirectionsIntent: { generation: 1, cardId: id } });
    expect(elements(subject.render(), (n) => n.type === 'sheet')).toHaveLength(0);
    expect(start).not.toHaveBeenCalled();
    expect(destination).not.toHaveBeenCalled();
  });
});

it.each([false, true])(
  'reloads exactly once on same-owner map return; pending auth=%s cannot consume the resume',
  async (unsettled) => {
    const s = setup();
    s.render();
    await flush();
    s.render();
    expect(s.collection).not.toBeNull();
    s.update({ active: false });
    expect(s.collection).toBeNull();
    s.update({ active: true, settled: !unsettled });
    if (unsettled) {
      expect(s.port.request).toHaveBeenCalledTimes(1);
      s.update({ settled: true });
    }
    await flush();
    s.render();
    expect(s.collection).not.toBeNull();
    expect(s.port.request).toHaveBeenCalledTimes(2);
    s.update({ active: true, settled: true });
    await flush();
    s.render();
    expect(s.port.request).toHaveBeenCalledTimes(2);
  },
);

it('hands the persistent recent drawer to the map frame exactly once at every detent', async () => {
  const s = setup(true, { renderListControlInMap: true });
  s.render();
  await flush();
  let tree = s.render();
  expect(drawer(tree)).toBeUndefined();
  expect(drawer(s.listControl).props.expanded).toBe(false);
  drawer(s.listControl).props.onExpandedChange(true);
  tree = s.render();
  expect(drawer(tree)).toBeUndefined();
  expect(drawer(s.listControl).props.expanded).toBe(true);
  drawer(s.listControl).props.onExpandedChange(false);
  s.render();
  expect(drawer(s.listControl).props.expanded).toBe(false);
});

it('keeps only a public list shell during a same-owner resume until the existing read completes', async () => {
  const s = setup(true, { NativeSheet: 'native-sheet' as never });
  const nativeSheet = (tree: unknown) => elements(tree, n => n.type === 'native-sheet')[0]!;
  expect(nativeSheet(s.render()).props.content).toBeNull();
  await flush();
  s.render();
  expect(s.collection).not.toBeNull();
  const firstRead = s.port.request;
  const hidden = s.update({ active: false });
  expect(s.collection).toBeNull();
  expect(nativeSheet(hidden).props.active).toBe(false);
  expect(elements(nativeSheet(hidden).props.content, n => n.props.testID === 'map-list-resume-loading')).toHaveLength(1);
  expect(firstRead).toHaveBeenCalledTimes(1);
  let finish!: (value: Awaited<ReturnType<NativeSavedPlaceMapPort['request']>>) => void;
  const delayedRead = vi.fn<NativeSavedPlaceMapPort['request']>(() => new Promise(resolve => { finish = resolve; }));
  const returning = s.update({ active: true, request: delayedRead });
  expect(nativeSheet(returning).props.active).toBe(true);
  expect(s.collection).toBeNull();
  expect(elements(nativeSheet(returning).props.content, n => n.props.testID === 'map-list-resume-loading')).toHaveLength(1);
  await flush();
  expect(delayedRead).toHaveBeenCalledOnce();
  finish({ kind: 'success', response: response.response });
  await flush();
  const ready = s.render();
  expect(s.collection).not.toBeNull();
  expect(elements(nativeSheet(ready).props.content, n => n.props.testID === 'map-list-resume-loading')).toHaveLength(0);
  const changed = s.update({ active: false, principalEpoch: 8 });
  expect(nativeSheet(changed).props.content).toBeNull();
});

it('native map stack retains its root/summary and commits detail Back without another map read', async () => {
  const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null);
  const detail = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderDetail']>>(() => null);
  const PageStack = vi.fn(() => null);
  const subject = setup(true, { PageStack, renderSummary: summary, renderDetail: detail });
  subject.render();
  await flush();
  subject.render();
  subject.select();
  subject.render();
  summary.mock.calls.at(-1)![0].onDetail();
  const tree = subject.render() as {
    key: string | null;
    props: import('../../components/layout/page-navigation').PageStackProps;
  };
  expect(tree.key).toBeNull(); // Private binding epochs must not recreate the retained map view.
  expect(tree.props.pages.map((page) => page.id)).toEqual(['map', 'pin-detail']);
  expect(summary.mock.calls.at(-1)![0]).toMatchObject({ cardId: id, visible: false });
  const navigation = { requestBack: vi.fn(), setPolicy: vi.fn() };
  tree.props.pages[1]!.render(navigation);
  expect(detail.mock.calls.at(-1)![0].navigation).toBe(navigation);
  detail.mock.calls.at(-1)![0].onClose();
  const returned = subject.render() as typeof tree;
  expect(returned.props.pages.map((page) => page.id)).toEqual(['map']);
  expect(summary.mock.calls.at(-1)![0]).toMatchObject({ cardId: id, visible: true });
  expect(subject.port.request).toHaveBeenCalledOnce();
});

// Pin/list camera requests share the same owner and measured-summary fences.
it('focuses pin taps and repeated taps on the same measured summary without a new layout', async () => {
  const s = setup();
  s.render();
  await flush();
  s.render();
  s.select();
  let tree = s.render();
  const first = s.listFocus!.intent!;
  expect(first).toMatchObject({ id: 1, cardId: id, principalEpoch: 7 });
  const sheet = elements(tree, (node) => node.type === 'sheet')[0]!;
  sheet.props.onVisibleHeightChange(310);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(310);
  s.select();
  s.render();
  expect(s.listFocus!.intent!.id).toBe(2);
  expect(s.listFocus!.summaryHeight).toBe(310);
  expect(s.listFocus!.isCurrent(first)).toBe(false);
  sheet.props.onVisibleHeightChange(500);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(310);
});
it('collapses the expanded list once on map touch, stays collapsed on release and rejects old-owner input', async () => {
  const s = setup();
  s.render();
  await flush();
  let tree = s.render();
  drawer(tree).props.onExpandedChange(true);
  tree = s.render();
  expect(drawer(tree).props.expanded).toBe(true);
  s.interaction!.onMapTouchChange(true);
  tree = s.render();
  expect(drawer(tree).props.mapTouching).toBe(false);
  expect(drawer(tree).props.expanded).toBe(false);
  expect(s.interaction!.height).toBe(182);
  s.interaction!.onMapTouchChange(false);
  tree = s.render();
  expect(drawer(tree).props.mapTouching).toBe(false);
  expect(s.interaction!.height).toBe(182);
  const old = s.interaction!;
  s.update({ active: false });
  old.onMapTouchChange(true);
  s.render();
  s.update({ active: true, principalEpoch: 8 });
  await flush();
  tree = s.render();
  old.onMapTouchChange(true);
  tree = s.render();
  if (drawer(tree)) expect(drawer(tree).props.mapTouching).toBe(false);
});

it('uses the native visible frame for controls and focus, keeps summary selected on map pan and rejects stale frames', async () => {
  const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null);
  const s = setup(true, { NativeSheet: 'native-sheet' as never, renderSummary: summary });
  s.render();
  await flush();
  let tree = s.render();
  const list = elements(tree, (n) => n.type === 'native-sheet')[0]!;
  list.props.onVisibleHeightChange(182);
  s.render();
  s.select();
  tree = s.render();
  const first = elements(tree, (n) => n.type === 'native-sheet')[0]!;
  expect(summary.mock.lastCall![0].nativeSheetExpanded).toBe(true);
  summary.mock.lastCall![0].onVisibleHeightChange(999);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(null);
  first.props.onVisibleHeightChange(330);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(330);
  expect(s.interaction!.height).toBe(330);
  expect(s.interaction!.allowsMapControls).toBe(true);
  s.interaction!.onMapTouchChange(true);
  s.interaction!.onMapTouchChange(false);
  s.render();
  expect(s.listFocus!.intent?.cardId).toBe(id);
  expect(s.interaction!.height).toBe(330);
  first.props.onExpandedChange(false);
  s.render();
  expect(summary.mock.lastCall![0].nativeSheetExpanded).toBe(false);
  first.props.onVisibleHeightChange(150);
  s.render();
  expect(s.interaction!.height).toBe(150);
  s.select();
  tree = s.render();
  const second = elements(tree, (n) => n.type === 'native-sheet')[0]!;
  expect(s.listFocus!.summaryHeight).toBe(null);
  first.props.onVisibleHeightChange(999);
  list.props.onVisibleHeightChange(999);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(null);
  second.props.onVisibleHeightChange(330);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(330);
  s.update({ active: false });
  second.props.onVisibleHeightChange(999);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(null);
});

it('freezes each explicit selection target despite later snap/layout callbacks and cancels pending flight on user input', async () => {
  const s = setup(true, { NativeSheet: 'native-sheet' as never, renderSummary: () => null });
  s.render();
  await flush();
  s.render();
  s.select();
  let tree = s.render();
  const sheet = elements(tree, (n) => n.type === 'native-sheet')[0]!;
  sheet.props.onPresented(1, 322);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(322);
  sheet.props.onPresented(1, 400);
  sheet.props.onVisibleHeightChange(180);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(322);
  const intent = s.listFocus!.intent!;
  expect(s.listFocus!.isCurrent(intent)).toBe(true);
  s.interaction!.onMapTouchChange(true);
  s.render();
  expect(s.listFocus!.isCurrent(intent)).toBe(false);
  s.interaction!.onMapTouchChange(false);
  s.render();
  expect(s.listFocus!.isCurrent(intent)).toBe(false);
  s.select();
  tree = s.render();
  const next = elements(tree, (n) => n.type === 'native-sheet')[0]!;
  next.props.onPresented(2, 350);
  s.render();
  expect(s.listFocus!.summaryHeight).toBe(350);
  expect(s.listFocus!.isCurrent(s.listFocus!.intent!)).toBe(true);
});

it('covers library input and photo demand for location/visit modals without losing the selected requester', async () => {
  const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null);
  const s = setup(true, { NativeSheet: 'native-sheet' as never, renderSummary: summary });
  s.render();
  await flush();
  s.render();
  s.select();
  let tree = s.render();
  const sheet = () => elements(tree, (n) => n.type === 'native-sheet')[0]!;
  expect(sheet().key).toBeNull();
  s.interaction!.onOverlayCoveredChange!(true);
  tree = s.render();
  expect(sheet().props.covered).toBe(true);
  expect(summary.mock.lastCall![0].visible).toBe(false);
  expect(s.interaction!.allowsMapControls).toBe(true);
  s.interaction!.onOverlayCoveredChange!(false);
  tree = s.render();
  expect(sheet().props.covered).toBe(false);
  summary.mock.lastCall![0].onPresentationCoveredChange!(true);
  tree = s.render();
  expect(sheet().props.covered).toBe(true);
  expect(summary.mock.lastCall![0].visible).toBe(true);
  summary.mock.lastCall![0].onPresentationCoveredChange!(false);
  tree = s.render();
  expect(sheet().props.covered).toBe(false);
  expect(s.listFocus!.intent?.cardId).toBe(id);
});

describe('Android summary-only presentation', () => {
  it('keeps legacy list controls, expands the retained summary and returns from full detail before Back collapses/closes', async () => {
    const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null);
    const detail = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderDetail']>>(() => null);
    const s = setup(true, { NativeSheet: 'native-sheet' as never, nativeSheetMode: 'summary-only',
      PageStack: 'page-stack' as never, renderSummary: summary, renderDetail: detail, renderListControlInMap: true });
    s.render(); await flush();
    let tree = s.render() as any;
    const root = () => tree.props.pages[0].render();
    const sheet = () => elements(root(), n => n.type === 'native-sheet')[0]!;
    expect(drawer(s.listControl).props.nativeSheet).toBe(false);
    expect(sheet().props.content).toBeNull();
    expect(sheet().props.footer).toBeUndefined();
    expect(s.interaction!.ControlPosition).toBeUndefined();
    s.select(); tree = s.render();
    expect(sheet().props.expanded).toBe(false);
    expect(summary.mock.lastCall![0].onExpand).toBeTypeOf('function');
    const intent = s.listFocus!.intent;
    summary.mock.lastCall![0].onExpand!(); tree = s.render();
    expect(sheet().props.expanded).toBe(true);
    expect(tree.props.pages.map((p: any) => p.id)).toEqual(['map']);
    expect(s.listFocus!.intent).toBe(intent);
    expect(sheet().key).toBeNull();
    sheet().props.onExpandedChange(false); tree = s.render();
    sheet().props.onExpandedChange(true); tree = s.render();
    expect(sheet().props.expanded).toBe(true);
    summary.mock.lastCall![0].onDetail(); tree = s.render();
    expect(tree.props.pages.map((p: any) => p.id)).toEqual(['map', 'pin-detail']);
    tree.props.pages[1].render();
    detail.mock.lastCall![0].onClose(); tree = s.render();
    expect(sheet().props.expanded).toBe(true);
    expect(native.back.at(-1)!()).toBe(true); tree = s.render();
    expect(sheet().props.expanded).toBe(false);
    expect(native.back.at(-1)!()).toBe(true); tree = s.render();
    expect(sheet().props.selected).toBe(false);
    expect(native.back.at(-1)!()).toBe(false);
    expect(s.port.request).toHaveBeenCalledTimes(1);
  });
  it('fences stale expand/detail/close/snap callbacks across re-selection, cover and owner inactivity', async () => {
    const summary = vi.fn<NonNullable<NativeSavedPlaceMapHostProps['renderSummary']>>(() => null);
    const s = setup(true, { NativeSheet: 'native-sheet' as never, nativeSheetMode: 'summary-only', renderSummary: summary });
    s.render(); await flush(); s.render(); s.select();
    let tree = s.render();
    const old = summary.mock.lastCall![0];
    const oldSheet = elements(tree, n => n.type === 'native-sheet')[0]!.props;
    s.select();
    old.onExpand!(); old.onDetail(); old.onClose(); oldSheet.onExpandedChange(true);
    tree = s.render();
    old.onExpand!(); old.onDetail(); old.onClose(); oldSheet.onExpandedChange(true); tree = s.render();
    const sheet = () => elements(tree, n => n.type === 'native-sheet')[0]!;
    expect(sheet().props.selected).toBe(true);
    expect(sheet().props.expanded).toBe(false);
    const beforeCover = summary.mock.lastCall![0];
    s.interaction!.onOverlayCoveredChange!(true); tree = s.render();
    beforeCover.onExpand!(); beforeCover.onClose(); tree = s.render();
    expect(sheet().props.expanded).toBe(false);
    expect(sheet().props.selected).toBe(true);
    expect(native.back.at(-1)!()).toBe(false);
    s.interaction!.onOverlayCoveredChange!(false); tree = s.render();
    const beforeInactive = summary.mock.lastCall![0];
    s.update({ active: false }); beforeInactive.onExpand!(); beforeInactive.onDetail(); beforeInactive.onClose();
    tree = s.render();
    expect(sheet().props.active).toBe(false);
    expect(sheet().props.selected).toBe(false);
  });
});
