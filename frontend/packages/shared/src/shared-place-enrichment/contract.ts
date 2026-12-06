import {parseNaverPracticalDetails} from '../saved-place-card-query/practical-details';
import {parseNaverFieldSummaries} from '../saved-place-card-query/field-summaries';
import {type LegacySharedPlaceFacts, type LegacySharedEnrichmentItem, type LegacySharedEnrichmentResponse, SHARED_REVIEW_ENRICHMENT_SCHEMA, type SharedReviewEnrichmentResponse, type SharedReviewEnrichmentItem} from './types';
import {
  decodeNaverDirectJson, naverExact as exact, naverEnum as choice, naverUuid as uuid,
  naverSecond as second, naverInvalid as invalid, NaverDirectBodyBuffer,
} from '../saved-place-card-query/naver-wire';
import { parseNaverDirectEnrichment } from '../saved-place-card-query/naver-direct';
import { utf8ByteLength } from '../extraction/code-points';
import {
  SHARED_ENRICHMENT_SCHEMA, SHARED_ENRICHMENT_ALGORITHM, SHARED_ENRICHMENT_FRESHNESS_SECONDS, SHARED_ENRICHMENT_LIMITS as LIMIT,
  type SharedEnrichmentProjection, type SharedEnrichmentItem, type SharedEnrichmentResponse,
  type SharedPlaceFacts, type SharedPlaceImage, type SharedRefreshReceipt,
} from './types';

