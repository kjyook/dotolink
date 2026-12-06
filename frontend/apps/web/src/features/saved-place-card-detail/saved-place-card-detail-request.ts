import { decodeAuthJson, parseAuthProblem, type AuthProblemCode } from '@pinpop/shared/auth';
import { NEUTRAL_PLACE_HEADER } from '@pinpop/shared';
import {
  TIKTOK_SOURCE_CONTRACT,
  TIKTOK_SOURCE_CONTRACT_HEADER,
} from '@pinpop/shared/extraction-job';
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
  parseNeutralDetailProblem,
  parseNeutralSavedPlaceDetail,
  parseTikTokSavedPlaceDetail,
  parseNaverDirectSavedPlaceDetail,
  parseNaverReviewSavedPlaceDetail,
  parseTikTokNaverDirectSavedPlaceDetail,
  parseTikTokNaverReviewSavedPlaceDetail,
  type TikTokSavedPlaceDetail,
  type ClientSavedPlaceDetailInput,
} from '@pinpop/shared/saved-place-card-detail-client';

export const WEB_NAVER_DETAIL = process.env.NEXT_PUBLIC_PINPOP_PLACE_PROFILE === 'NAVER_V1';

export type WebSavedPlaceCardDetailRequestResult =
  | Readonly<{ kind: 'detail'; result: ClientSavedPlaceDetailInput }>
  | Readonly<{ kind: 'tiktok-detail'; detail: TikTokSavedPlaceDetail }>
  | Readonly<{
      kind: 'auth';
      code: AuthProblemCode;
      retryNotBeforeEpochMs: number | null;
    }>;

export class WebSavedPlaceCardDetailRequestAborted extends Error {
  constructor() {
    super('Web saved-place card detail request was cancelled');
    this.name = 'WebSavedPlaceCardDetailRequestAborted';
  }
}

class BodyFailure extends Error {
  constructor(readonly outcome: 'BODY_INTERRUPTED' | 'DECLARED_OR_STREAMED_OVERSIZE') {
    super(outcome);
  }
}

function failure(outcome: Parameters<typeof classifySavedPlaceCardDetailBodyReadFailure>[0]) {
  const classified = classifySavedPlaceCardDetailBodyReadFailure(outcome);
  if (classified === null) throw new WebSavedPlaceCardDetailRequestAborted();
  return {
    kind: 'detail',
    result: { kind: 'DETAIL_REQUEST_FAILURE', failure: classified },
  } as const;
}

