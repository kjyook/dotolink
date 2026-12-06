import type { KakaoNativeAvailability, KakaoNativeResult } from '../../../modules/pinpop-kakao-login';

export interface NativeKakaoAuthenticationOperation {
  readonly result: Promise<KakaoNativeResult>;
  cancel(): Promise<void>;
}
export interface NativeKakaoAuthenticationPort {
  availability(): Promise<KakaoNativeAvailability>;
  authenticate(): NativeKakaoAuthenticationOperation;
}
