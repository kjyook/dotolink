import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { HomeSquirrelMotionProps } from './home-squirrel-motion';

const runtime = vi.hoisted(() => ({
  index: 0,
  effectsIndex: 0,
  states: [] as any[],
  effects: [] as any[],
  shared: [] as any[],
  compileFails: false,
  images: [] as { dispose: ReturnType<typeof vi.fn> }[],
  data: vi.fn(async () => ({ dispose: vi.fn() })),
  state(initial: any) {
    const index = runtime.index++;
    if (!(index in runtime.states))
      runtime.states[index] = typeof initial === 'function' ? initial() : initial;
    return [
      runtime.states[index],
      (next: any) => {
        runtime.states[index] = typeof next === 'function' ? next(runtime.states[index]) : next;
      },
    ];
  },
  effect(effect: () => void | (() => void), deps: readonly unknown[]) {
    const index = runtime.effectsIndex++,
      old = runtime.effects[index];
    if (old && deps.every((v, i) => v === old.deps[i]) && deps.length === old.deps.length) return;
    old?.cleanup?.();
    runtime.effects[index] = { deps, cleanup: effect() };
  },
  value(initial: any) {
    const [shared] = runtime.state(() => {
      const value = {
        current: initial,
        animation: null as any,
        get value() {
          return value.current;
        },
        set value(next: any) {
          if (next?.kind === 'timing' || next?.kind === 'repeat')
            value.animation = { ...next, from: value.current, elapsed: 0 };
          else {
            value.current = next;
            value.animation = null;
          }
        },
      };
      runtime.shared.push(value);
      return value;
    });
    return shared;
  },
  advance(ms: number) {
    for (const value of runtime.shared) {
      const job = value.animation;
      if (!job) continue;
      job.elapsed += ms;
      const timing = job.kind === 'repeat' ? job.animation : job;
      const elapsed =
        job.kind === 'repeat'
          ? job.elapsed % timing.duration
          : Math.min(job.elapsed, timing.duration);
      value.current = job.from + ((timing.to - job.from) * elapsed) / timing.duration;
      if (job.kind !== 'repeat' && elapsed === timing.duration) value.animation = null;
    }
  },
  cleanup() {
    runtime.effects.forEach((effect) => effect.cleanup?.());
  },
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: runtime.state,
  useRef: (value: unknown) => runtime.state(() => ({ current: value }))[0],
  useEffect: runtime.effect,
  useLayoutEffect: runtime.effect,
  useMemo: (fn: () => unknown) => fn(),
}));
vi.mock('react-native', () => ({
  View: 'View',
  Image: { resolveAssetSource: (module: number) => ({ uri: String(module) }) },
  StyleSheet: { absoluteFill: { position: 'absolute', inset: 0 } },
}));
vi.mock('@shopify/react-native-skia', () => ({
  Canvas: 'Canvas',
  Fill: 'Fill',
  ImageShader: 'ImageShader',
  Shader: 'Shader',
  Skia: {
    RuntimeEffect: {
      Make: () => {
        if (runtime.compileFails) throw new Error('unsupported shader');
        return {};
      },
    },
    Data: { fromURI: runtime.data },
    Image: {
      MakeImageFromEncoded: () => {
        const image = { dispose: vi.fn() };
        runtime.images.push(image);
        return image;
      },
    },
  },
}));
vi.mock('react-native-reanimated', () => ({
  useSharedValue: runtime.value,
  useDerivedValue: (fn: () => unknown) => ({
    get value() {
      return fn();
    },
  }),
  cancelAnimation: (value: any) => {
    value.animation = null;
  },
  Easing: { linear: 'linear' },
  withTiming: (to: number, options: { duration: number }) => ({ kind: 'timing', to, ...options }),
  withRepeat: (animation: unknown) => ({ kind: 'repeat', animation }),
}));
import { SkiaSquirrel } from './skia-squirrel';
const props: HomeSquirrelMotionProps = {
  source: { key: 'original-hash@2', module: 1 },
  outfitId: null,
  interactionEpoch: 0,
  fallback: 'exact-original',
};
type Node = { type?: unknown; props?: Record<string, any> };
function nodes(value: any): Node[] {
  if (Array.isArray(value)) return value.flatMap(nodes);
  if (!value || typeof value !== 'object') return [];
  return [value, ...nodes(value.props?.children)];
}
function render(next = props, component = SkiaSquirrel) {
  runtime.index = runtime.effectsIndex = 0;
  return nodes(component(next));
}
const flush = async () => {
  for (let i = 0; i < 8; i++) await Promise.resolve();
};
async function ready(next = props) {
  const tree = render(next);
  tree[0]!.props!.onLayout({ nativeEvent: { layout: { width: 256, height: 256 } } });
  await flush();
  return render(next);
}
const uniforms = (tree: Node[]) =>
  tree.find((node) => node.type === 'Shader')!.props!.uniforms.value;
beforeEach(() => {
  runtime.index = runtime.effectsIndex = 0;
  runtime.states = [];
  runtime.effects = [];
  runtime.shared = [];
  runtime.images = [];
  runtime.compileFails = false;
  runtime.data.mockClear();
});
afterEach(() => runtime.cleanup());

