import { beforeEach, describe, expect, it, vi } from 'vitest';
import type {
  PageNavigation,
  PageBackPolicy,
  PageStackProps,
} from '../components/layout/page-navigation';
import { hooks, elements } from '../features/map/native-sheet-test-support';

const native = vi.hoisted(() => ({
  appState: 'active',
  appStateListener: undefined as ((state: string) => void) | undefined,
  state: { routes: [{ name: 'root', key: 'retained-root' }] },
  dispatch: vi.fn(),
  resume: vi.fn(),
  goBack: vi.fn(),
  setOptions: vi.fn(),
  prevented: false,
  prevent: (() => undefined) as () => void,
}));
vi.mock('react', async (original) => {
  const real = await original<typeof import('react')>();
  const { hooks } = await import('../features/map/native-sheet-test-support');
  return {
    ...real,
    useState: hooks.useState.bind(hooks),
    useRef: hooks.useRef.bind(hooks),
    useEffect: hooks.useEffect.bind(hooks),
    useCallback: (fn: unknown, deps: unknown[]) => hooks.useMemo(() => fn, deps),
  };
});
vi.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  View: 'view',
  AppState: {
    get currentState() {
      return native.appState;
    },
    addEventListener: (_event: string, listener: (state: string) => void) => {
      native.appStateListener = listener;
      return {
        remove: () => {
          native.appStateListener = undefined;
        },
      };
    },
  },
}));
vi.mock('@react-navigation/native', () => ({
  CommonActions: { reset: (state: unknown) => ({ type: 'RESET', payload: state }) },
  NavigationContainer: 'container',
  NavigationIndependentTree: 'independent',
  useNavigationContainerRef: () => ref,
  usePreventRemove: (
    prevent: boolean,
    fn: (event: { data: { action: { type: string } } }) => void,
  ) => {
    native.prevented = prevent;
    native.prevent = () => fn({ data: { action: { type: 'GO_BACK' } } });
  },
}));
vi.mock('@react-navigation/native-stack', () => ({
  createNativeStackNavigator: () => ({ Navigator: 'stack', Screen: 'screen' }),
}));
import { IOSPageStack, NativeStackPage } from './native-page-stack';
const ref = { isReady: () => true, getRootState: () => native.state, dispatch: native.dispatch };
const navigation = {
  goBack: native.goBack,
  setOptions: native.setOptions,
  dispatch: native.resume,
};
// Transport doubles exercise production adapter callbacks. Real UIKit evidence is separate.
function render(fn: () => unknown) {
  for (let i = 0; i < 20; i++) {
    hooks.cursor = 0;
    hooks.dirty = false;
    const tree = fn();
    hooks.effects.splice(0).forEach((effect) => effect());
    if (!hooks.dirty) return tree;
  }
  throw new Error('Unsettled page');
}
function stack(pages: PageStackProps['pages'], active = true) {
  const tree = render(() => IOSPageStack({ pages, active }));
  return {
    tree,
    container: elements(tree, (node) => node.type === 'container')[0]!,
    screens: elements(tree, (node) => node.type === 'screen'),
    arrive: (name: string) =>
      elements(tree, (node) => node.type === 'stack')[0]!
        .props.screenListeners({ route: { name } })
        .transitionEnd({ data: { closing: false } }),
  };
}
beforeEach(() => {
  hooks.reset();
  vi.clearAllMocks();
  native.appState = 'active';
  native.state = { routes: [{ name: 'root', key: 'retained-root' }] };
});
describe('production native page adapter', () => {
  it('does not interpret registering a new route as a completed pop', () => {
    const back = vi.fn();
    const pages = [
      { id: 'root', render: () => null },
      { id: 'detail', render: () => null },
    ];
    const { container, screens, arrive } = stack(pages);
    screens[1]!.props.children({ navigation }).props.policies.set('detail', { onBack: back });
    container.props.onStateChange({ routes: [{ name: 'root' }] });
    expect(back).not.toHaveBeenCalled();
    container.props.onStateChange({ routes: [{ name: 'root' }, { name: 'detail' }] });
    container.props.onStateChange({ routes: [{ name: 'root' }] });
    expect(back).not.toHaveBeenCalled();
    arrive('root');
    expect(back).toHaveBeenCalledOnce();
  });
  it('preserves the parent instance key when adding a child and uses platform edge gestures', () => {
    const pages = [
      { id: 'root', render: () => 'parent' },
      { id: 'detail', render: () => 'detail' },
    ];
    const result = stack(pages);
    result.container.props.onReady();
    stack(pages);
    expect(native.dispatch).toHaveBeenLastCalledWith({
      type: 'RESET',
      payload: {
        index: 1,
        routes: [
          { name: 'root', key: 'retained-root' },
          { name: 'detail', key: undefined },
        ],
      },
    });
    expect(
      elements(result.tree, (node) => node.type === 'stack')[0]!.props.screenOptions,
    ).toMatchObject({
      animation: 'default',
      fullScreenGestureEnabled: false,
      headerShown: false,
    });
  });
  it('commits only one accepted pop, never an unchanged/cancelled gesture, and ignores late owner events', () => {
    const back = vi.fn();
    const pages = [
      { id: 'root', render: () => null },
      { id: 'detail', render: () => null },
    ];
    const { container, screens, arrive } = stack(pages);
    const scene = screens[1]!.props.children({ navigation });
    scene.props.policies.set('detail', { onBack: back });
    container.props.onStateChange({ routes: [{ name: 'root' }, { name: 'detail' }] });
    expect(back).not.toHaveBeenCalled();
    container.props.onStateChange({ routes: [{ name: 'root' }] });
    expect(back).not.toHaveBeenCalled();
    arrive('root');
    container.props.onStateChange({ routes: [{ name: 'root' }] });
    expect(back).toHaveBeenCalledOnce();
    hooks.reset();
    container.props.onStateChange({ routes: [{ name: 'root' }] });
    expect(back).toHaveBeenCalledOnce();
  });
  it('does not commit removal beneath auth/inbox coverage', () => {
    const back = vi.fn();
    const { container, screens } = stack(
      [
        { id: 'root', render: () => null },
        { id: 'detail', render: () => null },
      ],
      false,
    );
    screens[1]!.props.children({ navigation }).props.policies.set('detail', { onBack: back });
    container.props.onStateChange({ routes: [{ name: 'root' }] });
    expect(back).not.toHaveBeenCalled();
  });
  it('blocks overlay/pending removal and delegates a guarded attempt to the feature before removal', () => {
    let port: PageNavigation | undefined;
    const back = vi.fn();
    const page = {
      id: 'detail',
      render: (value?: PageNavigation) => {
        port = value;
        return null;
      },
    };
    const props = {
      page,
      active: true,
      top: true,
      navigation: navigation as never,
      policies: new Map<string, PageBackPolicy>(),
    };
    render(() => NativeStackPage(props));
    port!.setPolicy({ onBack: back, disabled: true });
    render(() => NativeStackPage(props));
    port!.requestBack();
    native.prevent();
    expect(native.goBack).not.toHaveBeenCalled();
    expect(back).not.toHaveBeenCalled();
    expect(native.prevented).toBe(true);
    const confirm = vi.fn<NonNullable<PageBackPolicy['confirmBack']>>();
    port!.setPolicy({ onBack: back, guarded: true, confirmBack: confirm });
    render(() => NativeStackPage(props));
    port!.requestBack();
    port!.requestBack();
    expect(native.goBack).toHaveBeenCalledOnce();
    expect(back).not.toHaveBeenCalled();
    native.prevent();
    expect(confirm).toHaveBeenCalledOnce();
    expect(back).not.toHaveBeenCalled();
    confirm.mock.calls[0]![1]();
    // Declining confirmation leaves this instance ready for another attempt.
    port!.requestBack();
    expect(native.goBack).toHaveBeenCalledTimes(2);
    native.prevent();
    confirm.mock.calls[1]![0](back);
    expect(native.resume).toHaveBeenCalledWith({ type: 'GO_BACK' });
    expect(back).not.toHaveBeenCalled();
    hooks.reset();
    port!.requestBack();
    expect(native.goBack).toHaveBeenCalledTimes(2);
  });
});

