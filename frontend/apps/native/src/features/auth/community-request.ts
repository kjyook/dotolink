import { decodeAuthJson, parseAuthProblem } from '@pinpop/shared/auth';
import { readPrivateJsonBytes, type PrivateJsonResponse } from './my-home-request';
import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';

/** A community call relative to `/api/v1/community`; the exact route table below decides what may leave the device. */
export type NativeCommunityRequest = Readonly<{
  method: 'GET' | 'POST' | 'PUT' | 'DELETE';
  path: `/${string}`;
  body?: string;
}>;

export type NativeCommunityResponse =
  | Readonly<{ kind: 'response'; status: number; bytes: Uint8Array; retryNotBefore?: number }>
  | Readonly<{ kind: 'image'; dataUri: string }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean }>
  | Readonly<{ kind: 'auth-required' }>
  /** The server has no community routes (an older server or a proxy page): the board is "준비 중", not an error. */
  | Readonly<{ kind: 'unsupported' }>;

export type CommunityWireResponse =
  | PrivateJsonResponse
  | Readonly<{ kind: 'image'; dataUri: string }>
  | Readonly<{ kind: 'unsupported' }>;

const KIB = 1024;
const LIST = 64 * KIB;
const DETAIL = 32 * KIB;
const ATTACHABLE = 32 * KIB;
const OTHER = 8 * KIB;
const REQUEST = 8 * KIB;
const IMAGE = 1024 * KIB;
const DEADLINE_MS = 10_000;
const UUID = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}';
const CURSOR = `(0|[1-9][0-9]{0,17})\\.${UUID}`;
const TOPIC = '(FOOD|CAFE|PLAY|FREE)';
const POSITION = '[0-4]';

type Route = Readonly<{
  pattern: RegExp;
  method: NativeCommunityRequest['method'];
  body: boolean;
  responseBytes: number;
  /** Delete, report and unblock answer 204 with no body; nothing else may. */
  noContent?: true;
  image?: true;
}>;

const route = (source: string, method: Route['method'], body: boolean, responseBytes: number, extra: Partial<Route> = {}): Route =>
  ({ pattern: new RegExp(`^${source}$`), method, body, responseBytes, ...extra });

/** R26: exact routes, methods and queries with their response caps. */
const ROUTES: readonly Route[] = [
  route(`/posts(\\?topic=${TOPIC}(&cursor=${CURSOR})?|\\?cursor=${CURSOR})?`, 'GET', false, LIST),
  route('/best', 'GET', false, LIST),
  route('/posts', 'POST', true, DETAIL),
  route(`/posts/${UUID}`, 'GET', false, DETAIL),
  route(`/posts/${UUID}`, 'PUT', true, DETAIL),
  route(`/posts/${UUID}`, 'DELETE', false, OTHER, { noContent: true }),
  route(`/attachable-places(\\?cursor=${CURSOR}|\\?cardId=${UUID})?`, 'GET', false, ATTACHABLE),
  route(`/posts/${UUID}/places/${POSITION}/save`, 'POST', true, OTHER),
  route(`/posts/${UUID}/places/${POSITION}/image`, 'GET', false, IMAGE, { image: true }),
  route(`/posts/${UUID}/reactions/(LIKE|WANT_TO_GO)`, 'PUT', false, OTHER),
  route(`/posts/${UUID}/reactions/(LIKE|WANT_TO_GO)`, 'DELETE', false, OTHER),
  route(`/posts/${UUID}/comments(\\?cursor=${CURSOR})?`, 'GET', false, LIST),
  route(`/posts/${UUID}/comments`, 'POST', true, OTHER),
  route(`/comments/${UUID}`, 'PUT', true, OTHER),
  route(`/comments/${UUID}`, 'DELETE', false, OTHER, { noContent: true }),
  route('/reports', 'POST', true, OTHER, { noContent: true }),
  route(`/blocks(\\?cursor=${CURSOR})?`, 'GET', false, OTHER),
  route('/blocks', 'POST', true, OTHER),
  route(`/blocks/${UUID}`, 'DELETE', false, OTHER, { noContent: true }),
];

/** Resolves the allowed route for a request, or null when it must not be sent. */
export function communityRoute(request: NativeCommunityRequest): Route | null {
  const match = ROUTES.find(candidate => candidate.method === request.method && candidate.pattern.test(request.path));
  if (!match) return null;
  if (match.body ? typeof request.body !== 'string' : request.body !== undefined) return null;
  if (request.body !== undefined && new TextEncoder().encode(request.body).byteLength > REQUEST) return null;
  return match;
}

