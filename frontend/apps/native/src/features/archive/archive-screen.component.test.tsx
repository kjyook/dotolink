import { FeedbackModal, FeedbackPanel } from '../../components/ui/feedback-modal';
import { imageTestPhotos } from '../auth/place-images-test-fixtures';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AccessibilityInfo, RefreshControl, ScrollView, StyleSheet } from 'react-native';
import { createNativeArchiveFilterLayout } from './archive-layout';

const hooks = vi.hoisted(() => {
  interface EffectSlot {
    cleanup?: () => void;
    deps?: readonly unknown[];
  }
  const runtime = {
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    refIndex: 0,
    refSlots: [] as Array<{ current: unknown }>,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.refIndex = 0;
      runtime.stateIndex = 0;
    },
    reset() {
      for (const effect of runtime.effectSlots) effect.cleanup?.();
      runtime.effectSlots = [];
      runtime.refSlots = [];
      runtime.stateSlots = [];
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
      if (unchanged) return;
      previous?.cleanup?.();
      const cleanup = effect();
      runtime.effectSlots[index] = {
        cleanup: typeof cleanup === 'function' ? cleanup : undefined,
        deps,
      };
    },
    useRef<T>(value: T) {
      const index = runtime.refIndex++;
      runtime.refSlots[index] ??= { current: value };
      return runtime.refSlots[index] as { current: T };
    },
    useState<T>(value: T | (() => T)) {
      const index = runtime.stateIndex++;
      if (!(index in runtime.stateSlots)) {
        runtime.stateSlots[index] = typeof value === 'function' ? (value as () => T)() : value;
      }
      const setValue = (nextValue: T | ((previous: T) => T)) => {
        const previous = runtime.stateSlots[index] as T;
        runtime.stateSlots[index] =
          typeof nextValue === 'function' ? (nextValue as (current: T) => T)(previous) : nextValue;
      };
      return [runtime.stateSlots[index] as T, setValue] as const;
    },
    useSyncExternalStore(_subscribe: unknown, snapshot: () => unknown) {
      return snapshot();
    },
  };
  return runtime;
});

const nativeHarness = vi.hoisted(() => ({
  fontScale: 2,
  findNodeHandle: vi.fn(() => 91),
  focus: vi.fn(),
}));

vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  ...hooks,
  useLayoutEffect: hooks.useEffect,
}));

vi.mock('react-native', () => ({
  ActivityIndicator: 'activity',
  AppState: {currentState: 'active', addEventListener: () => ({remove: () => undefined})},
  AccessibilityInfo: { setAccessibilityFocus: nativeHarness.focus },
  FlatList: 'flat-list',
  Image: 'image',
  Text: 'native-text',
  InteractionManager: {
    runAfterInteractions: (task: () => void) => {
      task();
      return { cancel: vi.fn() };
    },
  },
  Modal: 'modal',
  Platform: { OS: 'ios' },
  Pressable: 'button',
  RefreshControl: 'refresh-control',
  ScrollView: 'scroll',
  StyleSheet: {
    create: (styles: unknown) => styles,
    flatten: (styles: unknown) =>
      (Array.isArray(styles) ? styles : [styles]).reduce(
        (result, value) => ({ ...result, ...(value ?? {}) }),
        {},
      ),
  },
  TextInput: 'text-input',
  View: 'view',
  findNodeHandle: nativeHarness.findNodeHandle,
  useWindowDimensions: () => ({ fontScale: nativeHarness.fontScale, height: 844, scale: 3, width: 390 }),
}));

vi.mock('expo-image', () => ({ Image: 'svg-asset' }));
vi.mock('react-native-svg', () => ({ default: 'svg', Circle: 'circle', Path: 'path' }));
const photoAuth = vi.hoisted(() => ({current: null as any}));
vi.mock('../auth/auth-provider', () => ({useOptionalNativeAuthForPlaceImages: () => photoAuth.current}));
vi.mock('../../components/ui/loading-skeleton', () => ({SkeletonBlock: 'skeleton-block', useSkeletonMotion: () => 0}));
import {SavedPlaceImagesQuery} from '../auth/saved-place-images-query';
import {NativeSharedEnrichmentClient} from '../auth/shared-enrichment-client';
import {ContentImage} from '../../components/ui/content-image';


vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 47 }),
}));

import type { ArchiveScreenProps } from './archive-screen';
import type { SavedPlaceLibraryItem } from '@pinpop/shared/saved-place-library-ux';

import {
  ArchiveCard,
  ArchiveFrozenMutationRecovery,
  ArchiveScreen,
  ArchiveScrollList,
  createNativeArchiveResponsiveMetrics,
  isNativeArchiveAppendEndzone,
  isNativeArchiveWholeEmpty,
} from './archive-screen';
import type {
  FrozenMutation,
  NativeArchiveListController,
  NativeArchiveState,
} from './archive-controller';
import { ArchiveSkeleton } from './archive-skeleton';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { Text as SharedText } from '../../components/ui/text';
import { countOf, shownStrings, untranslated } from '../saved-place-card-detail/english-mode.test-support';
import { englishCopy } from './copy.en';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function findElements(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
  const found: TestElement[] = [];
  const visit = (node: unknown): void => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isElement(node)) return;
    if (predicate(node)) found.push(node);
    visit(node.props.children);
  };
  visit(root);
  return found;
}

function remoteImageUrl(element: TestElement): unknown {
  return (element.props.source as { readonly uri?: unknown } | undefined)?.uri;
}

const CARD: SavedPlaceLibraryItem = {
  cardId: '19500000-0000-4000-8000-000000000001',
  displayName: '성수 테스트 카페',
  region: { status: 'AVAILABLE', code: 'SEOUL', label: '서울', reason: null },
  address: { displayLabel: '서울 성동구 성수동', road: '서울 성동구 성수동', lot: null },
  category: { displayLabel: '카페', name: '카페', groupCode: 'CE7', groupName: '카페' },
  lastSavedAt: '2026-09-13T00:00:00Z',
  thumbnail: null,
  libraryCategory: 'CAFE',
  displayCategoryLabel: '카페',
  displayKeywords: ['디저트'],
  executionStatus: 'PENDING',
  visitCount: 0,
  lastVisitedAt: null,
  nextPlannedForDate: null,
  favorite: false,
  keywordCount: 1,
  hasAdditionalKeywords: false,
  revision: 3,
};

const MUTATIONS: readonly FrozenMutation[] = [
  {
    action: 'favorite',
    cardId: CARD.cardId,
    displayName: CARD.displayName,
    favorite: true,
    idempotencyKey: '19500000-0000-4000-8000-000000000002',
    revision: CARD.revision,
  },
];

function textContent(root: unknown): string {
  if (typeof root === 'string') return root;
  if (Array.isArray(root)) return root.map(textContent).join('');
  return isElement(root) ? textContent(root.props.children) : '';
}

