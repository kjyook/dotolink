import {
  decodeAuthJson,
  parseAuthProblem,
  projectAuthProblemAction,
  projectAuthTransportFailureAction,
  type AuthProblem,
  type SavedPlaceCardSaveRequest,
} from '@pinpop/shared';
import {
  decodeSavedPlaceCardJson,
  parseSavedPlaceCardProblem,
} from '@pinpop/shared/saved-place-card';
import type { SavedPlaceCardFailureCompletion } from '@pinpop/shared/saved-place-card-client';

import { AuthApiFailure, AuthCsrfCookieFailure, readCsrfCookie } from './auth-api';

export const SAVED_PLACE_CARD_WEB_PATH = '/api/v1/saved-place-cards/batch';
export const SAVED_PLACE_CARD_WEB_DEADLINE_MS = 8_000;
export const SAVED_PLACE_CARD_WEB_SUCCESS_MAX_BYTES = 32 * 1_024;
export const SAVED_PLACE_CARD_WEB_PROBLEM_MAX_BYTES = 8 * 1_024;
export const SAVED_PLACE_CARD_AUTH_BACKOFF_MS = 60_000;

const JSON_MEDIA_TYPE = 'application/json';
const PROBLEM_MEDIA_TYPE = 'application/problem+json';
const LOOPBACK_HOSTS = new Set(['127.0.0.1', '[::1]', 'localhost']);

export type AuthenticatedSavedPlaceCardRequestResult =
  | { readonly kind: 'success'; readonly body: unknown }
  | {
      readonly kind: 'failure';
      readonly completion: SavedPlaceCardFailureCompletion;
    };

export class AuthenticatedSavedPlaceCardRequestAborted extends Error {
  constructor() {
    super('Saved-place request was cancelled');
    this.name = 'AuthenticatedSavedPlaceCardRequestAborted';
  }
}

export interface AuthenticatedSavedPlaceCardRequestDependencies {
  readonly fetch: typeof fetch;
  readonly cookieHeader: () => string;
  readonly origin: () => string;
  readonly now: () => number;
  readonly recoverSession: () => Promise<void>;
  readonly rebindCsrf: () => Promise<void>;
}

interface AttemptBudget {
  readonly body: string;
  accessRefreshUsed: boolean;
  csrfRebindUsed: boolean;
}

type SingleRequestResult =
  | AuthenticatedSavedPlaceCardRequestResult
  | {
      readonly kind: 'auth-problem';
      readonly problem: AuthProblem;
      readonly retryAfterSeconds: number | null;
    };

class ResponseReadFailure extends Error {
  constructor(readonly reason: 'interrupted' | 'too-large') {
    super(`Saved-place response read ${reason}`);
    this.name = 'ResponseReadFailure';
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

function canonicalOrigin(value: string): string {
  let parsed: URL;
  try {
    parsed = new URL(value);
  } catch {
    throw new AuthApiFailure('contract');
  }
  if (
    (parsed.protocol !== 'https:' &&
      !(parsed.protocol === 'http:' && LOOPBACK_HOSTS.has(parsed.hostname))) ||
    parsed.origin !== value ||
    parsed.pathname !== '/' ||
    parsed.search !== '' ||
    parsed.hash !== '' ||
    parsed.username !== '' ||
    parsed.password !== ''
  ) {
    throw new AuthApiFailure('contract');
  }
  return value;
}

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    let part: ReadableStreamReadResult<Uint8Array>;
    try {
      part = await reader.read();
    } catch {
      throw new ResponseReadFailure('interrupted');
    }
    if (part.done) break;
    length += part.value.byteLength;
    if (length > maximum) {
      try {
        await reader.cancel();
      } catch {
        // The bounded response is already rejected.
      }
      throw new ResponseReadFailure('too-large');
    }
    chunks.push(part.value);
  }
  const bytes = new Uint8Array(length);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

function retryAfterSeconds(response: Response): number | null {
  return response.status === 429 && response.headers.get('Retry-After') === '60' ? 60 : null;
}

function observedInvalid(
  status: number,
  nowEpochMs: number,
): AuthenticatedSavedPlaceCardRequestResult {
  return {
    kind: 'failure',
    completion: { kind: 'observed-response-invalid', status, nowEpochMs },
  };
}

function authCompletion(
  problem: AuthProblem,
  retryAfter: number | null,
  nowEpochMs: number,
): AuthenticatedSavedPlaceCardRequestResult {
  const action = projectAuthProblemAction(problem.code, 'web');
  const retryNotBeforeEpochMs =
    action.next === 'retry-after-backoff' ? nowEpochMs + (retryAfter ?? 60) * 1_000 : null;
  return {
    kind: 'failure',
    completion: {
      kind: 'auth-action',
      action,
      retryNotBeforeEpochMs,
    },
  };
}

function recoveryFailure(
  failure: unknown,
  nowEpochMs: number,
): AuthenticatedSavedPlaceCardRequestResult {
  if (failure instanceof AuthCsrfCookieFailure) {
    return authCompletion(
      {
        type: 'https://pinpop.example/problems/auth',
        title: 'Authentication request failed',
        status: 403,
        code: 'AUTH_CSRF_INVALID',
        retryable: true,
      },
      null,
      nowEpochMs,
    );
  }
  if (failure instanceof AuthApiFailure) {
    if (failure.kind === 'problem' && failure.problem !== null) {
      return authCompletion(failure.problem, failure.retryAfterSeconds, nowEpochMs);
    }
    if (failure.kind === 'contract') {
      return observedInvalid(400, nowEpochMs);
    }
  }
  return {
    kind: 'failure',
    completion: {
      kind: 'auth-transport-unavailable',
      action: projectAuthTransportFailureAction('web'),
      retryNotBeforeEpochMs: nowEpochMs + SAVED_PLACE_CARD_AUTH_BACKOFF_MS,
    },
  };
}

export class AuthenticatedSavedPlaceCardRequester {
  private readonly attemptBudgets = new WeakMap<SavedPlaceCardSaveRequest, AttemptBudget>();
  private readonly inFlight = new WeakMap<
    SavedPlaceCardSaveRequest,
    Promise<AuthenticatedSavedPlaceCardRequestResult>
  >();

