import { nativeNaverResponseEpoch } from './naver-direct-response';
import {
  nativeRequestIdentity,
  type NativePrivateRequestDependencies,
} from './saved-place-library-ux-request/native-request-identity';
import { decodeAuthJson, parseAuthProblem, type AuthProblem } from '@pinpop/shared/auth';
import {
  parseNeutralPlaceImagesResponse,
  parseNeutralPlaceImagesProblem,
  createNeutralPlaceImagesBodyBuffer,
  type NeutralPlaceImagesResponse,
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
  | PlaceImagesReadResult
  | Readonly<{kind: 'success'; response: NeutralPlaceImagesResponse}>
  | Readonly<{kind: 'place-problem'; problem: ReturnType<typeof parseNeutralPlaceImagesProblem>}>
  | Readonly<{ kind: 'auth-problem'; problem: AuthProblem }>;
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
  neutral: boolean,
  expectedEpoch: string | null,
): Promise<PlaceImagesWireResult> {
  if (response.redirected || response.url !== target) return unavailable();
  const type = response.headers.get('Content-Type');
  if (!media(type, response.status === 200 ? 'application/json' : 'application/problem\\+json'))
    return unavailable();
  if (neutral) createNeutralPlaceImagesBodyBuffer(response.status === 200 ? 'success' : 'problem', response.headers.get('Content-Length'));
  const bytes = await readBody(
    response,
    response.status === 200 ? PLACE_IMAGES_MAX_BYTES.response : neutral ? 8192 : PLACE_IMAGES_MAX_BYTES.problem,
    signal,
  );
  if (signal.aborted) return unavailable();
  if (response.status === 200)
    return neutral ? {kind: 'success', response: parseNeutralPlaceImagesResponse(bytes, ids, origin, expectedEpoch ?? nativeNaverResponseEpoch(bytes, 'images'))}
      : {kind: 'success', response: parsePlaceImagesResponse(bytes, ids, origin)};
  if (neutral) {
    try { return {kind: 'place-problem', problem: parseNeutralPlaceImagesProblem(bytes, response.status)}; }
    catch { /* Auth remains separate; an invalid neutral response is never parsed as legacy. */ }
  }
  try {
    if (neutral) throw new Error('No legacy resource fallback');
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

export class NativePlaceImagesRequester {
  constructor(
    private readonly dependencies: NativePrivateRequestDependencies & {readonly naverDirectEnrichmentEnabled?: boolean},
    private readonly imageOrigin: string | null,
  ) {}
  request(
    accessToken: string,
    ids: readonly string[],
    signal: AbortSignal,
    expectedEpoch: string | null = null,
  ): Promise<PlaceImagesWireResult> {
    return bounded(signal, async (boundedSignal) => {
      const neutral = this.dependencies.placeProfile === 'NAVER_V1';
      if (this.imageOrigin === null || neutral && this.dependencies.naverDirectEnrichmentEnabled !== true) return unavailable();
      const origin = validatePlaceImagesOrigin(this.imageOrigin),
        body = createPlaceImagesRequest(ids);
      const identity = nativeRequestIdentity(this.dependencies, accessToken);
      const target = identity.origin + PLACE_IMAGES_PATH;
      const response = await this.dependencies.fetch(target, {
        method: 'POST',
        body,
        cache: 'no-store',
        credentials: 'omit',
        redirect: 'error',
        signal: boundedSignal,
        headers: {
          ...identity.placeHeaders,
          Accept: 'application/json, application/problem+json',
          'Content-Type': 'application/json',
          Authorization: identity.authorization,
        },
      });
      return classify(response, target, ids, origin, boundedSignal, neutral, expectedEpoch);
    });
  }
}
