import {
  buildMapTilerStyleUrl,
  resolveMapBasemapConfig,
  type MapBasemapConfigResolution,
} from '@pinpop/shared';

/**
 * Next inlines only literal `process.env.<NAME>` reads at build time, so both
 * variables are read with static dot-access. Bracket access, variable keys,
 * destructuring or a generic lookup helper would pass unit tests and still
 * resolve to `undefined` in the production bundle.
 */
export function readWebBasemapConfig(): MapBasemapConfigResolution {
  return resolveMapBasemapConfig({
    rawMode: process.env.NEXT_PUBLIC_PINPOP_BASEMAP,
    publicApiKey: process.env.NEXT_PUBLIC_MAPTILER_API_KEY,
    providerRequestsAllowed: true,
  });
}

/**
 * The keyed style URL is built only after a `provider` resolution, so a
 * missing, invalid or unsafe configuration can never reach the renderer with a
 * key. The returned string is the only place the key exists outside this
 * module and it is handed straight to MapLibre without being stored in React
 * state, copy or diagnostics.
 */
export function readWebMapTilerStyleUrl(
  resolution: MapBasemapConfigResolution,
): string | null {
  if (resolution.kind !== 'provider') {
    return null;
  }

  return buildMapTilerStyleUrl(process.env.NEXT_PUBLIC_MAPTILER_API_KEY ?? '');
}
