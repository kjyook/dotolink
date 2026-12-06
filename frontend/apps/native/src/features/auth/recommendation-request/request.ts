import { buildDayRecommendationRequest, decodeDayRecommendationResponse, parseDayRecommendationRequest, type DayRecommendationRequest, type DayRecommendationResponse } from '@pinpop/shared/day-itinerary';
import { AUTH_ACCESS_TOKEN_PREFIX, decodeAuthJson, parseAuthProblem } from '@pinpop/shared/auth';
import { requireNormalizedOrigin } from '../auth-url';
import { parseNativeRecommendation, recommendationRetryAt, validateNativeRecommendationInput,
  type NativeRecommendationInput, type NativeRecommendationResult } from './contract';

export type NativeDayRecommendationResult = Exclude<NativeRecommendationResult, {kind: 'success'}> | Readonly<{kind: 'success'; value: DayRecommendationResponse}>;

export const NATIVE_RECOMMENDATION_DEADLINE_MS = 45_000;
const tokenPattern = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const limitedCodes = new Set(['SYNC_EXTRACTION_USER_QUOTA_EXCEEDED', 'SYNC_EXTRACTION_CONCURRENCY_LIMITED', 'SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED']);
class BodyReadFailure extends Error {}

async function readBounded(response: Response, cap: number, signal: AbortSignal): Promise<Uint8Array> {
  if (!response.body || typeof response.body.getReader !== 'function') {
    let bytes: Uint8Array;
    try { bytes = new Uint8Array(await response.arrayBuffer()); } catch { throw new BodyReadFailure(); }
    if (bytes.byteLength > cap) throw new Error('Response exceeds bound');
    return bytes;
  }
  const reader = response.body.getReader();
  const cancel = () => { void reader.cancel().catch(() => undefined); };
  signal.addEventListener('abort', cancel, { once: true });
  const chunks: Uint8Array[] = [];
  let length = 0;
  try {
    for (;;) {
      if (signal.aborted) throw new BodyReadFailure();
      let part: ReadableStreamReadResult<Uint8Array>;
      try { part = await reader.read(); } catch { throw new BodyReadFailure(); }
      if (part.done) break;
      length += part.value.byteLength;
      if (length > cap) { cancel(); throw new Error('Response exceeds bound'); }
      chunks.push(part.value);
    }
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
    return bytes;
  } finally { signal.removeEventListener('abort', cancel); reader.releaseLock(); }
}

/** Recommendation JSON has a distinct wire contract from course mutations. No retries here. */
export class AuthenticatedNativeRecommendationRequester {
  private readonly origin: string;
  constructor(private readonly dependencies: Readonly<{ apiOrigin: string; fetch: typeof fetch; now?: () => number }>) {
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
  }

  async request(token: string, input: NativeRecommendationInput, signal: AbortSignal): Promise<NativeRecommendationResult> {
    const prepared = validateNativeRecommendationInput(input);
    if (!prepared.valid) return { kind: 'invalid', field: prepared.field };
    return this.send(token, prepared.body, prepared.value.scope === 'MY_PLACES' ? '/api/v1/recommendations/my-places' : '/api/v1/recommendations/places',
      body => parseNativeRecommendation(body, prepared.value.scope), signal, NATIVE_RECOMMENDATION_DEADLINE_MS);
  }

  requestDay(token: string, input: DayRecommendationRequest, signal: AbortSignal, epoch?: string): Promise<NativeDayRecommendationResult> {
    try {
      const prepared = parseDayRecommendationRequest(input), request = buildDayRecommendationRequest(prepared);
      return this.send(token, new TextDecoder().decode(request.body), request.path,
        body => decodeDayRecommendationResponse(JSON.stringify(body), {dataEpoch: epoch, scope: prepared.scope, allowExternal: prepared.scope === 'ALL_PLACES' || prepared.allowExternal === true}), signal, 80_000);
    } catch { return Promise.resolve({kind: 'invalid', field: 'request'}); }
  }

