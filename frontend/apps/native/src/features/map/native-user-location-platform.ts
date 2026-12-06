import { LocationManager } from '@maplibre/maplibre-react-native';
import { Linking, PermissionsAndroid, Platform, type Permission } from 'react-native';
import {
  createNativeLocationRationaleStore,
  type NativeLocationRationaleStore,
} from './native-location-rationale';

import type {
  NativeUserLocationPermissionResult,
  NativeUserLocationPermissionInspection,
  NativeUserLocationRuntimePort,
} from './native-user-location-session';
import type { NativeLocationNoticePermission } from './native-location-entry-notice';
import type { ForegroundLocationStatus } from '../../../modules/pinpop-walking-route-permission';

interface PermissionConstants {
  readonly ACCESS_COARSE_LOCATION: string;
  readonly ACCESS_FINE_LOCATION: string;
}

interface PermissionResults {
  readonly DENIED: string;
  readonly GRANTED: string;
  readonly NEVER_ASK_AGAIN: string;
}

export interface NativeUserLocationPlatformDependencies {
  readonly rationale?: NativeLocationRationaleStore;
  readonly os: string;
  readonly permissions: PermissionConstants;
  readonly results: PermissionResults;
  readonly checkAndroidPermission: (permission: string) => Promise<boolean>;
  readonly requestAndroidPermissions: (
    permissions: readonly string[],
  ) => Promise<Readonly<Record<string, string>>>;
  readonly requestIosPermission: () => Promise<boolean>;
  readonly readIosPermission?: () => Promise<ForegroundLocationStatus>;
  readonly getCurrentPosition: () => Promise<unknown | undefined>;
  readonly addLocationListener: (listener: (position: unknown) => void) => void;
  readonly removeLocationListener: (listener: (position: unknown) => void) => void;
  readonly openSettings: () => Promise<void>;
}

function defaultDependencies(): NativeUserLocationPlatformDependencies {
  return {
    os: Platform.OS,
    permissions: PermissionsAndroid.PERMISSIONS,
    results: PermissionsAndroid.RESULTS,
    checkAndroidPermission: (permission) => PermissionsAndroid.check(permission as Permission),
    requestAndroidPermissions: (permissions) =>
      PermissionsAndroid.requestMultiple(permissions as Permission[]),
    requestIosPermission: () => LocationManager.requestPermissions(),
    readIosPermission: async () =>
      (
        await import('../../../modules/pinpop-walking-route-permission')
      ).readIosForegroundLocationStatus(),
    getCurrentPosition: () => LocationManager.getCurrentPosition(),
    addLocationListener: (listener) => LocationManager.addListener(listener),
    removeLocationListener: (listener) => LocationManager.removeListener(listener),
    openSettings: () => Linking.openSettings(),
  };
}

function androidForegroundPermissions(
  dependencies: NativeUserLocationPlatformDependencies,
): readonly string[] {
  return [
    dependencies.permissions.ACCESS_FINE_LOCATION,
    dependencies.permissions.ACCESS_COARSE_LOCATION,
  ];
}

async function inspectPermission(
  dependencies: NativeUserLocationPlatformDependencies,
): Promise<NativeUserLocationPermissionInspection> {
  try {
    if (dependencies.os === 'android') {
      const grants = await Promise.all(
        androidForegroundPermissions(dependencies).map((permission) =>
          dependencies.checkAndroidPermission(permission),
        ),
      );
      return grants.some(Boolean) ? 'granted' : 'requestable';
    }

    if (dependencies.os === 'ios') {
      const observed = await inspectSettingsPermission(dependencies);
      // Unknown authority must clear an earlier grant rather than reuse a cached fix.
      return observed === 'indeterminate' || observed === 'services-disabled'
        ? 'service-unavailable'
        : observed;
    }

    return 'service-unavailable';
  } catch {
    return 'service-unavailable';
  }
}

