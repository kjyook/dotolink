import {parseYoutubeVideoUrl} from '@pinpop/shared';
import type { PreviewEntryRejectionReason } from '../url-preview';

export const MAX_SHARED_TEXT_BYTES = 8_192;
export const MAX_SHARED_URL_BYTES = 2_048;

export interface ExpoRawSharedPayload {
  readonly mimeType?: unknown;
  readonly shareType?: unknown;
  readonly value?: unknown;
}

// PP-108 R3a: 진입 계약은 url-preview가 소유하고 share-intent가 이를 소비합니다.
export type ShareIntakeFailure = PreviewEntryRejectionReason;

export type ShareIntakeResult =
  | { readonly kind: 'ACCEPTED_URL'; readonly url: string }
  | { readonly kind: 'REJECTED'; readonly reason: ShareIntakeFailure };

const REJECTED = (reason: ShareIntakeFailure): ShareIntakeResult => ({
  kind: 'REJECTED',
  reason,
});

function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).byteLength;
}

function validateUrlCandidate(candidate: string): ShareIntakeResult {
  const byteLength = utf8ByteLength(candidate);
  if (byteLength === 0 || byteLength > MAX_SHARED_URL_BYTES) {
    return REJECTED('INVALID_URL');
  }

  try {
    const parsed = new URL(candidate);
    if (
      parsed.protocol !== 'https:' ||
      parsed.hostname.length === 0 ||
      parsed.username.length > 0 ||
      parsed.password.length > 0 ||
      (['youtube.com', 'www.youtube.com', 'm.youtube.com', 'youtu.be'].includes(parsed.hostname)
        && parseYoutubeVideoUrl(candidate) === null)
    ) {
      return REJECTED('INVALID_URL');
    }
  } catch {
    return REJECTED('INVALID_URL');
  }

  return {
    kind: 'ACCEPTED_URL',
    url: candidate,
  };
}

function normalizeTextPayload(rawText: string): ShareIntakeResult {
  if (utf8ByteLength(rawText) > MAX_SHARED_TEXT_BYTES) {
    return REJECTED('PAYLOAD_TOO_LARGE');
  }

  const candidates = rawText
    .split(/\s+/u)
    .filter((token) => token.length > 0)
    .filter((token) => /^[A-Za-z][A-Za-z0-9+.-]*:\/\//u.test(token));

  if (candidates.length === 0) {
    return REJECTED('NO_URL_FOUND');
  }
  if (candidates.length > 1) {
    return REJECTED('MULTIPLE_URLS');
  }

  return validateUrlCandidate(candidates[0]!);
}

export function normalizeSharedPayloads(
  payloads: readonly ExpoRawSharedPayload[],
): ShareIntakeResult {
  if (payloads.length === 0) {
    return REJECTED('EMPTY_PAYLOAD');
  }
  if (payloads.length > 1) {
    return REJECTED('MULTIPLE_URLS');
  }

  const payload = payloads[0]!;
  const shareType = payload.shareType === undefined ? 'text' : payload.shareType;
  const value = payload.value === undefined ? '' : payload.value;

  if (typeof value !== 'string' || value.length === 0) {
    return REJECTED('UNSUPPORTED_PAYLOAD');
  }

  if (shareType === 'url') {
    const candidate = value.trim();
    if (candidate.length === 0) {
      return REJECTED('UNSUPPORTED_PAYLOAD');
    }
    return validateUrlCandidate(candidate);
  }

  if (shareType === 'text') {
    return normalizeTextPayload(value);
  }

  return REJECTED('UNSUPPORTED_PAYLOAD');
}
