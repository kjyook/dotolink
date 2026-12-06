import { NEUTRAL_PLACE_HEADER, parseClientPlaceProblem, type ClientPlaceProblem, type PlaceEffectiveProfile } from '@pinpop/shared';
import { parseNeutralManualSearchResponse, parseNeutralComposedProof, parseNeutralSourceComparisonForEpoch, parseTikTokSourceComparisonForEpoch, parseSocialSourceComparisonForEpoch, parseNeutralSaveProblem } from '@pinpop/shared/saved-place-card-client';
import { parseNeutralSourceProofComposition, parseTikTokSourceProofComposition, parseSocialSourceProofComposition } from '@pinpop/shared/map-place-save';
import { parseSourceInformationComparison, parseSavedPlaceCardProblem,
  type SourceInformationComparison, type SourceInformationComparisonRequest, type SavedPlaceCardProblemCode } from '@pinpop/shared/saved-place-card';
import {
  parseManualSearchResponse,
  parseManualSearchProblem,
  parsePlaceSelectionProofResponse,
  validateManualSearchQuery,
  type ManualSearchProblemCode,
  type ManualSearchResponse,
  type PlaceSelectionProofRequest,
  type PlaceSelectionProofResponse,
} from '@pinpop/shared';
import { decodeExtractionJson, SOCIAL_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT_HEADER } from '@pinpop/shared/extraction-job';
import { fetch as streamingFetch } from 'expo/fetch';
import { nativeAccessAuthorization } from '../auth/native-access-token';
import { requireNormalizedOrigin } from '../auth/auth-url';
export type RequestContext = {
  readonly apiBaseUrl: string | null;
  readonly accessToken: string | null;
  readonly request?: typeof fetch;
  readonly placeProfile?: PlaceEffectiveProfile;
  readonly principalEpoch?: number;
  readonly dataEpoch?: string | null;
  readonly tiktokResult?: {readonly jobId: string; readonly resultRevision: number};
  readonly youtubeResult?: true;
  readonly reportPlaceProblem?: (code: string, expectedPrincipalEpoch: number) => void;
};
const CREDENTIALS = 'omit' as const;
function endpointUrl(endpoint: string): string {
  return endpoint;
}
function configure(path: string, context: RequestContext) {
  if (context.apiBaseUrl === null || context.accessToken === null)
    throw new PlaceRecoveryRequestError('AUTH_REQUIRED', false, undefined, 0);
  const origin = requireNormalizedOrigin(context.apiBaseUrl, 'api');
  return {
    endpoint: new URL(path, origin).href,
    request: context.request ?? (streamingFetch as typeof fetch),
    headers: {
      Accept: 'application/json, application/problem+json',
      'Content-Type': 'application/json',
      Authorization: nativeAccessAuthorization(context.accessToken),
      ...(path.startsWith('/api/v3/') ? NEUTRAL_PLACE_HEADER : {}),
      ...(context.youtubeResult ? {[TIKTOK_SOURCE_CONTRACT_HEADER]: SOCIAL_SOURCE_CONTRACT}
        : context.tiktokResult ? {[TIKTOK_SOURCE_CONTRACT_HEADER]: TIKTOK_SOURCE_CONTRACT} : {}),
    },
  };
}

