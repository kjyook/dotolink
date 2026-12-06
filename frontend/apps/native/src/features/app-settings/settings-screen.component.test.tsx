import { beforeEach, describe, expect, it, vi } from 'vitest';
import { hooks, elements, renderedText } from '../map/native-sheet-test-support';
const env = vi.hoisted(() => ({
  hooks: null as any,
  width: 390,
  fontScale: 1,
  state: 'active',
  foreground: new Set<(state: string) => void>(),
  back: new Set<() => boolean>(),
  focus: vi.fn(),
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: (value: unknown) => env.hooks.useState(value),
  useRef: (value: unknown) => env.hooks.useRef(value),
  useEffect: (effect: () => unknown, deps: unknown[]) => env.hooks.useEffect(effect, deps),
  useSyncExternalStore: (
    subscribe: (listener: () => void) => () => void,
    snapshot: () => unknown,
  ) => {
    env.hooks.useEffect(
      () =>
        subscribe(() => {
          env.hooks.dirty = true;
        }),
      [subscribe],
    );
    return snapshot();
  },
}));
vi.mock('react-native', () => ({
  View: 'View',
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  Switch: 'Switch',
  StyleSheet: { create: (styles: unknown) => styles },
  useWindowDimensions: () => ({ width: env.width, fontScale: env.fontScale }),
  AppState: {
    get currentState() {
      return env.state;
    },
    addEventListener: (_: unknown, listener: (state: string) => void) => {
      env.foreground.add(listener);
      return { remove: () => env.foreground.delete(listener) };
    },
  },
  BackHandler: {
    addEventListener: (_: unknown, listener: () => boolean) => {
      env.back.add(listener);
      return { remove: () => env.back.delete(listener) };
    },
  },
  AccessibilityInfo: { setAccessibilityFocus: env.focus },
  findNodeHandle: () => 42,
  InteractionManager: {
    runAfterInteractions: (callback: () => void) => {
      callback();
      return { cancel: vi.fn() };
    },
  },
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34 }),
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../../components/ui', () => ({ Surface: 'Surface', Text: 'Text', Button: 'Button' }));
vi.mock('../../components/layout/feature-header', () => ({ FeatureHeader: 'Header' }));
import { NativeAppSettingsScreen } from './settings-screen';
import type { NativeAppSettingsScreenProps } from './settings-screen';
const requireAsset = require('node:module').createRequire(import.meta.url);
requireAsset.extensions['.svg'] = (module: { exports: unknown }, path: string) => {
  module.exports = path;
};
const flush = async () => {
  for (let i = 0; i < 15; i++) await Promise.resolve();
};
async function setup(status: NativeAppSettingsScreenProps['extraction']['status'] = 'enabled') {
  const props: NativeAppSettingsScreenProps = {
    extraction: { status, enable: vi.fn(), disable: vi.fn() },
    permissions: {
      readPushPermission: vi.fn(async () => 'authorized' as const),
      readLocationPermission: vi.fn(async () => 'indeterminate' as const),
      openSettings: vi.fn(async () => undefined),
      tryOpenPushSettings: vi.fn(async () => true),
    },
    onClose: vi.fn(),
  };
  const render = () => hooks.render(() => NativeAppSettingsScreen(props));
  const tree = render();
  await flush();
  return { props, render, tree };
}
beforeEach(() => {
  hooks.reset();
  env.hooks = hooks;
  env.width = 390;
  env.fontScale = 1;
  env.state = 'active';
  env.focus.mockClear();
});
describe('production Native settings UI and public ports', () => {
  it.each([
    [320, 1],
    [390, 1],
    [320, 1.6],
    [390, 1.6],
  ])(
    'keeps %sdp at scale %s accessible, scrollable and inside the safe area',
    async (width, scale) => {
      env.width = width;
      env.fontScale = scale;
      const s = await setup();
      const tree = s.render();
      const switches = elements(tree, (n) => n.props.accessibilityRole === 'switch');
      expect(switches).toHaveLength(0);
      expect(
        elements(tree, (n) => n.props.testID === 'settings-os-push-state')[0]!.props.children,
      ).toBe('허용됨');
      const scroll = elements(tree, (n) => n.type === 'ScrollView')[0]!;
      expect(scroll.props.contentContainerStyle).toContainEqual({ paddingBottom: 54 });
      const rows = elements(
        tree,
        (n) => Array.isArray(n.props.style) && n.props.style[0]?.flexDirection === 'row',
      );
      expect(rows.every((n) => Boolean(n.props.style[1]) === scale > 1.3)).toBe(true);
      expect(renderedText(tree)).toContain('기기');
      expect(renderedText(tree)).not.toContain('위치 권한 · 허용됨');
      expect(elements(tree, (n) => n.type === 'Header')[0]!.props.title).toBe('알림 및 권한 설정');
      expect(env.focus).toHaveBeenCalledWith(42);
    },
  );
  it.each([
    'unavailable',
    'signed-out',
    'registering',
    'denied',
    'error',
    'not-determined',
  ] as const)(
    'offers explicit connection recovery for %s without an ON/OFF switch',
    async (status) => {
      const s = await setup(status);
      const tree = s.render();
      expect(elements(tree, (n) => n.props.accessibilityRole === 'switch')).toHaveLength(0);
      expect(s.props.extraction.enable).not.toHaveBeenCalled();
      const controls = elements(
        tree,
        (n) => n.type === 'Button' && n.props.label.startsWith('알림 연결'),
      );
      if (['unavailable', 'signed-out'].includes(status)) {
        expect(controls).toHaveLength(0);
      } else {
        const control = controls[0]!;
        expect(control.props.disabled).toBe(status === 'registering');
        if (!control.props.disabled) {
          control.props.onPress();
          expect(s.props.extraction.enable).toHaveBeenCalledOnce();
        }
      }
      expect(s.props.extraction.disable).not.toHaveBeenCalled();
    },
  );
  it('shows OS permission states and Settings CTAs without changing app preferences', async () => {
    const s = await setup();
    const tree = s.render();
    expect(elements(tree, (n) => n.props.testID === 'settings-extraction-switch')).toHaveLength(0);
    expect(s.props.extraction.enable).not.toHaveBeenCalled();
    expect(s.props.extraction.disable).not.toHaveBeenCalled();
    expect(elements(tree, (n) => n.props.testID === 'settings-location-switch')).toHaveLength(0);
    expect(renderedText(tree)).not.toContain('앱에서 위치 사용');
    expect(renderedText(tree).replaceAll('|', '')).toContain('기기 위치 권한확인할 수 없음');
    elements(tree, (n) => n.props.label === '기기 설정에서 변경')[0]!.props.onPress();
    await flush();
    expect(s.props.permissions.tryOpenPushSettings).toHaveBeenCalledOnce();
    expect(s.props.permissions.openSettings).not.toHaveBeenCalled();

    elements(tree, (n) => n.props.label === '위치 권한 · 기기 설정에서 확인')[0]!.props.onPress();
    await flush();
    expect(s.props.permissions.openSettings).toHaveBeenCalledOnce();
    expect(s.props.permissions.tryOpenPushSettings).toHaveBeenCalledOnce();
  });
  it('distinguishes allowed OS permission from a failed server connection', async () => {
    const s = await setup('error');
    const tree = s.render();
    expect(renderedText(tree)).toContain(
      '기기 알림 권한은 허용됐어요. 알림 연결을 완료하지 못했어요.',
    );
    expect(
      elements(tree, (n) => n.props.testID === 'settings-os-push-state')[0]!.props.children,
    ).toBe('허용됨');
    expect(elements(tree, (n) => n.props.label === '알림 연결 다시 시도')).toHaveLength(1);
    expect(s.props.extraction.enable).not.toHaveBeenCalled();
  });
  it('uses the current OS denial even when an old device registration remains enabled', async () => {
    const s = await setup('enabled');
    env.foreground.forEach((listener) => listener('background'));
    vi.mocked(s.props.permissions.readPushPermission).mockResolvedValue('denied');
    env.foreground.forEach((listener) => listener('active'));
    await flush();
    const tree = s.render();
    expect(renderedText(tree)).toContain('기기 설정에서 알림을 허용해 주세요.');
    expect(renderedText(tree)).not.toContain('앱을 닫아도 진행과 완료 소식을 받아요.');
    expect(
      elements(tree, (n) => n.type === 'Button' && n.props.label.startsWith('알림 연결')),
    ).toHaveLength(0);
    expect(s.props.extraction.enable).not.toHaveBeenCalled();
    expect(s.props.extraction.disable).not.toHaveBeenCalled();
  });
  it('uses Android Back and refreshes actual OS state after foreground return without requesting position', async () => {
    const s = await setup();
    expect([...env.back][0]!()).toBe(true);
    expect(s.props.onClose).toHaveBeenCalledOnce();
    env.foreground.forEach((listener) => listener('background'));
    env.foreground.forEach((listener) => listener('active'));
    await flush();
    s.render();
    expect(s.props.permissions.readPushPermission).toHaveBeenCalledTimes(2);
    expect(s.props.permissions.openSettings).not.toHaveBeenCalled();
  });
  it.each([
    ['none', 'header'],
    ['location', 'header'],
    ['notification', 'header'],
    ['none', 'android'],
    ['location', 'android'],
    ['notification', 'android'],
  ] as const)(
    'returns through %s Settings changes and %s Back exactly once',
    async (change, back) => {
      const s = await setup();
      const button = elements(
        s.render(),
        (node) => node.props.label === '위치 권한 · 기기 설정에서 확인',
      )[0]!;
      button.props.onPress();
      button.props.onPress();
      await flush();
      expect(s.props.permissions.openSettings).toHaveBeenCalledOnce();
      env.state = 'background';
      env.foreground.forEach((listener) => listener('background'));
      s.render();
      if (change === 'location')
        vi.mocked(s.props.permissions.readLocationPermission).mockResolvedValue('granted');
      if (change === 'notification')
        vi.mocked(s.props.permissions.readPushPermission).mockResolvedValue('denied');
      env.state = 'active';
      env.foreground.forEach((listener) => listener('active'));
      await flush();
      const tree = s.render();
      expect(s.props.permissions.readPushPermission).toHaveBeenCalledTimes(2);
      expect(s.props.permissions.readLocationPermission).toHaveBeenCalledTimes(2);
      expect(renderedText(tree).replaceAll('|', '')).toContain(
        change === 'location' ? '기기 위치 권한허용됨' : '기기 위치 권한확인할 수 없음',
      );
      expect(elements(tree, (n) => n.props.testID === 'settings-location-switch')).toHaveLength(0);
      if (back === 'android') expect([...env.back][0]!()).toBe(true);
      else elements(tree, (node) => node.type === 'Header')[0]!.props.leading.props.onPress();
      expect(s.props.onClose).toHaveBeenCalledOnce();
      expect(s.props.permissions.openSettings).toHaveBeenCalledOnce();
    },
  );
});