it('retains a removed page disposal until its surviving parent appears, or releases it on owner teardown', () => {
  const dispose = vi.fn(),
    back = vi.fn();
  const pages = [
    { id: 'root', render: () => null },
    { id: 'detail', render: () => null },
  ];
  const { container, screens, arrive } = stack(pages);
  const scene = screens[1]!.props.children({ navigation });
  scene.props.policies.set('detail', { onBack: back });
  container.props.onStateChange({ routes: [{ name: 'root' }, { name: 'detail' }] });
  native.state = { routes: [{ name: 'root', key: 'retained-root' }] };
  scene.props.disposeAfterPop(dispose);
  container.props.onStateChange(native.state);
  expect(dispose).not.toHaveBeenCalled();
  expect(back).not.toHaveBeenCalled();
  arrive('root');
  expect(back).toHaveBeenCalledOnce();
  expect(dispose).toHaveBeenCalledOnce();
  arrive('root');
  expect(back).toHaveBeenCalledOnce();
  hooks.reset();
  const next = stack(pages);
  const nextScene = next.screens[1]!.props.children({ navigation });
  nextScene.props.disposeAfterPop(dispose);
  hooks.reset();
  expect(dispose).toHaveBeenCalledTimes(2);
  next.arrive('root');
  expect(back).toHaveBeenCalledOnce();
});

