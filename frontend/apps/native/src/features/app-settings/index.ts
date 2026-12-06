import { createElement } from 'react';
import type { NativeAppSettingsScreenProps } from './settings-screen';
/** Keep the native presentation dependency lazy until this secondary screen opens. */
export function NativeAppSettingsScreen(props: NativeAppSettingsScreenProps) {
  const screen = require('./settings-screen') as typeof import('./settings-screen');
  return createElement(screen.NativeAppSettingsScreen, props);
}
export {
  createInstalledLocationUsageStore,
  readInstalledPushPermission,
  requestInstalledLocationPermission,
  tryOpenInstalledPushSettings,
} from './platform';
export {
  createNativeLocationUsageStore,
  NATIVE_LOCATION_USAGE_KEY,
  type NativeLocationUsageStore,
} from './location-usage-store';
export type { PermissionSettingsPort, PushPermission } from './permission-settings-controller';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
