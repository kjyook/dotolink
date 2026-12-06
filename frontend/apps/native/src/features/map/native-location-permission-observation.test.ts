import { afterEach, beforeEach, expect, it, vi } from 'vitest';
const native = vi.hoisted(() => ({
  module: null as any,
  request: vi.fn(),
  fix: vi.fn(),
  listen: vi.fn(),
  settings: vi.fn(),
}));
vi.mock('expo', () => ({ requireOptionalNativeModule: () => native.module }));
vi.mock('react-native', () => ({
  Platform: { OS: 'ios' },
  Linking: { openSettings: native.settings },
  PermissionsAndroid: { PERMISSIONS: {}, RESULTS: {} },
}));
vi.mock('@maplibre/maplibre-react-native', () => ({
  LocationManager: {
    requestPermissions: native.request,
    getCurrentPosition: native.fix,
    addListener: native.listen,
    removeListener: vi.fn(),
  },
}));
import {
  readIosForegroundLocationStatus,
  readIosForegroundAuthorization,
} from '../../../modules/pinpop-walking-route-permission';
import {
  readNativeLocationSettingsPermission,
  readNativeForegroundLocationPermission,
  readNativeMapEntryForegroundPermission,
  createNativeUserLocationRuntimePort,
} from './native-user-location-platform';
beforeEach(() => {
  vi.useFakeTimers();
  vi.clearAllMocks();
  native.module = null;
});
afterEach(() => {
  vi.clearAllTimers();
  vi.useRealTimers();
});
it.each([
  ['granted', 'granted', 'granted'],
  ['not-determined', 'requestable', 'requestable'],
  ['denied', 'denied-settings-required', 'denied-settings-required'],
  ['restricted', 'restricted-settings-required', 'restricted-settings-required'],
  ['services-disabled', 'services-disabled', 'service-unavailable'],
  ['unavailable', 'indeterminate', 'service-unavailable'],
  ['bogus', 'indeterminate', 'service-unavailable'],
  [null, 'indeterminate', 'service-unavailable'],
])(
  'observes %s without requesting permission, a fix, a listener or Settings',
  async (status, settings, runtime) => {
    native.module = {
      readForegroundLocationStatus: vi.fn(async () => status),
      readForegroundAuthorization: () => 'granted',
    };
    expect(await readNativeLocationSettingsPermission()).toBe(settings);
    expect(await readNativeForegroundLocationPermission()).toBe(settings);
    expect(await createNativeUserLocationRuntimePort().inspectPermission()).toBe(runtime);
    expect(await readNativeMapEntryForegroundPermission()).toBe(status === 'granted');
    expect(native.request).not.toHaveBeenCalled();
    expect(native.fix).not.toHaveBeenCalled();
    expect(native.listen).not.toHaveBeenCalled();
    expect(native.settings).not.toHaveBeenCalled();
  },
);
it('keeps the old ABI readable while missing richer authority fails closed', async () => {
  native.module = { readForegroundAuthorization: () => 'granted' };
  expect(await readIosForegroundAuthorization()).toBe('granted');
  expect(await readIosForegroundLocationStatus()).toBe('unavailable');
  expect(await readNativeMapEntryForegroundPermission()).toBe(false);
  expect(await readNativeLocationSettingsPermission()).toBe('indeterminate');
});
it.each([
  null,
  {},
  { readForegroundLocationStatus: 4 },
  {
    readForegroundLocationStatus: () => {
      throw Error('synthetic');
    },
  },
  { readForegroundLocationStatus: () => Promise.reject(Error('synthetic')) },
])('handles absent, malformed or failed bridge honestly', async (module) => {
  native.module = module;
  expect(await readIosForegroundLocationStatus()).toBe('unavailable');
});
it('bounds a non-responsive bridge to five seconds and ignores a late grant', async () => {
  let finish!: (value: string) => void;
  native.module = {
    readForegroundLocationStatus: () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
  };
  const pending = readIosForegroundLocationStatus();
  await Promise.resolve();
  await vi.advanceTimersByTimeAsync(4_999);
  let settled = false;
  void pending.then(() => {
    settled = true;
  });
  await Promise.resolve();
  expect(settled).toBe(false);
  await vi.advanceTimersByTimeAsync(1);
  expect(await pending).toBe('unavailable');
  finish('granted');
  await Promise.resolve();
  expect(native.request).not.toHaveBeenCalled();
  expect(native.fix).not.toHaveBeenCalled();
  expect(native.listen).not.toHaveBeenCalled();
});
