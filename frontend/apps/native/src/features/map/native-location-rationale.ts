/** UI explanation acknowledgment only; this is never permission authority. */
export const NATIVE_LOCATION_RATIONALE_KEY = 'pinpop.map-home.location-rationale.v1';
export const NATIVE_LOCATION_RATIONALE_VALUE = 'acknowledged';

interface RationaleStorage {
  readonly getItem: (key: string) => Promise<string | null>;
  readonly setItem: (key: string, value: string) => Promise<void>;
}

export interface NativeLocationRationaleStore {
  readonly read: () => Promise<boolean>;
  readonly remember: () => Promise<boolean>;
}

export function createNativeLocationRationaleStore(
  load: () => Promise<RationaleStorage> = async () =>
    (await import('@react-native-async-storage/async-storage')).default,
): NativeLocationRationaleStore {
  return {
    read: async () => {
      try {
        return (
          (await (await load()).getItem(NATIVE_LOCATION_RATIONALE_KEY)) ===
          NATIVE_LOCATION_RATIONALE_VALUE
        );
      } catch {
        return false;
      }
    },
    remember: async () => {
      try {
        await (
          await load()
        ).setItem(NATIVE_LOCATION_RATIONALE_KEY, NATIVE_LOCATION_RATIONALE_VALUE);
        return true;
      } catch {
        return false;
      }
    },
  };
}
