import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { hooks, elements } from './native-sheet-test-support';
const runtime = vi.hoisted(() => ({
  hooks: null as any,
  reduced: false,
  listener: null as any,
  appListener: null as any,
  stops: vi.fn(),
  loops: vi.fn(),
  animations: [] as any[],
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (value: any) => runtime.hooks.useState(value),
  useRef: (value: any) => runtime.hooks.useRef(value),
  useMemo: (factory: any, deps: any) => runtime.hooks.useMemo(factory, deps),
  useEffect: (effect: any, deps: any) => runtime.hooks.useEffect(effect, deps),
}));
vi.mock('./map-home-svg', () => ({ MapHomeSvg: 'svg' }));
vi.mock('react-native', async () => {
  const native = await import('react-native-web');
  return {
    ...native,
    AppState: {
      currentState: 'active',
      addEventListener: (_: string, listener: any) => {
        runtime.appListener = listener;
        return { remove: vi.fn() };
      },
    },
    AccessibilityInfo: {
      announceForAccessibility: vi.fn(),
      isReduceMotionEnabled: async () => runtime.reduced,
      addEventListener: (_: string, listener: any) => {
        runtime.listener = listener;
        return { remove: vi.fn() };
      },
    },
    Animated: {
      ...native.Animated,
      View: 'animated-view',
      timing: (value: any, config: any) => ({ value, ...config }),
      loop: (animation: any, config: any) => {
        runtime.animations.push(animation);
        runtime.loops(config);
        return { start: vi.fn(), stop: runtime.stops };
      },
    },
  };
});
import { MapHomeLoading, MapHomeLoadFailure, MapHomeNotice } from './map-home-loading';
import { ScrollView, StyleSheet } from 'react-native';
import footprintAssets from '../../../assets/squirrel-progress/footprints.json';
import { SquirrelRunner, SquirrelTrail } from '../../components/ui';

