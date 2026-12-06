import { naverBookmarkImportContract } from '@pinpop/shared';
import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import { requireNativeAuthMediaType } from './auth-api';
import { readPrivateJsonBytes } from './my-home-request';
import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';

const { NAVER_IMPORT_LIMITS, NAVER_IMPORT_PATHS, naverImportPreviewBody, naverImportResolveBody, naverImportSaveBody, parseNaverImportPreview, parseNaverImportResolution, parseNaverImportSaveResult } = naverBookmarkImportContract;
type NaverImportSaveRow = naverBookmarkImportContract.NaverImportSaveRow;

export type NativeNaverImportResponse<T> =
  | { readonly kind: 'success'; readonly value: T }
  | { readonly kind: 'problem'; readonly status: number; readonly code: string; readonly retryAt: number | null }
  | { readonly kind: 'unobserved' | 'invalid-response' | 'inactive' };

export type NativeNaverImportWireResponse<T> = NativeNaverImportResponse<T> |
  { readonly kind: 'auth'; readonly problem: AuthProblem; readonly retryNotBeforeEpochMs: number | null };

/** Track whether headers arrived, even when a body times out or fails validation. */
export async function requestNaverImportJson<T>(
  dependencies: NativePrivateRequestDependencies,
  accessToken: string,
  request: { path: string; body: string; bytes: number; timeoutMs: number; key?: string },
  signal: AbortSignal,
  parse: (bytes: Uint8Array) => T,
): Promise<NativeNaverImportWireResponse<T>> {
  if (signal.aborted) return { kind: 'inactive' };
  const abort = new AbortController();
  let observed = false;
  const failed = (): NativeNaverImportResponse<T> => ({
    kind: observed ? 'invalid-response' : 'unobserved',
  });
  let interrupt!: () => void;
  const interruption = new Promise<NativeNaverImportResponse<T>>((resolve) => {
    interrupt = () => {
      abort.abort();
      resolve(failed());
    };
  });
  signal.addEventListener('abort', interrupt, { once: true });
  const timeout = setTimeout(interrupt, request.timeoutMs);
  try {
    const work = async (): Promise<NativeNaverImportWireResponse<T>> => {
      try {
        const identity = nativeRequestIdentity(dependencies, accessToken);
        const target = `${identity.origin}${request.path}`;
        const response = await dependencies.fetch(target, {
          method: 'POST',
          body: request.body,
          cache: 'no-store',
          credentials: 'omit',
          redirect: 'error',
          signal: abort.signal,
          headers: {
            Accept: 'application/json, application/problem+json',
            Authorization: identity.authorization,
            'Content-Type': 'application/json',
            ...(request.key === undefined ? {} : { 'Idempotency-Key': request.key }),
          },
        });
        observed = true;
        if (response.redirected || (response.url !== '' && response.url !== target)) return failed();
        const directives = response.headers.get('Cache-Control')?.toLowerCase().split(',').map((part) => part.trim());
        if (!directives?.includes('no-store')) return failed();
        if (response.status === 200) {
          if (!directives.includes('private')) return failed();
          requireNativeAuthMediaType(response.headers.get('Content-Type'), 'application/json');
          return { kind: 'success', value: parse(await readPrivateJsonBytes(response, request.bytes)) };
        }
        requireNativeAuthMediaType(response.headers.get('Content-Type'), 'application/problem+json');
        const problem = decodeAuthJson(await readPrivateJsonBytes(response, 8192), 'problem');
        const retry = response.headers.get('Retry-After');
        const retryAt = response.status === 429 && retry !== null && /^[1-9][0-9]{0,4}$/u.test(retry)
          ? Date.now() + Number(retry) * 1000
          : null;
        try {
          return { kind: 'auth', problem: parseAuthProblem(problem, response.status), retryNotBeforeEpochMs: retryAt };
        } catch { /* The import and enrichment endpoints have their own problem codes. */ }
        if (response.status < 400 || !directives.includes('private') || problem === null || typeof problem !== 'object' ||
            !('status' in problem) || problem.status !== response.status || !('code' in problem) ||
            typeof problem.code !== 'string' || !/^[A-Z][A-Z0-9_]{0,63}$/u.test(problem.code)) return failed();
        return { kind: 'problem', status: response.status, code: problem.code, retryAt };
      } catch {
        return failed();
      }
    };
    return await Promise.race([work(), interruption]);
  } finally {
    clearTimeout(timeout);
    signal.removeEventListener('abort', interrupt);
  }
}

export class NativeNaverBookmarkImportRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}

  preview(token: string, url: string, signal: AbortSignal) {
    return requestNaverImportJson(this.dependencies, token, {
      path: NAVER_IMPORT_PATHS.preview, body: naverImportPreviewBody(url),
      bytes: NAVER_IMPORT_LIMITS.preview, timeoutMs: 122_000,
    }, signal, parseNaverImportPreview);
  }

  resolve(token: string, itemToken: string, signal: AbortSignal) {
    return requestNaverImportJson(this.dependencies, token, {
      path: NAVER_IMPORT_PATHS.resolve, body: naverImportResolveBody(itemToken),
      bytes: NAVER_IMPORT_LIMITS.resolution, timeoutMs: 8_000,
    }, signal, parseNaverImportResolution);
  }

  save(token: string, rows: readonly NaverImportSaveRow[], signal: AbortSignal) {
    const ids = rows.map((row) => row.itemId);
    return requestNaverImportJson(this.dependencies, token, {
      path: NAVER_IMPORT_PATHS.save, body: naverImportSaveBody(rows),
      bytes: NAVER_IMPORT_LIMITS.result, timeoutMs: 30_000,
    }, signal, (bytes) => parseNaverImportSaveResult(bytes, ids));
  }
}
