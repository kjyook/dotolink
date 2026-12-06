import { AUTH_ACCESS_TOKEN_PREFIX, decodeAuthJson, parseAuthProblem } from '@pinpop/shared/auth';
import { requireNormalizedOrigin } from '../auth-url';
import { recommendationRetryAt } from '../recommendation-request/contract';
import { normalizeNativePreference, parseNativePreference, validNativePreference,
  type NativePreferenceRequest, type NativePreferenceResult } from './contract';

export const NATIVE_PREFERENCE_DEADLINE_MS = 10_000;
const tokenPattern = /^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$/;
const cap = 8_192;

async function readBody(response: Response, signal: AbortSignal): Promise<Uint8Array> {
  if (!response.body || typeof response.body.getReader !== 'function') {
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.byteLength > cap) throw new Error('Preference response exceeds bound');
    return bytes;
  }
  const reader = response.body.getReader(), parts: Uint8Array[] = [];
  const cancel = () => { void reader.cancel().catch(() => undefined); };
  signal.addEventListener('abort', cancel, { once: true });
  let length = 0;
  try {
    for (;;) {
      if (signal.aborted) throw new Error('Aborted');
      const part = await reader.read();
      if (part.done) break;
      length += part.value.byteLength;
      if (length > cap) { cancel(); throw new Error('Preference response exceeds bound'); }
      parts.push(part.value);
    }
    const bytes = new Uint8Array(length); let offset = 0;
    for (const part of parts) { bytes.set(part, offset); offset += part.byteLength; }
    return bytes;
  } finally { signal.removeEventListener('abort', cancel); reader.releaseLock(); }
}

/** No mutation retries or course idempotency keys: uncertain PUT needs a GET. */
export class AuthenticatedNativePreferenceRequester {
  private readonly origin: string;
  constructor(private readonly dependencies: Readonly<{ apiOrigin: string; fetch: typeof fetch; now?: () => number }>) {
    this.origin = requireNormalizedOrigin(dependencies.apiOrigin, 'api');
  }
  async request(token: string, request: NativePreferenceRequest, signal: AbortSignal,
    onDispatched: () => void = () => undefined): Promise<NativePreferenceResult> {
    if (request.kind === 'write' && !validNativePreference(request.preferenceText)) return { kind: 'invalid' };
    const body = request.kind === 'write' ? JSON.stringify({ preferenceText: normalizeNativePreference(request.preferenceText) }) : undefined;
    if (body !== undefined && new TextEncoder().encode(body).byteLength > cap) return { kind: 'invalid' };
    let dispatched = false;
    const failure = (reason: 'network' | 'timeout' | 'contract' | 'aborted'): NativePreferenceResult =>
      ({ kind: 'transport', reason, outcomeUnknown: request.kind === 'write' && dispatched });
    if (signal.aborted) return failure('aborted');
    if (!token.startsWith(AUTH_ACCESS_TOKEN_PREFIX) || !tokenPattern.test(token.slice(AUTH_ACCESS_TOKEN_PREFIX.length))) return failure('contract');
    const controller = new AbortController();
    let settle!: (value: NativePreferenceResult) => void;
    const interrupted = new Promise<NativePreferenceResult>(resolve => { settle = resolve; });
    const abort = () => { settle(failure('aborted')); controller.abort(); };
    signal.addEventListener('abort', abort, { once: true });
    const timer = setTimeout(() => { settle(failure('timeout')); controller.abort(); }, NATIVE_PREFERENCE_DEADLINE_MS);
    const target = this.origin + '/api/v1/recommendation-preferences';
    const run = async (): Promise<NativePreferenceResult> => {
      let response: Response;
      try {
        if (signal.aborted) return failure('aborted');
        dispatched = true; onDispatched();
        response = await this.dependencies.fetch(target, {
          method: request.kind === 'write' ? 'PUT' : 'GET', ...(body === undefined ? {} : { body }),
          credentials: 'omit', redirect: 'error', cache: 'no-store', signal: controller.signal,
          headers: { Authorization: 'Bearer ' + token, Accept: 'application/json, application/problem+json',
            ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) },
        });
      } catch { return failure('network'); }
      if (controller.signal.aborted) return failure('aborted');
      if (response.redirected || response.url && response.url !== target || response.headers.get('Cache-Control') !== 'no-store') return failure('contract');
      try {
        const media = response.headers.get('Content-Type')?.toLowerCase().split(';')[0]?.trim();
        if (media !== 'application/json' && media !== 'application/problem+json') return failure('contract');
        const bytes = await readBody(response, controller.signal);
        if (controller.signal.aborted) return failure('aborted');
        if (media === 'application/problem+json') {
          const problem = parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status);
          return { kind: 'auth', problem, ...(request.kind === 'write' && response.status >= 500 ? { outcomeUnknown: true as const } : {}), retryNotBeforeEpochMs: recommendationRetryAt(response.headers.get('Retry-After'), (this.dependencies.now ?? Date.now)()) };
        }
        const value: unknown = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
        if (response.status === 200) {
          const preferenceText = parseNativePreference(value);
          if (request.kind === 'write' && preferenceText !== normalizeNativePreference(request.preferenceText)) return failure('contract');
          return { kind: 'success', preferenceText };
        }
        if (typeof value !== 'object' || value === null || !('code' in value) || !('retryable' in value)) return failure('contract');
        if ((response.status === 400 && value.code === 'RECOMMENDATION_INVALID_REQUEST' ||
          response.status === 413 && value.code === 'RECOMMENDATION_REQUEST_TOO_LARGE') && value.retryable === false) return { kind: 'invalid' };
        if (response.status === 503 && value.code === 'RECOMMENDATION_UNAVAILABLE' && value.retryable === true)
          return { kind: 'unavailable', outcomeUnknown: request.kind === 'write' };
        return failure('contract');
      } catch { return failure('contract'); }
    };
    try { return await Promise.race([run(), interrupted]); }
    finally { clearTimeout(timer); signal.removeEventListener('abort', abort); }
  }
}
