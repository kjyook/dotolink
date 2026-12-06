import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
const sdk = vi.hoisted(() => ({
  platform: { OS: 'ios' },
  getCurrentPosition: vi.fn(),
  inspectPermission: vi.fn(),
  listeners: new Set<(position: unknown) => void>(),
  addListener: vi.fn(),
  removeListener: vi.fn(),
}));
vi.mock('@maplibre/maplibre-react-native', () => ({
  LocationManager: {
    getCurrentPosition: sdk.getCurrentPosition,
    addListener: sdk.addListener,
    removeListener: sdk.removeListener,
  },
}));
vi.mock('react-native', () => ({ Platform: sdk.platform }));
vi.mock('./native-user-location-platform', () => ({
  createNativeUserLocationRuntimePort: () => ({
    inspectPermissionForAction: sdk.inspectPermission,
  }),
}));
import { NativeUserLocationSession, type NativeUserLocationRuntimePort } from './native-user-location-session';
import {
  focusNativeUserLocationOnce,
  type NativeUserLocationFocusDependencies,
} from './native-user-location-focus';

const point = (timestamp = 100_000, longitude = 127, latitude = 37) => ({
  timestamp,
  coords: { longitude, latitude },
});
async function settle() {
  for (let i = 0; i < 8; i += 1) await Promise.resolve();
}
function setup(...positions: unknown[]) {
  const position = positions.length === 0 ? point() : positions[0];
  const listeners = new Set<(position: unknown) => void>();
  const camera = { easeTo: vi.fn() };
  const complete = vi.fn();
  let active = true;
  const dependencies: NativeUserLocationFocusDependencies = {
    inspectPermission: vi.fn(async () => true),
    getPosition: vi.fn(async () => position),
    addListener: vi.fn((listener) => {
      listeners.add(listener);
    }),
    removeListener: vi.fn((listener) => {
      listeners.delete(listener);
    }),
    now: Date.now,
  };
  const start = (reduced = false) =>
    focusNativeUserLocationOnce({
      getCamera: () => camera,
      isActive: () => active,
      reduceMotion: reduced,
      onComplete: complete,
      dependencies,
    });
  return {
    camera,
    complete,
    dependencies,
    listeners,
    start,
    deactivate: () => {
      active = false;
    },
    emit: (fix: unknown) => listeners.forEach((listener) => listener(fix)),
  };
}
beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(100_000);
  sdk.platform.OS = 'ios';
  sdk.listeners.clear();
  sdk.getCurrentPosition.mockReset().mockResolvedValue(undefined);
  sdk.inspectPermission.mockReset().mockResolvedValue('granted');
  sdk.addListener.mockReset().mockImplementation((listener) => sdk.listeners.add(listener));
  sdk.removeListener.mockReset().mockImplementation((listener) => sdk.listeners.delete(listener));
});

