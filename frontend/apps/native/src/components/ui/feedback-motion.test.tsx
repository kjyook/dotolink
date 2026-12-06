import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { hooks, elements } from '../../features/map/native-sheet-test-support';

const runtime = vi.hoisted(() => ({
  enabled: true, os: 'android',
  animations: [] as { config: any; stop: ReturnType<typeof vi.fn>; finish?: (value: { finished: boolean }) => void }[],
  reduced: undefined as undefined | ((value: boolean) => void),
  initial: undefined as undefined | ((value: boolean) => void),
  app: undefined as undefined | ((state: string) => void),
  removeReduce: vi.fn(), removeApp: vi.fn(),
}));
vi.mock('react', async load => ({
  ...await load<typeof import('react')>(),
  useState: hooks.useState.bind(hooks), useRef: hooks.useRef.bind(hooks),
  useMemo: hooks.useMemo.bind(hooks), useEffect: hooks.useEffect.bind(hooks),
  useContext: () => runtime.enabled,
}));
vi.mock('react-native', () => ({
  View: 'view', Modal: 'modal', StyleSheet: { create: (value: any) => value },
  Platform: { get OS() { return runtime.os; } },
  AccessibilityInfo: {
    isReduceMotionEnabled: () => new Promise<boolean>(resolve => { runtime.initial = resolve; }),
    addEventListener: (_: string, listener: (value: boolean) => void) => {
      runtime.reduced = listener; return { remove: runtime.removeReduce };
    },
  },
  AppState: { currentState: 'active', addEventListener: (_: string, listener: (value: string) => void) => {
    runtime.app = listener; return { remove: runtime.removeApp };
  } },
  Easing: { bezier: () => 'easing' },
  Animated: {
    View: 'animated-view',
    Value: class {
      constructor(public value: number) {}
      setValue(value: number) { this.value = value; }
      interpolate(config: any) { return { parent: this, config }; }
    },
    timing: (_value: any, config: any) => {
      const item = { config, stop: vi.fn(), finish: undefined as undefined | ((value: { finished: boolean }) => void) };
      runtime.animations.push(item);
      return { start: (callback: typeof item.finish) => { item.finish = callback; }, stop: item.stop };
    },
    sequence: (steps: any[]) => ({ start: () => steps.forEach(step => step.start()), stop: () => steps.forEach(step => step.stop()) }),
  },
}));
import { FeedbackMotionProvider, useFeedbackPresence } from './feedback-motion';
import { FeedbackModal } from './feedback-modal';
import { CheckboxMark } from './checkbox-mark';
import { SelectionFeedback } from './selection-feedback';

beforeEach(() => {
  hooks.reset(); runtime.enabled = true; runtime.os = 'android'; runtime.animations = [];
  vi.clearAllMocks(); vi.useFakeTimers();
  vi.stubGlobal('requestAnimationFrame', (callback: () => void) => setTimeout(callback, 16));
  vi.stubGlobal('cancelAnimationFrame', (id: ReturnType<typeof setTimeout>) => clearTimeout(id));
});
afterEach(() => { hooks.reset(); vi.useRealTimers(); vi.unstubAllGlobals(); });

it('starts static, honors a newer accessibility event over the initial read, and removes both subscriptions', async () => {
  const render = () => hooks.render(() => FeedbackMotionProvider({ children: null })) as any;
  expect(render().props.value).toBe(false);
  runtime.reduced!(true); runtime.initial!(false); await Promise.resolve();
  expect(render().props.value).toBe(false);
  runtime.reduced!(false); expect(render().props.value).toBe(true);
  runtime.app!('background'); expect(render().props.value).toBe(false);
  runtime.app!('active'); expect(render().props.value).toBe(true);
  hooks.reset(); expect(runtime.removeApp).toHaveBeenCalledOnce(); expect(runtime.removeReduce).toHaveBeenCalledOnce();
});

