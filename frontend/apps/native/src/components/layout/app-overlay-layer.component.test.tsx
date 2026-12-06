vi.mock('../ui/feedback-motion', () => ({ useFeedbackPresence: (visible: boolean) => ({ present: visible, progress: { interpolate: () => 0 } }) }));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ top: 59, bottom: 34, left: 0, right: 0 }) }));
vi.mock('../ui/toast-icon', () => ({ ToastIcon: 'toast-icon' }));
vi.mock('../ui/text', () => ({ Text: 'text' }));
import { View } from 'react-native';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { hooks, elements } from '../../features/map/native-sheet-test-support';
const environment = vi.hoisted(() => ({ port: null as any }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: hooks.useState.bind(hooks),
  useMemo: hooks.useMemo.bind(hooks),
  useCallback: (fn: unknown, deps: unknown[]) => hooks.useMemo(() => fn, deps),
  useContext: () => environment.port,
  useId: () => 'map-owner',
  useLayoutEffect: hooks.useEffect.bind(hooks),
}));
vi.mock('react-native', () => ({
  View: 'view',
  Animated: { View: 'view' },
  StyleSheet: { create: (value: unknown) => value },
}));
import { AppOverlayLayerProvider, AppOverlayPortal } from './app-overlay-layer';
import { Toast } from '../ui/toast';
beforeEach(() => {
  hooks.reset();
  environment.port = null;
});
afterEach(() => hooks.reset());
it('keeps normal app overlays above page content with a full-screen host and stable registration port', () => {
  const page = <View testID="map-page" />;
  const render = () => hooks.render(() => AppOverlayLayerProvider({ children: page })) as any;
  const initial = render();
  const port = initial.props.value;
  const content = <View testID="retained-map-sheet" />;
  port.put('map', content);
  const mounted = render();
  expect(mounted.props.value).toBe(port);
  const host = elements(mounted, (node) => node.props.testID === 'app-overlay-layer')[0]!;
  expect(host.props.style).toMatchObject({
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    right: 0,
  });
  expect(mounted.props.children.props.children[0]).toBe(page);
  expect(host.props.children[0].props.children).toBe(content);
  port.remove('old-owner');
  expect(
    elements(render(), (node) => node.props.testID === 'app-overlay-layer')[0]!.props.children[0]
      .props.children,
  ).toBe(content);
  port.remove('map');
  expect(
    elements(render(), (node) => node.props.testID === 'app-overlay-layer')[0]!.props.children,
  ).toEqual([]);
});
it('updates one owner in place and removes its retained content when the map unmounts', () => {
  const put = vi.fn();
  const remove = vi.fn();
  environment.port = { put, remove };
  const first = <View testID="list" />;
  expect(hooks.render(() => AppOverlayPortal({ children: first }))).toBe(null);
  const next = <View testID="summary" />;
  hooks.render(() => AppOverlayPortal({ children: next }));
  expect(put.mock.calls).toEqual([
    ['map-owner', first],
    ['map-owner', next],
  ]);
  expect(remove).not.toHaveBeenCalled();
  hooks.reset();
  expect(remove).toHaveBeenCalledExactlyOnceWith('map-owner');
});

it('hosts notices at the safe-area header independently of their sheet content and cleans up on exit', () => {
  const put = vi.fn();
  const remove = vi.fn();
  environment.port = { put, remove };
  const toast = Toast({ message: '장소에서 200m 이내에서 방문 도장을 찍을 수 있어요.', tone: 'error' });
  expect(toast!.type).toBe(AppOverlayPortal);
  expect(hooks.render(() => AppOverlayPortal(toast!.props))).toBe(null);
  const content = put.mock.calls[0]![1];
  expect(content.props.pointerEvents).toBe('none');
  expect(Object.assign({}, ...content.props.style)).toMatchObject({ position: 'absolute', top: 123 });
  expect(Object.assign({}, ...content.props.style).bottom).toBeUndefined();
  expect(content.props.children.props.accessibilityRole).toBe('alert');
  expect(content.props.children.props.accessibilityLabel).not.toMatch(/[.]$/);
  hooks.reset();
  expect(remove).toHaveBeenCalledExactlyOnceWith('map-owner');
});
