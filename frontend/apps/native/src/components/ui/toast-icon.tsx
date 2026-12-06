/** Keep Expo's native decoder outside module initialization in Node fixtures. */
export function ToastIcon({ tone }: { readonly tone: 'success' | 'error' }) {
  const { Image } = require('expo-image') as typeof import('expo-image');
  return (
    <Image
      source={
        tone === 'error'
          ? require('./assets/toast-fail.svg')
          : require('./assets/toast-success.svg')
      }
      accessible={false}
      contentFit="contain"
      style={{ width: 14, height: 14 }}
    />
  );
}
