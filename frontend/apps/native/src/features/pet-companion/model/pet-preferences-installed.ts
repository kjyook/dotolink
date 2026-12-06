import AsyncStorage from '@react-native-async-storage/async-storage';

import { createPetPreferencesStore, type PetPreferencesStore } from './pet-preferences';

let installed: PetPreferencesStore | null = null;

/** One store per app process so the pet overlay and the settings switch share the same value. */
export function installedPetPreferencesStore(): PetPreferencesStore {
  installed ??= createPetPreferencesStore({
    getItem: (key) => AsyncStorage.getItem(key),
    setItem: (key, value) => AsyncStorage.setItem(key, value),
  });
  return installed;
}
