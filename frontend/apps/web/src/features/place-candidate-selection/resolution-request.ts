import {
  INITIAL_PREVIEW_REQUEST_TRACKER,
  beginPreviewRequest,
  invalidatePreviewRequests,
  parseAuthProblem,
  parseExtractionProblemResponse,
  parsePlaceCandidateResolutionResponseV3,
  parsePlaceCandidateResolutionResponseV4,
  problemDisplayKey,
  shouldCommitPreviewResult,
  type SourceEntryResolutionResponse,
  type PreviewRequestTracker,
} from '@pinpop/shared';
import { readCsrfCookie } from '../auth/auth-api';

export const PLACE_CANDIDATE_RESOLUTION_ENDPOINT =
  process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true'
    ? '/api/v2/place-candidate-resolutions/quality'
    : '/api/v2/place-candidate-resolutions';
export const PLACE_CANDIDATE_RESOLUTION_REQUEST_MAX_BYTES = 4 * 1_024;
export const PLACE_CANDIDATE_RESOLUTION_RESPONSE_MAX_BYTES = 512 * 1_024;
export const PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS = 150_000;

export type PlaceResolutionRequestErrorKind = 'INPUT' | 'TRANSPORT';

export class PlaceResolutionRequestError extends Error {
  readonly displayKey: string;
  readonly kind: PlaceResolutionRequestErrorKind;
  readonly retryable: boolean;
  readonly status: number | null;

  constructor(
    displayKey: string,
    kind: PlaceResolutionRequestErrorKind,
    status: number | null = null,
    retryable = false,
  ) {
    super('The place candidate resolution request could not be completed safely.');
    this.name = 'PlaceResolutionRequestError';
    this.displayKey = displayKey;
    this.kind = kind;
    this.status = status;
    this.retryable = retryable;
  }
}

export interface PlaceResolutionRequestLease {
  readonly signal: AbortSignal;
  readonly submittedUrl: string;
  readonly token: number;
}

export interface PlaceResolutionRequestCoordinator {
  begin(rawUrl: string): PlaceResolutionRequestLease;
  canCommit(token: number): boolean;
  getSubmittedUrl(): string | null;
  invalidate(): void;
}

export function validatePlaceResolutionSubmission(rawUrl: string): string {
  const submittedUrl = rawUrl.trim();
  if (submittedUrl.length === 0) {
    throw new PlaceResolutionRequestError('URL_REQUIRED', 'INPUT', 400);
  }

  try {
    const parsed = new URL(submittedUrl);
    if (parsed.protocol !== 'https:') {
      throw new Error('Only HTTPS URLs are accepted.');
    }
  } catch {
    throw new PlaceResolutionRequestError('INVALID_URL', 'INPUT', 400);
  }

  return submittedUrl;
}

export function createPlaceResolutionRequestCoordinator(): PlaceResolutionRequestCoordinator {
  let tracker: PreviewRequestTracker = INITIAL_PREVIEW_REQUEST_TRACKER;
  let activeController: AbortController | null = null;
  let submittedUrl: string | null = null;

  return {
    begin(rawUrl) {
      const nextSubmittedUrl = validatePlaceResolutionSubmission(rawUrl);
      activeController?.abort();
      tracker = invalidatePreviewRequests(tracker);

      const started = beginPreviewRequest(tracker);
      tracker = started.tracker;
      activeController = new AbortController();
      submittedUrl = nextSubmittedUrl;

      return {
        signal: activeController.signal,
        submittedUrl: nextSubmittedUrl,
        token: started.token,
      };
    },
    canCommit(token) {
      return shouldCommitPreviewResult(tracker, token);
    },
    getSubmittedUrl() {
      return submittedUrl;
    },
    invalidate() {
      activeController?.abort();
      activeController = null;
      submittedUrl = null;
      tracker = invalidatePreviewRequests(tracker);
    },
  };
}

function createAbortError(): Error {
  const error = new Error('The place candidate resolution request was aborted.');
  error.name = 'AbortError';
  return error;
}

function awaitWithSignal<T>(promise: Promise<T>, signal: AbortSignal): Promise<T> {
  if (signal.aborted) return Promise.reject(createAbortError());
  return new Promise<T>((resolve, reject) => {
    const abort = () => reject(createAbortError());
    signal.addEventListener('abort', abort, { once: true });
    promise.then(
      (value) => {
        signal.removeEventListener('abort', abort);
        resolve(value);
      },
      (error: unknown) => {
        signal.removeEventListener('abort', abort);
        reject(error);
      },
    );
  });
}

function hasAllowedContentType(contentType: string | null, expectedMediaType: string): boolean {
  if (contentType === null) return false;
  const parts = contentType.split(';');
  if (parts.length < 1 || parts.length > 2) return false;
  if (parts[0]?.trim().toLowerCase() !== expectedMediaType) return false;
  return parts.length === 1 || /^charset=(?:utf-8|"utf-8")$/i.test(parts[1]?.trim() ?? '');
}

function expectedBrowserResponseUrl(): string | null {
  if (typeof window === 'undefined') return null;
  return new URL(PLACE_CANDIDATE_RESOLUTION_ENDPOINT, window.location.href).href;
}

