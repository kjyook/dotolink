import {SOCIAL_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT_HEADER} from '@pinpop/shared/extraction-job';
import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import { MY_HOME_CATALOG_VERSION } from '@pinpop/shared/my-home-customization';
import { requireNativeAuthMediaType } from './auth-api';
import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';

export type NativeMyHomeRequest = Readonly<{
  method: 'GET' | 'PUT' | 'POST';
  path:
    | ''
    | '/catalog'
    | '/customization'
    | '/attendance'
    | '/purchases'
    | '/quest-claims'
    | `/playground${string}`;
  body?: string;
}>;

const UUID = '[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}';
/** Exact playground routes: method, whether a JSON body is required, body and response caps. */
const PLAYGROUND_ROUTES: readonly Readonly<{
  pattern: RegExp;
  method: 'GET' | 'PUT' | 'POST';
  body: boolean;
  bodyBytes: number;
  responseBytes: number;
}>[] = [
  { pattern: /^\/playground$/, method: 'GET', body: false, bodyBytes: 0, responseBytes: 16_384 },
  { pattern: /^\/playground\/scratch-tickets\/open$/, method: 'POST', body: true, bodyBytes: 8192, responseBytes: 8192 },
  { pattern: new RegExp(`^/playground/scratch-tickets/${UUID}/reveal$`), method: 'POST', body: false, bodyBytes: 0, responseBytes: 8192 },
  { pattern: /^\/playground\/acorn-ten\/plays$/, method: 'POST', body: true, bodyBytes: 8192, responseBytes: 8192 },
  { pattern: new RegExp(`^/playground/acorn-ten/plays/${UUID}/finish$`), method: 'POST', body: true, bodyBytes: 32_768, responseBytes: 8192 },
  { pattern: /^\/playground\/odd-even\/rounds$/, method: 'POST', body: true, bodyBytes: 8192, responseBytes: 8192 },
  { pattern: new RegExp(`^/playground/odd-even/chains/${UUID}/collect$`), method: 'POST', body: true, bodyBytes: 8192, responseBytes: 8192 },
  {
    pattern: /^\/playground\/rankings\?board=(LEAGUE|TEN_WEEK|TEN_LAST_WEEK|TEN_ALL_TIME|RICH_WEEK|RICH_TOTAL)$/,
    method: 'GET', body: false, bodyBytes: 0, responseBytes: 32_768,
  },
  { pattern: /^\/playground\/settings$/, method: 'PUT', body: true, bodyBytes: 8192, responseBytes: 8192 },
  { pattern: /^\/playground\/league\/celebrations\/\d{4}-\d{2}-\d{2}\/ack$/, method: 'POST', body: false, bodyBytes: 0, responseBytes: 8192 },
];
/** The six catalog-bound home routes carry the app's catalog contract; playground routes do not. */
export const MY_HOME_CATALOG_HEADER = 'X-PinPop-Home-Catalog';
const CATALOG_ROUTES = new Set(['', '/catalog', '/customization', '/attendance', '/purchases', '/quest-claims']
  .map((path) => `/api/v1/me/home${path}`));
/** Reveal and ack answer 204 with no body; only these routes accept an empty success. */
const NO_CONTENT_ROUTE = new RegExp(`^/api/v1/me/home/playground/(scratch-tickets/${UUID}/reveal|league/celebrations/\\d{4}-\\d{2}-\\d{2}/ack)$`);
export type NativeMyHomeResponse =
  | Readonly<{ kind: 'response'; status: number; bytes: Uint8Array; retryNotBefore?: number }>
  | Readonly<{ kind: 'transport' | 'auth-required' }>;
export type PrivateJsonResponse =
  | Extract<NativeMyHomeResponse, { kind: 'response' }>
  | Readonly<{ kind: 'transport' }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null }>;

