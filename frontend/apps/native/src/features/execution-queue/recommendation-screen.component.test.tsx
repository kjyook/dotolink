import { describe, beforeEach, afterEach, expect, it, vi } from 'vitest';
vi.mock('../map', () => ({ RoutePreviewMap: 'route-preview-map' }));
vi.mock('../community-board/ui/board-toast', () => ({ BoardToast: 'board-toast' }));
vi.mock('expo-image', () => ({ Image: 'expo-image' }));
vi.mock('@gorhom/bottom-sheet', () => ({ default: 'bottom-sheet', BottomSheetFooter: 'sheet-footer', BottomSheetBackdrop: 'sheet-backdrop', BottomSheetScrollView: 'sheet-scroll', BottomSheetTextInput: 'sheet-input' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }) }));
vi.mock('react-native-gesture-handler', () => ({ GestureHandlerRootView: 'gesture-root', GestureDetector: 'gesture', Gesture: { Pan: () => { const handlers: Record<string, unknown> = {}; const chain: Record<string, any> = { handlers }; for (const key of ['enabled', 'activateAfterLongPress', 'runOnJS', 'onStart', 'onUpdate', 'onFinalize']) chain[key] = (value: unknown) => { handlers[key] = value; return chain; }; return chain; } } }));
import { hooks, elements, renderedText, type TestElement } from '../auth/place-images-lifecycle-test-support';
import type { NativeRecommendationResult } from '../auth';
const host = vi.hoisted(() => ({ announce: vi.fn(), dismiss: vi.fn(), focus: vi.fn(), back: null as null | (() => boolean), platform: { OS: 'ios' } }));
vi.mock('react', async original => ({ ...await original<typeof import('react')>(), useState: hooks.useState.bind(hooks),
  useRef: hooks.useRef.bind(hooks), useEffect: hooks.useEffect.bind(hooks) }));
vi.mock('react-native', () => ({ View: 'view', Image: 'image', TextInput: 'input', ScrollView: 'scroll', Pressable: 'button', KeyboardAvoidingView: 'keyboard',
  ActivityIndicator: 'activity', Modal: 'modal', RefreshControl: 'refresh', Platform: host.platform, StyleSheet: { create: (value: unknown) => value },
  Keyboard: { dismiss: host.dismiss }, AccessibilityInfo: { announceForAccessibility: host.announce, setAccessibilityFocus: vi.fn() },
  BackHandler: { addEventListener: (_: string, handler: () => boolean) => { host.back = handler; return { remove: () => { host.back = null; } }; } },
  InteractionManager: { runAfterInteractions: (fn: () => void) => { fn(); return { cancel() {} }; } }, findNodeHandle: () => null, Alert: { alert: vi.fn() },
}));
vi.mock('../auth', async () => ({ ...await import('../auth/course-schedule-request/contract'), ...await import('../auth/recommendation-request/contract'), ...await import('../auth/recommendation-preference-request/contract'), SavedPlaceImagesQuery: 'images-query', useNativeAuth: vi.fn() }));
vi.mock('../../components/ui', () => ({ Text: 'text', Button: 'action', Surface: 'surface' }));
vi.mock('../../components/layout/feature-header', () => ({ FeatureHeader: 'header', DotoLinkLogo: 'logo' }));
import { RecommendationScreen, RecommendationCards, RecommendationPhoto } from './recommendation-screen';
import { CourseScheduleScreen, NativeCoursePages } from './execution-queue-screen';
import { CreationMethodTabs } from './creation-method-tabs';
import { Segmented } from './schedule-ui';
import { RegionSheet } from './region-sheet';
import { CARD_IDS, NOW, nativeCourseFixture, tick } from './course-test-fixtures';
import type { NativeCourseFlow } from './use-native-course-flow';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { englishCopy } from './copy.en';
import { CoursePlaceImages } from './course-place-images';
import { countOf, expandWith, hangulValues, shownStrings, untranslated, type ExpandRules } from './english-mode.test-support';

