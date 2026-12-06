import { LocationManager } from '@maplibre/maplibre-react-native';
import { PermissionsAndroid, Platform, type Permission } from 'react-native';

import type {
  NativeSavedPlaceWalkingRouteOriginPort,
  NativeSavedPlaceWalkingRouteOriginResult,
} from './saved-place-walking-route-runtime';

interface RawNativeLocation {
  readonly coords?: Readonly<{
    longitude?: unknown;
    latitude?: unknown;
    accuracy?: unknown;
  }>;
  readonly timestamp?: unknown;
}

interface PermissionConstants {
  readonly ACCESS_COARSE_LOCATION: string;
  readonly ACCESS_FINE_LOCATION: string;
}

interface PermissionResults {
  readonly GRANTED: string;
}

export interface NativeSavedPlaceWalkingRouteOriginDependencies {
  readonly os: string;
  readonly permissions: PermissionConstants;
  readonly results: PermissionResults;
  readonly checkAndroidPermission: (permission: string) => Promise<boolean>;
  readonly requestAndroidPermissions: (
    permissions: readonly string[],
  ) => Promise<Readonly<Record<string, string>>>;
  readonly requestIosPermission: () => Promise<boolean>;
  readonly getCurrentPosition: () => Promise<unknown | undefined>;
  readonly addLocationListener: (listener: (position: unknown) => void) => void;
  readonly removeLocationListener: (listener: (position: unknown) => void) => void;
  readonly now: () => number;
  readonly setTimer: (callback: () => void, timeoutMs: number) => ReturnType<typeof setTimeout>;
  readonly clearTimer: (timer: ReturnType<typeof setTimeout>) => void;
  readonly acquisitionDeadlineMs: number;
  readonly maximumPositionAgeMs: number;
  readonly maximumPositionAccuracyMeters: number;
}

const DEFAULT_ACQUISITION_DEADLINE_MS = 10_000;
const DEFAULT_MAXIMUM_POSITION_AGE_MS = 30_000;
const DEFAULT_MAXIMUM_POSITION_ACCURACY_METERS = 250;

function defaultDependencies(): NativeSavedPlaceWalkingRouteOriginDependencies {
  return {
    os: Platform.OS,
    permissions: PermissionsAndroid.PERMISSIONS,
    results: PermissionsAndroid.RESULTS,
    checkAndroidPermission: (permission) => PermissionsAndroid.check(permission as Permission),
    requestAndroidPermissions: (permissions) =>
      PermissionsAndroid.requestMultiple(permissions as Permission[]),
    requestIosPermission: () => LocationManager.requestPermissions(),
    getCurrentPosition: () => LocationManager.getCurrentPosition(),
    addLocationListener: (listener) => LocationManager.addListener(listener),
    removeLocationListener: (listener) => LocationManager.removeListener(listener),
    now: Date.now,
    setTimer: (callback, timeoutMs) => globalThis.setTimeout(callback, timeoutMs),
    clearTimer: (timer) => globalThis.clearTimeout(timer),
    acquisitionDeadlineMs: DEFAULT_ACQUISITION_DEADLINE_MS,
    maximumPositionAgeMs: DEFAULT_MAXIMUM_POSITION_AGE_MS,
    maximumPositionAccuracyMeters: DEFAULT_MAXIMUM_POSITION_ACCURACY_METERS,
  };
}

function finiteNonNegative(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0;
}

function parsePosition(
  value: unknown,
  dependencies: NativeSavedPlaceWalkingRouteOriginDependencies,
): NativeSavedPlaceWalkingRouteOriginResult {
  const candidate = value as RawNativeLocation | null | undefined;
  const longitude = candidate?.coords?.longitude;
  const latitude = candidate?.coords?.latitude;
  const accuracy = candidate?.coords?.accuracy;
  const rawTimestamp = candidate?.timestamp;
  // Installed MapLibre: iOS MLRNLocation uses timeIntervalSince1970 (seconds),
  // Android Location.toJSON uses Location.time (milliseconds).
  const timestamp = typeof rawTimestamp === 'number' && dependencies.os === 'ios'
    ? rawTimestamp * 1_000
    : rawTimestamp;
  const age = typeof timestamp === 'number' ? dependencies.now() - timestamp : Number.NaN;
  if (
    typeof longitude !== 'number' ||
    !Number.isFinite(longitude) ||
    Object.is(longitude, -0) ||
    longitude < -180 ||
    longitude > 180 ||
    typeof latitude !== 'number' ||
    !Number.isFinite(latitude) ||
    Object.is(latitude, -0) ||
    latitude < -90 ||
    latitude > 90 ||
    !finiteNonNegative(accuracy) ||
    accuracy > dependencies.maximumPositionAccuracyMeters ||
    !finiteNonNegative(timestamp) ||
    !finiteNonNegative(age) ||
    age > dependencies.maximumPositionAgeMs
  ) {
    return { kind: 'failure', reason: 'POSITION_INVALID', retryable: true };
  }
  return { kind: 'success', position: { longitude, latitude } };
}

