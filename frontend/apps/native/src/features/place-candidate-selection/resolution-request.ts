import type { ClientSourceResolution as SourceEntryResolutionResponse } from '@pinpop/shared';
import { INITIAL_PREVIEW_REQUEST_TRACKER, beginPreviewRequest, invalidatePreviewRequests, parseAuthProblem, parseExtractionProblemResponse, parsePlaceCandidateResolutionResponseV3, parsePlaceCandidateResolutionResponseV4, problemDisplayKey, shouldCommitPreviewResult, type PreviewRequestTracker } from '@pinpop/shared';
import { isCanonicalNativeAccessToken } from '../auth/native-access-token';
import { requireNormalizedOrigin } from '../auth/auth-url';

export const PLACE_CANDIDATE_RESOLUTION_ENDPOINT =
  process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true'
    ? '/api/v2/place-candidate-resolutions/quality'
    : '/api/v2/place-candidate-resolutions';
export const PLACE_CANDIDATE_RESOLUTION_DEADLINE_MS = 150_000;

export type PlaceResolutionRequestErrorKind = 'DISABLED' | 'INPUT' | 'TRANSPORT';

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

export function resolveNativePlaceResolutionEndpoint(
  apiBaseUrl: string | undefined,
): string | null {
  if (apiBaseUrl == null || apiBaseUrl.trim().length === 0) {
    return null;
  }

  try {
    const origin = requireNormalizedOrigin(apiBaseUrl, 'api');
    return new URL(PLACE_CANDIDATE_RESOLUTION_ENDPOINT, origin).toString();
  } catch {
    return null;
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
  return new Promise<T>((resolve, reject) => {
    const abort = () => reject(createAbortError());
    if (signal.aborted) abort();
    else signal.addEventListener('abort', abort, { once: true });
    // Observe late settlement even when the transport ignores cancellation.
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

function isAllowedJsonContentType(contentType: string | null): boolean {
  const mediaType = contentType?.split(';', 1)[0]?.trim().toLowerCase();
  return mediaType === 'application/json' || mediaType === 'application/problem+json';
}

async function readJson(response: Response): Promise<unknown> {
  if (!isAllowedJsonContentType(response.headers.get('Content-Type'))) {
    throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
  }
  try {
    return await response.json();
  } catch {
    throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
  }
}

export async function requestPlaceCandidateResolution(
  rawUrl: string,
  signal: AbortSignal,
  apiBaseUrl: string | null,
  request: typeof fetch = fetch,
  accessToken: string | null = null,
): Promise<SourceEntryResolutionResponse> {
  const submittedUrl = validatePlaceResolutionSubmission(rawUrl);
  if (apiBaseUrl === null) {
    throw new PlaceResolutionRequestError('MISSING_CONFIGURATION', 'DISABLED');
  }
  const approvedEndpoint = resolveNativePlaceResolutionEndpoint(apiBaseUrl);
  if (approvedEndpoint === null) {
    throw new PlaceResolutionRequestError('MISSING_CONFIGURATION', 'DISABLED');
  }
  if (accessToken === null || !isCanonicalNativeAccessToken(accessToken)) {
    throw new PlaceResolutionRequestError('AUTH_REQUIRED', 'TRANSPORT', 401);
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
    if (abortSource === 'external') throw createAbortError();
    if (abortSource === 'deadline' || Date.now() >= deadlineAt) {
      abortSource = 'deadline';
      requestController.abort();
      throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT');
    }
  };

  try {
    assertBeforeDeadline();
    const response = await awaitWithSignal(
      request(approvedEndpoint, {
        body: JSON.stringify({ url: submittedUrl }),
        cache: 'no-store',
        credentials: 'omit',
        headers: {
          Accept: 'application/json, application/problem+json',
          Authorization: `Bearer ${accessToken}`,
          'Content-Type': 'application/json',
        },
        method: 'POST',
        redirect: 'error',
        signal: requestController.signal,
      }),
      requestController.signal,
    );
    assertBeforeDeadline();

    if (response.redirected || (response.url !== '' && response.url !== approvedEndpoint)) {
      throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
    }

    const payload = await awaitWithSignal(readJson(response), requestController.signal);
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
        if (error instanceof PlaceResolutionRequestError) {
          throw error;
        }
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
      if (error instanceof PlaceResolutionRequestError || isAbortError(error)) throw error;
      throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT', response.status);
    }
  } catch (error) {
    if (abortSource === 'external') throw createAbortError();
    if (abortSource === 'deadline') {
      throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT');
    }
    if (error instanceof PlaceResolutionRequestError || isAbortError(error)) throw error;
    throw new PlaceResolutionRequestError('UNKNOWN_DIAGNOSTIC', 'TRANSPORT');
  } finally {
    clearTimeout(deadlineTimer);
    signal.removeEventListener('abort', abortFromExternalSignal);
  }
}

export function isAbortError(error: unknown): boolean {
  return error instanceof Error && error.name === 'AbortError';
}
