import { NativeRetentionNotificationRequester } from './retention-notification-request';
import {NativeTikTokCreateJournal} from '../extraction-jobs/tiktok-create-journal';
import { createOriginScopedAuthStorage } from './auth-origin-storage';
import { isAndroidLocalDemoRuntime } from './auth-build-target';
import {NativeSupportRequester} from './support-request';
import {NativeSharedEnrichmentRequester} from './shared-enrichment-request';
import { effectivePlaceProfile } from '@pinpop/shared';
import { placeImagesDisplayConfig } from '@pinpop/shared/place-images';
import { NativePlaceImagesRequester } from './place-images-request';
import { createKakaoAuthenticationPort } from './kakao-authentication-platform';
import { createAppleAuthenticationPort } from './apple-authentication-platform';
import { NativeMapSearchVisitRequester } from './map-search-visit-request';
import { AuthenticatedNativeCourseScheduleRequester } from './course-schedule-request';
import { AuthenticatedNativePreferenceRequester } from './recommendation-preference-request/request';
import { AuthenticatedNativeRecommendationRequester } from './recommendation-request/request';
import { AuthenticatedNativeSavedPlaceMapPreviewRequester } from './saved-place-map-preview-request';
import { AuthenticatedNativeSavedPlaceWalkingRouteRequester } from './saved-place-walking-route-request';
import { AuthenticatedNativeSavedPlaceFavoriteRequester } from './saved-place-library-ux-request/request';
import { AuthenticatedNativeSavedPlaceVisitStateRequester } from './saved-place-visit-state-request';
import { AuthenticatedNativeSavedPlaceVisitRecordRequester } from './saved-place-visit-record-request';
import { NativeMyHomeRequester } from './my-home-request';
import { NativeCommunityRequester } from './community-request';
import { NativePetRequester } from './pet-request';
import AsyncStorage from '@react-native-async-storage/async-storage';
import * as Crypto from 'expo-crypto';
import { fetch as expoFetch } from 'expo/fetch';
import * as SecureStore from 'expo-secure-store';
import * as WebBrowser from 'expo-web-browser';
import { Platform } from 'react-native';
import { localNativeAuthCallbackUri } from './auth-url';

import { NativeAuthApi } from './auth-api';
import { AuthenticatedNativeSavedPlaceCardRequester } from './authenticated-resource-request';
import { AuthenticatedNativeSavedPlaceCardDetailRequester } from './saved-place-card-detail-request';
import { AuthenticatedNativeSavedPlaceLibraryRequester } from './saved-place-library-list-request';
import type { NativeAuthCryptoPort } from './auth-crypto';
import {
  NativeAuthConfigViolation,
  requireNativeAuthPlatformConfig,
  type NativeAuthRuntimeConfig,
} from './auth-config';
import { NativeAuthRuntime } from './auth-runtime';
import { NativeAuthVault } from './auth-vault';
import { NativeExtractionJobRequester, NativeSocialSourceCapabilities } from '../extraction-jobs/extraction-job-request';
import { SOCIAL_SOURCE_CONTRACT } from '@pinpop/shared/extraction-job';

const SECURE_STORE_OPTIONS: SecureStore.SecureStoreOptions = {
  keychainAccessible: SecureStore.WHEN_UNLOCKED_THIS_DEVICE_ONLY,
  requireAuthentication: false,
};

const expoNativeAuthCrypto: NativeAuthCryptoPort = {
  randomBytes: (length) => Crypto.getRandomBytesAsync(length),
  sha256: async (bytes) => {
    const owned = Uint8Array.from(bytes);
    return new Uint8Array(await Crypto.digest(Crypto.CryptoDigestAlgorithm.SHA256, owned));
  },
};

