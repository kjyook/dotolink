import {SOCIAL_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT_HEADER} from '@pinpop/shared/extraction-job';
import {parseSocialNaverReviewSavedPlaceDetail, parseSocialSavedPlaceDetail, parseTikTokNaverReviewSavedPlaceDetail,
  parseTikTokSavedPlaceDetail, type SocialSavedPlaceDetail, type TikTokSavedPlaceDetail} from '@pinpop/shared/saved-place-card-detail-client';
import type {NativeSocialSourceCapabilities} from '../extraction-jobs/extraction-job-request';
import { admitNativeNaverDirectDetailHead, nativeNaverResponseEpoch, parseNativeNaverDirectDetail } from './naver-direct-response';
import { NAVER_REVIEW_DETAIL_SELECTOR as NAVER_DIRECT_DETAIL_SELECTOR, parseNaverDirectDetailProblem, type AnyNaverDirectSavedPlaceDetail as NaverDirectSavedPlaceDetail } from '@pinpop/shared/saved-place-card-detail-client';
import {NEUTRAL_PLACE_HEADER} from '@pinpop/shared';
import {parseNeutralSavedPlaceDetail, parseNeutralDetailProblem, admitClientDetailIdentity, type ClientSavedPlaceDetailInput} from '@pinpop/shared/saved-place-card-detail-client';
import type { PlaceEffectiveProfile } from '@pinpop/shared';
import { nativeMapSearchEnabled } from './map-search-visit-request';
import {
  AUTH_ACCESS_TOKEN_PREFIX,
  decodeAuthJson,
  parseAuthProblem,
  type AuthProblem,
} from '@pinpop/shared/auth';
import {
  decodeSavedPlaceCardQueryJson,
  parseSavedPlaceCardDetailDescriptionProjection,
  SAVED_PLACE_CARD_MAP_FIRST_HEADER,
  SAVED_PLACE_CARD_MAP_FIRST_DESCRIPTION_SELECTOR,
  parseSavedPlaceCardQueryProblem,
} from '@pinpop/shared/saved-place-card-query';
import {
  SAVED_PLACE_CARD_DETAIL_REQUEST_ACCEPT,
  SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS,
  admitSavedPlaceCardDetailResponseHead,
  admitSavedPlaceCardDetailResponseIdentity,
  admitSavedPlaceCardDetailStreamChunk,
  buildSavedPlaceCardDetailRequestPath,
  classifySavedPlaceCardDetailBodyReadFailure,
} from '@pinpop/shared/saved-place-card-detail-client';

import { NativeAuthApiFailure } from './auth-api';
import { requireNormalizedOrigin } from './auth-url';

const ACCESS_TOKEN = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const EXPO_REDIRECT_ERROR = "fetch failed: Redirect is not allowed when redirect mode is 'error'";

export type AuthenticatedNativeSavedPlaceCardDetailResult =
  | Readonly<{ kind: 'tiktok-detail'; detail: TikTokSavedPlaceDetail; naverDirect?: ReturnType<typeof parseTikTokNaverReviewSavedPlaceDetail> }>
  | Readonly<{ kind: 'social-detail'; detail: SocialSavedPlaceDetail; naverDirect?: ReturnType<typeof parseSocialNaverReviewSavedPlaceDetail> }>
  | Readonly<{ kind: 'detail'; result: ClientSavedPlaceDetailInput; naverDirect?: NaverDirectSavedPlaceDetail; problem?: ReturnType<typeof parseNeutralDetailProblem> | ReturnType<typeof parseNaverDirectDetailProblem> }>
  | Readonly<{
      kind: 'auth-problem';
      problem: AuthProblem;
      retryAfterSeconds: number | null;
    }>;

export class NativeSavedPlaceCardDetailRequestAborted extends Error {
  constructor() {
    super('Native saved-place card detail request was cancelled');
    this.name = 'NativeSavedPlaceCardDetailRequestAborted';
  }
}

class DetailBodyFailure extends Error {
  constructor(readonly outcome: 'BODY_INTERRUPTED' | 'DECLARED_OR_STREAMED_OVERSIZE') {
    super(outcome);
  }
}

