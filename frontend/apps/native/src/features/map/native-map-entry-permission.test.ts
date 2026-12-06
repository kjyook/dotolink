import { beforeEach, expect, it, vi } from 'vitest';
const os = vi.hoisted(() => ({
  platform: { OS: 'ios' },
  native: null as any,
  request: vi.fn(),
  check: vi.fn(),
  settings: vi.fn(),
}));
vi.mock('expo', () => ({ requireOptionalNativeModule: () => os.native }));
vi.mock('@maplibre/maplibre-react-native', () => ({
  LocationManager: { requestPermissions: os.request },
}));
vi.mock('react-native', () => ({
  Platform: os.platform,
  Linking: { openSettings: os.settings },
  PermissionsAndroid: {
    PERMISSIONS: { ACCESS_COARSE_LOCATION: 'coarse', ACCESS_FINE_LOCATION: 'fine' },
    RESULTS: { GRANTED: 'granted', DENIED: 'denied', NEVER_ASK_AGAIN: 'never' },
    check: os.check,
    requestMultiple: os.request,
  },
}));
import {
  getAndroidWalkingRoutePermissionLifecycle,
  readIosForegroundAuthorization,
} from '../../../modules/pinpop-walking-route-permission';
import {
  readNativeForegroundLocationPermission,
  readNativeMapEntryForegroundPermission,
} from './native-user-location-platform';
beforeEach(() => {
  os.platform.OS = 'ios';
  os.native = null;
  vi.clearAllMocks();
});

it.each(['granted', 'not-determined', 'denied', 'restricted', 'unavailable', 'bogus', null])(
  'reads only current iOS authority (%s) without requesting permission or settings',
  async (status) => {
    os.native = {
      readForegroundAuthorization: vi.fn(() => status),
      readForegroundLocationStatus: vi.fn(() => status),
    };
    expect(await readNativeMapEntryForegroundPermission()).toBe(status === 'granted');
    expect(os.native.readForegroundAuthorization).toHaveBeenCalledOnce();
    expect(os.request).not.toHaveBeenCalled();
    expect(os.settings).not.toHaveBeenCalled();
    expect(getAndroidWalkingRoutePermissionLifecycle()).toBeNull();
  },
);
it('fails closed for absent/error/incomplete native capability and keeps settings inspection unchanged', async () => {
  expect(await readNativeMapEntryForegroundPermission()).toBe(false);
  os.native = {};
  expect(await readIosForegroundAuthorization()).toBe('unavailable');
  os.native = {
    readForegroundAuthorization: vi.fn(() => {
      throw Error('private');
    }),
  };
  expect(await readNativeMapEntryForegroundPermission()).toBe(false);
  expect(await readNativeForegroundLocationPermission()).toBe('indeterminate');
  expect(os.request).not.toHaveBeenCalled();
});
it.each([
  [false, false],
  [true, false],
  [false, true],
  [true, true],
])(
  'accepts either current Android foreground grant without OS requests: %s %s',
  async (fine, coarse) => {
    os.platform.OS = 'android';
    os.check.mockImplementation(async (p: string) => (p === 'fine' ? fine : coarse));
    expect(await readNativeMapEntryForegroundPermission()).toBe(fine || coarse);
    expect(os.check).toHaveBeenCalledTimes(2);
    expect(os.request).not.toHaveBeenCalled();
  },
);
it('preserves the existing Android continuation flags and never fabricates that capability on iOS', () => {
  os.native = { begin: () => 2, snapshot: () => 7, finish: vi.fn() };
  const lifecycle = getAndroidWalkingRoutePermissionLifecycle()!;
  expect(lifecycle.begin()).toBe(2);
  expect(lifecycle.snapshot(2)).toBe('returned');
  lifecycle.finish(2);
  expect(os.native.finish).toHaveBeenCalledWith(2);
  os.native = { readForegroundAuthorization: () => 'granted' };
  expect(getAndroidWalkingRoutePermissionLifecycle()).toBeNull();
});