describe('production MapLibre timestamp boundary', () => {
  const now = 1_790_000_000_000;
  it.each([
    ['ios', 'cached', 1_000],
    ['ios', 'listener', 1_000],
    ['android', 'cached', 1],
    ['android', 'listener', 1],
  ] as const)(
    'focuses once from a fresh %s %s fix in the SDK unit',
    async (os, source, divisor) => {
      vi.setSystemTime(now);
      sdk.platform.OS = os;
      const fix = point(now / divisor);
      if (source === 'cached') sdk.getCurrentPosition.mockResolvedValue(fix);
      const camera = { easeTo: vi.fn() };
      const onComplete = vi.fn();
      focusNativeUserLocationOnce({
        getCamera: () => camera,
        isActive: () => true,
        reduceMotion: false,
        onComplete,
      });
      await settle();
      const listener = [...sdk.listeners][0];
      if (source === 'listener') listener!(fix);
      await settle();
      listener?.(point((now + 1_000) / divisor, 128, 38));
      await settle();
      expect(camera.easeTo).toHaveBeenCalledExactlyOnceWith({ center: [127, 37], duration: 200 });
      expect(onComplete).toHaveBeenCalledExactlyOnceWith(true);
      expect(sdk.listeners.size).toBe(0);
      expect(sdk.removeListener).toHaveBeenCalledWith(expect.any(Function));
      expect(vi.getTimerCount()).toBe(0);
    },
  );

  it.each(['ios', 'android'])(
    'keeps stale/future validation after %s normalization',
    async (os) => {
      vi.setSystemTime(now);
      sdk.platform.OS = os;
      const divisor = os === 'ios' ? 1_000 : 1;
      sdk.getCurrentPosition.mockResolvedValue(point((now - 30_000) / divisor));
      const camera = { easeTo: vi.fn() };
      focusNativeUserLocationOnce({
        getCamera: () => camera,
        isActive: () => true,
        reduceMotion: false,
      });
      await settle();
      const listener = [...sdk.listeners][0]!;
      listener(point((now + 5_100) / divisor));
      listener(point(Infinity));
      listener({ timestamp: String(now / divisor), coords: { longitude: 127, latitude: 37 } });
      await settle();
      expect(camera.easeTo).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(8_000);
      expect(sdk.listeners.size).toBe(0);
      expect(vi.getTimerCount()).toBe(0);
    },
  );

  it('rechecks an iOS seconds fix after the asynchronous OS permission check', async () => {
    vi.setSystemTime(now);
    sdk.getCurrentPosition.mockResolvedValue(point((now - 29_999) / 1_000));
    let resolve!: (result: string) => void;
    sdk.inspectPermission.mockResolvedValueOnce('granted').mockImplementationOnce(
      () =>
        new Promise((r) => {
          resolve = r;
        }),
    );
    const camera = { easeTo: vi.fn() };
    focusNativeUserLocationOnce({
      getCamera: () => camera,
      isActive: () => true,
      reduceMotion: false,
    });
    await settle();
    await vi.advanceTimersByTimeAsync(1_000);
    resolve('granted');
    await settle();
    expect(camera.easeTo).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(7_000);
    expect(sdk.listeners.size).toBe(0);
  });
});
afterEach(() => vi.useRealTimers());
describe('explicit adapter-only camera focus', () => {
  it('moves at most once, omits zoom, and removes the exact listener and deadline', async () => {
    const fake = setup();
    fake.start();
    await settle();
    fake.emit(point(100_000, 128, 38));
    await settle();
    expect(fake.camera.easeTo).toHaveBeenCalledExactlyOnceWith({
      center: [127, 37],
      duration: 200,
    });
    expect(fake.listeners.size).toBe(0);
    expect(vi.getTimerCount()).toBe(0);
    expect(fake.complete).toHaveBeenCalledExactlyOnceWith(true);
  });
  it('uses a static camera move under reduced motion', async () => {
    const fake = setup();
    fake.start(true);
    await settle();
    expect(fake.camera.easeTo).toHaveBeenCalledWith({ center: [127, 37], duration: 0 });
  });
  it.each([
    undefined,
    null,
    {},
    point(70_000),
    point(105_001),
    point(NaN),
    point(100_000, NaN),
    point(100_000, Infinity),
    point(100_000, 180.001),
    point(100_000, -180.001),
    point(100_000, 127, NaN),
    point(100_000, 127, 85.0511288),
    point(100_000, 127, -85.0511288),
    { timestamp: '100000', coords: { longitude: 127, latitude: 37 } },
  ])(
    'rejects unavailable, stale or invalid fix %# and closes at eight seconds',
    async (invalid) => {
      const fake = setup(invalid);
      fake.start();
      await settle();
      expect(fake.camera.easeTo).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(8_000);
      expect(fake.listeners.size).toBe(0);
      expect(fake.complete).toHaveBeenCalledExactlyOnceWith(false);
      expect(vi.getTimerCount()).toBe(0);
    },
  );
  it('waits for a fresh shared-listener fix, without a new watcher', async () => {
    const fake = setup(null);
    fake.start();
    await settle();
    await vi.advanceTimersByTimeAsync(3_000);
    fake.emit(point(103_000));
    await settle();
    expect(fake.camera.easeTo).toHaveBeenCalledTimes(1);
    expect(fake.dependencies.addListener).toHaveBeenCalledTimes(1);
    expect(fake.listeners.size).toBe(0);
  });
  it.each(['background', 'principal', 'surface', 'unmount'])(
    'cancels before a late fix on %s change',
    async () => {
      const fake = setup(null);
      const cancel = fake.start();
      await settle();
      const stale = [...fake.listeners][0]!;
      fake.deactivate();
      cancel();
      stale(point());
      await settle();
      expect(fake.camera.easeTo).not.toHaveBeenCalled();
      expect(fake.complete).not.toHaveBeenCalled();
      expect(fake.listeners.size).toBe(0);
      expect(vi.getTimerCount()).toBe(0);
    },
  );
  it('rechecks OS authority and freshness after the async permission check', async () => {
    const fake = setup(point(70_001));
    let resolve!: (granted: boolean) => void;
    vi.mocked(fake.dependencies.inspectPermission)
      .mockResolvedValueOnce(true)
      .mockImplementationOnce(
        () =>
          new Promise((r) => {
            resolve = r;
          }),
      );
    fake.start();
    await settle();
    await vi.advanceTimersByTimeAsync(1_000);
    resolve(true);
    await settle();
    expect(fake.camera.easeTo).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(7_000);
    expect(fake.listeners.size).toBe(0);
  });
  it('does not use a cached fix after OS permission was revoked', async () => {
    const fake = setup();
    vi.mocked(fake.dependencies.inspectPermission).mockResolvedValue(false);
    fake.start();
    await settle();
    expect(fake.dependencies.getPosition).not.toHaveBeenCalled();
    expect(fake.camera.easeTo).not.toHaveBeenCalled();
    expect(vi.getTimerCount()).toBe(0);
  });
  it('ignores permission completion after cancellation', async () => {
    const fake = setup();
    let resolve!: (granted: boolean) => void;
    vi.mocked(fake.dependencies.inspectPermission).mockImplementation(
      () =>
        new Promise((r) => {
          resolve = r;
        }),
    );
    const cancel = fake.start();
    cancel();
    resolve(true);
    await settle();
    expect(fake.listeners.size).toBe(0);
    expect(fake.camera.easeTo).not.toHaveBeenCalled();
  });
});


