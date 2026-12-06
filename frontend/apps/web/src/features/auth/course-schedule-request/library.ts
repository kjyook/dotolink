import { decodeAuthJson, parseAuthProblem } from '@pinpop/shared/auth';
import { SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS } from '@pinpop/shared/saved-place-card-library-list-client';
import {
  SAVED_PLACE_LIBRARY_LIST_CAP,
  SAVED_PLACE_LIBRARY_SMALL_CAP,
  decodeSavedPlaceLibraryJson,
  parseSavedPlaceLibraryProblem,
  parseSavedPlaceLibraryResponse,
  savedPlaceLibraryListPath,
  type SavedPlaceLibraryQueryInput,
  type SavedPlaceLibraryResponse,
} from '@pinpop/shared/saved-place-library-ux';
import type { SavedPlaceLibraryRequestResult } from '../saved-place-library-ux-request';
import { CourseResponseReadError, privateHeaders, readBounded } from './request';

export type CourseLibraryRequestResult =
  | SavedPlaceLibraryRequestResult<SavedPlaceLibraryResponse>
  | Readonly<{
      kind: 'transport';
      outcomeUnknown: false;
      reason: 'network' | 'timeout' | 'contract' | 'aborted';
    }>;
const media = (value: string | null) => {
  const parts = value?.split(';').map((part) => part.trim());
  return parts !== undefined &&
    (parts.length === 1 ||
      (parts.length === 2 && /^charset=(?:utf-8|"utf-8")$/i.test(parts[1] ?? '')))
    ? parts[0]?.toLowerCase()
    : null;
};

/** The picker retains the v2 Shared contract while distinguishing transient GET failures. */
export async function requestCoursePlaceLibrary(
  query: SavedPlaceLibraryQueryInput,
  signal: AbortSignal,
): Promise<CourseLibraryRequestResult> {
  const failure = (
    reason: 'network' | 'timeout' | 'contract' | 'aborted',
  ): CourseLibraryRequestResult => ({ kind: 'transport', outcomeUnknown: false, reason });
  if (signal.aborted) return failure('aborted');
  const controller = new AbortController();
  let settle!: (result: CourseLibraryRequestResult) => void;
  const interrupted = new Promise<CourseLibraryRequestResult>((resolve) => {
    settle = resolve;
  });
  const abort = () => {
    controller.abort();
    settle(failure('aborted'));
  };
  signal.addEventListener('abort', abort, { once: true });
  if (signal.aborted) abort();
  const timeout = setTimeout(() => {
    controller.abort();
    settle(failure('timeout'));
  }, SAVED_PLACE_LIBRARY_REQUEST_DEADLINE_MS);
  const perform = async (): Promise<CourseLibraryRequestResult> => {
    const quality = process.env.NEXT_PUBLIC_PINPOP_PLACE_RESOLUTION_QUALITY_ENABLED === 'true';
    let path: string;
    try {
      path = savedPlaceLibraryListPath(quality ? { ...query, includeUserConfirmed: true } : query);
    } catch {
      return failure('contract');
    }
    let response: Response;
    try {
      if (controller.signal.aborted) return failure('aborted');
      response = await fetch(path, {
        method: 'GET',
        cache: 'no-store',
        credentials: 'same-origin',
        mode: 'same-origin',
        redirect: 'error',
        headers: { Accept: 'application/json, application/problem+json' },
        signal: controller.signal,
      });
    } catch {
      return failure('network');
    }
    if (controller.signal.aborted) return failure('aborted');
    try {
      const success = response.status === 200;
      if (
        response.redirected ||
        response.url !== new URL(path, window.location.origin).href ||
        media(response.headers.get('Content-Type')) !==
          (success ? 'application/json' : 'application/problem+json')
      )
        return failure('contract');
      const bytes = await readBounded(
        response,
        success ? SAVED_PLACE_LIBRARY_LIST_CAP : SAVED_PLACE_LIBRARY_SMALL_CAP,
      );
      if (controller.signal.aborted) return failure('aborted');
      const length = response.headers.get('Content-Length');
      if (length === null || !/^(?:0|[1-9][0-9]*)$/.test(length) || Number(length) !== bytes.length)
        return failure('contract');
      if (success) {
        if (!privateHeaders(response)) return failure('contract');
        const value = parseSavedPlaceLibraryResponse(decodeSavedPlaceLibraryJson(bytes), quality);
        if (
          value.query.category !== (query.category ?? 'ALL') ||
          value.query.favoriteOnly !== (query.favoriteOnly ?? false) ||
          value.query.execution !== (query.execution ?? 'ALL') ||
          value.query.sort !== (query.sort ?? 'RECENT') ||
          value.page.limit !== (query.limit ?? 20)
        )
          return failure('contract');
        return { kind: 'success', value };
      }
      try {
        const problem = parseSavedPlaceLibraryProblem(
          decodeSavedPlaceLibraryJson(bytes),
          response.status,
        );
        return privateHeaders(response) ? { kind: 'problem', problem } : failure('contract');
      } catch {
        const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
        if (response.headers.get('Cache-Control') !== 'no-store') return failure('contract');
        return {
          kind: 'auth',
          problem,
          retryNotBeforeEpochMs:
            response.headers.get('Retry-After') === '60' ? Date.now() + 60_000 : null,
        };
      }
    } catch (error) {
      return failure(error instanceof CourseResponseReadError ? 'network' : 'contract');
    }
  };
  try {
    return await Promise.race([perform(), interrupted]);
  } finally {
    clearTimeout(timeout);
    signal.removeEventListener('abort', abort);
  }
}
