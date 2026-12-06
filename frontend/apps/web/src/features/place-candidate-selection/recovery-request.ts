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
import { decodeExtractionJson } from '@pinpop/shared/extraction-job';
import { readCsrfCookie } from '../auth/auth-api';
export type RequestContext = { readonly request?: typeof fetch };
const CREDENTIALS = 'same-origin' as const;
function endpointUrl(endpoint: string): string {
  return new URL(endpoint, window.location.href).href;
}
function configure(path: string, context: RequestContext) {
  return {
    endpoint: path,
    request: context.request ?? fetch,
    headers: {
      Accept: 'application/json, application/problem+json',
      'Content-Type': 'application/json',
      'X-PinPop-CSRF': readCsrfCookie(document.cookie),
    },
  };
}

export class SourceInformationRequestError extends Error {
  constructor(readonly code: SavedPlaceCardProblemCode, readonly retryable: boolean, readonly retryAfterSeconds?: number) {
    super('Source information comparison failed'); this.name = 'SourceInformationRequestError';
  }
}
export class PlaceRecoveryRequestError extends Error {
  constructor(
    readonly code: ManualSearchProblemCode | 'AUTH_REQUIRED' | 'UNAVAILABLE',
    readonly retryable = false,
    readonly retryAfterSeconds?: number,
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
    promise.then(resolve, reject).finally(() => signal.removeEventListener('abort', onAbort));
  });
}
async function postRecovery(
  path: '/api/v2/place-address-searches' | '/api/v2/place-searches' | '/api/v2/place-selection-proofs' | '/api/v2/saved-place-cards/source-information-comparisons',
  body: unknown,
  externalSignal: AbortSignal,
  context: RequestContext,
): Promise<unknown> {
  const comparison = path === '/api/v2/saved-place-cards/source-information-comparisons';
  const search = !comparison && path !== '/api/v2/place-selection-proofs';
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
        body: JSON.stringify(body),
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
      throw new PlaceRecoveryRequestError('AUTH_REQUIRED');
    if (response.status !== 200) {
      const rawRetry = response.headers.get('Retry-After');
      const retryAfter = response.status === 429
        ? (rawRetry !== null && /^\d{1,4}$/.test(rawRetry) ? Math.max(1, Math.min(comparison ? 60 : 3600, Number(rawRetry))) : 60)
        : undefined;
      if (comparison) {
        const problem = parseSavedPlaceCardProblem(payload, response.status);
        throw new SourceInformationRequestError(problem.code, problem.retryable, retryAfter);
      }
      if (
        search &&
        typeof payload === 'object' &&
        payload !== null &&
        'type' in payload &&
        payload.type === 'https://pinpop.example/problems/place-manual-search'
      ) {
        const problem = parseManualSearchProblem(payload, response.status);
        throw new PlaceRecoveryRequestError(problem.code, problem.retryable, retryAfter);
      }
      throw new PlaceRecoveryRequestError(
        'UNAVAILABLE',
        response.status === 429 || response.status === 503,
        retryAfter,
      );
    }
    return payload;
  } catch (error) {
    if (externalSignal.aborted) throw aborted();
    if (controller.signal.aborted)
      throw new PlaceRecoveryRequestError(search ? 'KAKAO_TIMED_OUT' : 'UNAVAILABLE', true);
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
  return parsePlaceSelectionProofResponse(
    await postRecovery('/api/v2/place-selection-proofs', request, signal, context),
    request.selections.map((selection) => selection.candidateId),
  );
}

export async function requestSourceInformationComparison(request: SourceInformationComparisonRequest, signal: AbortSignal,
  context: RequestContext): Promise<SourceInformationComparison> {
  return parseSourceInformationComparison(await postRecovery('/api/v2/saved-place-cards/source-information-comparisons', request, signal, context), request);
}
