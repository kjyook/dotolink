import {
  decodeAuthJson,
  parseAuthProblem,
  projectAuthProblemAction,
  type AuthProblem,
} from '@pinpop/shared';
import {
  SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS,
  buildSavedPlaceWalkingRouteTransportRequest,
  parseSavedPlaceWalkingRouteProblem,
  parseSavedPlaceWalkingRouteResponse,
  type SavedPlaceWalkingRoutePosition,
  type SavedPlaceWalkingRouteProblem,
  type SavedPlaceWalkingRouteResponse,
} from '@pinpop/shared/saved-place-walking-route';

import { AuthCsrfCookieFailure, readCsrfCookie } from './auth-api';

const LOOPBACK_HOSTS = new Set(['127.0.0.1', '[::1]', 'localhost']);

export type SavedPlaceWalkingRouteRequestResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceWalkingRouteResponse }>
  | Readonly<{ kind: 'feature-problem'; problem: SavedPlaceWalkingRouteProblem }>
  | Readonly<{
      kind: 'local-failure';
      reason: 'REQUEST_DEADLINE' | 'NETWORK' | 'INVALID_RESPONSE';
      retryable: boolean;
    }>
  | Readonly<{ kind: 'auth-problem'; problem: AuthProblem }>;

export type AuthenticatedSavedPlaceWalkingRouteRequestResult =
  | Exclude<
      SavedPlaceWalkingRouteRequestResult,
      Readonly<{ kind: 'auth-problem'; problem: AuthProblem }>
    >
  | Readonly<{ kind: 'auth-handoff' }>;

export class SavedPlaceWalkingRouteRequestAborted extends Error {
  constructor() {
    super('Saved-place walking-route request was cancelled');
    this.name = 'SavedPlaceWalkingRouteRequestAborted';
  }
}

export async function recoverSavedPlaceWalkingRoutePrincipal<T>(
  principalIsCurrent: () => boolean,
  recover: () => Promise<T>,
  activate: (recovered: T) => void,
): Promise<void> {
  if (!principalIsCurrent()) throw new SavedPlaceWalkingRouteRequestAborted();
  const recovered = await recover();
  if (!principalIsCurrent()) throw new SavedPlaceWalkingRouteRequestAborted();
  activate(recovered);
}

export interface SavedPlaceWalkingRouteRequestDependencies {
  readonly fetch: typeof fetch;
  readonly cookieHeader: () => string;
  readonly origin: () => string;
  readonly recoverSession: () => Promise<void>;
  readonly rebindCsrf: () => Promise<void>;
}

interface RequestBudget {
  accessRefreshUsed: boolean;
  csrfRebindUsed: boolean;
}

class ResponseReadFailure extends Error {}

function isProblemJsonMediaType(value: string | null): boolean {
  if (value === null || /[\u0000-\u001f\u007f,]/u.test(value)) return false;
  const parts = value.split(';').map((part) => part.trim());
  if (parts[0]?.toLowerCase() !== 'application/problem+json') return false;
  if (parts.length === 1) return true;
  return parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/iu.test(parts[1] ?? '');
}

function canonicalOrigin(value: string): string {
  let parsed: URL;
  try {
    parsed = new URL(value);
  } catch {
    throw new ResponseReadFailure();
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
    throw new ResponseReadFailure();
  }
  return value;
}

function finalResponseMatchesOrigin(response: Response, origin: string): boolean {
  try {
    const finalUrl = new URL(response.url);
    return finalUrl.origin === origin;
  } catch {
    return false;
  }
}

