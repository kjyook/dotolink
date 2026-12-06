vi.mock('../components/ui/feedback-motion', () => ({ useFeedbackPresence: (visible: boolean, _enter: number, _exit: number, active = true) => ({ present: visible && active, progress: { interpolate: () => 0 } }) }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }) }));
vi.mock('../components/layout/app-overlay-layer', () => ({ AppOverlayPortal: ({ children }: any) => children }));
import { afterAll, afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createElement } from 'react';
import {
  hooks,
  elements,
  renderedText,
  type TestElement,
} from '../features/map/native-sheet-test-support';
const native = vi.hoisted(() => ({
  announce: vi.fn(),
  open: vi.fn(async () => undefined),
  alert: vi.fn(),
  dismiss: vi.fn(),
  width: 390,
  fontScale: 1,
  reduceMotion: false,
  animate: vi.fn(),
  focus: vi.fn(),
}));
vi.mock('react', async (original) => {
  const actual = await original<typeof import('react')>();
  const { hooks } = await import('../features/map/native-sheet-test-support');
  return {
    ...actual,
    useEffect: hooks.useEffect.bind(hooks),
    useState: hooks.useState.bind(hooks),
    useRef: (initial: unknown) => {
      const ref = hooks.useRef(initial);
      if (initial === null && !Object.getOwnPropertyDescriptor(ref, 'current')?.set) {
        let current = ref.current;
        Object.defineProperty(ref, 'current', {
          get: () => current,
          set: value => { current = value?.testNode ? { ...value, focus: native.focus } : value; },
        });
      }
      return ref;
    },
    useSyncExternalStore: (_subscribe: unknown, snapshot: () => unknown) => snapshot(),
  };
});
vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'button',
  ScrollView: 'scroll',
  TextInput: 'input',
  Image: 'image',
  Platform: { OS: 'ios' },
  StyleSheet: {
    create: (x: unknown) => x,
    absoluteFill: { position: 'absolute', top: 0, bottom: 0, left: 0, right: 0 },
  },
  AccessibilityInfo: {
    announceForAccessibility: native.announce,
    isReduceMotionEnabled: async () => native.reduceMotion,
    addEventListener: () => ({ remove: vi.fn() }),
  },
  Animated: {
    View: 'animated-view',
    Value: class {
      constructor(public value: number) {}
      interpolate(config: unknown) { return config; }
      stopAnimation() {}
    },
    timing: (value: { value: number }, options: { toValue: number }) => {
      native.animate(options);
      return { start: () => { value.value = options.toValue; }, stop: vi.fn() };
    },
  },
  Keyboard: { dismiss: native.dismiss },
  Linking: { openURL: native.open },
  Alert: { alert: native.alert },
  useWindowDimensions: () => ({ width: native.width, fontScale: native.fontScale }),
}));
vi.mock('../features/map/identity-choice-sheet', () => ({IdentityChoiceSheet: 'identity-sheet'}));
vi.mock('../components/ui', () => ({ Text: 'text' }));
vi.mock('../components/ui/text', () => ({ Text: 'text' }));
vi.mock('../components/ui/toast-icon', () => ({ ToastIcon: 'toast-icon' }));
vi.mock('../features/map/place-sheet-icon', () => ({ PlaceSheetIcon: 'pin-icon' }));
vi.mock('../features/map/map-home-svg', () => ({ MapHomeSvg: 'map-svg' }));
const { createRequire } = require('node:module') as {
  createRequire(path: string): {
    resolve(path: string): string;
    cache: Record<string, { exports: unknown } | undefined>;
    extensions: Record<string, (module: { exports: unknown }, path: string) => void>;
  };
};
const assetRequire = createRequire(import.meta.url),
  imagePath = assetRequire.resolve('expo-image'),
  oldImage = assetRequire.cache[imagePath];