async function inspectSettingsPermission(
  dependencies: NativeUserLocationPlatformDependencies,
): Promise<NativeLocationNoticePermission> {
  if (dependencies.os !== 'ios') return inspectPermission(dependencies);
  try {
    const status = await dependencies.readIosPermission?.();
    if (status === 'granted') return 'granted';
    if (status === 'not-determined') return 'requestable';
    if (status === 'denied') return 'denied-settings-required';
    if (status === 'restricted') return 'restricted-settings-required';
    if (status === 'services-disabled') return 'services-disabled';
    return 'indeterminate';
  } catch {
    return 'indeterminate';
  }
}

/** Settings and entry guidance read OS state without acquiring permission or location. */
export { readNativeLocationSettingsPermission } from './native-location-permission-observation';

async function requestPermission(
  dependencies: NativeUserLocationPlatformDependencies,
): Promise<NativeUserLocationPermissionResult> {
  try {
    if (dependencies.os === 'ios') {
      return (await dependencies.requestIosPermission()) ? 'granted' : 'denied-settings-required';
    }

    if (dependencies.os !== 'android') return 'service-unavailable';

    const permissions = androidForegroundPermissions(dependencies);
    const results = await dependencies.requestAndroidPermissions(permissions);
    const values = permissions.map((permission) => results[permission]);

    if (values.some((result) => result === dependencies.results.GRANTED)) {
      return 'granted';
    }

    if (values.some((result) => result === dependencies.results.NEVER_ASK_AGAIN)) {
      return 'denied-settings-required';
    }

    return 'requestable';
  } catch {
    return 'service-unavailable';
  }
}

async function inspectPermissionAfterSettings(
  dependencies: NativeUserLocationPlatformDependencies,
): Promise<NativeUserLocationPermissionResult> {
  if (dependencies.os !== 'ios') {
    const inspected = await inspectPermission(dependencies);
    return inspected === 'indeterminate' ? 'requestable' : inspected;
  }

  try {
    return (await dependencies.requestIosPermission()) ? 'granted' : 'denied-settings-required';
  } catch {
    return 'service-unavailable';
  }
}

export function createNativeUserLocationRuntimePort(
  providedDependencies?: NativeUserLocationPlatformDependencies,
): NativeUserLocationRuntimePort {
  const dependencies = providedDependencies ?? defaultDependencies();
  const rationale = dependencies.rationale ?? createNativeLocationRationaleStore();
  return Object.freeze({
    readRationaleAcknowledgment: rationale.read,
    rememberRationaleAcknowledgment: rationale.remember,
    actionPermissionUsesOsRequest: dependencies.os === 'ios',
    // This existing MapLibre operation remains explicit-action-only. Entry uses
    // the separate read-only bridge and never this request-based operation.
    inspectPermissionForAction: async () => {
      if (dependencies.os === 'ios') return requestPermission(dependencies);
      const permission = await inspectPermission(dependencies);
      return permission === 'indeterminate' ? 'requestable' : permission;
    },
    inspectPermission: () => inspectPermission(dependencies),
    inspectPermissionAfterSettings: () => inspectPermissionAfterSettings(dependencies),
    requestPermission: () => requestPermission(dependencies),
    openSettings: dependencies.openSettings,
    hasCurrentFix: async () => {
      try {
        return (await dependencies.getCurrentPosition()) != null;
      } catch {
        return false;
      }
    },
    observeFix: (onFix: () => void) => {
      const listener = (_position: unknown) => onFix();
      dependencies.addLocationListener(listener);
      return () => dependencies.removeLocationListener(listener);
    },
  });
}

/** Settings inspection never requests permission or reads a cached fix. */
export { readNativeLocationSettingsPermission as readNativeForegroundLocationPermission } from './native-location-permission-observation';

/** Entry reads current OS authority; settings and explicit actions keep their existing ports. */
export async function readNativeMapEntryForegroundPermission(): Promise<boolean> {
  if (Platform.OS === 'ios') {
    try {
      const { readIosForegroundAuthorization, readIosForegroundLocationStatus } =
        await import('../../../modules/pinpop-walking-route-permission');
      const [authorization, observation] = await Promise.all([
        readIosForegroundAuthorization(),
        readIosForegroundLocationStatus(),
      ]);
      return authorization === 'granted' && observation === 'granted';
    } catch {
      return false;
    }
  }
  if (Platform.OS === 'android')
    return (await inspectPermission(defaultDependencies())) === 'granted';
  return false;
}
