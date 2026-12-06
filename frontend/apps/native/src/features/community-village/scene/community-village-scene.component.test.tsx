import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createElement, useEffect } from 'react';

const env = vi.hoisted(() => ({
  reduced: false,
  canvas: 'ready' as 'ready' | 'none',
  appState: 'active' as string | null,
  appListener: null as ((state: string) => void) | null,
  frameActive: [] as boolean[],
  announce: [] as string[],
}));

vi.mock('react-native', () => ({
  View: 'view',
  Pressable: 'pressable',
  Image: 'rn-image',
  StyleSheet: { create: (v: unknown) => v, absoluteFill: { position: 'absolute' } },
  AppState: {
    get currentState() { return env.appState; },
    addEventListener: (_: string, listener: (state: string) => void) => {
      env.appListener = listener;
      return { remove: () => { env.appListener = null; } };
    },
  },
  AccessibilityInfo: { announceForAccessibility: (message: string) => env.announce.push(message) },
}));
vi.mock('expo-image', () => ({ Image: 'expo-image' }));
vi.mock('react-native-reanimated', async () => {
  const { useRef } = await import('react');
  return {
    default: { View: 'animated-view' },
    useSharedValue: <T,>(value: T) => useRef({ value }).current,
    useFrameCallback: () => ({ setActive: (on: boolean) => env.frameActive.push(on) }),
    useAnimatedStyle: (style: () => unknown) => style(),
  };
});
vi.mock('../../../components/ui', () => ({ useSquirrelReducedMotion: () => env.reduced }));
vi.mock('./assets', () => ({ VILLAGE_BACKGROUND: 11, VILLAGE_SQUIRREL: 12, VILLAGE_SQUIRREL_SOURCE: { key: 'default-landing-squirrel-bd47fc7b', module: 12 } }));
function FakeCanvas(props: { onReady: () => void }) {
  useEffect(() => props.onReady(), [props.onReady]);
  return createElement('fake-canvas', props);
}
vi.mock('./canvas-loader', () => ({ loadVillageCanvas: () => (env.canvas === 'ready' ? FakeCanvas : null) }));

import { mountReact, type HostNode } from '../../app-launch/react-mount.test-support';
import { coverProjection, toScreen } from '../model/projection';
import { CommunityVillageScene } from './community-village-scene';

const projection = coverProjection(390, 753);
const mounts: ReturnType<typeof mountReact>[] = [];
beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(1_000_000);
  Object.assign(env, { reduced: false, canvas: 'ready', appState: 'active', appListener: null, frameActive: [], announce: [] });
});
afterEach(() => {
  mounts.splice(0).forEach((m) => m.unmount());
  vi.useRealTimers();
});

function Renderer(props: { enabled: boolean; source: { key: string } }) {
  return createElement('brand-squirrel', props);
}
function setup(active = true, onBuildingPress?: (index: number) => boolean | void) {
  const view = mountReact();
  mounts.push(view);
  const render = (on: boolean) =>
    view.render(<CommunityVillageScene active={on} squirrelRenderer={Renderer} onBuildingPress={onBuildingPress} />);
  render(active);
  const node = (id: string) => view.all().find((n) => n.props.testID === id);
  view.flush(() => (node('community-village')!.props.onLayout as (e: unknown) => void)({ nativeEvent: { layout: { width: 390, height: 753 } } }));
  // The canvas reports readiness from a passive effect; commit that update like React would.
  render(active);
  const canvas = () => view.all().find((n) => n.props.projection && n.props.reactions) as HostNode | undefined;
  const reactions = () => ((canvas()?.props.reactions as { value: { kind: string; index: number }[] }) ?? { value: [] }).value;
  const tapArt = (x: number, y: number) => {
    const s = toScreen(projection, x, y);
    view.flush(() => (node('village-touch-surface')!.props.onPress as (e: unknown) => void)({ nativeEvent: { locationX: s.x, locationY: s.y } }));
  };
  return { view, node, render, reactions, tapArt };
}

