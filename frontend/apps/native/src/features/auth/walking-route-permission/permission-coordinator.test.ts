import { afterEach, describe, expect, it, vi } from 'vitest';
import { createNativeWalkingRoutePermissionCoordinator } from './permission-coordinator';

function deferred<T>() {
  let resolve: (value: T) => void = () => undefined;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

function fixture(os = 'ios') {
  const context = { active: true, epoch: 7, lineage: 1, available: true };
  const native = {
    state: 'pending' as 'pending' | 'paused' | 'returned' | 'left' | 'unknown',
    nextId: 0,
    finished: [] as number[],
    begin() { return ++this.nextId; },
    snapshot() { return this.state; },
    finish(id: number) { this.finished.push(id); },
  };
  const coordinator = createNativeWalkingRoutePermissionCoordinator({
    os,
    androidLifecycle: os === 'android' ? native : null,
    isActive: () => context.active,
    currentPrincipalEpoch: () => context.available ? context.epoch : null,
    session: () => context,
    lifetimeMs: 1_000,
  });
  coordinator.foreground(null);
  const inactive = () => {
    context.active = false;
    if (os === 'android') native.state = 'paused';
    coordinator.appState('inactive');
    context.epoch++;
  };
  const active = () => {
    context.active = true;
    if (os === 'android' && native.state === 'paused') native.state = 'returned';
    coordinator.appState('active');
  };
  const same = () => coordinator.foreground({ generation: 1, outcome: 'SAME', principalEpoch: context.epoch });
  return { context, coordinator, native, inactive, active, same };
}

afterEach(() => vi.useRealTimers());

describe('Auth-owned walking-route permission handoff', () => {
  it.each(['grant-first', 'active-first', 'auth-first'])('recovers Android permission Activity background only after native return and SAME (%s)', async (order) => {
    const subject = fixture('android');
    const lease = subject.coordinator.port.begin(new AbortController().signal)!;
    const permission = deferred<boolean>();
    const result = lease.requestPermission(() => permission.promise);
    subject.inactive();
    subject.coordinator.appState('background');
    expect(lease.canRetainIntent()).toBe(true);
    expect(lease.currentPrincipalEpoch()).toBeNull();
    if (order === 'grant-first') permission.resolve(true);
    await Promise.resolve();
    expect(lease.currentPrincipalEpoch()).toBeNull();
    subject.active();
    if (order === 'active-first') permission.resolve(true);
    subject.same();
    if (order === 'auth-first') permission.resolve(true);
    await expect(result).resolves.toBe(true);
    expect(lease.currentPrincipalEpoch()).toBe(subject.context.epoch);
    lease.release();
    expect(subject.native.finished).toEqual([1]);
  });

  it.each(['left', 'unknown'])('never resumes Android %s lifecycle after late grant', async (state) => {
    const subject = fixture('android');
    const lease = subject.coordinator.port.begin(new AbortController().signal)!;
    const permission = deferred<boolean>();
    const result = lease.requestPermission(() => permission.promise);
    const rejected = expect(result).rejects.toThrow();
    subject.inactive();
    subject.native.state = state as 'left' | 'unknown';
    subject.coordinator.appState('background');
    permission.resolve(true);
    subject.active(); subject.same();
    await rejected;
    expect(lease.canRetainIntent()).toBe(false);
    expect(lease.currentPrincipalEpoch()).toBeNull();
    expect(subject.native.finished).toEqual([1]);
  });

  it('fails closed when the Android native lifecycle module is unavailable', async () => {
    const subject = fixture('android');
    const lifecycle = createNativeWalkingRoutePermissionCoordinator({
      os: 'android', isActive: () => subject.context.active,
      currentPrincipalEpoch: () => subject.context.epoch,
      session: () => subject.context,
    });
    lifecycle.foreground(null);
    const lease = lifecycle.port.begin(new AbortController().signal)!;
    await expect(lease.requestPermission(async () => true)).rejects.toThrow('unavailable');
    expect(lease.signal.aborted).toBe(true);
  });

  it.each(['grant-first', 'active-first', 'auth-first'])('waits for grant, actual active and SAME (%s)', async (order) => {
    const subject = fixture();
    const lease = subject.coordinator.port.begin(new AbortController().signal)!;
    const permission = deferred<boolean>();
    let done = false;
    const result = lease.requestPermission(() => permission.promise).then((value) => { done = true; return value; });
    subject.inactive();
    expect(lease.canRetainIntent()).toBe(true);
    expect(lease.currentPrincipalEpoch()).toBeNull();
    if (order === 'grant-first') permission.resolve(true);
    await Promise.resolve();
    expect(done).toBe(false);
    subject.active();
    if (order === 'active-first') permission.resolve(true);
    await Promise.resolve();
    expect(done).toBe(false);
    subject.same();
    if (order === 'auth-first') permission.resolve(true);
    await expect(result).resolves.toBe(true);
    expect(lease.currentPrincipalEpoch()).toBe(subject.context.epoch);
    lease.release();
    expect(lease.canRetainIntent()).toBe(false);
  });

  it.each(['background', 'principal', 'unavailable', 'abort', 'deadline', 'changed', 'null-proof'])('permanently revokes %s and ignores late grant/proof', async (reason) => {
    vi.useFakeTimers();
    const subject = fixture();
    const parent = new AbortController();
    const lease = subject.coordinator.port.begin(parent.signal)!;
    const permission = deferred<boolean>();
    const result = lease.requestPermission(() => permission.promise);
    const rejected = expect(result).rejects.toThrow();
    subject.inactive();
    if (reason === 'background') subject.coordinator.appState('background');
    if (reason === 'principal') { subject.context.lineage++; subject.coordinator.authChanged(); }
    if (reason === 'unavailable') { subject.context.available = false; subject.coordinator.authChanged(); }
    if (reason === 'abort') parent.abort();
    if (reason === 'deadline') await vi.advanceTimersByTimeAsync(1_000);
    if (reason === 'changed') { subject.active(); subject.coordinator.foreground({ generation: 1, outcome: 'CHANGED' }); }
    if (reason === 'null-proof') { subject.active(); subject.coordinator.foreground(null); }
    permission.resolve(true);
    subject.active();
    subject.same();
    await rejected;
    expect(lease.signal.aborted).toBe(true);
    expect(lease.canRetainIntent()).toBe(false);
    expect(lease.currentPrincipalEpoch()).toBeNull();
    expect(vi.getTimerCount()).toBe(0);
  });

  it('does not exempt generic inactive, a second interruption or an inactive start', async () => {
    const subject = fixture();
    const lease = subject.coordinator.port.begin(new AbortController().signal)!;
    subject.inactive();
    expect(lease.signal.aborted).toBe(true);
    expect(subject.coordinator.port.begin(new AbortController().signal)).toBeNull();
    subject.active(); subject.same();
    const next = subject.coordinator.port.begin(new AbortController().signal)!;
    const permission = deferred<boolean>();
    const result = next.requestPermission(() => permission.promise);
    const rejected = expect(result).rejects.toThrow();
    subject.inactive(); subject.active(); subject.inactive();
    permission.resolve(true);
    await rejected;
    expect(next.signal.aborted).toBe(true);
    subject.coordinator.dispose();
  });

  it('closes timers and abort subscriptions on a grant without AppState interruption', async () => {
    vi.useFakeTimers();
    const subject = fixture();
    const parent = new AbortController();
    const lease = subject.coordinator.port.begin(parent.signal)!;
    await expect(lease.requestPermission(async () => true)).resolves.toBe(true);
    lease.release();
    parent.abort();
    expect(lease.signal.aborted).toBe(false);
    expect(vi.getTimerCount()).toBe(0);
    subject.coordinator.dispose();
  });
});
