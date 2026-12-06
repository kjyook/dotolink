import { assetFailure } from './delivery-manifest';
export interface MyHomeAssetConfig {
  readonly mode: 'cdn' | 'local';
  readonly origin: string;
}
export interface MyHomeAssetEnvironment {
  readonly EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED?: string;
  readonly EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE?: string;
  readonly EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL?: string;
}
export function myHomeAssetConfig(
  environment: MyHomeAssetEnvironment,
  allowLocal: boolean,
): MyHomeAssetConfig | null {
  if (environment.EXPO_PUBLIC_PINPOP_MY_HOME_ENABLED !== '1') return null;
  const mode = environment.EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_MODE;
  const value = environment.EXPO_PUBLIC_PINPOP_MY_HOME_ASSET_BASE_URL;
  if (!value || (mode !== 'cdn' && mode !== 'local')) return assetFailure('configuration');
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    return assetFailure('configuration');
  }
  if (
    url.origin !== value ||
    url.username ||
    url.password ||
    url.pathname !== '/' ||
    url.search ||
    url.hash
  )
    return assetFailure('configuration');
  if (mode === 'cdn') {
    if (url.protocol !== 'https:' || url.port || !/^[a-z0-9]+\.cloudfront\.net$/.test(url.hostname))
      return assetFailure('configuration');
  } else {
    const octets = url.hostname.split('.').map(Number);
    const ipv4 =
      octets.length === 4 &&
      octets.every(
        (x, i) =>
          Number.isInteger(x) && x >= 0 && x <= 255 && String(x) === url.hostname.split('.')[i],
      );
    const local =
      url.hostname === 'localhost' ||
      url.hostname === '[::1]' ||
      (ipv4 &&
        (octets[0] === 127 ||
          octets[0] === 10 ||
          (octets[0] === 192 && octets[1] === 168) ||
          (octets[0] === 172 && octets[1]! >= 16 && octets[1]! <= 31)));
    if (!allowLocal || !local || url.protocol !== 'http:') return assetFailure('configuration');
  }
  return Object.freeze({ mode, origin: url.origin });
}
