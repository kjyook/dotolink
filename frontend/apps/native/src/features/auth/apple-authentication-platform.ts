import * as AppleAuthentication from 'expo-apple-authentication';
import type { NativeAppleAuthenticationPort } from './apple-authentication';

export function createAppleAuthenticationPort(
  platform: string,
): NativeAppleAuthenticationPort | undefined {
  if (platform !== 'ios') return undefined;
  return {
    isAvailable: () => AppleAuthentication.isAvailableAsync(),
    subscribeRevocation: (listener) => {
      const subscription = AppleAuthentication.addRevokeListener(listener);
      return () => subscription.remove();
    },
    authenticate: async ({ state, nonce }) => {
      try {
        const credential = await AppleAuthentication.signInAsync({
          requestedScopes: [AppleAuthentication.AppleAuthenticationScope.EMAIL],
          state,
          nonce,
        });
        // Raw OS identity is transient and never sent to the API or retained in the vault.
        try {
          const status = await AppleAuthentication.getCredentialStateAsync(credential.user);
          if (
            status === AppleAuthentication.AppleAuthenticationCredentialState.REVOKED ||
            status === AppleAuthentication.AppleAuthenticationCredentialState.NOT_FOUND ||
            status === AppleAuthentication.AppleAuthenticationCredentialState.TRANSFERRED
          ) {
            return { kind: 'revoked' };
          }
        } catch {
          // Simulator / lookup failures do not establish revocation. Backend verifies proof.
        }
        if (credential.authorizationCode === null || credential.identityToken === null) {
          throw new Error('Apple credential unavailable');
        }
        return {
          kind: 'credential',
          state: credential.state,
          authorizationCode: credential.authorizationCode,
          identityToken: credential.identityToken,
        };
      } catch (error) {
        if (
          typeof error === 'object' &&
          error !== null &&
          'code' in error &&
          error.code === 'ERR_REQUEST_CANCELED'
        ) {
          return { kind: 'cancelled' };
        }
        throw new Error('Apple authentication unavailable');
      }
    },
  };
}
