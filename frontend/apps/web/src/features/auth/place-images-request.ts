import { projectAuthProblemAction } from '@pinpop/shared/auth';
import { AuthCsrfCookieFailure, readCsrfCookie } from './auth-api';
import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import {
  PLACE_IMAGES_MAX_BYTES,
  PLACE_IMAGES_PATH,
  PLACE_IMAGES_REQUEST_DEADLINE_MS,
  createPlaceImagesRequest,
  parsePlaceImagesResponse,
  parsePlaceImagesProblem,
  validatePlaceImagesOrigin,
  type PlaceImagesReadResult,
} from '@pinpop/shared/place-images';

export type PlaceImagesWireResult =
  PlaceImagesReadResult | Readonly<{ kind: 'auth-problem'; problem: AuthProblem }>;
const unavailable = (): PlaceImagesReadResult => ({ kind: 'unavailable' });
const media = (value: string | null, type: string) =>
  value !== null && new RegExp(`^${type}(?:;\\s*charset=(?:utf-8|"utf-8"))?$`, 'i').test(value);

async function readBody(
  response: Response,
  maximum: number,
  signal: AbortSignal,
): Promise<Uint8Array> {
  const length = response.headers.get('Content-Length');
  if (length !== null && (!/^[0-9]+$/.test(length) || Number(length) > maximum))
    throw new Error('Image body rejected');
  const stream = response.body;
  if (stream === null || stream === undefined || typeof stream.getReader !== 'function') {
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (signal.aborted || bytes.length > maximum) throw new Error('Image body rejected');
    return bytes;
  }
  const reader = stream.getReader();
  const abort = () => {
    void reader.cancel().catch(() => undefined);
  };
  signal.addEventListener('abort', abort, { once: true });
  const parts: Uint8Array[] = [];
  let received = 0;
  try {
    for (;;) {
      if (signal.aborted) throw new Error('Image request ended');
      const chunk = await reader.read();
      if (signal.aborted) throw new Error('Image request ended');
      if (chunk.done) break;
      received += chunk.value.byteLength;
      if (received > maximum) {
        await reader.cancel();
        throw new Error('Image body rejected');
      }
      parts.push(chunk.value);
    }
    const bytes = new Uint8Array(received);
    let offset = 0;
    for (const part of parts) {
      bytes.set(part, offset);
      offset += part.byteLength;
    }
    return bytes;
  } finally {
    signal.removeEventListener('abort', abort);
    reader.releaseLock();
  }
}

async function classify(
  response: Response,
  target: string,
  ids: readonly string[],
  origin: string,
  signal: AbortSignal,
): Promise<PlaceImagesWireResult> {
  if (response.redirected || response.url !== target) return unavailable();
  const type = response.headers.get('Content-Type');
  if (!media(type, response.status === 200 ? 'application/json' : 'application/problem\\+json'))
    return unavailable();
  const bytes = await readBody(
    response,
    response.status === 200 ? PLACE_IMAGES_MAX_BYTES.response : PLACE_IMAGES_MAX_BYTES.problem,
    signal,
  );
  if (signal.aborted) return unavailable();
  if (response.status === 200)
    return { kind: 'success', response: parsePlaceImagesResponse(bytes, ids, origin) };
  try {
    parsePlaceImagesProblem(bytes, response.status);
    return unavailable();
  } catch {
    /* Disjoint auth wire. */
  }
  try {
    return {
      kind: 'auth-problem',
      problem: parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status),
    };
  } catch {
    return unavailable();
  }
}

/** The deadline also bounds session recovery and transports that ignore cancellation. */
function bounded(
  signal: AbortSignal | undefined,
  run: (signal: AbortSignal) => Promise<PlaceImagesWireResult>,
): Promise<PlaceImagesWireResult> {
  if (signal?.aborted) return Promise.resolve(unavailable());
  const controller = new AbortController();
  let end!: (value: PlaceImagesWireResult) => void;
  const ended = new Promise<PlaceImagesWireResult>((resolve) => {
    end = resolve;
  });
  const abort = () => {
    controller.abort();
    end(unavailable());
  };
  signal?.addEventListener('abort', abort, { once: true });
  const timeout = setTimeout(abort, PLACE_IMAGES_REQUEST_DEADLINE_MS);
  return Promise.race([
    Promise.resolve()
      .then(() => (controller.signal.aborted ? unavailable() : run(controller.signal)))
      .catch(unavailable),
    ended,
  ]).finally(() => {
    clearTimeout(timeout);
    signal?.removeEventListener('abort', abort);
    controller.abort();
  });
}

interface WebPlaceImagesDependencies {
  readonly fetch: typeof fetch;
  readonly origin: () => string;
  readonly cookieHeader: () => string;
  readonly recoverSession: (signal: AbortSignal) => Promise<void>;
  readonly rebindCsrf: (signal: AbortSignal) => Promise<void>;
}
const csrfProblem = (): PlaceImagesWireResult => ({
  kind: 'auth-problem',
  problem: {
    type: 'https://pinpop.example/problems/auth',
    title: 'Authentication request failed',
    status: 403,
    code: 'AUTH_CSRF_INVALID',
    retryable: true,
  },
});
export class WebPlaceImagesRequester {
  constructor(private readonly dependencies: WebPlaceImagesDependencies) {}
  request(
    ids: readonly string[],
    imageOrigin: string,
    externalSignal?: AbortSignal,
  ): Promise<PlaceImagesWireResult> {
    return bounded(externalSignal, async (signal) => {
      const origin = validatePlaceImagesOrigin(imageOrigin),
        body = createPlaceImagesRequest(ids);
      const apiOrigin = this.dependencies.origin(),
        parsed = new URL(apiOrigin);
      if (
        parsed.origin !== apiOrigin ||
        (parsed.protocol !== 'https:' &&
          !(
            parsed.protocol === 'http:' &&
            ['localhost', '127.0.0.1', '[::1]'].includes(parsed.hostname)
          ))
      )
        return unavailable();
      let refreshed = false,
        rebound = false;
      for (;;) {
        if (signal.aborted) return unavailable();
        let csrf: string;
        try {
          csrf = readCsrfCookie(this.dependencies.cookieHeader());
        } catch (failure) {
          if (!(failure instanceof AuthCsrfCookieFailure) || rebound) return csrfProblem();
          rebound = true;
          try {
            await this.dependencies.rebindCsrf(signal);
          } catch {
            return csrfProblem();
          }
          continue;
        }
        const response = await this.dependencies.fetch(PLACE_IMAGES_PATH, {
          method: 'POST',
          body,
          cache: 'no-store',
          credentials: 'same-origin',
          redirect: 'error',
          signal,
          headers: {
            Accept: 'application/json, application/problem+json',
            'Content-Type': 'application/json',
            'X-PinPop-CSRF': csrf,
          },
        });
        const result = await classify(response, apiOrigin + PLACE_IMAGES_PATH, ids, origin, signal);
        if (signal.aborted || result.kind !== 'auth-problem')
          return signal.aborted ? unavailable() : result;
        const action = projectAuthProblemAction(result.problem.code, 'web');
        if (action.next === 'refresh-once' && !refreshed) {
          refreshed = true;
          try {
            await this.dependencies.recoverSession(signal);
          } catch {
            return result;
          }
        } else if (action.next === 'csrf-rebind-once' && !rebound) {
          rebound = true;
          try {
            await this.dependencies.rebindCsrf(signal);
          } catch {
            return result;
          }
        } else return result;
      }
    });
  }
}