const cacheStates = ['NOT_COLLECTED', 'FRESH', 'STALE', 'REFRESHING', 'EMPTY', 'FAILED', 'SKIPPED'] as const;
const textStates = ['NOT_COLLECTED', 'PENDING', 'PROCESSING', 'RETRY_WAIT', 'READY', 'PARTIAL', 'EMPTY', 'FAILED', 'SKIPPED'] as const;
const imageStates = ['NOT_COLLECTED', 'PENDING', 'PROCESSING', 'READY', 'EMPTY', 'FAILED', 'SKIPPED'] as const;
const active = (status: string) => ['PENDING', 'PROCESSING', 'RETRY_WAIT'].includes(status);
const time = (value: unknown) => value === null ? null : second(value);
const nullableUuid = (value: unknown, version: 4 | 5) => value === null ? null : versionUuid(value, version);
export function versionUuid(value: unknown, version: 4 | 5): string {
  const id = uuid(value);
  return id[14] === String(version) && /^[89ab]$/u.test(id[19] ?? '') ? id : invalid();
}
export function sharedRevision(value: unknown): string {
  if (typeof value !== 'string' || !/^(?:0|[1-9][0-9]{0,18})$/u.test(value) || BigInt(value) > BigInt('9223372036854775807')) return invalid();
  return value;
}
export function sharedImageOrigin(value: string): string {
  if (utf8ByteLength(value) > LIMIT.originBytes) return invalid();
  // A canonical origin only: never accept credentials, paths, ports or an URL-normalization discrepancy.
  if (!/^https:\/\/(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/u.test(value)) return invalid();
  return value;
}
export function sharedImagePath(cardId: string, imageId: string): string {
  return `/api/v2/saved-place-cards/${uuid(cardId)}/enrichment/images/${uuid(imageId)}`;
}
export function sharedQueryBody(cardIds: readonly string[], projection: SharedEnrichmentProjection): string {
  choice(projection, ['SUMMARY', 'DETAIL']);
  if (cardIds.length < 1 || cardIds.length > (projection === 'DETAIL' ? 1 : LIMIT.cards)) return invalid();
  const ids = cardIds.map(uuid);
  if (new Set(ids).size !== ids.length) return invalid();
  const body = JSON.stringify({ cardIds: ids, projection });
  if (utf8ByteLength(body) > LIMIT.request) return invalid();
  return body;
}
export function sharedRefreshBody(requestId: string): string {
  return JSON.stringify({ requestId: versionUuid(requestId, 4) });
}
function image(value: unknown, cardId: string, order: number, origin: string, evaluatedAt: string): SharedPlaceImage {
  const row = exact(value, ['id', 'url', 'width', 'height', 'order', 'label', 'displayUntil']);
  const id = versionUuid(row.id, 4), displayUntil = time(row.displayUntil);
  if (row.url !== origin + sharedImagePath(cardId, id) || utf8ByteLength(String(row.url)) > LIMIT.urlBytes ||
      row.order !== order || row.label !== `장소 사진 ${order + 1}` || displayUntil !== null && displayUntil <= evaluatedAt) return invalid();
  const width = row.width, height = row.height;
  if (typeof width !== 'number' || typeof height !== 'number' || !Number.isInteger(width) || !Number.isInteger(height) ||
      Math.min(width, height) < 1 || Math.max(width, height) > 1280) return invalid();
  return { id, url: row.url as string, width, height, order, label: row.label as string, displayUntil };
}
function facts(value: unknown, evaluatedAt: string): LegacySharedPlaceFacts | null {
  if (value === null) return null;
  const row = exact(value, ['schemaVersion', 'graph', 'freshness']);
  if (row.schemaVersion !== 'pinpop-shared-place-facts.v1' || utf8ByteLength(JSON.stringify({ graph: row.graph, freshness: row.freshness })) > LIMIT.graph) return invalid();
  const graphRow = exact(row.graph, ['status', 'policyVersion', 'researchedAt', 'reason', 'fields', 'facts', 'citations', 'keywords', 'conflicts', 'warnings', 'description']);
  if (graphRow.policyVersion !== SHARED_ENRICHMENT_ALGORITHM || !['READY', 'PARTIAL'].includes(String(graphRow.status))) return invalid();
  const parsed = parseNaverDirectEnrichment({ ...graphRow, policyVersion: 'naver-direct-enrichment.v1' });
  const f=exact(row.freshness,['evaluatedAt','staleCitationIds']), at=second(f.evaluatedAt);
  if(!Array.isArray(f.staleCitationIds)||f.staleCitationIds.length>5)return invalid();
  const ids=f.staleCitationIds.map(uuid), expected=parsed.citations.filter(c=>Date.parse(at)-Date.parse(c.publishedAt??c.observedAt)>=SHARED_ENRICHMENT_FRESHNESS_SECONDS * 1000).map(c=>c.id);
  if(new Set(ids).size!==ids.length||parsed.researchedAt===null||at<parsed.researchedAt||JSON.stringify(ids)!==JSON.stringify(expected))return invalid();
  const freshness={evaluatedAt:at,staleCitationIds:ids};
  if (freshness === null || freshness.evaluatedAt !== evaluatedAt) return invalid();
  return { schemaVersion: 'pinpop-shared-place-facts.v1', graph: { ...parsed, policyVersion: SHARED_ENRICHMENT_ALGORITHM }, freshness };
}
const itemKeys = ['cardId', 'publicPlaceId', 'algorithmVersion', 'incarnationId', 'generation', 'publicationRevision', 'cacheState',
  'textStatus', 'imageStatus', 'textValidity', 'researchedAt', 'freshUntil', 'displayUntil', 'retryAfter', 'processingDeadline', 'images'];
function item(value: unknown, cardId: string, projection: SharedEnrichmentProjection, origin: string, evaluatedAt: string): LegacySharedEnrichmentItem {
  const row = exact(value, projection === 'DETAIL' ? [...itemKeys, 'enrichment'] : itemKeys);
  if (row.cardId !== cardId || row.algorithmVersion !== SHARED_ENRICHMENT_ALGORITHM) return invalid();
  const publicPlaceId = nullableUuid(row.publicPlaceId, 5), incarnationId = nullableUuid(row.incarnationId, 4);
  const generation = sharedRevision(row.generation), publicationRevision = sharedRevision(row.publicationRevision);
  const cacheState = choice(row.cacheState, cacheStates), textStatus = choice(row.textStatus, textStates), imageStatus = choice(row.imageStatus, imageStates);
  const researchedAt = time(row.researchedAt), freshUntil = time(row.freshUntil), displayUntil = time(row.displayUntil);
  const textValidity=row.textValidity===null?null:{displayUntil:time(exact(row.textValidity,['displayUntil']).displayUntil)};
  if(textValidity?.displayUntil!==null&&textValidity?.displayUntil!==undefined&&textValidity.displayUntil<=evaluatedAt)return invalid();
  const retryAfter = time(row.retryAfter), processingDeadline = time(row.processingDeadline);
  if (!Array.isArray(row.images) || row.images.length > LIMIT.images) return invalid();
  const images = row.images.map((entry, index) => image(entry, cardId, index, origin, evaluatedAt));
  if (new Set(images.map(entry => entry.id)).size !== images.length) return invalid();
  const enrichment = projection === 'DETAIL' ? facts(row.enrichment, evaluatedAt) : undefined;
  const running = active(textStatus) || active(imageStatus);
  if (running !== (cacheState === 'REFRESHING') || running !== (processingDeadline !== null) ||
      running && retryAfter !== null || retryAfter !== null && retryAfter <= evaluatedAt) return invalid();
  if (incarnationId === null && (generation !== '0' || publicationRevision !== '0' || running || images.length > 0 || researchedAt !== null || textValidity !== null)) return invalid();
  if (incarnationId !== null && publicPlaceId === null) return invalid();
  const visible=textValidity!==null||images.length>0;
  if((researchedAt!==null)!==visible||(freshUntil!==null)!==visible)return invalid();
  const finite=[textValidity?.displayUntil,...images.map(i=>i.displayUntil)].filter((v):v is string=>v!==null&&v!==undefined).sort();
  if(displayUntil!==(finite[0]??null))return invalid();
  const basisUntil=textValidity!==null?textValidity.displayUntil:images.map(i=>i.displayUntil).filter((v):v is string=>v!==null).sort()[0]??null;
  if(visible&&(researchedAt!>evaluatedAt||freshUntil!<=researchedAt!||Date.parse(freshUntil!)-Date.parse(researchedAt!)>SHARED_ENRICHMENT_FRESHNESS_SECONDS * 1000||basisUntil!==null&&freshUntil!>basisUntil))return invalid();
  if(projection==='DETAIL'&&(textValidity!==null)!==(enrichment!==null))return invalid();
  if(!visible&&(textStatus==='READY'||textStatus==='PARTIAL'||imageStatus==='READY'))return invalid();
  if(!running&&!visible){
    const expected=textStatus==='SKIPPED'&&imageStatus==='SKIPPED'?'SKIPPED':textStatus==='FAILED'||imageStatus==='FAILED'?'FAILED':textStatus==='EMPTY'&&['EMPTY','SKIPPED'].includes(imageStatus)?'EMPTY':textStatus==='SKIPPED'||imageStatus==='SKIPPED'?'SKIPPED':'NOT_COLLECTED';
    if(cacheState!==expected)return invalid();
  }
  if (cacheState === 'FRESH' && (!visible || freshUntil! <= evaluatedAt) ||
      cacheState === 'STALE' && (!visible || freshUntil! > evaluatedAt) ||
      ['EMPTY', 'FAILED', 'NOT_COLLECTED', 'SKIPPED'].includes(cacheState) && visible) return invalid();
  if (cacheState === 'NOT_COLLECTED' && (textStatus !== 'NOT_COLLECTED' || imageStatus !== 'NOT_COLLECTED')) return invalid();
  // Latest attempt may skip while a separately authorized previous publication remains visible.
  // Component absence in the authoritative projection, rather than attempt status alone, suppresses content.
  if (!visible && (images.length > 0 || enrichment != null)) return invalid();
  if (projection === 'DETAIL' && visible !== (enrichment != null || images.length > 0)) return invalid();
  const result = { cardId, publicPlaceId, algorithmVersion: SHARED_ENRICHMENT_ALGORITHM, incarnationId, generation, publicationRevision,
    cacheState, textStatus, imageStatus, textValidity, researchedAt, freshUntil, displayUntil, retryAfter, processingDeadline, images };
  return projection === 'DETAIL' ? { ...result, enrichment: enrichment ?? null } : result;
}
export function parseSharedEnrichmentResponse(input: Uint8Array | string, cardIds: readonly string[], projection: SharedEnrichmentProjection, origin: string, epoch: string): LegacySharedEnrichmentResponse {
  sharedQueryBody(cardIds, projection); sharedImageOrigin(origin); uuid(epoch);
  const decoded = decodeNaverDirectJson(input, projection === 'SUMMARY' ? LIMIT.summary : LIMIT.detail);
  const row = exact(decoded.value, ['schemaVersion', 'dataEpoch', 'projection', 'evaluatedAt', 'items']);
  if (row.schemaVersion !== SHARED_ENRICHMENT_SCHEMA || row.dataEpoch !== epoch || row.projection !== projection ||
      !Array.isArray(row.items) || row.items.length !== cardIds.length) return invalid();
  const evaluatedAt = second(row.evaluatedAt);
  return { schemaVersion: SHARED_ENRICHMENT_SCHEMA, dataEpoch: epoch, projection, evaluatedAt,
    items: row.items.map((entry, index) => item(entry, cardIds[index]!, projection, origin, evaluatedAt)) };
}
export function parseSharedRefreshReceipt(input: Uint8Array | string, status: number, cardId: string, requestId: string, epoch: string): SharedRefreshReceipt {
  const row = exact(decodeNaverDirectJson(input, LIMIT.problem).value, ['schemaVersion', 'dataEpoch', 'cardId', 'requestId', 'decision', 'reason', 'publicPlaceId', 'incarnationId', 'generation', 'publicationRevision', 'retryAfter']);
  if (row.schemaVersion !== 'pinpop-shared-place-refresh.v1' || row.cardId !== uuid(cardId) || row.requestId !== versionUuid(requestId, 4) || row.dataEpoch !== uuid(epoch)) return invalid();
  const decision = choice(row.decision, ['CACHE_HIT', 'COOLDOWN', 'SKIPPED', 'SCHEDULED', 'JOINED']);
  if (status !== (decision === 'SCHEDULED' || decision === 'JOINED' ? 202 : 200)) return invalid();
  const reason = decision === 'SKIPPED' ? choice(row.reason, ['NOT_ELIGIBLE', 'NEEDS_PLACE_RECONFIRMATION', 'CAPABILITY_UNAVAILABLE']) : row.reason === null ? null : invalid();
  const publicPlaceId = nullableUuid(row.publicPlaceId, 5), incarnationId = nullableUuid(row.incarnationId, 4);
  const generation = sharedRevision(row.generation), publicationRevision = sharedRevision(row.publicationRevision), retryAfter = time(row.retryAfter);
  if (incarnationId !== null && publicPlaceId === null || (decision === 'COOLDOWN') !== (retryAfter !== null) || incarnationId === null && (generation !== '0' || publicationRevision !== '0') ||
      ['SCHEDULED', 'JOINED', 'CACHE_HIT', 'COOLDOWN'].includes(decision) && (incarnationId === null || publicPlaceId === null)) return invalid();
  return { schemaVersion: 'pinpop-shared-place-refresh.v1', dataEpoch: epoch, cardId, requestId, decision, reason, publicPlaceId, incarnationId, generation, publicationRevision, retryAfter };
}
const problems = { INVALID_REQUEST: 400, NOT_AUTHENTICATED: 401, FORBIDDEN: 403, NOT_FOUND: 404, CONTRACT_REQUIRED: 409,
  REQUEST_CONFLICT: 409, CONTRACT_RETIRED: 410, DATA_EPOCH_CHANGED: 410, REQUEST_TOO_LARGE: 413, UNSUPPORTED_MEDIA_TYPE: 415,
  RATE_LIMITED: 429, UNAVAILABLE: 503 } as const;
export function parseSharedEnrichmentProblem(input: Uint8Array | string, status: number) {
  const row = exact(decodeNaverDirectJson(input, LIMIT.problem).value, ['type', 'title', 'status', 'code', 'retryable']);
  const code = choice(row.code, Object.keys(problems) as (keyof typeof problems)[]);
  if (row.type !== 'https://pinpop.example/problems/shared-place-enrichment' || row.title !== 'Shared place enrichment request failed' ||
      row.status !== status || problems[code] !== status || row.retryable !== (status === 429 || status === 503)) return invalid();
  return { code, status, retryable: status === 429 || status === 503 };
}
export function sharedEnrichmentBodyBuffer(kind: SharedEnrichmentProjection | 'problem', contentLength?: string | null) {
  return new NaverDirectBodyBuffer(kind === 'SUMMARY' ? LIMIT.summary : kind === 'DETAIL' ? LIMIT.detail : LIMIT.problem, contentLength);
}

/** Reuse the existing exact graph/epoch/freshness/image contract, then adopt optional summaries independently. */
export function parseSharedReviewEnrichmentResponse(input: Uint8Array | string, cardIds: readonly string[], projection: SharedEnrichmentProjection, origin: string, epoch: string): SharedReviewEnrichmentResponse {
  const decoded = decodeNaverDirectJson(input, projection === 'SUMMARY' ? LIMIT.summary : LIMIT.detail);
  const root = exact(decoded.value, ['schemaVersion', 'dataEpoch', 'projection', 'evaluatedAt', 'items']);
  if (root.schemaVersion !== SHARED_REVIEW_ENRICHMENT_SCHEMA || !Array.isArray(root.items)) return invalid();
  const optional: unknown[] = [], practical: unknown[] = [];
  const items = root.items.map((raw, index) => {
    if (projection !== 'DETAIL' || raw === null || typeof raw !== 'object' || Array.isArray(raw)) return raw;
    const item = raw as Record<string, unknown>;
    if (item.enrichment === null) return item;
    const enriched = item.enrichment;
    const present = enriched !== null && typeof enriched === 'object' && Object.hasOwn(enriched, 'fieldSummaries');
    const hasDetails = enriched !== null && typeof enriched === 'object' && Object.hasOwn(enriched, 'practicalDetails');
    const facts = exact(enriched, ['schemaVersion', 'graph', 'freshness', ...(present ? ['fieldSummaries'] : []), ...(hasDetails ? ['practicalDetails'] : [])]);
    if (facts.schemaVersion !== 'pinpop-shared-place-facts.v2') return invalid();
    optional[index] = facts.fieldSummaries; practical[index] = facts.practicalDetails;
    return {...item, enrichment: {schemaVersion: 'pinpop-shared-place-facts.v1', graph: facts.graph, freshness: facts.freshness}};
  });
  // The received bytes were bounded and decoded before constructing this compatibility view.
  const legacy = parseSharedEnrichmentResponse(JSON.stringify({...root, schemaVersion: SHARED_ENRICHMENT_SCHEMA, items}), cardIds, projection, origin, epoch);
  return {...legacy, schemaVersion: SHARED_REVIEW_ENRICHMENT_SCHEMA, items: legacy.items.map((item, index): SharedReviewEnrichmentItem => {
    if (item.enrichment == null) return item as SharedReviewEnrichmentItem;
    return {...item, enrichment: {...item.enrichment, schemaVersion: 'pinpop-shared-place-facts.v2',
      fieldSummaries: parseNaverFieldSummaries(optional[index], item.enrichment.graph), practicalDetails: parseNaverPracticalDetails(practical[index], item.enrichment.graph)}};
  })};
}
