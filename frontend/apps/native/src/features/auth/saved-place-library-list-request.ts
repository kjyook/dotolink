import {parseSavedPlaceCardLibraryV2Problem} from '@pinpop/shared/saved-place-card-query-v2';
import {decodeSocialCompatibleLibraryPage} from '@pinpop/shared/saved-place-card-library-list-client';
import {SOCIAL_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT, TIKTOK_SOURCE_CONTRACT_HEADER} from '@pinpop/shared/extraction-job';
import type {NativeSocialSourceCapabilities} from '../extraction-jobs/extraction-job-request';
import {NEUTRAL_PLACE_HEADER, parseClientLibraryProblem, type ClientLibraryProblem, type ClientLibraryResponse} from '@pinpop/shared';
import {buildNeutralLibraryUxRequest, parseNeutralRecentVisitsResponse} from '@pinpop/shared/saved-place-library-ux';
import type { PlaceEffectiveProfile } from '@pinpop/shared';
import { nativeMapSearchEnabled } from './map-search-visit-request';
import {
  AUTH_ACCESS_TOKEN_PREFIX,
  decodeAuthJson,
  parseAuthProblem,
  type AuthProblem,
} from '@pinpop/shared/auth';
import { SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS } from '@pinpop/shared/saved-place-card-library-list-client';
import {
  SAVED_PLACE_RECENT_VISITS_ENDPOINT,
  SAVED_PLACE_RECENT_VISITS_CAP,
  parseSavedPlaceRecentVisitsResponse,
  SAVED_PLACE_LIBRARY_KEYWORDS_CAP,
  SAVED_PLACE_LIBRARY_LIST_CAP,
  SAVED_PLACE_LIBRARY_SMALL_CAP,
  SAVED_PLACE_LIBRARY_FILTERS_HEADER,
  SAVED_PLACE_LIBRARY_VENUE_VERSION,
  SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
  SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
  isSavedPlaceLibraryVenueFilter,
  buildSavedPlaceLibraryEtag,
  buildSavedPlaceLibraryFavoriteBody,
  decodeSavedPlaceLibraryJson,
  parseSavedPlaceLibraryFavorite,
  parseSavedPlaceLibraryKeywords,
  parseSavedPlaceLibraryProblem,
  parseSavedPlaceLibraryRemoval,
  parseSavedPlaceLibraryResponse,
  savedPlaceLibraryFavoritePath,
  savedPlaceLibraryKeywordsPath,
  savedPlaceLibraryListPath,
  savedPlaceLibraryRemovalPath,
  validateSavedPlaceLibraryIdempotencyKey,
  type SavedPlaceLibraryArchiveQueryInput,
  type SavedPlaceLibraryFavoriteResponse,
  type SavedPlaceLibraryKeywordsResponse,
  type SavedPlaceLibraryQueryInput,
  type SavedPlaceLibraryRemovalResponse,
} from '@pinpop/shared/saved-place-library-ux';
import { NativeAuthApiFailure, requireNativeAuthMediaType } from './auth-api';
import { requireNormalizedOrigin } from './auth-url';

const ACCESS_TOKEN = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const AUTH_PROBLEM_CAP = 8_192;

export type NativePrivateRequestResult<T, P = ClientLibraryProblem> =
  | Readonly<{ kind: 'success'; value: T }>
  | Readonly<{ kind: 'problem'; problem: P }>
  | Readonly<{
      kind: 'auth-problem';
      problem: AuthProblem;
      retryAfterSeconds: number | null;
    }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean; reason?: 'network' | 'timeout' }>;

export type NativeLibraryPage = ClientLibraryResponse & Readonly<{
  sourceContract?: typeof TIKTOK_SOURCE_CONTRACT | typeof SOCIAL_SOURCE_CONTRACT;
  venueFilters?: true;
}>;

type NeutralListProblem = ClientLibraryProblem | Readonly<{code: 'PLACE_CARD_QUERY_INVALID'}>;
const unsupportedVenueProblem = {
  type: SAVED_PLACE_LIBRARY_PROBLEM_TYPE,
  title: SAVED_PLACE_LIBRARY_PROBLEM_TITLE,
  status: 400,
  code: 'SAVED_PLACE_LIBRARY_REQUEST_INVALID',
  retryable: false,
} as const;

