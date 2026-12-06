export const NOTIFICATION_EDUCATION_KEY = 'pinpop.native.push-education.v1';

export interface EducationStorage {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<void>;
}
export type EducationMarker = 'unseen' | 'pending' | 'consumed';
export interface EducationStorageSnapshot {
  readonly marker: EducationMarker;
  readonly readable: boolean;
  readonly phase: 'loading' | 'ready' | 'saving' | 'read-error' | 'write-error';
}
const rank = { unseen: 0, pending: 1, consumed: 2 };

/** Installation preference only. Neither an account identity nor a permission grant. */
export function createNotificationEducationStore(storage: EducationStorage) {
  let snapshot: EducationStorageSnapshot = Object.freeze({
    marker: 'unseen',
    readable: false,
    phase: 'loading',
  });
  let acceptedWhileUnreadable = false;
  let initialized = false;
  let reading: Promise<void> | null = null;
  let writing: Promise<void> = Promise.resolve();
  let writeRevision = 0;
  const listeners = new Set<() => void>();
  const publish = (patch: Partial<EducationStorageSnapshot>) => {
    snapshot = Object.freeze({ ...snapshot, ...patch });
    listeners.forEach((listener) => listener());
  };
  const save = (marker: Exclude<EducationMarker, 'unseen'>) => {
    const revision = ++writeRevision;
    writing = writing.then(async () => {
      try {
        await storage.setItem(NOTIFICATION_EDUCATION_KEY, marker);
        if (revision === writeRevision) publish({ phase: 'ready' });
      } catch {
        if (revision === writeRevision) publish({ phase: 'write-error' });
      }
    });
    // Queue first: publishing pending may synchronously claim the presentation and
    // enqueue consumed. Its write must remain last.
    const result = writing;
    publish({ marker, phase: 'saving' });
    return result;
  };
  const load = (): Promise<void> => {
    if (reading) return reading;
    initialized = true;
    publish({ readable: false, phase: 'loading' });
    reading = (async () => {
      await writing;
      try {
        const value = await storage.getItem(NOTIFICATION_EDUCATION_KEY);
        if (value !== null && value !== 'pending' && value !== 'consumed')
          throw new Error('Invalid education preference');
        const persisted = value ?? 'unseen';
        const marker = rank[persisted] > rank[snapshot.marker] ? persisted : snapshot.marker;
        publish({ marker, readable: true, phase: 'ready' });
        if (marker === 'unseen' && acceptedWhileUnreadable) void save('pending');
        acceptedWhileUnreadable = false;
      } catch {
        publish({ readable: false, phase: 'read-error' });
      }
    })().finally(() => {
      reading = null;
    });
    return reading;
  };
  return {
    getSnapshot: () => snapshot,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    initialize: () => (initialized ? (reading ?? Promise.resolve()) : load()),
    /** Called once by the already-accepted auth router, never by authenticated render. */
    acceptLogin: () => {
      if (snapshot.marker === 'consumed') return;
      if (!snapshot.readable) {
        acceptedWhileUnreadable = true;
        if (!initialized || snapshot.phase === 'read-error') void load();
      } else if (snapshot.marker === 'unseen') void save('pending');
    },
    foreground: () => {
      if (snapshot.phase === 'read-error') void load();
      else if (snapshot.phase === 'write-error' && snapshot.marker !== 'unseen')
        void save(snapshot.marker);
    },
    consume: () => {
      if (snapshot.marker === 'consumed') return writing;
      acceptedWhileUnreadable = false;
      return save('consumed');
    },
  };
}
export type NotificationEducationStore = ReturnType<typeof createNotificationEducationStore>;
