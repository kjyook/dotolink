import { AppState } from 'react-native';
import {
  createNotificationEducationStore,
  type NotificationEducationStore,
} from './education-store';

let installed: NotificationEducationStore | null = null;
export function createInstalledNotificationEducationStore(): NotificationEducationStore {
  installed ??= createNotificationEducationStore({
    getItem: async (key) =>
      (await import('@react-native-async-storage/async-storage')).default.getItem(key),
    setItem: async (key, value) =>
      (await import('@react-native-async-storage/async-storage')).default.setItem(key, value),
  });
  return installed;
}

/** Keep storage recovery alive across tutorial and other app-owned presentations. */
export function mountNotificationEducationStorage(store: NotificationEducationStore): () => void {
  void store.initialize();
  // Read only AppState: a namespace import enumerates React Native's lazy legacy
  // exports and can initialize unavailable iOS modules before login.
  try {
    const subscription = AppState.addEventListener('change', (state) => {
      if (state === 'active') store.foreground();
    });
    return () => subscription.remove();
  } catch {
    // Platform unavailable: an explicit login can still retry a failed read.
    return () => {};
  }
}
