import { describe, expect, it, vi } from 'vitest';
import { createNativeLocationUsageStore } from '../app-settings/location-usage-store';
import {
  NativeUserLocationSession,
  type NativeUserLocationRuntimePort,
} from './native-user-location-session';
import { createNativeSavedPlaceWalkingRouteRuntime } from './saved-place-walking-route-runtime';
import { SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION } from '@pinpop/shared/saved-place-walking-route';
const flush = async () => {
  for (let i = 0; i < 20; i++) await Promise.resolve();
};
const deferred = <T>() => {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((yes) => {
    resolve = yes;
  });
  return { promise, resolve };
};
const context = { entryEpoch: 1, principalEpoch: 7, foreground: true, mounted: true };
async function setup(overrides: Partial<NativeUserLocationRuntimePort> = {}) {
  const store = createNativeLocationUsageStore({
    getItem: async () => null,
    setItem: async () => undefined,
  });
  await store.initialize();
  let fix: (() => void) | null = null;
  const stop = vi.fn();
  const port: NativeUserLocationRuntimePort = {
    readRationaleAcknowledgment: vi.fn(async () => true),
    inspectPermissionForAction: vi.fn(async () => 'granted' as const),
    inspectPermission: vi.fn(async () => 'granted' as const),
    requestPermission: vi.fn(async () => 'granted' as const),
    inspectPermissionAfterSettings: vi.fn(async () => 'granted' as const),
    openSettings: vi.fn(async () => undefined),
    hasCurrentFix: vi.fn(async () => false),
    observeFix: vi.fn((listener) => {
      fix = listener;
      return stop;
    }),
    ...overrides,
  };
  const session = new NativeUserLocationSession(port);
  session.setUsageEnabled(false);
  session.setUsageEnabled(store.isEnabled());
  session.setContext(context);
  store.subscribe(() => session.setUsageEnabled(store.isEnabled()));
  const origin = {
    acquire: vi.fn(
      async () =>
        ({ kind: 'success', position: { longitude: 126.978, latitude: 37.5665 } }) as const,
    ),
  }; // fixed non-user synthetic fixture
  const request = vi.fn(async () => ({ kind: 'auth-handoff' }) as const);
  const runtime = createNativeSavedPlaceWalkingRouteRuntime({
    locationUsage: store,
    storage: {
      getItem: async () => SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_VERSION,
      setItem: async () => undefined,
    },
    origin,
    request,
  });
  return { store, session, port, stop, emitFix: () => fix?.(), runtime, origin, request };
}
describe('production preference + map session + walking route privacy composition', () => {
  it('entry, ON and foreground do not acquire a fix; an explicit location action does', async () => {
    const s = await setup();
    await flush();
    expect(s.port.observeFix).not.toHaveBeenCalled();
    expect(s.port.hasCurrentFix).not.toHaveBeenCalled();
    await s.store.setEnabled(false);
    await s.store.setEnabled(true);
    s.session.setContext({ ...context, foreground: false });
    s.session.setContext(context);
    await flush();
    expect(s.port.observeFix).not.toHaveBeenCalled();
    expect(s.port.requestPermission).not.toHaveBeenCalled();
    expect(s.origin.acquire).not.toHaveBeenCalled();
    expect(s.request).not.toHaveBeenCalled();
    s.session.activateLocationControl();
    await flush();
    expect(s.port.observeFix).toHaveBeenCalledOnce();
    s.session.dispose();
    s.runtime.dispose();
  });
  it('requires a fresh location tap after an ordinary foreground or settings-screen return', async () => {
    const s = await setup();
    s.session.activateLocationControl();
    await flush();
    expect(s.port.hasCurrentFix).toHaveBeenCalledOnce();
    s.session.setContext({ ...context, foreground: false });
    s.session.setContext(context);
    await flush();
    expect(s.port.hasCurrentFix).toHaveBeenCalledOnce();
    expect(s.session.getSnapshot().shouldMountUserLocation).toBe(false);
    s.session.activateLocationControl();
    await flush();
    expect(s.port.hasCurrentFix).toHaveBeenCalledTimes(2);
    s.session.setContext({ ...context, mounted: false });
    s.session.setContext(context);
    await flush();
    expect(s.port.hasCurrentFix).toHaveBeenCalledTimes(2);
    expect(s.port.observeFix).toHaveBeenCalledTimes(2);
    expect(s.session.getSnapshot().shouldMountUserLocation).toBe(false);
    s.session.activateLocationControl();
    await flush();
    expect(s.port.hasCurrentFix).toHaveBeenCalledTimes(3);
    s.session.dispose();
    s.runtime.dispose();
  });
  it('retains an explicit OS permission round trip, then requires a fresh tap on later foreground return', async () => {
    const permission = deferred<'granted'>();
    const s = await setup({
      actionPermissionUsesOsRequest: true,
      inspectPermissionForAction: vi.fn(() => permission.promise),
    });
    s.session.activateLocationControl();
    await flush();
    s.session.setContext({ ...context, foreground: false });
    permission.resolve('granted');
    await flush();
    expect(s.port.hasCurrentFix).not.toHaveBeenCalled();
    s.session.setContext(context);
    await flush();
    expect(s.port.hasCurrentFix).toHaveBeenCalledOnce();
    s.session.setContext({ ...context, foreground: false });
    s.session.setContext(context);
    await flush();
    expect(s.port.hasCurrentFix).toHaveBeenCalledOnce();
    s.session.dispose();
    s.runtime.dispose();
  });
  it('OFF synchronously stops observation, clears camera intent and rejects stale fix callbacks', async () => {
    const s = await setup();
    await flush();
    s.session.activateLocationControl();
    await flush();
    s.emitFix();
    expect(s.session.getSnapshot().shouldRenderSquirrel).toBe(true);
    const focus = s.session.getSnapshot().focusRequestId;
    const off = s.store.setEnabled(false);
    expect(s.stop).toHaveBeenCalledOnce();
    expect(s.session.isFocusRequestCurrent(focus)).toBe(false);
    s.emitFix();
    expect(s.session.getSnapshot()).toMatchObject({
      shouldMountUserLocation: false,
      shouldRenderSquirrel: false,
    });
    await off;
    s.session.dispose();
    s.runtime.dispose();
  });
  it('late OS permission cannot start a fix after OFF', async () => {
    const s = await setup();
    const permission = deferred<'granted'>();
    vi.mocked(s.port.inspectPermissionForAction!).mockReturnValueOnce(permission.promise);
    s.session.activateLocationControl();
    await flush();
    await s.store.setEnabled(false);
    permission.resolve('granted');
    await flush();
    expect(s.port.observeFix).not.toHaveBeenCalled();
    expect(s.port.hasCurrentFix).not.toHaveBeenCalled();
    expect(s.session.getSnapshot().shouldMountUserLocation).toBe(false);
    s.session.dispose();
    s.runtime.dispose();
  });
  it('OFF clears a pending origin and rejects its late completion before any route POST', async () => {
    const s = await setup();
    const origin = deferred<{
      kind: 'success';
      position: { longitude: number; latitude: number };
    }>();
    vi.mocked(s.origin.acquire).mockReturnValueOnce(origin.promise as any);
    s.runtime.requestRoute('10000000-0000-4000-8000-000000000241');
    await flush();
    expect(s.runtime.snapshot().route.phase).toBe('ACQUIRING');
    const off = s.store.setEnabled(false);
    expect(s.runtime.snapshot().route.phase).toBe('IDLE');
    origin.resolve({ kind: 'success', position: { longitude: 126.978, latitude: 37.5665 } });
    await off;
    await flush();
    expect(s.request).not.toHaveBeenCalled();
    s.runtime.requestRoute('10000000-0000-4000-8000-000000000241');
    s.runtime.retry();
    s.runtime.confirmDisclosure();
    await flush();
    expect(s.origin.acquire).toHaveBeenCalledOnce();
    s.session.dispose();
    s.runtime.dispose();
  });
  it('clears an in-flight route response and an OFF choice survives principal changes', async () => {
    const s = await setup();
    const response = deferred<{ kind: 'auth-handoff' }>();
    s.request.mockReturnValueOnce(response.promise);
    s.runtime.requestRoute('10000000-0000-4000-8000-000000000241');
    await flush();
    expect(s.request).toHaveBeenCalledOnce();
    await s.store.setEnabled(false);
    response.resolve({ kind: 'auth-handoff' });
    s.session.setContext({ ...context, principalEpoch: 99 });
    await flush();
    expect(s.runtime.snapshot().route.phase).toBe('IDLE');
    expect(s.store.isEnabled()).toBe(false);
    expect(s.session.getSnapshot().shouldMountUserLocation).toBe(false);
    s.session.dispose();
    s.runtime.dispose();
  });
});