const result: NativeRecommendationResult = { kind: 'success', value: { status: 'READY', mode: 'COURSE', scope: 'MY_PLACES', method: 'AI', items: [
  { placeId: '10000000-0000-4000-8000-000000000001', cardId: CARD_IDS[0], placeName: '숲길', address: null, reason: '산책하기 좋아요.' },
] } };
const one = (tree: unknown, field: string, value: unknown): TestElement => { const found = elements(tree, e => e.props[field] === value); expect(found).toHaveLength(1); return found[0]!; };
const flow = (f: ReturnType<typeof nativeCourseFixture>): NativeCourseFlow => ({ controller: f.controller, state: f.controller.getSnapshot(), available: true, authMode: 'authenticated', visible: true });
const login = vi.fn();
const screen = (f: ReturnType<typeof nativeCourseFixture>, patch: Partial<NativeCourseFlow> = {}) => hooks.render(() => {
  const tree = RecommendationScreen({ flow: { ...flow(f), ...patch }, onBack: () => f.controller.back(), onOpenAuth: login });
  elements(tree, e => Boolean(e.props.ref)).forEach(e => { e.props.ref.current = { focus: host.focus }; });
  return tree;
});
beforeEach(() => { hooks.reset(); vi.clearAllMocks(); host.platform.OS = 'ios'; vi.spyOn(Date, 'now').mockReturnValue(NOW); });
afterEach(() => { hooks.reset(); vi.restoreAllMocks(); vi.useRealTimers(); });

it('applies region sheet confirmation without submitting or leaving the recommendation page', async () => {
  const recommend = vi.fn(), overlay = vi.fn(), f = nativeCourseFixture({ recommend });
  f.controller.openRecommendation(); await tick(); f.controller.setRecommendationFiltersExpanded(true);
  const render = () => hooks.render(() => RecommendationScreen({ flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login, onOverlayChange: overlay }));
  let tree = render(); one(tree, 'testID', 'recommendation-region-trigger').props.onPress(); tree = render();
  expect(overlay).toHaveBeenLastCalledWith(true);
  const header = elements(tree, e => e.type === 'header')[0]!;
  expect(header.props.leading.props.disabled).toBe(true);
  let sheet = elements(tree, e => e.type === RegionSheet)[0]!;
  sheet.props.onClose(); tree = render();
  expect(f.controller.getSnapshot().recommendation.input.region).toBe('');
  one(tree, 'testID', 'recommendation-region-trigger').props.onPress(); tree = render();
  sheet = elements(tree, e => e.type === RegionSheet)[0]!; sheet.props.onApply('성동구'); tree = render();
  expect(overlay).toHaveBeenLastCalledWith(false);
  expect(one(tree, 'testID', 'recommendation-region-trigger').props.accessibilityValue.text).toBe('성동구');
  expect(f.controller.getSnapshot().view.kind).toBe('recommendation');
  expect(recommend).not.toHaveBeenCalled(); expect(f.mutate).not.toHaveBeenCalled(); f.controller.dispose();
});

it('keeps the all-places restriction visible with collapsed filters and changes conditions without resubmitting', async () => {
  const recommend = vi.fn(async (): Promise<NativeRecommendationResult> => ({ kind: 'success', value: {
    status: 'READY', mode: 'COURSE', scope: 'ALL_PLACES', method: 'SIMILARITY', items: [
      { placeId: '10000000-0000-4000-8000-000000000001', cardId: null, placeName: '새로운 장소', address: null, reason: '비슷한 분위기예요.' },
    ],
  } }));
  const f = nativeCourseFixture({ recommend }); f.controller.openRecommendation(); await tick();
  f.controller.setRecommendationInput({ query: '조용한 하루', scope: 'ALL_PLACES' });
  let tree = screen(f);
  expect(elements(tree, e => e.props.testID === 'recommendation-options')).toHaveLength(0);
  expect(renderedText(one(tree, 'testID', 'recommendation-all-places-guidance'))).toContain('코스는 내 저장 장소로만 만들 수 있어요.');
  one(tree, 'label', '이 조건으로 추천받기').props.onPress(); await tick(); tree = screen(f);
  one(tree, 'label', '내 저장 장소로 조건 바꾸기').props.onPress();
  expect(f.controller.getSnapshot().recommendation.input).toMatchObject({ query: '조용한 하루', scope: 'MY_PLACES' });
  expect(f.controller.getSnapshot().view.kind).toBe('recommendation');
  expect(recommend).toHaveBeenCalledOnce(); expect(f.mutate).not.toHaveBeenCalled(); f.controller.dispose();
});

