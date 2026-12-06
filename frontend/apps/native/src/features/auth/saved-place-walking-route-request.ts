import {NEUTRAL_PLACE_HEADER} from '@pinpop/shared';
import {parseNeutralWalkingRouteProblem} from '@pinpop/shared/saved-place-walking-route';
import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import {
  SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS,
  buildSavedPlaceWalkingRouteTransportRequest,
  parseSavedPlaceWalkingRouteProblem,
  parseSavedPlaceWalkingRouteResponse,
  type SavedPlaceWalkingRoutePosition,
  type SavedPlaceWalkingRouteProblem,
  type SavedPlaceWalkingRouteResponse,
} from '@pinpop/shared/saved-place-walking-route';

import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';

export type NativeSavedPlaceWalkingRouteWireResult =
  | Readonly<{ kind: 'success'; response: SavedPlaceWalkingRouteResponse }>
  | Readonly<{ kind: 'feature-problem'; problem: SavedPlaceWalkingRouteProblem | ReturnType<typeof parseNeutralWalkingRouteProblem> }>
  | Readonly<{
      kind: 'local-failure';
      reason: 'REQUEST_DEADLINE' | 'NETWORK' | 'INVALID_RESPONSE';
      retryable: boolean;
    }>
  | Readonly<{ kind: 'auth-problem'; problem: AuthProblem }>;

export type AuthenticatedNativeSavedPlaceWalkingRouteResult =
  | Exclude<
      NativeSavedPlaceWalkingRouteWireResult,
      Readonly<{ kind: 'auth-problem'; problem: AuthProblem }>
    >
  | Readonly<{ kind: 'auth-handoff' }>;

export class NativeSavedPlaceWalkingRouteRequestAborted extends Error {
  constructor() {
    super('Native saved-place walking-route request was cancelled');
    this.name = 'NativeSavedPlaceWalkingRouteRequestAborted';
  }
}

class NativeSavedPlaceWalkingRouteResponseFailure extends Error {}

function isProblemJsonMediaType(value: string | null): boolean {
  if (value === null || /[\u0000-\u001f\u007f,]/u.test(value)) return false;
  const parts = value.split(';').map((part) => part.trim());
  if (parts[0]?.toLowerCase() !== 'application/problem+json') return false;
  return (
    parts.length === 1 ||
    (parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/iu.test(parts[1] ?? ''))
  );
}

function finalResponseMatchesOrigin(response: Response, origin: string): boolean {
  if (response.redirected) return false;
  try {
    return new URL(response.url).origin === origin;
  } catch {
    return false;
  }
}

