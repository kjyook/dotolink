import { afterEach, expect, it, vi } from 'vitest';
vi.mock('../map', () => ({ openNativeNaverMap: () => {}, RoutePreviewMap: 'route-preview-map' }));
vi.mock('../community-board/ui/board-toast', () => ({ BoardToast: 'board-toast' }));
vi.mock('expo-image', () => ({ Image: 'expo-image' }));
vi.mock('@gorhom/bottom-sheet', () => ({ default: 'bottom-sheet', BottomSheetFooter: 'sheet-footer', BottomSheetBackdrop: 'sheet-backdrop', BottomSheetScrollView: 'sheet-scroll', BottomSheetTextInput: 'sheet-input' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }) }));
vi.mock('react-native-gesture-handler', () => ({ GestureHandlerRootView: 'gesture-root', GestureDetector: 'gesture', Gesture: { Pan: () => { const handlers: Record<string, unknown> = {}; const chain: Record<string, any> = { handlers }; for (const key of ['enabled', 'activateAfterLongPress', 'runOnJS', 'onStart', 'onUpdate', 'onFinalize']) chain[key] = (value: unknown) => { handlers[key] = value; return chain; }; return chain; } } }));
import { hooks, elements, renderedText } from '../auth/place-images-lifecycle-test-support';
import type { useNativeAuth } from '../auth';
type NativeAuthContextValue = ReturnType<typeof useNativeAuth>;

// Hook scheduling only is adapted for this Node test. Provider, platform, vault,
// Auth runtime/API and recommendation requester all execute their production code.
const host = vi.hoisted(() => ({
  fetch: vi.fn<typeof fetch>(), secure: new Map<string, string>(), local: new Map<string, string>(),
  alertButtons: [] as Array<{ text: string; onPress?: () => void }>,
  auth: null as NativeAuthContextValue | null, effects: [] as Array<() => void>, appState: null as null | ((state: string) => void),
}));
vi.mock('react', async () => ({
  ...await vi.importActual<typeof import('react')>('react'), useContext: (context: object) => contextValues.has(context) ? contextValues.get(context) : host.auth,
  useState: (v: unknown) => activeHooks.useState(v), useRef: (v: unknown) => activeHooks.useRef(v), useMemo: (fn: () => unknown, deps?: unknown[]) => activeHooks.useMemo(fn, deps),
  useCallback: (fn: unknown) => fn, useEffect: (fn: () => void, deps?: unknown[]) => activeHooks.useEffect(fn, deps), useLayoutEffect: (fn: () => void, deps?: unknown[]) => activeHooks.useEffect(fn, deps),
  useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
}));
vi.mock('react-native', () => ({
  Platform: { OS: 'ios', Version: '17.4' }, useWindowDimensions: () => ({ width: 375, height: 667, fontScale: 1, scale: 2 }),
  ActivityIndicator: 'activity', View: 'view', Image: 'image', TextInput: 'input', ScrollView: 'scroll', Pressable: 'button', KeyboardAvoidingView: 'keyboard',
  AccessibilityInfo: { announceForAccessibility() {}, setAccessibilityFocus() {}, isReduceMotionEnabled: async () => false, addEventListener: () => ({ remove() {} }) }, findNodeHandle: () => 1, BackHandler: { addEventListener: () => ({ remove() {} }) }, Alert: { alert: (_title: string, _message: string, buttons: typeof host.alertButtons) => { host.alertButtons = buttons; } }, InteractionManager: { runAfterInteractions: (fn: () => void) => { fn(); return { cancel() {} }; } }, Modal: 'modal', RefreshControl: 'refresh', Keyboard: { dismiss() {} }, StyleSheet: { create: (v: unknown) => v },
  AppState: { currentState: 'active', addEventListener: (_: string, callback: (state: string) => void) => { host.appState = callback; return { remove() {} }; } },
  Linking: { getInitialURL: async () => null, addEventListener: () => ({ remove() {} }) },
}));
vi.mock('../auth/apple-authentication-platform', () => ({ createAppleAuthenticationPort: () => undefined }));
vi.mock('expo/fetch', () => ({ fetch: host.fetch }));
vi.mock('expo-crypto', () => ({ getRandomBytesAsync: async (length: number) => new Uint8Array(length), digest: async () => new Uint8Array(32).buffer, CryptoDigestAlgorithm: { SHA256: 'SHA-256' } }));
vi.mock('expo-secure-store', () => ({
  WHEN_UNLOCKED_THIS_DEVICE_ONLY: 'device-only', isAvailableAsync: async () => true,
  getItemAsync: async (key: string) => host.secure.get(key) ?? null,
  setItemAsync: async (key: string, value: string) => { host.secure.set(key, value); },
  deleteItemAsync: async (key: string) => { host.secure.delete(key); },
}));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: {
  getItem: async (key: string) => host.local.get(key) ?? null,
  setItem: async (key: string, value: string) => { host.local.set(key, value); },
} }));
vi.mock('expo-web-browser', () => ({ WebBrowserResultType: { CANCEL: 'cancel', DISMISS: 'dismiss' } }));

