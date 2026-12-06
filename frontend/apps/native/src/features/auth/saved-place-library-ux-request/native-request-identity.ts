import { NEUTRAL_PLACE_HEADER, type PlaceEffectiveProfile } from '@pinpop/shared';
import { requireNormalizedOrigin } from '../auth-url';
import { nativeAccessAuthorization } from '../native-access-token';

export interface NativePrivateRequestDependencies {
  readonly apiOrigin: string;
  readonly fetch: typeof fetch;
  readonly placeProfile?: PlaceEffectiveProfile;
}

/** Kept inside Auth. Neither the token nor provider origin reaches feature ports. */
export function nativeRequestIdentity(
  dependencies: NativePrivateRequestDependencies,
  accessToken: string,
) {
  return {
    placeHeaders: dependencies.placeProfile === 'NAVER_V1' ? NEUTRAL_PLACE_HEADER : {},
    origin: requireNormalizedOrigin(dependencies.apiOrigin, 'api'),
    authorization: nativeAccessAuthorization(accessToken),
  };
}