function authorization(accessToken: string): string {
  if (
    !accessToken.startsWith(AUTH_ACCESS_TOKEN_PREFIX) ||
    !ACCESS_TOKEN.test(accessToken.slice(AUTH_ACCESS_TOKEN_PREFIX.length))
  ) {
    throw new NativeAuthApiFailure('contract');
  }
  return `Bearer ${accessToken}`;
}

function failure(outcome: Parameters<typeof classifySavedPlaceCardDetailBodyReadFailure>[0]) {
  const classified = classifySavedPlaceCardDetailBodyReadFailure(outcome);
  if (classified === null) throw new NativeSavedPlaceCardDetailRequestAborted();
  return {
    kind: 'detail',
    result: { kind: 'DETAIL_REQUEST_FAILURE', failure: classified },
  } as const;
}

function invalidResponse() {
  return {
    kind: 'detail',
    result: {
      kind: 'DETAIL_REQUEST_FAILURE',
      failure: { kind: 'INVALID_RESPONSE', retryable: false },
    },
  } as const;
}

function isPinnedExpoRedirectError(error: unknown): boolean {
  return error instanceof Error && error.message === EXPO_REDIRECT_ERROR;
}

async function readBounded(response: Response, limit: number): Promise<Uint8Array> {
  const stream = response.body;
  if (stream === null || stream === undefined || typeof stream.getReader !== 'function') {
    let buffer: ArrayBuffer;
    try {
      buffer = await response.arrayBuffer();
    } catch {
      throw new DetailBodyFailure('BODY_INTERRUPTED');
    }
    const bytes = new Uint8Array(buffer);
    const admitted = admitSavedPlaceCardDetailStreamChunk({
      receivedBytesBefore: 0,
      nextChunkBytes: bytes.byteLength,
      bodyLimitBytes: limit as 8_192 | 262_144 | 1_048_576 | 2_097_152,
    });
    if (admitted.kind === 'INVALID_RESPONSE') {
      throw new DetailBodyFailure('DECLARED_OR_STREAMED_OVERSIZE');
    }
    return bytes;
  }
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let receivedBytes = 0;
  try {
    for (;;) {
      const read = await reader.read();
      if (read.done) break;
      const admitted = admitSavedPlaceCardDetailStreamChunk({
        receivedBytesBefore: receivedBytes,
        nextChunkBytes: read.value.byteLength,
        bodyLimitBytes: limit as 8_192 | 262_144 | 1_048_576 | 2_097_152,
      });
      if (admitted.kind === 'INVALID_RESPONSE') {
        try {
          await reader.cancel();
        } catch {
          // The byte-cap verdict is already final; cancellation failure cannot weaken it.
        }
        throw new DetailBodyFailure('DECLARED_OR_STREAMED_OVERSIZE');
      }
      receivedBytes = admitted.receivedBytes;
      chunks.push(read.value);
    }
  } catch (error) {
    if (error instanceof DetailBodyFailure) throw error;
    throw new DetailBodyFailure('BODY_INTERRUPTED');
  }
  const bytes = new Uint8Array(receivedBytes);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

function retryAfterSeconds(response: Response): number | null {
  if (response.status !== 429) return null;
  return response.headers.get('Retry-After') === '60' ? 60 : null;
}

export class AuthenticatedNativeSavedPlaceCardDetailRequester {
  private readonly origin: string;

  constructor(private readonly dependencies: Readonly<{ apiOrigin: string; fetch: typeof fetch; placeProfile?: PlaceEffectiveProfile; naverDirectEnrichmentEnabled?: boolean;
    socialCapabilities?: NativeSocialSourceCapabilities }>) {
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
  }

  async request(
    accessToken: string,
    path: string,
    expectedCanonicalCardId: string,
    externalSignal?: AbortSignal,
    expectedEpoch: string | null = null,
  ): Promise<AuthenticatedNativeSavedPlaceCardDetailResult> {
    if (externalSignal?.aborted) throw new NativeSavedPlaceCardDetailRequestAborted();
    if (path !== buildSavedPlaceCardDetailRequestPath(expectedCanonicalCardId)) {
      return {
        kind: 'detail',
        result: {
          kind: 'DETAIL_REQUEST_FAILURE',
          failure: { kind: 'INVALID_RESPONSE', retryable: false },
        },
      };
    }
    const neutral = this.dependencies.placeProfile === 'NAVER_V1';
    const sourceSelector = neutral ? (await this.dependencies.socialCapabilities?.read())?.selector ?? TIKTOK_SOURCE_CONTRACT : null;
    if (externalSignal?.aborted) throw new NativeSavedPlaceCardDetailRequestAborted();
    const direct = neutral && this.dependencies.naverDirectEnrichmentEnabled === true;
    const mapAware = neutral || nativeMapSearchEnabled();
    const useV3 =
      mapAware || process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true';
    const requestPath = mapAware
      ? `/api/v2/saved-place-card-details/${expectedCanonicalCardId}?includeMapSaved=true`
      : useV3
        ? `/api/v2/saved-place-card-details/${expectedCanonicalCardId}`
        : path;
    const controller = new AbortController();
    let timedOut = false;
    const abortFromCaller = () => controller.abort();
    externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
    const timeout = globalThis.setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS);
    const target = `${this.origin}${requestPath}`;

    try {
      let response: Response;
      try {
        response = await this.dependencies.fetch(target, {
          cache: 'no-store',
          credentials: 'omit',
          headers: {
            ...(sourceSelector ? {...NEUTRAL_PLACE_HEADER, [TIKTOK_SOURCE_CONTRACT_HEADER]: sourceSelector} : {}),
            Accept: SAVED_PLACE_CARD_DETAIL_REQUEST_ACCEPT,
            [SAVED_PLACE_CARD_MAP_FIRST_HEADER]: direct ? NAVER_DIRECT_DETAIL_SELECTOR : SAVED_PLACE_CARD_MAP_FIRST_DESCRIPTION_SELECTOR,
            Authorization: authorization(accessToken),
          },
          method: 'GET',
          redirect: 'error',
          signal: controller.signal,
        });
      } catch (error) {
        if (externalSignal?.aborted) throw new NativeSavedPlaceCardDetailRequestAborted();
        if (timedOut) return failure('DEADLINE');
        if (isPinnedExpoRedirectError(error)) {
          controller.abort();
          return invalidResponse();
        }
        return failure('NETWORK');
      }
      if (externalSignal?.aborted) throw new NativeSavedPlaceCardDetailRequestAborted();
      if (timedOut || controller.signal.aborted) return failure('DEADLINE');

      const responseHead = {
        version: useV3 ? 3 : 2,
        projection: SAVED_PLACE_CARD_MAP_FIRST_DESCRIPTION_SELECTOR,
        status: response.status,
        redirected: response.redirected,
        responseUrl: response.url,
        expectedResolvedUrl: target,
        contentType: response.headers.get('Content-Type'),
        contentLength: response.headers.get('Content-Length'),
      } as const;
      const head = direct ? admitNativeNaverDirectDetailHead(responseHead)
        : admitSavedPlaceCardDetailResponseHead(responseHead);
      if (head.kind === 'INVALID_RESPONSE') {
        controller.abort();
        return {
          kind: 'detail',
          result: { kind: 'DETAIL_REQUEST_FAILURE', failure: head.failure },
        };
      }

      let bytes: Uint8Array;
      try {
        bytes = await readBounded(response, head.bodyLimitBytes);
      } catch (error) {
        if (externalSignal?.aborted) throw new NativeSavedPlaceCardDetailRequestAborted();
        controller.abort();
        if (timedOut) return failure('DEADLINE');
        return failure(error instanceof DetailBodyFailure ? error.outcome : 'BODY_INTERRUPTED');
      }
      if (externalSignal?.aborted) throw new NativeSavedPlaceCardDetailRequestAborted();
      if (timedOut || controller.signal.aborted) return failure('DEADLINE');

      if (head.kind === 'SUCCESS') {
        try {
          const source = neutral ? response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER) : null;
          if (source !== null && source !== sourceSelector || sourceSelector === SOCIAL_SOURCE_CONTRACT && source !== sourceSelector) {
            return failure('MALFORMED_JSON_OR_CONTRACT');
          }
          if (source === SOCIAL_SOURCE_CONTRACT) {
            if (direct) {
              const naverDirect = parseSocialNaverReviewSavedPlaceDetail(bytes, expectedCanonicalCardId,
                requestPath.split('?')[0]!, expectedEpoch ?? nativeNaverResponseEpoch(bytes, 'detail'));
              return {kind: 'social-detail', detail: naverDirect.detail, naverDirect};
            }
            return {kind: 'social-detail',
              detail: parseSocialSavedPlaceDetail(decodeSavedPlaceCardQueryJson(bytes), expectedCanonicalCardId)};
          }
          if (source === TIKTOK_SOURCE_CONTRACT) {
            if (direct) {
              const naverDirect = parseTikTokNaverReviewSavedPlaceDetail(bytes, expectedCanonicalCardId,
                requestPath.split('?')[0]!, expectedEpoch ?? nativeNaverResponseEpoch(bytes, 'detail'));
              return {kind: 'tiktok-detail', detail: naverDirect.detail, naverDirect};
            }
            const detail = parseTikTokSavedPlaceDetail(decodeSavedPlaceCardQueryJson(bytes), expectedCanonicalCardId);
            return {kind: 'tiktok-detail', detail};
          }
          if (direct) {
            const naverDirect = parseNativeNaverDirectDetail(bytes, expectedCanonicalCardId,
              requestPath.split('?')[0]!, expectedEpoch);
            return {kind: 'detail', result: admitClientDetailIdentity(naverDirect.detail, expectedCanonicalCardId), naverDirect};
          }
          const decoded = decodeSavedPlaceCardQueryJson(bytes);
          if (neutral && typeof decoded === 'object' && decoded !== null && 'schemaVersion' in decoded && decoded.schemaVersion === 'saved-place-detail.neutral.v2') return {kind: 'detail', result: admitClientDetailIdentity(parseNeutralSavedPlaceDetail(decoded, expectedCanonicalCardId), expectedCanonicalCardId)};
          const parsed = parseSavedPlaceCardDetailDescriptionProjection(decoded, mapAware ? 5 : useV3 ? 3 : 2, bytes.byteLength);
          return {
            kind: 'detail',
            result: admitSavedPlaceCardDetailResponseIdentity(parsed, expectedCanonicalCardId),
          };
        } catch {
          return failure('MALFORMED_JSON_OR_CONTRACT');
        }
      }

      let decoded: unknown;
      try {
        decoded = decodeSavedPlaceCardQueryJson(bytes);
      } catch {
        return failure('MALFORMED_JSON_OR_CONTRACT');
      }
      if (direct) {
        try {
          const problem = parseNaverDirectDetailProblem(bytes, response.status);
          return {kind: 'detail', result: {kind: 'DETAIL_REQUEST_FAILURE', failure: {kind: 'HTTP', status: problem.status, retryable: problem.retryable}}, problem};
        } catch { /* Authentication has its own namespace below; never downgrade the resource wire. */ }
      }
      if (neutral && !direct) {try {const problem = parseNeutralDetailProblem(decoded, response.status); return {kind: 'detail', result: {kind: 'DETAIL_REQUEST_FAILURE', failure: {kind: 'HTTP', status: problem.status, retryable: false}}, problem};} catch {/* Resource namespace remains separate from PinPop authentication. */}}
      try {
        if (direct) throw new Error('No legacy resource fallback');
        const problem = parseSavedPlaceCardQueryProblem(decoded, response.status);
        return {
          kind: 'detail',
          result: {
            kind: 'DETAIL_REQUEST_FAILURE',
            failure: { kind: 'HTTP', status: problem.status, retryable: problem.retryable },
          },
        };
      } catch {
        // Query and Auth problem namespaces are intentionally disjoint.
      }
      try {
        return {
          kind: 'auth-problem',
          problem: parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status),
          retryAfterSeconds: retryAfterSeconds(response),
        };
      } catch {
        return failure('MALFORMED_JSON_OR_CONTRACT');
      }
    } finally {
      globalThis.clearTimeout(timeout);
      externalSignal?.removeEventListener('abort', abortFromCaller);
    }
  }
}
