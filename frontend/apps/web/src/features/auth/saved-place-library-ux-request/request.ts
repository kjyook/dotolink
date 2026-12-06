import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import type { ClientLibraryResponse } from '@pinpop/shared';
import {
  SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS,
  buildTikTokLibraryRequest,
  parseTikTokLibraryPage,
  type TikTokLibraryPage,
} from '@pinpop/shared/saved-place-card-library-list-client';
import {
  TIKTOK_SOURCE_CONTRACT,
  TIKTOK_SOURCE_CONTRACT_HEADER,
} from '@pinpop/shared/extraction-job';
import { parseNeutralDetailProblem } from '@pinpop/shared/saved-place-card-detail-client';
import { parseSavedPlaceCardQueryProblem } from '@pinpop/shared/saved-place-card-query';
import {
  SAVED_PLACE_LIBRARY_KEYWORDS_CAP,
  SAVED_PLACE_LIBRARY_LIST_CAP,
  SAVED_PLACE_LIBRARY_SMALL_CAP,
  buildSavedPlaceLibraryEtag,
  buildSavedPlaceLibraryFavoriteBody,
  decodeSavedPlaceLibraryJson,
  parseSavedPlaceLibraryFavorite,
  parseSavedPlaceLibraryKeywords,
  parseSavedPlaceLibraryProblem,
  parseSavedPlaceLibraryRemoval,
  parseSavedPlaceLibraryResponse,
  parseNeutralLibraryUxPage,
  savedPlaceLibraryFavoritePath,
  savedPlaceLibraryKeywordsPath,
  savedPlaceLibraryListPath,
  savedPlaceLibraryRemovalPath,
  validateSavedPlaceLibraryIdempotencyKey,
  type SavedPlaceLibraryFavoriteResponse,
  type SavedPlaceLibraryKeywordsResponse,
  type SavedPlaceLibraryProblem,
  type SavedPlaceLibraryQueryInput,
  type SavedPlaceLibraryRemovalResponse,
  type SavedPlaceLibraryResponse,
} from '@pinpop/shared/saved-place-library-ux';

import { readCsrfCookie } from '../auth-api';

export type NeutralArchiveProblem =
  ReturnType<typeof parseNeutralDetailProblem> | ReturnType<typeof parseSavedPlaceCardQueryProblem>;

export type SavedPlaceLibraryRequestResult<T, Problem = SavedPlaceLibraryProblem> =
  | Readonly<{ kind: 'success'; value: T }>
  | Readonly<{ kind: 'problem'; problem: Problem }>
  | Readonly<{ kind: 'auth'; problem: AuthProblem; retryNotBeforeEpochMs: number | null }>
  | Readonly<{ kind: 'transport'; outcomeUnknown: boolean }>;

const media = (value: string | null): string | null => {
  if (value === null) return null;
  const parts = value.split(';').map((part) => part.trim());
  return parts.length === 1 ||
    (parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/i.test(parts[1] ?? ''))
    ? (parts[0]?.toLowerCase() ?? null)
    : null;
};

