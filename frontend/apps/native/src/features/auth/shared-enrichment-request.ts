import { parseSharedReviewEnrichmentResponse, parseSharedEnrichmentProblem, parseSharedRefreshReceipt,
  sharedQueryBody, sharedRefreshBody, sharedImageOrigin, sharedImagePath, SHARED_ENRICHMENT_LIMITS as LIMIT,
  type SharedEnrichmentProjection, type SharedReviewEnrichmentResponse, type SharedRefreshReceipt, type SharedPlaceImage } from '@pinpop/shared';
import { decodeAuthJson, parseAuthProblem } from '@pinpop/shared/auth';
import { NativeMyHomeRequester, readPrivateJsonBytes, type PrivateJsonResponse } from './my-home-request';
import { nativeRequestIdentity, type NativePrivateRequestDependencies } from './saved-place-library-ux-request/native-request-identity';
type Auth = Extract<PrivateJsonResponse, {kind: 'auth'}>;
export type SharedRequestResult<T> = {readonly kind: 'success'; readonly value: T}
  | {readonly kind: 'problem'; readonly problem: ReturnType<typeof parseSharedEnrichmentProblem>; readonly retryAfterMs?: number}
  | {readonly kind: 'transport'};
export class NativeSharedEnrichmentRequester {
  private readonly transport: NativeMyHomeRequester;
  constructor(private readonly dependencies: NativePrivateRequestDependencies) { this.transport = new NativeMyHomeRequester(dependencies); }
  private async json<T>(token: string, path: string, body: string, cap: number, signal: AbortSignal,
    parse: (bytes: Uint8Array, status: number) => T, reviewQuery = false): Promise<SharedRequestResult<T> | Auth> {
    try {
      sharedImageOrigin(this.dependencies.apiOrigin);
      const result = await this.transport.json(token, path, 'POST', body, signal, undefined, cap, false, true, LIMIT.requestMs, 'neutral-v2', reviewQuery ? 'shared-place-v2' : true);
      if (result.kind !== 'response') return result;
      return result.status === 200 || result.status === 202 ? {kind: 'success', value: parse(result.bytes, result.status)}
        : {kind: 'problem', problem: parseSharedEnrichmentProblem(result.bytes, result.status), ...(result.retryNotBefore === undefined ? {} : {retryAfterMs: Math.max(0, result.retryNotBefore - Date.now())})};
    } catch { return {kind: 'transport'}; }
  }
  query(token: string, cardIds: readonly string[], projection: SharedEnrichmentProjection, epoch: string, signal: AbortSignal) {
    return this.json<SharedReviewEnrichmentResponse>(token, '/api/v2/saved-place-card-enrichment/query', sharedQueryBody(cardIds, projection),
      projection === 'DETAIL' ? LIMIT.detail : LIMIT.summary, signal, (bytes, status) => {
        if (status !== 200) throw new Error('Invalid shared response');
        return parseSharedReviewEnrichmentResponse(bytes, cardIds, projection, this.dependencies.apiOrigin, epoch);
      }, true);
  }
  refresh(token: string, cardId: string, requestId: string, epoch: string, signal: AbortSignal) {
    // Reuse the strict card validator before constructing an authenticated path.
    sharedQueryBody([cardId], 'DETAIL');
    return this.json<SharedRefreshReceipt>(token, `/api/v2/saved-place-cards/${cardId}/enrichment-refresh`, sharedRefreshBody(requestId),
      LIMIT.problem, signal, (bytes, status) => parseSharedRefreshReceipt(bytes, status, cardId, requestId, epoch));
  }
  async image(token: string, cardId: string, image: SharedPlaceImage, external: AbortSignal): Promise<SharedRequestResult<string> | Auth> {
    const abort = new AbortController();
    let interrupt!: (value: SharedRequestResult<string>) => void;
    const stopped = new Promise<SharedRequestResult<string>>(resolve => {interrupt = resolve;});
    const stop = () => {abort.abort(); interrupt({kind: 'transport'});};
    const timer = setTimeout(stop, 5000);
    external.addEventListener('abort', stop, {once: true});
    try {
      const origin = sharedImageOrigin(this.dependencies.apiOrigin);
      const target = origin + sharedImagePath(cardId, image.id);
      if (image.url !== target || external.aborted) return {kind: 'transport'};
      const identity = nativeRequestIdentity(this.dependencies, token);
      const perform = async (): Promise<SharedRequestResult<string> | Auth> => {
        const response = await this.dependencies.fetch(target, {method: 'GET', signal: abort.signal, cache: 'no-store', credentials: 'omit', redirect: 'error',
          headers: {Authorization: identity.authorization, Accept: 'image/webp, application/problem+json', 'X-PinPop-Place-Contract': 'neutral-v2', 'X-PinPop-Enrichment-Contract': 'shared-place-v1'}});
        if (response.redirected || response.url !== '' && response.url !== target || response.headers.get('ETag') !== null || response.headers.get('Content-Range') !== null ||
          !response.headers.get('Cache-Control')?.split(',').some(v => v.trim().toLowerCase() === 'no-store')) return {kind: 'transport'};
        const bytes = await readPrivateJsonBytes(response, response.status === 200 ? LIMIT.imageBytes : LIMIT.problem);
        if (response.status !== 200) {
          try {return {kind: 'auth', problem: parseAuthProblem(decodeAuthJson(bytes, 'problem'), response.status), retryNotBeforeEpochMs: null};} catch { /* Separate shared problem schema. */ }
          const retry = response.headers.get('Retry-After');
          if (response.status === 429 && (retry === null || !/^[1-9][0-9]{0,4}$/.test(retry))) return {kind: 'transport'};
          return {kind: 'problem', problem: parseSharedEnrichmentProblem(bytes, response.status), ...(response.status === 429 ? {retryAfterMs: Number(retry) * 1000} : {})};
        }
        if (response.headers.get('Content-Type') !== 'image/webp' || bytes.length < 12 ||
          String.fromCharCode(...bytes.slice(0, 4)) !== 'RIFF' || String.fromCharCode(...bytes.slice(8, 12)) !== 'WEBP') return {kind: 'transport'};
        // A data URI is memory only: native Image never receives the authenticated URL or a cacheable network request.
        let binary = ''; for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
        return {kind: 'success', value: `data:image/webp;base64,${globalThis.btoa(binary)}`};
      };
      return await Promise.race([perform().catch(() => ({kind: 'transport'} as const)), stopped]);
    } catch {return {kind: 'transport'};}
    finally {clearTimeout(timer); external.removeEventListener('abort', stop); abort.abort();}
  }
}
