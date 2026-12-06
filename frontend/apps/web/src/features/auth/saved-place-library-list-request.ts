import { decodeAuthJson, parseAuthProblem, projectAuthProblemAction } from '@pinpop/shared/auth';
import {
  decodeSavedPlaceCardQueryJson,
  parseSavedPlaceCardListResponse,
  parseSavedPlaceCardQueryProblem,
  type SavedPlaceCardListResponse,
} from '@pinpop/shared/saved-place-card-query';
import {
  projectSavedPlaceLibraryAuthAction,
  SAVED_PLACE_LIBRARY_LIST_ENDPOINT,
  SAVED_PLACE_LIBRARY_PROBLEM_BODY_CAP_BYTES,
  SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS,
  SAVED_PLACE_LIBRARY_SUCCESS_BODY_CAP_BYTES,
  type SavedPlaceLibraryFailure,
  type SavedPlaceLibraryListQuery,
} from '@pinpop/shared/saved-place-card-library-list-client';

export type SavedPlaceLibraryListRequestResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceCardListResponse }>
  | Readonly<{ kind: 'failure'; failure: SavedPlaceLibraryFailure }>;

export class SavedPlaceLibraryListRequestAborted extends Error {
  constructor() {
    super('Saved-place library list request was cancelled');
    this.name = 'SavedPlaceLibraryListRequestAborted';
  }
}

class BodyFailure extends Error {
  constructor(readonly reason: 'interrupted' | 'too-large') {
    super(reason);
  }
}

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
  try {
    for (;;) {
      const part = await reader.read();
      if (part.done) break;
      length += part.value.byteLength;
      if (length > maximum) {
        await reader.cancel();
        throw new BodyFailure('too-large');
      }
      chunks.push(part.value);
    }
  } catch (failure) {
    if (failure instanceof BodyFailure) throw failure;
    throw new BodyFailure('interrupted');
  }
  const result = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    result.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return result;
}

function path(query: SavedPlaceLibraryListQuery): string {
  if (!('cursor' in query)) return SAVED_PLACE_LIBRARY_LIST_ENDPOINT;
  return `${SAVED_PLACE_LIBRARY_LIST_ENDPOINT}?${new URLSearchParams({ cursor: query.cursor }).toString()}`;
}

function retryNotBefore(response: Response, nowEpochMs: number): number | null {
  return response.headers.get('Retry-After') === '60' ? nowEpochMs + 60_000 : null;
}

export async function requestSavedPlaceLibraryList(
  query: SavedPlaceLibraryListQuery,
  alreadyRanAutomaticAuth: boolean,
  externalSignal?: AbortSignal,
): Promise<SavedPlaceLibraryListRequestResult> {
  if (externalSignal?.aborted) throw new SavedPlaceLibraryListRequestAborted();
  const controller = new AbortController();
  let timedOut = false;
  let rejectCaller: ((reason: Error) => void) | null = null;
  const callerAbort = new Promise<never>((_resolve, reject) => {
    rejectCaller = reject;
  });
  const abortFromCaller = () => {
    controller.abort();
    rejectCaller?.(new SavedPlaceLibraryListRequestAborted());
  };
  externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
  if (externalSignal?.aborted) abortFromCaller();
  let resolveDeadline: ((result: SavedPlaceLibraryListRequestResult) => void) | null = null;
  const deadline = new Promise<SavedPlaceLibraryListRequestResult>((resolve) => {
    resolveDeadline = resolve;
  });
  const timeout = globalThis.setTimeout(() => {
    timedOut = true;
    controller.abort();
    resolveDeadline?.({
      kind: 'failure',
      failure: { kind: 'transport', reason: 'timeout' },
    });
  }, SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
  const operation = (async (): Promise<SavedPlaceLibraryListRequestResult> => {
    let response: Response;
    try {
      response = await fetch(path(query), {
        method: 'GET',
        cache: 'no-store',
        credentials: 'same-origin',
        redirect: 'error',
        headers: { Accept: 'application/json, application/problem+json' },
        signal: controller.signal,
      });
    } catch {
      if (externalSignal?.aborted) throw new SavedPlaceLibraryListRequestAborted();
      return {
        kind: 'failure',
        failure: { kind: 'transport', reason: timedOut ? 'timeout' : 'network' },
      };
    }

    const type = mediaType(response.headers.get('Content-Type'));
    const success = response.status === 200;
    if (
      (success && type !== 'application/json') ||
      (!success && type !== 'application/problem+json') ||
      (!success && (response.status < 400 || response.status > 599))
    ) {
      controller.abort();
      return {
        kind: 'failure',
        failure: { kind: 'transport', reason: 'wrong-media-type' },
      };
    }

    let body: Uint8Array;
    try {
      body = await readBounded(
        response,
        success
          ? SAVED_PLACE_LIBRARY_SUCCESS_BODY_CAP_BYTES
          : SAVED_PLACE_LIBRARY_PROBLEM_BODY_CAP_BYTES,
      );
    } catch (failure) {
      if (externalSignal?.aborted) throw new SavedPlaceLibraryListRequestAborted();
      if (timedOut) {
        return {
          kind: 'failure',
          failure: { kind: 'transport', reason: 'timeout' },
        };
      }
      return {
        kind: 'failure',
        failure: {
          kind: 'transport',
          reason:
            failure instanceof BodyFailure && failure.reason === 'too-large'
              ? success
                ? 'success-body-oversize'
                : 'problem-body-oversize'
              : 'body-interrupted',
        },
      };
    }

    if (success) {
      try {
        return {
          kind: 'success',
          response: parseSavedPlaceCardListResponse(decodeSavedPlaceCardQueryJson(body)),
        };
      } catch {
        return {
          kind: 'failure',
          failure: { kind: 'transport', reason: 'response-parse-failed' },
        };
      }
    }

    const decoded = (() => {
      try {
        return decodeSavedPlaceCardQueryJson(body);
      } catch {
        return null;
      }
    })();
    if (decoded !== null) {
      try {
        return {
          kind: 'failure',
          failure: {
            kind: 'query-problem',
            problem: parseSavedPlaceCardQueryProblem(decoded, response.status),
          },
        };
      } catch {
        // Auth and saved-place query problems are exact disjoint contracts.
      }
    }
    try {
      const problem = parseAuthProblem(decodeAuthJson(body, 'problem'), response.status);
      const action = projectAuthProblemAction(problem.code, 'web');
      return {
        kind: 'failure',
        failure: {
          kind: 'auth',
          projection: projectSavedPlaceLibraryAuthAction(action, {
            channel: 'web',
            alreadyRanAutomaticAuth,
            retryNotBeforeEpochMs: retryNotBefore(response, Date.now()),
          }),
        },
      };
    } catch {
      return {
        kind: 'failure',
        failure: { kind: 'transport', reason: 'response-parse-failed' },
      };
    }
  })();
  try {
    return await Promise.race([operation, deadline, callerAbort]);
  } finally {
    globalThis.clearTimeout(timeout);
    externalSignal?.removeEventListener('abort', abortFromCaller);
  }
}