/** Auth owns the Bearer transport for `/api/v1/community`; the community feature owns parsing and state. */
export class NativeCommunityRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}

  async request(token: string, request: NativeCommunityRequest, signal: AbortSignal): Promise<CommunityWireResponse> {
    const allowed = communityRoute(request);
    if (!allowed) return { kind: 'transport' };
    const path = `/api/v1/community${request.path}`;
    if (allowed.image) return this.image(token, path, signal);
    return this.raw(token, path, request.method, request.body, signal, async response => {
      if (response.status === 204 && allowed.noContent) return { kind: 'response', status: 204, bytes: new Uint8Array(0) };
      return this.readJson(response, allowed.responseBytes);
    });
  }

  private async image(token: string, path: string, external: AbortSignal): Promise<CommunityWireResponse> {
    return this.raw(token, path, 'GET', undefined, external, async response => {
      if (response.status !== 200) return this.readJson(response, OTHER);
      if (response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase() !== 'image/webp') return { kind: 'transport' };
      const bytes = await readPrivateJsonBytes(response, IMAGE);
      if (bytes.length < 12 || String.fromCharCode(...bytes.slice(0, 4)) !== 'RIFF' || String.fromCharCode(...bytes.slice(8, 12)) !== 'WEBP')
        return { kind: 'transport' };
      // Memory-only data URI: the native Image never sees the authenticated URL or caches it.
      let binary = '';
      for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
      return { kind: 'image', dataUri: `data:image/webp;base64,${globalThis.btoa(binary)}` };
    }, 'image/webp, application/json');
  }

  private async readJson(response: Response, cap: number): Promise<CommunityWireResponse> {
    const media = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
    if (media !== 'application/json' && media !== 'application/problem+json') return { kind: 'transport' };
    if (response.status < 400 && media !== 'application/json') return { kind: 'transport' };
    const bytes = await readPrivateJsonBytes(response, cap);
    if (response.status >= 400) {
      const auth = authProblem(bytes, response);
      if (auth) return auth;
    }
    const retry = response.headers.get('Retry-After');
    return {
      kind: 'response', status: response.status, bytes,
      ...(response.status === 429 && retry !== null && /^[1-9][0-9]{0,4}$/.test(retry) ? { retryNotBefore: Date.now() + Number(retry) * 1000 } : {}),
    };
  }

  private async raw(token: string, path: string, method: NativeCommunityRequest['method'], body: string | undefined, external: AbortSignal,
    read: (response: Response) => Promise<CommunityWireResponse>, accept = 'application/json, application/problem+json'): Promise<CommunityWireResponse> {
    if (external.aborted) return { kind: 'transport' };
    const identity = nativeRequestIdentity(this.dependencies, token);
    const target = `${identity.origin}${path}`;
    const abort = new AbortController();
    let settle!: (value: CommunityWireResponse) => void;
    const interrupted = new Promise<CommunityWireResponse>(resolve => { settle = resolve; });
    const stop = () => { abort.abort(); settle({ kind: 'transport' }); };
    external.addEventListener('abort', stop, { once: true });
    const timer = setTimeout(stop, DEADLINE_MS);
    const perform = async (): Promise<CommunityWireResponse> => {
      try {
        const response = await this.dependencies.fetch(target, {
          method, ...(body === undefined ? {} : { body }), signal: abort.signal, cache: 'no-store', credentials: 'omit', redirect: 'error',
          headers: { Accept: accept, Authorization: identity.authorization, ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) },
        });
        if (response.redirected || (response.url !== '' && response.url !== target) || response.headers.get('Content-Range') !== null)
          return { kind: 'transport' };
        // A proxy or older edge answering a non-JSON 404 has no community routes behind it.
        const media = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
        if (response.status === 404 && media !== 'application/json' && media !== 'application/problem+json') return { kind: 'unsupported' };
        if (!response.headers.get('Cache-Control')?.split(',').some(value => value.trim().toLowerCase() === 'no-store')) return { kind: 'transport' };
        return await read(response);
      } catch {
        return { kind: 'transport' };
      }
    };
    try { return await Promise.race([perform(), interrupted]); }
    finally { clearTimeout(timer); external.removeEventListener('abort', stop); }
  }
}

function authProblem(bytes: Uint8Array, response: Response): CommunityWireResponse | null {
  try {
    return {
      kind: 'auth',
      problem: parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status),
      retryNotBeforeEpochMs: response.status === 429 && response.headers.get('Retry-After') === '60' ? Date.now() + 60_000 : null,
    };
  } catch {
    return null;
  }
}