  private async send<T>(token: string, body: string, path: string, parse: (body: unknown) => T, signal: AbortSignal, deadlineMs: number): Promise<Exclude<NativeRecommendationResult, {kind: 'success'}> | Readonly<{kind: 'success'; value: T}>> {
    type Result = Exclude<NativeRecommendationResult, {kind: 'success'}> | Readonly<{kind: 'success'; value: T}>;
    const failure = (reason: 'network' | 'timeout' | 'contract' | 'aborted'): Result => ({ kind: 'transport', reason });
    if (signal.aborted) return failure('aborted');
    if (!token.startsWith(AUTH_ACCESS_TOKEN_PREFIX) || !tokenPattern.test(token.slice(AUTH_ACCESS_TOKEN_PREFIX.length))) return failure('contract');
    const controller = new AbortController();
    let settle!: (value: Result) => void;
    const interrupted = new Promise<Result>(resolve => { settle = resolve; });
    const abort = () => { settle(failure('aborted')); controller.abort(); };
    signal.addEventListener('abort', abort, { once: true });
    const deadline = setTimeout(() => { settle(failure('timeout')); controller.abort(); }, deadlineMs);
    const target = this.origin + path;
    const run = async (): Promise<Result> => {
      let response: Response;
      try {
        if (signal.aborted) return failure('aborted');
        response = await this.dependencies.fetch(target, {
          method: 'POST', body, credentials: 'omit', redirect: 'error', cache: 'no-store',
          headers: { Authorization: 'Bearer ' + token, Accept: 'application/json, application/problem+json', 'Content-Type': 'application/json' },
          signal: controller.signal,
        });
      } catch { return failure('network'); }
      if (controller.signal.aborted) return failure('aborted');
      if (path === '/api/v2/recommendations' && [404, 405, 501].includes(response.status)) return {kind: 'unavailable'};
      if (response.redirected || response.url && response.url !== target) return failure('contract');
      try {
        const media = response.headers.get('Content-Type')?.toLowerCase().split(';')[0]?.trim();
        if (media !== 'application/json' && media !== 'application/problem+json') return failure('contract');
        const bytes = await readBounded(response, response.status === 200 ? 256 * 1_024 : 8_192, controller.signal);
        if (controller.signal.aborted) return failure('aborted');
        const now = (this.dependencies.now ?? Date.now)();
        if (media === 'application/problem+json') {
          const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
          if (response.headers.get('Cache-Control') !== 'no-store') return failure('contract');
          return { kind: 'auth', problem, retryNotBeforeEpochMs: recommendationRetryAt(response.headers.get('Retry-After'), now) };
        }
        const body: unknown = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
        if (response.status === 200) return { kind: 'success', value: parse(body) };
        if (typeof body !== 'object' || body === null || !('code' in body) || !('retryable' in body)) return failure('contract');
        if ((response.status === 400 && body.code === 'RECOMMENDATION_INVALID_REQUEST' ||
          response.status === 413 && body.code === 'RECOMMENDATION_REQUEST_TOO_LARGE') && body.retryable === false) return { kind: 'invalid', field: 'request' };
        if (response.status === 503 && body.code === 'RECOMMENDATION_UNAVAILABLE' && body.retryable === true) return { kind: 'unavailable' };
        if (response.status === 429 && typeof body.code === 'string' && limitedCodes.has(body.code) && body.retryable === true) {
          return { kind: 'limited', retryNotBeforeEpochMs: recommendationRetryAt(response.headers.get('Retry-After'), now) };
        }
        return failure('contract');
      } catch (error) { return failure(error instanceof BodyReadFailure ? 'network' : 'contract'); }
    };
    try { return await Promise.race([run(), interrupted]); }
    finally { clearTimeout(deadline); signal.removeEventListener('abort', abort); }
  }
}
