import { afterEach, beforeEach, expect, it, vi } from 'vitest';
vi.mock('expo-image', () => ({ Image: 'expo-image' }));
vi.mock('@gorhom/bottom-sheet', () => ({ default: 'bottom-sheet', BottomSheetBackdrop: 'sheet-backdrop', BottomSheetScrollView: 'sheet-scroll', BottomSheetTextInput: 'sheet-input' }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 0, bottom: 0, left: 0, right: 0 }) }));
vi.mock('react-native-gesture-handler', () => ({ GestureHandlerRootView: 'gesture-root', GestureDetector: 'gesture', Gesture: { Pan: () => { const handlers: Record<string, unknown> = {}; const chain: Record<string, any> = { handlers }; for (const key of ['enabled', 'activateAfterLongPress', 'runOnJS', 'onStart', 'onUpdate', 'onFinalize']) chain[key] = (value: unknown) => { handlers[key] = value; return chain; }; return chain; } } }));
import type { SharedEnrichmentResponse, SharedEnrichmentProjection, SharedEnrichmentItem, SharedPlaceImage } from '@pinpop/shared';
import { hooks, elements, type TestElement } from '../auth/place-images-lifecycle-test-support';
const runtime = vi.hoisted(() => ({ auth: null as any, active: true, contexts: new Map<any, any>() }));
vi.mock('react', async original => ({ ...await original<typeof import('react')>(), useState: hooks.useState.bind(hooks),
  useRef: hooks.useRef.bind(hooks), useMemo: hooks.useMemo.bind(hooks), useEffect: hooks.useEffect.bind(hooks),
  useLayoutEffect: hooks.useEffect.bind(hooks), useContext: (context: unknown) => runtime.contexts.get(context),
  useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot() }));
vi.mock('react-native', () => ({ View: 'view', Image: 'image', ScrollView: 'scroll', Pressable: 'button', TextInput: 'input', KeyboardAvoidingView: 'keyboard',
  Platform: { OS: 'ios' }, StyleSheet: { create: (v: unknown) => v }, AppState: { get currentState() { return runtime.active ? 'active' : 'background'; } },
  AccessibilityInfo: { announceForAccessibility: vi.fn() }, Keyboard: { dismiss: vi.fn() } }));
vi.mock('../auth/auth-provider', () => ({ useOptionalNativeAuthForPlaceImages: () => runtime.auth }));
vi.mock('../auth', async () => ({ ...await import('../auth/saved-place-images-query') }));
vi.mock('../../components/layout/feature-header', () => ({ FeatureHeader: 'header' }));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
import { NativeSharedEnrichmentClient } from '../auth/shared-enrichment-client';
import { RecommendationCards } from './recommendation-screen';
import { CoursePlaceImages, CoursePlacePhoto } from './course-place-images';
import { ContentImage, ImageUnavailableIcon } from '../../components/ui/content-image';

const card = '10000000-0000-4000-8000-000000000001', epoch = '20000000-0000-4000-8000-000000000001';
const now = Date.parse('2026-10-22T00:00:00Z');
const photo: SharedPlaceImage = { id: '50000000-0000-4000-8000-000000000001',
  url: `https://api.test/api/v2/saved-place-cards/${card}/enrichment/images/50000000-0000-4000-8000-000000000001`,
  width: 640, height: 480, order: 0, label: '장소 사진 1', displayUntil: new Date(now + 3600000).toISOString() };
const row: SharedEnrichmentItem = { cardId: card, publicPlaceId: '30000000-0000-5000-8000-000000000001', algorithmVersion: 'shared-place-enrichment.v1',
  incarnationId: '40000000-0000-4000-8000-000000000001', generation: '1', publicationRevision: '1', cacheState: 'FRESH', textStatus: 'EMPTY', imageStatus: 'READY',
  textValidity: null, researchedAt: new Date(now).toISOString(), freshUntil: new Date(now + 3600000).toISOString(), displayUntil: new Date(now + 3600000).toISOString(),
  retryAfter: null, processingDeadline: null, images: [photo] };