export class SourceInformationRequestError extends Error {
  constructor(readonly code: SavedPlaceCardProblemCode, readonly retryable: boolean, readonly retryAfterSeconds?: number,
    readonly status?: number) {
    super('Source information comparison failed'); this.name = 'SourceInformationRequestError';
  }
}
export class PlaceRecoveryRequestError extends Error {
  constructor(
    readonly code: ManualSearchProblemCode | ClientPlaceProblem['code'] | ReturnType<typeof parseNeutralSaveProblem>['code'] | 'AUTH_REQUIRED' | 'UNAVAILABLE',
    readonly retryable = false,
    readonly retryAfterSeconds?: number,
    readonly status?: number,
  ) {
    super('Place recovery request failed');
    this.name = 'PlaceRecoveryRequestError';
  }
}
function aborted(): Error {
  const error = new Error('Request cancelled');
  error.name = 'AbortError';
  return error;
}
function raceSignal<T>(promise: Promise<T>, signal: AbortSignal): Promise<T> {
  if (signal.aborted) return Promise.reject(aborted());
  return new Promise<T>((resolve, reject) => {
    const onAbort = () => reject(aborted());
    signal.addEventListener('abort', onAbort, { once: true });
    promise.then(resolve, (error: unknown) => reject(
      error instanceof PlaceRecoveryRequestError || error instanceof SourceInformationRequestError
        ? error : new PlaceRecoveryRequestError('UNAVAILABLE', true),
    )).finally(() => signal.removeEventListener('abort', onAbort));
  });
}
export async function postRecovery(
  path: '/api/v2/place-address-searches' | '/api/v2/place-searches' | '/api/v2/place-selection-proofs' | '/api/v2/saved-place-cards/source-information-comparisons' | '/api/v3/place-address-searches' | '/api/v3/place-searches' | '/api/v3/place-selection-proofs' | '/api/v3/saved-place-cards/source-information-comparisons',
  body: unknown,
  externalSignal: AbortSignal,
  context: RequestContext,
): Promise<unknown> {
  const neutral = path.startsWith('/api/v3/');
  if (context.placeProfile !== undefined && !['LEGACY_V1', 'QUALITY_V2', 'NAVER_V1'].includes(context.placeProfile)) throw new PlaceRecoveryRequestError('UNAVAILABLE');
  if ((context.placeProfile === 'NAVER_V1') !== neutral) throw new PlaceRecoveryRequestError('UNAVAILABLE');
  const comparison = path.endsWith('/saved-place-cards/source-information-comparisons');
  const search = !comparison && !path.endsWith('/place-selection-proofs');
  const encoded = JSON.stringify(body);
  if (new TextEncoder().encode(encoded).byteLength > (comparison ? 196608 : search ? 4096 : 524288)) throw new PlaceRecoveryRequestError('REQUEST_TOO_LARGE');
  const cap = comparison ? 262_144 : search ? 65_536 : 163_840;
  const controller = new AbortController();
  const onAbort = () => controller.abort();
  if (externalSignal.aborted) controller.abort();
  else externalSignal.addEventListener('abort', onAbort, { once: true });
  const timer = setTimeout(() => controller.abort(), comparison || search ? 8_000 : 3_000);
  let reader: ReadableStreamDefaultReader<Uint8Array> | undefined;
  try {
    const { endpoint, headers, request } = configure(path, context);
    const response = await raceSignal(
      request(endpoint, {
        method: 'POST',
        headers,
        body: encoded,
        signal: controller.signal,
        credentials: CREDENTIALS,
        redirect: 'error',
        cache: 'no-store',
      }),
      controller.signal,
    );
    if (response.redirected || (response.url !== '' && response.url !== endpointUrl(endpoint)))
      throw new PlaceRecoveryRequestError('UNAVAILABLE');
    const contentType = response.headers
      .get('Content-Type')
      ?.split(';', 1)[0]
      ?.trim()
      .toLowerCase();
    if (contentType !== (response.status === 200 ? 'application/json' : 'application/problem+json'))
      throw new PlaceRecoveryRequestError('UNAVAILABLE');
    const declared = response.headers.get('Content-Length');
    if (declared !== null && (!/^\d+$/.test(declared) || Number(declared) > cap))
      throw new PlaceRecoveryRequestError('UNAVAILABLE');
    reader = response.body?.getReader();
    if (!reader) throw new PlaceRecoveryRequestError('UNAVAILABLE');
    const chunks: Uint8Array[] = [];
    let length = 0;
    for (;;) {
      const part = await raceSignal(reader.read(), controller.signal);
      if (part.done) break;
      length += part.value.byteLength;
      if (length > cap) throw new PlaceRecoveryRequestError('UNAVAILABLE');
      chunks.push(part.value);
    }
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.byteLength;
    }
    const payload = decodeExtractionJson(bytes, cap, 'Place recovery response');
    if (response.status === 401 || response.status === 403)
      throw new PlaceRecoveryRequestError('AUTH_REQUIRED', false, undefined, response.status);
    const selector = context.youtubeResult ? SOCIAL_SOURCE_CONTRACT : context.tiktokResult ? TIKTOK_SOURCE_CONTRACT : null;
    if (response.status === 200 && selector && response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER) !== selector) {
      throw new PlaceRecoveryRequestError('UNAVAILABLE');
    }
    if (response.status !== 200) {
      const rawRetry = response.headers.get('Retry-After');
      const retryAfter = response.status === 429
        ? (rawRetry !== null && /^\d{1,4}$/.test(rawRetry) ? Math.max(1, Math.min(comparison ? 60 : 3600, Number(rawRetry))) : 60)
        : undefined;
      if (neutral) {
        const problem = comparison ? parseNeutralSaveProblem(payload, response.status) : parseClientPlaceProblem(payload, response.status);
        if (context.principalEpoch !== undefined) context.reportPlaceProblem?.(problem.code, context.principalEpoch);
        throw new PlaceRecoveryRequestError(problem.code, problem.retryable, retryAfter, response.status);
      }
      if (comparison) {
        const problem = parseSavedPlaceCardProblem(payload, response.status);
        throw new SourceInformationRequestError(problem.code, problem.retryable, retryAfter, response.status);
      }
      if (
        search &&
        typeof payload === 'object' &&
        payload !== null &&
        'type' in payload &&
        payload.type === 'https://pinpop.example/problems/place-manual-search'
      ) {
        const problem = parseManualSearchProblem(payload, response.status);
        throw new PlaceRecoveryRequestError(problem.code, problem.retryable, retryAfter, response.status);
      }
      throw new PlaceRecoveryRequestError(
        'UNAVAILABLE',
        response.status === 429 || response.status === 503,
        retryAfter,
        response.status,
      );
    }
    if (neutral && context.dataEpoch !== undefined && context.dataEpoch !== null && payload !== null && typeof payload === 'object' && 'dataEpoch' in payload && payload.dataEpoch !== context.dataEpoch) {
      if (context.principalEpoch !== undefined) context.reportPlaceProblem?.('PLACE_DATA_EPOCH_EXPIRED', context.principalEpoch);
      throw new PlaceRecoveryRequestError('PLACE_DATA_EPOCH_EXPIRED');
    }
    return payload;
  } catch (error) {
    if (externalSignal.aborted) throw aborted();
    if (controller.signal.aborted)
      throw new PlaceRecoveryRequestError(search ? neutral ? 'PLACE_PROVIDER_TIMEOUT' : 'KAKAO_TIMED_OUT' : 'UNAVAILABLE', true);
    if (error instanceof PlaceRecoveryRequestError || error instanceof SourceInformationRequestError) throw error;
    throw new PlaceRecoveryRequestError('UNAVAILABLE');
  } finally {
    clearTimeout(timer);
    externalSignal.removeEventListener('abort', onAbort);
    void reader?.cancel().catch(() => undefined);
  }
}
export async function requestManualPlaceSearch(
  url: string,
  rawQuery: string,
  signal: AbortSignal,
  context: RequestContext,
): Promise<ManualSearchResponse> {
  const query = validateManualSearchQuery(rawQuery);
  if (query === null) throw new PlaceRecoveryRequestError('INVALID_INPUT');
  return parseManualSearchResponse(
    await postRecovery('/api/v2/place-searches', { url, query }, signal, context),
  );
}
export async function requestPlaceSelectionProof(
  request: PlaceSelectionProofRequest,
  signal: AbortSignal,
  context: RequestContext,
): Promise<PlaceSelectionProofResponse> {
  const payload = await postRecovery('/api/v2/place-selection-proofs', request, signal, context);
  try {
    return parsePlaceSelectionProofResponse(payload, request.selections.map((selection) => selection.candidateId));
  } catch (error) {
    const failure = error as { name?: unknown; path?: unknown } | null;
    console.warn('[PinPop place recovery]', { event: 'invalid-response', stage: 'selection-proof',
      reason: 'CONTRACT_INVALID' });
    throw new PlaceRecoveryRequestError('UNAVAILABLE');
  }
}

