import { randomUUID } from 'expo-crypto';
import { getPinPopKakaoLoginModule, type KakaoNativeResult } from '../../../modules/pinpop-kakao-login';
import type { NativeKakaoAuthenticationPort } from './kakao-authentication';

export function createKakaoAuthenticationPort(platform: string, apiOrigin: string, development: boolean): NativeKakaoAuthenticationPort | undefined {
  if (development) return undefined;
  const enabled = (platform === 'ios' && apiOrigin.startsWith('https://')) ||
    (platform === 'android' && apiOrigin === 'https://dotolink.example');
  if (!enabled) return undefined;
  const module = getPinPopKakaoLoginModule();
  if (module === null) return undefined;
  return {
    availability: async () => {
      const value = await module.availability();
      if (value !== 'available' && value !== 'unavailable' && value !== 'busy')
        throw new Error('Kakao authentication unavailable');
      return value;
    },
    authenticate: () => {
      const id = randomUUID();
      let cancelled = false;
      let settleCancellation!: (result: KakaoNativeResult) => void;
      const cancellation = new Promise<KakaoNativeResult>((resolve) => { settleCancellation = resolve; });
      const result = Promise.race([cancellation, module.authenticate(id).then((value): KakaoNativeResult => {
        if (cancelled) return { kind: 'cancelled' };
        if (value.kind === 'credential') {
          if (Object.keys(value).length !== 2 || typeof value.accessToken !== 'string' || !/^[\x21-\x7e]{1,2048}$/.test(value.accessToken))
            return { kind: 'failed' };
          return { kind: 'credential', accessToken: value.accessToken };
        }
        return ['cancelled', 'launch-unavailable', 'failed', 'busy'].includes(value.kind)
          ? { kind: value.kind } : { kind: 'failed' };
      }, (): KakaoNativeResult => ({ kind: 'failed' }))]);
      return {
        result,
        cancel: async () => {
          cancelled = true;
          settleCancellation({ kind: 'cancelled' });
          // The native coordinator keeps its physical lease until SDK completion.
          await module.cancel(id).catch(() => undefined);
        },
      };
    },
  };
}
