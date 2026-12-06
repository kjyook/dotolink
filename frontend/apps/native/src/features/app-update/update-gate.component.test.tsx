import React, { useEffect, useState } from 'react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { mountReact } from '../app-launch/react-mount.test-support';
import { parseClientReleasePolicy, IOS_APP_STORE_URL } from '@pinpop/shared';
import { UpdatePolicyController } from './policy-controller';
const native = vi.hoisted(() => ({
  listeners: [] as ((value: string) => void)[],
  open: vi.fn(async () => {}),
  focus: vi.fn(),
  restore: vi.fn(),
  blur: vi.fn(),
  keyboard: vi.fn(),
  hasInput: true,
}));
vi.mock('react-native', () => ({
  View: 'View',
  Text: 'Text',
  Pressable: 'Pressable',
  ScrollView: 'ScrollView',
  ActivityIndicator: 'Spinner',
  Modal: ({ visible, children, ...props }: any) =>
    visible ? React.createElement('Modal', props, children) : null,
  StyleSheet: { create: (v: unknown) => v },
  AccessibilityInfo: { setAccessibilityFocus: native.focus },
  findNodeHandle: () => 1,
  TextInput: {
    State: {
      currentlyFocusedInput: () =>
        native.hasInput ? { focus: native.restore, blur: native.blur } : null,
    },
  },
  Keyboard: { dismiss: native.keyboard },
  Linking: { openURL: native.open },
  BackHandler: { addEventListener: () => ({ remove() {} }) },
  AppState: {
    currentState: 'active',
    addEventListener: (_: string, fn: (value: string) => void) => {
      native.listeners.push(fn);
      return {
        remove() {
          native.listeners = native.listeners.filter((v) => v !== fn);
        },
      };
    },
  },
}));
vi.mock('./window-overlay', () => ({
  PolicyWindowOverlay: ({ children }: any) =>
    React.createElement(
      'WindowOverlay',
      { unstable_accessibilityContainerViewIsModal: true },
      children,
    ),
}));
vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ top: 20, bottom: 20 }),
}));
import { AppUpdateGate } from './update-gate';
const policy = (enabled = true, revision = 1, minimum = '1.0.5') =>
  parseClientReleasePolicy({
    schemaVersion: 1,
    platform: 'IOS',
    enabled,
    revision,
    minimumSupportedVersion: minimum,
    recommendedVersion: '1.0.5',
    storeUrl: IOS_APP_STORE_URL,
  })!;
let host: ReturnType<typeof mountReact>, controller: UpdatePolicyController;
let request: ReturnType<typeof vi.fn<(signal: AbortSignal) => Promise<ReturnType<typeof policy>>>>,
  mounts = 0;
native.hasInput = true;
native.focus.mockClear();
function Product() {
  const [draft, setDraft] = useState('draft');
  useEffect(() => {
    mounts++;
  }, []);
  return React.createElement(
    'Product',
    { draft, onEdit: setDraft },
    React.createElement('ExistingUIKitModal', { visible: true }, 'retained draft'),
  );
}
const settle = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
  host.flush();
  render();
};
beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(100_000);
  mounts = 0;
  native.hasInput = true;
  native.focus.mockClear();
  native.open.mockReset();
  native.open.mockResolvedValue(undefined);
  native.listeners = [];
  host = mountReact();
  request = vi.fn(async () => policy());
  controller = new UpdatePolicyController({
    platform: 'ios',
    installedVersion: '1.0.4',
    request,
    monotonic: () => Date.now(),
    wallClock: Date.now,
    storage: { read: async () => null, write: async () => {} },
  });
});
afterEach(() => {
  host.unmount();
  controller.dispose();
  vi.useRealTimers();
});
function render() {
  host.render(
    <AppUpdateGate controller={controller}>
      <Product />
    </AppUpdateGate>,
  );
}
const button = (text: string) =>
  host
    .all()
    .find(
      (n) =>
        n.type === 'Pressable' &&
        n.children.some((c) => c.children.some((t) => t.props.text === text)),
    );
it('cold required never mounts products; retry OFF admits without creating a login flow', async () => {
  render();
  expect(mounts).toBe(0);
  await settle();
  expect(mounts).toBe(0);
  expect(button('나중에')).toBeUndefined();
  expect(button('다시 확인')).toBeDefined();
  request.mockResolvedValue(policy(false, 2));
  await controller.retry();
  await settle();
  await vi.advanceTimersByTimeAsync(100);
  expect(native.restore).toHaveBeenCalled();
  expect(mounts).toBe(1);
});
it('foreground preserves the draft and only blocks once required is accepted', async () => {
  request.mockResolvedValue(policy(false, 0));
  render();
  await settle();
  const product = () => host.all().find((n) => n.type === 'Product')!;
  host.flush(() => {
    (product().props.onEdit as (v: string) => void)('unsaved text');
  });
  let resolve!: (p: ReturnType<typeof policy>) => void;
  request.mockImplementation(
    () =>
      new Promise((r) => {
        resolve = r;
      }),
  );
  await vi.advanceTimersByTimeAsync(60_000);
  native.listeners.forEach((fn) => fn('active'));
  await settle();
  expect(product().props.draft).toBe('unsaved text');
  expect(host.all().some((n) => n.props.pointerEvents === 'none')).toBe(false);
  resolve(policy());
  await settle();
  expect(mounts).toBe(1);
  expect(product().props.draft).toBe('unsaved text');
  expect(
    host
      .all()
      .some(
        (n) =>
          n.type === 'WindowOverlay' && n.props.unstable_accessibilityContainerViewIsModal === true,
      ),
  ).toBe(true);
  expect(host.all().some((n) => n.type === 'ExistingUIKitModal')).toBe(true);
  expect(native.blur).toHaveBeenCalled();
  expect(native.keyboard).toHaveBeenCalled();
  expect(
    host
      .all()
      .some(
        (n) => n.props.accessibilityElementsHidden === true && n.props.pointerEvents === 'none',
      ),
  ).toBe(true);
  request.mockResolvedValue(policy(false, 2));
  await controller.retry();
  await settle();
  expect(product().props.draft).toBe('unsaved text');
  expect(mounts).toBe(1);
});
it('fixed App Store URL, failure text, and dismissal keep product state', async () => {
  request.mockResolvedValue(policy(true, 1, '1.0.3'));
  render();
  await settle();
  native.open.mockRejectedValue(new Error('OS unavailable'));
  host.flush(() => {
    (button('App Store에서 업데이트')!.props.onPress as () => void)();
  });
  await settle();
  expect(native.open).toHaveBeenCalledWith(IOS_APP_STORE_URL);
  expect(
    host
      .all()
      .filter((n) => n.type === 'Text')
      .map((n) => n.props.children),
  ).toContain('App Store를 열지 못했어요. 다시 시도해 주세요.');
  host.flush(() => {
    (button('나중에')!.props.onPress as () => void)();
  });
  await settle();
  await vi.advanceTimersByTimeAsync(100);
  expect(native.restore).toHaveBeenCalled();
  expect(mounts).toBe(1);
});

it('no-input return lets UIKit restore the retained modal instead of a hidden root entry', async () => {
  native.hasInput = false;
  request.mockResolvedValue(policy(true, 1, '1.0.3'));
  render();
  await settle();
  expect(host.all().some((n) => n.type === 'ExistingUIKitModal')).toBe(true);
  host.flush(() => {
    (button('나중에')!.props.onPress as () => void)();
  });
  await settle();
  await vi.advanceTimersByTimeAsync(100);
  expect(native.focus).toHaveBeenLastCalledWith(0);
  expect(mounts).toBe(1);
});