  constructor(private readonly dependencies: AuthenticatedSavedPlaceCardRequestDependencies) {}

  request(
    request: SavedPlaceCardSaveRequest,
    signal?: AbortSignal,
  ): Promise<AuthenticatedSavedPlaceCardRequestResult> {
    const current = this.inFlight.get(request);
    if (current !== undefined) return current;
    const operation = this.run(request, signal).finally(() => {
      this.inFlight.delete(request);
    });
    this.inFlight.set(request, operation);
    return operation;
  }

  private budget(request: SavedPlaceCardSaveRequest): AttemptBudget {
    const current = this.attemptBudgets.get(request);
    if (current !== undefined) return current;
    const created: AttemptBudget = {
      body: JSON.stringify(request),
      accessRefreshUsed: false,
      csrfRebindUsed: false,
    };
    this.attemptBudgets.set(request, created);
    return created;
  }

  private async run(
    request: SavedPlaceCardSaveRequest,
    signal?: AbortSignal,
  ): Promise<AuthenticatedSavedPlaceCardRequestResult> {
    const budget = this.budget(request);
    for (;;) {
      let result: SingleRequestResult;
      try {
        result = await this.singleRequest(budget.body, signal, "selections" in request ? "/api/v2/saved-place-cards/batch" : SAVED_PLACE_CARD_WEB_PATH);
      } catch (failure) {
        if (failure instanceof AuthenticatedSavedPlaceCardRequestAborted) throw failure;
        if (failure instanceof AuthCsrfCookieFailure && !budget.csrfRebindUsed) {
          budget.csrfRebindUsed = true;
          try {
            await this.dependencies.rebindCsrf();
          } catch (rebindFailure) {
            return recoveryFailure(rebindFailure, this.dependencies.now());
          }
          continue;
        }
        return recoveryFailure(failure, this.dependencies.now());
      }

      if (result.kind !== 'auth-problem') return result;
      const action = projectAuthProblemAction(result.problem.code, 'web');
      if (action.next === 'refresh-once' && !budget.accessRefreshUsed) {
        budget.accessRefreshUsed = true;
        try {
          await this.dependencies.recoverSession();
        } catch (failure) {
          return recoveryFailure(failure, this.dependencies.now());
        }
        continue;
      }
      if (action.next === 'csrf-rebind-once' && !budget.csrfRebindUsed) {
        budget.csrfRebindUsed = true;
        try {
          await this.dependencies.rebindCsrf();
        } catch (failure) {
          return recoveryFailure(failure, this.dependencies.now());
        }
        continue;
      }
      return authCompletion(result.problem, result.retryAfterSeconds, this.dependencies.now());
    }
  }