it('keeps a reopened toast/sheet mounted after a stale close finishes and removes an inactive owner immediately', () => {
  const render = (visible: boolean, active = true) => hooks.render(() => useFeedbackPresence(visible, 180, 140, active)) as any;
  expect(render(true).present).toBe(true);
  render(false); const closing = runtime.animations.at(-1)!;
  expect(render(true).present).toBe(true); expect(closing.stop).toHaveBeenCalledOnce();
  closing.finish!({ finished: true }); expect(render(true).present).toBe(true);
  expect(render(true, false).present).toBe(false);
  expect(runtime.animations.at(-1)!.stop).toHaveBeenCalledOnce();
});

it('stops an in-flight transition and snaps to the right visibility when motion is disabled', () => {
  const render = (visible: boolean) => hooks.render(() => useFeedbackPresence(visible, 180, 140)) as any;
  render(true); render(false); const closing = runtime.animations.at(-1)!;
  runtime.enabled = false;
  const closed = render(false); expect(closed.present).toBe(false); expect(closed.progress.value).toBe(0);
  expect(closing.stop).toHaveBeenCalledOnce();
  expect(render(true).progress.value).toBe(1);
});

it.each(['android', 'ios'])('retains the closing panel without interaction and restores focus once after %s dismissal', os => {
  runtime.os = os; const dismiss = vi.fn(), back = vi.fn();
  const render = (visible: boolean) => hooks.render(() => FeedbackModal({ visible, onDismiss: dismiss, onRequestClose: back,
    children: visible ? <span>Original panel</span> : null })) as any;
  render(true); let root = render(false);
  expect(root.props.visible).toBe(true);
  const closing = elements(root, node => node.type === 'animated-view')[0]!;
  expect(closing.props.pointerEvents).toBe('none'); expect(closing.props.accessibilityElementsHidden).toBe(true);
  expect(closing.props.children.props.children).toBe('Original panel');
  root.props.onRequestClose(); expect(back).not.toHaveBeenCalled();
  runtime.animations.at(-1)!.finish!({ finished: true }); root = render(false);
  expect(root.props.visible).toBe(false); expect(dismiss).not.toHaveBeenCalled();
  vi.runAllTimers(); if (os === 'ios') root.props.onDismiss();
  expect(dismiss).toHaveBeenCalledOnce(); root.props.onDismiss(); expect(dismiss).toHaveBeenCalledOnce();
});

it.each(['reopen', 'inactive', 'unmount'])('cancels pending Android return focus on %s', change => {
  runtime.enabled = false; const dismiss = vi.fn();
  const render = (visible: boolean, active = true) => hooks.render(() => FeedbackModal({ visible, active, onDismiss: dismiss })) as any;
  render(true); render(false);
  if (change === 'reopen') render(true);
  else if (change === 'inactive') render(false, false);
  else hooks.reset();
  vi.runAllTimers(); expect(dismiss).not.toHaveBeenCalled();
});

it('draws a changed checkbox once and cancels the stroke for mixed, reduced motion and unmount', () => {
  const render = (checked: boolean, mixed = false) => hooks.render(() => CheckboxMark({ checked, mixed }));
  render(false); render(true); expect(runtime.animations).toHaveLength(1);
  expect(runtime.animations[0]!.config).toMatchObject({ duration: 160, useNativeDriver: false });
  render(true, true); expect(runtime.animations[0]!.stop).toHaveBeenCalledOnce();
  render(false); runtime.enabled = false; render(true); expect(runtime.animations).toHaveLength(1);
  hooks.reset();
});

it('does not bounce favorites on initial async reads, but responds to selection and cancels when motion stops', () => {
  const render = (selected: boolean, ready = true) => hooks.render(() => SelectionFeedback({ selected, ready, children: null }));
  render(false, false); render(true); expect(runtime.animations).toHaveLength(0);
  render(false); render(true); expect(runtime.animations.map(item => item.config.toValue)).toEqual([1, 1.16, 1]);
  runtime.enabled = false; render(true);
  expect(runtime.animations.at(-1)!.stop).toHaveBeenCalledOnce();
});