it('opens one schedule entry and switches both methods while retaining the query and selected places', async () => {
  const recommend = vi.fn(), f = nativeCourseFixture({ recommend }); await tick();
  const home = hooks.render(() => CourseScheduleScreen({ flow: flow(f), onOpenAuth: login }));
  one(home, 'testID', 'create-schedule').props.onPress(); await tick();
  expect(elements(home, e => e.props.testID === 'create-course' || e.props.testID === 'open-recommendation')).toHaveLength(0);
  hooks.reset(); let tree = screen(f);
  one(tree, 'testID', 'recommendation-query').props.onChangeText('조용한 하루'); tree = screen(f);
  const choose = (root: unknown, method: string) => {
    const tabs = elements(root, e => e.type === CreationMethodTabs)[0]!;
    const segment = CreationMethodTabs(tabs.props as Parameters<typeof CreationMethodTabs>[0]);
    one(Segmented(segment.props as Parameters<typeof Segmented>[0]), 'testID', 'creation-method-' + method).props.onPress();
  };
  choose(tree, 'manual'); await tick(); hooks.reset();
  let manual = hooks.render(() => CourseScheduleScreen({ flow: flow(f), onOpenAuth: login }));
  f.controller.togglePlace(CARD_IDS[0]);
  manual = hooks.render(() => CourseScheduleScreen({ flow: flow(f), onOpenAuth: login }));
  choose(manual, 'recommendation'); hooks.reset(); tree = screen(f);
  expect(one(tree, 'testID', 'recommendation-query').props.value).toBe('조용한 하루');
  expect(f.controller.getSnapshot().courseDraft?.cardIds).toEqual([CARD_IDS[0]]);
  expect(recommend).not.toHaveBeenCalled(); expect(f.mutate).not.toHaveBeenCalled(); f.controller.dispose();
});

it('keeps unavailable input visible and continues with saved places without another recommendation', async () => {
  const recommend = vi.fn(async (): Promise<NativeRecommendationResult> => ({ kind: 'unavailable' }));
  const f = nativeCourseFixture({ recommend }); f.controller.openRecommendation(); await tick(); f.controller.setRecommendationInput({ query: '보존할 질문' });
  await f.controller.requestRecommendation(); const tree = screen(f);
  expect(one(tree, 'testID', 'recommendation-query').props.value).toBe('보존할 질문');
  one(tree, 'label', '저장한 장소 직접 고르기').props.onPress(); await tick();
  expect(f.controller.getSnapshot().view.kind).toBe('places'); expect(recommend).toHaveBeenCalledOnce();
  expect(f.mutate).not.toHaveBeenCalled(); f.controller.dispose();
});

it('renders C01/C02 input, validates Unicode length with focus, and explicitly submits without duplicate pending taps', async () => {
  let finish!: (value: NativeRecommendationResult) => void;
  const recommend = vi.fn(() => new Promise<NativeRecommendationResult>(resolve => { finish = resolve; }));
  const f = nativeCourseFixture({ recommend }); f.controller.openRecommendation(); await tick(); let tree = screen(f);
  expect(renderedText(tree)).toContain('오늘 원하는 점 · 선택');
  expect(elements(tree, e => e.props.testID === 'recommendation-options')).toHaveLength(0);
  one(tree, 'testID', 'recommendation-query').props.onChangeText('🌰'.repeat(501)); tree = screen(f);
  one(tree, 'label', '이 조건으로 추천받기').props.onPress(); tree = screen(f);
  expect(host.focus).toHaveBeenCalled(); expect(host.announce).toHaveBeenCalledWith(expect.stringContaining('500'));
  one(tree, 'testID', 'recommendation-query').props.onChangeText('🌰'.repeat(500));
  one(tree, 'testID', 'recommendation-filters').props.onPress(); tree = screen(f);
  one(tree, 'accessibilityLabel', '전체 장소').props.onPress(); tree = screen(f);
  expect(one(tree, 'accessibilityLabel', '전체 장소').props.accessibilityState.checked).toBe(true);
  one(tree, 'label', '이 조건으로 추천받기').props.onPress(); tree = screen(f);
  expect(one(tree, 'label', '추천받는 중').props).toMatchObject({ disabled: true, busy: true });
  expect(host.dismiss).toHaveBeenCalled(); await f.controller.requestRecommendation(); expect(recommend).toHaveBeenCalledOnce();
  one(tree, 'label', '조건으로 돌아가기').props.onPress(); finish(result); await tick(); tree = screen(f);
  expect(one(tree, 'testID', 'recommendation-query').props.value).toBe('🌰'.repeat(500));
  expect(f.controller.getSnapshot().recommendation.value).toBeNull(); f.controller.dispose();
});

