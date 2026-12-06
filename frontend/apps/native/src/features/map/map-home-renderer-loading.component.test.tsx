import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest';
import { hooks, elements } from './native-sheet-test-support';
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
    useLayoutEffect: hooks.useEffect.bind(hooks),
    useSyncExternalStore: (subscribe: (fn: () => void) => () => void, snapshot: () => unknown) => {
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
const native = vi.hoisted(() => ({
  platform: 'ios',
  state: 'active',
  regionalEnabled: false,
  listeners: new Set<(state: string) => void>(),
}));
vi.mock('react-native', () => ({
  View: 'view',
  Keyboard: { dismiss: vi.fn() },
  Pressable: 'button',
  ScrollView: 'scroll',
  Image: 'image',
  Platform: {
    get OS() {
      return native.platform;
    },
  },
  StyleSheet: { create: (x: unknown) => x, absoluteFillObject: {} },
  AppState: {
    get currentState() {
      return native.state;
    },
    addEventListener: (_: string, fn: (s: string) => void) => {
      native.listeners.add(fn);
      return { remove: () => native.listeners.delete(fn) };
    },
  },
  BackHandler: { addEventListener: () => ({ remove: vi.fn() }) },
  AccessibilityInfo: {
    setAccessibilityFocus: vi.fn(),
    announceForAccessibility: vi.fn(),
    sendAccessibilityEvent: vi.fn(),
  },
  findNodeHandle: () => 1,
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 44, bottom: 34, left: 0, right: 0 }),
}));
vi.mock('@maplibre/maplibre-react-native', () => ({}));
vi.mock('../../components/ui', () => ({ Button: 'button', Surface: 'surface', Text: 'text' }));
vi.mock('../../components/layout/feature-header', () => ({
  DotoLinkLogo: 'logo',
  FeatureHeader: 'header',
}));
vi.mock('./regional-vector/controls', () => ({
  regionalPilotEnabled: () => native.regionalEnabled,
  useRegionalPilot: () => ({ input: {} }),
  RegionalMapAttribution: 'attribution',
  RegionalPilotControls: 'regional',
}));
vi.mock('./local-map-canvas', () => ({ LocalMapCanvas: 'canvas' }));
vi.mock('./native-v3-cartography-preview', () => ({ NativeV3CartographyPreview: 'preview' }));
vi.mock('./basemap-env', async () => {
  const { resolveMapBasemapConfig } = await import('@pinpop/shared');
  return {
    readNativeBasemapConfig: () =>
      resolveMapBasemapConfig({
        rawMode: 'maptiler',
        publicApiKey: 'synthetic-test',
        providerRequestsAllowed: true,
      }),
  };
});
vi.mock('./native-provider-style', () => ({
  useNativeProviderStyle: () => ({
    resource: {
      providerRevision: 1,
      style: { version: 8, sources: {}, layers: [] },
      activeAssets: [],
    },
    terminateAttempt: vi.fn(),
    completeAttempt: vi.fn(),
  }),
}));
vi.mock('./basemap-bootstrap', () => ({ acquireNativeV3PreviewDefaultStyleRedirect: vi.fn() }));

vi.mock('./map-home-loading', () => ({
  MapHomeLoading: 'loading',
  MapHomeLoadFailure: 'failure',
  MapHomeNotice: 'notice',
  MapHomeReloadControl: 'reload',
}));
import { MapValidationScreen } from './map-validation-screen';
import { MAP_BASEMAP_ACTION_LABEL } from '@pinpop/shared';
beforeEach(() => hooks.reset());
afterEach(() => { hooks.reset(); native.regionalEnabled = false; });

it('keeps the selection entry below the map toggle and hides it while searching or covered', () => {
  const root = hooks.render(() => MapValidationScreen());
  const content = elements(root, n => n.props.surface === 'validation')[0]!;
  hooks.reset();
  native.regionalEnabled = true;
  const props = {
    ...content.props, surface: 'product', topInset: 44,
    statusContent: 'selection-banner-fixture', searchSession: {}, covered: false,
  };
  const render = () => hooks.render(() => (content.type as (p: any) => unknown)(props));
  const banners = (tree: unknown) => elements(tree, n => n.props.children === 'selection-banner-fixture');
  let tree = render();
  expect(banners(tree)).toHaveLength(1);
  expect(banners(tree)[0]!.props.style.at(-1).top).toBe(192);
  const search = elements(tree, n => typeof n.props.onSearchExpandedChange === 'function')[0]!;
  search.props.onSearchExpandedChange(true);
  expect(banners(render())).toHaveLength(0);
  search.props.onSearchExpandedChange(false);
  expect(banners(render())).toHaveLength(1);
  props.covered = true;
  expect(banners(render())).toHaveLength(0);
});
it('shows basemap progress with settled places and restores progress/recovery after an internal renderer replacement', () => {
  const root = hooks.render(() => MapValidationScreen());
  const content = elements(root, (n) => n.props.surface === 'validation')[0]!;
  hooks.reset();
  const props = {
    ...content.props,
    surface: 'product',
    mapUxActive: true,
    loadingPresentation: { loading: false, failed: false, onRetry: vi.fn() },
  };
  const render = () => hooks.render(() => (content.type as (props: any) => unknown)(props));
  let tree = render();
  expect(elements(tree, (n) => n.type === 'loading')[0]!.props.label).toBe('지도를 불러오는 중');
  let canvas = elements(tree, (n) => n.type === 'canvas')[0]!;
  canvas.props.onProviderReady();
  tree = render();
  expect(elements(tree, (n) => n.type === 'loading')).toHaveLength(0);
  canvas = elements(tree, (n) => n.type === 'canvas')[0]!;
  canvas.props.onProviderPreparing();
  tree = render();
  expect(elements(tree, (n) => n.type === 'loading')).toHaveLength(1);
  canvas.props.onProviderFailure();
  tree = render();
  expect(elements(tree, (n) => n.type === 'loading')).toHaveLength(0);
  expect(elements(tree, (n) => n.props.testID === 'map-home-provider-failure')).toHaveLength(1);
  expect(
    elements(
      tree,
      (n) => n.type === 'button' && n.props.label === MAP_BASEMAP_ACTION_LABEL.providerRetry,
    ),
  ).toHaveLength(1);
});
