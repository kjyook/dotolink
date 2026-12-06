export const NATIVE_LOCATION_USAGE_KEY = 'pinpop.native.location-usage.v1';
export interface LocationUsageStorage {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<void>;
}
export interface LocationUsageSnapshot {
  readonly enabled: boolean;
  readonly requested: boolean;
  readonly phase: 'loading' | 'ready' | 'saving' | 'read-error' | 'write-error';
}
export type LocationUsageAvailability = 'on' | 'off' | 'unknown';
/** A closed acquisition gate while loading is not evidence of a user OFF choice. */
export function locationUsageAvailability(
  snapshot: LocationUsageSnapshot,
): LocationUsageAvailability {
  if (snapshot.phase === 'ready') return snapshot.enabled ? 'on' : 'off';
  if (!snapshot.requested && (snapshot.phase === 'saving' || snapshot.phase === 'write-error'))
    return 'off';
  return 'unknown';
}
/** Install-scoped preference. Privacy admission closes synchronously before any I/O. */
export function createNativeLocationUsageStore(storage: LocationUsageStorage) {
  let snapshot: LocationUsageSnapshot = Object.freeze({
    enabled: false,
    requested: true,
    phase: 'loading',
  });
  let generation = 0;
  let initialized = false;
  let writes: Promise<void> = Promise.resolve();
  const listeners = new Set<() => void>();
  const publish = (next: LocationUsageSnapshot) => {
    snapshot = Object.freeze(next);
    listeners.forEach((listener) => listener());
  };
  const load = async () => {
    const current = ++generation;
    publish({ ...snapshot, enabled: false, phase: 'loading' });
    // An earlier save must settle before a retry reads the authoritative value.
    await writes;
    try {
      const value = await storage.getItem(NATIVE_LOCATION_USAGE_KEY);
      if (generation !== current) return;
      if (value !== null && value !== 'enabled' && value !== 'disabled')
        throw new Error('Invalid preference');
      const enabled = value !== 'disabled';
      publish({ enabled, requested: enabled, phase: 'ready' });
    } catch {
      if (generation === current) publish({ ...snapshot, enabled: false, phase: 'read-error' });
    }
  };
  const setEnabled = (requested: boolean): Promise<void> => {
    if (snapshot.phase === 'loading') return Promise.resolve();
    if (snapshot.phase === 'saving' && snapshot.requested === requested) return writes;
    if (snapshot.phase === 'ready' && snapshot.enabled === requested) return Promise.resolve();
    const current = ++generation;
    publish({ enabled: false, requested, phase: 'saving' });
    writes = writes.then(async () => {
      try {
        await storage.setItem(NATIVE_LOCATION_USAGE_KEY, requested ? 'enabled' : 'disabled');
        if (generation === current) publish({ enabled: requested, requested, phase: 'ready' });
      } catch {
        if (generation === current) publish({ enabled: false, requested, phase: 'write-error' });
      }
    });
    return writes;
  };
  return {
    getSnapshot: () => snapshot,
    isEnabled: () => snapshot.enabled,
    getAvailability: () => locationUsageAvailability(snapshot),
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    initialize: () => {
      if (initialized) return Promise.resolve();
      initialized = true;
      return load();
    },
    load,
    setEnabled,
    retry: () => (snapshot.phase === 'read-error' ? load() : setEnabled(snapshot.requested)),
  };
}
export type NativeLocationUsageStore = ReturnType<typeof createNativeLocationUsageStore>;
