import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { createDefaultMyHomeSelection } from '@pinpop/shared/my-home-customization';
import { hooks, elements } from '../map/native-sheet-test-support';

vi.mock('react', async (original) => {
  const real = await original<typeof import('react')>();
  const { hooks } = await import('../map/native-sheet-test-support');
  return {
    ...real,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useLayoutEffect: hooks.useEffect.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
  };
});
vi.mock('react-native', () => ({
  View: 'View',
  AppState: { currentState: 'active', addEventListener: () => ({ remove: () => undefined }) },
  Image: { resolveAssetSource: (id: string) => ({ uri: id }) },
  PixelRatio: { get: () => 2 },
  StyleSheet: { create: (s: unknown) => s, absoluteFill: {} },
}));
const images = vi.hoisted(() => ({ load: vi.fn() }));
vi.mock('expo-image', () => ({
  Image: Object.assign('ImageComponent', { loadAsync: images.load }),
}));
vi.mock('react-native-reanimated', () => ({
  default: { View: 'AnimatedView' },
  cancelAnimation: vi.fn(),
  useAnimatedStyle: (fn: () => unknown) => fn(),
  useSharedValue: (value: number) => ({ value }),
  withSequence: vi.fn(),
  withTiming: vi.fn(),
}));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
vi.mock('./home-ui', () => ({ HomeAction: 'Button' }));
vi.mock('./squirrel-motion/home-squirrel-motion', () => ({ HomeSquirrelMotion: 'Motion' }));
vi.mock('./assets', async () => ({
  ...(await import('./assets/recipe')),
  nativeMyHomeArtworkCache: () => ({
    acquire: async (id: string, scale: number) => ({
      uri: id,
      key: `${id}@${scale}`,
      release: vi.fn(),
      retain: () => vi.fn(),
    }),
  }),
}));
vi.mock('./home-art', () => ({ getRoomBackground: (id: string) => id }));
import { OwnedHomeScene as NativeHomeScene } from './home-scene';
beforeEach(() => {
  hooks.reset();
  images.load
    .mockReset()
    .mockImplementation(async (source: { uri: string }) => ({ uri: source.uri, release: vi.fn() }));
});
afterEach(() => hooks.reset());
it('decodes and displays a changed body/outfit and removed furniture without a Save or remount', async () => {
  let selection = createDefaultMyHomeSelection();
  const ready = vi.fn();
  const draw = () =>
    hooks.render(() =>
      NativeHomeScene({
        selection,
        portrait: false,
        active: true,
        reduceMotion: true,
        onReady: ready,
      }),
    );
  const flush = async () => {
    for (let i = 0; i < 12; i++) await Promise.resolve();
    return draw();
  };
  draw();
  let tree = await flush();
  const renderedUris = (tree: unknown) =>
    elements(tree, (n) => !!n.props.source).map((n) => n.props.source.uri);
  expect(renderedUris(tree)).toContain('avatar.acorn.none');
  selection = {
    ...selection,
    bodyId: 'body.chestnut',
    outfitId: 'outfit.cloud-bunny',
    home: { ...selection.home, slots: { ...selection.home.slots, lighting: null } },
  };
  tree = draw();
  expect(ready).toHaveBeenLastCalledWith(false);
  expect(renderedUris(tree)).toContain('avatar.acorn.none'); // Retain complete old preview while decoding.
  tree = await flush();
  expect(ready).toHaveBeenLastCalledWith(true);
  expect(renderedUris(tree)).toContain('avatar.chestnut.cloud-bunny');
  expect(renderedUris(tree)).not.toContain('furniture.lamp');
  expect(renderedUris(tree)).not.toContain('avatar.acorn.none');
});
