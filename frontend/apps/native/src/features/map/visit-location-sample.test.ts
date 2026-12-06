import { afterEach, describe, expect, it, vi } from 'vitest';
vi.mock('@maplibre/maplibre-react-native', () => ({ LocationManager: {} }));
vi.mock('react-native', () => ({ Platform: { OS: 'ios' } }));
vi.mock('./native-user-location-platform', () => ({
  createNativeUserLocationRuntimePort: () => {
    throw new Error('Unexpected device access');
  },
}));
import {
  createNativeVisitSampleAdapter,
  normalizeVisitSample,
  type VisitSampleDependencies,
} from './visit-location-sample';
import { createNativeWalkingRoutePermissionCoordinator } from '../auth/walking-route-permission/permission-coordinator';
import {
  NativeLocationVisitSession,
  type LocationVisitPort,
} from '../saved-place-card-detail/location-visit-controller';
const now = Date.parse('2026-10-06T01:00:00Z');
const fix = (timestamp = now, accuracy = 50) => ({
  timestamp,
  coords: { latitude: 37, longitude: 127, accuracy },
});
function setup(os = 'android') {
  let enabled = true;
  const changes = new Set<() => void>();
  let listener: ((x: unknown) => void) | null = null;
  const usage = {
    isEnabled: () => enabled,
    subscribe: (fn: () => void) => {
      changes.add(fn);
      return () => {
        changes.delete(fn);
      };
    },
  };
  const release = vi.fn();
  const lease = new AbortController();
  const permission = {
    currentPrincipalEpoch: () => 1,
    begin: vi.fn(() => ({
      signal: lease.signal,
      requestPermission: async (fn: () => Promise<boolean>) => fn(),
      canRetainIntent: () => !lease.signal.aborted,
      currentPrincipalEpoch: () => 1,
      timedOut: () => false,
      release,
    })),
  };
  const d: VisitSampleDependencies = {
    os,
    now: () => now,
    inspect: vi.fn(async () => 'granted'),
    request: vi.fn(async () => true),
    position: vi.fn(async () => fix(os === 'ios' ? now / 1000 : now)),
    listen: vi.fn((fn) => {
      listener = fn;
    }),
    remove: vi.fn((fn) => {
      if (listener === fn) listener = null;
    }),
  };
  return {
    read: createNativeVisitSampleAdapter(usage, permission, d),
    d,
    release,
    lease,
    off: () => {
      enabled = false;
      changes.forEach((fn) => fn());
    },
    listeners: () => changes.size,
    emit: (x: unknown) => listener?.(x),
  };
}
afterEach(() => vi.useRealTimers());
describe('one-shot visit fix on existing foreground permission lease', () => {
  it('cancels an unsent stamp during the actual OS prompt and requires explicit reconfirmation after foreground', async () => {
    let active = true;
    const coordinator = createNativeWalkingRoutePermissionCoordinator({
      os: 'ios',
      isActive: () => active,
      currentPrincipalEpoch: () => 7,
      session: () => ({ lineage: 1, available: true }),
    });
    coordinator.foreground(null);
    const s = setup('ios');
    let grant!: (value: boolean) => void;
    vi.mocked(s.d.inspect).mockResolvedValue('requestable');
    vi.mocked(s.d.request).mockImplementation(
      () =>
        new Promise((resolve) => {
          grant = resolve;
        }),
    );
    const acquire = createNativeVisitSampleAdapter(
      { isEnabled: () => true, subscribe: () => () => undefined },
      coordinator.port,
      s.d,
    );
    const card = '00000000-0000-4000-8000-000000000001';
    const p: LocationVisitPort = {
      currentEpoch: () => 1,
      newKey: vi.fn(async () => card),
      read: vi.fn(async () => ({
        kind: 'success' as const,
        value: {
          schemaVersion: 'pinpop-saved-place-visit-state.v2' as const,
          executionStatus: 'PENDING' as const,
          visitCount: 0,
          lastVisitedAt: null,
          nextPlannedForDate: null,
          activePlan: null,
          visitDay: '2026-10-06',
          todayRecorded: false,
          nextEligibleAt: null,
          canRequestLocationVisit: true,
        },
      })),
      request: vi.fn(async () => ({ kind: 'transport' as const })),
      acquire,
      canRetainPermissionIntent: acquire.isPermissionPromptPending,
      settings: vi.fn(),
      changed: vi.fn(),
    };
    const session = new NativeLocationVisitSession(1, p),
      record = session.forCard(card);
    record.activate(true);
    for (let i = 0; i < 8; i++) await Promise.resolve();
    const pending = record.record();
    for (let i = 0; i < 8; i++) await Promise.resolve();
    expect(s.d.request).toHaveBeenCalledOnce();
    expect(acquire.isPermissionPromptPending()).toBe(true);
    active = false;
    coordinator.appState('inactive');
    session.pause();
    expect(record.snapshot().message).toBe('권한 확인을 마친 뒤 도장을 다시 눌러 주세요.');
    grant(true);
    await pending;
    expect(s.d.position).not.toHaveBeenCalled();
    expect(p.request).not.toHaveBeenCalled();
    active = true;
    coordinator.appState('active');
    coordinator.foreground({ outcome: 'SAME', principalEpoch: 7, generation: 1 });
    record.activate(true);
    for (let i = 0; i < 8; i++) await Promise.resolve();
    expect(p.request).not.toHaveBeenCalled();
    expect(s.d.position).not.toHaveBeenCalled();
    vi.mocked(s.d.inspect).mockResolvedValue('granted');
    await record.record();
    expect(s.d.position).toHaveBeenCalledOnce();
    expect(p.request).toHaveBeenCalledOnce();
    expect(p.newKey).toHaveBeenCalledOnce();
    session.dispose();
    coordinator.dispose();
  });
  it.each(['granted', 'requestable'])(
    'acquires with the real Auth coordinator after %s, without using pending-intent retention as authority',
    async (observed) => {
      const s = setup('ios');
      const coordinator = createNativeWalkingRoutePermissionCoordinator({
        os: 'ios',
        isActive: () => true,
        currentPrincipalEpoch: () => 7,
        session: () => ({ lineage: 1, available: true }),
      });
      coordinator.foreground(null);
      vi.mocked(s.d.inspect).mockResolvedValue(observed);
      const read = createNativeVisitSampleAdapter(
        { isEnabled: () => true, subscribe: () => () => undefined },
        coordinator.port,
        s.d,
      );
      expect((await read(new AbortController().signal)).kind).toBe('success');
      expect(s.d.position).toHaveBeenCalledOnce();
      coordinator.dispose();
    },
  );
  it.each(['ios', 'android'])(
    'normalizes %s timestamps and inclusive quality boundaries',
    async (os) => {
      const s = setup(os);
      const result = await s.read(new AbortController().signal);
      expect(result).toEqual({
        kind: 'success',
        location: {
          latitude: 37,
          longitude: 127,
          accuracyMeters: 50,
          capturedAt: '2026-10-06T01:00:00.000Z',
        },
      });
      expect(s.d.remove).toHaveBeenCalledOnce();
      expect(s.release).toHaveBeenCalledOnce();
      expect(s.listeners()).toBe(0);
      expect(s.d.request).not.toHaveBeenCalled();
    },
  );
  it('blocks app OFF and denied/restricted OS without GPS or a permission request', async () => {
    const s = setup();
    s.off();
    expect(await s.read(new AbortController().signal)).toEqual({
      kind: 'failure',
      reason: 'app-off',
    });
    expect(s.d.inspect).not.toHaveBeenCalled();
    for (const observed of ['denied-settings-required', 'restricted-settings-required']) {
      const t = setup();
      vi.mocked(t.d.inspect).mockResolvedValue(observed);
      expect(await t.read(new AbortController().signal)).toEqual({
        kind: 'failure',
        reason: 'os-denied',
      });
      expect(t.d.position).not.toHaveBeenCalled();
      expect(t.d.request).not.toHaveBeenCalled();
    }
  });
  it('requests an unrequested permission once through the shared lease after explicit intent', async () => {
    const s = setup();
    vi.mocked(s.d.inspect).mockResolvedValue('requestable');
    await s.read(new AbortController().signal);
    expect(s.d.request).toHaveBeenCalledOnce();
    expect(s.d.position).toHaveBeenCalledOnce();
  });
  it('waits at most 8 seconds for a fresh accurate sample and releases every listener', async () => {
    vi.useFakeTimers();
    const s = setup();
    vi.mocked(s.d.position).mockResolvedValue(fix(now - 30001));
    const waiting = s.read(new AbortController().signal);
    await vi.advanceTimersByTimeAsync(7999);
    expect(s.d.remove).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(await waiting).toEqual({ kind: 'failure', reason: 'stale' });
    expect(s.d.remove).toHaveBeenCalledOnce();
    expect(s.listeners()).toBe(0);
    expect(s.release).toHaveBeenCalledOnce();
  });
  it.each(['background', 'app-off', 'owner'])(
    'cancels %s and ignores a late accurate fix',
    async (cause) => {
      const s = setup();
      vi.mocked(s.d.position).mockImplementation(() => new Promise(() => undefined));
      const abort = new AbortController();
      const waiting = s.read(abort.signal);
      await Promise.resolve();
      await Promise.resolve();
      if (cause === 'background') abort.abort();
      else if (cause === 'app-off') s.off();
      else s.lease.abort();
      expect(await waiting).toEqual({ kind: 'failure', reason: 'unavailable' });
      s.emit(fix());
      expect(s.d.remove).toHaveBeenCalledOnce();
      expect(s.release).toHaveBeenCalledOnce();
      expect(s.listeners()).toBe(0);
    },
  );
  it('rejects future, stale, inaccurate and nonfinite fixes independently', () => {
    expect(normalizeVisitSample(fix(now - 30000), 'android', now).kind).toBe('success');
    expect(normalizeVisitSample(fix(now + 5000), 'android', now).kind).toBe('success');
    expect(normalizeVisitSample(fix(now + 5001), 'android', now)).toEqual({
      kind: 'failure',
      reason: 'stale',
    });
    expect(normalizeVisitSample(fix(now, 50.01), 'android', now)).toEqual({
      kind: 'failure',
      reason: 'inaccurate',
    });
    expect(normalizeVisitSample(fix(NaN), 'android', now)).toEqual({
      kind: 'failure',
      reason: 'unavailable',
    });
  });
});
