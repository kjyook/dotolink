export {
  createNativeLocationNoticeBudget,
  type NativeLocationNoticeBudget,
} from './native-location-entry-notice';
export { readNativeLocationSettingsPermission } from './native-user-location-platform';
export { readNativeForegroundLocationPermission } from './native-user-location-platform';
export type { NativeLocationUsageGate } from './location-usage-gate';
export type { NativeMapLocationEntry } from './native-map-entry-location-focus';
export type { NativeUserLocationAvatar } from './native-user-location-asset';
export { MapHomeScreen, MapValidationScreen } from './map-validation-screen';
export {
  INITIAL_NATIVE_MENTOR_DEMO_SELECTION,
  NATIVE_MENTOR_DEMO_MAP_ASSET_MANIFEST,
  NATIVE_MENTOR_DEMO_PINS,
  consumeNativeMentorDemoReturnFocus,
  findNativeMentorDemoPin,
  returnNativeMentorDemoSelectionToMap,
  selectNativeMentorDemoPin,
} from './mentor-demo-presentation';
export { createBasemapRoot } from './basemap-root';
export {
  configureMapTilerUserAgentIfReleaseSafe,
  installMapLibreLogGuard,
} from './basemap-bootstrap';

export type { NativeSavedPlaceMapPort } from './saved-place-map-host';
export type {
  NativeMapWalkingRoutePermissionLease,
  NativeMapWalkingRoutePermissionPort,
} from './walking-route-permission/permission-port';
export type { RenderMapPlaceDetail, RenderMapPlaceDetailProps } from './map-place-sheet';
export {
  createNativeSavedPlaceWalkingRouteRuntime,
  NATIVE_SAVED_PLACE_WALKING_ROUTE_DISCLOSURE_STORAGE_KEY,
  type NativeSavedPlaceWalkingRouteRuntime,
  type NativeSavedPlaceWalkingRouteSnapshot,
} from './saved-place-walking-route-runtime';

export { createNativeVisitSampleAdapter } from './visit-location-sample';
export { NativeMapSearchSession } from './map-search-controller';

export {openNativeNaverMap} from './naver-external-action';

export { RoutePreviewMap } from './route-preview/route-preview-map';
export type { RoutePreviewStop } from './route-preview/route-preview-model';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