describe('CommunityVillageScene', () => {
  it('shows the village with one touch surface, labelled targets and no text overlay', () => {
    const { view, node } = setup();
    expect(view.all().some((n) => n.type === 'expo-image' && n.props.contentFit === 'cover')).toBe(true);
    expect(view.all().filter((n) => n.type === '#text')).toHaveLength(0);
    const layer = node('village-touch-layer')!;
    expect(layer.children[0]!.props).toMatchObject({ accessible: true, accessibilityLabel: '도토리 마을' });
    expect(node('village-touch-surface')!.props.accessible).toBe(false);
    const targets = view.all().filter((n) => String(n.props.testID).startsWith('village-target-'));
    expect(new Set(targets.map((t) => t.props.accessibilityLabel))).toEqual(
      new Set(['덤불', '깃발 줄', '분수', '우체통', '가로등', '개울', '마을회관', '공지사항', '랭킹', '놀이터', '꾸미기상점', '명예의 전당']),
    );
    expect(targets.every((t) => t.props.pointerEvents === 'none' && t.props.accessibilityRole === 'button')).toBe(true);
  });

  it('records in-place reactions by priority, announces once and never opens the CTA sheet', () => {
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    const { view, tapArt, reactions } = setup();
    tapArt(447, 958);
    tapArt(64, 753);
    tapArt(636, 737);
    tapArt(450, 300);
    tapArt(770, 985);
    // The playground tap replaces the town hall glow: one building glow at a time.
    expect(reactions().map((r) => r.kind)).toEqual(['fountain', 'mailbox', 'lamp', 'glow', 'sparkles']);
    expect(reactions()[3]!.index).toBe(3);
    expect(reactions()[2]!.index).toBe(3);
    expect(env.announce).toEqual(['분수가 퐁 튀어요', '편지가 날아가요', '가로등이 환해져요', '마을회관 건물이 빛나요', '놀이터 건물이 빛나요']);
    expect(view.all().some((n) => n.props.testID === 'village-building-sheet')).toBe(false);
    expect(fetch).not.toHaveBeenCalled();
    vi.unstubAllGlobals();
  });

  it('reports building taps after their reaction through touch and screen-reader activation', () => {
    const calls: { index: number; reactions: string[]; announced: number }[] = [];
    let read: () => { kind: string }[] = () => [];
    const { view, node, tapArt, reactions } = setup(true, (index) =>
      void calls.push({ index, reactions: read().map((r) => r.kind), announced: env.announce.length }),
    );
    read = reactions;
    tapArt(447, 958);
    tapArt(770, 985);
    view.flush(() =>
      (node('village-target-building-5')!.props.onAccessibilityAction as (e: unknown) => void)({ nativeEvent: { actionName: 'activate' } }),
    );
    // Fountain is a prop: no call. Each building call comes after its glow; a callback that does not claim
    // the tap (no `true`) leaves the scene's own announcement in place.
    expect(calls.map((c) => c.index)).toEqual([3, 5]);
    expect(calls[0]!.reactions).toContain('glow');
    expect(calls[0]!.announced).toBe(1);
    expect(calls[1]!.announced).toBe(2);
    expect(env.announce).toHaveLength(3);
    expect(view.all().some((n) => n.props.testID === 'village-building-sheet')).toBe(false);
  });

  it('skips the scene announcement when the building callback opens its own announced UI', () => {
    const { tapArt, reactions } = setup(true, () => true);
    tapArt(770, 985); // the playground building
    expect(reactions().map((r) => r.kind)).toContain('glow');
    expect(env.announce).toEqual([]);
  });

  it('lets screen-reader activation run the same target', () => {
    const { view, node, reactions } = setup();
    view.flush(() => (node('village-target-fountain')!.props.onAccessibilityAction as (e: unknown) => void)({ nativeEvent: { actionName: 'activate' } }));
    expect(reactions().map((r) => r.kind)).toEqual(['fountain']);
  });

  it('peeks one bundled squirrel, extends on the same bush and moves to another bush', () => {
    const { view, node, tapArt } = setup();
    tapArt(300, 1285);
    const peek = () => view.all().find((n) => n.props.testID === 'village-squirrel');
    const renderer = () => view.all().filter((n) => n.type === 'brand-squirrel');
    expect(peek()).toBeDefined();
    expect(env.announce).toEqual(['다람쥐가 고개를 내밀었어요']);
    expect(view.all().filter((n) => n.props.testID === 'village-squirrel')).toHaveLength(1);
    expect(renderer()).toHaveLength(1);
    expect(renderer()[0]!.props).toMatchObject({ enabled: true, source: { key: 'default-landing-squirrel-bd47fc7b', module: 12 } });
    const firstLeft = (peek()!.props.style as object[]).flat().find((s) => s && 'left' in (s as object)) as { left: number };
    tapArt(612, 1295);
    const secondLeft = (peek()!.props.style as object[]).flat().find((s) => s && 'left' in (s as object)) as { left: number };
    expect(secondLeft.left).toBeGreaterThan(firstLeft.left);
    view.flush(() => vi.advanceTimersByTime(2_950));
    expect(peek()).toBeUndefined();
    expect(node('village-touch-layer')).toBeDefined();
  });

  it('uses static highlights and a static squirrel under Reduce Motion', () => {
    env.reduced = true;
    const { view, tapArt, reactions } = setup();
    tapArt(447, 958);
    tapArt(300, 1285);
    expect(reactions().map((r) => r.kind)).toEqual(['highlight', 'highlight']);
    expect(view.all().some((n) => n.type === 'rn-image')).toBe(true);
    expect(view.all().some((n) => n.type === 'brand-squirrel')).toBe(false);
    view.flush(() => vi.advanceTimersByTime(2_600));
    expect(view.all().some((n) => n.props.testID === 'village-squirrel')).toBe(false);
  });

  it('stops the clock, drops reactions and hides targets when inactive or backgrounded', () => {
    const { view, render, tapArt, reactions } = setup();
    expect(env.frameActive.at(-1)).toBe(true);
    tapArt(447, 958);
    view.flush(() => render(false));
    expect(env.frameActive.at(-1)).toBe(false);
    expect(reactions()).toEqual([]);
    expect(view.all().some((n) => n.props.testID === 'village-touch-layer')).toBe(false);
    vi.setSystemTime(1_010_000);
    view.flush(() => render(true));
    expect(env.frameActive.at(-1)).toBe(true);
    // The day continues from the wall clock instead of restarting.
    const canvas = view.all().find((n) => n.props.projection && n.props.sceneMs)!;
    expect((canvas.props.sceneMs as { value: number }).value).toBe(1_010_000);
    view.flush(() => env.appListener!('background'));
    expect(env.frameActive.at(-1)).toBe(false);
  });

  it('treats a null AppState as background', () => {
    env.appState = null;
    const { view } = setup();
    expect(env.frameActive.at(-1)).toBe(false);
    expect(view.all().some((n) => n.props.testID === 'village-touch-layer')).toBe(false);
  });

  it('falls back to the static background and tint without Skia, with no hit targets', () => {
    env.canvas = 'none';
    const { view } = setup();
    expect(view.all().some((n) => n.type === 'expo-image')).toBe(true);
    expect(view.all().filter((n) => n.type === 'view' && n.props.pointerEvents === 'none').length).toBeGreaterThanOrEqual(2);
    expect(view.all().some((n) => n.props.testID === 'village-touch-layer')).toBe(false);
  });
});