assetRequire.cache[imagePath] = { exports: { Image: 'image' } };
assetRequire.extensions['.png'] = (module, path) => (module.exports = path);
assetRequire.extensions['.svg'] = (module, path) => (module.exports = path);
afterAll(() => {
  if (oldImage) assetRequire.cache[imagePath] = oldImage;
  else delete assetRequire.cache[imagePath];
});
import { MapSearchView } from '../features/map/map-search-view';
import {
  NativeMapSearchSession,
  type NativeMapSearchPort,
} from '../features/map/map-search-controller';
import {
  VisitStampAction,
  VisitStampFeedback,
  SavedPlacePinSummary,
} from '../features/saved-place-card-detail/visit-stamp';
import {
  NativeLocationVisitSession,
  type LocationVisitPort,
} from '../features/saved-place-card-detail/location-visit-controller';
import { parseMapPlaceSearchResponse } from '@pinpop/shared/map-place-search';
const id = 'abcdef00-0000-4000-8000-000000000001';
const reply = parseMapPlaceSearchResponse({
  schemaVersion: 'pinpop-map-place-search.v1',
  searchId: id,
  status: 'FOUND',
  results: [
    {
      kind: 'KAKAO_PLACE',
      resultId: `map:${id}:place:123`,
      providerPlaceId: '123',
      placeName: '아주 긴 장소 이름을 가진 경북대학교',
      categoryName: '대학교',
      addressName: '대구 북구 대학로 80',
      roadAddressName: '대구 북구 대학로 80',
      longitude: 128.612,
      latitude: 35.888,
      placeUrl: 'https://place.map.kakao.com/123',
      savedCardId: null,
    },
  ],
  selectionProof: 'opaque-map-proof',
  expiresAt: '2026-10-06T01:10:00Z',
});
const flush = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
function expand(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(expand);
  if (!value || typeof value !== 'object' || !('props' in value)) return value;
  const node = value as TestElement;
  if (typeof node.type === 'function') return expand(node.type(node.props));
  return { ...node, props: { ...node.props, children: expand(node.props.children) } };
}
const button = (tree: unknown, label: string) =>
  elements(tree, (n) => n.props.accessibilityLabel === label)[0]!;
const flatten = (style: unknown): Record<string, any> =>
  Object.assign({}, ...(Array.isArray(style) ? style : [style]).filter(Boolean));
