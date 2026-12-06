import type {
  LineLayerSpecification,
  SymbolLayerSpecification,
} from '@maplibre/maplibre-react-native';
import { MAP_BASEMAP_ATTEMPT_TIMEOUT_MS } from '@pinpop/shared';

import footprintImage from '../../../assets/walking-route/walking-footprints.png';
import type {
  NativeAssetSourceResolver,
  NativeUserApprovedThemeImageEntry,
} from './native-user-approved-theme-assets';
import { createNativeUserLocationImageRegistrationGate } from './native-user-location-asset';

export const NATIVE_WALKING_ROUTE_PATTERN_ID = 'pinpop-walking-route-footprints';

export const NATIVE_WALKING_ROUTE_GROUND_PAINT: LineLayerSpecification['paint'] = {
  'line-color': '#CFB897',
  'line-opacity': 1,
  'line-width': ['interpolate', ['linear'], ['zoom'], 10, 8, 16, 14],
};

// Rigid icons preserve the paw shape at bends and never stretch into end caps.
export const NATIVE_WALKING_ROUTE_FOOTPRINT_LAYOUT: SymbolLayerSpecification['layout'] = {
  'symbol-placement': 'line',
  'symbol-spacing': ['interpolate', ['linear'], ['zoom'], 10, 16, 16, 32],
  'icon-image': NATIVE_WALKING_ROUTE_PATTERN_ID,
  'icon-size': ['interpolate', ['linear'], ['zoom'], 10, 0.5, 16, 1],
  'icon-rotation-alignment': 'map',
  'icon-pitch-alignment': 'viewport',
  'icon-keep-upright': false,
  'icon-allow-overlap': true,
  'icon-ignore-placement': true,
};

export const NATIVE_WALKING_ROUTE_FOOTPRINT_PAINT: SymbolLayerSpecification['paint'] = {
  'icon-opacity': 1,
};

export function createNativeWalkingRoutePatternImages(
  resolve: NativeAssetSourceResolver,
  imageId = NATIVE_WALKING_ROUTE_PATTERN_ID,
): Readonly<Record<string, NativeUserApprovedThemeImageEntry>> {
  try {
    const source = resolve(footprintImage);
    if (typeof source?.uri !== 'string' || source.uri.length === 0) return {};
    return {
      [imageId]: {
        source: { uri: source.uri, width: 32, height: 32, scale: 2 },
        sdf: false,
      },
    };
  } catch {
    return {};
  }
}

interface NativeWalkingRouteSpriteEntry {
  readonly imageId: string;
  readonly registrationId: string;
  readonly images: ReturnType<typeof createNativeWalkingRoutePatternImages>;
  readonly phase: 'preparing' | 'ready' | 'failed';
  readonly gate: ReturnType<typeof createNativeUserLocationImageRegistrationGate>;
}

/** Keep successful registrations mounted. A later explicit route can recover
 * a failed attempt using a fresh image name: iOS may retain the old bitmap or
 * placeholder even after Images detaches, and duplicate registration fails.
 */
export class NativeWalkingRouteSprite {
  private entry: NativeWalkingRouteSpriteEntry;
  private attempt = 0;
  private generation: number | null = null;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private listeners = new Set<() => void>();
  private disposed = false;

  constructor(
    private readonly resolve: NativeAssetSourceResolver,
    private readonly rendererRevision: number,
  ) {
    this.entry = this.createAttempt();
  }

  readonly snapshot = () => this.entry;
  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  prepare(generation: number) {
    if (this.disposed) return;
    const newGeneration = generation !== this.generation;
    this.generation = generation;
    if (this.entry.phase === 'failed' && newGeneration) {
      this.entry.gate.dispose();
      this.entry = this.createAttempt();
      this.listeners.forEach((listener) => listener());
    }
    if (this.entry.phase === 'preparing' && this.timer === undefined) {
      const { imageId, gate } = this.entry;
      this.timer = setTimeout(
        () => gate.onImageMissing(imageId),
        MAP_BASEMAP_ATTEMPT_TIMEOUT_MS,
      );
    }
  }

  readonly pause = () => {
    clearTimeout(this.timer);
    this.timer = undefined;
  };

  onImageMissing(imageId: string) {
    this.finish(imageId, 'failed');
  }

  private createAttempt(): NativeWalkingRouteSpriteEntry {
    const suffix = ++this.attempt === 1 ? '' : `-retry-${this.attempt}`;
    const imageId = `${NATIVE_WALKING_ROUTE_PATTERN_ID}${suffix}`;
    const registrationId = `pinpop-walking-route-footprints-${this.rendererRevision}${suffix}`;
    const images = createNativeWalkingRoutePatternImages(this.resolve, imageId);
    const gate = createNativeUserLocationImageRegistrationGate({
      imageId,
      registrationId,
      isCurrent: () => !this.disposed && this.entry.imageId === imageId,
      onReady: () => this.finish(imageId, 'ready'),
      onFailure: () => this.finish(imageId, 'failed'),
    });
    return {
      imageId,
      registrationId,
      images,
      gate,
      phase: Object.hasOwn(images, imageId) ? 'preparing' : 'failed',
    };
  }

  private finish(imageId: string, phase: 'ready' | 'failed') {
    if (this.disposed || this.entry.imageId !== imageId || this.entry.phase === 'failed') return;
    if (phase === 'ready' && this.entry.phase !== 'preparing') return;
    this.pause();
    this.entry = { ...this.entry, phase };
    this.listeners.forEach((listener) => listener());
  }

  dispose() {
    this.disposed = true;
    this.pause();
    this.entry.gate.dispose();
    this.listeners.clear();
  }
}