const expand = (node: any): any => {
  if (Array.isArray(node)) return node.map(expand);
  if (!node || typeof node !== 'object' || !('props' in node)) return node;
  if (node.type === ContentImage || node.type === ImageUnavailableIcon) return node;
  if (node.type?.$$typeof === Symbol.for('react.context')) {
    const previous = runtime.contexts.get(node.type); runtime.contexts.set(node.type, node.props.value);
    const children = expand(node.props.children); runtime.contexts.set(node.type, previous); return children;
  }
  if (typeof node.type === 'function') return expand(node.type(node.props));
  return { ...node, props: { ...node.props, children: expand(node.props.children) } };
};
const flush = async () => { for (let n = 0; n < 40; n++) await Promise.resolve(); };
let client: NativeSharedEnrichmentClient;
beforeEach(() => { hooks.reset(); runtime.contexts.clear(); runtime.active = true; vi.useFakeTimers(); vi.setSystemTime(now); });
afterEach(() => { hooks.reset(); client?.setScope(null); runtime.auth = null; vi.useRealTimers(); });

function setup() {
  let owner = 1, active = true, generation = 1;
  const query = vi.fn(async (ids: readonly string[], projection: SharedEnrichmentProjection) => ({ kind: 'success' as const, value: {
    schemaVersion: 'pinpop-shared-place-enrichment.v1', dataEpoch: epoch, projection, evaluatedAt: new Date(now).toISOString(), items: ids.includes(card) ? [row] : [],
  } as SharedEnrichmentResponse }));
  const image = vi.fn(async () => ({ kind: 'success' as const, value: 'data:image/webp;base64,photo' }));
  const refresh = vi.fn(async () => ({ kind: 'transport' as const })), library = vi.fn();
  client = new NativeSharedEnrichmentClient({ query, image, refresh }, () => Date.now()); client.setScope('owner/session/epoch');
  runtime.auth = { sharedEnrichment: client, savedPlaceRuntimeActive: true, state: { phase: 'authenticated', policyAcceptanceRequired: false },
    savedPlacePrincipalEpoch: 1, currentSavedPlacePrincipalEpoch: () => owner, requestSavedPlaceLibrary: library };
  const render = () => hooks.render(() => expand(RecommendationCards({ value: { status: 'READY', scope: 'ALL_PLACES', mode: 'COURSE', method: 'AI', items: [
    { placeId: '60000000-0000-4000-8000-000000000001', cardId: card, placeName: '이름', address: null, reason: '이유' },
    { placeId: '60000000-0000-4000-8000-000000000002', cardId: null, placeName: '미연결', address: null, reason: '이유' },
  ] }, active, generation, ownerEpoch: 1 })));
  const images = (tree: unknown) => elements(tree, node => node.type === 'image');
  const renderCourse = () => hooks.render(() => expand(<CoursePlaceImages flow={{ visible: active, available: true,
    state: { ownerGeneration: generation, preference: { ownerEpoch: 1 }, placeDetail: null } } as any} cardIds={[card]}>
    <CoursePlacePhoto cardId={card} fallbackUri="https://source.test/post.jpg" />
  </CoursePlaceImages>));
  return { query, image, refresh, library, render, renderCourse, images, owner: (value: number) => { owner = value; client.setScope(null); }, active: (value: boolean) => { active = value; },
    recover: () => { owner++; runtime.auth.savedPlacePrincipalEpoch = owner; client.setScope('owner/session/epoch-' + owner); },
    nextGeneration: () => { generation++; hooks.reset(); } };
}