export function createNativeAuthPlatformRuntime(
  config: NativeAuthRuntimeConfig,
): NativeAuthRuntime {
  const placeProfile = effectivePlaceProfile(process.env.EXPO_PUBLIC_PINPOP_PLACE_PROFILE, process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED);
  const sharedEnrichmentEnabled = placeProfile === 'NAVER_V1'
    && process.env.EXPO_PUBLIC_PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED === '1'
    && process.env.EXPO_PUBLIC_PINPOP_NAVER_DIRECT_ENRICHMENT_ENABLED === '1'
    && process.env.EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED === '1';
  const naverDirectEnrichmentEnabled = !sharedEnrichmentEnabled && placeProfile === 'NAVER_V1' && process.env.EXPO_PUBLIC_PINPOP_NAVER_DIRECT_ENRICHMENT_ENABLED === '1';
  const androidLocalDemo = isAndroidLocalDemoRuntime(Platform.OS, __DEV__);
  requireNativeAuthPlatformConfig(
    config,
    Platform.OS,
    __DEV__,
    process.env.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO,
    isAndroidLocalDemoRuntime(Platform.OS, __DEV__),
  );
  if (globalThis.fetch !== expoFetch) {
    throw new NativeAuthConfigViolation();
  }
  const socialCapabilities = new NativeSocialSourceCapabilities(config.apiOrigin, expoFetch);
  const secureStore = {
    isAvailable: () => SecureStore.isAvailableAsync(),
    read: (key: string) => SecureStore.getItemAsync(key, SECURE_STORE_OPTIONS),
    write: (key: string, value: string) => SecureStore.setItemAsync(key, value, SECURE_STORE_OPTIONS),
    remove: (key: string) => SecureStore.deleteItemAsync(key, SECURE_STORE_OPTIONS),
  };
  const installMarker = { read: (key: string) => AsyncStorage.getItem(key), write: (key: string, value: string) => AsyncStorage.setItem(key, value) };
  const storage = androidLocalDemo === 'root-env-https-v1'
    ? createOriginScopedAuthStorage(config.apiOrigin, secureStore, installMarker, expoNativeAuthCrypto.sha256)
    : { secureStore, installMarker };
  const vault = new NativeAuthVault(storage.secureStore, storage.installMarker);
  if (placeProfile === 'NAVER_V1') vault.configureExtractionSessionScope({
    digest: text => Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, text),
    createId: () => Crypto.randomUUID(),
  });
  const [iosMajor = 0, iosMinor = 0] = String(Platform.Version).split('.').map(Number);
  const httpsAuthSession = Platform.OS === 'ios' &&
    (iosMajor > 17 || (iosMajor === 17 && iosMinor >= 4));
  let authorizationBrowser: { readonly presentation: number | undefined } | null = null;

  return new NativeAuthRuntime({
    sharedEnrichmentRequester: sharedEnrichmentEnabled ? new NativeSharedEnrichmentRequester({apiOrigin: config.apiOrigin, fetch: expoFetch, placeProfile}) : undefined,
    placeProfile,
    naverDirectEnrichmentEnabled,
    placeProducersEnabled: process.env.EXPO_PUBLIC_PINPOP_ASYNC_EXTRACTION_ENABLED === '1',
    apple: createAppleAuthenticationPort(Platform.OS),
    kakao: createKakaoAuthenticationPort(Platform.OS, config.apiOrigin, __DEV__),
    appleLoginEnabled: process.env.EXPO_PUBLIC_PINPOP_APPLE_LOGIN_ENABLED === '1',
    api: new NativeAuthApi({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch }),
    browser: {
      openAuthorization: async (url, presentation) => {
        authorizationBrowser = null;
        if (config.callbackUri === localNativeAuthCallbackUri || androidLocalDemo === 'root-env-https-v1' || httpsAuthSession) {
          const result = config.callbackUri === localNativeAuthCallbackUri || androidLocalDemo === 'root-env-https-v1'
            ? await WebBrowser.openAuthSessionAsync(url, config.callbackUri)
            : await WebBrowser.openAuthSessionAsync(url, config.callbackUri, {
                preferUniversalLinks: true,
              });
          if (result.type === 'success') return { kind: 'callback', url: result.url };
          // Android foreground/dismiss can win the race with Linking delivery.
          if (Platform.OS === 'android') return 'returned';
          return result.type === 'cancel' || result.type === 'dismiss' ? 'cancelled' : 'opened';
        }
        const browser = { presentation };
        authorizationBrowser = browser;
        try {
          const result = await WebBrowser.openBrowserAsync(url, {
            dismissButtonStyle: 'cancel',
            enableDefaultShareMenuItem: false,
            showInRecents: false,
          });
          return result.type === WebBrowser.WebBrowserResultType.CANCEL ||
            result.type === WebBrowser.WebBrowserResultType.DISMISS
            ? 'cancelled'
            : 'opened';
        } finally {
          if (authorizationBrowser === browser) authorizationBrowser = null;
        }
      },
      dismissAuthorization: async (presentation) => {
        if (Platform.OS !== 'ios' || authorizationBrowser?.presentation !== presentation) return;
        authorizationBrowser = null;
        await WebBrowser.dismissBrowser();
      },
      openPolicy: async (url) => {
        authorizationBrowser = null;
        await WebBrowser.openBrowserAsync(url, {
          dismissButtonStyle: 'close',
          enableDefaultShareMenuItem: false,
          showInRecents: false,
        });
      },
    },
    crypto: expoNativeAuthCrypto,
    callbackUri: config.callbackUri,
    now: Date.now,
    preferenceRequester: new AuthenticatedNativePreferenceRequester({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch }),
    recommendationRequester: new AuthenticatedNativeRecommendationRequester({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch }),
    courseScheduleRequester: new AuthenticatedNativeCourseScheduleRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    savedPlaceMapRequester: new AuthenticatedNativeSavedPlaceMapPreviewRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    placeImagesRequester: placeProfile === 'NAVER_V1' && !naverDirectEnrichmentEnabled ? undefined : new NativePlaceImagesRequester(
      { apiOrigin: config.apiOrigin, fetch: globalThis.fetch, placeProfile, naverDirectEnrichmentEnabled },
      placeImagesDisplayConfig(
        process.env.EXPO_PUBLIC_PINPOP_PLACE_IMAGES_ENABLED,
        process.env.EXPO_PUBLIC_PINPOP_PLACE_IMAGES_PUBLIC_ORIGIN,
      ).origin,
    ),
    savedPlaceWalkingRouteRequester: new AuthenticatedNativeSavedPlaceWalkingRouteRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    savedPlaceFavoriteRequester: new AuthenticatedNativeSavedPlaceFavoriteRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    savedPlaceVisitRequester: new AuthenticatedNativeSavedPlaceVisitStateRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    savedPlaceVisitRecordRequester: new AuthenticatedNativeSavedPlaceVisitRecordRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    mapSearchVisitRequester: new NativeMapSearchVisitRequester({
      sharedEnrichmentEnabled,
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    supportRequester: new NativeSupportRequester({apiOrigin:config.apiOrigin,fetch:globalThis.fetch}),
    communityRequester: new NativeCommunityRequester({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch }),
    petRequester: new NativePetRequester({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch }),
    myHomeRequester: new NativeMyHomeRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    savedPlaceRequester: new AuthenticatedNativeSavedPlaceCardRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
      now: Date.now,
    }),
    savedPlaceDetailRequester: new AuthenticatedNativeSavedPlaceCardDetailRequester({
      socialCapabilities,
      naverDirectEnrichmentEnabled,
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    savedPlaceLibraryRequester: new AuthenticatedNativeSavedPlaceLibraryRequester({
      socialCapabilities,
      sharedEnrichmentEnabled,
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      placeProfile,
    }),
    retentionNotificationRequester: Platform.OS === 'ios' &&
      process.env.EXPO_PUBLIC_PINPOP_RETENTION_NOTIFICATION_ENABLED === '1'
      ? new NativeRetentionNotificationRequester({ apiOrigin: config.apiOrigin, fetch: globalThis.fetch })
      : undefined,
    extractionJobRequester: new NativeExtractionJobRequester({
      apiOrigin: config.apiOrigin,
      fetch: globalThis.fetch,
      capabilityFetch: expoFetch,
      socialCapabilities,
      tiktokCreateJournal: new NativeTikTokCreateJournal(storage.secureStore,
        async scope => 'pinpop.tiktok.create.v1.' + await Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, config.apiOrigin) + '.' + scope),
      youtubeCreateJournal: new NativeTikTokCreateJournal(storage.secureStore,
        async scope => 'pinpop.youtube.create.v1.' + await Crypto.digestStringAsync(Crypto.CryptoDigestAlgorithm.SHA256, config.apiOrigin) + '.' + scope,
        Date.now, SOCIAL_SOURCE_CONTRACT),
      placeProfile,
    }),
    vault,
    webOrigin: config.webOrigin,
  });
}
