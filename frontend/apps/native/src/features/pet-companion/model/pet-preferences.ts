/**
 * Device-local pet preferences (R6). Only display settings live here: no account, question, result,
 * coordinate or owner data. Unreadable or corrupt values fall back to defaults for the session.
 */
export const PET_PREFERENCES_KEY = 'pinpop.pet.preferences.v1';

export type PetSize = 'small' | 'medium' | 'large';
export const PET_SIZE_SCALE: Readonly<Record<PetSize, number>> = { small: 0.82, medium: 1, large: 1.2 };
export const PET_SIZE_LABEL: Readonly<Record<PetSize, string>> = { small: '작게', medium: '보통', large: '크게' };

export type PetPosition = Readonly<{ x: number; y: number }>;

export type PetPreferences = Readonly<{
  enabled: boolean;
  hidden: boolean;
  /** KST `YYYY-MM-DD`: "오늘은 쉬게 하기" keeps the pet hidden until this date starts. */
  restUntil: string | null;
  size: PetSize;
  showTrace: boolean;
  /** Ratio inside the safe area, both 0…1. */
  position: PetPosition | null;
}>;

export const DEFAULT_PET_PREFERENCES: PetPreferences = Object.freeze({
  enabled: true,
  hidden: false,
  restUntil: null,
  size: 'medium',
  showTrace: true,
  position: null,
});

export type PetPreferencesSnapshot = Readonly<{
  loaded: boolean;
  value: PetPreferences;
  persistFailed: boolean;
}>;

export interface PetPreferenceStorage {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<void>;
}

const ratio = (value: unknown): number | null =>
  typeof value === 'number' && Number.isFinite(value) && value >= 0 && value <= 1 ? value : null;
const DATE = /^\d{4}-\d{2}-\d{2}$/;

export function parsePetPreferences(raw: string | null): PetPreferences {
  if (raw === null) return DEFAULT_PET_PREFERENCES;
  try {
    const value = JSON.parse(raw) as Record<string, unknown>;
    if (value === null || typeof value !== 'object') return DEFAULT_PET_PREFERENCES;
    const position = value.position as Record<string, unknown> | null | undefined;
    const x = ratio(position?.x);
    const y = ratio(position?.y);
    return Object.freeze({
      enabled: typeof value.enabled === 'boolean' ? value.enabled : DEFAULT_PET_PREFERENCES.enabled,
      hidden: typeof value.hidden === 'boolean' ? value.hidden : DEFAULT_PET_PREFERENCES.hidden,
      restUntil: typeof value.restUntil === 'string' && DATE.test(value.restUntil) ? value.restUntil : null,
      size: value.size === 'small' || value.size === 'medium' || value.size === 'large' ? value.size : 'medium',
      showTrace: typeof value.showTrace === 'boolean' ? value.showTrace : DEFAULT_PET_PREFERENCES.showTrace,
      position: x !== null && y !== null ? Object.freeze({ x, y }) : null,
    });
  } catch {
    return DEFAULT_PET_PREFERENCES;
  }
}

export interface PetPreferencesStore {
  readonly subscribe: (listener: () => void) => () => void;
  readonly getSnapshot: () => PetPreferencesSnapshot;
  readonly update: (patch: Partial<PetPreferences>) => void;
  readonly load: () => Promise<void>;
}

export function createPetPreferencesStore(storage: PetPreferenceStorage): PetPreferencesStore {
  let snapshot: PetPreferencesSnapshot = { loaded: false, value: DEFAULT_PET_PREFERENCES, persistFailed: false };
  let loading: Promise<void> | null = null;
  const listeners = new Set<() => void>();
  const publish = (next: PetPreferencesSnapshot) => {
    snapshot = next;
    listeners.forEach((listener) => listener());
  };
  return {
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: () => snapshot,
    update(patch) {
      const value = Object.freeze({ ...snapshot.value, ...patch });
      publish({ loaded: true, value, persistFailed: snapshot.persistFailed });
      storage.setItem(PET_PREFERENCES_KEY, JSON.stringify(value)).then(
        () => { if (snapshot.value === value && snapshot.persistFailed) publish({ ...snapshot, persistFailed: false }); },
        () => { if (snapshot.value === value) publish({ ...snapshot, persistFailed: true }); },
      );
    },
    load() {
      loading ??= storage.getItem(PET_PREFERENCES_KEY).then(
        (raw) => { if (!snapshot.loaded) publish({ loaded: true, value: parsePetPreferences(raw), persistFailed: false }); },
        () => { if (!snapshot.loaded) publish({ loaded: true, value: DEFAULT_PET_PREFERENCES, persistFailed: false }); },
      );
      return loading;
    },
  };
}

/** Effective hidden state: explicit hide, or resting until `restUntil` (KST date). */
export function petResting(preferences: PetPreferences, todayKst: string): boolean {
  return preferences.restUntil !== null && todayKst < preferences.restUntil;
}
