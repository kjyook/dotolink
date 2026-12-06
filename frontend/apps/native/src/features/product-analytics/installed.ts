import { Platform } from 'react-native';
import { measurementConfig } from './config';
import { ProductAnalytics } from './product-analytics';

const config = measurementConfig({
  platform: Platform.OS,
  mixpanelToken: process.env.EXPO_PUBLIC_MIXPANEL_TOKEN,
  mixpanelRegion: process.env.EXPO_PUBLIC_MIXPANEL_REGION,
  tenjinIosKey: process.env.EXPO_PUBLIC_TENJIN_IOS_API_KEY,
  tenjinAndroidKey: process.env.EXPO_PUBLIC_TENJIN_ANDROID_API_KEY,
});
let appVersion = 'unknown';

/** Importing this entry does not load or initialize either SDK. */
export const productAnalytics = new ProductAnalytics({
  platform: config.platform ?? 'ios',
  appVersion: () => appVersion,
  mixpanel:
    config.mixpanelToken && config.serverURL
      ? async (eligible) => {
          const [{ Mixpanel }, { default: storage }, { default: constants }] = await Promise.all([
            import('mixpanel-react-native'),
            import('@react-native-async-storage/async-storage'),
            import('expo-constants'),
          ]);
          if (!eligible()) return null;
          appVersion = constants.expoConfig?.version ?? 'unknown';
          const sdk = new Mixpanel(config.mixpanelToken!, false, false, storage);
          sdk.setServerURL(config.serverURL!);
          sdk.setUseIpAddressForGeolocation(false);
          await sdk.init(false, {}, config.serverURL!, false, { enabled: false });
          return {
            track: (name, properties) => sdk.track(name, properties),
            flush: () => sdk.flush(),
          };
        }
      : undefined,
  tenjin: config.tenjinKey
    ? async (eligible) => {
        const { default: sdk } = await import('react-native-tenjin');
        if (!eligible()) return null;
        sdk.initialize(config.tenjinKey!);
        if (config.platform === 'android') sdk.setAppStore('googleplay');
        sdk.connect();
        return {
          track: (name) => sdk.eventWithName(name),
          connect: () => sdk.connect(),
        };
      }
    : undefined,
});
