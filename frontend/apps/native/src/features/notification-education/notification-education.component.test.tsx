import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { NotificationEducationSheetProps } from './notification-education-sheet';

const runtime = vi.hoisted(() => {
  const r = {
    index: 0,
    slots: [] as any[],
    effects: [] as (() => void)[],
    state: 'active',
    stateListeners: new Set<(value: string) => void>(),
    motionListeners: new Set<(value: boolean) => void>(),
    focus: vi.fn(),
    interactions: [] as (() => void)[],
    useState(initial: any) {
      const i = r.index++;
      if (!(i in r.slots)) r.slots[i] = typeof initial === 'function' ? initial() : initial;
      return [
        r.slots[i],
        (value: any) => {
          r.slots[i] = value;
        },
      ];
    },
    useRef(value: any) {
      return r.useState(() => ({ current: value }))[0];
    },
    useEffect(effect: () => void | (() => void), deps: unknown[]) {
      const i = r.index++;
      const old = r.slots[i];
      if (old && deps.every((value, k) => value === old.deps[k])) return;
      r.effects.push(() => {
        old?.cleanup?.();
        r.slots[i] = { deps, cleanup: effect() };
      });
    },
    cleanup() {
      r.slots.forEach((slot) => slot?.cleanup?.());
      r.slots = [];
      r.index = 0;
      r.effects = [];
    },
    foreground(value: string) {
      r.state = value;
      r.stateListeners.forEach((listener) => listener(value));
    },
  };
  return r;
});
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useState: runtime.useState,
  useRef: runtime.useRef,
  useEffect: runtime.useEffect,
  useLayoutEffect: runtime.useEffect,
  useSyncExternalStore: (_: unknown, get: () => unknown) => get(),
}));
vi.mock('react-native', () => ({
  useWindowDimensions: () => ({ width: 402, height: 874 }),
  AppState: {
    get currentState() {
      return runtime.state;
    },
    addEventListener: (_: string, listener: (value: string) => void) => {
      runtime.stateListeners.add(listener);
      return { remove: () => runtime.stateListeners.delete(listener) };
    },
  },
  AccessibilityInfo: {
    setAccessibilityFocus: runtime.focus,
    isReduceMotionEnabled: async () => false,
    addEventListener: (_: string, listener: (value: boolean) => void) => {
      runtime.motionListeners.add(listener);
      return { remove: () => runtime.motionListeners.delete(listener) };
    },
  },
  findNodeHandle: () => 72,
  InteractionManager: {
    runAfterInteractions: (task: () => void) => runtime.interactions.push(task),
  },
}));
const androidChooser = vi.hoisted(() => vi.fn<() => Promise<void>>());
vi.mock('../../../modules/pinpop-android-share-setup', () => ({
  presentAndroidShareSetup: androidChooser,
}));
vi.mock('./notification-education-sheet', () => ({ NotificationEducationSheet: 'sheet' }));
import {
  NotificationEducationPresentation,
  type NotificationEducationProps,
} from './notification-education';
import { createNotificationEducationStore } from './education-store';
const flush = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
};
async function fixture(skipShare = true, initial: Partial<NotificationEducationProps> = {}) {
  const store = createNotificationEducationStore({
    getItem: async () => 'pending',
    setItem: vi.fn(async () => {}),
  });
  await store.initialize();
  let props: NotificationEducationProps = {
    store,
    owner: 1,
    signedOut: false,
    authenticated: true,
    sessionReady: true,
    supported: true,
    mapAvailable: true,
    returnFocusRef: { current: null },
    registration: {
      status: 'not-determined',
      deviceRegistrationId: null,
      bindingReady: true,
      enable: vi.fn(),
      disable: vi.fn(),
    },
    permissions: {
      readPushPermission: vi.fn(async () => 'not-determined' as const),
      openSettings: vi.fn(async () => {}),
    },
    ...initial,
  };
  const render = (patch: Partial<NotificationEducationProps> = {}) => {
    props = { ...props, ...patch };
    // Flush layout/effects, then read the published external-store snapshot.
    for (let i = 0; i < 2; i++) {
      runtime.index = 0;
      NotificationEducationPresentation(props);
      runtime.effects.splice(0).forEach((effect) => effect());
    }
    runtime.index = 0;
    return NotificationEducationPresentation(props).props as NotificationEducationSheetProps;
  };
  render();
  await flush();
  if (skipShare) render().onDismiss();
  await flush();
  return { render, props, store };
}
describe('production notification education host', () => {
  it('fences a captured CTA immediately when native AppState changes, before rendering', async () => {
    const f = await fixture();
    const sheet = f.render();
    runtime.foreground('background');
    sheet.onEnable();
    expect(f.props.registration.enable).not.toHaveBeenCalled();
    expect(f.store.getSnapshot().marker).toBe('pending');
  });
  beforeEach(() => {
    runtime.state = 'active';
    runtime.focus.mockClear();
    runtime.interactions = [];
    vi.useFakeTimers();
  });
  afterEach(() => {
    runtime.cleanup();
    vi.useRealTimers();
  });
  it('defers the Android share-only guide while the caller reports sharing unavailable', async () => {
    const f = await fixture(false, {
      shareOnly: true,
      androidShareGuide: true,
      supported: false,
    });
    expect(f.render().snapshot.presentation).toBeNull();
    expect(f.store.getSnapshot().marker).toBe('pending');
    expect(f.render({ supported: true }).snapshot.step).toBe('share');
    expect(f.props.permissions.readPushPermission).not.toHaveBeenCalled();
  });
  it('completes an Android share-only replay once without a native dismiss event', async () => {
    const onComplete = vi.fn();
    const f = await fixture(false, { shareOnly: true, androidShareGuide: true, onComplete });
    const sheet = f.render();
    expect(sheet.androidShareGuide).toBe(true);
    expect(sheet.snapshot.step).toBe('share');
    sheet.onDismiss();
    sheet.onDismiss();
    sheet.onModalDismissed();
    expect(onComplete).toHaveBeenCalledOnce();
    expect(f.props.permissions.readPushPermission).not.toHaveBeenCalled();
    expect(f.props.registration.enable).not.toHaveBeenCalled();
  });
  it('retries a failed Android chooser and completes once on return', async () => {
    androidChooser.mockReset();
    androidChooser.mockRejectedValueOnce(new Error('unavailable'));
    let closeChooser!: () => void;
    androidChooser.mockImplementationOnce(() => new Promise((resolve) => { closeChooser = resolve; }));
    const onComplete = vi.fn();
    const f = await fixture(false, { shareOnly: true, androidShareGuide: true, onComplete });
    f.render().onShare();
    await vi.dynamicImportSettled();
    await flush();
    expect(f.render().snapshot.shareError).toBe(true);
    const retry = f.render();
    retry.onShare();
    retry.onShare();
    await vi.dynamicImportSettled();
    await flush();
    expect(androidChooser).toHaveBeenCalledTimes(2);
    expect(onComplete).not.toHaveBeenCalled();
    runtime.foreground('background');
    closeChooser();
    await flush();
    expect(onComplete).not.toHaveBeenCalled();
    runtime.foreground('active');
    expect(onComplete).toHaveBeenCalledOnce();
  });

  it('discards Android guide completion after a principal change', async () => {
    const onComplete = vi.fn();
    const f = await fixture(false, { shareOnly: true, androidShareGuide: true, onComplete });
    const stale = f.render();
    f.render({ owner: 2, mapAvailable: false });
    stale.onDismiss();
    expect(onComplete).not.toHaveBeenCalled();
  });

  it('keeps the pending presentation across foreground permission completion and unlocks explicit retry', async () => {
    const f = await fixture();
    let sheet = f.render();
    expect(sheet.snapshot.visible).toBe(true);
    sheet.onEnable();
    sheet.onEnable();
    expect(f.props.registration.enable).toHaveBeenCalledTimes(1);
    expect(f.store.getSnapshot().marker).toBe('pending');
    runtime.foreground('background');
    sheet = f.render({
      registration: { ...f.props.registration, status: 'registering' },
      sessionReady: false,
    });
    expect(sheet.snapshot.visible).toBe(false);
    runtime.foreground('active');
    sheet = f.render({
      registration: { ...f.props.registration, status: 'error' },
      sessionReady: true,
    });
    await flush();
    sheet = f.render();
    expect(sheet.snapshot.visible).toBe(true);
    sheet.onEnable();
    expect(f.props.registration.enable).toHaveBeenCalledTimes(2);
  });
  it('returns focus only after explicit dismiss for the same still-active owner', async () => {
    const f = await fixture();
    let sheet = f.render();
    sheet.onDismiss();
    sheet = f.render();
    expect(sheet.snapshot.visible).toBe(false);
    sheet.onModalDismissed();
    expect(runtime.focus).not.toHaveBeenCalled();
    runtime.interactions.splice(0).forEach((task) => task());
    expect(runtime.focus).toHaveBeenCalledWith(72);
  });
  it('retains the replay until the native close animation finishes', async () => {
    const f = await fixture();
    const onComplete = vi.fn();
    f.render({ onComplete }).onDismiss();
    expect(f.render().snapshot.visible).toBe(false);
    expect(onComplete).not.toHaveBeenCalled();
    f.render().onModalDismissed();
    expect(onComplete).toHaveBeenCalledOnce();
    f.render().onModalDismissed();
    expect(onComplete).toHaveBeenCalledOnce();
  });
  it('opens the notification-specific settings page only for an OS-denied permission', async () => {
    const f = await fixture();
    const openNotificationSettings = vi.fn(async () => {});
    f.render({ permissions: {
      ...f.props.permissions,
      readPushPermission: async () => 'denied',
      openNotificationSettings,
    } });
    runtime.foreground('background');
    f.render();
    runtime.foreground('active');
    f.render();
    await flush();
    const sheet = f.render();
    expect(sheet.snapshot.permission).toBe('denied');
    sheet.onOpenSettings();
    await flush();
    expect(openNotificationSettings).toHaveBeenCalledOnce();
    expect(f.props.permissions.openSettings).not.toHaveBeenCalled();
    expect(f.props.registration.enable).not.toHaveBeenCalled();
  });
  it('drops old callbacks, queued focus and subscriptions on owner change or unmount', async () => {
    const f = await fixture();
    const old = f.render();
    let current = f.render({ owner: 2 });
    await flush();
    current = f.render();
    old.onEnable();
    old.onDismiss();
    expect(f.props.registration.enable).not.toHaveBeenCalled();
    expect(f.store.getSnapshot().marker).toBe('pending');
    current.onDismiss();
    f.render().onModalDismissed();
    f.render({ owner: 3 });
    runtime.interactions.splice(0).forEach((task) => task());
    expect(runtime.focus).not.toHaveBeenCalled();
    runtime.cleanup();
    current.onEnable();
    current.onModalDismissed();
    expect(runtime.stateListeners.size).toBe(0);
    expect(runtime.motionListeners.size).toBe(0);
    expect(vi.getTimerCount()).toBe(0);
    expect(f.props.registration.enable).not.toHaveBeenCalled();
  });
  it('reacts to reduced motion without invoking registration and resumes after higher priority UI', async () => {
    const f = await fixture();
    runtime.motionListeners.forEach((listener) => listener(true));
    expect(f.render().snapshot.example).toBe('completed');
    expect(f.props.registration.enable).not.toHaveBeenCalled();
    expect(f.render({ mapAvailable: false }).snapshot.visible).toBe(false);
    expect(f.store.getSnapshot().marker).toBe('pending');
    expect(f.render({ mapAvailable: true }).snapshot.visible).toBe(true);
  });
});