async function readBounded(
  response: Response,
  limit: 8_192 | 262_144 | 1_048_576 | 2_097_152,
): Promise<Uint8Array> {
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let receivedBytes = 0;
  try {
    for (;;) {
      const part = await reader.read();
      if (part.done) break;
      const admitted = admitSavedPlaceCardDetailStreamChunk({
        receivedBytesBefore: receivedBytes,
        nextChunkBytes: part.value.byteLength,
        bodyLimitBytes: limit,
      });
      if (admitted.kind === 'INVALID_RESPONSE') {
        try {
          await reader.cancel();
        } catch {
          // The cap verdict is already final.
        }
        throw new BodyFailure('DECLARED_OR_STREAMED_OVERSIZE');
      }
      receivedBytes = admitted.receivedBytes;
      chunks.push(part.value);
    }
  } catch (error) {
    if (error instanceof BodyFailure) throw error;
    throw new BodyFailure('BODY_INTERRUPTED');
  }
  const bytes = new Uint8Array(receivedBytes);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

function retryNotBeforeEpochMs(response: Response, nowEpochMs: number): number | null {
  return response.status === 429 && response.headers.get('Retry-After') === '60'
    ? nowEpochMs + 60_000
    : null;
}

type EnrichmentSelector = 'naver-direct-v1' | 'naver-direct-v2';

function nestedEpoch(value: unknown): string {
  if (!value || typeof value !== 'object' || !('detail' in value))
    throw new Error('Missing detail envelope');
  const envelope = value.detail;
  if (!envelope || typeof envelope !== 'object' || !('detail' in envelope))
    throw new Error('Missing detail');
  const detail = envelope.detail;
  if (!detail || typeof detail !== 'object' || !('place' in detail))
    throw new Error('Missing place');
  const place = detail.place;
  if (
    !place ||
    typeof place !== 'object' ||
    !('dataEpoch' in place) ||
    typeof place.dataEpoch !== 'string'
  )
    throw new Error('Missing data epoch');
  return place.dataEpoch;
}

export async function requestSavedPlaceCardDetail(
  path: string,
  expectedCanonicalCardId: string,
  externalSignal?: AbortSignal,
  enrichment?: EnrichmentSelector,
): Promise<WebSavedPlaceCardDetailRequestResult> {
  if (
    externalSignal?.aborted ||
    path !== buildSavedPlaceCardDetailRequestPath(expectedCanonicalCardId)
  ) {
    if (externalSignal?.aborted) throw new WebSavedPlaceCardDetailRequestAborted();
    return failure('MALFORMED_JSON_OR_CONTRACT');
  }
  if (enrichment && !WEB_NAVER_DETAIL) return failure('MALFORMED_JSON_OR_CONTRACT');
  const useV3 =
    WEB_NAVER_DETAIL || process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true';
  const requestPath = useV3 ? `/api/v2/saved-place-card-details/${expectedCanonicalCardId}` : path;
  const controller = new AbortController();
  let timedOut = false;
  const abortFromCaller = () => controller.abort();
  externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
  const timeout = window.setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS);
  async function read(sourceIndependent = false): Promise<WebSavedPlaceCardDetailRequestResult> {
    let response: Response;
    try {
      response = await fetch(requestPath, {
        method: 'GET',
        cache: 'no-store',
        credentials: 'same-origin',
        redirect: 'error',
        headers: {
          Accept: SAVED_PLACE_CARD_DETAIL_REQUEST_ACCEPT,
          ...(WEB_NAVER_DETAIL ? NEUTRAL_PLACE_HEADER : {}),
          ...(WEB_NAVER_DETAIL && !sourceIndependent
            ? { [TIKTOK_SOURCE_CONTRACT_HEADER]: TIKTOK_SOURCE_CONTRACT }
            : {}),
          [SAVED_PLACE_CARD_MAP_FIRST_HEADER]:
            enrichment ?? SAVED_PLACE_CARD_MAP_FIRST_DESCRIPTION_SELECTOR,
        },
        signal: controller.signal,
      });
    } catch {
      if (externalSignal?.aborted) throw new WebSavedPlaceCardDetailRequestAborted();
      return failure(timedOut ? 'DEADLINE' : 'NETWORK');
    }
    if (externalSignal?.aborted) throw new WebSavedPlaceCardDetailRequestAborted();
    if (timedOut) return failure('DEADLINE');
    const expectedResolvedUrl = new URL(requestPath, window.location.origin).href;
    const head = admitSavedPlaceCardDetailResponseHead({
      version: useV3 ? 3 : 2,
      projection:
        WEB_NAVER_DETAIL && !enrichment
          ? undefined
          : SAVED_PLACE_CARD_MAP_FIRST_DESCRIPTION_SELECTOR,
      status: response.status,
      redirected: response.redirected,
      responseUrl: response.url,
      expectedResolvedUrl,
      contentType: response.headers.get('Content-Type'),
      contentLength: response.headers.get('Content-Length'),
    });
    if (head.kind === 'INVALID_RESPONSE') {
      controller.abort();
      return { kind: 'detail', result: { kind: 'DETAIL_REQUEST_FAILURE', failure: head.failure } };
    }
    let bytes: Uint8Array;
    try {
      bytes = await readBounded(
        response,
        head.bodyLimitBytes as 8_192 | 262_144 | 1_048_576 | 2_097_152,
      );
    } catch (error) {
      controller.abort();
      if (externalSignal?.aborted) throw new WebSavedPlaceCardDetailRequestAborted();
      return failure(
        timedOut ? 'DEADLINE' : error instanceof BodyFailure ? error.outcome : 'BODY_INTERRUPTED',
      );
    }
    if (externalSignal?.aborted) throw new WebSavedPlaceCardDetailRequestAborted();
    if (timedOut) return failure('DEADLINE');
    if (head.kind === 'SUCCESS') {
      try {
        const decoded = decodeSavedPlaceCardQueryJson(bytes);
        if (WEB_NAVER_DETAIL) {
          const source = response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER);
          if (source !== null && (sourceIndependent || source !== TIKTOK_SOURCE_CONTRACT))
            return failure('MALFORMED_JSON_OR_CONTRACT');
          const cache = response.headers.get('Cache-Control');
          if (!cache?.split(',').some((part) => part.trim().toLowerCase() === 'no-store'))
            return failure('MALFORMED_JSON_OR_CONTRACT');
          if (source === TIKTOK_SOURCE_CONTRACT) {
            if (!/\bprivate\b/i.test(cache)) return failure('MALFORMED_JSON_OR_CONTRACT');
            const detail = enrichment
              ? (enrichment === 'naver-direct-v2'
                  ? parseTikTokNaverReviewSavedPlaceDetail
                  : parseTikTokNaverDirectSavedPlaceDetail)(
                  bytes,
                  expectedCanonicalCardId,
                  requestPath,
                  nestedEpoch(decoded),
                ).detail
              : parseTikTokSavedPlaceDetail(decoded, expectedCanonicalCardId);
            return { kind: 'tiktok-detail', detail };
          }
          if (enrichment) {
            const detail = (
              enrichment === 'naver-direct-v2'
                ? parseNaverReviewSavedPlaceDetail
                : parseNaverDirectSavedPlaceDetail
            )(bytes, expectedCanonicalCardId, requestPath, nestedEpoch(decoded)).detail;
            return { kind: 'detail', result: { kind: 'DETAIL_RESPONSE', response: detail } };
          }
          if (
            !sourceIndependent &&
            typeof decoded === 'object' &&
            decoded !== null &&
            'schemaVersion' in decoded &&
            decoded.schemaVersion === 'saved-place-detail.neutral.v2'
          ) {
            return {
              kind: 'detail',
              result: {
                kind: 'DETAIL_RESPONSE',
                response: parseNeutralSavedPlaceDetail(decoded, expectedCanonicalCardId),
              },
            };
          }
        }
        const responseBody = parseSavedPlaceCardDetailDescriptionProjection(
          decoded,
          useV3 ? 3 : 2,
          bytes.byteLength,
        );
        // The negotiated endpoint also serves owner-private user-confirmed cards on its existing wire.
        if (
          WEB_NAVER_DETAIL &&
          (responseBody.schemaVersion !== 'pinpop-saved-place-card-detail.v3' ||
            responseBody.origin !== 'USER_CONFIRMED')
        )
          return failure('MALFORMED_JSON_OR_CONTRACT');
        return {
          kind: 'detail',
          result: admitSavedPlaceCardDetailResponseIdentity(responseBody, expectedCanonicalCardId),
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
    try {
      let problem;
      if (WEB_NAVER_DETAIL) {
        try {
          problem = parseNeutralDetailProblem(decoded, response.status);
        } catch {
          problem = parseSavedPlaceCardQueryProblem(decoded, response.status);
        }
      } else problem = parseSavedPlaceCardQueryProblem(decoded, response.status);
      if (
        WEB_NAVER_DETAIL &&
        !sourceIndependent &&
        !enrichment &&
        response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER) === null &&
        problem.status === 404 &&
        problem.code === 'PLACE_CARD_NOT_FOUND'
      ) {
        // The negotiated server returns 404 for directly registered cards outside its Naver reader.
        // Only accept USER_CONFIRMED from the same owner-private GET, within the original deadline.
        const personal = await read(true);
        if (personal.kind === 'detail' && personal.result.kind === 'DETAIL_RESPONSE')
          return personal;
      }
      return {
        kind: 'detail',
        result: {
          kind: 'DETAIL_REQUEST_FAILURE',
          failure: { kind: 'HTTP', status: problem.status, retryable: problem.retryable },
        },
      };
    } catch (error) {
      if (error instanceof WebSavedPlaceCardDetailRequestAborted) throw error;
      // Query and Auth problem namespaces are disjoint.
    }
    try {
      const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
      return {
        kind: 'auth',
        code: problem.code,
        retryNotBeforeEpochMs: retryNotBeforeEpochMs(response, Date.now()),
      };
    } catch {
      return failure('MALFORMED_JSON_OR_CONTRACT');
    }
  }
  try {
    return await read();
  } finally {
    window.clearTimeout(timeout);
    externalSignal?.removeEventListener('abort', abortFromCaller);
  }
}
