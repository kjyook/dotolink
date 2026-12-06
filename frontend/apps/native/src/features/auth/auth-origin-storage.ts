import { requireNormalizedOrigin } from './auth-url';
import { NativeAuthVaultFailure, type NativeSecureStorePort, type NativeInstallMarkerPort } from './auth-vault';

/** Namespace ports rather than rewriting/migrating the existing vault record. */
export function createOriginScopedAuthStorage(
  origin: string, secureStore: NativeSecureStorePort, installMarker: NativeInstallMarkerPort,
  sha256: (bytes: Uint8Array) => Promise<Uint8Array>,
): { secureStore: NativeSecureStorePort; installMarker: NativeInstallMarkerPort } {
  const normalized = requireNormalizedOrigin(origin, 'api');
  let namespace: Promise<string> | undefined;
  const keyFor = async (key: string): Promise<string> => {
    namespace ??= Promise.resolve().then(async () => {
      const bytes = await sha256(Uint8Array.from(normalized, character => character.charCodeAt(0)));
      if (!(bytes instanceof Uint8Array) || bytes.length !== 32) throw new Error();
      return `pinpop.android-root-https.v1.${Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')}.`;
    }).catch(() => { throw new NativeAuthVaultFailure('unavailable'); });
    return (await namespace) + key;
  };
  return {
    secureStore: {
      isAvailable: async () => { await keyFor(''); return secureStore.isAvailable(); },
      read: async key => secureStore.read(await keyFor(key)),
      write: async (key, value) => secureStore.write(await keyFor(key), value),
      remove: async key => secureStore.remove(await keyFor(key)),
    },
    installMarker: {
      read: async key => installMarker.read(await keyFor(key)),
      write: async (key, value) => installMarker.write(await keyFor(key), value),
    },
  };
}
