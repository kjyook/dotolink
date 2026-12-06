import type { ComponentType } from 'react';
import { TurboModuleRegistry, type TurboModule } from 'react-native';
import type { VillageCanvasProps } from './village-canvas';

let canvasModule: ComponentType<VillageCanvasProps> | null | undefined;

/**
 * Same capability check as My Home: install Skia before evaluating its module factory, and
 * fall back to the static village (null) for a binary without Skia or a failed installer.
 */
export function loadVillageCanvas(): ComponentType<VillageCanvasProps> | null {
  if (canvasModule === undefined) {
    try {
      const native = TurboModuleRegistry.get<TurboModule & { install(): boolean }>('RNSkiaModule');
      const globals = globalThis as typeof globalThis & { SkiaApi?: unknown };
      canvasModule =
        native && (globals.SkiaApi || (native.install() && globals.SkiaApi))
          ? (require('./village-canvas') as typeof import('./village-canvas')).VillageCanvas
          : null;
    } catch {
      canvasModule = null;
    }
  }
  return canvasModule;
}
