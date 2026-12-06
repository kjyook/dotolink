import { describe, expect, it, vi } from 'vitest';
import {
  createNativeLocationRationaleStore,
  NATIVE_LOCATION_RATIONALE_KEY,
  NATIVE_LOCATION_RATIONALE_VALUE,
} from './native-location-rationale';
describe('location UI acknowledgment', () => {
  it('persists only the exact UI marker and recognizes it after a new runtime', async () => {
    const data = new Map<string, string>();
    const storage = {
      getItem: vi.fn(async (key: string) => data.get(key) ?? null),
      setItem: vi.fn(async (key: string, value: string) => {
        data.set(key, value);
      }),
    };
    const first = createNativeLocationRationaleStore(async () => storage);
    expect(await first.read()).toBe(false);
    expect(await first.remember()).toBe(true);
    expect(storage.setItem).toHaveBeenCalledExactlyOnceWith(
      'pinpop.map-home.location-rationale.v1',
      'acknowledged',
    );
    expect(await createNativeLocationRationaleStore(async () => storage).read()).toBe(true);
    expect([...data]).toEqual([[NATIVE_LOCATION_RATIONALE_KEY, NATIVE_LOCATION_RATIONALE_VALUE]]);
  });
  it('fails closed on storage/load failure and ignores other values', async () => {
    const failing = createNativeLocationRationaleStore(async () => {
      throw Error('private');
    });
    expect(await failing.read()).toBe(false);
    expect(await failing.remember()).toBe(false);
    const invalid = createNativeLocationRationaleStore(async () => ({
      getItem: async () => 'granted',
      setItem: async () => {
        throw Error('private');
      },
    }));
    expect(await invalid.read()).toBe(false);
    expect(await invalid.remember()).toBe(false);
  });
});
