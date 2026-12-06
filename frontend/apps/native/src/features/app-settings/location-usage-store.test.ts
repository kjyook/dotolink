import { describe, expect, it, vi } from 'vitest';
import { createNativeLocationUsageStore, NATIVE_LOCATION_USAGE_KEY } from './location-usage-store';
const deferred = <T>() => {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
};
const flush = async () => {
  for (let i = 0; i < 15; i++) await Promise.resolve();
};
const memory = (value: string | null = null) => ({
  getItem: vi.fn(async () => value),
  setItem: vi.fn(async (_key: string, next: string) => {
    value = next;
  }),
});
describe('install-scoped location privacy admission', () => {
  it('distinguishes unknown admission from a confirmed OFF including write failures', async () => {
    const storage = memory('disabled');
    const store = createNativeLocationUsageStore(storage);
    expect(store.getAvailability()).toBe('unknown');
    await store.initialize();
    expect(store.getAvailability()).toBe('off');
    const write = deferred<void>();
    storage.setItem.mockImplementationOnce(() => write.promise);
    const on = store.setEnabled(true);
    expect(store.isEnabled()).toBe(false);
    expect(store.getAvailability()).toBe('unknown');
    write.reject(Error('disk'));
    await on;
    expect(store.getAvailability()).toBe('unknown');
    storage.setItem.mockRejectedValueOnce(Error('disk'));
    const off = store.setEnabled(false);
    expect(store.getAvailability()).toBe('off');
    await off;
    expect(store.getAvailability()).toBe('off');
    storage.getItem.mockRejectedValueOnce(Error('disk'));
    const load = store.load();
    expect(store.getAvailability()).toBe('unknown');
    await load;
    expect(store.getAvailability()).toBe('unknown');
  });
  it.each([null, 'enabled', 'disabled'])(
    'blocks while loading, then restores %s',
    async (value) => {
      const read = deferred<string | null>();
      const storage = memory();
      storage.getItem.mockImplementation(() => read.promise);
      const store = createNativeLocationUsageStore(storage);
      const loading = store.initialize();
      expect(store.isEnabled()).toBe(false);
      read.resolve(value);
      await loading;
      expect(store.isEnabled()).toBe(value !== 'disabled');
      expect(storage.getItem).toHaveBeenCalledWith(NATIVE_LOCATION_USAGE_KEY);
    },
  );
  it.each(['invalid', 'rejection'])(
    'fails closed for %s and recovers only after a valid read',
    async (failure) => {
      const storage = memory('invalid');
      if (failure === 'rejection') storage.getItem.mockRejectedValueOnce(Error('read'));
      const store = createNativeLocationUsageStore(storage);
      await store.initialize();
      expect(store.getSnapshot()).toMatchObject({ enabled: false, phase: 'read-error' });
      storage.getItem.mockResolvedValueOnce('disabled');
      await store.retry();
      expect(store.getSnapshot()).toMatchObject({ enabled: false, phase: 'ready' });
    },
  );
  it('notifies admission synchronously before the OFF write starts and remains OFF after write failure', async () => {
    const storage = memory();
    const store = createNativeLocationUsageStore(storage);
    await store.initialize();
    const gate = vi.fn(() => expect(store.isEnabled()).toBe(false));
    store.subscribe(gate);
    storage.setItem.mockRejectedValueOnce(Error('disk'));
    const off = store.setEnabled(false);
    expect(gate).toHaveBeenCalledOnce();
    expect(storage.setItem).not.toHaveBeenCalled();
    await off;
    expect(store.getSnapshot()).toMatchObject({
      enabled: false,
      requested: false,
      phase: 'write-error',
    });
    await store.initialize();
    expect(store.isEnabled()).toBe(false); // root remount cannot erase a failed OFF choice
    await store.retry();
    expect(store.getSnapshot().phase).toBe('ready');
  });
  it('opens ON only after its own write succeeds and serializes OFF behind a pending ON', async () => {
    const storage = memory('disabled');
    const write = deferred<void>();
    storage.setItem.mockImplementationOnce(() => write.promise);
    const store = createNativeLocationUsageStore(storage);
    await store.initialize();
    const on = store.setEnabled(true);
    await flush();
    expect(store.isEnabled()).toBe(false);
    const off = store.setEnabled(false);
    write.resolve();
    await on;
    await off;
    expect(store.isEnabled()).toBe(false);
    expect(storage.setItem.mock.calls.map((call) => call[1])).toEqual(['enabled', 'disabled']);
    await store.setEnabled(true);
    expect(store.isEnabled()).toBe(true);
  });
  it('blocks a failed ON, avoids duplicate writes and preserves OFF after process restart', async () => {
    const storage = memory('disabled');
    const store = createNativeLocationUsageStore(storage);
    await store.initialize();
    storage.setItem.mockRejectedValueOnce(Error('disk'));
    await store.setEnabled(true);
    expect(store.isEnabled()).toBe(false);
    const off = store.setEnabled(false);
    const duplicate = store.setEnabled(false);
    await off;
    await duplicate;
    expect(storage.setItem).toHaveBeenCalledTimes(2);
    const restarted = createNativeLocationUsageStore(storage);
    await restarted.initialize();
    expect(restarted.isEnabled()).toBe(false);
    expect(storage.setItem.mock.calls.every((call) => call[0] === NATIVE_LOCATION_USAGE_KEY)).toBe(
      true,
    );
  });
});
