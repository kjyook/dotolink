vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }) }));
vi.mock('../../components/layout/app-overlay-layer', () => ({ AppOverlayPortal: ({ children }: any) => children }));
vi.mock('../../components/ui/content-image', async () => {
  const {createElement} = await import('react');
  return {ContentImage: (props: any) => createElement('image', {
    ...props, source: props.uri ? {uri: props.uri} : undefined,
    accessibilityLabel: props.uri ? props.label : '대표 이미지 없음',
  })};
});
import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import type {
  SharedEnrichmentItem,
  SharedEnrichmentProjection,
  SharedEnrichmentResponse,
  SharedPlaceImage,
} from '@pinpop/shared';
import { hooks, elements, type TestElement } from './place-images-lifecycle-test-support';
const runtime = vi.hoisted(() => ({ auth: null as any, foreground: true }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useContext: (context: any) => context._currentValue,
  useId: () => hooks.useRef('summary-footer').current,
  useLayoutEffect: hooks.useEffect.bind(hooks),
  useState: hooks.useState.bind(hooks),
  useRef: hooks.useRef.bind(hooks),
  useEffect: hooks.useEffect.bind(hooks),
  useSyncExternalStore: (_: unknown, snapshot: () => unknown) => snapshot(),
}));
vi.mock('./auth-provider', () => ({ useOptionalNativeAuthForPlaceImages: () => runtime.auth }));
vi.mock('react-native', () => ({
  View: 'view',
  Image: 'image',
  ScrollView: 'scroll',
  Pressable: 'button',
  StyleSheet: { create: (v: unknown) => v, absoluteFill: {} },
  Alert: { alert: vi.fn() },
  AppState: {
    get currentState() {
      return runtime.foreground ? 'active' : 'background';
    },
  },
  AccessibilityInfo: {
    announceForAccessibility: vi.fn(),
    isReduceMotionEnabled: async () => true,
    addEventListener: () => ({ remove() {} }),
  },
}));
vi.mock('../../components/ui', () => ({ Text: 'text' }));
vi.mock('../../components/layout/native-map-scrollables', () => ({
  NativeMapSheetScrollView: 'sheet-scroll',
}));
vi.mock('../my-home', () => ({ getSquirrelPawSource: vi.fn() }));
import { NativeSharedEnrichmentClient } from './shared-enrichment-client';
import { SavedPlaceImagesQuery } from './saved-place-images-query';
import { SavedPlacePinSummary } from '../saved-place-card-detail/visit-stamp';
const card = '10000000-0000-4000-8000-000000000001',
  epoch = '20000000-0000-4000-8000-000000000001';
const start = Date.parse('2026-10-22T00:00:00Z'),
  stamp = (n: number) => new Date(n).toISOString();