describe('current-button authority and cached warm focus', () => {
  it('moves within 250ms while fresh GPS remains pending for three seconds and retains observation', async () => {
    const camera = { easeTo: vi.fn() };
    const stopObservation = vi.fn();
    const currentOs = vi.fn(() => new Promise<boolean>((resolve) => setTimeout(() => resolve(true), 10)));
    const port: NativeUserLocationRuntimePort = {
      readRationaleAcknowledgment: async () => true,
      inspectPermissionForAction: async () => (await currentOs()) ? 'granted' : 'service-unavailable',
      actionPermissionUsesOsRequest: true,
      inspectPermission: async () => 'granted',
      inspectPermissionAfterSettings: async () => 'granted',
      requestPermission: vi.fn(async () => 'granted' as const),
      openSettings: vi.fn(async () => undefined),
      hasCurrentFix: async () => true,
      observeFix: vi.fn((onFix) => { onFix(); return stopObservation; }),
    };
    const session = new NativeUserLocationSession(port);
    session.setContext({ principalEpoch: 7, entryEpoch: 1, mounted: true, foreground: true });
    await settle();
    let listener: ((position: unknown) => void) | undefined;
    const remove = vi.fn();
    const fresh = vi.fn(() => new Promise<unknown>((resolve) => setTimeout(() => resolve(point(Date.now(), 128, 38)), 3_000)));
    let consumed = 0;
    let cameraAt = 0;
    camera.easeTo.mockImplementation(() => { cameraAt = Date.now(); });
    const unsubscribe = session.subscribe(() => {
      const snapshot = session.getSnapshot();
      if (snapshot.focusRequestId === consumed) return;
      consumed = snapshot.focusRequestId;
      focusNativeUserLocationOnce({
        getCamera: () => camera,
        isActive: () => session.getSnapshot().shouldMountUserLocation,
        permissionConfirmedForIntent: true,
        reduceMotion: false,
        dependencies: {
          inspectPermission: currentOs,
          getPosition: fresh,
          addListener: (next) => { listener = next; next(point()); },
          removeListener: remove,
          now: Date.now,
        },
      });
    });
    const dispatchedAt = Date.now();
    session.activateLocationControl();
    session.activateLocationControl();
    await vi.advanceTimersByTimeAsync(20);
    expect(camera.easeTo).toHaveBeenCalledExactlyOnceWith({ center: [127, 37], duration: 200 });
    expect(cameraAt - dispatchedAt).toBeLessThanOrEqual(250);
    expect(currentOs).toHaveBeenCalledTimes(2); // button and immediately before camera
    expect(fresh).toHaveBeenCalledTimes(1);
    expect(port.observeFix).toHaveBeenCalledTimes(1);
    expect(stopObservation).not.toHaveBeenCalled();
    expect(port.requestPermission).not.toHaveBeenCalled();
    expect(session.getSnapshot().phase).toBe('visible');
    await vi.advanceTimersByTimeAsync(3_000);
    listener?.(point(Date.now(), 129, 39));
    await settle();
    expect(camera.easeTo).toHaveBeenCalledTimes(1);
    expect(remove).toHaveBeenCalledExactlyOnceWith(listener);
    expect(vi.getTimerCount()).toBe(0);
    unsubscribe();
    session.dispose();
    expect(stopObservation).toHaveBeenCalledTimes(1);
  });

  it('does not cancel a valid cached attempt when the fresh read rejects during permission validation', async () => {
    const fake = setup();
    vi.mocked(fake.dependencies.addListener).mockImplementation((listener) => {
      fake.listeners.add(listener);
      listener(point());
    });
    vi.mocked(fake.dependencies.getPosition).mockRejectedValue(Error('synthetic unavailable fix'));
    vi.mocked(fake.dependencies.inspectPermission).mockImplementation(
      () => new Promise((resolve) => setTimeout(() => resolve(true), 10)),
    );
    focusNativeUserLocationOnce({ getCamera: () => fake.camera, isActive: () => true, reduceMotion: false,
      permissionConfirmedForIntent: true, dependencies: fake.dependencies });
    await vi.advanceTimersByTimeAsync(10);
    expect(fake.camera.easeTo).toHaveBeenCalledExactlyOnceWith({ center: [127, 37], duration: 200 });
    expect(fake.listeners.size).toBe(0);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('still checks revoked authority immediately before a cached camera move', async () => {
    const fake = setup();
    vi.mocked(fake.dependencies.addListener).mockImplementation((listener) => {
      fake.listeners.add(listener); listener(point());
    });
    vi.mocked(fake.dependencies.inspectPermission).mockResolvedValue(false);
    focusNativeUserLocationOnce({ getCamera: () => fake.camera, isActive: () => true, reduceMotion: false,
      permissionConfirmedForIntent: true, dependencies: fake.dependencies });
    await settle();
    expect(fake.dependencies.inspectPermission).toHaveBeenCalledTimes(1);
    expect(fake.camera.easeTo).not.toHaveBeenCalled();
    expect(fake.listeners.size).toBe(0);
    expect(vi.getTimerCount()).toBe(0);
  });
});