async function settle() {
  for (let i = 0; i < 5; i++) await Promise.resolve();
}
function render() {
  return hooks.render(() => MapHomeLoading());
}
function style(tree: any, testID: string) {
  return StyleSheet.flatten(elements(tree, (n) => n.props.testID === testID)[0]!.props.style);
}
function read(value: any): number {
  return typeof value === 'number' ? value : value.__getValue();
}
function footprints(tree: any) {
  return Array.from({ length: 12 }, (_, index) => style(tree, `map-home-loading-paw-${index}`));
}
beforeEach(() => {
  hooks.reset();
  runtime.hooks = hooks;
  runtime.reduced = false;
  runtime.stops.mockClear();
  runtime.loops.mockClear();
  runtime.animations = [];
});
describe('map-centered loading trail', () => {
  it('retains the existing static artwork for recovery notices', () => {
    const data = readFileSync(
      new URL('../../../assets/map-home-loading/squirrel.png', import.meta.url),
    );
    expect(data.length).toBe(753239);
    expect(createHash('sha256').update(data).digest('hex')).toBe(
      '71c10972a0f43e5bdc35eecc8d829d9b127c17c38fe78fe098692b4938b1ff3b',
    );
    const header = new DataView(data.buffer, data.byteOffset, data.byteLength);
    expect([header.getUint32(16), header.getUint32(20), data[25]]).toEqual([1421, 1107, 6]);
  });
  it('reveals only footprints behind the squirrel, then clears the whole trail for the next run', async () => {
    render();
    await settle();
    const tree = render();
    expect(elements(tree, (node) => node.type === SquirrelRunner)[0]!.props).toMatchObject({
      size: 64,
      reducedMotion: false,
    });
    expect(elements(tree, (node) => node.type === SquirrelTrail)).toHaveLength(1);
    const clock = runtime.animations[0];
    expect(clock).toMatchObject({
      duration: 2400,
      toValue: 1,
      useNativeDriver: true,
      isInteraction: false,
    });
    expect(runtime.loops).toHaveBeenCalledWith({ resetBeforeIteration: true });
    expect(footprints(tree).every((paw) => read(paw.opacity) === 0)).toBe(true);
    const counts: number[] = [];
    for (const elapsed of [500, 1000, 1750, 2200]) {
      clock.value.setValue(elapsed / clock.duration);
      const runnerX = read(style(tree, 'map-home-loading-squirrel').transform[0].translateX);
      const visible = footprints(tree).filter((paw) => read(paw.opacity) > 0);
      expect(visible.every((paw) => paw.left + paw.width / 2 <= runnerX)).toBe(true);
      expect(visible.every((paw) => read(paw.opacity) <= 0.88)).toBe(true);
      counts.push(visible.length);
    }
    expect(counts[0]).toBeGreaterThan(0);
    expect(counts[1]).toBeGreaterThan(counts[0]!);
    expect(counts[2]).toBeGreaterThan(counts[1]!);
    expect(counts[3]).toBe(12);
    clock.value.setValue(0.97);
    expect(footprints(tree).every((paw) => read(paw.opacity) === 0)).toBe(true);
    clock.value.setValue(0);
    expect(footprints(tree).every((paw) => read(paw.opacity) === 0)).toBe(true);
    expect(elements(tree, (node) => node.type === 'svg').map((node) => node.props.xml)).toEqual(
      footprintAssets.empty.flatMap((empty, index) => [empty, footprintAssets.filled[index]]),
    );
  });
  it('keeps the trail behind the runner after a narrow layout without restarting the native clock', async () => {
    render();
    await settle();
    let tree = render();
    elements(tree, (n) => n.props.testID === 'map-home-loading-rail')[0]!.props.onLayout({
      nativeEvent: { layout: { width: 280 } },
    });
    tree = render();
    const clock = runtime.animations[0];
    clock.value.setValue(0.5);
    const runnerX = read(style(tree, 'map-home-loading-squirrel').transform[0].translateX);
    for (const paw of footprints(tree)) {
      if (read(paw.opacity) > 0) expect(paw.left + paw.width / 2).toBeLessThanOrEqual(runnerX);
      expect(paw.left + paw.width).toBeLessThan(280);
    }
    expect(runtime.loops).toHaveBeenCalledTimes(1);
    // A hidden layout must not create non-monotonic interpolation ranges.
    elements(tree, (n) => n.props.testID === 'map-home-loading-rail')[0]!.props.onLayout({
      nativeEvent: { layout: { width: 0 } },
    });
    expect(() => render()).not.toThrow();
  });
  it('stops on reduced motion and unmount, with a static partial trail and no bouncing', async () => {
    render();
    await settle();
    render();
    expect(runtime.loops).toHaveBeenCalledTimes(1);
    runtime.listener(true);
    const reduced = render();
    expect(runtime.stops).toHaveBeenCalledTimes(1);
    expect(elements(reduced, (node) => node.type === SquirrelRunner)[0]!.props.reducedMotion).toBe(
      true,
    );
    const visible = footprints(reduced).filter((paw) => read(paw.opacity) > 0);
    expect(visible.length).toBeGreaterThan(0);
    expect(visible.length).toBeLessThan(12);
    runtime.listener(false);
    const moving = render();
    expect(footprints(moving).every((paw) => read(paw.opacity) === 0)).toBe(true);
    expect(runtime.loops).toHaveBeenCalledTimes(2);
    hooks.reset();
    expect(runtime.stops).toHaveBeenCalledTimes(2);
  });
  it('suspends the trail clock in the background and restarts on return', async () => {
    render();
    await settle();
    render();
    runtime.appListener('background');
    render();
    expect(runtime.stops).toHaveBeenCalledTimes(1);
    expect(runtime.loops).toHaveBeenCalledTimes(1);
    runtime.appListener('active');
    render();
    expect(runtime.loops).toHaveBeenCalledTimes(2);
  });
});

describe('map recovery cards', () => {
  it('keeps the inline failure in normal flow with its own retry, without a nested scroller', () => {
    const onRetry = vi.fn();
    const tree = MapHomeNotice(MapHomeLoadFailure({ onRetry, inline: true }).props);
    const card = elements(tree, (node) => node.props.testID === 'map-home-load-failure')[0]!;
    expect(StyleSheet.flatten(card.props.style).position).not.toBe('absolute');
    expect(elements(tree, (node) => node.type === ScrollView)).toHaveLength(0);
    const retry = elements(tree, (node) => node.props.accessibilityRole === 'button')[0]!;
    expect(StyleSheet.flatten(retry.props.style).minHeight).toBeGreaterThanOrEqual(44);
    retry.props.onPress();
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('retains the centered, scrollable presentation for standalone notices', () => {
    const tree = MapHomeNotice({ title: '아직 저장한 장소가 없어요' });
    const notice = elements(tree, (node) => node.props.testID === 'map-home-notice')[0]!;
    expect(StyleSheet.flatten(notice.props.style)).toMatchObject({
      position: 'absolute',
      justifyContent: 'center',
    });
    expect(elements(tree, (node) => node.type === ScrollView)).toHaveLength(1);
    expect(elements(tree, (node) => node.props.accessibilityRole === 'button')).toHaveLength(0);
  });
});