export async function requestSourceInformationComparison(request: SourceInformationComparisonRequest, signal: AbortSignal,
  context: RequestContext): Promise<SourceInformationComparison> {
  const payload = await postRecovery('/api/v2/saved-place-cards/source-information-comparisons', request, signal, context);
  try {
    return parseSourceInformationComparison(payload, request);
  } catch (error) {
    const failure = error as { name?: unknown; path?: unknown } | null;
    console.warn('[PinPop source information comparison]', { event: 'invalid-response', stage: 'comparison',
      reason: 'CONTRACT_INVALID' });
    throw new PlaceRecoveryRequestError('UNAVAILABLE');
  }
}

export async function requestNeutralManualSearch(url: string, query: string, signal: AbortSignal, context: RequestContext) {
  const normalized = validateManualSearchQuery(query);
  if (normalized === null) throw new PlaceRecoveryRequestError('INVALID_INPUT');
  return parseNeutralManualSearchResponse(await postRecovery('/api/v3/place-searches', { url, query: normalized, ...(context.tiktokResult ? {sourceContext: context.tiktokResult} : {}) }, signal, context));
}
export async function requestNeutralSelectionProof(input: unknown, signal: AbortSignal, context: RequestContext) {
  const composition = (context.youtubeResult ? parseSocialSourceProofComposition
    : context.tiktokResult ? parseTikTokSourceProofComposition : parseNeutralSourceProofComposition)(input);
  return parseNeutralComposedProof(await postRecovery('/api/v3/place-selection-proofs', composition, signal, context), composition.selections.map(value => value.candidateId));
}
export async function requestNeutralSourceComparison(input: unknown, epoch: string, signal: AbortSignal, context: RequestContext) {
  return (context.youtubeResult ? parseSocialSourceComparisonForEpoch
    : context.tiktokResult ? parseTikTokSourceComparisonForEpoch : parseNeutralSourceComparisonForEpoch)(
    await postRecovery('/api/v3/saved-place-cards/source-information-comparisons', input, signal, context), input, epoch);
}
