import { PermissionsAndroid, Platform, type Permission } from 'react-native';
import type { NativeLocationNoticePermission } from './native-location-entry-notice';

/** Current, coordinate-free OS observation, separate from action/continuation permission ports. */
export async function readNativeLocationSettingsPermission(): Promise<NativeLocationNoticePermission> {
  try {
    if (Platform.OS === 'ios') {
      const value = await (
        await import('../../../modules/pinpop-walking-route-permission')
      ).readIosForegroundLocationStatus();
      if (value === 'granted') return 'granted';
      if (value === 'not-determined') return 'requestable';
      if (value === 'denied') return 'denied-settings-required';
      if (value === 'restricted') return 'restricted-settings-required';
      if (value === 'services-disabled') return 'services-disabled';
      return 'indeterminate';
    }
    if (Platform.OS === 'android') {
      const values = await Promise.all(
        [
          PermissionsAndroid.PERMISSIONS.ACCESS_FINE_LOCATION,
          PermissionsAndroid.PERMISSIONS.ACCESS_COARSE_LOCATION,
        ].map((value) => PermissionsAndroid.check(value as Permission)),
      );
      return values.some((value) => value === true) ? 'granted' : 'requestable';
    }
    return 'service-unavailable';
  } catch {
    return 'indeterminate';
  }
}
