import {
  NEUTRAL_PLACE_HEADER,
  NEUTRAL_PLACE_ROUTES,
  NEUTRAL_PROOF_LIMITS,
  parseClientExtractionProblem,
  parseClientPlaceProblem,
  parseNeutralAddressSearchResponse,
  validateManualSearchQuery,
} from '@pinpop/shared';
import {
  decodeExtractionJson,
  parseNeutralExtractionJob,
  parseNeutralExtractionJobList,
  parseNeutralExtractionSelection,
  type ExtractionServerClockAnchor,
} from '@pinpop/shared/extraction-job';
import { parseNeutralSourceProofComposition } from '@pinpop/shared/map-place-save';
import {
  buildNeutralSourceComparisonRequest,
  parseNeutralBatchSaveResponse,
  parseNeutralComposedProof,
  parseNeutralManualSearchResponse,
  parseNeutralSaveProblem,
  parseNeutralSourceComparisonForEpoch,
  type NeutralComposedProof,
} from '@pinpop/shared/saved-place-card-client';
import type { NeutralSaveBatchRequest } from '@pinpop/shared/saved-place-card';
import { readCsrfCookie } from '../auth/auth-api';

export class NaverJobRequestError extends Error {
  constructor(
    readonly code: string,
    readonly outcomeUnknown = false,
  ) {
    super('장소 요청을 완료하지 못했어요.');
    this.name = 'NaverJobRequestError';
  }
}

type ProblemParser = (body: unknown, status: number) => { readonly code: string };
const JOBS = NEUTRAL_PLACE_ROUTES.jobs;
const UUID = /^[\da-f]{8}-[\da-f]{4}-[\da-f]{4}-[\da-f]{4}-[\da-f]{12}$/u;

async function exchange<T>(
  path: string,
  signal: AbortSignal,
  options: {
    readonly body?: string;
    readonly status: 200 | 202;
    readonly cap: number;
    readonly timeoutMs?: number;
    readonly problem: ProblemParser;
    readonly parse: (body: unknown) => T;
  },
): Promise<{ value: T; clock: ExtractionServerClockAnchor | null }> {
  if (signal.aborted) throw new DOMException('Request cancelled', 'AbortError');
  const headers: Record<string, string> = {
    Accept: 'application/json, application/problem+json',
    ...NEUTRAL_PLACE_HEADER,
  };
  if (options.body !== undefined) {
    try {
      headers['X-PinPop-CSRF'] = readCsrfCookie(document.cookie);
    } catch {
      throw new NaverJobRequestError('AUTH_REQUIRED');
    }
    headers['Content-Type'] = 'application/json';
  }
  const controller = new AbortController();
  const abort = () => controller.abort();
  signal.addEventListener('abort', abort, { once: true });
  const timeout = setTimeout(abort, options.timeoutMs ?? 8_000);
  let reader: ReadableStreamDefaultReader<Uint8Array> | undefined;
  try {
    const response = await fetch(path, {
      method: options.body === undefined ? 'GET' : 'POST',
      body: options.body,
      credentials: 'same-origin',
      redirect: 'error',
      cache: 'no-store',
      headers,
      signal: controller.signal,
    });
    const monotonicReceiptMs = performance.now();
    if (
      response.redirected ||
      (response.url !== '' && response.url !== new URL(path, window.location.origin).href)
    )
      throw new Error('Unexpected response origin');
    if (response.status === 401 || response.status === 403)
      throw new NaverJobRequestError('AUTH_REQUIRED');
    const success = response.status === options.status;
    if (!success && (response.status < 400 || response.status > 599))
      throw new Error('Unexpected response status');
    const type = response.headers.get('Content-Type')?.split(';', 1)[0]?.trim().toLowerCase();
    if (type !== (success ? 'application/json' : 'application/problem+json'))
      throw new Error('Unexpected media type');
    const cap = success ? options.cap : 8_192;
    const declared = response.headers.get('Content-Length');
    if (declared !== null && (!/^\d+$/u.test(declared) || Number(declared) > cap))
      throw new Error('Oversized response');
    reader = response.body?.getReader();
    if (!reader) throw new Error('Missing response body');
    const chunks: Uint8Array[] = [];
    let length = 0;
    for (;;) {
      const part = await reader.read();
      if (controller.signal.aborted) throw new Error('Request cancelled');
      if (part.done) break;
      length += part.value.length;
      if (length > cap) throw new Error('Oversized response');
      chunks.push(part.value);
    }
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.length;
    }
    const payload = decodeExtractionJson(bytes, cap, 'Neutral place response');
    if (!success) throw new NaverJobRequestError(options.problem(payload, response.status).code);
    const serverTimeMs = Date.parse(response.headers.get('Date') ?? '');
    return {
      value: options.parse(payload),
      clock: Number.isSafeInteger(serverTimeMs) ? { serverTimeMs, monotonicReceiptMs } : null,
    };
  } catch (error) {
    if (signal.aborted) throw new DOMException('Request cancelled', 'AbortError');
    if (error instanceof NaverJobRequestError) throw error;
    throw new NaverJobRequestError('RESPONSE_UNKNOWN', options.body !== undefined);
  } finally {
    clearTimeout(timeout);
    signal.removeEventListener('abort', abort);
    void reader?.cancel().catch(() => undefined);
  }
}

