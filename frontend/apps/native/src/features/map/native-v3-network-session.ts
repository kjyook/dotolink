export interface NativeV3NetworkControl {
  readonly setConnected: (connected: boolean) => void;
}

export interface NativeV3UrlTransformControl {
  readonly addUrlTransform: (options: {
    readonly id: string;
    readonly match: string;
    readonly find: string;
    readonly replace: string;
  }) => string;
  readonly removeUrlTransform: (id: string) => void;
}

export interface NativeV3ZeroNetworkSession {
  readonly release: () => void;
}

export type NativeV3ZeroNetworkSessionResult =
  | {
      readonly kind: 'started';
      readonly session: NativeV3ZeroNetworkSession;
    }
  | { readonly kind: 'rejected' };

export const NATIVE_V3_DEFAULT_STYLE_REDIRECT_ID = 'pinpop-native-v3-default-style-redirect';
export const MAPLIBRE_NATIVE_DEFAULT_STYLE_URL = 'https://demotiles.maplibre.org/style.json';
export const NATIVE_V3_EMPTY_STYLE_DATA_URL =
  'data:application/json,%7B%22version%22%3A8%2C%22sources%22%3A%7B%7D%2C%22layers%22%3A%5B%5D%7D';

const MAPLIBRE_NATIVE_DEFAULT_STYLE_PATTERN = '^https://demotiles\\.maplibre\\.org/style\\.json$';

/**
 * iOS constructs its native map view with MapLibre's remote demo style before
 * React applies the supplied object style. Registering this exact redirect while
 * the development validation surface owns the renderer removes that startup
 * request without intercepting provider, tile, sprite or glyph resources.
 */
export function beginNativeV3DefaultStyleRedirect(
  transforms: NativeV3UrlTransformControl,
): NativeV3ZeroNetworkSessionResult {
  try {
    transforms.addUrlTransform({
      id: NATIVE_V3_DEFAULT_STYLE_REDIRECT_ID,
      match: MAPLIBRE_NATIVE_DEFAULT_STYLE_PATTERN,
      find: MAPLIBRE_NATIVE_DEFAULT_STYLE_PATTERN,
      replace: NATIVE_V3_EMPTY_STYLE_DATA_URL,
    });
  } catch {
    return { kind: 'rejected' };
  }

  let released = false;

  return {
    kind: 'started',
    session: {
      release: () => {
        if (released) {
          return;
        }

        released = true;

        try {
          transforms.removeUrlTransform(NATIVE_V3_DEFAULT_STYLE_REDIRECT_ID);
        } catch {
          // Keep the exact development-only redirect fail-closed. A process
          // restart resets native transform state; no raw cause escapes.
        }
      },
    },
  };
}

/**
 * Acquires MapLibre's public offline switch before the preview Map mounts.
 * Android applies it to the native resource loader; iOS startup is covered by
 * the exact default-style redirect above.
 */
export function beginNativeV3ZeroNetworkSession(
  network: NativeV3NetworkControl,
): NativeV3ZeroNetworkSessionResult {
  try {
    network.setConnected(false);
  } catch {
    return { kind: 'rejected' };
  }

  let released = false;

  return {
    kind: 'started',
    session: {
      release: () => {
        if (released) {
          return;
        }

        released = true;

        try {
          network.setConnected(true);
        } catch {
          // The preview remains fail-closed if MapLibre cannot reconnect. App
          // restart restores the native module default; no raw cause escapes.
        }
      },
    },
  };
}