/** Auth owns Bearer transport; the consuming feature owns all home parsing and state. */
export class NativeMyHomeRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}
  request(
    token: string,
    request: NativeMyHomeRequest,
    signal: AbortSignal,
  ): Promise<PrivateJsonResponse> {
    if (request.path.startsWith('/playground')) return this.playground(token, request, signal);
    const method =
      request.path === '' || request.path === '/catalog'
        ? 'GET'
        : request.path === '/customization'
          ? 'PUT'
          : 'POST';
    if (
      !['', '/catalog', '/customization', '/attendance', '/purchases', '/quest-claims'].includes(
        request.path,
      ) ||
      request.method !== method ||
      (method === 'GET' ? request.body !== undefined : typeof request.body !== 'string') ||
      (request.body !== undefined && new TextEncoder().encode(request.body).byteLength > 8192)
    )
      return Promise.resolve({ kind: 'transport' });
    return this.json(token, `/api/v1/me/home${request.path}`, method, request.body, signal);
  }
  private playground(
    token: string,
    request: NativeMyHomeRequest,
    signal: AbortSignal,
  ): Promise<PrivateJsonResponse> {
    const route = PLAYGROUND_ROUTES.find((candidate) => candidate.pattern.test(request.path));
    if (
      !route ||
      request.method !== route.method ||
      (route.body ? typeof request.body !== 'string' : request.body !== undefined) ||
      (request.body !== undefined && new TextEncoder().encode(request.body).byteLength > route.bodyBytes)
    )
      return Promise.resolve({ kind: 'transport' });
    return this.json(
      token,
      `/api/v1/me/home${request.path}`,
      route.method,
      request.body,
      signal,
      undefined,
      route.responseBytes,
    );
  }
  async json(
    token: string,
    path: string,
    method: 'GET' | 'PUT' | 'POST',
    body: string | undefined,
    external: AbortSignal,
    key?: string,
    maximumBytes = 8192,
    strictPrivate = false,
    placeContract = false,
    deadlineMs = 10000,
    frozenPlaceContract?: "neutral-v1" | "neutral-v2" | null,
    sharedEnrichment: boolean | 'shared-place-v2' = false,
    sourceContract?: typeof TIKTOK_SOURCE_CONTRACT | typeof SOCIAL_SOURCE_CONTRACT,
  ): Promise<PrivateJsonResponse> {
    if (external.aborted) return { kind: 'transport' };
    const identity = nativeRequestIdentity(this.dependencies, token);
    const target = `${identity.origin}${path}`;
    const abort = new AbortController();
    let settle!: (value: PrivateJsonResponse) => void;
    const interrupted = new Promise<PrivateJsonResponse>((resolve) => {
      settle = resolve;
    });
    const stop = () => {
      abort.abort();
      settle({ kind: 'transport' });
    };
    external.addEventListener('abort', stop, { once: true });
    const timer = setTimeout(stop, deadlineMs);
    const perform = async (): Promise<PrivateJsonResponse> => {
      try {
        const response = await this.dependencies.fetch(target, {
          method,
          ...(body === undefined ? {} : { body }),
          signal: abort.signal,
          cache: 'no-store',
          credentials: 'omit',
          redirect: 'error',
          headers: {
            ...(sharedEnrichment ? {'X-PinPop-Enrichment-Contract': sharedEnrichment === 'shared-place-v2' ? 'shared-place-v2' : 'shared-place-v1', 'X-PinPop-Place-Contract': 'neutral-v2'} : {}),
            ...(sourceContract ? {[TIKTOK_SOURCE_CONTRACT_HEADER]: sourceContract} : {}),
            ...(frozenPlaceContract === undefined ? (placeContract ? identity.placeHeaders : {}) : frozenPlaceContract === null ? {} : {"X-PinPop-Place-Contract": frozenPlaceContract}),
            ...(method === 'GET' && path === '/api/v1/me/home' ? { 'X-PinPop-Quest-Policy': 'daily-weekly-current-v3' } : {}),
            ...(CATALOG_ROUTES.has(path) ? { [MY_HOME_CATALOG_HEADER]: MY_HOME_CATALOG_VERSION } : {}),
            Accept: 'application/json, application/problem+json',
            Authorization: identity.authorization,
            ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
            ...(key === undefined ? {} : { 'Idempotency-Key': key }),
          },
        });
        if (
          response.redirected ||
          (response.url !== '' && response.url !== target) ||
          !response.headers
            .get('Cache-Control')
            ?.split(',')
            .some((value) => value.trim().toLowerCase() === 'no-store')
        )
          return { kind: 'transport' };
        if (response.status === 204 && NO_CONTENT_ROUTE.test(path))
          return { kind: 'response', status: 204, bytes: new Uint8Array(0) };
        const media = response.headers.get('Content-Type')?.split(';')[0]?.trim().toLowerCase();
        if (media !== 'application/json' && media !== 'application/problem+json')
          return { kind: 'transport' };
        requireNativeAuthMediaType(response.headers.get('Content-Type'), media);
        if (response.status === 200 && sourceContract && response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER) !== sourceContract) return {kind: 'transport'};
        if (response.status === 200 && media !== 'application/json') return { kind: 'transport' };
        const bytes = await readPrivateJsonBytes(response, sharedEnrichment && response.status >= 400 ? Math.min(maximumBytes, 8192) : maximumBytes);
        if (response.status >= 400) {
          try {
            const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
            return {
              kind: 'auth',
              problem,
              retryNotBeforeEpochMs:
                response.status === 429 && response.headers.get('Retry-After') === '60'
                  ? Date.now() + 60_000
                  : null,
            };
          } catch {
            /* Home/visit problems are parsed by their own reader. */
          }
        }
        if (
          (key !== undefined || strictPrivate) &&
          ((strictPrivate
            ? !hasMapVisitPrivateCacheControl(response.headers.get('Cache-Control'))
            : response.headers.get('Cache-Control') !== 'private, no-store, max-age=0') ||
            response.headers.get('Pragma') !== 'no-cache' ||
            response.headers.get('X-Content-Type-Options') !== 'nosniff' ||
            response.headers.get('ETag') !== null ||
            response.headers.get('Content-Length') === null)
        )
          return { kind: 'transport' };
        const retry = response.headers.get('Retry-After');
        return {
          kind: 'response',
          status: response.status,
          bytes,
          ...(response.status === 429 && retry !== null && /^[1-9][0-9]{0,4}$/.test(retry)
            ? { retryNotBefore: Date.now() + Number(retry) * 1000 }
            : {}),
        };
      } catch {
        return { kind: 'transport' };
      }
    };
    try {
      return await Promise.race([perform(), interrupted]);
    } finally {
      clearTimeout(timer);
      external.removeEventListener('abort', stop);
    }
  }
}

