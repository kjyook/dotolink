import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { createDefaultMyHomeSelection } from '@pinpop/shared/my-home-customization';
import { elements, hooks } from '../../map/native-sheet-test-support';
import type { VerifiedArtwork } from './delivery-cache';
import { assetRecord } from './delivery-manifest';

vi.mock('react', async (original) => {
  const { hooks } = await import('../../map/native-sheet-test-support');
  return {
    ...(await original<typeof import('react')>()),
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useLayoutEffect: hooks.useEffect.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
  };
});
const native = vi.hoisted(() => ({
  acquire: vi.fn(),
  foreground: 'active',
  listener: undefined as ((value: string) => void) | undefined,
}));
vi.mock('react-native', () => ({
  View: 'View',
  Pressable: 'Pressable',
  AppState: {
    get currentState() {
      return native.foreground;
    },
    addEventListener: (_: string, listener: (value: string) => void) => {
      native.listener = listener;
      return {
        remove: () => {
          native.listener = undefined;
        },
      };
    },
  },
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../../components/ui', () => ({ Text: 'Text' }));
vi.mock('./delivery-native', () => ({
  nativeMyHomeArtworkCache: () => ({ acquire: native.acquire }),
}));
import { VerifiedArtworkImage } from './verified-artwork';
import { useNativeMyHomeMapAvatar } from '../index';

const file = (id: string): VerifiedArtwork => ({
  record: assetRecord(id, 1),
  uri: `file:///verified/${id}.webp`,
  key: id,
  release: vi.fn(),
  retain: () => vi.fn(),
});
const flush = async () => {
  for (let i = 0; i < 30; i++) await Promise.resolve();
};
beforeEach(() => {
  hooks.reset();
  native.acquire.mockReset();
  native.foreground = 'active';
  native.listener = undefined;
});
afterEach(() => hooks.reset());

it('fetches a visible foreground thumbnail only and releases it when hidden', async () => {
  const image = file('outfit.clover-frog.thumbnail');
  native.acquire.mockResolvedValue(image);
  let active = false;
  const draw = () => hooks.render(() => VerifiedArtworkImage({ id: image.record.id, active }));
  draw();
  await flush();
  expect(native.acquire).not.toHaveBeenCalled();
  active = true;
  draw();
  await flush();
  expect(elements(draw(), (n) => n.type === 'Image')[0]!.props.source.uri).toBe(image.uri);
  expect(native.acquire).toHaveBeenCalledExactlyOnceWith(image.record.id, 1);
  native.listener!('background');
  expect(elements(draw(), (n) => n.type === 'Image')).toHaveLength(0);
  expect(image.release).toHaveBeenCalledOnce();
  await flush();
  expect(native.acquire).toHaveBeenCalledOnce();
});

it('discards a late previous thumbnail and offers an explicit accessible retry after failure', async () => {
  const old = file('outfit.clover-frog.thumbnail'),
    next = file('outfit.forest-mushroom.thumbnail');
  let finish!: (value: VerifiedArtwork) => void;
  native.acquire
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    )
    .mockRejectedValueOnce(new Error('unavailable'))
    .mockResolvedValue(next);
  let id = old.record.id;
  const draw = () => hooks.render(() => VerifiedArtworkImage({ id }));
  draw();
  await flush();
  id = next.record.id;
  draw();
  await flush();
  finish(old);
  await flush();
  expect(old.release).toHaveBeenCalledOnce();
  const tree = draw();
  expect(elements(tree, (n) => n.type === 'Image')).toHaveLength(0);
  const retry = elements(tree, (n) => n.props.accessibilityLabel === '상품 그림 다시 불러오기')[0]!;
  expect(retry.props.accessibilityRole).toBe('button');
  const stopPropagation = vi.fn();
  retry.props.onPress({ stopPropagation });
  draw();
  await flush();
  expect(stopPropagation).toHaveBeenCalledOnce();
  expect(elements(draw(), (n) => n.type === 'Image')[0]!.props.source.uri).toBe(next.uri);
  hooks.reset();
  expect(next.release).toHaveBeenCalledOnce();
});

it('keeps the map generic while disabled or pending and drops a late previous-owner file', async () => {
  let active = false,
    epoch = 1;
  const selection = createDefaultMyHomeSelection(),
    old = file('avatar.acorn.none');
  const current = { ...file('avatar.acorn.none'), uri: 'file:///verified/current-owner.webp' };
  let finish!: (value: VerifiedArtwork) => void;
  native.acquire
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    )
    .mockResolvedValue(current);
  const draw = () => hooks.render(() => useNativeMyHomeMapAvatar(selection, epoch, active));
  expect(draw()).toBeNull();
  await flush();
  expect(native.acquire).not.toHaveBeenCalled();
  active = true;
  expect(draw()).toBeNull();
  await vi.waitFor(() => expect(native.acquire).toHaveBeenCalledOnce());
  epoch = 2;
  expect(draw()).toBeNull();
  await vi.waitFor(() => expect(native.acquire).toHaveBeenCalledTimes(2));
  await flush();
  finish(old);
  await flush();
  expect(old.release).toHaveBeenCalledOnce();
  expect(draw()).toMatchObject({
    source: { uri: current.uri },
    width: 512,
    height: 512,
    pixelRatio: 8,
  });
  active = false;
  expect(draw()).toBeNull();
});

it('ignores an old image error after the next thumbnail is already displayed', async () => {
  const previous = file('outfit.clover-frog.thumbnail');
  const current = file('outfit.forest-mushroom.thumbnail');
  native.acquire.mockResolvedValueOnce(previous).mockResolvedValueOnce(current);
  let id = previous.record.id;
  const draw = () => hooks.render(() => VerifiedArtworkImage({ id }));
  draw();
  await flush();
  const lateError = elements(draw(), (n) => n.type === 'Image')[0]!.props.onError;
  id = current.record.id;
  draw();
  await flush();
  expect(elements(draw(), (n) => n.type === 'Image')[0]!.props.source.uri).toBe(current.uri);
  lateError();
  const tree = draw();
  expect(elements(tree, (n) => n.type === 'Image')[0]!.props.source.uri).toBe(current.uri);
  expect(
    elements(tree, (n) => n.props.accessibilityLabel === '상품 그림 다시 불러오기'),
  ).toHaveLength(0);
  expect(current.release).not.toHaveBeenCalled();
});
