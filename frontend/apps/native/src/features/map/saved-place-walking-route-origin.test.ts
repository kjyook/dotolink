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
  PermissionsAndroid: {
    PERMISSIONS: {
      ACCESS_COARSE_LOCATION: 'coarse',
      ACCESS_FINE_LOCATION: 'fine',
    },
    RESULTS: { GRANTED: 'granted' },
    check: vi.fn(),
    requestMultiple: vi.fn(),
  },
  Platform: { OS: 'android' },
}));

import {
  createNativeSavedPlaceWalkingRouteOriginPort,
  NativeSavedPlaceWalkingRouteOriginAborted,
  type NativeSavedPlaceWalkingRouteOriginDependencies,
} from './saved-place-walking-route-origin';

// Repository-fixed synthetic non-user fixture; never derived from runtime or actual user data.
const SYNTHETIC_NON_USER_NOW = 1_800_000_000_000;
const SYNTHETIC_NON_USER_RAW_LOCATION = {
  coords: { longitude: 126.978, latitude: 37.5665, accuracy: 12 },
  timestamp: SYNTHETIC_NON_USER_NOW - 1_000,
};

function dependencies(
  overrides: Partial<NativeSavedPlaceWalkingRouteOriginDependencies> = {},
): NativeSavedPlaceWalkingRouteOriginDependencies {
  return {
    os: 'android',
    permissions: { ACCESS_FINE_LOCATION: 'fine', ACCESS_COARSE_LOCATION: 'coarse' },
    results: { GRANTED: 'granted' },
    checkAndroidPermission: vi.fn(async () => true),
    requestAndroidPermissions: vi.fn(async () => ({ fine: 'denied', coarse: 'denied' })),
    requestIosPermission: vi.fn(async () => true),
    getCurrentPosition: vi.fn(async () => SYNTHETIC_NON_USER_RAW_LOCATION),
    addLocationListener: vi.fn(),
    removeLocationListener: vi.fn(),
    now: () => SYNTHETIC_NON_USER_NOW,
    setTimer: (callback, timeout) => setTimeout(callback, timeout),
    clearTimer: (timer) => clearTimeout(timer),
    acquisitionDeadlineMs: 10_000,
    maximumPositionAgeMs: 30_000,
    maximumPositionAccuracyMeters: 250,
    ...overrides,
  };
}

