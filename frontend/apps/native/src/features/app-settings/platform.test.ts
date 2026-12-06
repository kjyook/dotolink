import { describe, expect, it, vi } from 'vitest';
const storage = vi.hoisted(() => ({
  getItem: vi.fn(async () => 'disabled'),
  setItem: vi.fn(async () => undefined),
}));
const native = vi.hoisted(() => ({ os: 'ios', request: vi.fn(async () => true), position: vi.fn(), listen: vi.fn(), start: vi.fn() }));
vi.mock('react-native', () => ({ Platform: { get OS() { return native.os; } } }));
vi.mock('@react-native-async-storage/async-storage', () => ({ default: storage }));
vi.mock('@maplibre/maplibre-react-native', () => ({ LocationManager: { requestPermissions: native.request, getLastKnownLocation: native.position, addListener: native.listen, start: native.start } }));
vi.mock('../map/native-user-location-platform', () => ({
  createNativeUserLocationRuntimePort: () => { throw Error('Unexpected device access'); },
}));
import { createInstalledLocationUsageStore, requestInstalledLocationPermission } from './platform';
import { NativeUserLocationSession, type NativeUserLocationPermissionInspection } from '../map/native-user-location-session';
import { createNativeSavedPlaceWalkingRouteOriginPort } from '../map/saved-place-walking-route-origin';
import { createNativeSavedPlaceWalkingRouteRuntime } from '../map/saved-place-walking-route-runtime';
import { SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION } from '@pinpop/shared/saved-place-walking-route';
import { createNativeVisitSampleAdapter } from '../map/visit-location-sample';

describe('OS-managed location after removing the app switch', () => {
  it.each(['ios', 'android'])('does not revive the retired stored OFF gate on %s or bypass OS denial', async os => {
    const gate = createInstalledLocationUsageStore();
    await gate.initialize();
    expect(gate.isEnabled()).toBe(true);
    expect(createInstalledLocationUsageStore()).toBe(gate);
    expect(storage.getItem).not.toHaveBeenCalled();
    expect(storage.setItem).not.toHaveBeenCalled();
    const now = Date.parse('2026-10-25T00:00:00Z');
    const lease = new AbortController();
    const permission = {
      currentPrincipalEpoch: () => 1,
      begin: () => ({ signal: lease.signal, currentPrincipalEpoch: () => 1,
        requestPermission: async (request: () => Promise<boolean>) => request(),
        canRetainIntent: () => false, timedOut: () => false, release: vi.fn() }),
    };
    const dependencies = {
      os, now: () => now,
      inspect: vi.fn(async () => 'denied-settings-required'),
      request: vi.fn(async () => true),
      position: vi.fn(async () => ({timestamp: os === 'ios' ? now / 1000 : now,
        coords: {latitude: 37, longitude: 127, accuracy: 10}})),
      listen: vi.fn(), remove: vi.fn(),
    };
    const read = createNativeVisitSampleAdapter(gate, permission, dependencies);
    for (const state of ['denied-settings-required', 'restricted-settings-required',
      'services-disabled', 'indeterminate', 'service-unavailable']) {
      dependencies.inspect.mockResolvedValue(state);
      expect((await read(new AbortController().signal)).kind).toBe('failure');
    }
    expect(dependencies.position).not.toHaveBeenCalled();
    expect(dependencies.listen).not.toHaveBeenCalled();
    expect(dependencies.request).not.toHaveBeenCalled();
    dependencies.inspect.mockResolvedValue('granted');
    expect((await read(new AbortController().signal)).kind).toBe('success');
    expect(dependencies.position).toHaveBeenCalledOnce();
    expect(dependencies.request).not.toHaveBeenCalled();
    dependencies.inspect.mockResolvedValue('denied-settings-required');
    expect((await read(new AbortController().signal)).kind).toBe('failure');
    expect(dependencies.position).toHaveBeenCalledOnce();
  });
});

