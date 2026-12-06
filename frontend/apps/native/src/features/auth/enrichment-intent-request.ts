import { enrichmentIntentContract } from '@pinpop/shared';
import { decodeAuthJson } from '@pinpop/shared/auth';
import { requestNaverImportJson } from './naver-bookmark-import-request';
import type { NativePrivateRequestDependencies } from './saved-place-library-ux-request/native-request-identity';

const { ENRICHMENT_INTENT_QUERY_PATH, deferredEnrichmentIntentQueryBody, enrichmentIntentRetryRequest, parseDeferredEnrichmentIntentQuery, parseEnrichmentIntentStatus } = enrichmentIntentContract;

export class NativeEnrichmentIntentRequester {
  constructor(private readonly dependencies: NativePrivateRequestDependencies) {}

  query(token: string, cardIds: readonly string[], signal: AbortSignal) {
    return requestNaverImportJson(this.dependencies, token, {
      path: ENRICHMENT_INTENT_QUERY_PATH,
      body: deferredEnrichmentIntentQueryBody(cardIds), bytes: 65_536, timeoutMs: 8_000,
    }, signal, (bytes) => parseDeferredEnrichmentIntentQuery(bytes, cardIds));
  }

  retry(token: string, cardId: string, generation: string, key: string, signal: AbortSignal) {
    const request = enrichmentIntentRetryRequest(cardId, generation, key);
    return requestNaverImportJson(this.dependencies, token, {
      path: request.path, body: request.body, key: request.headers['Idempotency-Key'],
      bytes: 8192, timeoutMs: 8_000,
    }, signal, (bytes) => parseEnrichmentIntentStatus(decodeAuthJson(bytes, 'success'), cardId));
  }
}
