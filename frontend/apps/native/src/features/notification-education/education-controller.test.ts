import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createNotificationEducationStore } from './education-store';
import {
  createNotificationEducationController,
  type EducationContext,
} from './education-controller';

const flush = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
};
const eligible: EducationContext = {
  owner: 10,
  signedOut: false,
  authenticated: true,
  sessionReady: true,
  foreground: true,
  supported: true,
  mapAvailable: true,
  reducedMotion: false,
  registration: 'not-determined',
};
async function fixture(marker: string | null = 'pending', initial: Partial<EducationContext> = {}) {
  const storage = { getItem: vi.fn(async () => marker), setItem: vi.fn(async () => {}) };
  const store = createNotificationEducationStore(storage);
  const permissions = {
    readPushPermission: vi.fn(async () => 'not-determined' as const),
    openSettings: vi.fn(async () => {}),
  };
  const enable = vi.fn();
  const model = createNotificationEducationController(store, {
    permissions,
    enable,
    now: Date.now,
  });
  let context = { ...eligible, ...initial };
  const update = (patch: Partial<EducationContext>) => {
    context = { ...context, ...patch };
    model.update(context);
  };
  model.update(context);
  model.start();
  await flush();
  return {
    storage,
    store,
    permissions,
    enable,
    model,
    update,
    id: () => model.getSnapshot().presentation!,
  };
}
describe('notification education presentation lifetime', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());
  it.each([
    { supported: false },
    { foreground: false },
    { authenticated: false },
    { sessionReady: false },
    { signedOut: true },
    { mapAvailable: false },
  ])('defers pending with %j, without consuming or prompting', async (context) => {
    const f = await fixture('pending', context);
    expect(f.id()).toBeNull();
    expect(f.store.getSnapshot().marker).toBe('pending');
    expect(f.enable).not.toHaveBeenCalled();
    expect(f.permissions.readPushPermission).not.toHaveBeenCalled();
    f.model.stop();
  });
  it('seeds a restored session once the map is eligible and persists a terminal dismissal', async () => {
    const f = await fixture(null, { mapAvailable: false });
    f.update({ foreground: false });
    f.update({ foreground: true });
    expect(f.id()).toBeNull();
    expect(f.store.getSnapshot().marker).toBe('unseen');
    f.update({ mapAvailable: true });
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({ visible: true, example: 'processing' });
    f.model.dismiss(f.id());
    f.update({ owner: 11, signedOut: true });
    f.update({ signedOut: false });
    f.store.acceptLogin();
    expect(f.id()).toBeNull();
    expect(f.store.getSnapshot().marker).toBe('consumed');
    expect(f.enable).not.toHaveBeenCalled();
    f.model.stop();
  });
  it('counts exactly 2 seconds of displayed foreground time and cancels timers on close', async () => {
    const f = await fixture();
    const id = f.id();
    vi.advanceTimersByTime(1000);
    f.update({ foreground: false, sessionReady: false });
    vi.advanceTimersByTime(5000);
    expect(f.model.getSnapshot()).toMatchObject({
      visible: false,
      example: 'processing',
      presentation: id,
    });
    f.update({ foreground: true });
    vi.advanceTimersByTime(2000);
    expect(f.model.getSnapshot().visible).toBe(false);
    f.update({ sessionReady: true });
    await flush();
    vi.advanceTimersByTime(999);
    expect(f.model.getSnapshot().example).toBe('processing');
    vi.advanceTimersByTime(1);
    expect(f.model.getSnapshot().example).toBe('completed');
    expect(f.enable).not.toHaveBeenCalled();
    f.model.dismiss(id);
    expect(vi.getTimerCount()).toBe(0);
    vi.advanceTimersByTime(10000);
    expect(f.id()).toBeNull();
    f.model.stop();
  });
  it('renders reduced motion as a static completed example without a timer or mutation', async () => {
    const f = await fixture('pending', { reducedMotion: true });
    expect(f.model.getSnapshot().example).toBe('completed');
    expect(vi.getTimerCount()).toBe(0);
    expect(f.enable).not.toHaveBeenCalled();
    f.model.stop();
  });
  it('locks the first enable synchronously, consumes once and permits explicit retry in the same presentation', async () => {
    const f = await fixture();
    const id = f.id();
    f.model.enable(id);
    f.model.enable(id);
    f.model.enable(id);
    expect(f.enable).toHaveBeenCalledTimes(1);
    expect(f.store.getSnapshot().marker).toBe('pending');
    f.update({ registration: 'registering', foreground: false, sessionReady: false });
    f.update({ registration: 'error', foreground: true, sessionReady: true });
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({ presentation: id, visible: true, busy: false });
    expect(f.enable).toHaveBeenCalledTimes(1);
    f.model.enable(id);
    expect(f.enable).toHaveBeenCalledTimes(2);
    f.update({ registration: 'registering' });
    f.permissions.readPushPermission.mockResolvedValue('authorized' as never);
    f.update({ registration: 'enabled' });
    await flush();
    f.model.enable(id);
    expect(f.enable).toHaveBeenCalledTimes(2);
    expect(f.id()).toBeNull();
    expect(f.store.getSnapshot().marker).toBe('consumed');
    f.model.dismiss(id);
    f.update({ foreground: false });
    f.update({ foreground: true });
    expect(f.id()).toBeNull();
    f.model.stop();
  });
  it('completes the explicitly requested Settings round trip without a second CTA', async () => {
    const f = await fixture();
    f.permissions.readPushPermission.mockResolvedValue('denied' as never);
    f.update({ foreground: false });
    f.update({ foreground: true });
    await flush();
    const id = f.id();
    f.model.enable(id);
    expect(f.enable).not.toHaveBeenCalled();
    f.model.openSettings(id);
    f.model.openSettings(id);
    await flush();
    expect(f.permissions.openSettings).toHaveBeenCalledTimes(1);
    expect(f.store.getSnapshot().marker).toBe('pending');
    f.update({ foreground: false });
    f.permissions.readPushPermission.mockResolvedValue('authorized' as never);
    f.update({ foreground: true });
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({ presentation: id, permission: 'authorized' });
    expect(f.enable).toHaveBeenCalledOnce();
    f.update({ registration: 'enabled' });
    await flush();
    expect(f.id()).toBeNull();
    f.model.stop();
  });
  it('closes immediately on an explicit CTA when notifications are already enabled', async () => {
    const f = await fixture('pending', { registration: 'enabled' });
    f.permissions.readPushPermission.mockResolvedValue('authorized' as never);
    f.update({ foreground: false });
    f.update({ foreground: true });
    await flush();
    expect(f.id()).not.toBeNull();
    f.model.enable(f.id());
    expect(f.id()).toBeNull();
    expect(f.store.getSnapshot().marker).toBe('consumed');
    expect(f.enable).not.toHaveBeenCalled();
    f.model.stop();
  });
  it.each(['authorized', 'provisional'] as const)(
    'requires an explicit enable when OS is %s but the app is off',
    async (permission) => {
      const f = await fixture();
      f.permissions.readPushPermission.mockResolvedValue(permission as never);
      f.update({ foreground: false });
      f.update({ foreground: true });
      await flush();
      expect(f.enable).not.toHaveBeenCalled();
      f.model.enable(f.id());
      expect(f.enable).toHaveBeenCalledTimes(1);
      f.model.stop();
    },
  );
  it.each(['denied', 'unavailable', 'error'] as const)(
    'does not enable from permission %s',
    async (permission) => {
      const f = await fixture();
      f.permissions.readPushPermission.mockResolvedValue(permission as never);
      f.update({ foreground: false });
      f.update({ foreground: true });
      await flush();
      f.model.enable(f.id());
      expect(f.enable).not.toHaveBeenCalled();
      f.model.stop();
    },
  );
  it('fences old presentation callbacks and late permission reads across owner changes', async () => {
    const f = await fixture();
    let resolve!: (value: 'not-determined') => void;
    f.permissions.readPushPermission.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes;
        }),
    );
    f.update({ foreground: false });
    f.update({ foreground: true });
    await flush();
    const oldId = f.id();
    f.update({ owner: 11 });
    await flush();
    const newId = f.id();
    expect(newId).not.toBeNull();
    expect(newId).not.toBe(oldId);
    f.model.enable(oldId);
    f.model.dismiss(oldId);
    f.model.openSettings(oldId);
    resolve('not-determined');
    await flush();
    expect(f.id()).toBe(newId);
    expect(f.store.getSnapshot().marker).toBe('pending');
    expect(f.enable).not.toHaveBeenCalled();
    f.model.stop();
    vi.advanceTimersByTime(10000);
    expect(f.id()).toBeNull();
  });
  it('pauses for higher-priority work and resumes the same step until terminal dismissal', async () => {
    const f = await fixture();
    const first = f.id();
    f.update({ mapAvailable: false });
    expect(f.model.getSnapshot()).toMatchObject({ presentation: first, visible: false });
    expect(vi.getTimerCount()).toBe(0);
    f.model.dismiss(first);
    expect(f.store.getSnapshot().marker).toBe('pending');
    f.update({ mapAvailable: true });
    await flush();
    expect(f.model.getSnapshot()).toMatchObject({ presentation: first, visible: true });
    f.model.dismiss(first);
    expect(f.store.getSnapshot().marker).toBe('consumed');
    f.model.stop();
    f.model.start();
    expect(f.id()).toBeNull();
    f.model.stop();
  });
});
