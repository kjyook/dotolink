import { describe, expect, it, vi } from 'vitest';
vi.mock('react-native', () => ({ Platform: {}, PermissionsAndroid: {} }));
vi.mock('@maplibre/maplibre-react-native', () => ({ LocationManager: {} }));
import { createNativeLocationUsageStore } from '../app-settings/location-usage-store';
import { createNativeWalkingRoutePermissionCoordinator } from '../auth/walking-route-permission/permission-coordinator';
import { createNativeSavedPlaceWalkingRouteOriginPort } from './saved-place-walking-route-origin';
import { createNativeSavedPlaceWalkingRouteRuntime } from './saved-place-walking-route-runtime';
import { SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION } from '@pinpop/shared/saved-place-walking-route';

const flush = async () => {
  for (let i = 0; i < 30; i++) await Promise.resolve();
};
const deferred = <T>() => {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
};

describe('location OFF + production origin + Auth permission lease composition', () => {
  it.each([
    ['ios', 'permission-pending'],
    ['ios', 'auth-proof-pending'],
    ['android', 'permission-pending'],
    ['android', 'auth-proof-pending'],
  ])('keeps %s OFF after a late SAME foreground proof (%s)', async (os, offPhase) => {
    const store = createNativeLocationUsageStore({
      getItem: async () => null,
      setItem: async () => undefined,
    });
    await store.initialize();
    const context = { active: true, epoch: 7, lineage: 1, available: true };
    const native = {
      state: 'pending' as 'pending' | 'paused' | 'returned',
      begin: () => 1,
      snapshot: () => native.state,
      finish: vi.fn(),
    };
    const coordinator = createNativeWalkingRoutePermissionCoordinator({
      os,
      androidLifecycle: os === 'android' ? native : null,
      isActive: () => context.active,
      currentPrincipalEpoch: () => context.epoch,
      session: () => context,
    });
    coordinator.foreground(null);
    const permission = deferred<boolean>();
    const position = vi.fn(async () => undefined);
    const listener = vi.fn();
    const prompt = vi.fn(() => permission.promise);
    const origin = createNativeSavedPlaceWalkingRouteOriginPort({
      os,
      permissions: { ACCESS_FINE_LOCATION: 'fine', ACCESS_COARSE_LOCATION: 'coarse' },
      results: { GRANTED: 'granted' },
      checkAndroidPermission: async () => false,
      requestAndroidPermissions: async () => {
        const granted = await prompt();
        return { fine: granted ? 'granted' : 'denied', coarse: granted ? 'granted' : 'denied' };
      },
      requestIosPermission: prompt,
      getCurrentPosition: position,
      addLocationListener: listener,
      removeLocationListener: vi.fn(),
      now: () => 0,
      setTimer: setTimeout,
      clearTimer: clearTimeout,
      acquisitionDeadlineMs: 1000,
      maximumPositionAgeMs: 1000,
      maximumPositionAccuracyMeters: 100,
    });
    const request = vi.fn(async () => ({ kind: 'auth-handoff' as const }));
    const runtime = createNativeSavedPlaceWalkingRouteRuntime({
      locationUsage: store,
      permission: () => coordinator.port,
      currentPrincipalEpoch: coordinator.port.currentPrincipalEpoch,
      storage: {
        getItem: async () => SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
        setItem: async () => undefined,
      },
      origin,
      request,
    });
    try {
      runtime.requestRoute('10000000-0000-4000-8000-000000000241');
      await flush();
      expect(prompt).toHaveBeenCalledOnce();
      context.active = false;
      native.state = 'paused';
      coordinator.appState('inactive');
      context.epoch++;
      runtime.contextChanged();
      expect(runtime.snapshot().route.phase).toBe('ACQUIRING');
      if (offPhase === 'auth-proof-pending') {
        permission.resolve(true);
        await flush();
        expect(position).not.toHaveBeenCalled();
      }
      const off = store.setEnabled(false);
      expect(runtime.snapshot().route.phase).toBe('IDLE');
      context.active = true;
      native.state = 'returned';
      coordinator.appState('active');
      coordinator.foreground({ generation: 1, outcome: 'SAME', principalEpoch: context.epoch });
      runtime.contextChanged();
      permission.resolve(true);
      await off;
      await flush();
      expect(position).not.toHaveBeenCalled();
      expect(listener).not.toHaveBeenCalled();
      expect(request).not.toHaveBeenCalled();
      expect(runtime.snapshot().route.phase).toBe('IDLE');
      expect(store.isEnabled()).toBe(false);
      await store.setEnabled(true);
      runtime.contextChanged();
      await flush();
      expect(position).not.toHaveBeenCalled();
      expect(request).not.toHaveBeenCalled();
      if (os === 'android') expect(native.finish).toHaveBeenCalledWith(1);
    } finally {
      runtime.dispose();
      coordinator.dispose();
    }
  });
});
