import { describe, beforeEach, afterEach, expect, it, vi } from 'vitest';
vi.mock('../map', () => ({ RoutePreviewMap: 'route-preview-map' }));
vi.mock('../community-board/ui/board-toast', () => ({ BoardToast: 'board-toast' }));
vi.mock('expo-image', () => ({ Image: 'expo-image' }));
vi.mock('@gorhom/bottom-sheet', () => ({ default: 'bottom-sheet', BottomSheetBackdrop: 'sheet-backdrop', BottomSheetScrollView: 'sheet-scroll', BottomSheetTextInput: 'sheet-input' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }) }));
vi.mock('react-native-gesture-handler', () => ({ GestureHandlerRootView: 'gesture-root', GestureDetector: 'gesture', Gesture: { Pan: () => { const handlers: Record<string, unknown> = {}; const chain: Record<string, any> = { handlers }; for (const key of ['enabled', 'activateAfterLongPress', 'runOnJS', 'onStart', 'onUpdate', 'onFinalize']) chain[key] = (value: unknown) => { handlers[key] = value; return chain; }; return chain; } } }));
import { hooks, elements, renderedText, type TestElement } from '../auth/place-images-lifecycle-test-support';
import type { NativeRecommendationResult } from '../auth';
const host = vi.hoisted(() => ({ announce: vi.fn(), dismiss: vi.fn(), focus: vi.fn(), back: null as null | (() => boolean) }));
vi.mock('react', async original => ({ ...await original<typeof import('react')>(), useState: hooks.useState.bind(hooks),
  useRef: hooks.useRef.bind(hooks), useEffect: hooks.useEffect.bind(hooks) }));