it.each([
  [{ kind: 'success', value: { status: 'EMPTY', scope: 'MY_PLACES', mode: 'COURSE', items: [] } }, '조건을 조금 바꿔볼까요?', '조건 바꾸기'],
  [{ kind: 'unavailable' }, '지금은 추천을 이용할 수 없어요', '다시 시도'],
  [{ kind: 'transport', reason: 'network' }, '추천을 가져오지 못했어요', '다시 시도'],
  [{ kind: 'limited', retryNotBeforeEpochMs: null }, '잠시 쉬었다 다시 만나요', '다시 시도'],
] as const)('renders explicit action for %j and preserves input', async (response, title, action) => {
  const recommend = vi.fn(async () => response as NativeRecommendationResult), f = nativeCourseFixture({ recommend });
  f.controller.openRecommendation(); await tick(); f.controller.setRecommendationInput({ query: '질문' }); await f.controller.requestRecommendation();
  const tree = screen(f); expect(renderedText(tree)).toContain(title); expect(one(tree, 'label', action).props.disabled).toBe(false);
  expect(recommend).toHaveBeenCalledOnce(); expect(f.controller.getSnapshot().recommendation.input.query).toBe('질문'); f.controller.dispose();
});

it('expires valid Retry-After without a POST, and C09 login never submits', async () => {
  vi.restoreAllMocks(); vi.useFakeTimers(); vi.setSystemTime(NOW);
  const recommend = vi.fn(async (): Promise<NativeRecommendationResult> => ({ kind: 'limited', retryNotBeforeEpochMs: NOW + 1000 }));
  const f = nativeCourseFixture({ recommend, now: Date.now }); f.controller.openRecommendation(); await tick(); f.controller.setRecommendationInput({ query: '질문' });
  await f.controller.requestRecommendation(); let tree = screen(f); expect(one(tree, 'label', '잠시 후 다시 시도').props.disabled).toBe(true);
  await vi.advanceTimersByTimeAsync(1000); tree = screen(f); expect(one(tree, 'label', '다시 시도').props.disabled).toBe(false);
  expect(recommend).toHaveBeenCalledOnce(); tree = screen(f, { authMode: 'login', available: false });
  one(tree, 'label', '로그인하기').props.onPress(); expect(login).toHaveBeenCalledOnce();
  expect(recommend).toHaveBeenCalledOnce(); f.controller.dispose();
});

it('renders exact one-card C03, nullable address, SUMMARY demand and decode fallback', async () => {
  const f = nativeCourseFixture({ recommend: async () => result }); f.controller.openRecommendation(); await tick(); f.controller.setRecommendationInput({ query: '질문' });
  await f.controller.requestRecommendation(); const tree = screen(f); const cards = one(tree, 'value', result.kind === 'success' ? result.value : null);
  const query = RecommendationCards(cards.props as Parameters<typeof RecommendationCards>[0]);
  expect(query.props).toMatchObject({ cardIds: [CARD_IDS[0]], projection: 'SUMMARY', active: true, generation: 2, ownerEpoch: 1 });
  expect(query.props.includeSourcePreviews).toBeUndefined();
  const fail = vi.fn(), content = query.props.children({ [CARD_IDS[0]]: { images: [{ id: 'photo', url: 'data:image/png;base64,test' }] } }, fail);
  expect(elements(content, e => String(e.props.testID).startsWith('recommendation-place-'))).toHaveLength(1);
  expect(renderedText(content)).toContain('1|  |숲길'); expect(renderedText(content)).not.toContain('주소 정보 없음');
  const photo = elements(content, e => e.type === RecommendationPhoto)[0]!; hooks.reset();
  let rendered = hooks.render(() => RecommendationPhoto(photo.props as Parameters<typeof RecommendationPhoto>[0]));
  one(rendered, 'resizeMode', 'cover').props.onError(); rendered = hooks.render(() => RecommendationPhoto(photo.props as Parameters<typeof RecommendationPhoto>[0]));
  expect(one(rendered, 'resizeMode', 'contain').props.source).not.toHaveProperty('uri'); expect(fail).toHaveBeenCalledWith(CARD_IDS[0], 'photo');
  one(tree, 'label', '이 코스로 계속').props.onPress(); expect(f.controller.getSnapshot().courseDraft?.cardIds).toEqual([CARD_IDS[0]]); f.controller.dispose();
});

