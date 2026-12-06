import { describe, expect, it, vi } from 'vitest';

vi.mock('@maplibre/maplibre-react-native', () => ({
  LocationManager: {
    addListener: vi.fn(),
    getCurrentPosition: vi.fn(),
    removeListener: vi.fn(),
    requestPermissions: vi.fn(),
  },
}));

vi.mock('react-native', () => ({
  Linking: { openSettings: vi.fn() },
  PermissionsAndroid: {
    PERMISSIONS: {
      ACCESS_COARSE_LOCATION: 'foreground-coarse',
      ACCESS_FINE_LOCATION: 'foreground-fine',
    },
    RESULTS: { DENIED: 'denied', GRANTED: 'granted', NEVER_ASK_AGAIN: 'never_ask_again' },
    check: vi.fn(),
    requestMultiple: vi.fn(),
  },
  Platform: { OS: 'android' },
}));

import {
  createNativeUserLocationRuntimePort,
  type NativeUserLocationPlatformDependencies,
} from './native-user-location-platform';

function dependencies(
  overrides: Partial<NativeUserLocationPlatformDependencies> = {},
): NativeUserLocationPlatformDependencies {
  return {
    os: 'android',
    permissions: {
      ACCESS_FINE_LOCATION: 'foreground-fine',
      ACCESS_COARSE_LOCATION: 'foreground-coarse',
    },
    results: { DENIED: 'denied', GRANTED: 'granted', NEVER_ASK_AGAIN: 'never_ask_again' },
    checkAndroidPermission: vi.fn(async () => false),
    requestAndroidPermissions: vi.fn(async () => ({
      'foreground-fine': 'denied',
      'foreground-coarse': 'denied',
    })),
    requestIosPermission: vi.fn(async () => false),
    getCurrentPosition: vi.fn(async () => undefined),
    addLocationListener: vi.fn(),
    removeLocationListener: vi.fn(),
    openSettings: vi.fn(async () => undefined),
    ...overrides,
  };
}

describe('Native foreground-location platform adapter', () => {
  it.each(['android', 'ios'])(
    'marks only an iOS explicit action as an OS-request continuation: %s',
    async (os) => {
      const deps = dependencies({
        os,
        checkAndroidPermission: vi.fn(async () => true),
        requestIosPermission: vi.fn(async () => true),
      });
      const port = createNativeUserLocationRuntimePort(deps);
      expect(await port.inspectPermissionForAction!()).toBe('granted');
      expect(port.actionPermissionUsesOsRequest).toBe(os === 'ios');
      expect(deps.requestAndroidPermissions).not.toHaveBeenCalled();
      expect(deps.requestIosPermission).toHaveBeenCalledTimes(os === 'ios' ? 1 : 0);
    },
  );
  it('accepts either Android fine or coarse foreground grant', async () => {
    const requestAndroidPermissions = vi.fn(async () => ({
      'foreground-fine': 'denied',
      'foreground-coarse': 'granted',
    }));
    const port = createNativeUserLocationRuntimePort(dependencies({ requestAndroidPermissions }));

    expect(await port.requestPermission()).toBe('granted');
    expect(requestAndroidPermissions).toHaveBeenCalledWith([
      'foreground-fine',
      'foreground-coarse',
    ]);
  });

  it('keeps Android NEVER_ASK_AGAIN on the settings-only branch', async () => {
    const port = createNativeUserLocationRuntimePort(
      dependencies({
        requestAndroidPermissions: vi.fn(async () => ({
          'foreground-fine': 'never_ask_again',
          'foreground-coarse': 'denied',
        })),
      }),
    );

    expect(await port.requestPermission()).toBe('denied-settings-required');
  });

  it('checks Android permission without invoking a request', async () => {
    const requestAndroidPermissions = vi.fn();
    const checkAndroidPermission = vi
      .fn<(permission: string) => Promise<boolean>>()
      .mockResolvedValueOnce(false)
      .mockResolvedValueOnce(true);
    const port = createNativeUserLocationRuntimePort(
      dependencies({ checkAndroidPermission, requestAndroidPermissions }),
    );

    expect(await port.inspectPermission()).toBe('granted');
    expect(checkAndroidPermission).toHaveBeenCalledTimes(2);
    expect(requestAndroidPermissions).not.toHaveBeenCalled();
  });

  it('fails closed for an unavailable iOS read and requests only from requestPermission', async () => {
    const requestIosPermission = vi.fn(async () => false);
    const getCurrentPosition = vi.fn(async () => undefined);
    const port = createNativeUserLocationRuntimePort(
      dependencies({ os: 'ios', getCurrentPosition, requestIosPermission }),
    );

    expect(await port.inspectPermission()).toBe('service-unavailable');
    expect(requestIosPermission).not.toHaveBeenCalled();
    expect(await port.requestPermission()).toBe('denied-settings-required');
    expect(requestIosPermission).toHaveBeenCalledTimes(1);
  });

  it('reuses the explicit iOS operation only for a Settings-return inspection', async () => {
    const requestIosPermission = vi.fn(async () => true);
    const getCurrentPosition = vi.fn(async () => undefined);
    const port = createNativeUserLocationRuntimePort(
      dependencies({ os: 'ios', getCurrentPosition, requestIosPermission }),
    );

    expect(await port.inspectPermission()).toBe('service-unavailable');
    expect(requestIosPermission).not.toHaveBeenCalled();
    expect(await port.inspectPermissionAfterSettings()).toBe('granted');
    expect(requestIosPermission).toHaveBeenCalledTimes(1);
  });

  it('discards raw fixes at the adapter boundary and removes the same listener', () => {
    let nativeListener: ((position: unknown) => void) | undefined;
    const addLocationListener = vi.fn((listener: (position: unknown) => void) => {
      nativeListener = listener;
    });
    const removeLocationListener = vi.fn();
    const onFix = vi.fn();
    const port = createNativeUserLocationRuntimePort(
      dependencies({ addLocationListener, removeLocationListener }),
    );

    const stop = port.observeFix(onFix);
    nativeListener?.({ raw: 'discarded-inside-adapter' });
    stop();

    expect(onFix).toHaveBeenCalledWith();
    expect(removeLocationListener).toHaveBeenCalledWith(nativeListener);
  });
});