vi.mock('react-native', () => ({ View: 'view', Image: 'image', TextInput: 'input', ScrollView: 'scroll', Pressable: 'button', KeyboardAvoidingView: 'keyboard',
  ActivityIndicator: 'activity', Modal: 'modal', RefreshControl: 'refresh', Platform: { OS: 'ios' }, StyleSheet: { create: (value: unknown) => value },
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
import { CARD_IDS, NOW, nativeCourseFixture, tick } from './course-test-fixtures';
import type { NativeCourseFlow } from './use-native-course-flow';
import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { translateText } from '../../components/ui/localization';
import { englishCopy } from './copy.en';
import { expandWith, shownStrings, untranslated, type ExpandRules } from './english-mode.test-support';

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
beforeEach(() => { hooks.reset(); vi.clearAllMocks(); vi.spyOn(Date, 'now').mockReturnValue(NOW); });
afterEach(() => { hooks.reset(); vi.restoreAllMocks(); vi.useRealTimers(); });

import { PreferenceScreen, PreferenceSummary } from './preference-screen';
const preferenceScreen = (f: ReturnType<typeof nativeCourseFixture>) => hooks.render(() => { const tree = PreferenceScreen({ flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login }); elements(tree, e => Boolean(e.props.ref)).forEach(e => { e.props.ref.current = { focus: host.focus }; }); return tree; });

it('renders 3–5 keyword choices and saves the exact existing text field', async () => {
  const f = nativeCourseFixture(); f.store.preferenceText = ''; f.controller.openRecommendation(); await tick();
  let tree = preferenceScreen(f);
  expect(renderedText(tree)).toContain('어떤 곳을 좋아하세요?');
  expect(one(tree, 'testID', 'preference-submit').props.disabled).toBe(true);
  one(tree, 'accessibilityLabel', '카페 취향 더 보기').props.onPress(); tree = preferenceScreen(f);
  for (const id of ['quiet', 'cozy', 'latte']) { one(tree, 'testID', 'preference-keyword-' + id).props.onPress(); tree = preferenceScreen(f); }
  expect(one(tree, 'testID', 'preference-submit').props.disabled).toBe(false);
  for (const id of ['dessert', 'solo']) { one(tree, 'testID', 'preference-keyword-' + id).props.onPress(); tree = preferenceScreen(f); }
  expect(one(tree, 'testID', 'preference-keyword-vintage').props.disabled).toBe(true);
  one(tree, 'testID', 'preference-submit').props.onPress(); await tick(); hooks.reset();
  expect(f.store.preferenceText).toBe('선호하는 취향: 조용한 공간, 아늑한 공간, 라떼, 디저트, 혼자 쉬기 좋은 곳.');
  tree = screen(f); expect(one(tree, 'testID', 'recommendation-query').props.value).toBe('');
  expect(one(tree, 'label', '내 취향으로 추천받기').props.disabled).toBe(false); f.controller.dispose();
});

it('connects summary edit through retained pages and uses the same dirty Back guard', async () => {
  const f = nativeCourseFixture(); f.controller.openRecommendation(); await tick();
  const summary = elements(screen(f), e => e.type === PreferenceSummary)[0]!;
  const content = PreferenceSummary(summary.props as Parameters<typeof PreferenceSummary>[0]);
  expect(one(content, 'accessibilityLabel', '내 취향 수정').props.style).toMatchObject({ minHeight: 44 });
  one(content, 'accessibilityLabel', '내 취향 수정').props.onPress(); hooks.reset();
  let tree = preferenceScreen(f); one(tree, 'label', '키워드로 바꾸기').props.onPress(); tree = preferenceScreen(f); one(tree, 'testID', 'preference-keyword-quiet').props.onPress();
  const pages = NativeCoursePages({ flow: flow(f), PageStack: 'stack' as never, onOpenAuth: login });
  expect(pages.props.pages.map((p: { id: string }) => p.id)).toEqual(['home', 'recommendation', 'preference']);
  expect(f.controller.backKind()).toBe('discard');
  f.controller.discardAndReturn(); expect(f.controller.getSnapshot().preference.draft).toBe(f.store.preferenceText);
  f.controller.dispose();
});

it('shows loading/read failure and unknown storage with explicit, non-writing actions', async () => {
  let next: import('../auth').NativePreferenceResult = { kind: 'unavailable', outcomeUnknown: false };
  const f = nativeCourseFixture({ preference: async () => next }); f.controller.openRecommendation();
  let tree = preferenceScreen(f); expect(one(tree, 'testID', 'preference-submit').props.disabled).toBe(true);
  await tick(); tree = preferenceScreen(f); expect(renderedText(tree)).toContain('취향을 불러오지 못했어요');
  next = { kind: 'success', preferenceText: '' }; one(tree, 'testID', 'preference-submit').props.onPress(); await tick();
  for (const id of ['quiet', 'cozy', 'latte'] as const) f.controller.togglePreferenceKeyword(id); next = { kind: 'transport', reason: 'network', outcomeUnknown: true };
  await f.controller.savePreference(); tree = preferenceScreen(f);
  expect(one(tree, 'testID', 'preference-keyword-quiet').props.disabled).toBe(true);
  expect(one(tree, 'label', '저장 상태 다시 확인').props.disabled).toBe(false);
  expect(f.controller.preferenceBackBlocked()).toBe(true); f.controller.dispose();
});

it('exposes expanded choices, retains selected extras when collapsed, and restores old extra selections without writing', async () => {
  const f = nativeCourseFixture();
  f.store.preferenceText = '선호하는 취향: 조용한 공간, 핸드드립 커피, 식물이 있는 공간.';
  f.controller.openRecommendation(); await tick(); f.controller.editPreference();
  preferenceScreen(f); let tree = preferenceScreen(f);
  expect(one(tree, 'accessibilityLabel', '분위기와 공간 접기').props.accessibilityState.expanded).toBe(true);
  expect(one(tree, 'accessibilityLabel', '카페 취향 접기').props.accessibilityState.expanded).toBe(true);
  one(tree, 'accessibilityLabel', '카페 취향 접기').props.onPress(); tree = preferenceScreen(f);
  expect(one(tree, 'testID', 'preference-keyword-hand_drip').props.accessibilityState.checked).toBe(true);
  expect(elements(tree, e => e.props.testID === 'preference-keyword-latte')).toHaveLength(0);
  one(tree, 'accessibilityLabel', '카페 취향 더 보기').props.onPress(); tree = preferenceScreen(f);
  expect(one(tree, 'testID', 'preference-keyword-latte').props.disabled).toBe(false);
  one(tree, 'testID', 'preference-keyword-coffee').props.onPress(); tree = preferenceScreen(f);
  one(tree, 'testID', 'preference-keyword-japanese_food').props.onPress(); tree = preferenceScreen(f);
  expect(one(tree, 'testID', 'preference-keyword-modern').props.disabled).toBe(true);
  expect(f.store.preferenceText).toBe('선호하는 취향: 조용한 공간, 핸드드립 커피, 식물이 있는 공간.');
  f.controller.discardAndReturn(); f.controller.dispose();
});

describe('preference screen in English mode', () => {
  afterEach(() => restoreKoreanMode());
  const rules: ExpandRules = { skip: ['CourseIcon', 'RoundIcon', 'DpIcon'] };
  const shown = (f: ReturnType<typeof nativeCourseFixture>) => shownStrings(
    hooks.render(() => expandWith(PreferenceScreen({ flow: flow(f), onBack: () => f.controller.back(), onOpenAuth: login }), rules)),
    { textHosts: ['text'], translatedProps: ['title'] },
  );
  /** 키워드 세 개를 골라 저장한다. `라떼`는 화면 문구(`label`)와 저장 값(`phrase`)이 같은 키워드다. */
  const chooseAndSave = async () => {
    const f = nativeCourseFixture(); f.store.preferenceText = ''; f.controller.openRecommendation(); await tick();
    let tree = preferenceScreen(f);
    one(tree, 'accessibilityLabel', translateText('카페 취향') + ' ' + translateText('더 보기')).props.onPress(); tree = preferenceScreen(f);
    for (const id of ['quiet', 'cozy', 'latte']) { one(tree, 'testID', 'preference-keyword-' + id).props.onPress(); tree = preferenceScreen(f); }
    const strings = shown(f);
    one(preferenceScreen(f), 'testID', 'preference-submit').props.onPress(); await tick(); hooks.reset();
    const saved = f.store.preferenceText;
    f.controller.dispose();
    return { strings, saved };
  };

  it('shows the keyword choices in English', async () => {
    installEnglishMode([englishCopy]);
    const { strings } = await chooseAndSave();

    expect(untranslated(strings, [])).toEqual([]);
    expect(strings).toEqual(expect.arrayContaining([
      'Choose my tastes', 'Back', 'What kind of places do you like?', "Pick 3–5 words you like.\nWe'll find places close to your tastes.",
      'Mood and space', 'Mood and space More', 'Quiet', 'Cozy', 'How you spend the time', 'Cafe tastes', 'Cafe tastes Collapse', 'Latte', 'Coffee',
      'Food tastes', 'Korean food', 'You can pick 2 more', '3 / 5 selected', ' · you can change them after saving', 'Save tastes and continue',
    ]));
  });

  it('saves the same preference sentence in Korean and English, with a keyword whose label equals its phrase', async () => {
    const korean = await chooseAndSave();
    installEnglishMode([englishCopy]);
    const english = await chooseAndSave();

    expect(korean.saved).toBe('선호하는 취향: 조용한 공간, 아늑한 공간, 라떼.');
    expect(english.saved).toBe(korean.saved);
    // 화면에는 영어 문구가 보인다. 저장 값은 그와 무관하다.
    expect(english.strings).toContain('Latte');
    expect(english.strings).not.toContain('라떼');
    expect(korean.strings).toContain('라떼');
  });
});