it('keeps the installed gate subordinate to real map-session OS denial and unknown states', async () => {
  const gate = createInstalledLocationUsageStore(); await gate.initialize();
  for (const status of ['denied-settings-required', 'restricted-settings-required', 'service-unavailable', 'indeterminate'] as const) {
    const port = {
      readRationaleAcknowledgment: vi.fn(async () => true),
      inspectPermission: vi.fn(async (): Promise<NativeUserLocationPermissionInspection> => status),
      inspectPermissionAfterSettings: vi.fn(async () => 'service-unavailable' as const),
      requestPermission: vi.fn(async () => 'service-unavailable' as const),
      openSettings: vi.fn(async () => undefined),
      hasCurrentFix: vi.fn(async () => false), observeFix: vi.fn(() => vi.fn()),
    };
    const session = new NativeUserLocationSession(port);
    session.setUsageEnabled(gate.isEnabled());
    session.setContext({entryEpoch: 1, principalEpoch: 7, foreground: true, mounted: true});
    session.activateLocationControl();
    for (let i=0; i<20; i++) await Promise.resolve();
    expect(port.hasCurrentFix).not.toHaveBeenCalled();
    expect(port.observeFix).not.toHaveBeenCalled();
    expect(port.requestPermission).not.toHaveBeenCalled();
    expect(session.getSnapshot().shouldMountUserLocation).toBe(false);
    session.dispose();
  }
});

it.each(['ios', 'android'])('does not acquire walking origin or POST when OS refuses or cannot resolve permission on %s', async os => {
  const gate = createInstalledLocationUsageStore(); await gate.initialize();
  for (const unavailable of [false, true]) {
    const denied = async () => { if (unavailable) throw new Error('OS unavailable'); return false; };
    const deps = {
      os, permissions: {ACCESS_FINE_LOCATION: 'fine', ACCESS_COARSE_LOCATION: 'coarse'}, results: {GRANTED: 'granted'},
      checkAndroidPermission: vi.fn(denied), requestIosPermission: vi.fn(denied),
      requestAndroidPermissions: vi.fn(async () => ({fine: 'denied', coarse: 'denied'})),
      getCurrentPosition: vi.fn(async () => undefined), addLocationListener: vi.fn(), removeLocationListener: vi.fn(),
      now: () => 0, setTimer: (fn: () => void, ms: number) => setTimeout(fn, ms), clearTimer: clearTimeout,
      acquisitionDeadlineMs: 10_000, maximumPositionAgeMs: 30_000, maximumPositionAccuracyMeters: 250,
    };
    const request = vi.fn(async () => ({kind: 'auth-handoff' as const}));
    const runtime = createNativeSavedPlaceWalkingRouteRuntime({locationUsage: gate,
      storage: {getItem: async () => SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION, setItem: async () => undefined},
      origin: createNativeSavedPlaceWalkingRouteOriginPort(deps), request});
    runtime.requestRoute('10000000-0000-4000-8000-000000000241');
    for (let i=0; i<30; i++) await Promise.resolve();
    expect(deps.getCurrentPosition).not.toHaveBeenCalled();
    expect(deps.addLocationListener).not.toHaveBeenCalled();
    expect(request).not.toHaveBeenCalled();
    expect(runtime.snapshot().route.phase).not.toBe('ACQUIRING');
    runtime.dispose();
  }
});


it('requests iOS authorization only, fences loading and never starts a location source', async () => {
  native.os = 'ios';
  await requestInstalledLocationPermission(() => true);
  expect(native.request).toHaveBeenCalledOnce();
  let current = true;
  const stale = requestInstalledLocationPermission(() => current);
  current = false; await stale;
  native.os = 'android'; await requestInstalledLocationPermission(() => true);
  native.os = 'ios'; await requestInstalledLocationPermission(() => false);
  expect(native.request).toHaveBeenCalledOnce();
  expect(native.position).not.toHaveBeenCalled(); expect(native.listen).not.toHaveBeenCalled();
  expect(native.start).not.toHaveBeenCalled();
});
