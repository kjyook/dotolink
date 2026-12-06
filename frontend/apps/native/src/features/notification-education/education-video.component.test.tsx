import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { elements, hooks } from '../map/native-sheet-test-support';

const runtime = vi.hoisted(() => {
  const players = new Map<number | null, any>();
  return { players, sources: [] as Array<number | null>, failPlay: false };
});
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: hooks.useState.bind(hooks),
  useEffect: hooks.useEffect.bind(hooks),
}));
vi.mock('react-native', () => ({
  View: 'view', Image: 'image',
  StyleSheet: { create: (value: unknown) => value, absoluteFill: {} },
}));
vi.mock('./education-media', () => ({
  educationMedia: { share: { video: 1, poster: 2 }, notification: { video: 3, poster: 4 } },
}));
vi.mock('expo-video', () => ({
  VideoView: 'video',
  useVideoPlayer: (source: number | null, setup: (player: any) => void) => {
    runtime.sources.push(source);
    if (!runtime.players.has(source)) {
      const listeners = new Set<(event: { status: string }) => void>();
      const player = {
        play: vi.fn(() => { if (runtime.failPlay) throw new Error('decoder unavailable'); }),
        pause: vi.fn(),
        addListener: vi.fn((_name: string, listener: (event: { status: string }) => void) => {
          listeners.add(listener);
          return { remove: () => listeners.delete(listener) };
        }),
        emit: (status: string) => listeners.forEach((listener) => listener({ status })),
        listeners,
      };
      setup(player);
      runtime.players.set(source, player);
    }
    return runtime.players.get(source);
  },
}));
import { EducationVideo } from './education-video';
const render = (active = true, reducedMotion = false) =>
  hooks.render(() => EducationVideo({ kind: 'share', active, reducedMotion }));
const find = (tree: unknown, type: string) => elements(tree, (node) => node.type === type);
beforeEach(() => {
  hooks.reset();
  runtime.players.clear();
  runtime.sources = [];
  runtime.failPlay = false;
});
afterEach(() => hooks.reset());

it('keeps loading poster, silent player and its playback position across active rerenders', () => {
  let tree = render();
  const player = runtime.players.get(1);
  expect(player).toMatchObject({ muted: true, volume: 0, loop: true,
    allowsExternalPlayback: false, staysActiveInBackground: false,
    keepScreenOnWhilePlaying: false, showNowPlayingNotification: false });
  expect(player.play).toHaveBeenCalledOnce();
  expect(find(tree, 'image')[0]!.props.source).toBe(2);
  find(tree, 'video')[0]!.props.onFirstFrameRender();
  tree = render();
  expect(find(tree, 'image')).toHaveLength(0);
  expect(find(tree, 'video')[0]!.props.player).toBe(player);
  expect(player.play).toHaveBeenCalledOnce();
});
it('pauses on background, uses a poster for reduced motion and removes listeners on teardown', () => {
  render();
  const player = runtime.players.get(1);
  const hidden = render(false);
  expect(player.pause).toHaveBeenCalled();
  expect(find(hidden, 'video')).toHaveLength(0);
  expect(find(hidden, 'image')).toHaveLength(1);
  expect(player.listeners.size).toBe(0);
  const reduced = render(true, true);
  expect(find(reduced, 'video')).toHaveLength(0);
  hooks.reset();
  expect(runtime.players.get(null).listeners.size).toBe(0);
});
it('falls back to a poster after decoder status errors and play exceptions without a retry loop', () => {
  render();
  const player = runtime.players.get(1);
  player.emit('error');
  expect(find(render(), 'video')).toHaveLength(0);
  render();
  expect(player.play).toHaveBeenCalledOnce();
  hooks.reset();
  runtime.players.clear();
  runtime.failPlay = true;
  expect(find(render(), 'video')).toHaveLength(0);
  expect(find(render(), 'image')).toHaveLength(1);
});