async function permissionGranted(
  dependencies: NativeSavedPlaceWalkingRouteOriginDependencies,
  signal: AbortSignal,
  requestPermission: (request: () => Promise<boolean>) => Promise<boolean>,
  isCurrent: () => boolean,
): Promise<boolean> {
  if (dependencies.os === 'ios') return requestPermission(dependencies.requestIosPermission);
  if (dependencies.os !== 'android') return false;
  const permissions = [
    dependencies.permissions.ACCESS_FINE_LOCATION,
    dependencies.permissions.ACCESS_COARSE_LOCATION,
  ];
  const existing = await Promise.all(
    permissions.map((permission) => dependencies.checkAndroidPermission(permission)),
  );
  if (signal.aborted || !isCurrent()) throw new NativeSavedPlaceWalkingRouteOriginAborted();
  if (existing.some(Boolean)) return true;
  return requestPermission(async () => {
    const requested = await dependencies.requestAndroidPermissions(permissions);
    return permissions.some((permission) => requested[permission] === dependencies.results.GRANTED);
  });
}

export class NativeSavedPlaceWalkingRouteOriginAborted extends Error {
  constructor() {
    super('Native walking-route origin acquisition was cancelled');
    this.name = 'NativeSavedPlaceWalkingRouteOriginAborted';
  }
}

export function createNativeSavedPlaceWalkingRouteOriginPort(
  provided?: NativeSavedPlaceWalkingRouteOriginDependencies,
): NativeSavedPlaceWalkingRouteOriginPort {
  const dependencies = provided ?? defaultDependencies();
  if (
    !finiteNonNegative(dependencies.acquisitionDeadlineMs) ||
    !finiteNonNegative(dependencies.maximumPositionAgeMs) ||
    !finiteNonNegative(dependencies.maximumPositionAccuracyMeters)
  ) {
    throw new Error('Native walking-route origin bounds must be finite and non-negative');
  }

  return Object.freeze({
    acquire: async (
      signal: AbortSignal,
      requestPermission = (request: () => Promise<boolean>) => request(),
      isCurrent = () => !signal.aborted,
    ): Promise<NativeSavedPlaceWalkingRouteOriginResult> => {
      if (signal.aborted) throw new NativeSavedPlaceWalkingRouteOriginAborted();
      let granted = false;
      try {
        if (!isCurrent()) throw new NativeSavedPlaceWalkingRouteOriginAborted();
        granted = await permissionGranted(dependencies, signal, requestPermission, isCurrent);
      } catch {
        if (signal.aborted || !isCurrent()) throw new NativeSavedPlaceWalkingRouteOriginAborted();
        return { kind: 'failure', reason: 'POSITION_UNAVAILABLE', retryable: true };
      }
      if (signal.aborted || !isCurrent()) throw new NativeSavedPlaceWalkingRouteOriginAborted();
      if (!granted) return { kind: 'failure', reason: 'PERMISSION_DENIED', retryable: true };

      return new Promise<NativeSavedPlaceWalkingRouteOriginResult>((resolve, reject) => {
        let settled = false;
        let sawInvalidSample = false;
        const settle = (result: NativeSavedPlaceWalkingRouteOriginResult) => {
          if (settled) return;
          settled = true;
          cleanup();
          resolve(result);
        };
        const abort = () => {
          if (settled) return;
          settled = true;
          cleanup();
          reject(new NativeSavedPlaceWalkingRouteOriginAborted());
        };
        const listener = (position: unknown) => {
          if (settled) return;
          if (signal.aborted || !isCurrent()) return abort();
          const parsed = parsePosition(position, dependencies);
          if (parsed.kind === 'success') settle(parsed);
          else sawInvalidSample = true;
        };
        const timer = dependencies.setTimer(
          () =>
            settle({
              kind: 'failure',
              reason: sawInvalidSample ? 'POSITION_INVALID' : 'ACQUISITION_DEADLINE',
              retryable: true,
            }),
          dependencies.acquisitionDeadlineMs,
        );
        const cleanup = () => {
          dependencies.clearTimer(timer);
          dependencies.removeLocationListener(listener);
          signal.removeEventListener('abort', abort);
        };

        signal.addEventListener('abort', abort, { once: true });
        try {
          dependencies.addLocationListener(listener);
          // MapLibre can synchronously emit a cached sample during registration.
          if (settled) return;
          if (signal.aborted || !isCurrent()) return abort();
          void dependencies.getCurrentPosition().then(
            (position) => {
              if (position !== undefined) listener(position);
            },
            () => settle({ kind: 'failure', reason: 'POSITION_UNAVAILABLE', retryable: true }),
          );
        } catch {
          settle({ kind: 'failure', reason: 'POSITION_UNAVAILABLE', retryable: true });
        }
      });
    },
  });
}