function admitResponse(response: Response): void {
  if (response.redirected) {
    throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
  }
  if (response.url !== '') {
    const expectedUrl = expectedBrowserResponseUrl();
    if (expectedUrl === null || response.url !== expectedUrl) {
      throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
    }
  }

  const expectedMediaType =
    response.status === 200
      ? 'application/json'
      : response.status >= 400 && response.status <= 599
        ? 'application/problem+json'
        : null;
  if (
    expectedMediaType === null ||
    !hasAllowedContentType(response.headers.get('Content-Type'), expectedMediaType)
  ) {
    throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
  }
}

async function readJson(response: Response, signal: AbortSignal): Promise<unknown> {
  const reader = response.body?.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  try {
    if (reader !== undefined) {
      for (;;) {
        const part = await awaitWithSignal(reader.read(), signal);
        if (part.done) break;
        length += part.value.byteLength;
        if (length > PLACE_CANDIDATE_RESOLUTION_RESPONSE_MAX_BYTES) {
          void reader.cancel().catch(() => undefined);
          throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
        }
        chunks.push(part.value);
      }
    }
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.byteLength;
    }
    return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
  } catch (error) {
    if (signal.aborted || isAbortError(error)) throw createAbortError();
    if (error instanceof PlaceResolutionRequestError) throw error;
    throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
  }
}

export async function requestPlaceCandidateResolution(
  rawUrl: string,
  signal: AbortSignal,
  request: typeof fetch = fetch,
): Promise<SourceEntryResolutionResponse> {
  const submittedUrl = validatePlaceResolutionSubmission(rawUrl);
  const body = JSON.stringify({ url: submittedUrl });
  if (new TextEncoder().encode(body).byteLength > PLACE_CANDIDATE_RESOLUTION_REQUEST_MAX_BYTES) {
    throw new PlaceResolutionRequestError('REQUEST_TOO_LARGE', 'INPUT', 413);
  }

  const requestController = new AbortController();
  let abortSource: 'deadline' | 'external' | null = null;
  const deadlineAt = Date.now() + PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS;
  const abortFromExternalSignal = () => {
    if (abortSource === null) abortSource = 'external';
    requestController.abort();
  };
  if (signal.aborted) abortFromExternalSignal();
  else signal.addEventListener('abort', abortFromExternalSignal, { once: true });
  const deadlineTimer = setTimeout(() => {
    if (abortSource === null) abortSource = 'deadline';
    requestController.abort();
  }, PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS);
  const assertBeforeDeadline = () => {
    if (abortSource === 'deadline' || Date.now() >= deadlineAt) {
      abortSource = 'deadline';
      requestController.abort();
      throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT');
    }
  };

  try {
    const csrf = readCsrfCookie(document.cookie);
    const response = await awaitWithSignal(
      request(PLACE_CANDIDATE_RESOLUTION_ENDPOINT, {
        body,
        cache: 'no-store',
        credentials: 'same-origin',
        headers: {
          Accept: 'application/json, application/problem+json',
          'Content-Type': 'application/json',
          'X-PinPop-CSRF': csrf,
        },
        method: 'POST',
        redirect: 'error',
        signal: requestController.signal,
      }),
      requestController.signal,
    );
    assertBeforeDeadline();
    admitResponse(response);
    const payload = await readJson(response, requestController.signal);
    assertBeforeDeadline();

    if (response.status !== 200) {
      try {
        if (
          typeof payload === 'object' &&
          payload !== null &&
          (payload as Record<string, unknown>).type === 'https://pinpop.example/problems/auth'
        ) {
          const problem = parseAuthProblem(payload, response.status);
          throw new PlaceResolutionRequestError(
            'AUTH_REQUIRED',
            'TRANSPORT',
            problem.status,
            problem.retryable,
          );
        }
        const problem = parseExtractionProblemResponse(payload);
        if (problem.status !== response.status) {
          throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
        }
        throw new PlaceResolutionRequestError(
          problemDisplayKey(problem.code),
          problem.status >= 500 || problem.status === 429 ? 'TRANSPORT' : 'INPUT',
          problem.status,
          'retryable' in problem ? problem.retryable : false,
        );
      } catch (error) {
        if (error instanceof PlaceResolutionRequestError) throw error;
        throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
      }
    }

    try {
      const parsed = PLACE_CANDIDATE_RESOLUTION_ENDPOINT.endsWith('/quality')
        ? parsePlaceCandidateResolutionResponseV4(payload)
        : parsePlaceCandidateResolutionResponseV3(payload);
      assertBeforeDeadline();
      return parsed;
    } catch (error) {
      if (error instanceof PlaceResolutionRequestError) throw error;
      throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
    }
  } catch (error) {
    if (abortSource === 'external') throw createAbortError();
    if (error instanceof PlaceResolutionRequestError) throw error;
    throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT');
  } finally {
    clearTimeout(deadlineTimer);
    signal.removeEventListener('abort', abortFromExternalSignal);
  }
}

export function isAbortError(error: unknown): boolean {
  return error instanceof Error && error.name === 'AbortError';
}
