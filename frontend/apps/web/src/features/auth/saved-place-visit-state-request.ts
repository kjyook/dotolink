import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import {
  parseSavedPlaceVisitCardId,
  parseSavedPlaceVisitProblem,
  parseSavedPlaceVisitStateResponse,
  SAVED_PLACE_VISIT_PROBLEM_MAX_BYTES,
  SAVED_PLACE_VISIT_SUCCESS_MAX_BYTES,
  type SavedPlaceVisitProblem,
  type SavedPlaceVisitStateResponse,
} from '@pinpop/shared/saved-place-visit';

export const SAVED_PLACE_VISIT_STATE_REQUEST_DEADLINE_MS = 8_000;

export type SavedPlaceVisitStateRequestResult =
  | Readonly<{ kind: 'success'; value: SavedPlaceVisitStateResponse }>
  | Readonly<{ kind: 'problem'; problem: SavedPlaceVisitProblem }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: false }>;

function mediaType(value: string | null): string | null {
  if (value === null) return null;
  const parts = value.split(';').map((part) => part.trim());
  if (parts.length === 1) return parts[0]?.toLowerCase() ?? null;
  if (parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/i.test(parts[1] ?? '')) {
    return parts[0]?.toLowerCase() ?? null;
  }
  return null;
}

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const part = await reader.read();
    if (part.done) break;
    length += part.value.byteLength;
    if (length > maximum) {
      await reader.cancel().catch(() => undefined);
      throw new Error('saved-place visit-state body exceeded its cap');
    }
    chunks.push(part.value);
  }
  const body = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    body.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return body;
}

function hasCanonicalLength(response: Response, observedBytes: number): boolean {
  const value = response.headers.get('Content-Length');
  return value !== null && /^(?:0|[1-9][0-9]*)$/.test(value) && Number(value) === observedBytes;
}

function hasVisitSecurityHeaders(response: Response): boolean {
  return (
    response.headers.get('Cache-Control') === 'private, no-store, max-age=0' &&
    response.headers.get('Pragma') === 'no-cache' &&
    response.headers.get('X-Content-Type-Options') === 'nosniff' &&
    response.headers.get('ETag') === null
  );
}

function hasAuthSecurityHeaders(response: Response): boolean {
  return response.headers.get('Cache-Control') === 'no-store';
}

function retryNotBeforeEpochMs(response: Response): number | null {
  return response.status === 429 && response.headers.get('Retry-After') === '60'
    ? Date.now() + 60_000
    : null;
}

export async function requestSavedPlaceVisitState(
  cardId: string,
  externalSignal?: AbortSignal,
): Promise<SavedPlaceVisitStateRequestResult> {
  let canonicalCardId: string;
  try {
    canonicalCardId = parseSavedPlaceVisitCardId(cardId);
  } catch {
    return { kind: 'transport', outcomeUnknown: false };
  }
  if (externalSignal?.aborted) return { kind: 'transport', outcomeUnknown: false };

  const controller = new AbortController();
  let settleDeadline!: (result: SavedPlaceVisitStateRequestResult) => void;
  const deadline = new Promise<SavedPlaceVisitStateRequestResult>((resolve) => {
    settleDeadline = resolve;
  });
  const abortFromCaller = () => {
    controller.abort();
    settleDeadline({ kind: 'transport', outcomeUnknown: false });
  };
  externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
  const timeout = globalThis.setTimeout(() => {
    controller.abort();
    settleDeadline({ kind: 'transport', outcomeUnknown: false });
  }, SAVED_PLACE_VISIT_STATE_REQUEST_DEADLINE_MS);

  const perform = async (): Promise<SavedPlaceVisitStateRequestResult> => {
    let response: Response;
    try {
      response = await fetch(
        `/api/v1/saved-place-cards/${encodeURIComponent(canonicalCardId)}/visit-state`,
        {
          method: 'GET',
          cache: 'no-store',
          credentials: 'same-origin',
          redirect: 'error',
          headers: { Accept: 'application/json, application/problem+json' },
          signal: controller.signal,
        },
      );
    } catch {
      return { kind: 'transport', outcomeUnknown: false };
    }
    if (response.redirected) return { kind: 'transport', outcomeUnknown: false };

    const success = response.status === 200;
    if (
      mediaType(response.headers.get('Content-Type')) !==
      (success ? 'application/json' : 'application/problem+json')
    ) {
      return { kind: 'transport', outcomeUnknown: false };
    }

    let bytes: Uint8Array;
    try {
      bytes = await readBounded(
        response,
        success ? SAVED_PLACE_VISIT_SUCCESS_MAX_BYTES : SAVED_PLACE_VISIT_PROBLEM_MAX_BYTES,
      );
    } catch {
      return { kind: 'transport', outcomeUnknown: false };
    }
    if (!hasCanonicalLength(response, bytes.byteLength)) {
      return { kind: 'transport', outcomeUnknown: false };
    }

    if (success) {
      if (!hasVisitSecurityHeaders(response)) {
        return { kind: 'transport', outcomeUnknown: false };
      }
      try {
        return { kind: 'success', value: parseSavedPlaceVisitStateResponse(bytes, []) };
      } catch {
        return { kind: 'transport', outcomeUnknown: false };
      }
    }

    try {
      const problem = parseSavedPlaceVisitProblem(bytes, response.status, []);
      if (!hasVisitSecurityHeaders(response)) {
        return { kind: 'transport', outcomeUnknown: false };
      }
      return { kind: 'problem', problem };
    } catch {
      // Visit and auth problems are exact, disjoint contracts.
    }
    try {
      const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
      if (!hasAuthSecurityHeaders(response)) {
        return { kind: 'transport', outcomeUnknown: false };
      }
      return { kind: 'auth', problem, retryNotBeforeEpochMs: retryNotBeforeEpochMs(response) };
    } catch {
      return { kind: 'transport', outcomeUnknown: false };
    }
  };

  try {
    return await Promise.race([perform(), deadline]);
  } finally {
    globalThis.clearTimeout(timeout);
    externalSignal?.removeEventListener('abort', abortFromCaller);
  }
}
