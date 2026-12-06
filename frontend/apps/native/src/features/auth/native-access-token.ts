import { AUTH_ACCESS_TOKEN_PREFIX } from '@pinpop/shared/auth';

const CANONICAL_32_BYTE_BASE64URL = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;

export function isCanonicalNativeAccessToken(value: string): boolean {
  return value.startsWith(AUTH_ACCESS_TOKEN_PREFIX)
    && CANONICAL_32_BYTE_BASE64URL.test(value.slice(AUTH_ACCESS_TOKEN_PREFIX.length));
}

export function nativeAccessAuthorization(value: string): string {
  if (!isCanonicalNativeAccessToken(value)) throw new Error('Invalid Native access token');
  return `Bearer ${value}`;
}