it('preserves retained input through a cancelled pop, commits Back once, and uses Android Back without a native stack', async () => {
  const f = nativeCourseFixture({ recommend: async () => result }); f.controller.openRecommendation(); await tick(); f.controller.setRecommendationInput({ query: '보존할 질문' }); await f.controller.requestRecommendation();
  const pageStack = NativeCoursePages({ flow: flow(f), PageStack: 'stack' as never, onOpenAuth: login });
  expect(pageStack.props.pages.map((p: { id: string }) => p.id)).toEqual(['home', 'recommendation', 'recommendation-result']);
  let policy!: import('../../components/layout/page-navigation').PageBackPolicy;
  const navigation = { requestBack: vi.fn(), setPolicy: (next: typeof policy) => { policy = next; return () => {}; } };
  const top = pageStack.props.pages.at(-1).render(navigation);
  hooks.render(() => CourseScheduleScreen(top.props));
  const before = f.controller.getSnapshot(); expect(policy.guarded).toBe(false);
  navigation.requestBack(); expect(f.controller.getSnapshot()).toBe(before); // A cancelled native gesture never commits onBack.
  policy.onBack(); expect(f.controller.getSnapshot().view.kind).toBe('recommendation');
  expect(f.controller.getSnapshot().recommendation.input.query).toBe('보존할 질문');
  hooks.reset(); hooks.render(() => CourseScheduleScreen({ flow: flow(f), onOpenAuth: login }));
  expect(host.back?.()).toBe(true); expect(f.controller.getSnapshot().view.kind).toBe('home'); f.controller.dispose();
});

it('clears only optional query, preserving preference and filters without network requests', async () => {
  const recommend = vi.fn(), f = nativeCourseFixture({ recommend }); f.controller.openRecommendation(); await tick();
  f.controller.setRecommendationInput({ query: '오늘은 산책', region: '서울', scope: 'ALL_PLACES', category: 'ALL' });
  const saved = f.controller.getSnapshot().preference.saved;
  let tree = screen(f); one(tree, 'testID', 'recommendation-query-clear').props.onPress(); tree = screen(f);
  expect(f.controller.getSnapshot().recommendation.input).toEqual({ query: '', region: '서울', scope: 'ALL_PLACES', category: 'ALL' });
  expect(f.controller.getSnapshot().preference.saved).toBe(saved);
  expect(elements(tree, e => e.props.testID === 'recommendation-query-clear')).toHaveLength(0);
  expect(one(tree, 'label', '내 취향으로 추천받기').props.disabled).toBe(false);
  expect(recommend).not.toHaveBeenCalled(); expect(f.mutate).not.toHaveBeenCalled(); f.controller.dispose();
});


it.each(['android', 'ios'])('keeps the empty day question and region hints readable on %s after clearing input', async platform => {
  const { nativePlaceCandidateTokens: c } = await import('@pinpop/design-system/native');
  const { nativeDayFixture } = await import('./day-itinerary-test-fixtures');
  const { NativeDayController } = await import('./day-itinerary-controller');
  const { DayItineraryScreen } = await import('./day-itinerary-screen');
  host.platform.OS = platform;
  const day = nativeDayFixture(NativeDayController), f = nativeCourseFixture({ day: day.port });
  f.controller.openRecommendation(); await tick();
  const render = () => hooks.render(() => DayItineraryScreen({ flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login }));
  for (const id of ['day-query', 'day-region']) {
    let input = one(render(), 'testID', id);
    expect(input.props.value).toBe('');
    expect(input.props.placeholder).toBeTruthy();
    expect(input.props.placeholderTextColor).toBe(platform === 'android' ? c.textSecondary : undefined);
    input.props.onChangeText('성수');
    input = one(render(), 'testID', id);
    expect(input.props.value).toBe('성수');
    input.props.onChangeText('');
    input = one(render(), 'testID', id);
    expect(input.props.value).toBe('');
    expect(input.props.placeholderTextColor).toBe(platform === 'android' ? c.textSecondary : undefined);
  }
  expect(day.recommend).not.toHaveBeenCalled();
  f.controller.dispose();
});

