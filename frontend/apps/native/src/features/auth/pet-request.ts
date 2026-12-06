import { decodeAuthJson, parseAuthProblem } from '@pinpop/shared/auth';
import {
  PET_INTENT_VERSION_HEADER,
  PET_INTENT_VERSION_HEADER_VALUE,
  PET_INTERPRETATIONS_PATH,
  PET_QUOTA_PATH,
} from '@pinpop/shared/pet-companion';
import { readPrivateJsonBytes, type PrivateJsonResponse } from './my-home-request';
import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';

/** The only two pet calls (`squirrel-pet-ai-questions` R10). Anything else never leaves the device. */
export type NativePetRequest =
  | Readonly<{ method: 'GET'; path: typeof PET_QUOTA_PATH }>
  | Readonly<{ method: 'POST'; path: typeof PET_INTERPRETATIONS_PATH; body: string }>;

export type NativePetResponse =
  | Readonly<{ kind: 'response'; status: number; bytes: Uint8Array; retryNotBefore?: number }>
  /** `outcomeUnknown`: a POST may have reached the server; the caller keeps its requestId and offers "다시 확인". */
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean }>
  | Readonly<{ kind: 'auth-required' }>;

const KIB = 1024;
export const PET_REQUEST_BYTES = KIB;
export const PET_RESPONSE_BYTES = 4 * KIB;
export const PET_GET_DEADLINE_MS = 10_000;
export const PET_POST_DEADLINE_MS = 15_000;

/** Exact method, path and body size; null when the request must not be sent. */
export function petRoute(request: NativePetRequest): Readonly<{ deadlineMs: number }> | null {
  if (request.method === 'GET' && request.path === PET_QUOTA_PATH && !('body' in request)) return { deadlineMs: PET_GET_DEADLINE_MS };
  if (request.method === 'POST' && request.path === PET_INTERPRETATIONS_PATH && typeof request.body === 'string'
    && new TextEncoder().encode(request.body).byteLength <= PET_REQUEST_BYTES) return { deadlineMs: PET_POST_DEADLINE_MS };
  return null;
}

/** Auth owns the Bearer transport for `/api/v1/pet`; the pet feature owns parsing, money wording and state. */
export class NativePetRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}

  async request(token: string, request: NativePetRequest, external: AbortSignal): Promise<PrivateJsonResponse> {
    const allowed = petRoute(request);
    if (!allowed || external.aborted) return { kind: 'transport' };
    const body = request.method === 'POST' ? request.body : undefined;
    const identity = nativeRequestIdentity(this.dependencies, token);
    const target = `${identity.origin}${request.path}`;
    const abort = new AbortController();
    let settle!: (value: PrivateJsonResponse) => void;
    const interrupted = new Promise<PrivateJsonResponse>(resolve => { settle = resolve; });
    const stop = () => { abort.abort(); settle({ kind: 'transport' }); };
    external.addEventListener('abort', stop, { once: true });
    const timer = setTimeout(stop, allowed.deadlineMs);
    const perform = async (): Promise<PrivateJsonResponse> => {
      try {
        const response = await this.dependencies.fetch(target, {
          method: request.method, ...(body === undefined ? {} : { body }), signal: abort.signal,
          cache: 'no-store', credentials: 'omit', redirect: 'error',
          headers: {
            Accept: 'application/json, application/problem+json',
            Authorization: identity.authorization,
            // `pet-ai-recommend-handoff` R3: only the question asks for pet-intent-v2; the body stays `{requestId, text}`.
            ...(body === undefined ? {} : { 'Content-Type': 'application/json', [PET_INTENT_VERSION_HEADER]: PET_INTENT_VERSION_HEADER_VALUE }),
          },
        });
        if (response.redirected || (response.url !== '' && response.url !== target) || response.headers.get('Content-Range') !== null)
          return { kind: 'transport' };
        const media = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
        // An older server or edge without pet routes answers a bare 404: report it as a reply so the feature hides the
        // paid step instead of asking the user to check the connection.
        if (response.status === 404 && media !== 'application/json' && media !== 'application/problem+json')
          return { kind: 'response', status: 404, bytes: new Uint8Array(0) };
        if (!response.headers.get('Cache-Control')?.split(',').some(value => value.trim().toLowerCase() === 'no-store')) return { kind: 'transport' };
        if (media !== 'application/json' && media !== 'application/problem+json') return { kind: 'transport' };
        if (response.status < 400 && media !== 'application/json') return { kind: 'transport' };
        const bytes = await readPrivateJsonBytes(response, PET_RESPONSE_BYTES);
        if (response.status === 401 || response.status === 403) {
          const auth = authProblem(bytes, response);
          if (auth) return auth;
        }
        const retry = response.headers.get('Retry-After');
        return {
          kind: 'response', status: response.status, bytes,
          ...(response.status === 429 && retry !== null && /^[1-9][0-9]{0,5}$/.test(retry) ? { retryNotBefore: Date.now() + Number(retry) * 1000 } : {}),
        };
      } catch {
        return { kind: 'transport' };
      }
    };
    try { return await Promise.race([perform(), interrupted]); }
    finally { clearTimeout(timer); external.removeEventListener('abort', stop); }
  }
}

function authProblem(bytes: Uint8Array, response: Response): PrivateJsonResponse | null {
  try {
    return {
      kind: 'auth',
      problem: parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status),
      retryNotBeforeEpochMs: null,
    };
  } catch {
    return null;
  }
}