async function readBounded(
  response: Response,
  maximum: number,
  signal: AbortSignal,
): Promise<Uint8Array> {
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    if (signal.aborted) throw new SavedPlaceWalkingRouteRequestAborted();
    let part: ReadableStreamReadResult<Uint8Array>;
    try {
      part = await reader.read();
    } catch {
      if (signal.aborted) throw new SavedPlaceWalkingRouteRequestAborted();
      throw new ResponseReadFailure();
    }
    if (part.done) break;
    length += part.value.byteLength;
    if (length > maximum) {
      try {
        await reader.cancel();
      } catch {
        // The response is already rejected for exceeding the contract bound.
      }
      throw new ResponseReadFailure();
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

export class SavedPlaceWalkingRouteRequester {
  constructor(private readonly dependencies: SavedPlaceWalkingRouteRequestDependencies) {}

  request(
    cardId: string,
    origin: SavedPlaceWalkingRoutePosition,
    externalSignal?: AbortSignal,
  ): Promise<SavedPlaceWalkingRouteRequestResult> {
    const transport = buildSavedPlaceWalkingRouteTransportRequest(cardId, origin);
    const controller = new AbortController();
    const budget: RequestBudget = { accessRefreshUsed: false, csrfRebindUsed: false };
    let deadlineReached = false;
    let rejectCaller: ((failure: Error) => void) | null = null;
    const callerAbort = new Promise<never>((_resolve, reject) => {
      rejectCaller = reject;
    });
    const abortFromCaller = () => {
      controller.abort();
      rejectCaller?.(new SavedPlaceWalkingRouteRequestAborted());
    };
    if (externalSignal?.aborted) {
      return Promise.reject(new SavedPlaceWalkingRouteRequestAborted());
    }
    externalSignal?.addEventListener('abort', abortFromCaller, { once: true });

    let resolveDeadline: ((result: SavedPlaceWalkingRouteRequestResult) => void) | null = null;
    const deadline = new Promise<SavedPlaceWalkingRouteRequestResult>((resolve) => {
      resolveDeadline = resolve;
    });
    const timeout = globalThis.setTimeout(() => {
      deadlineReached = true;
      controller.abort();
      resolveDeadline?.({
        kind: 'local-failure',
        reason: 'REQUEST_DEADLINE',
        retryable: true,
      });
    }, transport.deadlineMs);

    return Promise.race([this.run(transport, budget, controller.signal), deadline, callerAbort])
      .catch((failure: unknown) => {
        if (externalSignal?.aborted) throw new SavedPlaceWalkingRouteRequestAborted();
        if (deadlineReached) {
          return {
            kind: 'local-failure',
            reason: 'REQUEST_DEADLINE',
            retryable: true,
          } as const;
        }
        if (failure instanceof SavedPlaceWalkingRouteRequestAborted) throw failure;
        return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false } as const;
      })
      .finally(() => {
        globalThis.clearTimeout(timeout);
        externalSignal?.removeEventListener('abort', abortFromCaller);
      });
  }

  private async run(
    transport: ReturnType<typeof buildSavedPlaceWalkingRouteTransportRequest>,
    budget: RequestBudget,
    signal: AbortSignal,
  ): Promise<SavedPlaceWalkingRouteRequestResult> {
    for (;;) {
      if (signal.aborted) throw new SavedPlaceWalkingRouteRequestAborted();
      let csrf: string;
      try {
        csrf = readCsrfCookie(this.dependencies.cookieHeader());
      } catch (failure) {
        if (!(failure instanceof AuthCsrfCookieFailure) || budget.csrfRebindUsed) {
          return { kind: 'auth-problem', problem: csrfProblem() };
        }
        budget.csrfRebindUsed = true;
        try {
          await this.dependencies.rebindCsrf();
        } catch {
          return { kind: 'auth-problem', problem: csrfProblem() };
        }
        continue;
      }

      let result: SavedPlaceWalkingRouteRequestResult;
      try {
        result = await this.singleRequest(transport, csrf, signal);
      } catch (failure) {
        if (failure instanceof SavedPlaceWalkingRouteRequestAborted) throw failure;
        return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
      }

      if (result.kind !== 'auth-problem') return result;
      const action = projectAuthProblemAction(result.problem.code, 'web');
      if (action.next === 'refresh-once' && !budget.accessRefreshUsed) {
        budget.accessRefreshUsed = true;
        try {
          await this.dependencies.recoverSession();
        } catch {
          return result;
        }
        continue;
      }
      if (action.next === 'csrf-rebind-once' && !budget.csrfRebindUsed) {
        budget.csrfRebindUsed = true;
        try {
          await this.dependencies.rebindCsrf();
        } catch {
          return result;
        }
        continue;
      }
      return result;
    }
  }

  private async singleRequest(
    transport: ReturnType<typeof buildSavedPlaceWalkingRouteTransportRequest>,
    csrf: string,
    signal: AbortSignal,
  ): Promise<SavedPlaceWalkingRouteRequestResult> {
    let browserOrigin: string;
    try {
      browserOrigin = canonicalOrigin(this.dependencies.origin());
    } catch {
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }

    let response: Response;
    try {
      response = await this.dependencies.fetch(transport.path, {
        body: transport.body,
        cache: transport.cache,
        credentials: 'same-origin',
        headers: {
          Accept: transport.accept,
          'Content-Type': transport.contentType,
          'X-PinPop-CSRF': csrf,
        },
        method: transport.method,
        redirect: transport.redirect,
        signal,
      });
    } catch {
      if (signal.aborted) throw new SavedPlaceWalkingRouteRequestAborted();
      return { kind: 'local-failure', reason: 'NETWORK', retryable: true };
    }
    if (!finalResponseMatchesOrigin(response, browserOrigin)) {
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }

    const contentType = response.headers.get('Content-Type');
    const maximum =
      response.status === 200
        ? SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS.successBodyMaxBytes
        : SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS.problemBodyMaxBytes;
    let body: Uint8Array;
    try {
      body = await readBounded(response, maximum, signal);
    } catch (failure) {
      if (failure instanceof SavedPlaceWalkingRouteRequestAborted) throw failure;
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }

    if (response.status === 200) {
      try {
        return {
          kind: 'success',
          response: parseSavedPlaceWalkingRouteResponse(body, response.status, contentType),
        };
      } catch {
        return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
      }
    }

    if (!isProblemJsonMediaType(contentType)) {
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }
    try {
      return {
        kind: 'feature-problem',
        problem: parseSavedPlaceWalkingRouteProblem(body, response.status, contentType),
      };
    } catch {
      // Auth and walking-route problem types are intentionally disjoint.
    }
    try {
      return {
        kind: 'auth-problem',
        problem: parseAuthProblem(decodeAuthJson(body, 'problem'), response.status),
      };
    } catch {
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }
  }
}

function csrfProblem(): AuthProblem {
  return {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status: 403,
    code: 'AUTH_CSRF_INVALID',
    retryable: true,
  };
}

export function createBrowserSavedPlaceWalkingRouteRequester(
  recoverSession: () => Promise<void>,
  rebindCsrf: () => Promise<void>,
): SavedPlaceWalkingRouteRequester {
  return new SavedPlaceWalkingRouteRequester({
    fetch: globalThis.fetch.bind(globalThis),
    cookieHeader: () => document.cookie,
    origin: () => window.location.origin,
    recoverSession,
    rebindCsrf,
  });
}