describe('Native saved-place walking-route origin port', () => {
  it('returns one validated coordinate after an existing Android foreground grant', async () => {
    const subject = dependencies();
    const port = createNativeSavedPlaceWalkingRouteOriginPort(subject);
    await expect(port.acquire(new AbortController().signal)).resolves.toEqual({
      kind: 'success',
      position: { longitude: 126.978, latitude: 37.5665 },
    });
    expect(subject.requestAndroidPermissions).not.toHaveBeenCalled();
    expect(subject.removeLocationListener).toHaveBeenCalledOnce();
  });

  it('requests only foreground permission and closes denied permission before any fix read', async () => {
    const subject = dependencies({
      checkAndroidPermission: vi.fn(async () => false),
      requestAndroidPermissions: vi.fn(async () => ({ fine: 'denied', coarse: 'denied' })),
    });
    const port = createNativeSavedPlaceWalkingRouteOriginPort(subject);
    await expect(port.acquire(new AbortController().signal)).resolves.toEqual({
      kind: 'failure',
      reason: 'PERMISSION_DENIED',
      retryable: true,
    });
    expect(subject.requestAndroidPermissions).toHaveBeenCalledWith(['fine', 'coarse']);
    expect(subject.getCurrentPosition).not.toHaveBeenCalled();
  });

  it('uses iOS permission and bounds invalid-only samples without transmitting them', async () => {
    vi.useFakeTimers();
    const subject = dependencies({
      os: 'ios',
      getCurrentPosition: vi.fn(async () => ({
        ...SYNTHETIC_NON_USER_RAW_LOCATION,
        timestamp: SYNTHETIC_NON_USER_RAW_LOCATION.timestamp / 1_000,
        coords: { ...SYNTHETIC_NON_USER_RAW_LOCATION.coords, accuracy: 251 },
      })),
    });
    const port = createNativeSavedPlaceWalkingRouteOriginPort(subject);
    const pending = port.acquire(new AbortController().signal);
    await vi.advanceTimersByTimeAsync(subject.acquisitionDeadlineMs);
    await expect(pending).resolves.toEqual({
      kind: 'failure',
      reason: 'POSITION_INVALID',
      retryable: true,
    });
    expect(subject.requestIosPermission).toHaveBeenCalledOnce();
    expect(subject.requestAndroidPermissions).not.toHaveBeenCalled();
    expect(subject.removeLocationListener).toHaveBeenCalledOnce();
    vi.useRealTimers();
  });

  it('ignores a synchronous stale SDK cache and accepts a valid fresh listener sample', async () => {
    let listener: (position: unknown) => void = () => undefined;
    const subject = dependencies({
      addLocationListener: vi.fn((value) => {
        listener = value;
        value({ ...SYNTHETIC_NON_USER_RAW_LOCATION, timestamp: 0 });
      }),
      getCurrentPosition: vi.fn(async () => ({
        ...SYNTHETIC_NON_USER_RAW_LOCATION,
        coords: { ...SYNTHETIC_NON_USER_RAW_LOCATION.coords, accuracy: 500 },
      })),
    });
    const pending = createNativeSavedPlaceWalkingRouteOriginPort(subject).acquire(new AbortController().signal);
    await vi.waitFor(() => expect(subject.getCurrentPosition).toHaveBeenCalledOnce());
    expect(subject.removeLocationListener).not.toHaveBeenCalled();
    listener(SYNTHETIC_NON_USER_RAW_LOCATION);
    await expect(pending).resolves.toEqual({ kind: 'success', position: { longitude: 126.978, latitude: 37.5665 } });
    expect(subject.removeLocationListener).toHaveBeenCalledOnce();
    listener({ ...SYNTHETIC_NON_USER_RAW_LOCATION, timestamp: 0 });
    expect(subject.removeLocationListener).toHaveBeenCalledOnce();
  });

  it('does not read location while an owned permission request waits for foreground Auth', async () => {
    const subject = dependencies({
      os: 'ios',
      getCurrentPosition: vi.fn(async () => ({
        ...SYNTHETIC_NON_USER_RAW_LOCATION,
        timestamp: SYNTHETIC_NON_USER_RAW_LOCATION.timestamp / 1_000,
      })),
    });
    let resume: (granted: boolean) => void = () => undefined;
    const pending = createNativeSavedPlaceWalkingRouteOriginPort(subject).acquire(
      new AbortController().signal,
      async (request) => {
        await request();
        return new Promise<boolean>((resolve) => { resume = resolve; });
      },
    );
    await vi.waitFor(() => expect(subject.requestIosPermission).toHaveBeenCalledOnce());
    expect(subject.getCurrentPosition).not.toHaveBeenCalled();
    expect(subject.addLocationListener).not.toHaveBeenCalled();
    resume(true);
    await expect(pending).resolves.toMatchObject({ kind: 'success' });
  });

  it('normalizes installed MapLibre iOS epoch seconds before freshness admission', async () => {
    const subject = dependencies({
      os: 'ios',
      getCurrentPosition: vi.fn(async () => ({
        ...SYNTHETIC_NON_USER_RAW_LOCATION,
        timestamp: SYNTHETIC_NON_USER_RAW_LOCATION.timestamp / 1_000,
      })),
    });
    await expect(createNativeSavedPlaceWalkingRouteOriginPort(subject).acquire(new AbortController().signal))
      .resolves.toEqual({ kind: 'success', position: { longitude: 126.978, latitude: 37.5665 } });
    expect(subject.removeLocationListener).toHaveBeenCalledOnce();
  });

  it('bounds a missing fix and removes the listener on timeout', async () => {
    vi.useFakeTimers();
    const subject = dependencies({ getCurrentPosition: vi.fn(async () => undefined) });
    const port = createNativeSavedPlaceWalkingRouteOriginPort(subject);
    const pending = port.acquire(new AbortController().signal);
    await vi.advanceTimersByTimeAsync(10_000);
    await expect(pending).resolves.toEqual({
      kind: 'failure',
      reason: 'ACQUISITION_DEADLINE',
      retryable: true,
    });
    expect(subject.removeLocationListener).toHaveBeenCalledOnce();
    vi.useRealTimers();
  });

  it('cancels without publishing a raw fix after background/unmount abort', async () => {
    let listener: ((position: unknown) => void) | undefined;
    const subject = dependencies({
      getCurrentPosition: vi.fn(() => new Promise(() => undefined)),
      addLocationListener: vi.fn((value) => {
        listener = value;
      }),
    });
    const controller = new AbortController();
    const pending = createNativeSavedPlaceWalkingRouteOriginPort(subject).acquire(
      controller.signal,
    );
    await vi.waitFor(() => expect(subject.addLocationListener).toHaveBeenCalledOnce());
    controller.abort();
    await expect(pending).rejects.toBeInstanceOf(NativeSavedPlaceWalkingRouteOriginAborted);
    listener?.(SYNTHETIC_NON_USER_RAW_LOCATION);
    expect(subject.removeLocationListener).toHaveBeenCalledOnce();
  });
});