describe('the actual Native UI motion clock and resources', () => {
  it('plays only a fresh tap once, ignores overlapping taps and returns to ambient motion', async () => {
    let tree = await ready({ ...props, tickleEpoch: 4 });
    expect(uniforms(tree).reaction).toEqual([0, 0, 0]);
    runtime.advance(32000);
    tree = render({ ...props, tickleEpoch: 5, interactionEpoch: 1 });
    runtime.advance(340);
    expect(uniforms(tree).pose).toEqual([0, 0, 1, 1]);
    expect(uniforms(tree).reaction[0]).toBeCloseTo(0.02);
    expect(uniforms(tree).reaction.slice(1)).toEqual([2.8, 1.6]);
    tree = render({ ...props, tickleEpoch: 6, interactionEpoch: 2 });
    runtime.advance(1460);
    expect(uniforms(tree).reaction).toEqual([0, 0, 0]);
    expect(uniforms(tree).pose[3]).toBe(0);
    tree = render({ ...props, tickleEpoch: 7, interactionEpoch: 3 });
    runtime.advance(340);
    expect(uniforms(tree).pose[3]).toBe(1);
    expect(runtime.images).toHaveLength(1);
    runtime.cleanup();
    expect(runtime.shared.every((value) => value.animation === null)).toBe(true);
  });
  it('discards a reaction on texture replacement and does not queue taps while preparing', async () => {
    await ready();
    let tree = render({ ...props, tickleEpoch: 1 });
    runtime.advance(340);
    expect(uniforms(tree).pose[3]).toBe(1);
    const next = { ...props, source: { key: 'next-avatar', module: 2 }, tickleEpoch: 2 };
    expect(render(next).some((node) => node.type === 'Canvas')).toBe(false);
    await flush();
    tree = render(next);
    runtime.advance(340);
    expect(uniforms(tree).reaction).toEqual([0, 0, 0]);
    expect(uniforms(tree).pose[3]).toBe(0);
  });
  it('matches the static contained avatar in non-square hero rects without resetting motion on resize', async () => {
    let tree = await ready();
    runtime.advance(13900);
    for (const [width, height, expected] of [
      [390, 240, { left: 75, top: 0, width: 240, height: 240 }],
      [160, 240, { left: 0, top: 40, width: 160, height: 160 }],
      [158, 147, { left: 5.5, top: 0, width: 147, height: 147 }],
    ] as const) {
      tree[0]!.props!.onLayout({ nativeEvent: { layout: { width, height } } });
      tree = render();
      expect(tree.find((node) => node.type === 'Canvas')!.props!.style).toEqual({
        position: 'absolute',
        ...expected,
      });
      expect(uniforms(tree).canvas).toEqual([expected.width, expected.height]);
      expect(uniforms(tree).pose[0]).toBeCloseTo(1);
      expect(runtime.images).toHaveLength(1);
    }
  });
  it('keeps the five second blink cadence across the 36 second idle loop', async () => {
    const tree = await ready();
    runtime.advance(38880);
    expect(uniforms(tree).pose[2]).toBe(1);
    runtime.advance(1000);
    expect(uniforms(tree).pose[2]).toBe(0);
    runtime.advance(34000);
    expect(uniforms(tree).pose[2]).toBe(1);
    runtime.advance(1000);
    expect(uniforms(tree).pose[2]).toBe(0);
  });
  it('executes the bounded idle clock, interrupts sleep in 200ms and cancels all UI jobs on unmount', async () => {
    let tree = await ready();
    expect(uniforms(tree).pose).toEqual([0, 0, 0, 0]);
    runtime.advance(13900);
    expect(uniforms(tree).pose[0]).toBeCloseTo(1);
    runtime.advance(18100);
    expect(uniforms(tree).pose[1]).toBe(1);
    expect(uniforms(tree).pose[2]).toBe(1);
    tree = render({ ...props, interactionEpoch: 1 });
    expect(uniforms(tree).pose[1]).toBe(1);
    runtime.advance(200);
    expect(uniforms(tree).pose.slice(0, 3)).toEqual([0, 0, 0]);
    runtime.cleanup();
    expect(runtime.shared.every((value) => value.animation === null)).toBe(true);
    expect(runtime.images[0]!.dispose).toHaveBeenCalledOnce();
  });
  it('never draws a new costume with an old texture and resets after source replacement', async () => {
    const tree = await ready();
    runtime.advance(32000);
    expect(uniforms(tree).pose[2]).toBe(1);
    const next = {
      ...props,
      source: { key: 'bunny-hash@2', module: 2 },
      outfitId: 'outfit.cloud-bunny',
    } as typeof props;
    expect(render(next).some((node) => node.type === 'Canvas')).toBe(false);
    await flush();
    const replaced = render(next);
    expect(uniforms(replaced).leftEye).toEqual([111, 286, 17, 23]);
    expect(uniforms(replaced).pose.slice(0, 3)).toEqual([0, 0, 0]);
    expect(runtime.images[0]!.dispose).toHaveBeenCalledOnce();
  });
  it('retains the original and starts no clock when Native SKSL compilation throws', async () => {
    vi.resetModules();
    runtime.compileFails = true;
    const failed = await import('./skia-squirrel');
    const tree = render(props, failed.SkiaSquirrel);
    expect(tree[0]!.props!.children).toBe('exact-original');
    expect(runtime.data).not.toHaveBeenCalled();
    expect(runtime.shared.every((value) => value.animation === null)).toBe(true);
  });
});
