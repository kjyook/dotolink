import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createDefaultMyHomeSelection } from '@pinpop/shared/my-home-customization';
import { resolveMyHomeScene } from './assets/recipe';

const hooks = vi.hoisted(() => ({ index: 0, scene: null as unknown, failed: false, ready: false }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (initial: unknown) => {
    const index = hooks.index++;
    return [
      index === 0
        ? hooks.scene
        : index === 1
          ? true
          : index === 2
            ? hooks.failed
            : index === 3
              ? hooks.ready
              : typeof initial === 'function'
                ? initial()
                : initial,
      vi.fn(),
    ];
  },
  useRef: (initial: unknown) => ({ current: initial }),
  useEffect: () => undefined,
  useLayoutEffect: () => undefined,
}));
vi.mock('react-native', () => ({
  View: 'View',
  AppState: { currentState: 'active', addEventListener: () => ({ remove: () => undefined }) },
  Pressable: 'Pressable',
  Image: {},
  PixelRatio: { get: () => 1 },
  StyleSheet: {
    create: (value: unknown) => value,
    absoluteFill: { position: 'absolute', top: 0, right: 0, bottom: 0, left: 0 },
  },
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('react-native-reanimated', () => ({
  default: { View: 'AnimatedView' },
  cancelAnimation: vi.fn(),
  useAnimatedStyle: (fn: () => unknown) => fn(),
  useSharedValue: (value: number) => ({ value }),
  withSequence: vi.fn(),
  withTiming: vi.fn(),
}));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
vi.mock('./assets', () => ({
  getMyHomeBundleAsset: vi.fn(() => 1),
  getMyHomeAssetCacheKey: vi.fn((id: string, scale: number) => `${id}@${scale}`),
  resolveMyHomeScene: vi.fn(),
}));
import { OwnedHomeScene as NativeHomeScene } from './home-scene';
type Node = { type?: unknown; props?: Record<string, unknown> };
function nodes(value: unknown): Node[] {
  if (Array.isArray(value)) return value.flatMap(nodes);
  if (!value || typeof value !== 'object') return [];
  const node = value as Node;
  return [node, ...nodes(node.props?.children)];
}
function style(value: unknown): Record<string, unknown> {
  return Array.isArray(value)
    ? Object.assign({}, ...value.map(style))
    : ((value ?? {}) as Record<string, unknown>);
}
beforeEach(() => {
  hooks.index = 0;
  hooks.failed = false;
  hooks.ready = false;
  const recipe = resolveMyHomeScene(createDefaultMyHomeSelection());
  hooks.scene = {
    generation: 1,
    selection: createDefaultMyHomeSelection(),
    value: {
      recipe,
      avatar: 'complete-avatar',
      avatarSource: { key: 'avatar.acorn.none@2', module: 1, uri: 'committed-2x.webp' },
      room: recipe.room.map((layer) => layer.id),
    },
  };
});
describe('production scene composition', () => {
  it.each([
    {
      state: 'preparing',
      portrait: false,
      ready: false,
      failed: false,
      label: '내 집 미리보기',
      busy: true,
    },
    {
      state: 'ready',
      portrait: false,
      ready: true,
      failed: false,
      label: '내 집 미리보기',
      busy: false,
    },
    {
      state: 'ready portrait',
      portrait: true,
      ready: true,
      failed: false,
      label: '다람쥐 미리보기',
      busy: false,
    },
    {
      state: 'failed',
      portrait: false,
      ready: false,
      failed: true,
      label: '그림을 불러오지 못했어요.',
      busy: false,
    },
  ])(
    'preserves the image label and busy state while $state',
    ({ portrait, ready, failed, label, busy }) => {
      hooks.ready = ready;
      hooks.failed = failed;
      if (!ready) hooks.scene = null;
      const tree = nodes(
        NativeHomeScene({
          selection: createDefaultMyHomeSelection(),
          portrait,
          active: true,
          reduceMotion: false,
          ambientMotion: true,
          interactionEpoch: 9,
          onReady: vi.fn(),
        }),
      );
      const image = tree.find((node) => node.props?.accessibilityRole === 'image')!;
      expect(image.props?.accessibilityLabel).toBe(label);
      expect(image.props?.accessibilityState).toEqual({ busy });
      expect(image.props?.accessibilityLiveRegion).toBeUndefined();
    },
  );
  it('binds optional motion to the committed complete scene rather than a later draft', () => {
    const selection = {
      ...createDefaultMyHomeSelection(),
      bodyId: 'body.blueberry',
      outfitId: 'outfit.cloud-bunny',
    } as const;
    const tree = nodes(
      NativeHomeScene({
        selection,
        portrait: false,
        active: true,
        reduceMotion: false,
        ambientMotion: true,
        interactionEpoch: 9,
        onReady: vi.fn(),
      }),
    );
    const packet = tree.find((node) => node.props?.interactionEpoch === 9)!;
    expect(packet.props?.outfitId).toBe(null);
    expect((packet.props?.source as { key: string }).key).toBe('avatar.acorn.none@2');
    expect((packet.props?.source as { uri: string }).uri).toBe('committed-2x.webp');
    expect(packet.props?.enabled).toBe(false); // GPU preparation does not override Expo commit readiness.
    expect(nodes(packet.props?.fallback).find((node) => node.type === 'Image')!.props?.source).toBe(
      'complete-avatar',
    );
    const image = tree.find((node) => node.props?.accessibilityRole === 'image')!;
    expect(image.props?.accessibilityLabel).toBe('내 집 미리보기');
  });
  it('draws the complete squirrel above the sole theme layer while retaining its room position', () => {
    const tree = nodes(
      NativeHomeScene({
        selection: createDefaultMyHomeSelection(),
        portrait: false,
        active: true,
        reduceMotion: true,
        onReady: vi.fn(),
      }),
    );
    const image = tree.find((node) => node.props?.accessibilityRole === 'image')!;
    expect(image.props?.accessible).toBe(true);
    expect(image.props?.accessibilityLabel).toBe('내 집 미리보기');
    expect(nodes(image).every((node) => node.type !== 'Button')).toBe(true);
    const actor = tree.find((node) => node.type === 'AnimatedView')!;
    const actorStyle = style(actor.props!.style);
    const furniture = tree.filter(
      (node) => node.type === 'Image' && node.props?.source !== 'complete-avatar',
    );
    expect(furniture.length).toBe(1);
    expect(
      furniture.every(
        (node) => Number(style(node.props!.style).zIndex) < Number(actorStyle.zIndex),
      ),
    ).toBe(true);
    expect(actorStyle.left).toBe('37.15%');
    expect(actorStyle.top).toBe('50.74%');
    expect(
      tree.filter((node) => node.type === 'Image' && node.props?.source === 'complete-avatar'),
    ).toHaveLength(1);
  });
  it('uses the approved compact portrait without rendering room furnishings', () => {
    const tree = nodes(
      NativeHomeScene({
        selection: createDefaultMyHomeSelection(),
        portrait: true,
        active: true,
        reduceMotion: true,
        onReady: vi.fn(),
      }),
    );
    expect(tree.filter((node) => node.type === 'Image').map((node) => node.props?.source)).toEqual([
      'complete-avatar',
    ]);
    expect(tree.some((node) => style(node.props?.style).aspectRatio === 1)).toBe(true);
  });
});
