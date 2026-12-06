export const SHARED_ENRICHMENT_FRESHNESS_SECONDS = 7776000;
export const SHARED_ENRICHMENT_SCHEMA = 'pinpop-shared-place-enrichment.v1' as const;
export const SHARED_ENRICHMENT_ALGORITHM = 'shared-place-enrichment.v1' as const;
export const SHARED_ENRICHMENT_HEADER = 'X-PinPop-Enrichment-Contract' as const;
export const SHARED_ENRICHMENT_SELECTOR = 'shared-place-v1' as const;
export const SHARED_ENRICHMENT_QUERY_PATH = '/api/v2/saved-place-card-enrichment/query' as const;
export const SHARED_ENRICHMENT_LIMITS = Object.freeze({
  request: 4096, summary: 131072, detail: 1048576, graph: 524288, problem: 8192,
  cards: 50, images: 3, imageBytes: 1048576, originBytes: 128, urlBytes: 256,
  requestMs: 8000, cycleMs: 330000, dispatches: 42, concurrency: 2, revalidateMs: 60000,
});
export type SharedEnrichmentProjection = 'SUMMARY' | 'DETAIL';
export type SharedCacheState = 'NOT_COLLECTED' | 'FRESH' | 'STALE' | 'REFRESHING' | 'EMPTY' | 'FAILED' | 'SKIPPED';
export type SharedTextStatus = 'NOT_COLLECTED' | 'PENDING' | 'PROCESSING' | 'RETRY_WAIT' | 'READY' | 'PARTIAL' | 'EMPTY' | 'FAILED' | 'SKIPPED';
export type SharedImageStatus = Exclude<SharedTextStatus, 'RETRY_WAIT' | 'PARTIAL'>;
export type SharedPlaceImage = Readonly<{
  id: string; url: string; width: number; height: number; order: number; label: string; displayUntil: string | null;
}>;
export type LegacySharedPlaceFacts = Readonly<{
  schemaVersion: 'pinpop-shared-place-facts.v1';
  graph: Omit<import('../saved-place-card-query/naver-direct').NaverDirectEnrichment, 'policyVersion'> &
    Readonly<{ policyVersion: typeof SHARED_ENRICHMENT_ALGORITHM }>;
  freshness: import('../saved-place-card-query/naver-direct').NaverDirectFreshness;
}>;
export type SharedEnrichmentItem = Readonly<{
  cardId: string; publicPlaceId: string | null; algorithmVersion: typeof SHARED_ENRICHMENT_ALGORITHM;
  incarnationId: string | null; generation: string; publicationRevision: string; cacheState: SharedCacheState;
  textStatus: SharedTextStatus; imageStatus: SharedImageStatus;
  textValidity: Readonly<{displayUntil: string | null}> | null;
  researchedAt: string | null; freshUntil: string | null; displayUntil: string | null;
  retryAfter: string | null; processingDeadline: string | null; images: readonly SharedPlaceImage[];
  enrichment?: SharedPlaceFacts | null;
}>;
export type SharedEnrichmentResponse = Readonly<{
  schemaVersion: typeof SHARED_ENRICHMENT_SCHEMA | typeof SHARED_REVIEW_ENRICHMENT_SCHEMA; dataEpoch: string; projection: SharedEnrichmentProjection;
  evaluatedAt: string; items: readonly SharedEnrichmentItem[];
}>;
export type SharedRefreshDecision = 'CACHE_HIT' | 'COOLDOWN' | 'SKIPPED' | 'SCHEDULED' | 'JOINED';
export type SharedRefreshReceipt = Readonly<{
  schemaVersion: 'pinpop-shared-place-refresh.v1'; dataEpoch: string; cardId: string; requestId: string;
  decision: SharedRefreshDecision; reason: 'NOT_ELIGIBLE' | 'NEEDS_PLACE_RECONFIRMATION' | 'CAPABILITY_UNAVAILABLE' | null;
  publicPlaceId: string | null; incarnationId: string | null; generation: string; publicationRevision: string; retryAfter: string | null;
}>;

export const SHARED_REVIEW_ENRICHMENT_SCHEMA = 'pinpop-shared-place-enrichment.v2' as const;
export const SHARED_REVIEW_ENRICHMENT_SELECTOR = 'shared-place-v2' as const;
export type SharedReviewPlaceFacts = Omit<LegacySharedPlaceFacts, 'schemaVersion'> & Readonly<{
  schemaVersion: 'pinpop-shared-place-facts.v2';
  fieldSummaries: import('../saved-place-card-query/field-summaries').NaverFieldSummaries;
  practicalDetails?: import('../saved-place-card-query/practical-details').NaverPracticalDetails;
}>;
export type SharedReviewEnrichmentItem = Omit<SharedEnrichmentItem, 'enrichment'> & Readonly<{enrichment?: SharedReviewPlaceFacts | null}>;
export type SharedReviewEnrichmentResponse = Omit<SharedEnrichmentResponse, 'schemaVersion' | 'items'> & Readonly<{
  schemaVersion: typeof SHARED_REVIEW_ENRICHMENT_SCHEMA; items: readonly SharedReviewEnrichmentItem[];
}>;
export type SharedPlaceFacts = LegacySharedPlaceFacts | SharedReviewPlaceFacts;
export type LegacySharedEnrichmentItem = Omit<SharedEnrichmentItem, 'enrichment'> & Readonly<{enrichment?: LegacySharedPlaceFacts | null}>;
export type LegacySharedEnrichmentResponse = Omit<SharedEnrichmentResponse, 'schemaVersion' | 'items'> & Readonly<{
  schemaVersion: typeof SHARED_ENRICHMENT_SCHEMA; items: readonly LegacySharedEnrichmentItem[];
}>;
export type AnySharedEnrichmentItem = SharedEnrichmentItem;
export type AnySharedEnrichmentResponse = SharedEnrichmentResponse;
