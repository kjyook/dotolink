import { AUTH_REFRESH_REQUEST_ID_PREFIX } from '@pinpop/shared';

export interface NativeAuthCryptoPort {
  randomBytes(length: number): Promise<Uint8Array>;
  sha256(bytes: Uint8Array): Promise<Uint8Array>;
}

const BASE64URL_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';

export function encodeBase64Url(bytes: Uint8Array): string {
  let encoded = '';
  for (let index = 0; index < bytes.length; index += 3) {
    const first = bytes[index] ?? 0;
    const second = bytes[index + 1] ?? 0;
    const third = bytes[index + 2] ?? 0;
    const value = (first << 16) | (second << 8) | third;
    encoded += BASE64URL_ALPHABET[(value >>> 18) & 63];
    encoded += BASE64URL_ALPHABET[(value >>> 12) & 63];
    if (index + 1 < bytes.length) encoded += BASE64URL_ALPHABET[(value >>> 6) & 63];
    if (index + 2 < bytes.length) encoded += BASE64URL_ALPHABET[value & 63];
  }
  return encoded;
}

function ascii(value: string): Uint8Array {
  const bytes = new Uint8Array(value.length);
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code > 0x7f) throw new Error('Native auth verifier must be ASCII');
    bytes[index] = code;
  }
  return bytes;
}

export interface NativeTicketBinding {
  readonly verifier: string;
  readonly challenge: string;
}

export async function createNativeTicketBinding(
  crypto: NativeAuthCryptoPort,
): Promise<NativeTicketBinding> {
  const verifier = encodeBase64Url(await crypto.randomBytes(32));
  if (verifier.length !== 43) throw new Error('Native auth random source returned invalid bytes');
  const challenge = encodeBase64Url(await crypto.sha256(ascii(verifier)));
  if (challenge.length !== 43) throw new Error('Native auth digest returned invalid bytes');
  return { verifier, challenge };
}

export async function createNativeRefreshRequestId(crypto: NativeAuthCryptoPort): Promise<string> {
  const suffix = encodeBase64Url(await crypto.randomBytes(16));
  if (suffix.length !== 22) throw new Error('Native auth random source returned invalid bytes');
  return `${AUTH_REFRESH_REQUEST_ID_PREFIX}${suffix}`;
}

/** Creates the lowercase RFC 4122 UUIDv4 required by conditional private mutations. */
export async function createNativeIdempotencyKey(crypto: NativeAuthCryptoPort): Promise<string> {
  const bytes = Uint8Array.from(await crypto.randomBytes(16));
  if (bytes.byteLength !== 16) throw new Error('Native auth random source returned invalid bytes');
  bytes[6] = ((bytes[6] ?? 0) & 0x0f) | 0x40;
  bytes[8] = ((bytes[8] ?? 0) & 0x3f) | 0x80;
  const hex = [...bytes].map((value) => value.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