  private singleRequest(body: string, externalSignal: AbortSignal | undefined, path: string): Promise<SingleRequestResult> {
    const controller = new AbortController();
    let timedOut = false;
    let rejectCaller: ((reason: Error) => void) | null = null;
    const callerAbort = new Promise<never>((_resolve, reject) => {
      rejectCaller = reject;
    });
    const abortFromCaller = () => {
      controller.abort();
      rejectCaller?.(new AuthenticatedSavedPlaceCardRequestAborted());
    };
    if (externalSignal?.aborted) {
      return Promise.reject(new AuthenticatedSavedPlaceCardRequestAborted());
    }
    externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
    let rejectDeadline: ((reason: Error) => void) | null = null;
    const deadline = new Promise<never>((_resolve, reject) => {
      rejectDeadline = reject;
    });
    const timeout = globalThis.setTimeout(() => {
      timedOut = true;
      controller.abort();
      rejectDeadline?.(new AuthApiFailure('transport'));
    }, SAVED_PLACE_CARD_WEB_DEADLINE_MS);

    const operation = (async (): Promise<SingleRequestResult> => {
      canonicalOrigin(this.dependencies.origin());
      const csrf = readCsrfCookie(this.dependencies.cookieHeader());
      let response: Response;
      try {
        response = await this.dependencies.fetch(path, {
          body,
          cache: 'no-store',
          credentials: 'same-origin',
          headers: {
            Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
            'Content-Type': JSON_MEDIA_TYPE,
            'X-PinPop-CSRF': csrf,
          },
          method: 'POST',
          redirect: 'error',
          signal: controller.signal,
        });
      } catch {
        if (externalSignal?.aborted) throw new AuthenticatedSavedPlaceCardRequestAborted();
        return {
          kind: 'failure',
          completion: { kind: 'outcome-unknown' },
        };
      }

      if (response.status === 200) {
        if (mediaType(response.headers.get('Content-Type')) !== JSON_MEDIA_TYPE) {
          return observedInvalid(response.status, this.dependencies.now());
        }
        try {
          const bytes = await readBounded(response, SAVED_PLACE_CARD_WEB_SUCCESS_MAX_BYTES);
          return {
            kind: 'success',
            body: decodeSavedPlaceCardJson(bytes, 'response'),
          };
        } catch (failure) {
          if (externalSignal?.aborted) throw new AuthenticatedSavedPlaceCardRequestAborted();
          if (failure instanceof ResponseReadFailure && failure.reason === 'interrupted') {
            return { kind: 'failure', completion: { kind: 'outcome-unknown' } };
          }
          return observedInvalid(response.status, this.dependencies.now());
        }
      }

      if (response.status >= 200 && response.status <= 299) {
        return observedInvalid(response.status, this.dependencies.now());
      }
      if (mediaType(response.headers.get('Content-Type')) !== PROBLEM_MEDIA_TYPE) {
        return observedInvalid(response.status, this.dependencies.now());
      }
      let bytes: Uint8Array;
      try {
        bytes = await readBounded(response, SAVED_PLACE_CARD_WEB_PROBLEM_MAX_BYTES);
      } catch (failure) {
        if (externalSignal?.aborted) throw new AuthenticatedSavedPlaceCardRequestAborted();
        if (failure instanceof ResponseReadFailure && failure.reason === 'interrupted') {
          return { kind: 'failure', completion: { kind: 'outcome-unknown' } };
        }
        return observedInvalid(response.status, this.dependencies.now());
      }
      try {
        const decoded = decodeSavedPlaceCardJson(bytes, 'problem');
        const problem = parseSavedPlaceCardProblem(decoded, response.status);
        return {
          kind: 'failure',
          completion: { kind: 'saved-place-problem', problem, ...(problem.code === 'SAVED_PLACE_CARD_RATE_LIMITED'
              ? { retryNotBeforeEpochMs: this.dependencies.now() + Math.max(1, Math.min(60, retryAfterSeconds(response) ?? 60)) * 1000 } : {}) },
        };
      } catch {
        // Auth and saved-place problems intentionally have disjoint exact types.
      }
      try {
        const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
        return {
          kind: 'auth-problem',
          problem,
          retryAfterSeconds: retryAfterSeconds(response),
        };
      } catch {
        return observedInvalid(response.status, this.dependencies.now());
      }
    })();

    return Promise.race([operation, deadline, callerAbort])
      .catch((failure: unknown) => {
        if (externalSignal?.aborted) throw new AuthenticatedSavedPlaceCardRequestAborted();
        if (timedOut) {
          return { kind: 'failure', completion: { kind: 'outcome-unknown' } } as const;
        }
        throw failure;
      })
      .finally(() => {
        globalThis.clearTimeout(timeout);
        externalSignal?.removeEventListener('abort', abortFromCaller);
      });
  }
}

export function createBrowserAuthenticatedSavedPlaceCardRequester(
  recoverSession: () => Promise<void>,
  rebindCsrf: () => Promise<void>,
): AuthenticatedSavedPlaceCardRequester {
  return new AuthenticatedSavedPlaceCardRequester({
    fetch: globalThis.fetch.bind(globalThis),
    cookieHeader: () => document.cookie,
    origin: () => window.location.origin,
    now: () => Date.now(),
    recoverSession,
    rebindCsrf,
  });
}
