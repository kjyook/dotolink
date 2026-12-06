import { describe, expect, it, vi } from 'vitest';
import { createNotificationEducationStore, NOTIFICATION_EDUCATION_KEY } from './education-store';

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: () => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}
const flush = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve();
};

describe('installation notification education preference', () => {
  it.each([null, 'pending', 'consumed'] as const)(
    'restores only the exact marker %s',
    async (value) => {
      const storage = { getItem: vi.fn(async () => value), setItem: vi.fn(async () => {}) };
      const store = createNotificationEducationStore(storage);
      await store.initialize();
      expect(store.getSnapshot()).toEqual({
        marker: value ?? 'unseen',
        readable: true,
        phase: 'ready',
      });
      expect(storage.getItem).toHaveBeenCalledExactlyOnceWith(NOTIFICATION_EDUCATION_KEY);
      expect(storage.setItem).not.toHaveBeenCalled();
    },
  );
  it.each(['PENDING', '', '{"pending":true}'])(
    'fails closed on malformed %s without erasing it',
    async (value) => {
      const storage = { getItem: vi.fn(async () => value), setItem: vi.fn(async () => {}) };
      const store = createNotificationEducationStore(storage);
      store.acceptLogin();
      await flush();
      expect(store.getSnapshot()).toMatchObject({ readable: false, phase: 'read-error' });
      expect(storage.setItem).not.toHaveBeenCalled();
      storage.getItem.mockResolvedValue(null as never);
      store.foreground();
      await flush();
      expect(store.getSnapshot()).toMatchObject({ marker: 'pending', readable: true });
      expect(storage.setItem).toHaveBeenCalledExactlyOnceWith(
        NOTIFICATION_EDUCATION_KEY,
        'pending',
      );
    },
  );
  it.each([null, 'consumed'] as const)(
    'holds accepted login during a read and reconciles %s',
    async (value) => {
      const read = deferred<string | null>();
      const storage = { getItem: vi.fn(() => read.promise), setItem: vi.fn(async () => {}) };
      const store = createNotificationEducationStore(storage);
      const loading = store.initialize();
      store.acceptLogin();
      store.acceptLogin();
      store.foreground();
      await flush();
      expect(storage.getItem).toHaveBeenCalledTimes(1);
      read.resolve(value);
      await loading;
      await flush();
      expect(store.getSnapshot().marker).toBe(value ?? 'pending');
      expect(storage.setItem).toHaveBeenCalledTimes(value === null ? 1 : 0);
    },
  );
  it('serializes writes and cannot regress consumed after delayed pending write or read', async () => {
    const pendingWrite = deferred<void>();
    const storage = {
      getItem: vi.fn(async () => null),
      setItem: vi
        .fn()
        .mockImplementationOnce(() => pendingWrite.promise)
        .mockResolvedValue(undefined),
    };
    const store = createNotificationEducationStore(storage);
    await store.initialize();
    store.acceptLogin();
    await flush();
    const consumed = store.consume();
    store.acceptLogin();
    expect(store.getSnapshot().marker).toBe('consumed');
    expect(storage.setItem).toHaveBeenCalledTimes(1);
    pendingWrite.resolve();
    await consumed;
    expect(storage.setItem.mock.calls.map((call) => call[1])).toEqual(['pending', 'consumed']);
    expect(store.getSnapshot()).toMatchObject({ marker: 'consumed', phase: 'ready' });

    const read = deferred<string | null>();
    const restored = createNotificationEducationStore({ ...storage, getItem: () => read.promise });
    const loading = restored.initialize();
    await flush();
    await restored.consume();
    read.resolve('pending');
    await loading;
    expect(restored.getSnapshot().marker).toBe('consumed');
  });
  it('keeps process decisions on write failure without reporting persistence success', async () => {
    const storage = {
      getItem: vi.fn(async () => null),
      setItem: vi.fn(async () => {
        throw new Error();
      }),
    };
    const store = createNotificationEducationStore(storage);
    await store.initialize();
    store.acceptLogin();
    await flush();
    expect(store.getSnapshot()).toMatchObject({ marker: 'pending', phase: 'write-error' });
    await store.consume();
    store.acceptLogin();
    store.foreground();
    await flush();
    expect(store.getSnapshot()).toMatchObject({ marker: 'consumed', phase: 'write-error' });
    expect(storage.setItem).toHaveBeenCalledTimes(3);
    const restarted = createNotificationEducationStore(storage);
    await restarted.initialize();
    expect(restarted.getSnapshot().marker).toBe('unseen');
  });
  it('retries a failed read only on the next event, coalescing concurrent foreground/login signals', async () => {
    const read = deferred<string | null>();
    const storage = {
      getItem: vi
        .fn()
        .mockRejectedValueOnce(new Error())
        .mockImplementation(() => read.promise),
      setItem: vi.fn(async () => {}),
    };
    const store = createNotificationEducationStore(storage);
    await store.initialize();
    await flush();
    expect(storage.getItem).toHaveBeenCalledTimes(1);
    store.foreground();
    store.acceptLogin();
    store.foreground();
    await flush();
    expect(storage.getItem).toHaveBeenCalledTimes(2);
    read.resolve(null);
    await flush();
    expect(store.getSnapshot().marker).toBe('pending');
  });
});


it('coalesces foreground write retries, preserves consumed and suppresses after successful restart', async () => {
  let persisted = 'pending'; const retry = deferred<void>();
  const storage = {
    getItem: async () => persisted,
    setItem: vi.fn().mockRejectedValueOnce(Error('disk')).mockImplementation(async (_key: string, value: string) => {
      await retry.promise; persisted = value;
    }),
  };
  const store = createNotificationEducationStore(storage); await store.initialize();
  await store.consume();
  expect(store.getSnapshot()).toMatchObject({ marker: 'consumed', phase: 'write-error' });
  store.acceptLogin(); await flush(); expect(storage.setItem).toHaveBeenCalledTimes(1);
  store.foreground(); store.foreground(); store.foreground(); await flush();
  expect(storage.setItem).toHaveBeenCalledTimes(2);
  expect(store.getSnapshot()).toMatchObject({ marker: 'consumed', phase: 'saving' });
  retry.resolve(); await flush(); store.foreground(); await flush();
  expect(storage.setItem).toHaveBeenCalledTimes(2);
  const restarted = createNotificationEducationStore(storage); await restarted.initialize();
  restarted.acceptLogin(); expect(restarted.getSnapshot().marker).toBe('consumed');
});