it('rejects a late confirmation while covered and permits a fresh header attempt after return', () => {
  let port!: PageNavigation;
  const confirm = vi.fn<NonNullable<PageBackPolicy['confirmBack']>>(),
    back = vi.fn();
  const props = {
    page: {
      id: 'editor',
      render: (value?: PageNavigation) => {
        port = value!;
        return null;
      },
    },
    active: true,
    top: true,
    navigation: navigation as never,
    policies: new Map<string, PageBackPolicy>(),
  };
  render(() => NativeStackPage(props));
  port.setPolicy({ onBack: back, guarded: true, confirmBack: confirm });
  render(() => NativeStackPage(props));
  port.requestBack();
  native.prevent();
  const late = confirm.mock.calls[0]![0];
  props.active = false;
  render(() => NativeStackPage(props));
  late(back);
  expect(native.resume).not.toHaveBeenCalled();
  expect(back).not.toHaveBeenCalled();
  props.active = true;
  render(() => NativeStackPage(props));
  port.requestBack();
  native.prevent();
  expect(native.goBack).toHaveBeenCalledTimes(2);
  late(back);
  expect(native.resume).not.toHaveBeenCalled();
  confirm.mock.calls[1]![0](back);
  expect(native.resume).toHaveBeenCalledOnce();
});

it('suspends OS Back on AppState background without resetting the retained native stack', () => {
  const back = vi.fn();
  const pages = [
    { id: 'root', render: () => null },
    { id: 'detail', render: () => null },
  ];
  let result = stack(pages);
  result.screens[1]!.props.children({ navigation }).props.policies.set('detail', { onBack: back });
  result.container.props.onStateChange({ routes: [{ name: 'root' }, { name: 'detail' }] });
  native.dispatch.mockClear();
  native.appStateListener!('background');
  result = stack(pages);
  expect(result.screens[1]!.props.children({ navigation }).props.active).toBe(false);
  result.container.props.onStateChange({ routes: [{ name: 'root' }] });
  result.arrive('root');
  expect(back).not.toHaveBeenCalled();
  expect(native.dispatch).not.toHaveBeenCalled();
  native.appStateListener!('active');
  result = stack(pages);
  expect(result.screens[1]!.props.children({ navigation }).props.active).toBe(true);
  expect(back).toHaveBeenCalledOnce();
  expect(native.dispatch).not.toHaveBeenCalled();
});

it('enables edge Back only on an active child, even if the primary root registers a back policy', () => {
  let port: PageNavigation | undefined;
  const props = {
    page: {
      id: 'root',
      render: (value?: PageNavigation) => {
        port = value;
        return null;
      },
    },
    active: true,
    top: false,
    navigation: navigation as never,
    policies: new Map<string, PageBackPolicy>(),
  };
  render(() => NativeStackPage(props));
  port!.setPolicy({ onBack: vi.fn() });
  render(() => NativeStackPage(props));
  expect(native.setOptions).toHaveBeenLastCalledWith({ gestureEnabled: false });
  port!.requestBack();
  expect(native.goBack).not.toHaveBeenCalled();
  render(() => NativeStackPage({ ...props, top: true }));
  expect(native.setOptions).toHaveBeenLastCalledWith({ gestureEnabled: true });
  port!.requestBack();
  expect(native.goBack).toHaveBeenCalledOnce();
});