const photo = (n: number): SharedPlaceImage => ({
  id: '50000000-0000-4000-8000-' + String(n).padStart(12, '0'),
  url: `https://api.test/api/v2/saved-place-cards/${card}/enrichment/images/50000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
  width: 640,
  height: 480,
  order: n - 1,
  label: `장소 사진 ${n}` as SharedPlaceImage['label'],
  displayUntil: stamp(start + 3600000),
});
const row = (revision = '1'): SharedEnrichmentItem => ({
  cardId: card,
  publicPlaceId: '30000000-0000-5000-8000-000000000001',
  algorithmVersion: 'shared-place-enrichment.v1',
  incarnationId: '40000000-0000-4000-8000-000000000001',
  generation: '1',
  publicationRevision: revision,
  cacheState: 'FRESH',
  textStatus: 'EMPTY',
  imageStatus: 'READY',
  textValidity: null,
  researchedAt: stamp(start),
  freshUntil: stamp(start + 3600000),
  displayUntil: stamp(start + 3600000),
  retryAfter: null,
  processingDeadline: null,
  images: [photo(1), photo(2), photo(3)],
});
const response = (revision: string, p: SharedEnrichmentProjection): SharedEnrichmentResponse => ({
  schemaVersion: 'pinpop-shared-place-enrichment.v1',
  dataEpoch: epoch,
  projection: p,
  evaluatedAt: stamp(Date.now()),
  items: [p === 'DETAIL' ? { ...row(revision), enrichment: null } : row(revision)],
});
const expand = (node: unknown): any => {
  if (Array.isArray(node)) return node.map(expand);
  if (!node || typeof node !== 'object' || !('props' in node)) return node;
  const e = node as TestElement;
  if (typeof e.type === 'function') return expand(e.type(e.props));
  return { ...e, props: { ...e.props, children: expand(e.props.children) } };
};
const flush = async () => {
  for (let i = 0; i < 30; i++) await Promise.resolve();
};
let client: NativeSharedEnrichmentClient;
beforeEach(() => {
  hooks.reset();
  runtime.foreground = true;
  vi.useFakeTimers();
  vi.setSystemTime(start);
});
afterEach(() => {
  hooks.reset();
  client?.setScope(null);
  runtime.auth = null;
  vi.useRealTimers();
});
function setup() {
  let revision = '1',
    owner = 7,
    expanded = true,
    active = true;
  const query = vi.fn(async (_ids: readonly string[], p: SharedEnrichmentProjection) => ({
    kind: 'success' as const,
    value: response(revision, p),
  }));
  const image = vi.fn(async (_card: string, p: SharedPlaceImage) => ({
    kind: 'success' as const,
    value: 'data:image/webp;base64,' + p.id,
  }));
  const refresh = vi.fn(async () => ({ kind: 'transport' as const }));
  client = new NativeSharedEnrichmentClient({ query, image, refresh }, () => Date.now());
  client.setScope('owner/session/epoch');
  runtime.auth = {
    sharedEnrichment: client,
    savedPlaceRuntimeActive: true,
    state: { phase: 'authenticated', policyAcceptanceRequired: false },
    savedPlacePrincipalEpoch: 7,
    currentSavedPlacePrincipalEpoch: () => owner,
  };
  const render = () =>
    hooks.render(() =>
      expand(
        SavedPlacePinSummary({
          cardId: card,
          name: '카페',
          category: '카페',
          address: '중구 종로',
          session: null,
          active,
          nativeSheet: true,
          nativeSheetExpanded: expanded,
          onDetail() {},
          onClose() {},
          renderImages: ({ active, children }) => (
            <SavedPlaceImagesQuery
              cardIds={[card]}
              generation={card}
              projection="DETAIL"
              active={active}
            >
              {(photos, fail, context) =>
                children({
                  images: photos[card]?.images ?? [],
                  revision: context?.revisionByCardId[card],
                  onDecodeFailure: (id) => fail?.(card, id),
                  onSelectionChange: (id) => context?.onSelectionChange?.(card, id),
                })
              }
            </SavedPlaceImagesQuery>
          ),
        }),
      ),
    );
  return {
    render,
    query,
    image,
    refresh,
    fold: (v: boolean) => {
      expanded = !v;
      return render();
    },
    active: (v: boolean) => {
      active = v;
      return render();
    },
    owner: (n: number) => {
      owner = n;
    },
    publication: async () => {
      revision = '2';
      client.invalidate([card]);
      await flush();
      return render();
    },
  };
}
const pager = (tree: unknown) => elements(tree, (n) => n.type === 'scroll')[0]!;
const visible = (tree: unknown) =>
  elements(
    tree,
    (n) => n.type === 'image' && n.props.accessible && Boolean(n.props.accessibilityLabel?.includes('번째')),
  )[0]!;
it('uses DETAIL through the actual query/client/gallery, resumes selection without granting refresh budget', async () => {
  const s = setup();
  s.render();
  await flush();
  let tree = s.render();
  expect(s.query.mock.calls.map((c) => c[1])).toEqual(['DETAIL']);
  expect(pager(tree).props.accessibilityValue.max).toBe(3);
  expect(s.image).toHaveBeenCalledTimes(2);
  pager(tree).props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
  tree = s.render();
  await flush();
  tree = s.render();
  expect(visible(tree).props.source.uri).toContain(photo(2).id);
  expect(s.image).toHaveBeenCalledTimes(3);
  const oldPage = pager(tree),
    oldPhoto = visible(tree),
    queries = s.query.mock.calls.length,
    images = s.image.mock.calls.length;
  tree = s.fold(true);
  expect(elements(tree, (n) => n.type === 'scroll')).toHaveLength(0);
  oldPhoto.props.onError();
  oldPage.props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
  tree = s.fold(false);
  await flush();
  tree = s.render();
  expect(visible(tree).props.source.uri).toContain(photo(2).id);
  expect(s.query.mock.calls.length).toBeLessThanOrEqual(queries + 1);
  expect(s.image).toHaveBeenCalledTimes(images);
  expect(s.refresh).not.toHaveBeenCalled();
});
it('rejects old-publication decoder callbacks and fences owner, inactive and background demands', async () => {
  const s = setup();
  s.render();
  await flush();
  let tree = s.render();
  const old = visible(tree);
  tree = await s.publication();
  old.props.onError();
  tree = s.render();
  expect(pager(tree).props.accessibilityValue.max).toBe(3);
  const oldPage = pager(tree);
  runtime.foreground = false;
  client.setForeground(false);
  tree = s.active(false);
  expect(elements(tree, (n) => n.type === 'scroll')).toHaveLength(0);
  oldPage.props.onAccessibilityAction({ nativeEvent: { actionName: 'increment' } });
  expect(client.snapshot()).toEqual({});
  runtime.foreground = true;
  client.setForeground(true);
  s.active(true);
  await flush();
  tree = s.render();
  const current = visible(tree);
  s.owner(8);
  client.setScope(null);
  current.props.onError();
  expect(client.photos([card], 'DETAIL')).toEqual({});
  expect(s.refresh).not.toHaveBeenCalled();
});
it('retains SUMMARY as the public default and initially loads only the representative image', async () => {
  const s = setup();
  let shown: any;
  const render = () =>
    hooks.render(() =>
      expand(
        <SavedPlaceImagesQuery cardIds={[card]} generation={0}>
          {(photos) => {
            shown = photos;
            return null;
          }}
        </SavedPlaceImagesQuery>,
      ),
    );
  render();
  await flush();
  render();
  expect(s.query.mock.calls.map((c) => c[1])).toEqual(['SUMMARY']);
  expect(shown[card].images).toHaveLength(1);
  expect(s.image).toHaveBeenCalledTimes(1);
  expect(s.refresh).not.toHaveBeenCalled();
});