async function readBoundedBody(
  response: Response,
  maximumBytes: number,
  signal: AbortSignal,
): Promise<Uint8Array> {
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    if (signal.aborted) throw new NativeSavedPlaceWalkingRouteRequestAborted();
    let part: ReadableStreamReadResult<Uint8Array>;
    try {
      part = await reader.read();
    } catch {
      if (signal.aborted) throw new NativeSavedPlaceWalkingRouteRequestAborted();
      throw new NativeSavedPlaceWalkingRouteResponseFailure();
    }
    if (part.done) break;
    length += part.value.byteLength;
    if (length > maximumBytes) {
      try {
        await reader.cancel();
      } catch {
        // The response is already rejected for exceeding the contract bound.
      }
      throw new NativeSavedPlaceWalkingRouteResponseFailure();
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

export class AuthenticatedNativeSavedPlaceWalkingRouteRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}

  request(
    accessToken: string,
    cardId: string,
    origin: SavedPlaceWalkingRoutePosition,
    externalSignal?: AbortSignal,
  ): Promise<NativeSavedPlaceWalkingRouteWireResult> {
    let transport: ReturnType<typeof buildSavedPlaceWalkingRouteTransportRequest>;
    try {
      transport = buildSavedPlaceWalkingRouteTransportRequest(cardId, origin);
    } catch {
      return Promise.resolve({
        kind: 'local-failure',
        reason: 'INVALID_RESPONSE',
        retryable: false,
      });
    }
    if (externalSignal?.aborted) {
      return Promise.reject(new NativeSavedPlaceWalkingRouteRequestAborted());
    }

    const identity = nativeRequestIdentity(this.dependencies, accessToken);
    const target = identity.origin + transport.path;
    const controller = new AbortController();
    const deadlineAt = Date.now() + transport.deadlineMs;
    let deadlineReached = false;
    let callerAborted = false;
    let rejectCaller: ((reason: NativeSavedPlaceWalkingRouteRequestAborted) => void) | null = null;
    const callerCancellation = new Promise<never>((_resolve, reject) => {
      rejectCaller = reject;
    });
    const abortFromCaller = () => {
      callerAborted = true;
      controller.abort();
      rejectCaller?.(new NativeSavedPlaceWalkingRouteRequestAborted());
    };
    externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
    if (externalSignal?.aborted) abortFromCaller();

    let resolveDeadline: ((result: NativeSavedPlaceWalkingRouteWireResult) => void) | null = null;
    const deadline = new Promise<NativeSavedPlaceWalkingRouteWireResult>((resolve) => {
      resolveDeadline = resolve;
    });
    const timer = globalThis.setTimeout(() => {
      deadlineReached = true;
      controller.abort();
      resolveDeadline?.({
        kind: 'local-failure',
        reason: 'REQUEST_DEADLINE',
        retryable: true,
      });
    }, transport.deadlineMs);

    return Promise.race([
      this.singleRequest(target, identity.authorization, transport, controller.signal, deadlineAt),
      deadline,
      callerCancellation,
    ])
      .catch((failure: unknown) => {
        if (callerAborted || externalSignal?.aborted) {
          throw new NativeSavedPlaceWalkingRouteRequestAborted();
        }
        if (deadlineReached || Date.now() >= deadlineAt) {
          return {
            kind: 'local-failure',
            reason: 'REQUEST_DEADLINE',
            retryable: true,
          } as const;
        }
        if (failure instanceof NativeSavedPlaceWalkingRouteRequestAborted) throw failure;
        return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false } as const;
      })
      .finally(() => {
        globalThis.clearTimeout(timer);
        externalSignal?.removeEventListener('abort', abortFromCaller);
      });
  }

  private async singleRequest(
    target: string,
    authorization: string,
    transport: ReturnType<typeof buildSavedPlaceWalkingRouteTransportRequest>,
    signal: AbortSignal,
    deadlineAt: number,
  ): Promise<NativeSavedPlaceWalkingRouteWireResult> {
    let response: Response;
    try {
      response = await this.dependencies.fetch(target, {
        body: transport.body,
        cache: transport.cache,
        credentials: 'omit',
        headers: {
          ...(this.dependencies.placeProfile === 'NAVER_V1' ? NEUTRAL_PLACE_HEADER : {}),
          Accept: transport.accept,
          Authorization: authorization,
          'Content-Type': transport.contentType,
        },
        method: transport.method,
        redirect: transport.redirect,
        signal,
      });
    } catch {
      if (signal.aborted) throw new NativeSavedPlaceWalkingRouteRequestAborted();
      return { kind: 'local-failure', reason: 'NETWORK', retryable: true };
    }
    if (!finalResponseMatchesOrigin(response, new URL(target).origin)) {
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }

    const contentType = response.headers.get('Content-Type');
    const maximumBytes =
      response.status === 200
        ? SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS.successBodyMaxBytes
        : SAVED_PLACE_WALKING_ROUTE_DEFAULT_LIMITS.problemBodyMaxBytes;
    let body: Uint8Array;
    try {
      body = await readBoundedBody(response, maximumBytes, signal);
    } catch (failure) {
      if (failure instanceof NativeSavedPlaceWalkingRouteRequestAborted) throw failure;
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }
    if (Date.now() >= deadlineAt) {
      return { kind: 'local-failure', reason: 'REQUEST_DEADLINE', retryable: true };
    }

    if (response.status === 200) {
      try {
        const parsed = parseSavedPlaceWalkingRouteResponse(body, response.status, contentType);
        return Date.now() >= deadlineAt
          ? { kind: 'local-failure', reason: 'REQUEST_DEADLINE', retryable: true }
          : { kind: 'success', response: parsed };
      } catch {
        return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
      }
    }
    if (!isProblemJsonMediaType(contentType)) {
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }
    try {
      const problem = this.dependencies.placeProfile === 'NAVER_V1' ? parseNeutralWalkingRouteProblem(JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(body)), response.status) : parseSavedPlaceWalkingRouteProblem(body, response.status, contentType);
      return Date.now() >= deadlineAt
        ? { kind: 'local-failure', reason: 'REQUEST_DEADLINE', retryable: true }
        : { kind: 'feature-problem', problem };
    } catch {
      // Auth and walking-route problem types are intentionally disjoint.
    }
    try {
      const problem = parseAuthProblem(decodeAuthJson(body, 'problem'), response.status);
      return Date.now() >= deadlineAt
        ? { kind: 'local-failure', reason: 'REQUEST_DEADLINE', retryable: true }
        : { kind: 'auth-problem', problem };
    } catch {
      return { kind: 'local-failure', reason: 'INVALID_RESPONSE', retryable: false };
    }
  }
}
