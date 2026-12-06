
export type KakaoNativeAvailability = 'available' | 'unavailable' | 'busy';
export type KakaoNativeResult =
  | { readonly kind: 'credential'; readonly accessToken: string }
  | { readonly kind: 'cancelled' | 'launch-unavailable' | 'failed' | 'busy' };

export interface PinPopKakaoLoginModule {
  availability(): Promise<KakaoNativeAvailability>;
  authenticate(attemptId: string): Promise<KakaoNativeResult>;
  cancel(attemptId: string): Promise<void>;
}

export function getPinPopKakaoLoginModule(): PinPopKakaoLoginModule | null {
  try {
    const { requireOptionalNativeModule } = require('expo') as typeof import('expo');
    return requireOptionalNativeModule<PinPopKakaoLoginModule>('PinPopKakaoLogin');
  } catch { return null; }
}
