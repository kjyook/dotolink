import { LocationManager, type CameraRef } from '@maplibre/maplibre-react-native';
import { Platform } from 'react-native';
import {
  createNativeUserLocationRuntimePort,
  readNativeMapEntryForegroundPermission,
} from './native-user-location-platform';

export interface NativeUserLocationFocusDependencies {
  readonly inspectPermission: () => Promise<boolean>;
  readonly getPosition: () => Promise<unknown>;
  readonly addListener: (listener: (position: unknown) => void) => void;
  readonly removeListener: (listener: (position: unknown) => void) => void;
  readonly now: () => number;
  readonly timestampUnit?: 'seconds' | 'milliseconds';
}

function defaultDependencies(): NativeUserLocationFocusDependencies {
  const permission = createNativeUserLocationRuntimePort();
  return {
    inspectPermission: async () => (await permission.inspectPermissionForAction!()) === 'granted',
    getPosition: () => LocationManager.getCurrentPosition(),
    addListener: (listener) => LocationManager.addListener(listener),
    removeListener: (listener) => LocationManager.removeListener(listener),
    now: Date.now,
    // MapLibre's iOS bridge uses timeIntervalSince1970; Android uses location.time.
    timestampUnit: Platform.OS === 'ios' ? 'seconds' : 'milliseconds',
  };
}

export function nativeMapEntryFocusDependencies(): NativeUserLocationFocusDependencies {
  return { ...defaultDependencies(), inspectPermission: readNativeMapEntryForegroundPermission };
}

/** All raw fixes and camera coordinates remain inside this map adapter. */
export function focusNativeUserLocationOnce({
  getCamera,
  isActive,
  reduceMotion,
  zoom,
  permissionConfirmedForIntent = false,
  onPermissionGranted = () => true,
  onComplete = () => undefined,
  dependencies = defaultDependencies(),
}: {
  readonly getCamera: () => Pick<CameraRef, 'easeTo'> | null;
  readonly isActive: () => boolean;
  readonly reduceMotion: boolean;
  /** Explicit GPS actions can restore the default zoom; entry focus preserves it. */
  readonly zoom?: number;
  /** Only a new same-context numeric intent emitted after the button's current OS check. */
  readonly permissionConfirmedForIntent?: boolean;
  /** Coordinate-free current authority acknowledgment, before observing any fix. */
  readonly onPermissionGranted?: () => boolean;
  readonly onComplete?: (moved: boolean) => void;
  readonly dependencies?: NativeUserLocationFocusDependencies;
}): () => void {
  let stopped = false;
  let observing = false;
  let checking = false;
  const finish = (moved: boolean, announce = true) => {
    if (stopped) return;
    stopped = true;
    clearTimeout(deadline);
    if (observing) dependencies.removeListener(listener);
    observing = false;
    if (announce && isActive()) onComplete(moved);
  };
  const tryPosition = async (position: unknown) => {
    if (stopped || checking || !isActive() || position === null || typeof position !== 'object')
      return;
    const fix = position as { readonly timestamp?: unknown; readonly coords?: unknown };
    if (fix.coords === null || typeof fix.coords !== 'object') return;
    const point = fix.coords as { readonly longitude?: unknown; readonly latitude?: unknown };
    const longitude = point.longitude;
    const latitude = point.latitude;
    const timestamp =
      dependencies.timestampUnit === 'seconds' && typeof fix.timestamp === 'number'
        ? fix.timestamp * 1_000
        : fix.timestamp;
    const now = dependencies.now();
    if (
      typeof longitude !== 'number' ||
      !Number.isFinite(longitude) ||
      Math.abs(longitude) > 180 ||
      typeof latitude !== 'number' ||
      !Number.isFinite(latitude) ||
      Math.abs(latitude) > 85.0511287798066 ||
      typeof timestamp !== 'number' ||
      !Number.isFinite(timestamp) ||
      timestamp > now + 5_000 ||
      now - timestamp >= 30_000
    )
      return;
    checking = true;
    try {
      const granted = await dependencies.inspectPermission();
      if (stopped || !isActive()) return;
      if (!granted) {
        finish(false);
        return;
      }
      const checkedNow = dependencies.now();
      if (timestamp > checkedNow + 5_000 || checkedNow - timestamp >= 30_000) return;
      const camera = getCamera();
      if (camera === null) return;
      camera.easeTo({
        center: [longitude, latitude],
        ...(zoom === undefined ? {} : { zoom }),
        duration: reduceMotion ? 0 : 200,
      });
      finish(true);
    } catch {
      finish(false);
    } finally {
      checking = false;
    }
  };
  const listener = (position: unknown) => {
    void tryPosition(position);
  };
  const deadline = setTimeout(() => finish(false), 8_000);
  const observe = () => {
    if (stopped || !isActive()) return;
    try {
      observing = true;
      dependencies.addListener(listener);
      if (stopped) return;
      // The SDK may synchronously deliver its private cache from addListener.
      // Neither a slow nor a failed fresh read cancels that valid attempt.
      void dependencies
        .getPosition()
        .then(tryPosition)
        .catch(() => undefined);
    } catch {
      if (!checking) finish(false);
    }
  };
  if (permissionConfirmedForIntent) observe();
  else
    void dependencies
      .inspectPermission()
      .then((granted) => {
        if (stopped || !isActive()) return;
        if (granted && onPermissionGranted()) observe();
        else finish(false);
      })
      .catch(() => finish(false));
  return () => finish(false, false);
}