it('manual place photos wait for SUMMARY/private bytes before allowing the post thumbnail fallback', async () => {
  const s = setup(); let finish!: (value: { kind: 'success'; value: string }) => void;
  s.image.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
  const photoProps = (tree: unknown) => elements(tree, node => node.type === ContentImage)[0]!.props;
  s.renderCourse(); await flush();
  expect(s.query).toHaveBeenCalledWith([card], 'SUMMARY', expect.any(AbortSignal));
  expect(photoProps(s.renderCourse())).toMatchObject({ uri: null, pending: true, fallbackAllowed: false, fallbackMode: 'on-error' });
  finish({ kind: 'success', value: 'data:image/webp;base64,place' }); await flush();
  const ready = photoProps(s.renderCourse());
  expect(ready).toMatchObject({ uri: 'data:image/webp;base64,place', pending: false, fallbackUri: 'https://source.test/post.jpg' });
  ready.onError(); await flush();
  expect(photoProps(s.renderCourse())).toMatchObject({ uri: null, pending: false, fallbackAllowed: true });
  expect(s.refresh).not.toHaveBeenCalled(); expect(s.library).not.toHaveBeenCalled();
});

it.each(['hidden', 'owner'] as const)('manual place photos discard late private bytes after %s', async boundary => {
  const s = setup(); let finish!: (value: { kind: 'success'; value: string }) => void;
  s.image.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
  s.renderCourse(); await flush();
  if (boundary === 'owner') s.owner(2); else s.active(false);
  s.renderCourse(); finish({ kind: 'success', value: 'data:image/webp;base64,late' }); await flush();
  const result = s.renderCourse();
  if (boundary === 'hidden') {
    expect(elements(result, node => node.type === ContentImage)).toHaveLength(0);
    expect(elements(result, node => node.type === ImageUnavailableIcon)).toHaveLength(1);
  } else {
    expect(elements(result, node => node.type === ContentImage)[0]!.props).toMatchObject({ uri: null, pending: true, fallbackAllowed: false });
  }
  expect(elements(result, node => node.type === 'image')).toHaveLength(0);
});

it('manual order photos recover with the current principal epoch while the preference epoch stays old', async () => {
  const s = setup(); let finishOld!: (value: { kind: 'success'; value: string }) => void;
  s.image.mockImplementationOnce(() => new Promise(resolve => { finishOld = resolve; }));
  s.renderCourse(); await flush();
  expect(s.image).toHaveBeenCalledOnce();
  s.recover(); s.renderCourse(); await flush();
  finishOld({ kind: 'success', value: 'data:image/webp;base64,obsolete' }); await flush();
  const result = elements(s.renderCourse(), node => node.type === ContentImage)[0]!.props;
  expect(result).toMatchObject({ uri: 'data:image/webp;base64,photo', pending: false });
  expect(s.query).toHaveBeenCalledTimes(2); expect(s.image).toHaveBeenCalledTimes(2);
  expect(s.refresh).not.toHaveBeenCalled(); expect(s.library).not.toHaveBeenCalled();
});

it('uses actual SUMMARY query and private image reader for exact non-null card IDs, with no refresh or library paging', async () => {
  const s = setup(); s.render(); await flush(); const tree = s.render();
  expect(s.query).toHaveBeenCalledWith([card], 'SUMMARY', expect.any(AbortSignal)); expect(s.image).toHaveBeenCalledOnce();
  expect(s.images(tree)[0]!.props.source).toEqual({ uri: 'data:image/webp;base64,photo' });
  expect(s.images(tree)[1]!.props.source).not.toHaveProperty('uri');
  s.images(tree)[0]!.props.onError(); const failed = s.render(); expect(s.images(failed)[0]!.props.source).not.toHaveProperty('uri');
  expect(s.refresh).not.toHaveBeenCalled(); expect(s.library).not.toHaveBeenCalled();
});

it.each(['hidden', 'owner', 'generation'] as const)('fences an actual late image completion after %s', async boundary => {
  const s = setup(); let finish!: (value: { kind: 'success'; value: string }) => void;
  s.image.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; })); s.render(); await flush();
  expect(s.image).toHaveBeenCalledOnce();
  if (boundary === 'owner') s.owner(2);
  else { s.active(false); if (boundary === 'generation') s.nextGeneration(); }
  s.render(); finish({ kind: 'success', value: 'data:image/webp;base64,late' }); await flush();
  expect(s.images(s.render()).every((image: TestElement) => !image.props.source?.uri)).toBe(true);
  expect(s.refresh).not.toHaveBeenCalled(); expect(s.library).not.toHaveBeenCalled();
});
