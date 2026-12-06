import {
  INITIAL_PREVIEW_REQUEST_TRACKER,
  beginPreviewRequest,
  invalidatePreviewRequests,
  parseAuthProblem,
  parseExtractionPreviewResponse,
  parseExtractionProblemResponse,
  problemDisplayKey,
  shouldCommitPreviewResult,
  type ExtractionPreviewResponse,
  type PreviewRequestTracker,
} from '@pinpop/shared';
import { readCsrfCookie } from '../auth/auth-api';

export const EXTRACTION_PREVIEW_ENDPOINT = '/api/v1/extraction-previews';

export class PreviewTransportError extends Error {
  readonly displayKey: string;
  readonly status: number | null;
  readonly retryable: boolean;

  constructor(displayKey: string, status: number | null = null, retryable = false) {
    super('The extraction preview request could not be completed safely.');
    this.name = 'PreviewTransportError';
    this.displayKey = displayKey;
    this.status = status;
    this.retryable = retryable;
  }
}

export interface PreviewRequestLease {
  readonly signal: AbortSignal;
  readonly token: number;
}

export interface PreviewRequestCoordinator {
  begin(): PreviewRequestLease;
  canCommit(token: number): boolean;
  invalidate(): void;
}

export function createPreviewRequestCoordinator(): PreviewRequestCoordinator {
  let tracker: PreviewRequestTracker = INITIAL_PREVIEW_REQUEST_TRACKER;
  let activeController: AbortController | null = null;

  return {
    begin() {
      activeController?.abort();
      tracker = invalidatePreviewRequests(tracker);

      const started = beginPreviewRequest(tracker);
      tracker = started.tracker;
      activeController = new AbortController();

      return {
        signal: activeController.signal,
        token: started.token,
      };
    },
    canCommit(token) {
      return shouldCommitPreviewResult(tracker, token);
    },
    invalidate() {
      activeController?.abort();
      activeController = null;
      tracker = invalidatePreviewRequests(tracker);
    },
  };
}

async function readJson(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch {
    throw new PreviewTransportError('UNKNOWN_DIAGNOSTIC', response.status);
  }
}

function admitResponse(response: Response): void {
  const expected =
    typeof window === 'undefined'
      ? null
      : new URL(EXTRACTION_PREVIEW_ENDPOINT, window.location.href).href;
  if (
    response.redirected ||
    (response.url !== '' && (expected === null || response.url !== expected))
  ) {
    throw new PreviewTransportError('UNKNOWN_DIAGNOSTIC', response.status);
  }
}

export async function requestExtractionPreview(
  rawUrl: string,
  signal: AbortSignal,
  request: typeof fetch = fetch,
): Promise<ExtractionPreviewResponse> {
  const csrf = readCsrfCookie(document.cookie);
  const response = await request(EXTRACTION_PREVIEW_ENDPOINT, {
    body: JSON.stringify({ url: rawUrl }),
    cache: 'no-store',
    credentials: 'same-origin',
    headers: {
      Accept: 'application/json, application/problem+json',
      'Content-Type': 'application/json',
      'X-PinPop-CSRF': csrf,
    },
    method: 'POST',
    redirect: 'error',
    signal,
  });
  admitResponse(response);
  const payload = await readJson(response);

  if (response.status !== 200) {
    try {
      if (
        typeof payload === 'object' &&
        payload !== null &&
        (payload as Record<string, unknown>).type === 'https://pinpop.example/problems/auth'
      ) {
        const problem = parseAuthProblem(payload, response.status);
        throw new PreviewTransportError('AUTH_REQUIRED', response.status, problem.retryable);
      }
      const problem = parseExtractionProblemResponse(payload);
      if (problem.status !== response.status) {
        throw new PreviewTransportError('UNKNOWN_DIAGNOSTIC', response.status);
      }
      throw new PreviewTransportError(
        problemDisplayKey(problem.code),
        problem.status,
        'retryable' in problem ? problem.retryable : false,
      );
    } catch (error) {
      if (error instanceof PreviewTransportError) {
        throw error;
      }
      throw new PreviewTransportError('UNKNOWN_DIAGNOSTIC', response.status);
    }
  }

  try {
    return parseExtractionPreviewResponse(payload);
  } catch {
    throw new PreviewTransportError('UNKNOWN_DIAGNOSTIC', response.status);
  }
}

export function isAbortError(error: unknown): boolean {
  return error instanceof Error && error.name === 'AbortError';
}
