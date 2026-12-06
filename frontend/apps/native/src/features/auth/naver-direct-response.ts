import {
  NAVER_DIRECT_DETAIL_MAX_BYTES,
  createNaverDirectDetailBodyBuffer,
  parseNaverReviewSavedPlaceDetail,
  type SavedPlaceCardDetailResponseHeadAdmission,
  type SavedPlaceCardDetailResponseHeadInput,
} from '@pinpop/shared/saved-place-card-detail-client';
import { decodeNaverDirectJson } from '@pinpop/shared/saved-place-card-query';

const object = (value: unknown): Record<string, unknown> | undefined =>
  typeof value === 'object' && value !== null && !Array.isArray(value)
    ? value as Record<string, unknown> : undefined;

/** Discover only the first epoch; the complete strict parser still owns all wire validation. */
export function nativeNaverResponseEpoch(bytes: Uint8Array, kind: 'detail' | 'images'): string {
  const root = object(decodeNaverDirectJson(bytes,
    kind === 'detail' ? NAVER_DIRECT_DETAIL_MAX_BYTES.outer : 131_072).value);
  const value = kind === 'images' ? root?.dataEpoch
    : object(object(object(root?.detail)?.detail)?.place)?.dataEpoch;
  if (typeof value !== 'string') throw new Error('Missing Naver response epoch');
  return value;
}

export function parseNativeNaverDirectDetail(
  bytes: Uint8Array, cardId: string, path: string, expectedEpoch: string | null = null,
) {
  return parseNaverReviewSavedPlaceDetail(bytes, cardId, path,
    expectedEpoch ?? nativeNaverResponseEpoch(bytes, 'detail'));
}

export function admitNativeNaverDirectDetailHead(
  input: Omit<SavedPlaceCardDetailResponseHeadInput, 'projection' | 'version'>,
): SavedPlaceCardDetailResponseHeadAdmission {
  const invalid = {kind: 'INVALID_RESPONSE', failure: {kind: 'INVALID_RESPONSE', retryable: false}} as const;
  if (input.redirected || input.responseUrl !== input.expectedResolvedUrl) return invalid;
  const success = input.status === 200;
  if (!success && (input.status < 400 || input.status > 599)) return invalid;
  const type = input.contentType;
  if (type === null || /[\u0000-\u001f\u007f,]/u.test(type)) return invalid;
  const parts = type.split(';').map(part => part.trim().toLowerCase());
  if (parts[0] !== (success ? 'application/json' : 'application/problem+json') ||
      parts.length > 2 || parts.length === 2 && !/^charset=(?:utf-8|"utf-8")$/.test(parts[1]!)) return invalid;
  try { createNaverDirectDetailBodyBuffer(success ? 'success' : 'problem', input.contentLength); }
  catch { return invalid; }
  return success ? {kind: 'SUCCESS', bodyLimitBytes: NAVER_DIRECT_DETAIL_MAX_BYTES.outer}
    : {kind: 'PROBLEM', bodyLimitBytes: NAVER_DIRECT_DETAIL_MAX_BYTES.problem};
}
