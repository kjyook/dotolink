import { resolveMapBasemapConfig, type MapBasemapConfigResolution } from '@pinpop/shared';

/**
 * R10 fail-closed runtime gate. A debug build must never reach the provider, so
 * the check requires a positive `__DEV__ === false` instead of merely "not
 * true": an environment that does not define `__DEV__` at all is unknown, not
 * release-like, and is closed to the provider as well.
 *
 * `globalThis` is read rather than the bare `__DEV__` identifier so the module
 * is importable outside a React Native runtime; React Native defines the flag on
 * the global object, so the release build reads the same value either way.
 */
export function isReleaseSafeRuntime(): boolean {
  return (globalThis as { __DEV__?: boolean }).__DEV__ === false;
}

/**
 * Metro inlines only literal `process.env.<NAME>` reads at bundle time, so both
 * variables are read with static dot-access. Bracket access, variable keys,
 * destructuring or a generic lookup helper would pass these unit tests and still
 * resolve to `undefined` in the iOS and Android bundles.
 */
export function readNativeBasemapConfig(): MapBasemapConfigResolution {
  return resolveMapBasemapConfig({
    rawMode: process.env.EXPO_PUBLIC_PINPOP_BASEMAP,
    publicApiKey: process.env.EXPO_PUBLIC_MAPTILER_API_KEY,
    providerRequestsAllowed: isReleaseSafeRuntime(),
  });
}

/**
 * The normalized key is read only inside the current provider-attempt effect.
 * It is not retained in React state, diagnostics or the transform manager; the
 * app-owned loader builds the one fixed request target on its request-local
 * stack and releases both values when that attempt completes.
 */
export function readNativeMapTilerApiKey(resolution: MapBasemapConfigResolution): string | null {
  if (resolution.kind !== 'provider') {
    return null;
  }

  const normalizedApiKey = (process.env.EXPO_PUBLIC_MAPTILER_API_KEY ?? '').trim();
  return normalizedApiKey === '' ? null : normalizedApiKey;
}
