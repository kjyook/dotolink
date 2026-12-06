export { nativeAuthShowsBack } from './native-auth-back';
export {
  NativeAuthProvider,
  useNativeAuth,
  type NativeSavedPlaceLibraryAuthMode,
} from './auth-provider';
export { NativeAuthSurface } from './auth-surface';
export { NativeAuthLoadingScreen } from './native-auth-landing';
export type {
  NativeAuthPresentationGeneration,
  NativeAuthReturnEvent,
  NativeSavedPlacePrivateRequestResult,
} from './auth-runtime';
export type {
  NativeSavedPlaceCardDetailRequestResult,
  NativeSavedPlaceDetailAuthCleanupMarker,
  NativeSavedPlaceDetailRequestOwner,
  NativeSavedPlaceForegroundResult,
  NativeSavedPlaceSessionStepResult,
} from './auth-runtime';
export {
  AuthenticatedNativeSavedPlaceCardRequestAborted,
  type AuthenticatedNativeSavedPlaceCardRequestResult,
} from './authenticated-resource-request';
export {
  NativeSavedPlaceLibraryRequestAborted,
  type AuthenticatedNativeSavedPlaceLibraryListResult,
  type NativePrivateRequestResult,
} from './saved-place-library-list-request';
export {
  NativeSavedPlaceCardDetailRequestAborted,
  type AuthenticatedNativeSavedPlaceCardDetailResult,
} from './saved-place-card-detail-request';

export type { SavedPlaceVisitStateRequestResult } from './saved-place-visit-state-request';
export type { SavedPlaceVisitRecordRequestResult } from './saved-place-visit-record-request';
export type { NativeMyHomeRequest, NativeMyHomeResponse } from './my-home-request';
export type { NativeCommunityRequest, NativeCommunityResponse } from './community-request';
export type { NativePetRequest, NativePetResponse } from './pet-request';
export type { SavedPlaceLibraryRequestResult } from './saved-place-library-ux-request';
export type { AuthenticatedNativeSavedPlaceWalkingRouteResult } from './saved-place-walking-route-request';
export type {
  NativeAndroidWalkingRoutePermissionLifecycle,
  NativeWalkingRoutePermissionLease,
  NativeWalkingRoutePermissionPort,
} from './walking-route-permission/permission-coordinator';

export {
  prepareNativeCourseMutation,
  type NativeCourseMutationInput,
  type NativeCourseMutationSnapshot,
  type NativeCourseMutationResult,
  type NativeCourseReadKind,
  type NativeCourseReadRequest,
  type NativeCourseReadValues,
  type NativeCourseRequestResult,
} from './course-schedule-request';

export type { MapVisitResult } from './map-search-visit-request';
export { nativeMapSearchEnabled, nativeLocationVisitsEnabled } from './map-search-visit-request';

export { SavedPlaceImagesQuery, type PlaceImagesClientPort } from './saved-place-images-query';

export {naverPublicationCurrent, withoutNaverLibraryKeywords, withoutNaverKeywords} from './naver-direct-visibility';
export type {NaverPublication, NaverVisibilitySnapshot, NativePlaceImagesReadResult} from './naver-direct-visibility';

export type {NativeCommunicationRequest,NativeCommunicationResponse} from './support-request';

export { validateNativeRecommendationInput } from './recommendation-request/contract';
export type { NativeRecommendationInput, NativeRecommendationScope, NativeRecommendationCategory,
  NativeRecommendationItem, NativeRecommendationValue, NativeRecommendationResult, NativeRecommendationField } from './recommendation-request/contract';

export { normalizeNativePreference, validNativePreference } from './recommendation-preference-request/contract';
export type { NativePreferenceRequest, NativePreferenceResult } from './recommendation-preference-request/contract';
export type { NativeNaverImportResponse } from './naver-bookmark-import-request';
export { enrichmentIntentLabel, useEnrichmentIntentObservation, type NativeEnrichmentIntentClient } from './enrichment-intent-client';

export {readNativePublicApiOrigin} from './auth-config';
export type { NativeDayRecommendationResult } from './recommendation-request/request';
export { prepareNativeDayMutation, type NativeDayMutationSnapshot } from './course-schedule-request/request';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