vi.mock('../../components/ui', () => ({ Text: 'text', Button: 'action', Surface: 'surface' }));
vi.mock('../../components/layout/feature-header', () => ({ FeatureHeader: (props: any) => ({ type: 'header', props: { ...props, children: [props.leading, props.children] } }), DotoLinkLogo: 'logo' }));
// Load the production public exports used by this feature without evaluating
// unrelated Native-only barrel exports in Node.
vi.mock('../auth', async () => ({ ...await import('../auth/auth-provider'),
  ...await import('../auth/course-schedule-request/contract'), ...await import('../auth/course-schedule-request/request'), ...await import('../auth/recommendation-request/contract'), ...await import('../auth/recommendation-preference-request/contract'),
  ...await import('../auth/saved-place-images-query') }));
import { NativeAuthProvider } from '../auth';
import { useNativeCourseFlow, type NativeCourseFlow } from './use-native-course-flow';
import { PreferenceScreen } from './preference-screen';
import { RecommendationScreen } from './recommendation-screen';
import { NativeCoursePages } from './execution-queue-screen';
import { SavedPlaceCardDetailFeature } from '../saved-place-card-detail/saved-place-card-detail-feature';
import { createScheduleTransport } from './verification/synthetic-transport';
import { dayResponse, dayDetail, externalDayItem, ownedDayItem, DAY_CONTEXT, DAY_PROOF, DAY_NOW } from './day-itinerary-test-fixtures';
import { CARD_IDS, tick } from './course-test-fixtures';
const json = (value: unknown) => new Response(JSON.stringify(value), { headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
const opaque = 'A'.repeat(43);
let activeHooks = hooks;
const fibers = new Map<string, typeof hooks>();
const visited = new Set<string>();
function fiber(key: string, render: () => unknown) {
  visited.add(key);
  let runtime = fibers.get(key); if (!runtime) { runtime = { ...hooks, slots: [], effects: [], cursor: 0, dirty: false }; fibers.set(key, runtime); }
  const previous = activeHooks; activeHooks = runtime; try { return runtime.render(render); } finally { activeHooks = previous; }
}
const renderedProps = new Map<string, any>();
const contextValues = new Map<object, unknown>();
const expandedComponents = new Set(['FeatureHeader', 'DayItineraryScreen', 'NativeCoursePages', 'CourseScheduleScreen', 'PreferenceScreen', 'PreferenceSummary', 'RecommendationScreen', 'RecommendationAction', 'CreationMethodSelector', 'LibraryPickerSheet', 'OrderedPlaces', 'DatePickerSheet', 'TimePickerSheet', 'Wheel', 'ScheduleSheet', 'ScheduleSheetFooter', 'SavedPlaceCardDetailFeature', 'NativeSavedPlaceCardDetailSession', 'SavedPlaceCardDetailScreen', 'AppBar', 'IconButton', 'Failure']);
function expand(node: any, path = 'screen'): any {
  if (Array.isArray(node)) return node.map((child, i) => expand(child, path + '/' + i));
  if (!node || typeof node !== 'object' || !('props' in node)) return node;
  if (node.type?.$$typeof === Symbol.for('react.context') && 'value' in node.props) {
    const hadValue = contextValues.has(node.type), previous = contextValues.get(node.type);
    contextValues.set(node.type, node.props.value);
    try { return expand(node.props.children, path + '/provider'); }
    finally { if (hadValue) contextValues.set(node.type, previous); else contextValues.delete(node.type); }
  }
  if (typeof node.type === 'function' && expandedComponents.has(node.type.name)) { renderedProps.set(node.type.name, node.props); return expand(fiber(path + ':' + node.type.name, () => node.type(node.props)), path + ':' + node.type.name); }
  if (node.type === 'modal' && !node.props.visible) return null;
  const footer = node.type === 'bottom-sheet' && node.props.footerComponent ? { type: node.props.footerComponent, props: {} } : null;
  return { ...node, props: { ...node.props, children: (() => { const children = expand([node.props.children, footer], path + '/children'); return node.props.style?.display === 'none' ? null : children; })(), ...(node.props.footer ? { footer: expand(node.props.footer, path + '/footer') } : {}) } };
}
function find(tree: unknown, key: string, value: unknown) {
  const matches = elements(tree, e => e.props[key] === value); expect(matches, key + '=' + String(value)).toHaveLength(1); return matches[0]!;
}
afterEach(() => { for (const runtime of fibers.values()) runtime.reset(); fibers.clear(); renderedProps.clear(); activeHooks = hooks; hooks.reset(); host.secure.clear(); host.local.clear(); host.fetch.mockReset(); host.auth = null; host.appState = null; vi.unstubAllGlobals(); vi.unstubAllEnvs(); vi.restoreAllMocks(); });

it('connects the production AuthProvider/platform/runtime/requester to the actual flow hook, screen and course draft', async () => {
  vi.stubGlobal('__DEV__', true); vi.stubGlobal('fetch', host.fetch);
  vi.stubEnv('EXPO_PUBLIC_PINPOP_API_BASE_URL', 'https://api.pinpop.test');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN', 'https://native.pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN', 'https://pinpop.example');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI', 'https://native.pinpop.example/auth/kakao/native');
  vi.stubEnv('EXPO_PUBLIC_PINPOP_PLACE_PROFILE', '');
  host.local.set('pinpop.auth.install.v1', '1');
  host.secure.set('pinpop.auth.v1', JSON.stringify({ schemaVersion: '1', refresh: { refreshToken: 'pp_rt_v1.' + opaque, pendingRequestId: null }, handoff: null }));
  let preferenceText = ''; const preferenceMethods: string[] = [];
  const requests: Array<{ path: string; body: unknown }> = [];
  host.fetch.mockImplementation(async (url, init) => {
    const path = new URL(String(url)).pathname;
    if (path === '/api/v1/recommendation-preferences') {
      preferenceMethods.push(init!.method!);
      if (init!.method === 'PUT') preferenceText = JSON.parse(String(init!.body)).preferenceText;
      return json({ preferenceText });
    }
    if (path.startsWith('/api/v1/recommendations/')) {
      requests.push({ path, body: JSON.parse(String(init!.body)) });
      return json({ status: 'READY', scope: path.endsWith('/my-places') ? 'MY_PLACES' : 'ALL_PLACES', mode: 'COURSE', method: 'AI', items: [
        { placeId: '10000000-0000-4000-8000-000000000001', cardId: CARD_IDS[0], placeName: '산책길', address: null, reason: '천천히 걸어요.' },
      ] });
    }
    if (path === '/api/v1/auth/bootstrap') return json({ schemaVersion: '1', provider: 'kakao', enabled: true, channelReady: true,
      policy: { termsVersion: '2026-08-01', privacyVersion: '2026-08-01', termsPath: '/legal/terms/2026-08-01', privacyPath: '/legal/privacy/2026-08-01' } });
    if (path === '/api/v1/auth/session/refresh') return json({ kind: 'session-issued', accessToken: 'pp_at_v1.' + opaque, refreshToken: 'pp_rt_v1.' + opaque,
      accessExpiresAt: new Date(Date.now() + 900_000).toISOString(), refreshIdleExpiresAt: new Date(Date.now() + 86_400_000).toISOString(), sessionAbsoluteExpiresAt: new Date(Date.now() + 604_800_000).toISOString() });
    if (path === '/api/v1/auth/native-sessions/confirm') return new Response(null, { status: 204 });
    if (path === '/api/v1/auth/me') return json({ schemaVersion: '1', state: 'authenticated', provider: 'kakao', policyAcceptanceRequired: false });
    // Existing course reads are exercised with their own fixture below. An
    // unrelated home read cannot create recommendation authority or a retry.
    return new Response(null, { status: 404 });
  });
  let flow!: NativeCourseFlow;
  const onReturnTarget = () => {};
  const render = () => hooks.render(() => {
    host.auth = NativeAuthProvider({ children: null, onReturnTarget }).props.value;
    flow = useNativeCourseFlow({ visible: true });
    return (flow.state.view.kind === 'preference' ? PreferenceScreen : RecommendationScreen)({ flow, onBack: () => flow.controller.back(), onOpenAuth() {} });
  });
  render(); await vi.waitFor(() => expect(host.auth!.currentAccessToken()).not.toBeNull()); await tick(); render();
  await vi.waitFor(() => { render(); expect(flow.available).toBe(true); });
  expect(requests).toHaveLength(0); flow.controller.openRecommendation();
  await vi.waitFor(() => { render(); expect(flow.state.preference.phase).toBe('input'); });
  let tree = render();
  expect(elements(tree, e => e.props.testID === 'preference-submit')[0]!.props.disabled).toBe(true);
  for (const id of ['quiet', 'modern', 'coffee']) { elements(tree, e => e.props.testID === 'preference-keyword-' + id)[0]!.props.onPress(); tree = render(); }
  elements(tree, e => e.props.testID === 'preference-submit')[0]!.props.onPress();
  await vi.waitFor(() => { render(); expect(flow.state.view.kind).toBe('recommendation'); });
  tree = render(); expect(requests).toHaveLength(0);
  expect(elements(tree, e => e.props.testID === 'recommendation-query')[0]!.props.value).toBe('');
  elements(tree, e => e.props.testID === 'submit-recommendation')[0]!.props.onPress();
  await vi.waitFor(() => expect(flow.controller.getSnapshot().recommendation.phase).toBe('ready')); tree = render();
  expect(requests).toEqual([{ path: '/api/v1/recommendations/my-places', body: { query: '', mode: 'COURSE', region: '', category: 'CAFE' } }]);
  expect(preferenceMethods).toEqual(['GET', 'PUT']);
  flow.controller.recommendationConditions(); flow.controller.setRecommendationInput({ query: '오늘은 산책' });
  await flow.controller.requestRecommendation(); tree = render();
  expect(requests[1]!.body).toEqual({ query: '오늘은 산책', mode: 'COURSE', region: '', category: 'CAFE' });
  expect(preferenceMethods).toEqual(['GET', 'PUT']);
  expect(preferenceText).toBe('선호하는 취향: 조용한 공간, 모던한 분위기, 커피.');
  elements(tree, e => e.props.label === '이 코스로 계속')[0]!.props.onPress();
  expect(flow.controller.getSnapshot().courseDraft).toMatchObject({ name: '', cardIds: [CARD_IDS[0]] });
  expect(host.fetch.mock.calls.filter(([, init]) => init?.method === 'POST' && String(init.body).includes('cardIds'))).toHaveLength(0);
  expect([...host.secure.values(), ...host.local.values()].join()).not.toContain('선호하는 취향: 조용한 공간, 모던한 분위기, 커피.');
  flow.controller.recommendationConditions(); flow.controller.editPreference();
  flow.controller.setPreferenceDraft('보존할 취향 초안'); render();
  const beforeEpoch = host.auth!.currentSavedPlacePrincipalEpoch();
  host.appState!('background'); render();
  expect(host.auth!.currentSavedPlacePrincipalEpoch()).toBeGreaterThan(beforeEpoch);
  host.appState!('active');
  await vi.waitFor(() => { render(); expect(flow.available).toBe(true); expect(flow.state.preference.phase).toBe('input'); });
  expect(flow.state.preference.draft).toBe('보존할 취향 초안');
  expect(flow.state.recommendation.input.query).toBe('오늘은 산책');
  expect(preferenceMethods).toEqual(['GET', 'PUT', 'GET']);
  expect(requests).toHaveLength(2);
  // The unchanged course mutation/receipt/date flow is tested with the same
  // real controller in course-recommendation.test.ts, without live APIs.
  flow.controller.dispose();
});

it.each([false, true])('completes production Provider→screens→requesters→detail→course→schedule with legacy=%s', async legacy => {
  vi.stubGlobal('__DEV__', true); vi.stubGlobal('fetch', host.fetch);
  for (const [key, value] of Object.entries({ EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.test', EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: 'https://native.pinpop.example', EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'https://pinpop.example', EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'https://native.pinpop.example/auth/kakao/native', EXPO_PUBLIC_PINPOP_PLACE_PROFILE: 'NAVER_V1' })) vi.stubEnv(key, value);
  host.local.set('pinpop.auth.install.v1', '1');
  host.secure.set('pinpop.auth.v1', JSON.stringify({ schemaVersion: '1', refresh: { refreshToken: 'pp_rt_v1.' + opaque, pendingRequestId: null }, handoff: null }));
  const fixture = createScheduleTransport(legacy);
  let deferPreference = false, completePreference: ((response: Response) => void) | null = null;
  host.fetch.mockImplementation(async (url, init) => {
    const path = new URL(String(url)).pathname;
    if (path === '/api/v1/auth/bootstrap') return json({ schemaVersion: '1', provider: 'kakao', enabled: true, channelReady: true, policy: { termsVersion: '2026-08-01', privacyVersion: '2026-08-01', termsPath: '/legal/terms/2026-08-01', privacyPath: '/legal/privacy/2026-08-01' } });
    if (path === '/api/v1/auth/session/refresh') return json({ kind: 'session-issued', accessToken: 'pp_at_v1.' + opaque, refreshToken: 'pp_rt_v1.' + opaque, accessExpiresAt: new Date(Date.now() + 900_000).toISOString(), refreshIdleExpiresAt: new Date(Date.now() + 86_400_000).toISOString(), sessionAbsoluteExpiresAt: new Date(Date.now() + 604_800_000).toISOString() });
    if (path === '/api/v1/auth/native-sessions/confirm') return new Response(null, { status: 204 });
    if (path === '/api/v1/auth/me') return json({ schemaVersion: '1', state: 'authenticated', provider: 'kakao', policyAcceptanceRequired: false });
    if (deferPreference && path === '/api/v1/recommendation-preferences' && init?.method === 'GET') return new Promise<Response>(resolve => { completePreference = resolve; });
    return fixture.transport(url, init);
  });
  let flow!: NativeCourseFlow;
  const onReturnTarget = () => {};
  const render = () => {
    visited.clear();
    host.auth = (fiber('provider', () => NativeAuthProvider({ children: null, onReturnTarget })) as any).props.value;
    flow = fiber('flow', () => useNativeCourseFlow({ visible: true })) as NativeCourseFlow;
    const tree = expand(<NativeCoursePages flow={flow} onOpenAuth={() => {}} renderPlaceDetail={props => <SavedPlaceCardDetailFeature {...props} onOpenArchiveAuth={() => {}} />} />);
    for (const [key, runtime] of fibers) if (!visited.has(key)) { runtime.reset(); fibers.delete(key); }
    return tree;
  };
  const press = (key: string, value: string) => { const node = find(render(), key, value); expect(node.props.disabled).not.toBe(true); node.props.onPress(); };
  const settle = async (check: () => void) => vi.waitFor(() => { render(); check(); });
  render(); await settle(() => expect(flow.available).toBe(true));
  press('testID', 'create-schedule');
  if (!legacy) {
    await settle(() => expect(flow.state.preference.phase).toBe('input'));
    for (const word of ['quiet', 'modern', 'coffee']) press('testID', 'preference-keyword-' + word);
    press('testID', 'preference-submit');
  }
  await settle(() => expect(flow.state.view.kind).toBe('recommendation'));
  flow.controller.useLegacyRecommendation(); render();
  if (!legacy) {
    press('accessibilityLabel', '뒤로가기'); await settle(() => expect(flow.state.view.kind).toBe('home'));
    press('testID', 'create-schedule'); await settle(() => expect(flow.state.view.kind).toBe('recommendation'));
  flow.controller.useLegacyRecommendation(); render();
    expect(flow.state.preference.keywordIds).toEqual(['quiet', 'modern', 'coffee']);
    expect(fixture.store.requests.filter(r => r.path.endsWith('/recommendation-preferences') && r.method === 'GET')).toHaveLength(2);
  }
  press('testID', 'submit-recommendation');
  await settle(() => expect(flow.state.recommendation.phase).toBe(legacy ? 'empty' : 'ready'));
  if (legacy) {
    press('label', '저장한 장소 직접 고르기');
    press('accessibilityLabel', '내 보관함에서 장소 추가');
    await settle(() => expect(flow.state.reads.library).toBe('ready'));
    find(render(), 'testID', 'library-search').props.onChangeText('카페');
    press('accessibilityLabel', '저장 장소 검색');
    await settle(() => { expect(flow.state.reads.library).toBe('ready'); expect(flow.state.library).toHaveLength(20); });
    for (const item of fixture.items.slice(0, 9)) press('testID', 'place-choice-' + item.cardId);
    press('label', '저장 장소 더 보기'); await settle(() => expect(flow.state.library).toHaveLength(40));
    press('accessibilityLabel', '맛집'); await settle(() => expect(flow.state.reads.library).toBe('ready'));
    find(render(), 'testID', 'library-search').props.onChangeText(''); press('accessibilityLabel', '저장 장소 검색');
    await settle(() => expect(flow.state.library).toHaveLength(2));
    press('testID', 'place-choice-' + fixture.items[40]!.cardId);
    expect(flow.controller.getSnapshot().courseDraft!.cardIds).toHaveLength(10);
    fixture.store.detailFailure = true;
    press('testID', 'place-detail-' + fixture.items[40]!.cardId);
  } else {
    press('label', '이 코스로 계속');
    press('accessibilityLabel', '카페 01 상세 보기');
  }
  const selected = [...flow.controller.getSnapshot().courseDraft!.cardIds], detailId = flow.controller.getSnapshot().placeDetail!.cardId;
  await settle(() => expect(fixture.store.requests.some(r => r.path === '/api/v2/saved-place-card-details/' + detailId)).toBe(true));
  if (legacy) {
    await settle(() => expect(renderedProps.get('SavedPlaceCardDetailScreen')?.state.phase).toBe('DETAIL_GET_FAILED'));
    expect(flow.state.courseDraft!.cardIds).toEqual(selected); fixture.store.detailFailure = false;
    elements(render(), e => typeof e.props.onPress === 'function' && renderedText(e) === '다시 시도')[0]!.props.onPress();
  }
  await settle(() => { const detail = renderedProps.get('SavedPlaceCardDetailScreen')?.state; expect(detail?.phase).toBe('ENRICHMENT_ABSENT'); expect(detail.canonicalCardId).toBe(detailId); });
  if (legacy) {
    const before = { ids: selected, picker: flow.state.picker, search: flow.state.search, category: flow.state.category };
    const epoch = host.auth!.currentSavedPlacePrincipalEpoch();
    host.appState!('background'); render(); expect(host.auth!.currentSavedPlacePrincipalEpoch()).toBeGreaterThan(epoch);
    host.appState!('active');
    await settle(() => { expect(flow.state.view.kind).toBe('places'); expect(flow.state.placeDetail?.cardId).toBe(detailId); });
    expect({ ids: flow.state.courseDraft!.cardIds, picker: flow.state.picker, search: flow.state.search, category: flow.state.category }).toEqual(before);
    await settle(() => expect(renderedProps.get('SavedPlaceCardDetailScreen')?.state.phase).toBe('ENRICHMENT_ABSENT'));
  }

  press('accessibilityLabel', '뒤로');
  await settle(() => expect(flow.state.placeDetail).toBeNull());
  expect(flow.state.courseDraft!.cardIds).toEqual(selected);
  if (legacy) {
    expect(flow.state.picker.open).toBe(true); expect(flow.state.category).toBe('FOOD');
    press('label', '10곳 선택 완료');
    find(render(), 'testID', 'drag-place-' + selected[0]).props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
    expect(flow.controller.getSnapshot().courseDraft!.cardIds[1]).toBe(selected[0]);
    press('testID', 'course-next');
  }
  find(render(), 'accessibilityLabel', '코스 이름').props.onChangeText('My Day');
  press('label', '코스 저장하기');
  await settle(() => expect(flow.state.view.kind).toBe('date'));
  expect(fixture.store.requests.filter(r => r.method === 'POST' && r.path === '/api/v1/saved-place-courses')).toHaveLength(1);
  if (legacy) {
    press('label', '날짜는 나중에 정할게요');
    const confirm = host.alertButtons.find(button => button.text !== '계속 작성' && button.text !== '취소' && button.onPress);
    if (confirm) confirm.onPress!();
    await settle(() => expect(flow.state.view.kind).toBe('course')); expect(fixture.store.schedules).toHaveLength(0);
    press('label', '이 코스로 일정 만들기'); await settle(() => expect(flow.state.view.kind).toBe('date'));
  }
  press('accessibilityLabel', '일정 날짜 고르기');
  // Confirm the currently selected valid date through the real sheet footer.
  elements(render(), e => typeof e.props.label === 'string' && /일로 정하기$/.test(e.props.label))[0]!.props.onPress();
  press('accessibilityLabel', '시작 시간 고르기');
  if (!legacy) find(render(), 'accessibilityLabel', '분').props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
  press('label', legacy ? '시간은 정하지 않을게요' : '오후 12:01로 선택');
  press('label', '일정에 담기');
  await settle(() => expect(fixture.store.schedules).toHaveLength(1));
  expect(fixture.store.schedules[0].startTime).toBe(legacy ? null : '12:01');
  expect(fixture.store.requests.filter(r => r.method === 'POST' && r.path === '/api/v1/saved-place-schedules')).toHaveLength(1);
  expect(fixture.store.requests.filter(r => r.method === 'PUT' && r.path === '/api/v1/recommendation-preferences')).toHaveLength(legacy ? 0 : 1);
  await settle(() => expect(flow.state.view.kind).toBe('schedule'));
  press('accessibilityLabel', '뒤로');
  await settle(() => expect(flow.state.view.kind).toBe('home'));
  await settle(() => expect(flow.state.schedules).toHaveLength(1));
  expect([...host.secure.values(), ...host.local.values()].join()).not.toContain('선호하는 취향:');
  // A late private GET after actual Auth runtime logout cannot restore this draft.
  deferPreference = true; press('testID', 'create-schedule');
  await settle(() => expect(completePreference).not.toBeNull());
  const owner = host.auth!.currentCourseOwnerGeneration(); await host.auth!.clearLocalSession(); render();
  expect(host.auth!.currentCourseOwnerGeneration()).toBeGreaterThan(owner);
  (completePreference as unknown as (response: Response) => void)(json({ preferenceText: fixture.store.preference })); await tick(); render();
  expect(flow.state.courseDraft).toBeNull(); expect(flow.state.placeDetail).toBeNull(); expect(flow.state.preference.saved).toBeNull();
  fixture.controller.dispose(); flow.controller.dispose();
});

it('connects production Auth to day UI, lost card receipt recovery, atomic save, reopen, independent edit/copy/delete without another model request', async () => {
  vi.spyOn(Date, 'now').mockReturnValue(DAY_NOW);
  const crypto = await import('expo-crypto'); let entropy = 0;
  vi.spyOn(crypto, 'getRandomBytesAsync').mockImplementation(async length => new Uint8Array(length).fill(++entropy));
  vi.stubGlobal('__DEV__', true); vi.stubGlobal('fetch', host.fetch);
  for (const [key, value] of Object.entries({EXPO_PUBLIC_PINPOP_API_BASE_URL: 'https://api.pinpop.test', EXPO_PUBLIC_PINPOP_NATIVE_LINK_ORIGIN: 'https://native.pinpop.example', EXPO_PUBLIC_PINPOP_WEB_PUBLIC_ORIGIN: 'https://pinpop.example', EXPO_PUBLIC_PINPOP_NATIVE_CALLBACK_URI: 'https://native.pinpop.example/auth/kakao/native', EXPO_PUBLIC_PINPOP_PLACE_PROFILE: 'NAVER_V1'})) vi.stubEnv(key, value);
  host.local.set('pinpop.auth.install.v1', '1'); host.secure.set('pinpop.auth.v1', JSON.stringify({schemaVersion: '1', refresh: {refreshToken: 'pp_rt_v1.' + opaque, pendingRequestId: null}, handoff: null}));
  const fixture = createScheduleTransport(true), original = dayDetail(), days = new Map<string, typeof original>();
  const requests: {path: string; method: string; body: any; key: string | null}[] = [], cardKeys: {body: string; key: string | null}[] = [];
  const success = (value: unknown, status = 200) => {const body = JSON.stringify(value); return new Response(body, {status, headers: {'Content-Type': 'application/json', 'Content-Length': String(new TextEncoder().encode(body).length), 'Cache-Control': 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff'}});};
  let loseCardReply = true, loseDeleteReply = true, created = 0;
  let deleted: typeof original | null = null;
  host.fetch.mockImplementation(async (url, init) => {
    const u = new URL(String(url)), path = u.pathname, method = init?.method ?? 'GET', body = init?.body ? JSON.parse(String(init.body)) : null, key = new Headers(init?.headers).get('Idempotency-Key');
    requests.push({path, method, body, key});
    if (path === '/api/v1/auth/bootstrap') return json({schemaVersion: '1', provider: 'kakao', enabled: true, channelReady: true, policy: {termsVersion: '2026-08-01', privacyVersion: '2026-08-01', termsPath: '/legal/terms/2026-08-01', privacyPath: '/legal/privacy/2026-08-01'}});
    if (path === '/api/v1/auth/session/refresh') return json({kind: 'session-issued', accessToken: 'pp_at_v1.' + opaque, refreshToken: 'pp_rt_v1.' + opaque, accessExpiresAt: new Date(DAY_NOW + 900_000).toISOString(), refreshIdleExpiresAt: new Date(DAY_NOW + 86400_000).toISOString(), sessionAbsoluteExpiresAt: new Date(DAY_NOW + 604800_000).toISOString()});
    if (path === '/api/v1/auth/native-sessions/confirm') return new Response(null, {status: 204});
    if (path === '/api/v1/auth/me') return json({schemaVersion: '1', state: 'authenticated', provider: 'kakao', policyAcceptanceRequired: false});
    if (path === '/api/v2/recommendations') return success(dayResponse([ownedDayItem(), externalDayItem()]));
    if (path === '/api/v3/place-selection-proofs') return success({saveProof: DAY_PROOF, selectedCandidateIds: body.selections.map((s: any) => s.candidateId), expiresAt: DAY_CONTEXT.expiresAt});
    if (path === '/api/v3/saved-place-cards/from-map') {
      cardKeys.push({body: String(init!.body), key});
      if (loseCardReply) {loseCardReply = false; throw Error('synthetic commit succeeded but reply was lost');}
      return success({schemaVersion: 'map-save.v3', dataEpoch: DAY_CONTEXT.dataEpoch, cardId: ownedDayItem(1).cardId, outcome: 'CREATED', revision: 1, placeId: externalDayItem().publicPlaceId, identityScheme: 'NAVER_LOCAL_PUBLIC_V1'});
    }
    if (path.startsWith('/api/v1/day-itineraries')) {
      const create = method === 'POST', id = create ? created++ === 0 ? original.schedule.scheduleId : '50000000-0000-4000-8000-000000000002' : path.split('/').at(-1)!;
      const previous = days.get(id) ?? original, revision = create ? 1 : previous.schedule.revision + 1;
      const next = {...previous, schedule: {...previous.schedule, scheduleId: id, revision, plannedForDate: body.plannedForDate, startTime: body.stops[0].arrivalTime,
        course: {...previous.schedule.course, name: body.name, courseId: create && created > 1 ? '50000000-0000-4000-8000-000000000003' : previous.schedule.course.courseId}}, timetable: {version: 1 as const, stops: body.stops}};
      days.set(id, next);
      return success({schemaVersion: 'pinpop-day-itinerary-mutation.v1', dataEpoch: DAY_CONTEXT.dataEpoch, action: create ? 'CREATE_DAY_ITINERARY' : 'UPDATE_DAY_ITINERARY', result: {courseId: next.schedule.course.courseId, scheduleId: id, revision}}, create ? 201 : 200);
    }
    if (path.startsWith('/api/v1/saved-place-schedules/') && !path.endsWith('/calendar')) {
      const id = path.split('/').at(-1)!, day = days.get(id);
      if (method === 'DELETE' && (day || deleted)) {deleted = day ?? deleted; days.delete(id); if (loseDeleteReply) {loseDeleteReply = false; throw Error('synthetic delete receipt lost');} return success({schemaVersion: 'saved-place-course.neutral.v2', dataEpoch: DAY_CONTEXT.dataEpoch, action: 'DELETE_SCHEDULE', result: {courseId: deleted!.schedule.course.courseId, scheduleId: id}});}
      if (day && u.searchParams.get('projection') === 'day-itinerary-v1') return success(day);
    }
    return fixture.transport(url, init);
  });
  let flow!: NativeCourseFlow;
  const onReturnTarget = () => {};
  const render = () => {
    visited.clear(); host.auth = (fiber('provider', () => NativeAuthProvider({children: null, onReturnTarget})) as any).props.value;
    flow = fiber('flow', () => useNativeCourseFlow({visible: true})) as NativeCourseFlow;
    const tree = expand(<NativeCoursePages flow={flow} onOpenAuth={() => {}} />);
    for (const [key, runtime] of fibers) if (!visited.has(key)) {runtime.reset(); fibers.delete(key);}
    return tree;
  };
  const settle = async (check: () => void) => vi.waitFor(() => {render(); check();});
  const press = (field: string, value: string) => {const node = find(render(), field, value); expect(node.props.disabled).not.toBe(true); node.props.onPress();};
  render(); await settle(() => expect(flow.available).toBe(true));
  expect(flow.controller.day.enabled()).toBe(true); // Provider configured NAVER after the flow was first constructed.
  press('testID', 'create-schedule'); await settle(() => expect(flow.state.view.kind).toBe('recommendation'));
  find(render(), 'testID', 'day-query').props.onChangeText('점심 먹고 책방 가는 하루'); press('label', '전체 장소');
  press('testID', 'day-recommend'); await settle(() => expect(flow.state.day.phase).toBe('ready'));
  expect(flow.state.view.kind).toBe('recommendation-result'); expect(requests.filter(r => r.path === '/api/v2/recommendations')).toHaveLength(1);
  press('testID', 'day-save'); await settle(() => expect(flow.state.day.phase).toBe('unknown'));
  expect(days.size).toBe(0); const before = flow.state.day.pendingCard;
  host.appState!('background'); render(); host.appState!('active'); await settle(() => expect(flow.available).toBe(true));
  expect(flow.state.day.pendingCard).toEqual(before); expect(flow.state.day.phase).toBe('unknown');
  press('testID', 'day-save'); await settle(() => expect(days.size).toBe(1));
  await settle(() => expect(flow.state.day.detail?.kind).toBe('DAY_ITINERARY'));
  expect(cardKeys).toHaveLength(2); expect(cardKeys[0]).toEqual(cardKeys[1]); expect(before?.key).toBe(cardKeys[1]!.key);
  const savedId = flow.state.day.detail!.schedule.scheduleId;
  expect(renderedText(render())).toContain('10:00'); expect(renderedText(render())).toContain('예상 이동');
  press('label', '일정·시간표 수정'); const draft = flow.controller.getSnapshot().day.draft!;
  find(render(), 'accessibilityLabel', '일정 이름').props.onChangeText('내 시간표'); flow.controller.day.arrival(1, '12:00');
  press('testID', 'day-save'); await settle(() => expect(days.get(savedId)!.schedule.revision).toBe(2));
  await settle(() => expect(flow.state.day.draft).toBeNull()); await settle(() => expect(flow.state.day.detail?.schedule.revision).toBe(2));
  expect(days.get(savedId)!.timetable!.stops[1]!.arrivalTime).toBe('12:00'); expect(draft.items).toHaveLength(2);
  press('label', '이 일정으로 다시 만들기'); press('testID', 'day-save'); await settle(() => expect(days.size).toBe(2));
  await settle(() => expect(flow.state.day.detail?.schedule.scheduleId).not.toBe(savedId));
  const copyId = flow.state.day.detail!.schedule.scheduleId;
  expect(days.get(copyId)!.schedule.course.courseId).not.toBe(days.get(savedId)!.schedule.course.courseId);
  press('label', '일정 삭제'); await settle(() => expect(host.alertButtons.some(button => button.text === '삭제')).toBe(true));
  host.alertButtons.find(button => button.text === '삭제')!.onPress!(); await settle(() => expect(flow.state.operation.phase).toBe('unknown'));
  press('label', '같은 요청으로 삭제 결과 확인'); await settle(() => expect(flow.state.view.kind).toBe('home'));
  expect(days.size).toBe(1); const deletes = requests.filter(r => r.method === 'DELETE'); expect(deletes).toHaveLength(2); expect(deletes[0]!.key).toBe(deletes[1]!.key);
  expect(days.has(savedId)).toBe(true); expect(requests.filter(r => r.path === '/api/v2/recommendations')).toHaveLength(1);
  expect(requests.filter(r => r.path === '/api/v3/saved-place-cards/from-map')).toHaveLength(2);
  expect([...host.secure.values(), ...host.local.values()].join()).not.toContain('점심 먹고 책방');
  flow.controller.dispose(); fixture.controller.dispose();
});
