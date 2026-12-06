import { requireOptionalNativeModule } from 'expo';

export type AndroidWalkingRoutePermissionState =
  'pending' | 'paused' | 'returned' | 'left' | 'unknown';

export interface AndroidWalkingRoutePermissionLifecycle {
  readonly begin: () => number | null;
  readonly snapshot: (id: number) => AndroidWalkingRoutePermissionState;
  readonly finish: (id: number) => void;
}

interface NativePermissionModule {
  readonly begin: () => number;
  readonly snapshot: (id: number) => number;
  readonly finish: (id: number) => void;
}

/** Older installed builds without the local module keep the existing fail-closed behavior. */
export function getAndroidWalkingRoutePermissionLifecycle(): AndroidWalkingRoutePermissionLifecycle | null {
  try {
    const native = requireOptionalNativeModule<NativePermissionModule>(
      'PinPopWalkingRoutePermission',
    );
    if (
      native === null ||
      typeof native.begin !== 'function' ||
      typeof native.snapshot !== 'function' ||
      typeof native.finish !== 'function'
    )
      return null;
    return Object.freeze({
      begin: () => {
        const id = native.begin();
        return Number.isSafeInteger(id) && id > 0 ? id : null;
      },
      snapshot: (id: number): AndroidWalkingRoutePermissionState => {
        const flags = native.snapshot(id);
        if (!Number.isSafeInteger(flags) || (flags & 1) === 0) return 'unknown';
        if ((flags & (8 | 16)) !== 0) return 'left';
        if ((flags & 2) === 0) return 'pending';
        return (flags & 4) !== 0 ? 'returned' : 'paused';
      },
      finish: (id: number) => native.finish(id),
    });
  } catch {
    return null;
  }
}

export type ForegroundAuthorization =
  'granted' | 'not-determined' | 'denied' | 'restricted' | 'unavailable';

export type ForegroundLocationStatus = ForegroundAuthorization | 'services-disabled';

/** Rich read-only observation; bounded even on an older or non-responsive native bridge. */
export async function readIosForegroundLocationStatus(): Promise<ForegroundLocationStatus> {
  let deadline: ReturnType<typeof setTimeout> | undefined;
  try {
    const native = requireOptionalNativeModule<{
      readForegroundLocationStatus?: () => unknown;
    }>('PinPopWalkingRoutePermission');
    if (typeof native?.readForegroundLocationStatus !== 'function') return 'unavailable';
    const result = await Promise.race([
      Promise.resolve().then(() => native.readForegroundLocationStatus!()),
      new Promise((resolve) => {
        deadline = setTimeout(() => resolve('unavailable'), 5_000);
      }),
    ]);
    return result === 'granted' ||
      result === 'not-determined' ||
      result === 'denied' ||
      result === 'restricted' ||
      result === 'services-disabled'
      ? result
      : 'unavailable';
  } catch {
    return 'unavailable';
  } finally {
    if (deadline !== undefined) clearTimeout(deadline);
  }
}

/** Read-only iOS capability; the Android continuation is a separate capability. */
export async function readIosForegroundAuthorization(): Promise<ForegroundAuthorization> {
  try {
    const native = requireOptionalNativeModule<{
      readForegroundAuthorization?: () => unknown;
    }>('PinPopWalkingRoutePermission');
    if (typeof native?.readForegroundAuthorization !== 'function') return 'unavailable';
    const result = await native.readForegroundAuthorization();
    return result === 'granted' ||
      result === 'not-determined' ||
      result === 'denied' ||
      result === 'restricted'
      ? result
      : 'unavailable';
  } catch {
    return 'unavailable';
  }
}
