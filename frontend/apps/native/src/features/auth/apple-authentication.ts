/** The OS proof is used only for the current attempt, never as account authority. */
export interface NativeAppleAuthenticationPort {
  isAvailable(): Promise<boolean>;
  authenticate(input: {
    readonly state: string;
    readonly nonce: string;
  }): Promise<
    | { readonly kind: 'cancelled' }
    | { readonly kind: 'revoked' }
    | {
        readonly kind: 'credential';
        readonly state: string | null;
        readonly authorizationCode: string;
        readonly identityToken: string;
      }
  >;
  subscribeRevocation(listener: () => void): () => void;
}