function jobPath(jobId: string) {
  if (!UUID.test(jobId)) throw new NaverJobRequestError('NOT_FOUND');
  return `${JOBS}/${jobId}`;
}

export function createNaverJob(url: string, clientRequestId: string, signal: AbortSignal) {
  const body = JSON.stringify({ url, clientRequestId, deviceRegistrationId: null });
  if (new TextEncoder().encode(body).length > 4_096)
    throw new NaverJobRequestError('REQUEST_TOO_LARGE');
  return exchange(JOBS, signal, {
    body,
    status: 202,
    cap: 8_192,
    problem: parseClientExtractionProblem,
    parse: parseNeutralExtractionJob,
  });
}

export function getNaverJob(jobId: string, signal: AbortSignal) {
  return exchange(jobPath(jobId), signal, {
    status: 200,
    cap: 8_192,
    problem: parseClientExtractionProblem,
    parse: parseNeutralExtractionJob,
  });
}

export function listNaverJobs(signal: AbortSignal) {
  return exchange(`${JOBS}?limit=10`, signal, {
    status: 200,
    cap: 65_536,
    problem: parseClientExtractionProblem,
    parse: parseNeutralExtractionJobList,
  });
}

export function getNaverJobResult(jobId: string, signal: AbortSignal) {
  return exchange(`${jobPath(jobId)}/result`, signal, {
    status: 200,
    cap: 262_144,
    problem: parseClientExtractionProblem,
    parse: parseNeutralExtractionSelection,
  });
}

export function searchNaverPlaces(url: string, draft: string, signal: AbortSignal) {
  const query = validateManualSearchQuery(draft);
  if (query === null) throw new NaverJobRequestError('REQUEST_INVALID');
  return exchange(NEUTRAL_PLACE_ROUTES.nameSearch, signal, {
    body: JSON.stringify({ url, query }),
    status: 200,
    cap: 65_536,
    problem: parseClientPlaceProblem,
    parse: parseNeutralManualSearchResponse,
  });
}

export function searchNaverAddress(url: string, draft: string, signal: AbortSignal) {
  const address = validateManualSearchQuery(draft);
  if (address === null) throw new NaverJobRequestError('REQUEST_INVALID');
  return exchange(NEUTRAL_PLACE_ROUTES.addressSearch, signal, {
    body: JSON.stringify({ url, address }),
    status: 200,
    cap: 65_536,
    problem: parseClientPlaceProblem,
    parse: parseNeutralAddressSearchResponse,
  });
}

export async function compareNaverPlaces(
  input: unknown,
  dataEpoch: string,
  signal: AbortSignal,
  isCurrent: () => boolean,
) {
  const composition = parseNeutralSourceProofComposition(input);
  const { value: proof } = await exchange(NEUTRAL_PLACE_ROUTES.selectionProof, signal, {
    body: JSON.stringify(composition),
    status: 200,
    cap: NEUTRAL_PROOF_LIMITS.responseBytes,
    timeoutMs: NEUTRAL_PROOF_LIMITS.deadlineMs,
    problem: parseClientPlaceProblem,
    parse: (payload) =>
      parseNeutralComposedProof(
        payload,
        composition.selections.map((row) => row.candidateId),
      ),
  });
  if (!isCurrent()) throw new NaverJobRequestError('CONTEXT_CHANGED');
  const request = buildNeutralSourceComparisonRequest(composition, proof);
  const comparison = await exchange(NEUTRAL_PLACE_ROUTES.sourceComparison, signal, {
    body: JSON.stringify(request),
    status: 200,
    cap: 262_144,
    problem: parseNeutralSaveProblem,
    parse: (payload) => parseNeutralSourceComparisonForEpoch(payload, request, dataEpoch),
  });
  return { comparison: comparison.value, proof };
}

export async function saveNaverPlaces(
  request: NeutralSaveBatchRequest,
  dataEpoch: string,
  signal: AbortSignal,
) {
  return exchange(NEUTRAL_PLACE_ROUTES.batchSave, signal, {
    body: JSON.stringify(request),
    status: 200,
    cap: 262_144,
    problem: parseNeutralSaveProblem,
    parse: (payload) => parseNeutralBatchSaveResponse(payload, request, dataEpoch),
  });
}

export type NaverPlaceComparison = Awaited<ReturnType<typeof compareNaverPlaces>>['comparison'];
export type { NeutralComposedProof };
