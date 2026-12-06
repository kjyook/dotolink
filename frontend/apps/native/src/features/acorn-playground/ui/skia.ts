import { TurboModuleRegistry, type TurboModule } from 'react-native';

let available: boolean | undefined;

/**
 * Same capability check as the village and My Home: install Skia before evaluating any module
 * that imports it, and report false for a binary without Skia or a failed installer.
 */
export function skiaAvailable(): boolean {
  if (available === undefined) {
    try {
      const native = TurboModuleRegistry.get<TurboModule & { install(): boolean }>('RNSkiaModule');
      const globals = globalThis as typeof globalThis & { SkiaApi?: unknown };
      available = !!native && !!(globals.SkiaApi || (native.install() && globals.SkiaApi));
    } catch {
      available = false;
    }
  }
  return available;
}
