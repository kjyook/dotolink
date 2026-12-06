import type {ClientVisitState} from '@pinpop/shared';
import {decodeNeutralVisitStateResponse, decodeSavedPlaceVisitStateV2Response, parseNeutralVisitProblem} from '@pinpop/shared/saved-place-visit-v2';
import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';
import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import { requireNativeAuthMediaType } from './auth-api';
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
const AUTH_PROBLEM_MAX_BYTES = 8_192;

export type SavedPlaceVisitStateRequestResult =
  | Readonly<{ kind: 'success'; value: ClientVisitState }>
  | Readonly<{ kind: 'problem'; problem: SavedPlaceVisitProblem | ReturnType<typeof parseNeutralVisitProblem> }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: false }>;

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  if (response.body === null || typeof response.body.getReader !== 'function') {
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.byteLength > maximum)
      throw new Error('saved-place visit-state body exceeded its cap');
    return bytes;
  }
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

export class AuthenticatedNativeSavedPlaceVisitStateRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}
  async request(
    accessToken: string,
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

    const identity = nativeRequestIdentity(this.dependencies, accessToken);
    const target = `${identity.origin}/api/${this.dependencies.placeProfile === 'NAVER_V1' ? 'v2' : 'v1'}/saved-place-cards/${encodeURIComponent(canonicalCardId)}/visit-state`;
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
        response = await this.dependencies.fetch(target, {
          method: 'GET',
          cache: 'no-store',
          credentials: 'omit',
          redirect: 'error',
          headers: {
            ...identity.placeHeaders,
            Accept: 'application/json, application/problem+json',
            Authorization: identity.authorization,
          },
          signal: controller.signal,
        });
      } catch {
        return { kind: 'transport', outcomeUnknown: false };
      }
      if (response.redirected || (response.url !== '' && response.url !== target))
        return { kind: 'transport', outcomeUnknown: false };

      const success = response.status === 200;
      const contentType = response.headers.get('Content-Type');
      if (success && contentType !== 'application/json') {
        return { kind: 'transport', outcomeUnknown: false };
      }
      if (!success) {
        try {
          requireNativeAuthMediaType(contentType, 'application/problem+json');
        } catch {
          return { kind: 'transport', outcomeUnknown: false };
        }
      }

      let bytes: Uint8Array;
      try {
        bytes = await readBounded(
          response,
          success ? SAVED_PLACE_VISIT_SUCCESS_MAX_BYTES : AUTH_PROBLEM_MAX_BYTES,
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
          if (this.dependencies.placeProfile === 'NAVER_V1') {const raw = JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(bytes)) as unknown;
            return {kind: 'success', value: typeof raw === 'object' && raw !== null && 'schemaVersion' in raw && raw.schemaVersion === 'saved-place-visit.neutral.v2' ? decodeNeutralVisitStateResponse(bytes) : decodeSavedPlaceVisitStateV2Response(bytes)};}
          return { kind: 'success', value: parseSavedPlaceVisitStateResponse(bytes, []) };
        } catch {
          return { kind: 'transport', outcomeUnknown: false };
        }
      }

      if (
        contentType === 'application/problem+json' &&
        bytes.byteLength <= SAVED_PLACE_VISIT_PROBLEM_MAX_BYTES
      ) {
        try {
          const problem = this.dependencies.placeProfile === 'NAVER_V1' ? parseNeutralVisitProblem(JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(bytes))) : parseSavedPlaceVisitProblem(bytes, response.status, []);
          if (problem.status !== response.status) throw new Error('Status mismatch');
          if (!hasVisitSecurityHeaders(response)) {
            return { kind: 'transport', outcomeUnknown: false };
          }
          return { kind: 'problem', problem };
        } catch {
          // Visit and auth problems are exact, disjoint contracts.
        }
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
}
