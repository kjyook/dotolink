import { Linking, Platform } from 'react-native';
import {
  createNativeLocationUsageStore,
  type NativeLocationUsageStore,
} from './location-usage-store';
import { readPushPermissionStatus, type PushPermission } from './permission-settings-controller';
let installed: NativeLocationUsageStore | null = null;
export function createInstalledLocationUsageStore(): NativeLocationUsageStore {
  // The app-level switch is retired. Do not let its persisted OFF value block
  // OS-authorized actions. This compatibility gate does not grant OS permission:
  // map, walking and visits still inspect/request it at the point of use.
  installed ??= createNativeLocationUsageStore({
    getItem: async () => null,
    setItem: async () => undefined,
  });
  return installed;
}
export async function readInstalledPushPermission(): Promise<PushPermission> {
  if (Platform.OS !== 'ios' && Platform.OS !== 'android') return 'unavailable';
  const notifications = await import('expo-notifications');
  return readPushPermissionStatus(await notifications.getPermissionsAsync());
}

export async function tryOpenInstalledPushSettings(isCurrent: () => boolean): Promise<boolean> {
  if (Platform.OS !== 'android') return false;

  try {
    const { applicationId } = await import('expo-application');
    if (!applicationId || !isCurrent()) return false;

    await Linking.sendIntent('android.settings.APP_NOTIFICATION_SETTINGS', [
      { key: 'android.provider.extra.APP_PACKAGE', value: applicationId },
    ]);
    return true;
  } catch {
    return false;
  }
}

/** Explicit iOS permission only. Do not start the location manager or read a fix. */
export async function requestInstalledLocationPermission(isCurrent: () => boolean): Promise<void> {
  if (Platform.OS !== 'ios' || !isCurrent()) return;
  const { LocationManager } = await import('@maplibre/maplibre-react-native');
  if (!isCurrent()) return;
  await LocationManager.requestPermissions();
}
