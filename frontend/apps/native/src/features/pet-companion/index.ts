/**
 * Public entry for the squirrel pet companion (`squirrel-pet-companion`). App composes these; other
 * features must not import pet internals.
 */
export {
  PetCompanionHost,
  type PetCompanionHostProps,
  type PetScheduleSeed,
  type PetSeedEvent,
} from './ui/pet-companion-host';
export { PetSettingsSwitch } from './ui/pet-settings-switch';
export { createPetDataPort, type PetDataAdapterDependencies, type PetLibraryRequestQuery } from './model/pet-data-adapter';
export type { PetCoordinate, PetDataPort } from './model/pet-data-port';
export type { PetAiPort, PetAiRequest, PetAiWire } from './model/pet-ai';
export type { PetExtractionRowView } from './model/pet-cards';
export { installedPetPreferencesStore } from './model/pet-preferences-installed';

/**
 * Native build flag (R1): only the exact value `1` enables the pet. A flag-on build never shows the
 * map-home selection banner (R5), even when the user turned the pet off in settings.
 */
export function petCompanionEnabled(value = process.env.EXPO_PUBLIC_PINPOP_PET_ENABLED): boolean {
  return value === '1';
}
