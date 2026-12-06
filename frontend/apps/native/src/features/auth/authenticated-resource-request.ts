import type { PlaceEffectiveProfile } from '@pinpop/shared';
import {
  AUTH_ACCESS_TOKEN_PREFIX,
  decodeAuthJson,
  parseAuthProblem,
  type AuthProblem,
  type SavedPlaceCardSaveRequest,
} from '@pinpop/shared';
import {
  decodeSavedPlaceCardJson,
  parseSavedPlaceCardProblem,
} from '@pinpop/shared/saved-place-card';
import type { SavedPlaceCardFailureCompletion } from '@pinpop/shared/saved-place-card-client';

import { NativeAuthApiFailure } from './auth-api';
import { requireNormalizedOrigin } from './auth-url';

export const SAVED_PLACE_CARD_NATIVE_PATH = '/api/v1/saved-place-cards/batch';
export const SAVED_PLACE_CARD_NATIVE_DEADLINE_MS = 8_000;
export const SAVED_PLACE_CARD_NATIVE_SUCCESS_MAX_BYTES = 32 * 1_024;
export const SAVED_PLACE_CARD_NATIVE_PROBLEM_MAX_BYTES = 8 * 1_024;

const JSON_MEDIA_TYPE = 'application/json';
const PROBLEM_MEDIA_TYPE = 'application/problem+json';
const ACCESS_TOKEN = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;

export type AuthenticatedNativeSavedPlaceCardRequestResult =
  | { readonly kind: 'success'; readonly body: unknown }
  | {
      readonly kind: 'failure';
      readonly completion: SavedPlaceCardFailureCompletion;
      readonly terminalRemediation?: 'restart-login';
    };

export class AuthenticatedNativeSavedPlaceCardRequestAborted extends Error {
  constructor() {
    super('Native saved-place request was cancelled');
    this.name = 'AuthenticatedNativeSavedPlaceCardRequestAborted';
  }
}

export interface AuthenticatedNativeSavedPlaceCardRequesterDependencies {
  readonly apiOrigin: string;
  readonly fetch: typeof fetch;
  readonly placeProfile?: PlaceEffectiveProfile;
  readonly now: () => number;
}

type SingleRequestResult =
  | AuthenticatedNativeSavedPlaceCardRequestResult
  | {
      readonly kind: 'auth-problem';
      readonly problem: AuthProblem;
      readonly retryAfterSeconds: number | null;
    };

class ResponseReadFailure extends Error {}

function mediaType(value: string | null): string | null {
  if (value === null) return null;
  const parts = value.split(';').map((part) => part.trim());
  if (parts.length === 1) return parts[0]?.toLowerCase() ?? null;
  if (parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/i.test(parts[1] ?? '')) {
    return parts[0]?.toLowerCase() ?? null;
  }
  return null;
}

function authorization(accessToken: string): string {
  if (
    !accessToken.startsWith(AUTH_ACCESS_TOKEN_PREFIX) ||
    !ACCESS_TOKEN.test(accessToken.slice(AUTH_ACCESS_TOKEN_PREFIX.length))
  ) {
    throw new NativeAuthApiFailure('contract');
  }
  return `Bearer ${accessToken}`;
}

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  const length = response.headers.get('Content-Length');
  if (length !== null && (!/^\d+$/.test(length) || Number(length) > maximum)) {
    throw new ResponseReadFailure();
  }
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    let part: ReadableStreamReadResult<Uint8Array>;
    try {
      part = await reader.read();
    } catch {
      throw new ResponseReadFailure();
    }
    if (part.done) break;
    total += part.value.byteLength;
    if (total > maximum) {
      try {
        await reader.cancel();
      } catch {
        // The response is already rejected by the byte cap.
      }
      throw new ResponseReadFailure();
    }
    chunks.push(part.value);
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

function retryAfterSeconds(response: Response): number | null {
  if (response.status !== 429) return null;
  return response.headers.get('Retry-After') === '60' ? 60 : null;
}

function observedInvalid(
  status: number,
  nowEpochMs: number,
): AuthenticatedNativeSavedPlaceCardRequestResult {
  return {
    kind: 'failure',
    completion: { kind: 'observed-response-invalid', status, nowEpochMs },
  };
}

export class AuthenticatedNativeSavedPlaceCardRequester {
  private readonly origin: string;
  private readonly bodies = new WeakMap<SavedPlaceCardSaveRequest, string>();
  private readonly inFlight = new WeakMap<
    SavedPlaceCardSaveRequest,
    Promise<SingleRequestResult>
  >();

  constructor(
    private readonly dependencies: AuthenticatedNativeSavedPlaceCardRequesterDependencies,
  ) {
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
  }