function nativeListResult(
  result: NativePrivateRequestResult<NativeLibraryPage, NeutralListProblem>,
): NativePrivateRequestResult<NativeLibraryPage> {
  if (result.kind !== 'problem') return result;
  return {kind: 'problem', problem: result.problem.code === 'PLACE_CARD_QUERY_INVALID'
    ? unsupportedVenueProblem : result.problem};
}
export type AuthenticatedNativeSavedPlaceLibraryListResult =
  NativePrivateRequestResult<ClientLibraryResponse>;

export class NativeSavedPlaceLibraryRequestAborted extends Error {
  constructor() {
    super('Native saved-place private request was cancelled');
    this.name = 'NativeSavedPlaceLibraryRequestAborted';
  }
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

class NativeLibraryNetworkReadFailure extends Error {}

async function readBounded(response: Response, maximum: number): Promise<Uint8Array> {
  const stream = response.body;
  if (stream === null || stream === undefined || typeof stream.getReader !== 'function') {
    let bytes: Uint8Array;
    try {
      bytes = new Uint8Array(await response.arrayBuffer());
    } catch {
      throw new NativeLibraryNetworkReadFailure();
    }
    if (bytes.byteLength > maximum) throw new Error('body exceeds cap');
    return bytes;
  }
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    let part: Awaited<ReturnType<typeof reader.read>>;
    try {
      part = await reader.read();
    } catch {
      throw new NativeLibraryNetworkReadFailure();
    }
    if (part.done) break;
    length += part.value.byteLength;
    if (length > maximum) {
      await reader.cancel().catch(() => undefined);
      throw new Error('body exceeds cap');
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

const canonicalLength = (response: Response, observed: number): boolean => {
  const value = response.headers.get('Content-Length');
  return value !== null && /^(?:0|[1-9][0-9]*)$/.test(value) && Number(value) === observed;
};

const privateHeaders = (response: Response): boolean =>
  response.headers.get('Cache-Control') === 'private, no-store, max-age=0' &&
  response.headers.get('Pragma') === 'no-cache' &&
  response.headers.get('X-Content-Type-Options') === 'nosniff';

const authHeaders = (response: Response): boolean =>
  response.headers.get('Cache-Control') === 'no-store';

type RequestOptions<T, P> = Readonly<{
  accessToken: string;
  path: string;
  method: 'GET' | 'PUT' | 'DELETE';
  body?: string;
  idempotencyKey?: string;
  ifMatch?: string;
  successCap: number;
  successEtag: 'absent' | 'required';
  classifyReadFailure?: true;
  parseSuccess: (bytes: Uint8Array, etag: string | null, sourceContract: string | null, venueVersion: string | null) => T;
  tiktokReader?: boolean;
  parseProblem: (bytes: Uint8Array, status: number) => P;
  signal?: AbortSignal;
}>;

export class AuthenticatedNativeSavedPlaceLibraryRequester {
  private readonly origin: string;

  constructor(private readonly dependencies: Readonly<{ apiOrigin: string; fetch: typeof fetch; placeProfile?: PlaceEffectiveProfile; sharedEnrichmentEnabled?: boolean;
    socialCapabilities?: NativeSocialSourceCapabilities }>) {
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
  }

  private async request<T, P>(
    options: RequestOptions<T, P>,
  ): Promise<NativePrivateRequestResult<T, P>> {
    if (options.signal?.aborted) throw new NativeSavedPlaceLibraryRequestAborted();
    const controller = new AbortController();
    let timedOut = false;
    const transport = (reason?: 'network' | 'timeout'): NativePrivateRequestResult<T, P> => ({
      kind: 'transport',
      outcomeUnknown: options.method !== 'GET',
      ...(options.classifyReadFailure && reason !== undefined ? { reason } : {}),
    });
    let settleTimeout!: (value: NativePrivateRequestResult<T, P>) => void;
    const timeoutResult = new Promise<NativePrivateRequestResult<T, P>>((resolve) => {
      settleTimeout = resolve;
    });
    let rejectCallerAbort!: (reason: NativeSavedPlaceLibraryRequestAborted) => void;
    const callerAbortResult = new Promise<never>((_, reject) => {
      rejectCallerAbort = reject;
    });
    const abortFromCaller = () => {
      controller.abort();
      rejectCallerAbort(new NativeSavedPlaceLibraryRequestAborted());
    };
    options.signal?.addEventListener('abort', abortFromCaller, { once: true });
    if (options.signal?.aborted) abortFromCaller();
    const timeout = globalThis.setTimeout(() => {
      timedOut = true;
      controller.abort();
      settleTimeout(transport('timeout'));
    }, SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
    const perform = async (): Promise<NativePrivateRequestResult<T, P>> => {
      const target = `${this.origin}${options.path}`;
      const source = options.tiktokReader ? (await this.dependencies.socialCapabilities?.read())?.selector ?? TIKTOK_SOURCE_CONTRACT : null;
      if (controller.signal.aborted) return transport('timeout');
      const headers: Record<string, string> = {
        ...(this.dependencies.sharedEnrichmentEnabled && options.method === 'GET' && (/^\/api\/v2\/saved-place-library(?:\?|$)/.test(options.path) || /^\/api\/v2\/saved-place-library\/cards\/[^/]+\/keywords(?:\?|$)/.test(options.path)) ? {'X-PinPop-Enrichment-Contract': 'shared-place-v1'} : {}),
        ...(this.dependencies.placeProfile === 'NAVER_V1' ? NEUTRAL_PLACE_HEADER : {}),
        ...(source ? {[TIKTOK_SOURCE_CONTRACT_HEADER]: source} : {}),
        Accept: 'application/json, application/problem+json',
        Authorization: authorization(options.accessToken),
      };
      if (options.body !== undefined) headers['Content-Type'] = 'application/json';
      if (options.idempotencyKey !== undefined) headers['Idempotency-Key'] = options.idempotencyKey;
      if (options.ifMatch !== undefined) headers['If-Match'] = options.ifMatch;
      let response: Response;
      try {
        response = await this.dependencies.fetch(target, {
          method: options.method,
          body: options.body,
          cache: 'no-store',
          credentials: 'omit',
          redirect: 'error',
          headers,
          signal: controller.signal,
        });
      } catch (error) {
        if (options.signal?.aborted) throw new NativeSavedPlaceLibraryRequestAborted();
        return transport(timedOut ? 'timeout' : 'network');
      }
      if (options.signal?.aborted) throw new NativeSavedPlaceLibraryRequestAborted();
      if (timedOut || response.redirected || (response.url.length > 0 && response.url !== target)) {
        return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
      }
      const success = response.status === 200;
      const contentType = response.headers.get('Content-Type');
      if (success && contentType !== 'application/json') {
        return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
      }
      if (!success) {
        try {
          requireNativeAuthMediaType(contentType, 'application/problem+json');
        } catch {
          return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
        }
      }
      let bytes: Uint8Array;
      try {
        bytes = await readBounded(response, success ? options.successCap : AUTH_PROBLEM_CAP);
      } catch (error) {
        if (options.signal?.aborted) throw new NativeSavedPlaceLibraryRequestAborted();
        const length = response.headers.get('Content-Length');
        const framingValid =
          length !== null &&
          /^(?:0|[1-9][0-9]*)$/.test(length) &&
          Number(length) <= (success ? options.successCap : AUTH_PROBLEM_CAP) &&
          response.headers.get('ETag') === null &&
          (success ? privateHeaders(response) : privateHeaders(response) || authHeaders(response));
        return transport(
          error instanceof NativeLibraryNetworkReadFailure && framingValid ? 'network' : undefined,
        );
      }
      if (!canonicalLength(response, bytes.byteLength)) {
        return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
      }
      const etag = response.headers.get('ETag');
      if (
        success &&
        ((options.successEtag === 'absent' && etag !== null) ||
          (options.successEtag === 'required' && etag === null))
      ) {
        return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
      }
      if (success) {
        if (!privateHeaders(response)) {
          return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
        }
        try {
          const echoed = response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER);
          if (options.tiktokReader && (echoed !== null && echoed !== source || source === SOCIAL_SOURCE_CONTRACT && echoed !== source)) {
            return transport();
          }
          return { kind: 'success', value: options.parseSuccess(bytes, etag, echoed,
            response.headers.get(SAVED_PLACE_LIBRARY_FILTERS_HEADER)) };
        } catch {
          return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
        }
      }
      // Resource problems retain their exact media framing; only a validated
      // Auth problem may use the existing optional UTF-8 charset contract.
      if (
        contentType === 'application/problem+json' &&
        bytes.byteLength <= SAVED_PLACE_LIBRARY_SMALL_CAP
      ) {
        try {
          const problem = options.parseProblem(bytes, response.status);
          if (!privateHeaders(response)) {
            return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
          }
          return { kind: 'problem', problem };
        } catch {
          // Auth and resource problem namespaces are exact and disjoint.
        }
      }
      try {
        const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
        if (!authHeaders(response)) {
          return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
        }
        return {
          kind: 'auth-problem',
          problem,
          retryAfterSeconds:
            response.status === 429 && response.headers.get('Retry-After') === '60' ? 60 : null,
        };
      } catch {
        return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
      }
    };
    try {
      return await Promise.race([perform(), timeoutResult, callerAbortResult]);
    } finally {
      globalThis.clearTimeout(timeout);
      options.signal?.removeEventListener('abort', abortFromCaller);
    }
  }

  private requestNeutralList(accessToken: string, query: SavedPlaceLibraryArchiveQueryInput, signal?: AbortSignal) {
    const descriptor = buildNeutralLibraryUxRequest({
      ...(query.q ? {q: query.q} : {}), ...(query.cursor ? {cursor: query.cursor} : {}),
      category: query.category ?? 'ALL', execution: query.execution ?? 'ALL', favoriteOnly: query.favoriteOnly ?? false,
      sort: query.sort ?? 'RECENT', limit: query.limit ?? 20, includeUserConfirmed: true, includeMapSaved: true});
    return this.request<NativeLibraryPage, NeutralListProblem>({tiktokReader: true, accessToken, path: descriptor.path,
      method: 'GET', classifyReadFailure: true, successCap: descriptor.successCapBytes, successEtag: 'absent', signal,
      parseSuccess: (bytes, _etag, selector, venueVersion) => {
        const response = decodeSocialCompatibleLibraryPage(bytes, 'LIBRARY_UX', selector);
        if (response.query.category !== (query.category ?? 'ALL') || response.query.execution !== (query.execution ?? 'ALL')
          || response.query.sort !== (query.sort ?? 'RECENT') || response.query.favoriteOnly !== (query.favoriteOnly ?? false)
          || response.page.limit !== (query.limit ?? 20)) throw new Error('Query mismatch');
        return {...response,
          schemaVersion: 'saved-place-library.neutral.v2',
          ...(response.schemaVersion === 'saved-place-library.tiktok.v1' ? {sourceContract: TIKTOK_SOURCE_CONTRACT} : {}),
          ...(response.schemaVersion === 'saved-place-library.social.v2' ? {sourceContract: SOCIAL_SOURCE_CONTRACT} : {}),
          ...(venueVersion === SAVED_PLACE_LIBRARY_VENUE_VERSION ? {venueFilters: true as const} : {}),
        };
      },
      parseProblem: (bytes, status) => {
        if (status === 400 && isSavedPlaceLibraryVenueFilter(query.category)) {
          try {
            const problem = parseSavedPlaceCardLibraryV2Problem(bytes, status);
            if (problem.code === 'PLACE_CARD_QUERY_INVALID') return {code: problem.code};
          } catch {
            // The legacy Archive problem decoder still handles its own namespace.
          }
        }
        return parseClientLibraryProblem(decodeSavedPlaceLibraryJson(bytes), status);
      },
    });
  }

  async requestList(accessToken: string, query: SavedPlaceLibraryArchiveQueryInput, signal?: AbortSignal,
    expectedEpoch: string | null = null): Promise<NativePrivateRequestResult<NativeLibraryPage>> {
    if (this.dependencies.placeProfile === 'NAVER_V1') {
      const result = await this.requestNeutralList(accessToken, query, signal);
      const needsProbe = isSavedPlaceLibraryVenueFilter(query.category) && (
        (result.kind === 'problem' && result.problem.code === 'PLACE_CARD_QUERY_INVALID') ||
        (result.kind === 'success' && !result.value.venueFilters));
      if (!needsProbe) return nativeListResult(result);

      const responseEpoch = result.kind === 'success' && 'dataEpoch' in result.value ? result.value.dataEpoch : null;
      if (expectedEpoch !== null && responseEpoch !== null && responseEpoch !== expectedEpoch) return nativeListResult(result);
      const probe = await this.requestNeutralList(accessToken, {...query, category: 'ALL', cursor: null}, signal);
      if (probe.kind !== 'success') return nativeListResult(probe);
      const scopeEpoch = expectedEpoch ?? responseEpoch;
      if (!('dataEpoch' in probe.value) || scopeEpoch !== null && probe.value.dataEpoch !== scopeEpoch) {
        return {kind: 'transport', outcomeUnknown: false};
      }
      if (!probe.value.venueFilters) return probe;
      return result.kind === 'success'
        ? {kind: 'success', value: {...result.value, venueFilters: true}}
        : nativeListResult(result);
    }
    const {category, ...fields} = query;
    if (isSavedPlaceLibraryVenueFilter(category)) return {kind: 'transport', outcomeUnknown: false};
    let effectiveQuery: SavedPlaceLibraryQueryInput = {...fields, category};
    if (process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true') {
      effectiveQuery = { ...effectiveQuery, includeUserConfirmed: true };
    }
    if (nativeMapSearchEnabled()) effectiveQuery = { ...effectiveQuery, includeMapSaved: true };
    const includeUserConfirmed = effectiveQuery.includeUserConfirmed === true;
    return this.request({
      accessToken,
      path: savedPlaceLibraryListPath(effectiveQuery),
      method: 'GET',
      classifyReadFailure: true,
      successCap: SAVED_PLACE_LIBRARY_LIST_CAP,
      successEtag: 'absent',
      parseSuccess: (bytes) => {
        const response = parseSavedPlaceLibraryResponse(
          decodeSavedPlaceLibraryJson(bytes),
          includeUserConfirmed,
          nativeMapSearchEnabled(),
        );
        if (
          response.query.category !== (query.category ?? 'ALL') ||
          response.query.favoriteOnly !== (query.favoriteOnly ?? false) ||
          response.query.execution !== (query.execution ?? 'ALL') ||
          response.query.sort !== (query.sort ?? 'RECENT') ||
          response.page.limit !== (query.limit ?? 20)
        ) {
          throw new Error('query echo mismatch');
        }
        return response;
      },
      parseProblem: (bytes, status) =>
        parseClientLibraryProblem(decodeSavedPlaceLibraryJson(bytes), status),
      signal,
    });
  }

  requestRecentVisits(accessToken: string, signal?: AbortSignal) {
    return this.request({
      accessToken,
      path: SAVED_PLACE_RECENT_VISITS_ENDPOINT,
      method: 'GET',
      successCap: SAVED_PLACE_RECENT_VISITS_CAP,
      successEtag: 'absent',
      parseSuccess: (bytes) => this.dependencies.placeProfile === 'NAVER_V1' ? parseNeutralRecentVisitsResponse(bytes) : parseSavedPlaceRecentVisitsResponse(bytes),
      parseProblem: (bytes, status) =>
        parseClientLibraryProblem(decodeSavedPlaceLibraryJson(bytes), status),
      signal,
    });
  }

  requestKeywords(accessToken: string, cardId: string, signal?: AbortSignal) {
    return this.request({
      accessToken,
      path: savedPlaceLibraryKeywordsPath(
        cardId,
        this.dependencies.placeProfile === 'NAVER_V1' || process.env.EXPO_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true',
        this.dependencies.placeProfile === 'NAVER_V1' || nativeMapSearchEnabled(),
      ),
      method: 'GET',
      successCap: SAVED_PLACE_LIBRARY_KEYWORDS_CAP,
      successEtag: 'absent',
      parseSuccess: (bytes) => {
        const response = parseSavedPlaceLibraryKeywords(decodeSavedPlaceLibraryJson(bytes));
        if (response.cardId !== cardId) throw new Error('card echo mismatch');
        return response;
      },
      parseProblem: (bytes, status) =>
        parseClientLibraryProblem(decodeSavedPlaceLibraryJson(bytes), status),
      signal,
    });
  }

  requestFavoriteState(accessToken: string, cardId: string, signal?: AbortSignal) {
    return this.requestFavoriteOperation(accessToken, cardId, 'GET', undefined, undefined, signal);
  }

  requestFavorite(
    accessToken: string,
    cardId: string,
    revision: number,
    favorite: boolean,
    idempotencyKey: string,
    signal?: AbortSignal,
  ) {
    return this.requestFavoriteOperation(
      accessToken,
      cardId,
      'PUT',
      { body: buildSavedPlaceLibraryFavoriteBody(favorite), revision, idempotencyKey },
      favorite,
      signal,
    );
  }

  private requestFavoriteOperation(
    accessToken: string,
    cardId: string,
    method: 'GET' | 'PUT',
    mutation: Readonly<{ body: string; revision: number; idempotencyKey: string }> | undefined,
    expectedFavorite: boolean | undefined,
    signal?: AbortSignal,
  ) {
    return this.request<SavedPlaceLibraryFavoriteResponse, ClientLibraryProblem>({
      accessToken,
      path: savedPlaceLibraryFavoritePath(cardId),
      method,
      body: mutation?.body,
      idempotencyKey:
        mutation === undefined
          ? undefined
          : validateSavedPlaceLibraryIdempotencyKey(mutation.idempotencyKey),
      ifMatch:
        mutation === undefined ? undefined : buildSavedPlaceLibraryEtag(cardId, mutation.revision),
      successCap: SAVED_PLACE_LIBRARY_SMALL_CAP,
      successEtag: 'required',
      parseSuccess: (bytes, etag) => {
        const response = parseSavedPlaceLibraryFavorite(decodeSavedPlaceLibraryJson(bytes), etag);
        const revisionMatches =
          mutation === undefined ||
          response.revision === mutation.revision ||
          (mutation.revision < Number.MAX_SAFE_INTEGER &&
            response.revision === mutation.revision + 1);
        if (
          response.cardId !== cardId ||
          (expectedFavorite !== undefined && response.favorite !== expectedFavorite) ||
          !revisionMatches
        ) {
          throw new Error('favorite result mismatch');
        }
        return response;
      },
      parseProblem: (bytes, status) =>
        parseClientLibraryProblem(decodeSavedPlaceLibraryJson(bytes), status),
      signal,
    });
  }

  requestRemoval(
    accessToken: string,
    cardId: string,
    revision: number,
    idempotencyKey: string,
    signal?: AbortSignal,
  ) {
    return this.request<SavedPlaceLibraryRemovalResponse, ClientLibraryProblem>({
      accessToken,
      path: savedPlaceLibraryRemovalPath(cardId),
      method: 'DELETE',
      idempotencyKey: validateSavedPlaceLibraryIdempotencyKey(idempotencyKey),
      ifMatch: buildSavedPlaceLibraryEtag(cardId, revision),
      successCap: SAVED_PLACE_LIBRARY_SMALL_CAP,
      successEtag: 'required',
      parseSuccess: (bytes, etag) => {
        const response = parseSavedPlaceLibraryRemoval(decodeSavedPlaceLibraryJson(bytes), etag);
        if (
          response.cardId !== cardId ||
          revision >= Number.MAX_SAFE_INTEGER ||
          response.revision !== revision + 1
        ) {
          throw new Error('removal result mismatch');
        }
        return response;
      },
      parseProblem: (bytes, status) =>
        parseClientLibraryProblem(decodeSavedPlaceLibraryJson(bytes), status),
      signal,
    });
  }
}
