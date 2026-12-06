const { getDefaultConfig } = require('expo/metro-config');
const { withNativeWind } = require('nativewind/metro');

const config = getDefaultConfig(__dirname);
const nativeWindConfig = withNativeWind(config, { input: './global.css' });

if (process.env.PINPOP_EMBEDDED_DEV_BUNDLE) {
  throw new Error('Embedded development socket shims are unsupported; use the explicit local-demo Release profile');
}

module.exports = nativeWindConfig;