describe('Native ArchiveScreen components', () => {
  beforeEach(() => {
    hooks.reset();
    nativeHarness.fontScale = 2;
    vi.clearAllMocks();
  });

  afterEach(() => vi.unstubAllEnvs());

  it('keeps sort, primary filters, search and management actions wired on the photo grid', () => {
    nativeHarness.fontScale = 1;
    let state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded', response: null, items: [CARD], append: 'end', sheet: null,
      keywords: 'idle', pendingCardIds: [], frozenMutations: [], authRecoveries: [],
      notice: null, scrollOffset: 300, invalidated: false,
    };
    const controller = {
      clearNotice: vi.fn(), setScrollOffset: vi.fn(), setVisible: vi.fn(),
      snapshot: () => state, subscribe: vi.fn(() => vi.fn()),
      openSheet: vi.fn((sheet) => { state = { ...state, sheet }; }),
      closeSheet: vi.fn(() => { state = { ...state, sheet: null }; }),
      setQuery: vi.fn((query) => { state = { ...state, query, scrollOffset: 0 }; }),
      openKeywords: vi.fn(), remove: vi.fn(),
    } as unknown as NativeArchiveListController;
    const render = () => {
      hooks.beginRender();
      return ArchiveScreen({ authMode: 'authenticated', controller, onLogin: vi.fn(),
        onPolicy: vi.fn(), onTutorial: vi.fn(), onOpenCardDetail: vi.fn() });
    };
    const press = (tree: unknown, label: string) => {
      const control = findElements(tree, element => element.props.accessibilityLabel === label ||
        element.type === 'button' && textContent(element) === label)[0]!;
      (control.props.onPress as (event: unknown) => void)({ currentTarget: 1 });
    };
    let tree = render();
    const grid = findElements(tree, element => element.type === ArchiveScrollList)[0]!;
    expect(grid.props.numColumns).toBe(2);
    const filterStrip = findElements(tree, element => element.props.testID === 'archive-primary-filters')[0]!;
    expect(filterStrip.props.contentContainerStyle).toEqual({ columnGap: 18, paddingHorizontal: 14 });
    const popup = findElements(filterStrip, element =>
      element.props.accessibilityRole === 'button' && textContent(element) === '팝업')[0]!;
    expect(StyleSheet.flatten(popup.props.style)).toMatchObject({ width: 52, height: 44 });
    expect(textContent(tree)).not.toMatch(/실행 대기|이번 주|방문한 곳/);
    press(tree, '정렬');
    expect(state.sheet).toEqual({ kind: 'sort' });
    press(render(), '장소 이름순');
    expect(state.query.sort).toBe('NAME');
    expect(state.sheet).toBeNull();
    expect(textContent(render())).toContain('이름순');
    for (const [label, primary] of [['찜', 'FAVORITE'], ['카페', 'CAFE'], ['맛집', 'FOOD'], ['전체', 'ALL']]) {
      press(render(), label!);
      expect(state.query).toMatchObject({ primary, sort: 'NAME' });
    }
    const input = () => findElements(render(), element => element.type === 'text-input')[0]!;
    (input().props.onChangeText as (text: string) => void)('성수');
    (input().props.onSubmitEditing as () => void)();
    expect(state.query).toEqual({ q: '성수', primary: 'ALL', execution: 'ALL', sort: 'NAME' });
    press(render(), '검색 지우기');
    expect(state.query.q).toBeNull();
    controller.openSheet({ kind: 'more', cardId: CARD.cardId });
    press(render(), '전체 키워드 보기');
    expect(controller.openKeywords).toHaveBeenCalledWith(CARD.cardId);
    press(render(), '보관함에서 삭제');
    expect(state.sheet).toEqual({ kind: 'delete', cardId: CARD.cardId });
    const confirm = findElements(render(), element => element.props.label === '삭제')[0]!;
    (confirm.props.onPress as () => void)();
    expect(controller.remove).toHaveBeenCalledWith(CARD);
  });

  it('exposes one 52pt icon-only import action and hides it behind overlays', async () => {
    const state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded', response: null, items: [CARD], append: 'end', sheet: null,
      keywords: 'idle', pendingCardIds: [], frozenMutations: [], authRecoveries: [],
      notice: null, scrollOffset: 0, invalidated: false,
    };
    const controller = {
      snapshot: () => state, subscribe: () => () => undefined,
      setVisible: vi.fn(), setScrollOffset: vi.fn(),
    } as unknown as NativeArchiveListController;
    const onPress = vi.fn();
    const buttonRef = { current: null };
    const render = (blocked: boolean, visible = true) => {
      hooks.beginRender();
      return ArchiveScreen({
        authMode: 'authenticated', controller, visible, onLogin: vi.fn(), onPolicy: vi.fn(),
        onTutorial: vi.fn(), onOpenCardDetail: vi.fn(),
        importAction: { blocked, buttonRef, onPress },
      });
    };
    const actions = (tree: unknown) =>
      findElements(tree, (element) => element.props.accessibilityLabel === '장소 가져오기');

    const visible = actions(render(false));
    expect(visible).toHaveLength(1);
    const button = visible[0]!;
    expect(button.props.accessibilityRole).toBe('button');
    expect(button.props.ref).toBe(buttonRef);
    expect(textContent(button)).toBe('');
    const style = button.props.style as (state: { pressed: boolean }) => unknown;
    expect(StyleSheet.flatten(style({ pressed: false }) as Parameters<typeof StyleSheet.flatten>[0]))
      .toMatchObject({ width: 52, height: 52, right: 16, bottom: 8 });
    const icon = findElements(button, (element) => element.type === 'svg-asset')[0]!;
    expect(icon.props).toMatchObject({ accessible: false, style: { width: 24, height: 24 } });
    const { readFileSync } = await import('node:fs');
    const svg = readFileSync(new URL('../../../assets/naver-bookmark-import/download.svg', import.meta.url), 'utf8');
    expect(svg.match(/stroke="white"/g)).toHaveLength(3);
    const list = findElements(render(false), (element) => element.type === ArchiveScrollList)[0]!;
    expect(StyleSheet.flatten(list.props.contentContainerStyle as Parameters<typeof StyleSheet.flatten>[0]))
      .toMatchObject({ paddingBottom: 88 });
    (button.props.onPress as () => void)();
    expect(onPress).toHaveBeenCalledOnce();
    expect(actions(render(true))).toHaveLength(0);
    expect(actions(render(false, false))).toHaveLength(0);
  });

  it('uses one injected batch with owner/generation/visibility and keeps missing injection on local fallback', () => {
    const state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      imageGeneration: 4,
      response: null,
      items: [CARD],
      append: 'end',
      sheet: null,
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const controller = {
      snapshot: () => state,
      subscribe: vi.fn(() => vi.fn()),
      principalEpoch: 7,
      setVisible: vi.fn(),
      setScrollOffset: vi.fn(),
    } as unknown as NativeArchiveListController;
    const photo = imageTestPhotos()[0]!;
    const injected = vi.fn<NonNullable<ArchiveScreenProps['renderPlaceImages']>>((options) =>
      options.children(options.cardIds.includes(CARD.cardId) ? {
        [CARD.cardId]: { cardId: CARD.cardId, status: 'READY', images: [photo] },
      } : {}),
    );
    const render = (renderer?: ArchiveScreenProps['renderPlaceImages'], visible = true) => {
      hooks.beginRender();
      return ArchiveScreen({
        authMode: 'authenticated',
        controller,
        visible,
        renderPlaceImages: renderer,
        onLogin: vi.fn(),
        onPolicy: vi.fn(),
        onTutorial: vi.fn(),
        onOpenCardDetail: vi.fn(),
      });
    };
    const selectedCard = (tree: unknown) => {
      const list = findElements(tree, (element) => element.type === ArchiveScrollList)[0]!;
      return (list.props.renderItem as (input: { item: SavedPlaceLibraryItem }) => TestElement)({
        item: CARD,
      }).props;
    };
    const selectedPhoto = (tree: unknown) => selectedCard(tree).placeImage;
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '0');
    expect(selectedPhoto(render(injected))).toBeUndefined();
    expect(injected).not.toHaveBeenCalled();
    vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED', '1');
    expect(selectedPhoto(render())).toBeNull();
    expect(selectedPhoto(render(injected))).toEqual(photo);
    expect(injected).toHaveBeenCalledTimes(1);
    expect(injected.mock.calls[0]![0]).toMatchObject({
      cardIds: [CARD.cardId],
      generation: 4,
      ownerEpoch: 7,
      active: true,
    });
    const loadingPhotos: NonNullable<ArchiveScreenProps['renderPlaceImages']> = options =>
      options.children({}, undefined, {loadingCardIds: [CARD.cardId]});
    expect(selectedCard(render(loadingPhotos))).toMatchObject({placeImage: null, placeImagePending: true});
    expect(selectedCard(render(injected))).toMatchObject({placeImage: photo, placeImagePending: false});
    render(injected, false);
    expect(injected.mock.calls.at(-1)![0].active).toBe(false);
    Object.assign(state, { phase: 'loading', imageGeneration: 5 });
    expect(selectedCard(render(injected))).toMatchObject({ placeImage: photo, placeImagePending: false });
    expect(injected.mock.calls.at(-1)![0]).toMatchObject({ cardIds: [CARD.cardId], generation: 5 });
    expect(selectedCard(render(loadingPhotos))).toMatchObject({ placeImage: null, placeImagePending: true });
    Object.assign(state, { phase: 'error' });
    expect(selectedPhoto(render(injected))).toEqual(photo);
    Object.assign(state, { phase: 'loading', items: [] });
    render(injected);
    expect(injected.mock.calls.at(-1)![0].cardIds).toEqual([]);
  });

  it('keeps an orphaned frozen mutation visible and retries that exact card explicitly', () => {
    const onRetry = vi.fn();
    const attempts = Array.from({ length: 12 }, (_, index) => ({
      ...MUTATIONS[0]!,
      cardId: `19500000-0000-4000-8000-${String(index).padStart(12, '0')}`,
      displayName: `복구 장소 ${index + 1}`,
    }));
    const tree = ArchiveFrozenMutationRecovery({
      attempts,
      pendingCardIds: [],
      onRetry,
    });
    expect(textContent(tree)).toContain('복구 장소 12의 찜 변경 결과를 확인하지 못했어요.');
    expect(StyleSheet.flatten(tree!.props.style)).toMatchObject({ maxHeight: 196 });
    expect(findElements(tree, (element) => element.type === ScrollView)).toHaveLength(1);
    const retry = findElements(tree, (element) => element.props.label === '결과 다시 확인')[0];
    expect(retry).toBeDefined();
    (retry!.props.onPress as () => void)();
    expect(onRetry).toHaveBeenCalledWith(attempts[0]!.cardId);
  });

  it('delays short-query guidance for one second, shows it on submit, and cancels stale hints', () => {
    vi.useFakeTimers();
    try {
      const state: NativeArchiveState = {
        query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
        phase: 'loaded',
        response: null,
        items: [CARD],
        append: 'end',
        sheet: null,
        keywords: 'idle',
        pendingCardIds: [],
        frozenMutations: [],
        authRecoveries: [],
        notice: null,
        scrollOffset: 0,
        invalidated: false,
      };
      const setQuery = vi.fn();
      const controller = {
        snapshot: () => state,
        subscribe: vi.fn(() => vi.fn()),
        setQuery,
        setVisible: vi.fn(),
        setScrollOffset: vi.fn(),
      } as unknown as NativeArchiveListController;
      const render = () => {
        hooks.beginRender();
        return ArchiveScreen({
          authMode: 'authenticated',
          controller,
          onLogin: vi.fn(),
          onPolicy: vi.fn(),
          onTutorial: vi.fn(),
          onOpenCardDetail: vi.fn(),
        });
      };
      const input = (tree: unknown) => findElements(tree, (n) => n.type === 'text-input')[0]!;
      let tree = render();
      (input(tree).props.onChangeText as (text: string) => void)('서');
      tree = render();
      expect(textContent(tree)).not.toContain('두 글자 이상 입력해주세요.');
      vi.advanceTimersByTime(999);
      tree = render();
      expect(textContent(tree)).not.toContain('두 글자 이상 입력해주세요.');
      vi.advanceTimersByTime(1);
      tree = render();
      expect(textContent(tree)).toContain('두 글자 이상 입력해주세요.');
      expect(setQuery).not.toHaveBeenCalled();
      (input(tree).props.onChangeText as (text: string) => void)('성');
      tree = render();
      expect(textContent(tree)).not.toContain('두 글자 이상 입력해주세요.');
      (input(tree).props.onSubmitEditing as () => void)();
      tree = render();
      expect(textContent(tree)).toContain('두 글자 이상 입력해주세요.');
      (input(tree).props.onChangeText as (text: string) => void)('성수');
      tree = render();
      expect(textContent(tree)).not.toContain('두 글자 이상 입력해주세요.');
      vi.advanceTimersByTime(1_000);
      tree = render();
      expect(textContent(tree)).not.toContain('두 글자 이상 입력해주세요.');
      expect(setQuery).toHaveBeenCalledWith(expect.objectContaining({ q: '성수' }));
    } finally {
      hooks.reset();
      vi.useRealTimers();
    }
  });

  it('labels an empty keyword result without implying ongoing collection', () => {
    const controller = { snapshot: () => ({ pendingCardIds: [], frozenMutations: [] }) } as unknown as NativeArchiveListController;
    const tree = ArchiveCard({ controller, item: { ...CARD, displayKeywords: [], keywordCount: 0 },
      onOpen: vi.fn(), onOpenSheet: vi.fn(), responsiveMetrics: createNativeArchiveResponsiveMetrics(1) });
    expect(textContent(tree)).toContain('키워드 없음');
    expect(textContent(tree)).not.toContain('준비 중');
  });

  it('keeps the optimistic heart visible without a spinner while saving', () => {
    const controller = {
      snapshot: () => ({
        pendingCardIds: [CARD.cardId],
        frozenMutations: [],
        optimisticFavorites: { [CARD.cardId]: true },
      }),
    } as unknown as NativeArchiveListController;
    const tree = ArchiveCard({
      controller,
      item: CARD,
      onOpen: vi.fn(),
      onOpenSheet: vi.fn(),
      responsiveMetrics: createNativeArchiveResponsiveMetrics(1),
    });
    const heart = findElements(
      tree,
      (element) => element.props.accessibilityLabel === `${CARD.displayName} 찜 해제`,
    )[0]!;
    expect(heart.props.accessibilityState).toMatchObject({ selected: true, disabled: true });
    expect(findElements(heart, (element) => element.type === 'activity')).toHaveLength(0);
    expect(findElements(heart, (element) => element.props.name === 'heartSelected')).toHaveLength(
      1,
    );
  });

  it('keeps detail, favorite, and more as sibling accessibility actions', () => {
    const onOpen = vi.fn();
    const onOpenSheet = vi.fn();
    const favorite = vi.fn();
    const controller = {
      favorite,
      retryFrozenFavorite: vi.fn(),
      snapshot: vi.fn(() => ({ pendingCardIds: [], frozenMutations: [] })),
    } as unknown as NativeArchiveListController;
    const item = {
      ...CARD,
      thumbnail: { kind: 'SOURCE_PREVIEW' as const, url: 'https://cdn.example.test/archive.jpg' },
    };
    const tree = ArchiveCard({
      controller,
      item,
      onOpen,
      onOpenSheet,
      responsiveMetrics: createNativeArchiveResponsiveMetrics(1),
    });

    expect(tree.type).toBe('view');
    const detail = findElements(
      tree,
      (element) =>
        element.props.accessibilityLabel ===
        `${CARD.displayName}, ${CARD.address.displayLabel} 상세 보기`,
    )[0]!;
    const heart = findElements(
      tree,
      (element) => element.props.accessibilityLabel === `${CARD.displayName} 찜`,
    )[0]!;
    const more = findElements(
      tree,
      (element) => element.props.accessibilityLabel === `${CARD.displayName} 더보기`,
    )[0]!;
    expect(findElements(detail, (element) => element.type === 'button')).toEqual([detail]);
    expect(heart.props.accessibilityRole).toBe('button');
    expect(more.props.accessibilityRole).toBe('button');

    (detail.props.onPress as () => void)();
    (heart.props.onPress as () => void)();
    const event = { currentTarget: { kind: 'more' } };
    (more.props.onPress as (event: unknown) => void)(event);
    expect(onOpen).toHaveBeenCalledWith(expect.objectContaining({ cardId: CARD.cardId }));
    expect(favorite).toHaveBeenCalledWith(item);
    expect(onOpenSheet).toHaveBeenCalledWith({ kind: 'more', cardId: CARD.cardId }, event);
  });

  it('passes the owner-private preview alongside a place photo and replacement source URL', () => {
    const preview = 'https://cdn.example.test/private-preview.jpg';
    const photo = imageTestPhotos()[0]!;
    const failed = vi.fn();
    const controller = { snapshot: () => ({ pendingCardIds: [], frozenMutations: [] }) } as unknown as NativeArchiveListController;
    const renderCard = (placeImage?: typeof photo | null, url = preview, placeImagePending = false) => {
      hooks.beginRender();
      return ArchiveCard({
        controller, item: {...CARD, thumbnail: {kind: 'SOURCE_PREVIEW', url}},
        placeImage, placeImagePending, onImageDecodeFailure: failed,
        onOpen: vi.fn(), onOpenSheet: vi.fn(),
        responsiveMetrics: createNativeArchiveResponsiveMetrics(1),
      });
    };
    const image = (tree: unknown) => findElements(tree, node => typeof node.props.fallbackUri === 'string')[0]!;
    expect(image(renderCard()).props).toMatchObject({uri: null, fallbackUri: preview});
    expect(image(renderCard(null)).props).toMatchObject({uri: null, fallbackUri: preview});
    expect(image(renderCard(null, preview, true)).props).toMatchObject({uri: null, pending: true, fallbackMode: 'on-error'});
    const shown = image(renderCard(photo));
    expect(shown.props).toMatchObject({uri: photo.url, fallbackUri: preview, pending: false, fallbackMode: 'on-error'});
    (shown.props.onError as () => void)();
    expect(failed).toHaveBeenCalledOnce();
    expect(image(renderCard(null, preview + '?replacement')).props.fallbackUri).toBe(preview + '?replacement');
  });

  it('replaces initial loading with cards and keeps existing cards during append loading', () => {
    let state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loading',
      response: null,
      items: [],
      append: 'idle',
      sheet: null,
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const controller = {
      clearNotice: vi.fn(),
      subscribe: vi.fn(() => vi.fn()),
      snapshot: () => state,
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
    } as unknown as NativeArchiveListController;
    const render = () => {
      hooks.beginRender();
      return ArchiveScreen({
        authMode: 'authenticated',
        controller,
        onLogin: vi.fn(),
        onPolicy: vi.fn(),
        onTutorial: vi.fn(),
        onOpenCardDetail: vi.fn(),
      });
    };
    const loading = render();
    expect(findElements(loading, (node) => node.type === ArchiveSkeleton)).toHaveLength(1);
    expect(findElements(loading, (node) => node.type === 'activity')).toHaveLength(0);
    state = { ...state, phase: 'idle' };
    expect(findElements(render(), (node) => node.type === ArchiveSkeleton)).toHaveLength(1);
    state = { ...state, phase: 'loaded', items: [CARD], append: 'loading' };
    const loaded = render();
    expect(findElements(loaded, (node) => node.type === ArchiveSkeleton)).toHaveLength(0);
    const list = findElements(loaded, (node) => node.type === ArchiveScrollList)[0]!;
    expect(list.props.data).toEqual([CARD]);
    const refresh = vi.fn(); controller.refresh = refresh;
    expect(list.props.refreshing).toBe(false);
    (list.props.onRefresh as () => void)(); expect(refresh).toHaveBeenCalledOnce();
    state = { ...state, phase: 'loading', append: 'idle' };
    expect(findElements(render(), (node) => node.type === ArchiveScrollList)[0]!.props.refreshing).toBe(true);
    expect(list.props.ListFooterComponent).toMatchObject({
      type: ArchiveSkeleton,
      props: { append: true },
    });
  });

  it('keeps the modal header fixed, scrolls a long body, and honors the device bottom inset', () => {
    const state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: null,
      items: [CARD],
      append: 'end',
      sheet: { kind: 'keywords', cardId: CARD.cardId },
      keywords: {
        schemaVersion: 'pinpop-saved-place-library-keywords.v1',
        cardId: CARD.cardId,
        keywords: Array.from({ length: 80 }, (_, index) => `키워드-${index}`),
        totalCount: 80,
      },
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const controller = {
      clearNotice: vi.fn(),
      subscribe: vi.fn(() => vi.fn()),
      snapshot: vi.fn(() => state),
      closeSheet: vi.fn(),
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
    } as unknown as NativeArchiveListController;

    hooks.beginRender();
    const tree = ArchiveScreen({
      authMode: 'authenticated',
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail: vi.fn(),
    });
    const sheet = findElements(
      tree,
      (element) => element.props.accessibilityViewIsModal === true,
    )[0];
    expect(sheet).toBeDefined();
    expect(StyleSheet.flatten(sheet!.props.style)).toMatchObject({
      maxHeight: '78%',
      paddingBottom: 34,
    });
    const children = sheet!.props.children as unknown[];
    const scrollIndex = children.findIndex(
      (child) => isElement(child) && child.type === ScrollView,
    );
    expect(scrollIndex).toBeGreaterThan(1);
    expect(textContent(children[scrollIndex - 1])).toContain('전체 키워드');
    expect(textContent(children[scrollIndex])).toContain('키워드-79');
  });

  it('keeps the modal backdrop sibling to independently accessible sheet controls', () => {
    const state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: null,
      items: [CARD],
      append: 'end',
      sheet: { kind: 'more', cardId: CARD.cardId },
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const controller = {
      clearNotice: vi.fn(),
      closeSheet: vi.fn(),
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
      snapshot: vi.fn(() => state),
      subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    hooks.beginRender();
    const tree = ArchiveScreen({
      authMode: 'authenticated',
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail: vi.fn(),
    });
    const modal = findElements(tree, (element) => element.type === FeedbackModal)[0]!;
    const modalRoot = (
      Array.isArray(modal.props.children) ? modal.props.children[0] : modal.props.children
    ) as TestElement;
    const modalChildren = modalRoot.props.children as unknown[];
    const backdrop = modalChildren.find(
      (child) => isElement(child) && child.props.accessible === false,
    ) as TestElement;
    const sheet = modalChildren.find(
      (child) => isElement(child) && child.props.accessibilityViewIsModal === true,
    ) as TestElement;
    expect(modalRoot.type).toBe('view');
    expect(backdrop.type).toBe('button');
    expect(findElements(backdrop, (element) => element.type === 'button')).toEqual([backdrop]);
    expect(sheet.type).toBe(FeedbackPanel);
    for (const label of ['닫기', '전체 키워드 보기', '보관함에서 삭제']) {
      expect(
        findElements(sheet, (element) => element.props.accessibilityLabel === label)[0]?.props
          .accessibilityRole,
      ).toBe('button');
    }
  });

  it('shows tutorial only for a genuine unfiltered empty library', () => {
    const state = {
      phase: 'loaded' as const,
      response: { library: { activeTotal: 0 } } as NativeArchiveState['response'],
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' } as const,
    };
    expect(isNativeArchiveWholeEmpty(state)).toBe(true);
    expect(isNativeArchiveWholeEmpty({ ...state, response: null })).toBe(false);
    for (const query of [
      { q: '성수', primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      { q: null, primary: 'FAVORITE', execution: 'ALL', sort: 'RECENT' },
      { q: null, primary: 'ALL', execution: 'VISITED', sort: 'RECENT' },
    ] as const) {
      expect(isNativeArchiveWholeEmpty({ ...state, query })).toBe(false);
    }
  });

  it('renders the preserved typed auth action instead of a generic list retry', () => {
    const state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'error',
      response: null,
      items: [],
      append: 'idle',
      sheet: null,
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [
        {
          key: 'initial',
          projection: {
            result: 'retryable',
            cleanup: 'none',
            action: 'confirm-session',
            retryNotBeforeEpochMs: null,
          },
          target: {
            kind: 'initial',
            query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
            retain: false,
          },
        },
      ],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const activateAuthRecovery = vi.fn();
    const controller = {
      activateAuthRecovery,
      clearNotice: vi.fn(),
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
      snapshot: vi.fn(() => state),
      subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    hooks.beginRender();
    const tree = ArchiveScreen({
      authMode: 'authenticated',
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail: vi.fn(),
    });
    const panel = findElements(
      tree,
      (element) =>
        typeof element.type === 'function' && element.type.name === 'ArchiveAuthRecoveryPanel',
    )[0]!;
    const panelTree = (panel.type as (props: typeof panel.props) => TestElement)(panel.props);
    const confirm = findElements(panelTree, (element) => element.props.label === '세션 확인')[0]!;
    expect(textContent(panelTree)).toContain('세션 확인이 필요해요');
    expect(findElements(panelTree, (element) => element.type === ScrollView)).toHaveLength(1);
    (confirm.props.onPress as () => void)();
    expect(activateAuthRecovery).toHaveBeenCalledWith('initial');
  });

  it('restores stable list focus when authoritative refresh removes the open sheet card', () => {
    let state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: null,
      items: [CARD],
      append: 'end',
      sheet: { kind: 'more', cardId: CARD.cardId },
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const controller = {
      clearNotice: vi.fn(),
      closeSheet: vi.fn(),
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
      snapshot: vi.fn(() => state),
      subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    const props = {
      authMode: 'authenticated' as const,
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail: vi.fn(),
    };

    hooks.beginRender();
    ArchiveScreen(props);
    expect(nativeHarness.focus).not.toHaveBeenCalled();

    state = { ...state, items: [], sheet: null };
    hooks.beginRender();
    ArchiveScreen(props);

    expect(nativeHarness.findNodeHandle).toHaveBeenCalled();
    expect(nativeHarness.focus).toHaveBeenCalledWith(91);
  });

  it.each([false, true])('scrolls Archive filters at large text sizes when venue support is %s', (venueFilters) => {
    const state: NativeArchiveState = {
      venueFilters,
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: {
        library: { activeTotal: 0 },
        counts: { total: 0, pending: 0, thisWeek: 0, visited: 0 },
        page: { nextCursor: null },
      } as NativeArchiveState['response'],
      items: [],
      append: 'end',
      sheet: null,
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const controller = {
      clearNotice: vi.fn(),
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
      snapshot: vi.fn(() => state),
      subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    hooks.beginRender();
    const tree = ArchiveScreen({
      authMode: 'authenticated',
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail: vi.fn(),
    });
    const filters = findElements(
      tree,
      (element) => element.props.testID === 'archive-primary-filters',
    )[0]!;
    expect(filters.type).toBe(ScrollView);
    expect(filters.props.horizontal).toBe(true);
    expect(textContent(filters)).toBe(venueFilters ? '전체찜카페맛집전시팝업호텔여가' : '전체찜카페맛집전시팝업');
    expect(StyleSheet.flatten(filters.props.style)).toMatchObject({
      height: createNativeArchiveResponsiveMetrics(2).filterHeight,
    });
    const options = [['전시', 'EXHIBITION'], ['팝업', 'POPUP']] as const;
    const venues = [['호텔', 'HOTEL'], ['여가', 'LEISURE']] as const;
    for (const [label, primary] of venueFilters ? [...options, ...venues] : options) {
      const filter = findElements(filters, (element) =>
        element.props.accessibilityRole === 'button' && textContent(element) === label,
      )[0]!;
      (filter.props.onPress as () => void)();
      expect(controller.setQuery).toHaveBeenLastCalledWith({ ...state.query, primary });
    }
    const emptyScroll = findElements(
      tree,
      (element) =>
        element.type === ScrollView && textContent(element).includes('아직 저장한 장소가 없어요'),
    )[0]!;
    expect(emptyScroll.props.showsVerticalScrollIndicator).toBe(false);
  });

  it.each(['whole', 'search', 'filter'] as const)('refreshes the %s empty state and keeps its loading feedback visible', (kind) => {
    let state: NativeArchiveState = {
      query: { q: kind === 'search' ? '보강' : null, primary: kind === 'filter' ? 'CAFE' : 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: { library: { activeTotal: kind === 'whole' ? 0 : 1 }, counts: { total: 0, pending: 0, thisWeek: 0, visited: 0 }, page: { nextCursor: null } } as NativeArchiveState['response'],
      items: [], append: 'end', sheet: null, keywords: 'idle', pendingCardIds: [],
      frozenMutations: [], authRecoveries: [], notice: null, scrollOffset: 0, invalidated: false,
    };
    const refresh = vi.fn(() => { state = { ...state, phase: 'loading' }; });
    const retryInitial = vi.fn();
    const controller = { refresh, retryInitial, clearNotice: vi.fn(), setQuery: vi.fn(), setScrollOffset: vi.fn(), setVisible: vi.fn(),
      snapshot: () => state, subscribe: vi.fn(() => vi.fn()) } as unknown as NativeArchiveListController;
    const render = () => {
      hooks.beginRender();
      return ArchiveScreen({ authMode: 'authenticated', controller, onLogin: vi.fn(), onPolicy: vi.fn(), onTutorial: vi.fn(), onOpenCardDetail: vi.fn() });
    };
    const empty = findElements(render(), node => node.type === ScrollView && isElement(node.props.refreshControl))[0]!;
    expect(empty.props.alwaysBounceVertical).toBe(true);
    const control = empty.props.refreshControl as TestElement;
    expect(control.type).toBe(RefreshControl); expect(control.props.refreshing).toBe(false);
    (control.props.onRefresh as () => void)(); expect(refresh).toHaveBeenCalledOnce();
    const loading = render();
    const retained = findElements(loading, node => node.type === ScrollView && isElement(node.props.refreshControl))[0]!;
    expect((retained.props.refreshControl as TestElement).props.refreshing).toBe(true);
    expect(textContent(retained)).toBe(textContent(empty));
    expect(findElements(loading, node => node.type === ArchiveSkeleton)).toHaveLength(0);

    state = { ...state, phase: 'error' };
    const failed = render();
    expect(textContent(failed)).toContain(textContent(empty));
    expect(textContent(failed)).toContain('최신 보관함 정보를 확인하지 못했어요.');
    expect(textContent(failed)).not.toContain('보관함을 불러오지 못했어요');
    const retry = findElements(failed, node => node.props.label === '다시 시도')[0]!;
    (retry.props.onPress as () => void)();
    expect(retryInitial).toHaveBeenCalledOnce();
  });

  it('admits pagination at the exact 240dp endzone boundary only', () => {
    const metrics = (distanceFromEnd: number) => ({
      contentHeight: 1_000,
      scrollOffset: 1_000 - 600 - distanceFromEnd,
      viewportHeight: 600,
    });
    expect(isNativeArchiveAppendEndzone(metrics(241))).toBe(false);
    expect(isNativeArchiveAppendEndzone(metrics(240))).toBe(true);
    expect(isNativeArchiveAppendEndzone(metrics(0))).toBe(true);
  });

  it('admits a short first page with a cursor without requiring a scroll event', () => {
    const state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: {
        library: { activeTotal: 2 },
        counts: { total: 1, pending: 1, thisWeek: 0, visited: 0 },
        page: { nextCursor: 'opaque-next' },
      } as NativeArchiveState['response'],
      items: [CARD],
      append: 'idle',
      sheet: null,
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const append = vi.fn();
    const controller = {
      append,
      clearNotice: vi.fn(),
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
      snapshot: vi.fn(() => state),
      subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    hooks.beginRender();
    const tree = ArchiveScreen({
      authMode: 'authenticated',
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail: vi.fn(),
    });
    const list = findElements(tree, (element) => element.type === ArchiveScrollList)[0]!;

    (list.props.onLayout as (event: unknown) => void)({
      nativeEvent: { layout: { height: 600 } },
    });
    expect(append).not.toHaveBeenCalled();
    (list.props.onContentSizeChange as (width: number, height: number) => void)(390, 400);
    expect(append).toHaveBeenCalledOnce();
  });

  it('scrolls the mounted list to the top on venue rollback and ignores the former offset for pagination', () => {
    let state: NativeArchiveState = {
      query: {q: '서울 호텔', primary: 'HOTEL', execution: 'ALL', sort: 'NAME'},
      phase: 'loaded', response: null, venueFilters: true, items: [CARD], append: 'idle',
      sheet: null, keywords: 'idle', pendingCardIds: [], frozenMutations: [], authRecoveries: [],
      notice: null, scrollOffset: 850, invalidated: false,
    };
    const append = vi.fn();
    const controller = {
      append, clearNotice: vi.fn(), setQuery: vi.fn(), setScrollOffset: vi.fn(), setVisible: vi.fn(),
      snapshot: () => state, subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    const props = {authMode: 'authenticated' as const, controller, onLogin: vi.fn(),
      onPolicy: vi.fn(), onTutorial: vi.fn(), onOpenCardDetail: vi.fn()};
    const renderList = () => {
      hooks.beginRender();
      return findElements(ArchiveScreen(props), element => element.type === ArchiveScrollList)[0]!;
    };
    const before = renderList();
    const scrollToOffset = vi.fn();
    (before.props.listRef as {current: {scrollToOffset: typeof scrollToOffset}}).current = {scrollToOffset};
    (before.props.onLayout as (event: unknown) => void)({nativeEvent: {layout: {height: 600}}});
    expect(before.props.initialScrollOffset).toBe(850);

    state = {...state, venueFilters: false, query: {...state.query, primary: 'ALL'},
      scrollOffset: 0, scrollResetGeneration: 1};
    const after = renderList();
    expect(scrollToOffset).toHaveBeenCalledExactlyOnceWith({animated: false, offset: 0});
    expect(after.props.initialScrollOffset).toBe(0);
    (after.props.onContentSizeChange as (width: number, height: number) => void)(390, 1000);
    expect(append).not.toHaveBeenCalled();
    renderList();
    expect(scrollToOffset).toHaveBeenCalledOnce();
  });

  it('records scroll locally, saves settled/navigation positions, and resets a replacement query', () => {
    const state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: null,
      items: [CARD],
      append: 'end',
      sheet: null,
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 240,
      invalidated: false,
    };
    const setScrollOffset = vi.fn();
    const setQuery = vi.fn();
    const append = vi.fn();
    const onOpenCardDetail = vi.fn();
    const controller = {
      append,
      clearNotice: vi.fn(),
      setQuery,
      setScrollOffset,
      setVisible: vi.fn(),
      snapshot: vi.fn(() => state),
      subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    const props = {
      authMode: 'authenticated' as const,
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail,
    };
    const tree = ArchiveScreen(props);
    const list = findElements(tree, (element) => element.props.data === state.items)[0]!;
    const scrollEvent = (y: number) => ({
      nativeEvent: {
        contentOffset: { x: 0, y },
        contentSize: { height: 4_000, width: 390 },
        layoutMeasurement: { height: 600, width: 390 },
      },
    });
    const fire = (name: string, y: number) =>
      (list.props[name] as (event: unknown) => void)(scrollEvent(y));

    fire('onScroll', 360);
    fire('onScroll', 480);
    expect(setScrollOffset).not.toHaveBeenCalled();
    expect(list.props.contentOffset).toBeUndefined();
    expect(append).not.toHaveBeenCalled();

    fire('onScrollEndDrag', 500);
    expect(setScrollOffset).toHaveBeenLastCalledWith(500);
    fire('onScroll', 700);
    fire('onMomentumScrollEnd', 720);
    expect(setScrollOffset).toHaveBeenLastCalledWith(720);

    fire('onScroll', 800);
    const card = (list.props.renderItem as (input: unknown) => TestElement)({ item: CARD });
    (card.props.onOpen as (intent: unknown) => void)({ type: 'OPEN_CARD', cardId: CARD.cardId });
    expect(setScrollOffset).toHaveBeenLastCalledWith(800);
    expect(onOpenCardDetail).toHaveBeenCalledOnce();

    // Pagination stays active while scrolling, without a list-wide state update.
    fire('onScroll', 3_200);
    expect(append).toHaveBeenCalledOnce();
    expect(setScrollOffset).toHaveBeenLastCalledWith(800);
    hooks.beginRender();
    ArchiveScreen({ ...props, visible: false });
    expect(setScrollOffset).toHaveBeenLastCalledWith(3_200);

    const cafeFilter = findElements(
      tree,
      (element) => element.type === 'button' && textContent(element) === '카페',
    )[0]!;
    (cafeFilter.props.onPress as () => void)();
    expect(setQuery).toHaveBeenCalledWith({ ...state.query, primary: 'CAFE' });
    hooks.reset();
    expect(setScrollOffset).toHaveBeenLastCalledWith(0);
  });

  it('restores only on list mount, not when a retained list receives newer offsets', () => {
    const props = { data: [CARD], renderItem: () => null, listRef: { current: null } };
    const first = ArchiveScrollList({ ...props, initialScrollOffset: 240 });
    expect(first.props.contentOffset).toEqual({ x: 0, y: 240 });

    hooks.beginRender();
    const whileScrolling = ArchiveScrollList({ ...props, initialScrollOffset: 900 });
    expect(whileScrolling.props.contentOffset).toBe(first.props.contentOffset);

    // A remount after a route change uses the latest retained position.
    hooks.reset();
    const remounted = ArchiveScrollList({ ...props, initialScrollOffset: 900 });
    expect(remounted.props.contentOffset).toEqual({ x: 0, y: 900 });

    // A replacement search/filter creates a new list with a zero position.
    hooks.reset();
    const replaced = ArchiveScrollList({ ...props, initialScrollOffset: 0 });
    expect(replaced.props.contentOffset).toEqual({ x: 0, y: 0 });
  });

  it('fits two photo cards at default text and a single accessible card at large text', () => {
    expect(createNativeArchiveResponsiveMetrics(1)).toMatchObject({
      columns: 2,
      cardWidth: 173,
      photoHeight: 184,
      cardCopyHeight: 48,
      cardHeight: 232,
      filterHeight: 44,
      largeText: false,
      searchHeight: 44,
      summaryHeight: 32,
      textLines: 1,
    });
    expect(createNativeArchiveResponsiveMetrics(2)).toMatchObject({
      columns: 1,
      cardCopyHeight: 80,
      cardWidth: 358,
      cardHeight: 400,
      filterHeight: 60,
      largeText: true,
      textLines: 2,
    });
    expect(createNativeArchiveResponsiveMetrics(1, 375)).toMatchObject({
      filterHeight: 44,
      columns: 2,
    });
    const narrow = createNativeArchiveResponsiveMetrics(1, 320);
    expect(narrow.columns).toBe(1);
    expect(narrow.cardWidth + 32).toBe(320);
    const tablet = createNativeArchiveResponsiveMetrics(1, 1024);
    expect(tablet.cardWidth * 2 + 12 + 32).toBe(480);
  });

  it('shows half of the next filter when the viewport overflows and fits every filter on a wide layout', () => {
    const count = 6;
    for (const { width, fontScale, nextIndex } of [
      { width: 320, fontScale: 1, nextIndex: 4 },
      { width: 375, fontScale: 1, nextIndex: 5 },
      { width: 402, fontScale: 1, nextIndex: 5 },
      { width: 390, fontScale: 2, nextIndex: 4 },
    ]) {
      const { paddingHorizontal, tabWidth, gap } = createNativeArchiveFilterLayout(fontScale, width, count);
      const nextTabCenter = paddingHorizontal + nextIndex * (tabWidth + gap) + tabWidth / 2;
      expect(nextTabCenter).toBeCloseTo(width);
      expect(tabWidth).toBeGreaterThanOrEqual(28 * fontScale + 8);
      expect(createNativeArchiveFilterLayout(fontScale, width, 8)).toEqual({paddingHorizontal, tabWidth, gap});
    }
    const wide = createNativeArchiveFilterLayout(1, 480, count);
    expect(2 * wide.paddingHorizontal + count * wide.tabWidth + (count - 1) * wide.gap).toBeLessThanOrEqual(480);
  });

  it('moves focus to a stable list target when deletion removes the sheet origin', () => {
    let state: NativeArchiveState = {
      query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
      phase: 'loaded',
      response: null,
      items: [CARD],
      append: 'end',
      sheet: { kind: 'delete', cardId: CARD.cardId },
      keywords: 'idle',
      pendingCardIds: [],
      frozenMutations: [],
      authRecoveries: [],
      notice: null,
      scrollOffset: 0,
      invalidated: false,
    };
    const controller = {
      clearNotice: vi.fn(),
      closeSheet: vi.fn(),
      setQuery: vi.fn(),
      setScrollOffset: vi.fn(),
      setVisible: vi.fn(),
      snapshot: vi.fn(() => state),
      subscribe: vi.fn(() => vi.fn()),
    } as unknown as NativeArchiveListController;
    const props = {
      authMode: 'authenticated' as const,
      controller,
      onLogin: vi.fn(),
      onPolicy: vi.fn(),
      onTutorial: vi.fn(),
      onOpenCardDetail: vi.fn(),
    };

    hooks.beginRender();
    const presenting = ArchiveScreen(props);
    const focusTarget = findElements(
      presenting,
      (element) => element.props.accessibilityLabel === '보관함 목록',
    )[0];
    expect(focusTarget).toBeDefined();
    (focusTarget!.props.ref as { current: unknown }).current = { kind: 'archive-list-focus' };

    state = {
      ...state,
      items: [{ ...CARD, cardId: '19500000-0000-4000-8000-000000000003' }],
      sheet: null,
      notice: { id: 1, tone: 'success', message: '보관함에서 삭제했어요.' },
    };
    hooks.beginRender();
    ArchiveScreen(props);

    expect(nativeHarness.findNodeHandle).toHaveBeenCalledWith({ kind: 'archive-list-focus' });
    expect(AccessibilityInfo.setAccessibilityFocus).toHaveBeenCalledWith(91);
  });
});

it.runIf(process.env.PINPOP_SHARED_ENRICHMENT_FLOW_INTEGRATION==='1')('renders actual Backend persisted-photo identity as the archive thumbnail while preserving private card fields',async()=>{
 const {readFileSync}=await import('node:fs');const {parseSharedReviewEnrichmentResponse}=await import('@pinpop/shared');const root=decodeURIComponent(new URL('../../../../../../',import.meta.url).pathname);const dir=root+'backend/build/shared-enrichment-flow/';const m=JSON.parse(readFileSync(dir+'manifest.json','utf8'));const response=parseSharedReviewEnrichmentResponse(new Uint8Array(readFileSync(dir+'ready-summary.json')),[m.cardId],'SUMMARY','https://api.example.test',m.dataEpoch);const image=response.items[0]!.images[0]!;const photo={...image,url:'data:image/webp;base64,'+globalThis.btoa(Array.from(new Uint8Array(readFileSync(dir+image.id+'.webp')),v=>String.fromCharCode(v)).join(''))};
 const item={...CARD,cardId:m.cardId};const controller={snapshot:()=>({pendingCardIds:[],frozenMutations:[],optimisticFavorites:{}})} as unknown as NativeArchiveListController;const tree=ArchiveCard({controller,item,placeImage:photo,onOpen:vi.fn(),onOpenSheet:vi.fn(),responsiveMetrics:createNativeArchiveResponsiveMetrics(1)});
 expect(findElements(tree,e=>e.type===ContentImage && e.props.uri===photo.url)).toHaveLength(1);expect(item.displayName).toBe(CARD.displayName);expect(item.favorite).toBe(CARD.favorite);
});


it('composes real Archive/query/client/image without source flash on cold, failed, warm and foreground reads', async () => {
  hooks.reset();
  vi.stubEnv('EXPO_PUBLIC_PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED', '1');
  const id = CARD.cardId;
  let resolveQuery: (value: any) => void = () => undefined;
  let resolveImage: (value: any) => void = () => undefined;
  const now = Date.parse('2026-10-25T00:00:00Z');
  const client = new NativeSharedEnrichmentClient({
    query: vi.fn(() => new Promise<any>(resolve => {resolveQuery = resolve;})),
    image: vi.fn(() => new Promise<any>(resolve => {resolveImage = resolve;})),
    refresh: vi.fn(async () => ({kind: 'transport' as const})),
  }, () => now);
  client.setScope('archive-owner');
  photoAuth.current = {sharedEnrichment: client, savedPlacePrincipalEpoch: 7, savedPlaceRuntimeActive: true,
    currentSavedPlacePrincipalEpoch: () => 7, state: {phase: 'authenticated', policyAcceptanceRequired: false}};
  const item = {...CARD, thumbnail: {kind: 'SOURCE_PREVIEW' as const, url: 'https://source.example.test/post.jpg'}};
  const state = {query: {q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT'}, phase: 'loaded',
    items: [item], response: null, append: 'end', sheet: null, keywords: 'idle', pendingCardIds: [], frozenMutations: [],
    authRecoveries: [], notice: null, scrollOffset: 0, invalidated: false};
  const controller = {snapshot: () => state, subscribe: () => () => undefined, principalEpoch: 7,
    setVisible: () => undefined, setScrollOffset: () => undefined} as unknown as NativeArchiveListController;
  const drain = async () => {for(let i=0;i<24;i++) await Promise.resolve();};
  const render = (renderedItem = item) => {
    hooks.beginRender();
    const tree = ArchiveScreen({controller, authMode: 'authenticated', visible: true,
      onLogin: vi.fn(), onPolicy: vi.fn(), onTutorial: vi.fn(), onOpenCardDetail: vi.fn(),
      renderPlaceImages: options => {
        let value: any = SavedPlaceImagesQuery(options);
        while (typeof value?.type === 'function') value = value.type(value.props);
        return value;
      }});
    const list = findElements(tree, e => e.type === ArchiveScrollList)[0]!;
    const card = (list.props.renderItem as any)({item: renderedItem});
    const photo = findElements(ArchiveCard(card.props), e => e.type === ContentImage)[0]!;
    return ContentImage(photo.props as any);
  };
  const assertNoSource = (tree: unknown) => expect(findElements(tree, e => e.type === 'image')
    .some(e => remoteImageUrl(e) === item.thumbnail.url)).toBe(false);
  try {
    assertNoSource(render());
    resolveQuery({kind: 'transport'}); await drain();
    const failedMetadata = render();
    assertNoSource(failedMetadata); // Failed metadata is unknown existence, never EMPTY.
    expect(findElements(failedMetadata, e => e.props.testID === 'content-image-retry')).toHaveLength(1);
    expect(findElements(failedMetadata, e => e.props.testID === 'content-image-unavailable')).toHaveLength(0);
    client.invalidate([id]); await drain();
    assertNoSource(render());
    const image = {id: '50000000-0000-4000-8000-000000000001',
      url: `https://api.example.test/api/v2/saved-place-cards/${id}/enrichment/images/50000000-0000-4000-8000-000000000001`,
      width: 640, height: 480, order: 0, label: '장소 사진 1', displayUntil: '2026-10-25T01:00:00Z'};
    const response = {schemaVersion: 'pinpop-shared-place-enrichment.v1', dataEpoch: '20000000-0000-4000-8000-000000000001',
      projection: 'SUMMARY', evaluatedAt: '2026-10-25T00:00:00Z', items: [{cardId: id,
      publicPlaceId: '30000000-0000-5000-8000-000000000001', algorithmVersion: 'shared-place-enrichment.v1',
      incarnationId: '40000000-0000-4000-8000-000000000001', generation: '1', publicationRevision: '1',
      cacheState: 'FRESH', textStatus: 'EMPTY', imageStatus: 'READY', textValidity: null,
      researchedAt: '2026-10-25T00:00:00Z', freshUntil: '2026-10-25T01:00:00Z', displayUntil: '2026-10-25T01:00:00Z',
      retryAfter: null, processingDeadline: null, images: [image]}]};
    resolveQuery({kind: 'success', value: response}); await drain();
    assertNoSource(render()); // Metadata ready; image bytes still pending.
    resolveImage({kind: 'success', value: 'file:///verified-enriched.webp'}); await drain();
    let tree = render(); assertNoSource(tree);
    const primary = findElements(tree, e => e.type === 'image')[0]!;
    expect(remoteImageUrl(primary)).toBe('file:///verified-enriched.webp');
    (primary.props.onLoad as () => void)(); tree = render(); assertNoSource(tree);
    expect((StyleSheet.flatten(findElements(tree, e => e.type === 'image')[0]!.props.style as any) as {opacity: number}).opacity).toBe(1);
    hooks.reset(); assertNoSource(render()); // Same owner warm re-entry.
    client.setForeground(false); assertNoSource(render());
    client.setForeground(true); await drain(); assertNoSource(render());
    resolveQuery({kind: 'success', value: response}); await drain(); assertNoSource(render());
    // Append changes demand without exposing the newly added card's source.
    const appended = {...item, cardId: '19500000-0000-4000-8000-000000000002'};
    state.items.push(appended);
    assertNoSource(render(appended)); await drain();
    assertNoSource(render(appended));
    const empty = {...response.items[0], cardId: appended.cardId, imageStatus: 'EMPTY', images: []};
    resolveQuery({kind: 'success', value: {...response, items: [empty]}}); await drain();
    expect(findElements(render(appended), e => e.type === 'image')
      .some(e => remoteImageUrl(e) === item.thumbnail.url)).toBe(true);
    // Replacing owner discards the previous accepted-empty fallback authority.
    client.setScope('replacement-owner');
    photoAuth.current = {...photoAuth.current, savedPlacePrincipalEpoch: 8,
      currentSavedPlacePrincipalEpoch: () => 8};
    assertNoSource(render(appended));
  } finally {
    hooks.reset(); client.setScope(null); photoAuth.current = null; vi.unstubAllEnvs();
  }
});

it('shows the first progressive photo before completion and keeps it through later Archive grid updates', async () => {
  hooks.reset(); vi.useFakeTimers();
  vi.setSystemTime(Date.parse('2026-10-25T00:00:00Z'));
  vi.stubEnv('EXPO_PUBLIC_PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED', '1');
  const {NativeArchiveListController: Controller} = await import('./archive-controller');
  const id = CARD.cardId, uri = 'file:///archive-idle-retained.webp';
  let revision = 0, completeList!: (value: any) => void;
  let completePhoto!: (value: {kind: 'success'; value: string}) => void;
  const image = vi.fn(async (_cardId: string, _photo: unknown, _signal: AbortSignal) =>
    new Promise<{kind: 'success'; value: string}>(resolve => {completePhoto = resolve;}));
  const page: any = {schemaVersion: 'pinpop-saved-place-library.v1',
    query: {category: 'ALL', execution: 'ALL', sort: 'RECENT', favoriteOnly: false,
      timeZone: 'Asia/Seoul', weekStart: '2026-10-19', weekEndExclusive: '2026-10-26'},
    library: {activeTotal: 1}, counts: {total: 1, pending: 1, thisWeek: 0, visited: 0},
    items: [CARD], page: {limit: 20, nextCursor: null}};
  const list = vi.fn().mockResolvedValueOnce({kind: 'success', value: page})
    .mockImplementation(() => new Promise(resolve => {completeList = resolve;}));
  const controller = new Controller(7, {list, keywords: vi.fn(), favorite: vi.fn(), remove: vi.fn(),
    recoverAuth: vi.fn(), confirmSession: vi.fn(), requestAuthHandoff: vi.fn(), now: Date.now, createIdempotencyKey: vi.fn()});
  const client = new NativeSharedEnrichmentClient({
    query: vi.fn(async () => ({kind: 'success' as const, value: {schemaVersion: 'pinpop-shared-place-enrichment.v1' as const,
      dataEpoch: '20000000-0000-4000-8000-000000000001', projection: 'SUMMARY' as const,
      evaluatedAt: new Date(Date.now()).toISOString().replace('.000Z', 'Z'), items: [{cardId: id,
        publicPlaceId: '30000000-0000-5000-8000-000000000001', algorithmVersion: 'shared-place-enrichment.v1' as const,
        incarnationId: '40000000-0000-4000-8000-000000000001', generation: '1', publicationRevision: String(++revision),
        cacheState: revision < 3 ? 'REFRESHING' as const : 'FRESH' as const,
        textStatus: 'EMPTY' as const, imageStatus: revision < 3 ? 'PROCESSING' as const : 'READY' as const, textValidity: null,
        researchedAt: '2026-10-25T00:00:00Z', freshUntil: '2026-10-26T00:00:00Z', displayUntil: null,
        retryAfter: null, processingDeadline: revision < 3 ? '2026-10-25T00:05:00Z' : null,
        images: [{id: '50000000-0000-4000-8000-000000000001',
          url: `https://api.example.test/api/v2/saved-place-cards/${id}/enrichment/images/50000000-0000-4000-8000-000000000001`,
          width: 640, height: 480, order: 0, label: '장소 사진 1' as const, displayUntil: null}]}]}})),
    image,
    refresh: vi.fn(async () => ({kind: 'transport' as const})),
  }, Date.now);
  client.setScope('same-idle-owner');
  photoAuth.current = {sharedEnrichment: client, savedPlacePrincipalEpoch: 7, savedPlaceRuntimeActive: true,
    currentSavedPlacePrincipalEpoch: () => 7, state: {phase: 'authenticated', policyAcceptanceRequired: false}};
  let version = client.coordinator.libraryVersion;
  const stop = client.subscribe(() => {
    const next = client.coordinator.libraryVersion;
    if (next !== version) {version = next; controller.invalidateShared();}
  });
  const render = () => {
    hooks.beginRender();
    const tree = ArchiveScreen({controller, authMode: 'authenticated', visible: true,
      onLogin: vi.fn(), onPolicy: vi.fn(), onTutorial: vi.fn(), onOpenCardDetail: vi.fn(),
      renderPlaceImages: options => {
        let node: any = SavedPlaceImagesQuery(options);
        while (typeof node?.type === 'function') node = node.type(node.props);
        return node;
      }});
    const grid = findElements(tree, e => e.type === ArchiveScrollList)[0];
    expect(grid).toBeDefined();
    const card = (grid!.props.renderItem as any)({item: controller.snapshot().items[0]});
    const photo = findElements(ArchiveCard(card.props), e => e.type === ContentImage)[0]!;
    return ContentImage(photo.props as any);
  };
  const drain = async () => {for (let i = 0; i < 40; i++) await Promise.resolve();};
  try {
    controller.setVisible(true); await drain();
    render(); await drain();
    expect(findElements(render(), e => e.props.testID === 'content-image-loading')).toHaveLength(1);
    const firstSignal = image.mock.calls[0]![2];
    await vi.advanceTimersByTimeAsync(2000); await drain();
    expect(client.snapshot()[id]?.publicationRevision).toBe('2');
    expect(image).toHaveBeenCalledTimes(1);
    expect(firstSignal.aborted).toBe(false);
    completeList({kind: 'success', value: page});
    completePhoto({kind: 'success', value: uri});
    await drain();
    (findElements(render(), e => e.type === 'image')[0]!.props.onLoad as () => void)();
    expect(client.snapshot()[id]?.cacheState).toBe('REFRESHING');
    expect(findElements(render(), e => e.props.testID === 'content-image-loading')).toHaveLength(0);
    await vi.advanceTimersByTimeAsync(2000); await drain();
    expect(client.snapshot()[id]?.cacheState).toBe('FRESH');
    const finalImage = findElements(render(), e => e.type === 'image')[0]!;
    expect(remoteImageUrl(finalImage)).toBe(uri);
    expect(findElements(render(), e => e.props.testID === 'content-image-loading')).toHaveLength(0);
    completeList({kind: 'success', value: page}); await drain();
    const observed: number[] = [];
    controller.subscribe(() => observed.push(controller.snapshot().items.length));
    for (let cycle = 0; cycle < 3; cycle++) {
      await vi.advanceTimersByTimeAsync(60_000); await drain();
      const tree = render();
      expect(findElements(tree, e => e.props.testID === 'content-image-loading')).toHaveLength(0);
      expect(remoteImageUrl(findElements(tree, e => e.type === 'image')[0]!)).toBe(uri);
      expect(controller.snapshot().items[0]!.displayKeywords).toEqual([]);
      completeList({kind: 'success', value: page}); await drain(); render();
    }
    expect(list).toHaveBeenCalledTimes(6);
    expect(image).toHaveBeenCalledTimes(1);
    expect(observed.every(count => count === 1)).toBe(true);
  } finally {
    stop(); hooks.reset(); controller.dispose(); client.setScope(null); photoAuth.current = null;
    vi.useRealTimers(); vi.unstubAllEnvs();
  }
});

describe('Native ArchiveScreen in English mode', () => {
  beforeEach(() => {
    hooks.reset();
    nativeHarness.fontScale = 1;
  });
  afterEach(() => restoreKoreanMode());

  // 장소 이름·주소·키워드는 다른 화면의 UI 문구와 같은 값이다. `설정 닫기`는 공통 패턴에도 맞는다.
  const card: SavedPlaceLibraryItem = {
    ...CARD,
    displayName: '설정 닫기',
    address: { ...CARD.address, displayLabel: '저장됨' },
    displayKeywords: ['운영팀'],
  };
  const content = ['설정 닫기', '저장됨', '운영팀'];
  const state: NativeArchiveState = {
    query: { q: null, primary: 'ALL', execution: 'ALL', sort: 'RECENT' },
    phase: 'loaded', response: null, items: [card], append: 'end', sheet: null,
    keywords: 'idle', pendingCardIds: [], frozenMutations: [], authRecoveries: [],
    notice: null, scrollOffset: 0, invalidated: false,
  };
  const controller = {
    clearNotice: vi.fn(), setScrollOffset: vi.fn(), setVisible: vi.fn(),
    snapshot: () => state, subscribe: vi.fn(() => vi.fn()),
    openSheet: vi.fn(), closeSheet: vi.fn(), setQuery: vi.fn(), openKeywords: vi.fn(), remove: vi.fn(),
  } as unknown as NativeArchiveListController;
  /** 화면과, 목록이 그리는 첫 장소 카드에 표시되는 문자열. 공통 `Text`는 실제 컴포넌트다. */
  const shown = (item: SavedPlaceLibraryItem = card) => {
    hooks.beginRender();
    const tree = ArchiveScreen({ authMode: 'authenticated', controller, onLogin: vi.fn(),
      onPolicy: vi.fn(), onTutorial: vi.fn(), onOpenCardDetail: vi.fn() });
    const list = findElements(tree, (element) => element.type === ArchiveScrollList)[0]!;
    const row = (list.props.renderItem as (info: { item: SavedPlaceLibraryItem }) => TestElement)({ item });
    const rendered = (row.type as (props: unknown) => unknown)(row.props);
    return shownStrings([tree, rendered], { textHosts: [SharedText as never] });
  };

  it('shows the saved list in English and keeps the place name, address and keywords as written', () => {
    const korean = shown();
    hooks.reset();
    installEnglishMode([englishCopy]);
    const english = shown();

    expect(untranslated(english, content)).toEqual([]);
    expect(english).toEqual(
      expect.arrayContaining([
        'Search by place name, address or keyword',
        'Sort',
        'Saved list',
        'Favorite',
        'Cafe',
        '설정 닫기, 저장됨 View details',
        '설정 닫기 Favorite',
        '설정 닫기 More',
      ]),
    );
    for (const value of ['설정 닫기', '저장됨', '#운영팀']) {
      expect(countOf(korean, value)).toBe(1);
      expect(countOf(english, value)).toBe(1);
    }
    expect(english).not.toEqual(expect.arrayContaining(['Close 설정', 'Saved', '#Support team']));
  });

  it('keeps a category the provider sent as written, even when it equals a filter label', () => {
    // `호텔`은 필터 칩의 문구이면서 provider가 준 카테고리 원문이기도 하다. `한식`은 원문일 뿐이다.
    for (const category of ['호텔', '한식']) {
      const item = { ...card, displayCategoryLabel: category };
      const korean = shown(item);
      hooks.reset();
      installEnglishMode([englishCopy]);
      const english = shown(item);
      restoreKoreanMode();
      hooks.reset();

      // 카드에 그리는 원문 한 번은 영어에서도 그대로다. 그 밖의 같은 글자는 필터 칩의 문구다.
      expect(countOf(korean, category), category).toBeGreaterThan(0);
      expect(countOf(english, category), category).toBe(1);
    }
  });
});