function setup() {
  const p: NativeMapSearchPort = {
    epoch: () => 1,
    key: async () => id,
    now: () => Date.parse('2026-10-06T01:00:00Z'),
    search: vi.fn(async () => ({ kind: 'success' as const, value: reply })),
    save: vi.fn(async () => ({
      kind: 'success' as const,
      value: {
        schemaVersion: 'pinpop-map-place-save.v1' as const,
        cardId: id,
        outcome: 'CREATED' as const,
      },
    })),
    changed: vi.fn(),
  };
  const session = new NativeMapSearchSession(1, p);
  session.activate(true);
  const onDetail = vi.fn();
  const render = (options: Partial<Parameters<typeof MapSearchView>[0]> = {}) =>
    hooks.render(() => expand(MapSearchView({ session, onOpenDetail: onDetail, ...options })));
  return { session, p, onDetail, render };
}
afterEach(() => vi.useRealTimers());
beforeEach(() => {
  hooks.reset();
  vi.clearAllMocks();
  native.reduceMotion = false;
});
describe('production search preview and visit stamp presentation', () => {
  it('opens search beside announcements, hides the original header and restores it on cancel', async () => {
    const f = setup();
    const onSearchExpandedChange = vi.fn();
    const options = {
      hideIdleSearch: true,
      onSearchExpandedChange,
      toolbarTrailing: createElement('view', {}, ...['공지사항', '알림', '설정'].map(label =>
        createElement('button', { key: label, accessibilityLabel: label }))),
    };
    const idle = f.render(options);
    expect(onSearchExpandedChange).toHaveBeenLastCalledWith(false);
    expect(elements(idle, (n) => n.props.testID === 'map-search-input')).toHaveLength(0);
    for (const label of ['도토링크', '공지사항', '알림', '설정', '장소 검색 열기']) expect(button(idle, label)).toBeDefined();
    expect(f.p.search).not.toHaveBeenCalled();
    await flush();
    button(idle, '장소 검색 열기').props.onPress();
    const expanded = f.render(options);
    expect(onSearchExpandedChange).toHaveBeenLastCalledWith(true);
    for (const label of ['도토링크', '공지사항', '알림', '설정', '장소 검색 열기']) expect(button(expanded, label)).toBeUndefined();
    expect(native.focus).toHaveBeenCalled();
    expect(native.animate).toHaveBeenLastCalledWith({ toValue: 1, duration: 180, useNativeDriver: false });
    const input = elements(expanded, (n) => n.props.testID === 'map-search-input')[0]!;
    input.props.onChangeText('다시 확인할 장소');
    expect(f.p.search).not.toHaveBeenCalled();
    input.props.onSubmitEditing();
    await flush();
    expect(f.p.search).toHaveBeenCalledTimes(1);
    const queried = elements(f.render(options), (n) => n.props.testID === 'map-search-input')[0]!;
    expect(queried.props.value).toBe('다시 확인할 장소');
    button(f.render(options), '장소 검색 취소').props.onPress();
    const restored = f.render(options);
    expect(onSearchExpandedChange).toHaveBeenLastCalledWith(false);
    expect(native.dismiss).toHaveBeenCalled();
    expect(elements(restored, (n) => n.props.testID === 'map-search-input')).toHaveLength(0);
    for (const label of ['도토링크', '공지사항', '알림', '설정', '장소 검색 열기']) expect(button(restored, label)).toBeDefined();
    expect(f.session.snapshot().query).toBe('');
    expect(f.p.search).toHaveBeenCalledTimes(1);
    f.session.dispose();
  });
  it('keeps an opened empty search available and respects reduced motion', async () => {
    native.reduceMotion = true;
    const f = setup();
    const options = { hideIdleSearch: true };
    const idle = f.render(options);
    await flush();
    button(idle, '장소 검색 열기').props.onPress();
    f.render(options);
    expect(native.animate).toHaveBeenLastCalledWith({ toValue: 1, duration: 0, useNativeDriver: false });
    f.session.input('다시 확인할 장소');
    const input = elements(f.render(options), (n) => n.props.testID === 'map-search-input')[0]!;
    expect(input.props.value).toBe('다시 확인할 장소');
    button(f.render(options), '검색 지우기').props.onPress();
    expect(elements(f.render(options), (n) => n.props.testID === 'map-search-input')[0]!.props.value).toBe('');
    button(f.render(options), '장소 검색 취소').props.onPress();
    expect(button(f.render(options), '장소 검색 열기')).toBeDefined();
    f.session.dispose();
  });
  it('hides old rows for a new query and preserves them disabled after 429', async () => {
    const f = setup();
    f.session.input('경북대학교');
    await f.session.search();
    const label = '아주 긴 장소 이름을 가진 경북대학교, 대구 북구 대학로 80';
    expect(button(f.render(), label).props.disabled).toBe(false);
    f.session.input('부산 카페');
    expect(button(f.render(), label)).toBeUndefined();
    let resolve!: (value: Awaited<ReturnType<NativeMapSearchPort['search']>>) => void;
    vi.mocked(f.p.search).mockImplementationOnce(() => new Promise((r) => (resolve = r)));
    const pending = f.session.search();
    expect(button(f.render(), label)).toBeUndefined();
    resolve({
      kind: 'problem',
      problem: { code: 'MAP_SEARCH_RATE_LIMITED', status: 429, retryable: true },
      retryNotBefore: Date.parse('2026-10-06T01:01:00Z'),
    });
    await pending;
    const tree = f.render();
    const oldRow = button(tree, label);
    expect(renderedText(tree)).toContain('이전 검색 결과');
    expect(oldRow.props.disabled).toBe(true);
    expect(oldRow.props.accessibilityState).toEqual({ disabled: true });
    oldRow.props.onPress();
    expect(f.session.snapshot().query).toBe('부산 카페');
    expect(f.session.snapshot().selected).toBeNull();
    expect(f.p.save).not.toHaveBeenCalled();
    f.session.dispose();
  });
  it('uses real onChangeText idle input including a paused Hangul intermediate value, and keyboard submit bypasses the timer', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-10-06T01:00:00Z'));
    const f = setup();
    const input = () => elements(f.render(), (n) => n.props.testID === 'map-search-input')[0]!;
    input().props.onChangeText('카페ㅎ');
    await vi.advanceTimersByTimeAsync(200);
    input().props.onChangeText('카페ㅎ ');
    await vi.advanceTimersByTimeAsync(349);
    expect(f.p.search).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(f.p.search).toHaveBeenCalledExactlyOnceWith('카페ㅎ', expect.any(AbortSignal));
    input().props.onChangeText('카페하');
    await vi.advanceTimersByTimeAsync(200);
    input().props.onSubmitEditing();
    await flush();
    expect(f.p.search).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1000);
    expect(f.p.search).toHaveBeenCalledTimes(2);
    input().props.onChangeText('ㄱ');
    await vi.advanceTimersByTimeAsync(350);
    input().props.onSubmitEditing();
    await flush();
    expect(f.p.search).toHaveBeenCalledTimes(2);
    input().props.onChangeText('');
    await vi.advanceTimersByTimeAsync(350);
    expect(f.session.snapshot().query).toBe('');
    expect(f.p.save).not.toHaveBeenCalled();
    f.session.dispose();
  });
  it.each([
    [320, 1],
    [390, 1.6],
  ])(
    'keeps two result lines, aligned pin, right clear and only the save action at width %s and fontScale %s',
    async (width, scale) => {
      native.width = width;
      native.fontScale = scale;
      const f = setup();
      f.session.input('경북대학교');
      await f.session.search();
      let tree = f.render();
      const row = button(
        tree,
        `${reply.results[0]!.kind === 'KAKAO_PLACE' ? reply.results[0]!.placeName : ''}, 대구 북구 대학로 80`,
      );
      expect(flatten(row.props.style).alignItems).toBe('flex-start');
      expect(elements(row, (n) => n.type === 'text')).toHaveLength(2);
      expect(elements(row, (n) => n.type === 'text')[0]!.props.numberOfLines).toBe(1);
      expect(flatten(button(tree, '검색 지우기').props.style).minWidth).toBe(44);
      row.props.onPress();
      tree = f.render();
      expect(f.p.save).not.toHaveBeenCalled();
      expect(renderedText(tree)).not.toContain('검색한 장소');
      expect(elements(tree, (n) => n.props.accessibilityRole === 'link')).toHaveLength(0);
      const action = elements(
        tree,
        (n) => renderedText(n) === '저장하기' && n.type === 'button',
      )[0]!;
      await action.props.onPress();
      expect(f.p.save).toHaveBeenCalledOnce();
      f.session.dispose();
    },
  );
  it('clears the temporary selection while retaining unknown replay, then briefly shows success and opens the saved detail', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-10-06T01:00:00Z'));
    const f = setup();
    f.session.input('경북대학교');
    await f.session.search();
    f.session.select(reply.results[0]!.resultId);
    vi.mocked(f.p.save).mockResolvedValueOnce({ kind: 'transport' });
    await f.session.save();
    button(f.render(), '검색 지우기').props.onPress();
    expect(f.session.snapshot().selected).toBeNull();
    let tree = f.render();
    expect(elements(tree, (n) => n.props.testID === 'map-search-place-preview')).toHaveLength(0);
    expect(renderedText(tree)).not.toContain('저장 결과를 확인하지 못했어요');
    expect(elements(tree, (n) => n.props.testID === 'map-search-input')[0]!.props.editable).toBe(
      true,
    );
    button(tree, '이전 저장 결과 확인').props.onPress();
    tree = f.render();
    const confirm = elements(
      tree,
      (n) => n.type === 'button' && renderedText(n) === '저장 결과 확인',
    )[0]!;
    await confirm.props.onPress();
    tree = f.render();
    expect(
      elements(tree, (n) => n.props.accessibilityLabel === '보관함에 저장했어요'),
    ).toHaveLength(1);
    expect(renderedText(tree)).not.toContain('보관함에 저장했어요.');
    elements(
      tree,
      (n) => n.type === 'button' && renderedText(n) === '보관함에서 보기',
    )[0]!.props.onPress();
    expect(f.onDetail).toHaveBeenCalledWith(id);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(renderedText(f.render())).not.toContain('보관함에 저장했어요');
    f.session.dispose();
  });
  it('keeps visit recovery feedback without the persistent daily/radius caption', () => {
    const tree = hooks.render(() => expand(VisitStampFeedback({state: {phase: 'idle', message: null, locationVisit: true, readPhase: 'failed'}, onRetry: vi.fn()})));
    expect(renderedText(tree)).not.toContain('하루 한 번');
    expect(renderedText(tree)).not.toContain('200m');
    expect(renderedText(tree)).toContain('방문 기록을 불러오지 못했어요 · 다시 확인');
  });
  it('shows an explicit confirmation and an accessible seal, duplicate completion never displays +1', () => {
    const record = vi.fn();
    let tree = expand(
      VisitStampAction({
        state: { phase: 'idle', message: null, locationVisit: true },
        enabled: true,
        onRecord: record,
      }),
    );
    const action = button(tree, '방문 도장 찍기');
    expect(flatten(action.props.style({ pressed: false }))).toMatchObject({
      width: 106,
      height: 92,
    });
    expect(renderedText(tree)).toContain('방문도장');
    action.props.onPress();
    expect(record).not.toHaveBeenCalled();
    expect(native.alert).toHaveBeenCalledWith(
      '이 장소에 방문 도장을 찍을까요?',
      '하루 한 번 · 장소에서 200m 이내',
      expect.any(Array),
    );
    const buttons = native.alert.mock.calls[0]![2];
    buttons[1].onPress();
    expect(record).toHaveBeenCalledOnce();
    tree = hooks.render(() =>
      expand(
        VisitStampFeedback({
          state: {
            phase: 'error',
            message: '오늘은 이미 방문 도장을 찍었어요.',
            locationVisit: true,
            visitState: {
              schemaVersion: 'pinpop-saved-place-visit-state.v2',
              executionStatus: 'VISITED',
              visitCount: 2,
              lastVisitedAt: '2026-10-06T01:00:00.000000Z',
              nextPlannedForDate: null,
              activePlan: null,
              visitDay: '2026-10-06',
              todayRecorded: true,
              nextEligibleAt: '2026-10-06T15:00:00.000000Z',
              canRequestLocationVisit: false,
            },
          },
        }),
      ),
    );
    expect(renderedText(tree)).toContain('오늘 방문 완료');
    expect(renderedText(tree)).not.toContain('+1');
    expect(native.announce).toHaveBeenCalledWith('오늘은 이미 방문 도장을 찍었어요.');
  });
  it('uses horizontal detail/walk/stamp, keeps count paw and read failure distinct from zero', async () => {
    const p: LocationVisitPort = {
      currentEpoch: () => 1,
      newKey: async () => id,
      acquire: async () => ({ kind: 'failure', reason: 'app-off' }),
      request: async () => ({ kind: 'transport' }),
      settings: vi.fn(),
      changed: vi.fn(),
      read: vi.fn(async () => ({
        kind: 'success' as const,
        value: {
          schemaVersion: 'pinpop-saved-place-visit-state.v2' as const,
          executionStatus: 'PENDING' as const,
          visitCount: 0,
          lastVisitedAt: null,
          nextPlannedForDate: null,
          activePlan: null,
          visitDay: '2026-10-06',
          todayRecorded: false,
          nextEligibleAt: null,
          canRequestLocationVisit: true,
        },
      })),
    };
    const session = new NativeLocationVisitSession(1, p);
    const height = vi.fn();
    const render = () =>
      hooks.render(() =>
        expand(
          SavedPlacePinSummary({
            cardId: id,
            name: '경북대학교',
            category: '대학교',
            address: '대구 북구',
            session,
            active: true,
            onClose: vi.fn(),
            onDetail: vi.fn(),
            onWalking: vi.fn(),
            onVisibleHeightChange: height,
          }),
        ),
      );
    render();
    await flush();
    let tree = render();
    elements(tree, (n) => typeof n.props.onLayout === 'function')[0]!.props.onLayout({
      nativeEvent: { layout: { height: 271 } },
    });
    expect(height).toHaveBeenCalledWith(271);
    expect(elements(tree, (n) => n.type === 'button').map((n) => renderedText(n))).toEqual(
      expect.arrayContaining(['상세 보기', '도보 길찾기']),
    );
    expect(elements(tree, (n) => n.props.accessibilityLabel === '내 발자국 0회')).toHaveLength(1);
    expect(
      elements(
        tree,
        (n) => n.type === 'image' && String(n.props.source).endsWith('squirrel-paw-filled.svg'),
      ),
    ).toHaveLength(1);
    expect(
      flatten(
        elements(tree, (n) => n.type === 'button' && renderedText(n) === '도보 길찾기')[0]!.props
          .style,
      ).backgroundColor,
    ).toBe('#6B4632');
    vi.mocked(p.read).mockResolvedValue({ kind: 'transport' });
    await session.forCard(id).refresh();
    tree = render();
    expect(renderedText(tree)).toContain('방문 기록을 불러오지 못했어요');
    expect(elements(tree, (n) => n.props.accessibilityLabel === '내 발자국 0회')).toHaveLength(0);
    session.dispose();
  });
});

