import { beforeEach, describe, expect, it, vi } from 'vitest';
import { hooks, elements, renderedText } from './native-sheet-test-support';
const env = vi.hoisted(() => ({
  hooks: null as any,
  fontScale: 1,
  state: 'active',
  back: new Set<() => boolean>(),
  focus: [] as { target: () => unknown; cancelled: boolean }[],
}));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useRef: (value: unknown) => env.hooks.useRef(value),
  useEffect: (effect: () => unknown, deps: unknown[]) => env.hooks.useEffect(effect, deps),
}));
vi.mock('react-native', () => ({
  View: 'View',
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  Modal: 'Modal',
  StyleSheet: { create: (styles: unknown) => styles },
  useWindowDimensions: () => ({ width: 320, height: 640, fontScale: env.fontScale }),
  AppState: {
    get currentState() {
      return env.state;
    },
  },
  BackHandler: {
    addEventListener: (_: unknown, listener: () => boolean) => {
      env.back.add(listener);
      return { remove: () => env.back.delete(listener) };
    },
  },
}));
vi.mock('react-native-safe-area-context', () => ({ useSafeAreaInsets: () => ({ bottom: 34 }) }));
vi.mock('../../components/ui', () => ({ Text: 'Text' }));
vi.mock('./defer-sheet-focus', () => ({
  deferSheetFocus: (target: () => unknown) => {
    const item = { target, cancelled: false };
    env.focus.push(item);
    return () => {
      item.cancelled = true;
    };
  },
}));
import {
  NativeLocationEntryNoticeView,
  nativeLocationEntryNoticeCopy,
} from './native-location-entry-notice-view';
import {
  createNativeLocationEntryNotice,
  createNativeLocationNoticeBudget,
  type NativeLocationEntryNoticeSnapshot,
} from './native-location-entry-notice';
const snapshot = (
  kind: NativeLocationEntryNoticeSnapshot['kind'],
): NativeLocationEntryNoticeSnapshot => ({
  kind,
  permission: 'denied-settings-required',
  observed: true,
  settingsBusy: false,
  settingsError: false,
});
function setup(kind: NativeLocationEntryNoticeSnapshot['kind']) {
  const props = {
    snapshot: snapshot(kind),
    active: true,
    onDismiss: vi.fn(),
    onPrimaryAction: vi.fn(),
    onManualSettings: vi.fn(),
    onReadRetry: vi.fn(),
    returnFocusRef: { current: {} as any },
  };
  return { props, render: () => hooks.render(() => NativeLocationEntryNoticeView(props)) };
}
beforeEach(() => {
  hooks.reset();
  env.hooks = hooks;
  env.state = 'active';
  env.fontScale = 1;
  env.focus = [];
  env.back.clear();
});
describe('production location guidance UI', () => {
  it.each(['app-off', 'denied', 'restricted', 'services-disabled'] as const)(
    'renders honest %s guidance and distinct Settings CTA on a 320dp large-font sheet',
    (kind) => {
      env.fontScale = 1.6;
      const s = setup(kind);
      const tree = s.render();
      const scroll = elements(tree, (n) => n.type === 'ScrollView')[0]!;
      expect(scroll.props.style).toContainEqual({ maxHeight: 576 });
      expect(scroll.props.contentContainerStyle).toContainEqual({ paddingBottom: 58 });
      const buttons = elements(tree, (n) => n.props.accessibilityRole === 'button');
      expect(buttons).toHaveLength(2);
      expect(buttons.every((n) => n.props.style.minHeight >= 44)).toBe(true);
      buttons[0]!.props.onPress();
      expect(s.props.onPrimaryAction).toHaveBeenCalledOnce();
      buttons[1]!.props.onPress();
      expect(s.props.onDismiss).toHaveBeenCalledOnce();
      if (kind === 'app-off') expect(renderedText(tree)).toContain('기기의 위치 사용도');
      if (kind === 'services-disabled')
        expect(renderedText(tree)).toContain('앱 설정만으로는 켤 수 없어요');
      if (kind === 'restricted') expect(renderedText(tree)).toContain('스크린 타임');
      expect([...env.back][0]!()).toBe(true);
    },
  );
  it('offers retry/manual Settings for unknown without an OFF modal', () => {
    const s = setup(null);
    s.props.snapshot = { ...snapshot(null), permission: 'indeterminate' };
    const tree = s.render();
    expect(elements(tree, (n) => n.type === 'Modal')[0]!.props.visible).toBe(false);
    const buttons = elements(tree, (n) => n.props.accessibilityRole === 'button');
    buttons[0]!.props.onPress();
    buttons[1]!.props.onPress();
    expect(s.props.onManualSettings).toHaveBeenCalledOnce();
    expect(s.props.onReadRetry).toHaveBeenCalledOnce();
    expect(renderedText(tree)).not.toContain('꺼져 있어요');
    expect(nativeLocationEntryNoticeCopy(s.props.snapshot)).toBeNull();
  });
  it('supports backdrop/Back and restores focus only while the map remains visible and foreground', () => {
    const s = setup('denied');
    const tree = s.render();
    elements(tree, (n) => n.props.testID === 'map-location-notice-backdrop')[0]!.props.onPress();
    expect(s.props.onDismiss).toHaveBeenCalledOnce();
    elements(tree, (n) => n.type === 'Modal')[0]!.props.onShow();
    s.props.snapshot = snapshot(null);
    s.render();
    const restore = env.focus.at(-1)!;
    expect(restore.target()).toBe(s.props.returnFocusRef.current);
    env.state = 'background';
    expect(restore.target()).toBeNull();
    s.props.active = false;
    const hidden = s.render();
    expect(restore.cancelled).toBe(true);
    elements(hidden, (n) => n.type === 'Modal')[0]!.props.onShow();
    expect(env.focus.at(-1)).toBe(restore);
  });
});

it('does not present a lookup failure when an explicit action supersedes a pending read', () => {
  const notice = createNativeLocationEntryNotice(
    {
      readPermission: () => new Promise(() => undefined),
      openAppSettings: () => undefined,
      openDeviceSettings: async () => undefined,
    },
    createNativeLocationNoticeBudget(),
  );
  notice.setContext({ entryEpoch: 1, active: true, foreground: true, covered: false, usage: 'on' });
  notice.supersedePendingRead();
  const s = setup(null);
  s.props.snapshot = notice.getSnapshot();
  const tree = s.render();
  notice.dispose();
  expect(s.props.snapshot.observed).toBe(false);
  expect(renderedText(tree)).not.toContain('위치 권한 상태를 확인하지 못했어요.');
});