it('day result Back retains input and the existing time sheet applies edited times with overlap feedback', async () => {
  const {nativeDayFixture} = await import('./day-itinerary-test-fixtures');
  const {NativeDayController} = await import('./day-itinerary-controller');
  const {DayItineraryScreen} = await import('./day-itinerary-screen');
  const {TimePickerSheet} = await import('./date-time-sheet');
  const day = nativeDayFixture(NativeDayController), f = nativeCourseFixture({day: day.port});
  f.controller.openRecommendation(); await tick();
  const render = () => hooks.render(() => {const tree = DayItineraryScreen({flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login}); elements(tree, e => Boolean(e.props.ref)).forEach(e => {e.props.ref.current = {focus: host.focus};}); return tree;});
  let tree = render(); one(tree, 'testID', 'day-query').props.onChangeText('하루 책방 산책'); one(tree, 'label', '전체 장소').props.onPress();
  one(render(), 'testID', 'day-recommend').props.onPress(); await tick(); tree = render();
  expect(f.controller.getSnapshot().view.kind).toBe('recommendation-result'); expect(renderedText(tree)).toContain('하루 일정 초안');
  one(tree, 'label', '시작 시각 10:00').props.onPress(); tree = render();
  const sheet = elements(tree, e => e.type === TimePickerSheet)[0]!; sheet.props.onApply('12:00'); tree = render();
  expect(f.controller.getSnapshot().day.draft!.stops.map(s => s.arrivalTime)).toEqual(['12:00', '12:45']); expect(host.dismiss).toHaveBeenCalled();
  f.controller.day.arrival(1, '11:00'); tree = render(); expect(renderedText(tree)).toContain('겹치지 않게'); expect(one(tree, 'testID', 'day-save').props.disabled).toBe(false);
  one(tree, 'testID', 'day-save').props.onPress(); tree = render(); expect(one(tree, 'testID', 'day-toast').props.notice).toMatchObject({message: '방문 시각이 겹쳐요', action: {label: '순서·시간 편집'}});
  expect(f.controller.getSnapshot().day.phase).not.toBe('saving');
  expect(f.controller.backKind()).toBe('inside'); f.controller.back(); tree = render();
  expect(one(tree, 'testID', 'day-query').props.value).toBe('하루 책방 산책'); expect(day.recommend).toHaveBeenCalledOnce(); f.controller.dispose();
});
it('an incomplete day can be completed through the existing time sheet while its original PARTIAL label remains visible', async () => {
  const {nativeDayFixture} = await import('./day-itinerary-test-fixtures'); const {NativeDayController} = await import('./day-itinerary-controller');
  const {DayItineraryScreen} = await import('./day-itinerary-screen'); const {TimePickerSheet} = await import('./date-time-sheet');
  const day = nativeDayFixture(NativeDayController); day.store.next = {...day.store.next, status: 'PARTIAL', timetable: null};
  const f = nativeCourseFixture({day: day.port}); f.controller.openRecommendation(); await tick(); await f.controller.day.recommend();
  const render = () => hooks.render(() => {const tree = DayItineraryScreen({flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login}); elements(tree, e => Boolean(e.props.ref)).forEach(e => {e.props.ref.current = {focus: host.focus};}); return tree;});
  let tree = render(); expect(renderedText(tree)).toContain('아직 완성되지 않은 추천'); expect(one(tree, 'testID', 'day-save').props.disabled).toBe(false);
  one(tree, 'testID', 'day-save').props.onPress(); tree = render(); expect(one(tree, 'testID', 'day-toast').props.notice).toMatchObject({message: '방문 시각을 정해주세요', action: {label: '시작 시각 정하기'}});
  one(tree, 'testID', 'day-toast').props.onAction(); tree = render(); expect(one(tree, 'testID', 'day-toast').props.notice).toBeNull();
  elements(tree, e => e.type === TimePickerSheet)[0]!.props.onApply('09:00'); tree = render();
  expect(one(tree, 'testID', 'day-save').props.disabled).toBe(false); expect(day.recommend).toHaveBeenCalledOnce(); f.controller.dispose();
});

