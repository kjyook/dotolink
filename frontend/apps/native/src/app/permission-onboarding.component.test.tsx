import { afterAll, afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { elements, renderedText } from '../features/map/native-sheet-test-support';
import { createElement } from 'react';
import { announcementTestRuntime as hooks } from '../features/announcements/announcement-test-runtime';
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
  useLayoutEffect: (effect: () => unknown, deps: unknown[]) => env.hooks.useEffect(effect, deps),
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
  Button: 'Button', SafeAreaView: 'SafeAreaView',
  StyleSheet: { create: (styles: unknown) => styles },
  useWindowDimensions: () => ({ height: 844, width: env.width, fontScale: env.fontScale }),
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
  AccessibilityInfo: { setAccessibilityFocus: env.focus, isReduceMotionEnabled: async () => true, addEventListener: () => ({ remove: vi.fn() }) },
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
  SafeAreaProvider: 'SafeAreaProvider',
}));
vi.mock('expo-image', () => ({ Image: 'Image' }));
vi.mock('../components/ui', () => ({ Surface: 'Surface', Text: 'Text', Button: 'Button' }));
vi.mock('../components/layout/feature-header', () => ({ FeatureHeader: 'Header' }));
vi.mock('../components/ui/dp-icon', () => ({ DpIcon: 'Icon' }));
vi.mock('./native-page-stack', () => ({ NativePageStack: 'PageStack' }));
vi.mock('../features/saved-place-card-detail/saved-place-card-detail-feature', () => ({ NativeSavedPlaceCardDetailSession: 'Detail' }));
vi.mock('../features/my-home', () => ({ NativeMyHomeFeature: 'Home' }));
vi.mock('../features/execution-queue/execution-queue-screen', () => ({ NativeCoursePages: 'Courses' }));
import * as settingsPresentation from '../features/app-settings/settings-screen';
import { NativePermissionOnboardingFixture } from './native-navigation.fixture';
import type { NativeAppSettingsScreenProps } from '../features/app-settings/settings-screen';
const requireAsset = require('node:module').createRequire(import.meta.url);
requireAsset.extensions['.svg'] = (module: { exports: unknown }, path: string) => {
  module.exports = path;
};
const flush = async () => {
  for (let i = 0; i < 15; i++) await Promise.resolve();
};

vi.mock('../features/notification-education/notification-education-sheet', () => ({ NotificationEducationSheet: 'EducationSheet' }));
import * as educationPresentation from '../features/notification-education/notification-education';
import type { NotificationEducationProps } from '../features/notification-education';
const previousTsx = requireAsset.extensions['.tsx'];
requireAsset.extensions['.tsx'] = () => { throw new Error('Unexpected uncached Native component'); };
const bridges = [
  ['../features/app-settings/settings-screen.tsx', settingsPresentation],
  ['../features/notification-education/notification-education.tsx', educationPresentation],
] as const;
const previous = bridges.map(([path, exports]) => {
  const id = requireAsset.resolve(path); const old = requireAsset.cache[id];
  requireAsset.cache[id] = { exports }; return { id, old };
});
afterAll(() => {
  previous.forEach(({ id, old }) => { if (old) requireAsset.cache[id] = old; else delete requireAsset.cache[id]; });
  if (previousTsx) requireAsset.extensions['.tsx'] = previousTsx; else delete requireAsset.extensions['.tsx'];
});
import { createNotificationEducationStore } from '../features/notification-education/education-store';
import { createNotificationEducationReplayStore } from '../features/notification-education/onboarding-replay';
import type { NotificationEducationSheetProps } from '../features/notification-education/notification-education-sheet';
beforeEach(() => { hooks.reset(); env.hooks = hooks; env.state = 'active'; });
afterEach(() => hooks.reset());