  request(
    accessToken: string,
    request: SavedPlaceCardSaveRequest,
    signal?: AbortSignal,
  ): Promise<SingleRequestResult> {
    const current = this.inFlight.get(request);
    if (current !== undefined) return current;
    const body = this.body(request);
    const operation = this.singleRequest(accessToken, body, signal, "selections" in request ? "/api/v2/saved-place-cards/batch" : SAVED_PLACE_CARD_NATIVE_PATH).finally(() => {
      this.inFlight.delete(request);
    });
    this.inFlight.set(request, operation);
    return operation;
  }

  private body(request: SavedPlaceCardSaveRequest): string {
    const current = this.bodies.get(request);
    if (current !== undefined) return current;
    const body = JSON.stringify(request);
    this.bodies.set(request, body);
    return body;
  }

  private singleRequest(
    accessToken: string,
    body: string,
    externalSignal: AbortSignal | undefined,
    path: string,
  ): Promise<SingleRequestResult> {
    if (externalSignal?.aborted) {
      return Promise.reject(new AuthenticatedNativeSavedPlaceCardRequestAborted());
    }
    const target = `${this.origin}${path}`;
    const controller = new AbortController();
    let observedStatus: number | null = null;
    let timedOut = false;
    let callerAborted = false;
    let rejectCaller: ((reason: Error) => void) | null = null;
    const callerAbort = new Promise<never>((_resolve, reject) => {
      rejectCaller = reject;
    });
    const abortFromCaller = () => {
      callerAborted = true;
      controller.abort();
      rejectCaller?.(new AuthenticatedNativeSavedPlaceCardRequestAborted());
    };
    externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
    let rejectDeadline: ((reason: Error) => void) | null = null;
    const deadline = new Promise<never>((_resolve, reject) => {
      rejectDeadline = reject;
    });
    const timeout = globalThis.setTimeout(() => {
      timedOut = true;
      controller.abort();
      rejectDeadline?.(new ResponseReadFailure());
    }, SAVED_PLACE_CARD_NATIVE_DEADLINE_MS);

    const operation = (async (): Promise<SingleRequestResult> => {
      const authorizationHeader = authorization(accessToken);
      let response: Response;
      try {
        response = await this.dependencies.fetch(target, {
          body,
          cache: 'no-store',
          credentials: 'omit',
          headers: {
            Accept: `${JSON_MEDIA_TYPE}, ${PROBLEM_MEDIA_TYPE}`,
            Authorization: authorizationHeader,
            'Content-Type': JSON_MEDIA_TYPE,
          },
          method: 'POST',
          redirect: 'error',
          signal: controller.signal,
        });
      } catch {
        if (callerAborted || externalSignal?.aborted) {
          throw new AuthenticatedNativeSavedPlaceCardRequestAborted();
        }
        return { kind: 'failure', completion: { kind: 'outcome-unknown' } };
      }
      observedStatus = response.status;
      if (response.redirected || (response.url !== '' && response.url !== target)) {
        return observedInvalid(response.status, this.dependencies.now());
      }

      if (response.status === 200) {
        if (mediaType(response.headers.get('Content-Type')) !== JSON_MEDIA_TYPE) {
          return observedInvalid(response.status, this.dependencies.now());
        }
        try {
          return {
            kind: 'success',
            body: decodeSavedPlaceCardJson(
              await readBounded(response, SAVED_PLACE_CARD_NATIVE_SUCCESS_MAX_BYTES),
              'response',
            ),
          };
        } catch {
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
        bytes = await readBounded(response, SAVED_PLACE_CARD_NATIVE_PROBLEM_MAX_BYTES);
      } catch {
        return observedInvalid(response.status, this.dependencies.now());
      }
      try {
        const problem = parseSavedPlaceCardProblem(
          decodeSavedPlaceCardJson(bytes, 'problem'),
          response.status,
        );
        return { kind: 'failure', completion: { kind: 'saved-place-problem', problem, ...(problem.code === 'SAVED_PLACE_CARD_RATE_LIMITED'
              ? { retryNotBeforeEpochMs: this.dependencies.now() + Math.max(1, Math.min(60, retryAfterSeconds(response) ?? 60)) * 1000 } : {}) } };
      } catch {
        // Saved-place and Auth problems use disjoint canonical problem types.
      }
      try {
        return {
          kind: 'auth-problem',
          problem: parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status),
          retryAfterSeconds: retryAfterSeconds(response),
        };
      } catch {
        return observedInvalid(response.status, this.dependencies.now());
      }
    })();

    return Promise.race([operation, deadline, callerAbort])
      .catch((failure: unknown) => {
        if (callerAborted || externalSignal?.aborted) {
          throw new AuthenticatedNativeSavedPlaceCardRequestAborted();
        }
        if (timedOut) {
          return observedStatus === null
            ? ({ kind: 'failure', completion: { kind: 'outcome-unknown' } } as const)
            : observedInvalid(observedStatus, this.dependencies.now());
        }
        throw failure;
      })
      .finally(() => {
        globalThis.clearTimeout(timeout);
        externalSignal?.removeEventListener('abort', abortFromCaller);
      });
  }
}