describe('recommendation and day plan screens in English mode', () => {
  afterEach(() => restoreKoreanMode());
  const rules: ExpandRules = {
    skip: ['CourseIcon', 'RoundIcon', 'DpIcon', 'CheckboxMark', 'RecommendationPhoto', 'CourseStopThumbnail', 'CoursePlacePhoto'],
    replace: new Map<unknown, (props: never) => unknown>([
      // 사진 조회 결과를 받아 카드를 그리는 render prop이다. 사진 없이 카드만 그린다.
      [RecommendationCards, (props: Parameters<typeof RecommendationCards>[0]) =>
        (RecommendationCards(props).props.children as (images: object, fail: () => void) => unknown)({}, vi.fn())],
      // 사진 조회를 감싸는 provider다. 글자는 children이 그린다.
      [CoursePlaceImages, (props: { children?: unknown }) => props.children],
    ]),
  };
  /** 화면에 표시되는 문자열. `header`는 받은 `title`을 스스로 번역해 그린다. */
  const shown = (render: () => unknown) => shownStrings(hooks.render(() => expandWith(render(), rules)), { textHosts: ['text'], translatedProps: ['title'] });
  const both = (render: () => unknown) => {
    const korean = shown(render);
    installEnglishMode([englishCopy]);
    const english = shown(render);
    restoreKoreanMode();
    return { korean, english };
  };
  // 저장된 취향 문장은 사용자가 예전에 직접 쓴 글이다.
  const SAVED_TASTE = '조용한 카페와 전시를 좋아해요.';

  it('shows the recommendation request and result in English and keeps the place name, address and reason as written', async () => {
    // 장소 이름·주소·추천 이유가 다른 화면의 UI 문구와 같은 값이다.
    const lookalike: NativeRecommendationResult = { kind: 'success', value: { status: 'READY', mode: 'COURSE', scope: 'MY_PLACES', method: 'AI', items: [
      { placeId: '10000000-0000-4000-8000-000000000001', cardId: CARD_IDS[0], placeName: '설정 닫기', address: '저장됨', reason: '카페' },
    ] } };
    const f = nativeCourseFixture({ recommend: async () => lookalike }); f.controller.openRecommendation(); await tick();
    const render = () => RecommendationScreen({ flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login });
    const input = both(render);
    expect(untranslated(input.english, [SAVED_TASTE])).toEqual([]);
    expect(input.english).toEqual(expect.arrayContaining([
      'Create a plan', 'Back', 'Get recommendations', 'Choose myself', 'A day that fits my tastes', 'My tastes', 'Edit my tastes',
      'What you want today · optional', 'What you want today, optional', "Anything you'd like just for today?\ne.g. I'd like a sweet dessert.",
      'Recommendation conditions', 'My saved places · Any area · Cafe', 'Recommend from my tastes',
    ]));
    expect(countOf(input.korean, SAVED_TASTE)).toBe(1);
    expect(countOf(input.english, SAVED_TASTE)).toBe(1);

    await f.controller.requestRecommendation(); hooks.reset();
    const output = both(render);
    expect(output.english).toEqual(expect.arrayContaining([
      'How about going like this?', '1 place found in your saved places.', 'Continue with this course', 'Change conditions',
      'Set the name and order on the next screen.\nCheck whether a place is open before you visit.',
    ]));
    for (const translated of ['Close 설정', 'Saved', 'Cafe']) expect(output.english).not.toContain(translated);
    expect(untranslated(output.english, ['설정 닫기', '저장됨', '카페', SAVED_TASTE])).toEqual([]);
    for (const content of ['설정 닫기', '저장됨', '카페']) {
      expect(countOf(output.korean, content), content).toBe(1);
      expect(countOf(output.english, content), content).toBe(1);
    }
    f.controller.dispose();
  });

  it('shows the day plan request and draft in English and keeps the recommended places as written', async () => {
    const {nativeDayFixture} = await import('./day-itinerary-test-fixtures');
    const {NativeDayController} = await import('./day-itinerary-controller');
    const {DayItineraryScreen} = await import('./day-itinerary-screen');
    const {dayResponse, ownedDayItem} = await import('./day-itinerary-test-fixtures');
    const day = nativeDayFixture(NativeDayController), f = nativeCourseFixture({day: day.port});
    // 추천받은 장소의 이름·주소·추천 이유와 서버의 추천 안내가 UI 문구와 같은 값이다.
    day.store.next = { ...dayResponse([{ ...ownedDayItem(), name: '저장됨', address: '닫기', reason: '카페' }, ownedDayItem(1)]),
      issues: [{ code: 'TIME_ASSUMED', message: '다시 시도' }] } as never;
    f.controller.openRecommendation(); await tick();
    const render = () => DayItineraryScreen({flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login});
    const input = both(render);
    expect(untranslated(input.english, [SAVED_TASTE])).toEqual([]);
    expect(input.english).toEqual(expect.arrayContaining([
      'What kind of day\nwould you like?', "The place or day plan you'd like recommended", 'e.g. Lunch in Seongsu, then Seoul Forest and a bookshop',
      'Dinner at an old Euljiro spot', 'Fill in the example: Dinner at an old Euljiro spot', 'Area ', '· optional', 'Area for recommendations',
      'Where should we look?', 'My saved places', 'All places', 'Get recommendations', "I'll choose from my saved places",
    ]));
    // 예시 칩은 표시 언어로 보이지만 누르면 언어와 무관하게 같은 원문이 입력된다.
    installEnglishMode([englishCopy]); hooks.reset();
    one(hooks.render(render), 'accessibilityLabel', 'Fill in the example: Dinner at an old Euljiro spot').props.onPress();
    expect(f.controller.getSnapshot().day.input.query).toBe('을지로 노포 저녁');
    restoreKoreanMode(); f.controller.day.input({ query: '' });

    hooks.reset();
    let tree = hooks.render(render); one(tree, 'testID', 'day-query').props.onChangeText('하루 책방 산책'); one(tree, 'label', '전체 장소').props.onPress();
    one(hooks.render(render), 'testID', 'day-recommend').props.onPress(); await tick(); hooks.reset();
    const content = [...hangulValues(f.controller.getSnapshot().day.result), ...hangulValues(f.controller.getSnapshot().day.draft), '하루 책방 산책', SAVED_TASTE];
    const draft = both(render);
    expect(untranslated(draft.english, content)).toEqual([]);
    expect(draft.english).toEqual(expect.arrayContaining([
      'Day plan draft', 'Plan name', 'Date 2026-11-14', 'Sat, November 14', 'Start time 10:00', '2 places',
      '저장됨 Edit time and length of stay', '30 min stay', 'Estimated travel 15 min',
      "Travel times are estimates, and opening hours aren't confirmed", 'Edit order and times', 'Save plan',
    ]));
    expect(draft.korean).toEqual(expect.arrayContaining(['저장됨 시간·머무는 시간 편집', '30분 머무름', '예상 이동 15분', '날짜 2026-11-14', '시작 시각 10:00']));
    for (const value of ['저장됨', '다시 시도', '저장 장소 1']) {
      expect(countOf(draft.korean, value), value).toBeGreaterThan(0);
      expect(countOf(draft.english, value), value).toBe(countOf(draft.korean, value));
    }
    for (const translated of ['Saved', 'Try again', 'Saved Edit time and length of stay']) expect(draft.english).not.toContain(translated);

    // 영어 모드에서 추천받아도 일정 이름의 기본값과 입력 칸의 값은 같다. 저장·요청되는 값이기 때문이다.
    installEnglishMode([englishCopy]); hooks.reset();
    f.controller.day.conditions(); f.controller.recommendationConditions();
    one(hooks.render(render), 'testID', 'day-recommend').props.onPress(); await tick(); hooks.reset();
    expect(f.controller.getSnapshot().day.draft?.name).toBe('나의 하루 일정');
    expect(one(hooks.render(render), 'accessibilityLabel', 'Plan name').props.value).toBe('나의 하루 일정');
    f.controller.dispose();
  });
});
