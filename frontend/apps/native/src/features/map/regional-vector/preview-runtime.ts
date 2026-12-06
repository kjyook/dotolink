import { Platform } from 'react-native';
import { artPreviewRuntime } from './art-preview';
/** Expo statically embeds these public selectors; build target is enforced by app.config/Xcode. */
export const currentArtPreview = () => artPreviewRuntime({
  EXPO_PUBLIC_PINPOP_ART_SOURCE: process.env.EXPO_PUBLIC_PINPOP_ART_SOURCE,
  EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN: process.env.EXPO_PUBLIC_PINPOP_ART_PREVIEW_ORIGIN,
  EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION: process.env.EXPO_PUBLIC_PINPOP_ART_PREVIEW_REGION,
  EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO: process.env.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO,
}, Platform.OS, typeof __DEV__ === 'undefined' || __DEV__);
