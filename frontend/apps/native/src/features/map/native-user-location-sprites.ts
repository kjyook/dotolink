import { MAP_BASEMAP_ATTEMPT_TIMEOUT_MS } from '@pinpop/shared';
import {
  createNativeUserLocationImageRegistrationGate,
  createNativeUserLocationRegistrationId,
  createNativeUserLocationSquirrelImages,
  NATIVE_USER_LOCATION_SQUIRREL_MANIFEST,
  type NativeUserLocationAvatar,
} from './native-user-location-asset';
import type { NativeAssetSourceResolver } from './native-user-approved-theme-assets';

type Resolver = (
  source: number,
) => ReturnType<NativeAssetSourceResolver> & { readonly scale?: number };
const DEFAULT_IMAGE_ID = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId;
export interface NativeUserLocationSpriteEntry {
  readonly imageId: string;
  readonly registrationId: string;
  readonly images: ReturnType<typeof createNativeUserLocationSquirrelImages>;
  readonly phase: 'preparing' | 'ready' | 'failed';
  readonly gate: ReturnType<typeof createNativeUserLocationImageRegistrationGate>;
}

/** One native style owns each bundled appearance once. Detaching iOS Images
 * does not remove its bitmap, so never re-register an already owned image name.
 * The cache contains static bundle descriptors, not private account state.
 */
export class NativeUserLocationSprites {
  private entries: readonly NativeUserLocationSpriteEntry[] = [];
  private listeners = new Set<() => void>();
  private timers = new Map<string, ReturnType<typeof setTimeout>>();
  private started = false;
  private disposed = false;
  private desiredId: string = DEFAULT_IMAGE_ID;
  private contextKey = '';
  private visibleId: string | null = null;

  constructor(
    private readonly resolve: Resolver,
    private readonly revision: number,
  ) {
    this.add(DEFAULT_IMAGE_ID);
  }
  readonly snapshot = () => this.entries;
  readonly subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  private imageId(avatar?: NativeUserLocationAvatar | null) {
    return avatar ? `${DEFAULT_IMAGE_ID}-${avatar.id}` : DEFAULT_IMAGE_ID;
  }
  private ready(id: string | null) {
    return (
      id !== null && this.entries.some((entry) => entry.imageId === id && entry.phase === 'ready')
    );
  }
  /** Reading a successor context never exposes the prior account's selection. */
  visible(avatar: NativeUserLocationAvatar | null | undefined, contextKey: string) {
    // A missing selection means its artwork is still loading (or unavailable).
    // Keep the bundled squirrel visible until the verified custom bitmap is ready.
    if (avatar === null) return this.ready(DEFAULT_IMAGE_ID) ? DEFAULT_IMAGE_ID : null;
    const desired = this.imageId(avatar);
    if (this.ready(desired)) return desired;
    if (
      avatar &&
      this.visibleId !== DEFAULT_IMAGE_ID &&
      this.contextKey === contextKey &&
      this.ready(this.visibleId)
    )
      return this.visibleId;
    return this.ready(DEFAULT_IMAGE_ID) ? DEFAULT_IMAGE_ID : null;
  }
  select(avatar: NativeUserLocationAvatar | null | undefined, contextKey: string) {
    if (this.disposed) return;
    if (this.contextKey !== contextKey || !avatar) this.visibleId = null;
    this.contextKey = contextKey;
    if (avatar === null) {
      this.desiredId = '';
      this.visibleId = null;
      return;
    }
    this.desiredId = this.imageId(avatar);
    this.add(this.desiredId, avatar);
    this.visibleId = this.visible(avatar, contextKey);
  }
  start() {
    if (this.started || this.disposed) return;
    this.started = true;
    this.entries.forEach((entry) => this.arm(entry));
  }
  private arm(entry: NativeUserLocationSpriteEntry) {
    if (!this.started || entry.phase !== 'preparing' || this.timers.has(entry.imageId)) return;
    this.timers.set(
      entry.imageId,
      setTimeout(() => this.finish(entry.imageId, 'failed'), MAP_BASEMAP_ATTEMPT_TIMEOUT_MS),
    );
  }
  private add(imageId: string, avatar?: NativeUserLocationAvatar | null) {
    if (this.entries.some((entry) => entry.imageId === imageId)) return;
    const base = createNativeUserLocationRegistrationId(this.revision)!;
    const registrationId = avatar ? `${base}-${avatar.id}` : base;
    const images = createNativeUserLocationSquirrelImages(this.resolve, avatar, imageId);
    const gate = createNativeUserLocationImageRegistrationGate({
      imageId,
      registrationId,
      isCurrent: () => !this.disposed,
      onReady: () => this.finish(imageId, 'ready'),
      onFailure: () => this.finish(imageId, 'failed'),
    });
    const entry: NativeUserLocationSpriteEntry = {
      imageId,
      registrationId,
      images,
      gate,
      phase: Object.hasOwn(images, imageId) ? 'preparing' : 'failed',
    };
    this.entries = [...this.entries, entry];
    this.arm(entry);
    this.listeners.forEach((listener) => listener());
  }
  private finish(imageId: string, phase: 'ready' | 'failed') {
    if (this.disposed) return;
    const entry = this.entries.find((value) => value.imageId === imageId);
    if (!entry || entry.phase !== 'preparing') return;
    clearTimeout(this.timers.get(imageId));
    this.timers.delete(imageId);
    this.entries = this.entries.map((value) =>
      value.imageId === imageId ? { ...value, phase } : value,
    );
    if (phase === 'ready' && imageId === this.desiredId) this.visibleId = imageId;
    this.listeners.forEach((listener) => listener());
  }
  dispose() {
    this.disposed = true;
    this.entries.forEach((entry) => entry.gate.dispose());
    this.timers.forEach((timer) => clearTimeout(timer));
    this.timers.clear();
    this.listeners.clear();
  }
}
