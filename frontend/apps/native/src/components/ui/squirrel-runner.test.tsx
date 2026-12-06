import { beforeEach, describe, expect, it, vi } from 'vitest';
import { elements, hooks } from '../../features/map/native-sheet-test-support';

const runtime = vi.hoisted(() => ({
  hooks: null as any,
  appListener: null as any,
  remove: vi.fn(),
  animations: [] as any[],
  stops: vi.fn(),
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (value: any) => runtime.hooks.useState(value),
  useRef: (value: any) => runtime.hooks.useRef(value),
  useEffect: (effect: any, deps: any) => runtime.hooks.useEffect(effect, deps),
}));
vi.mock('react-native', async () => {
  const native = await import('react-native-web');
  return {
    ...native,
    View: 'view',
    AppState: {
      currentState: 'active',
      addEventListener: (_: string, listener: any) => {
        runtime.appListener = listener;
        return { remove: runtime.remove };
      },
    },
    Animated: {
      ...native.Animated,
      View: 'animated-view',
      Image: 'animated-image',
      timing: (value: any, config: any) => ({ value, ...config }),
      loop: (animation: any) => {
        runtime.animations.push(animation);
        return { start: vi.fn(), stop: runtime.stops };
      },
    },
  };
});
import { StyleSheet } from 'react-native';
import { SquirrelRunner } from './squirrel-runner';

const render = (props = {}) =>
  hooks.render(() => SquirrelRunner({ size: 64, height: 50, reducedMotion: false, ...props }));
const node = (tree: unknown, testID: string) =>
  elements(tree, (n) => n.props.testID === testID)[0]!;
const style = (tree: unknown, testID: string) => StyleSheet.flatten(node(tree, testID).props.style);
const value = (animated: any) => (typeof animated === 'number' ? animated : animated.__getValue());

beforeEach(() => {
  hooks.reset();
  vi.clearAllMocks();
  runtime.hooks = hooks;
  runtime.animations = [];
});

describe('shared two-pose loading squirrel', () => {
  it('switches complete drawings at 230ms without stretching limbs or fading between poses', () => {
    const tree = render();
    const clock = runtime.animations[0];
    expect(clock).toMatchObject({ duration: 500, useNativeDriver: true, isInteraction: false });
    expect(node(tree, 'squirrel-runner-gathered').props.source).not.toEqual(
      node(tree, 'squirrel-runner-kick').props.source,
    );
    for (const [elapsed, gathered, kick] of [
      [0, 1, 0],
      [229, 1, 0],
      [230, 0, 1],
      [499, 0, 1],
      [0, 1, 0],
    ]) {
      clock.value.setValue(elapsed! / 500);
      expect(value(style(tree, 'squirrel-runner-gathered').opacity)).toBe(gathered);
      expect(value(style(tree, 'squirrel-runner-kick').opacity)).toBe(kick);
      const transforms = style(tree, 'squirrel-runner-poses').transform;
      expect(transforms[0]).toEqual({ scaleX: -1 });
      expect(Math.abs(value(transforms[1].translateY))).toBeLessThanOrEqual(64 * 0.018);
    }
    for (const pose of ['gathered', 'kick']) {
      expect(node(tree, `squirrel-runner-${pose}`).props.fadeDuration).toBe(0);
      const frame = style(tree, `squirrel-runner-${pose}`);
      expect(frame.width).toBe(frame.height);
      expect(frame.bottom + 64 * (1 - 458 / 512)).toBe(0);
    }
    expect(node(tree, 'squirrel-runner').props.importantForAccessibility).toBe(
      'no-hide-descendants',
    );
  });

  it.each([{ reducedMotion: true }, { active: false }])('does not loop for %j', (props) => {
    const tree = render(props);
    expect(runtime.animations).toHaveLength(0);
    expect(value(style(tree, 'squirrel-runner-gathered').opacity)).toBe(1);
    expect(value(style(tree, 'squirrel-runner-kick').opacity)).toBe(0);
  });

  it('stops and resets on reduced motion, completion, background and unmount', () => {
    render();
    runtime.animations[0].value.setValue(0.7);
    const reduced = render({ reducedMotion: true });
    expect(runtime.stops).toHaveBeenCalledTimes(1);
    expect(value(style(reduced, 'squirrel-runner-kick').opacity)).toBe(0);
    render();
    render({ active: false });
    expect(runtime.stops).toHaveBeenCalledTimes(2);
    render();
    runtime.appListener('background');
    render();
    expect(runtime.stops).toHaveBeenCalledTimes(3);
    runtime.appListener('inactive');
    render();
    expect(runtime.animations).toHaveLength(3);
    runtime.appListener('active');
    render();
    expect(runtime.animations).toHaveLength(4);
    hooks.reset();
    expect(runtime.stops).toHaveBeenCalledTimes(4);
    expect(runtime.remove).toHaveBeenCalledOnce();
  });
});