async function bounded(response: Response, maximum: number): Promise<Uint8Array> {
  if (response.body === null) return new Uint8Array();
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let length = 0;
  for (;;) {
    const part = await reader.read();
    if (part.done) break;
    length += part.value.byteLength;
    if (length > maximum) {
      await reader.cancel().catch(() => undefined);
      throw new Error('bounded body exceeded');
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

function canonicalLength(response: Response, observed: number): boolean {
  const value = response.headers.get('Content-Length');
  return value !== null && /^(?:0|[1-9][0-9]*)$/.test(value) && Number(value) === observed;
}

function canonicalLibrarySecurityHeaders(response: Response): boolean {
  return (
    response.headers.get('Cache-Control') === 'private, no-store, max-age=0' &&
    response.headers.get('Pragma') === 'no-cache' &&
    response.headers.get('X-Content-Type-Options') === 'nosniff'
  );
}

function canonicalAuthSecurityHeaders(response: Response): boolean {
  return response.headers.get('Cache-Control') === 'no-store';
}

function retryNotBefore(response: Response): number | null {
  return response.headers.get('Retry-After') === '60' ? Date.now() + 60_000 : null;
}

async function request<T, Problem = SavedPlaceLibraryProblem>(
  options: Readonly<{
    path: string;
    method: 'GET' | 'PUT' | 'DELETE';
    body?: string;
    idempotencyKey?: string;
    ifMatch?: string;
    cap: number;
    successEtag: 'absent' | 'required';
    parse: (value: unknown, etag: string | null, sourceContract: string | null) => T;
    readContract?: Readonly<{
      headers: Readonly<Record<string, string>>;
      deadlineMs: number;
      parseProblem: (value: unknown, status: number) => Problem;
    }>;
    signal?: AbortSignal;
  }>,
): Promise<SavedPlaceLibraryRequestResult<T, Problem | SavedPlaceLibraryProblem>> {
  type Result = SavedPlaceLibraryRequestResult<T, Problem | SavedPlaceLibraryProblem>;
  const controller = new AbortController();
  let terminate!: (result: Result) => void;
  const termination = new Promise<Result>((resolve) => {
    terminate = resolve;
  });
  const abort = () => {
    controller.abort();
    terminate({ kind: 'transport', outcomeUnknown: false });
  };
  options.signal?.addEventListener('abort', abort, { once: true });
  if (options.signal?.aborted) abort();
  const timeout = globalThis.setTimeout(() => {
    controller.abort();
    terminate({ kind: 'transport', outcomeUnknown: options.method !== 'GET' });
  }, options.readContract?.deadlineMs ?? SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
  const perform = async (): Promise<Result> => {
    if (controller.signal.aborted) return { kind: 'transport', outcomeUnknown: false };
    const headers: Record<string, string> = {
      Accept: 'application/json, application/problem+json',
      ...options.readContract?.headers,
    };
    try {
      if (options.body !== undefined) headers['Content-Type'] = 'application/json';
      if (options.idempotencyKey !== undefined) {
        headers['Idempotency-Key'] = validateSavedPlaceLibraryIdempotencyKey(
          options.idempotencyKey,
        );
      }
      if (options.ifMatch !== undefined) headers['If-Match'] = options.ifMatch;
      if (options.method !== 'GET') headers['X-PinPop-CSRF'] = readCsrfCookie(document.cookie);
    } catch {
      return { kind: 'transport', outcomeUnknown: false };
    }
    let response: Response;
    try {
      response = await fetch(options.path, {
        method: options.method,
        body: options.body,
        cache: 'no-store',
        credentials: 'same-origin',
        redirect: 'error',
        headers,
        signal: controller.signal,
      });
    } catch {
      return {
        kind: 'transport',
        outcomeUnknown: options.method !== 'GET' && !options.signal?.aborted,
      };
    }
    if (
      options.readContract &&
      (response.redirected ||
        (response.url !== '' &&
          response.url !== new URL(options.path, window.location.origin).href))
    )
      return { kind: 'transport', outcomeUnknown: false };
    const success = response.status === 200;
    if (
      media(response.headers.get('Content-Type')) !==
      (success ? 'application/json' : 'application/problem+json')
    ) {
      return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
    }
    let bytes: Uint8Array;
    try {
      bytes = await bounded(response, success ? options.cap : SAVED_PLACE_LIBRARY_SMALL_CAP);
    } catch {
      return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
    }
    if (
      !canonicalLength(response, bytes.byteLength) ||
      (success && options.successEtag === 'absent' && response.headers.get('ETag') !== null) ||
      (success && options.successEtag === 'required' && response.headers.get('ETag') === null)
    ) {
      return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
    }
    if (success) {
      if (!canonicalLibrarySecurityHeaders(response)) {
        return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
      }
      try {
        return {
          kind: 'success',
          value: options.parse(
            decodeSavedPlaceLibraryJson(bytes),
            response.headers.get('ETag'),
            response.headers.get(TIKTOK_SOURCE_CONTRACT_HEADER),
          ),
        };
      } catch {
        return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
      }
    }
    const decoded = (() => {
      try {
        return decodeSavedPlaceLibraryJson(bytes);
      } catch {
        return null;
      }
    })();
    if (decoded !== null) {
      try {
        const problem = (options.readContract?.parseProblem ?? parseSavedPlaceLibraryProblem)(
          decoded,
          response.status,
        );
        if (!canonicalLibrarySecurityHeaders(response)) {
          return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
        }
        return {
          kind: 'problem',
          problem,
        };
      } catch {
        try {
          const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
          if (!canonicalAuthSecurityHeaders(response)) {
            return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
          }
          return {
            kind: 'auth',
            problem,
            retryNotBeforeEpochMs: retryNotBefore(response),
          };
        } catch {
          return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
        }
      }
    }
    return { kind: 'transport', outcomeUnknown: options.method !== 'GET' };
  };
  try {
    return await Promise.race([perform(), termination]);
  } finally {
    globalThis.clearTimeout(timeout);
    options.signal?.removeEventListener('abort', abort);
  }
}

function parseNeutralArchiveProblem(value: unknown, status: number): NeutralArchiveProblem {
  try {
    return parseNeutralDetailProblem(value, status);
  } catch {
    return parseSavedPlaceCardQueryProblem(value, status);
  }
}

function assertLibraryQueryEcho(
  response: ClientLibraryResponse | TikTokLibraryPage,
  query: SavedPlaceLibraryQueryInput,
) {
  if (
    response.query.category !== (query.category ?? 'ALL') ||
    response.query.favoriteOnly !== (query.favoriteOnly ?? false) ||
    response.query.execution !== (query.execution ?? 'ALL') ||
    response.query.sort !== (query.sort ?? 'RECENT') ||
    response.page.limit !== (query.limit ?? 20)
  )
    throw new Error('query echo mismatch');
}

export function requestNeutralSavedPlaceLibrary(
  query: SavedPlaceLibraryQueryInput,
  signal?: AbortSignal,
) {
  let descriptor: ReturnType<typeof buildTikTokLibraryRequest>;
  try {
    descriptor = buildTikTokLibraryRequest('LIBRARY_UX', {
      category: query.category ?? undefined,
      q: query.q ?? undefined,
      execution: query.execution ?? undefined,
      favoriteOnly: query.favoriteOnly ?? undefined,
      sort: query.sort ?? undefined,
      limit: query.limit ?? undefined,
      cursor: query.cursor ?? undefined,
      includeUserConfirmed: true,
    });
  } catch {
    return Promise.resolve({ kind: 'transport', outcomeUnknown: false } as const);
  }
  return request({
    path: descriptor.path,
    method: descriptor.method,
    cap: descriptor.successCapBytes,
    successEtag: 'absent',
    readContract: {
      headers: descriptor.headers,
      deadlineMs: descriptor.deadlineMs,
      parseProblem: parseNeutralArchiveProblem,
    },
    parse: (value, _etag, sourceContract) => {
      if (sourceContract !== null && sourceContract !== TIKTOK_SOURCE_CONTRACT) {
        throw new Error('Invalid source selector');
      }
      const response =
        sourceContract === null
          ? parseNeutralLibraryUxPage(value)
          : parseTikTokLibraryPage(value, 'LIBRARY_UX');
      assertLibraryQueryEcho(response, query);
      return response;
    },
    signal,
  });
}

export function requestSavedPlaceLibrary(
  query: SavedPlaceLibraryQueryInput,
  signal?: AbortSignal,
): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryResponse>> {
  return request({
    path: savedPlaceLibraryListPath(
      process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true'
        ? { ...query, includeUserConfirmed: true }
        : query,
    ),
    method: 'GET',
    cap: SAVED_PLACE_LIBRARY_LIST_CAP,
    successEtag: 'absent',
    parse: (value) => {
      const response = parseSavedPlaceLibraryResponse(
        value,
        process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true',
      );
      assertLibraryQueryEcho(response, query);
      return response;
    },
    signal,
  });
}

export function requestSavedPlaceLibraryKeywords(
  cardId: string,
  signal?: AbortSignal,
): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryKeywordsResponse>> {
  const includeUserConfirmed =
    process.env.NEXT_PUBLIC_PINPOP_PLACE_PROFILE === 'NAVER_V1' ||
    process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true';
  return request({
    path: savedPlaceLibraryKeywordsPath(cardId, includeUserConfirmed),
    method: 'GET',
    cap: SAVED_PLACE_LIBRARY_KEYWORDS_CAP,
    successEtag: 'absent',
    parse: (value) => {
      const response = parseSavedPlaceLibraryKeywords(value);
      if (response.cardId !== cardId) throw new Error('card echo mismatch');
      return response;
    },
    signal,
  });
}

export function requestSavedPlaceLibraryFavorite(
  cardId: string,
  revision: number,
  favorite: boolean,
  idempotencyKey: string,
  signal?: AbortSignal,
): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>> {
  return request({
    path: savedPlaceLibraryFavoritePath(cardId),
    method: 'PUT',
    body: buildSavedPlaceLibraryFavoriteBody(favorite),
    idempotencyKey,
    ifMatch: buildSavedPlaceLibraryEtag(cardId, revision),
    cap: SAVED_PLACE_LIBRARY_SMALL_CAP,
    successEtag: 'required',
    parse: (value, etag) => {
      const response = parseSavedPlaceLibraryFavorite(value, etag);
      if (response.cardId !== cardId || response.favorite !== favorite) {
        throw new Error('favorite result mismatch');
      }
      return response;
    },
    signal,
  });
}

export function requestSavedPlaceLibraryFavoriteState(
  cardId: string,
  signal?: AbortSignal,
): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryFavoriteResponse>> {
  return request({
    path: savedPlaceLibraryFavoritePath(cardId),
    method: 'GET',
    cap: SAVED_PLACE_LIBRARY_SMALL_CAP,
    successEtag: 'required',
    parse: (value, etag) => {
      const response = parseSavedPlaceLibraryFavorite(value, etag);
      if (response.cardId !== cardId) throw new Error('card echo mismatch');
      return response;
    },
    signal,
  });
}

export function requestSavedPlaceLibraryRemoval(
  cardId: string,
  revision: number,
  idempotencyKey: string,
  signal?: AbortSignal,
): Promise<SavedPlaceLibraryRequestResult<SavedPlaceLibraryRemovalResponse>> {
  return request({
    path: savedPlaceLibraryRemovalPath(cardId),
    method: 'DELETE',
    idempotencyKey,
    ifMatch: buildSavedPlaceLibraryEtag(cardId, revision),
    cap: SAVED_PLACE_LIBRARY_SMALL_CAP,
    successEtag: 'required',
    parse: (value, etag) => {
      const response = parseSavedPlaceLibraryRemoval(value, etag);
      if (response.cardId !== cardId) throw new Error('card echo mismatch');
      return response;
    },
    signal,
  });
}