describe('production permission and installation education composition', () => {
  it.each(['granted', 'denied-settings-required'] as const)('takes the settings CTA through one native prompt and displays %s', async result => {
    let resolve!: () => void;
    let permission: 'requestable' | typeof result = 'requestable';
    const props: NativeAppSettingsScreenProps = {
      extraction: { status: 'enabled', enable: vi.fn(), disable: vi.fn() }, onClose: vi.fn(),
      permissions: {
        readPushPermission: async () => 'authorized', readLocationPermission: vi.fn(async () => permission),
        openSettings: vi.fn(async () => {}),
        requestLocationPermission: vi.fn(() => new Promise<void>(yes => { resolve = yes; })),
      },
    };
    const render = () => hooks.render(() => createElement(NativePermissionOnboardingFixture, { settings: props }));
    render(); await flush();
    const button = elements(render(), n => n.props.accessibilityLabel === '위치 권한 허용하기')[0]!;
    expect(props.permissions.requestLocationPermission).not.toHaveBeenCalled();
    button.props.onPress(); button.props.onPress(); await flush();
    env.foreground.forEach(fn => fn('inactive')); env.foreground.forEach(fn => fn('active'));
    button.props.onPress(); permission = result; resolve(); await flush();
    expect(renderedText(render())).toContain(result === 'granted' ? '허용됨' : '허용 안 됨');
    expect(props.permissions.requestLocationPermission).toHaveBeenCalledOnce();
    expect(props.permissions.openSettings).not.toHaveBeenCalled();
    expect(props.extraction.enable).not.toHaveBeenCalled();
    hooks.reset(); button.props.onPress(); await flush();
    expect(props.permissions.requestLocationPermission).toHaveBeenCalledOnce();
  });

  it.each([false, true])('claims the first automatic sheet, survives Later/relaunch and permits manual replay (Android=%s)', async android => {
    let persisted: string | null = null;
    const storage = { getItem: vi.fn(async () => persisted), setItem: vi.fn(async (_: string, value: string) => { persisted = value; }) };
    const store = createNotificationEducationStore(storage);
    await store.initialize();
    const props: NotificationEducationProps = {
      store, owner: 1, signedOut: false, authenticated: true, sessionReady: true, supported: true,
      mapAvailable: true, returnFocusRef: { current: null },
      registration: { status: 'not-determined', deviceRegistrationId: null, bindingReady: true, enable: vi.fn(), disable: vi.fn() },
      permissions: { readPushPermission: vi.fn(async () => 'not-determined' as const), openSettings: vi.fn(async () => {}) },
    };
    let current = { ...props, mapAvailable: false };
    const render = () => elements(hooks.render(() => createElement(NativePermissionOnboardingFixture, { education: current })), n => n.type === 'EducationSheet')[0]?.props as NotificationEducationSheetProps | undefined;
    expect(render()).toBeUndefined();
    // A restored session seeds pending after the map becomes available.
    current = props;
    render(); await flush();
    expect(render()!.snapshot).toMatchObject({ step: 'share', visible: true });
    expect(persisted).toBe('pending');
    expect(storage.setItem.mock.calls.map(call => call[1])).toEqual(['pending']);
    const id = render()!.snapshot.presentation;
    render()!.onDismiss(); await flush();
    expect(render()!.snapshot).toMatchObject({ step: 'notification', visible: true, presentation: id });
    expect(props.registration.enable).not.toHaveBeenCalled();
    render()!.onDismiss(); await flush();
    expect(persisted).toBe('consumed');
    expect(storage.setItem.mock.calls.map(call => call[1])).toEqual(['pending', 'consumed']);
    hooks.reset();
    const restarted = createNotificationEducationStore(storage); await restarted.initialize();
    current = { ...props, store: restarted, owner: 2 };
    restarted.acceptLogin();
    expect(render()).toBeUndefined();
    env.foreground.forEach(fn => fn('background')); env.foreground.forEach(fn => fn('active'));
    expect(render()).toBeUndefined();
    hooks.reset();
    const writes = storage.setItem.mock.calls.length;
    const replay = createNotificationEducationReplayStore(); await replay.initialize();
    current = { ...props, store: replay, owner: 2, shareOnly: true, androidShareGuide: android };
    expect(render()!.snapshot).toMatchObject({ step: 'share', visible: true });
    render()!.onDismiss(); expect(render()!.snapshot.presentation).toBeNull();
    expect(storage.setItem).toHaveBeenCalledTimes(writes);
    expect(persisted).toBe('consumed');
    expect(props.registration.enable).not.toHaveBeenCalled();
  });
});
