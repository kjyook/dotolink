import { beforeEach, describe, expect, it, vi } from 'vitest';

const native = vi.hoisted(() => ({
  listeners: new Set<(state: string) => void>(),
  lifecycleUnavailable: false,
  unavailableNotificationModule: vi.fn(() => {
    throw new Error('Legacy iOS notification module is unavailable');
  }),
}));
vi.mock('react-native', () => ({
  AppState: {
    addEventListener: (_event: string, listener: (state: string) => void) => {
      if (native.lifecycleUnavailable) throw new Error('AppState unavailable');
      native.listeners.add(listener);
      return { remove: () => native.listeners.delete(listener) };
    },
  },
  get PushNotificationIOS() {
    return native.unavailableNotificationModule();
  },
}));

import { createNotificationEducationStore } from './education-store';
import { mountNotificationEducationStorage } from './platform';

const emit = (state: string) => native.listeners.forEach((listener) => listener(state));
const flush = async () => {
  for (let i = 0; i < 12; ++i) await Promise.resolve();
};

beforeEach(() => {
  native.listeners.clear();
  native.lifecycleUnavailable = false;
  native.unavailableNotificationModule.mockClear();
});

describe('installed education storage lifecycle', () => {
  it('boots without touching an unavailable legacy notification module', async () => {
    const store = createNotificationEducationStore({
      getItem: vi.fn(async () => null),
      setItem: vi.fn(async () => {}),
    });
    const stop = mountNotificationEducationStorage(store);
    await flush();
    expect(store.getSnapshot()).toMatchObject({ readable: true, phase: 'ready' });
    expect(native.unavailableNotificationModule).not.toHaveBeenCalled();
    stop();
  });

  it('recovers a failed read and accepted login only when the app returns active', async () => {
    const storage = {
      getItem: vi.fn<() => Promise<string | null>>()
        .mockRejectedValueOnce(new Error('temporary storage failure'))
        .mockResolvedValue(null),
      setItem: vi.fn(async () => {}),
    };
    const store = createNotificationEducationStore(storage);
    store.acceptLogin();
    const stop = mountNotificationEducationStorage(store);
    await flush();
    expect(store.getSnapshot().phase).toBe('read-error');
    emit('background');
    await flush();
    expect(storage.getItem).toHaveBeenCalledTimes(1);
    emit('active');
    await flush();
    expect(store.getSnapshot()).toMatchObject({ marker: 'pending', readable: true, phase: 'ready' });
    expect(storage.setItem).toHaveBeenCalledTimes(1);
    stop();
  });

  it('keeps explicit login recovery when the lifecycle port is unavailable', async () => {
    native.lifecycleUnavailable = true;
    const storage = {
      getItem: vi.fn<() => Promise<string | null>>()
        .mockRejectedValueOnce(new Error('temporary storage failure'))
        .mockResolvedValue(null),
      setItem: vi.fn(async () => {}),
    };
    const store = createNotificationEducationStore(storage);
    const stop = mountNotificationEducationStorage(store);
    await flush();
    expect(store.getSnapshot().phase).toBe('read-error');
    store.acceptLogin();
    await flush();
    expect(store.getSnapshot()).toMatchObject({ marker: 'pending', readable: true });
    expect(native.listeners.size).toBe(0);
    stop();
  });

  it('removes each subscription across root remounts', async () => {
    const store = createNotificationEducationStore({
      getItem: vi.fn(async () => null),
      setItem: vi.fn(async () => {}),
    });
    const foreground = vi.spyOn(store, 'foreground');
    const firstStop = mountNotificationEducationStorage(store);
    firstStop();
    const secondStop = mountNotificationEducationStorage(store);
    expect(native.listeners.size).toBe(1);
    emit('active');
    expect(foreground).toHaveBeenCalledTimes(1);
    secondStop();
    expect(native.listeners.size).toBe(0);
    emit('active');
    expect(foreground).toHaveBeenCalledTimes(1);
    await flush();
  });
});