it('closes the dropdown and temporary pin/preview from accessible upper-right controls without writing', async () => {
  const f = setup();
  f.session.input('경북대학교');
  await f.session.search();
  button(f.render(), '검색 결과 닫기').props.onPress();
  expect(f.session.snapshot()).toMatchObject({ query: '', dropdown: false, selected: null });
  f.session.input('경북대학교');
  await f.session.search();
  f.session.select(reply.results[0]!.resultId);
  const close = button(f.render(), '장소 미리보기 닫기');
  expect(flatten(close.props.style)).toMatchObject({ minWidth: 44, minHeight: 44 });
  close.props.onPress();
  expect(f.session.snapshot().selected).toBeNull();
  expect(native.dismiss).toHaveBeenCalled();
  expect(f.p.save).not.toHaveBeenCalled();
  f.session.dispose();
});
it('dismisses an unknown-save preview once and keeps search editable without losing the recovery action', async () => {
  const f = setup();
  f.session.input('경북대학교');
  await f.session.search();
  f.session.select(reply.results[0]!.resultId);
  vi.mocked(f.p.save).mockResolvedValueOnce({ kind: 'transport' });
  await f.session.save();
  button(f.render(), '장소 미리보기 닫기').props.onPress();
  let tree = f.render();
  expect(elements(tree, (n) => n.props.testID === 'map-search-place-preview')).toHaveLength(0);
  const input = elements(tree, (n) => n.props.testID === 'map-search-input')[0]!;
  expect(input.props.editable).toBe(true);
  input.props.onChangeText('새 카페');
  expect(f.session.snapshot().query).toBe('새 카페');
  expect(f.p.save).toHaveBeenCalledTimes(1);
  expect(button(f.render(), '이전 저장 결과 확인')).toBeDefined();
  f.session.dispose();
});