function hasMapVisitPrivateCacheControl(value: string | null): boolean {
  const directives = value?.split(',').map((part) => part.trim().toLowerCase()) ?? [];
  return (
    directives.includes('private') &&
    directives.includes('no-store') &&
    new Set(directives).size === directives.length &&
    directives.every((part) => ['private', 'no-store', 'max-age=0'].includes(part))
  );
}

export async function readPrivateJsonBytes(response: Response, cap: number): Promise<Uint8Array> {
  const length = response.headers.get('Content-Length');
  if (length !== null && (!/^(0|[1-9][0-9]*)$/.test(length) || Number(length) > cap))
    throw new Error('Invalid private response');
  if (!response.body || typeof response.body.getReader !== 'function') {
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.byteLength > cap || (length !== null && Number(length) !== bytes.byteLength))
      throw new Error('Invalid private response');
    return bytes;
  }
  const reader = response.body.getReader();
  const parts: Uint8Array[] = [];
  let size = 0;
  for (;;) {
    const part = await reader.read();
    if (part.done) break;
    size += part.value.byteLength;
    if (size > cap) {
      await reader.cancel().catch(() => undefined);
      throw new Error('Private response too large');
    }
    parts.push(part.value);
  }
  if (length !== null && Number(length) !== size) throw new Error('Incomplete private response');
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const part of parts) {
    bytes.set(part, offset);
    offset += part.byteLength;
  }
  return bytes;
}
