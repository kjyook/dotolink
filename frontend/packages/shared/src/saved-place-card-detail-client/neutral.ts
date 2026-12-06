import {isYoutubePreviewUrl, parseCanonicalYoutubeVideoUrl} from '../extraction/youtube-url';
import {parseNeutralSavedPlaceCard, type NeutralSavedPlaceCard} from '../saved-place-card/neutral';
import {mapExact, mapUuid, mapTimestamp, mapNumber, mapCap, invalidMapPlace} from '../map-place-search/wire';
import {parseSavedPlaceSourceInformation, parseTikTokCompatibleSourceInformation, parseSocialSavedPlaceSourceInformation} from '../saved-place-card/source-information';
import {isTikTokPreviewUrl, parseCanonicalTikTokPostUrl} from '../extraction/tiktok-url';
import {parseCanonicalInstagramUrl} from '../extraction/url';
import {NEUTRAL_MATCHES, type NeutralMatch} from '../place-resolution/neutral';
import type {AnySavedPlaceCardDetailResponse, AnySavedPlaceCardDetailInput} from '../saved-place-card-query';
import {admitSavedPlaceCardDetailResponseIdentity} from './policy';
export {parseNeutralSavedPlaceCard, type NeutralSavedPlaceCard};
const integer = (value: unknown, min: number) => {const n = mapNumber(value, min, Number.MAX_SAFE_INTEGER); return Number.isSafeInteger(n) ? n : invalidMapPlace();};
const match = (value: unknown): NeutralMatch => typeof value === 'string' && NEUTRAL_MATCHES.includes(value as NeutralMatch) ? value as NeutralMatch : invalidMapPlace();
export function parseNeutralSavedPlaceDetail(value: unknown, expectedId: string) {
  return readDetail(value, expectedId, 'saved-place-detail.neutral.v2', parseLegacySource, parseSavedPlaceSourceInformation);
}

export function parseTikTokSavedPlaceDetail(value: unknown, expectedId: string) {
  return readDetail(value, expectedId, 'saved-place-detail.tiktok.v1', parseTikTokCompatibleSource,
    parseTikTokCompatibleSourceInformation);
}

export function parseSocialSavedPlaceDetail(value: unknown, expectedId: string) {
  return readDetail(value, expectedId, 'saved-place-detail.social.v2', parseSocialCompatibleSource,
    parseSocialSavedPlaceSourceInformation);
}

type Comparison = {sourceEntryId: string | null; regionMatch: NeutralMatch; floorUnitMatch: {floor: NeutralMatch; unit: NeutralMatch}};
const sourceFields = ['id', 'platform', 'url', 'comparison'] as const;
function parseComparison(value: unknown, platform: 'INSTAGRAM' | 'PINPOP_MAP' | 'TIKTOK' | 'YOUTUBE'): Comparison | null {
  if (value === null) return null;
  const row = mapExact(value, ['sourceEntryId', 'regionMatch', 'floorUnitMatch']);
  const parts = mapExact(row.floorUnitMatch, ['floor', 'unit']);
  const entry = row.sourceEntryId;
  if (platform === 'PINPOP_MAP' ? entry !== null
    : entry === null ? platform === 'INSTAGRAM' : typeof entry !== 'string' || !/^pc-(?:[1-9]|10)$/u.test(entry)) return invalidMapPlace();
  return {sourceEntryId: entry as string | null, regionMatch: match(row.regionMatch),
    floorUnitMatch: {floor: match(parts.floor), unit: match(parts.unit)}};
}

function parseLegacySource(value: unknown) {
  const row = mapExact(value, sourceFields);
  const platform = row.platform;
  if (platform !== 'INSTAGRAM' && platform !== 'PINPOP_MAP') return invalidMapPlace();
  if (platform === 'INSTAGRAM' ? typeof row.url !== 'string' || parseCanonicalInstagramUrl(row.url) === null
    : row.url !== null) return invalidMapPlace();
  return {id: mapUuid(row.id), platform, url: row.url as string | null, comparison: parseComparison(row.comparison, platform)};
}

function parseTikTokCompatibleSource(value: unknown) {
  if (typeof value !== 'object' || value === null || !('platform' in value) || value.platform !== 'TIKTOK') {
    return parseLegacySource(value);
  }
  const row = mapExact(value, [...sourceFields, 'contentType', 'previewUrl']);
  const post = typeof row.url === 'string' ? parseCanonicalTikTokPostUrl(row.url) : null;
  if (post === null || (row.contentType !== 'PHOTO' && (row.contentType !== 'VIDEO' || post.route !== 'video'))
    || (row.previewUrl !== null && !isTikTokPreviewUrl(row.previewUrl))) return invalidMapPlace();
  return {id: mapUuid(row.id), platform: 'TIKTOK' as const, url: post.normalizedUrl,
    comparison: parseComparison(row.comparison, 'TIKTOK'), contentType: row.contentType, previewUrl: row.previewUrl};
}

function parseSocialCompatibleSource(value: unknown) {
  if (typeof value !== 'object' || value === null || !('platform' in value) || value.platform !== 'YOUTUBE') {
    return parseTikTokCompatibleSource(value);
  }
  const row = mapExact(value, [...sourceFields, 'contentType', 'previewUrl']);
  const video = typeof row.url === 'string' ? parseCanonicalYoutubeVideoUrl(row.url) : null;
  if (video === null || row.contentType !== 'VIDEO'
      || (row.previewUrl !== null && !isYoutubePreviewUrl(row.previewUrl, video.videoId))) return invalidMapPlace();
  return {id: mapUuid(row.id), platform: 'YOUTUBE' as const, url: video.canonicalUrl,
    comparison: parseComparison(row.comparison, 'YOUTUBE'), contentType: 'VIDEO' as const, previewUrl: row.previewUrl};
}

function readDetail<Version extends string, Source extends {id: string}>(
  value: unknown,
  expectedId: string,
  version: Version,
  parseSource: (value: unknown) => Source,
  parseInformation: typeof parseSavedPlaceSourceInformation,
) {
  mapCap(value, 1048576); const root = mapExact(value, ['schemaVersion', 'origin', 'detail', 'sourceInformation']);
  if (root.schemaVersion !== version || root.origin !== 'NAVER') return invalidMapPlace();
  const d = mapExact(root.detail, ['card', 'place', 'sources', 'enrichment', 'placeEnrichment', 'mapFirstEnrichment']);
  const c = mapExact(d.card, ['id', 'relationship', 'storageState', 'savedAt', 'lastSavedAt', 'updatedAt', 'revision']);
  const place = parseNeutralSavedPlaceCard(d.place), id = mapUuid(c.id);
  if (id !== mapUuid(expectedId) || place.cardId !== id || c.relationship !== 'OWNED' || c.storageState !== 'ACTIVE' || c.revision !== place.revision) return invalidMapPlace();
  const card = {id, relationship: 'OWNED' as const, storageState: 'ACTIVE' as const, savedAt: mapTimestamp(c.savedAt), lastSavedAt: mapTimestamp(c.lastSavedAt), updatedAt: mapTimestamp(c.updatedAt), revision: integer(c.revision, 1)};
  if (card.lastSavedAt < card.savedAt || card.updatedAt < card.savedAt) return invalidMapPlace();
  const e = mapExact(d.enrichment, ['status', 'reason']);
  if (e.status !== 'NOT_AVAILABLE' || e.reason !== 'ENRICHMENT_ABSENT' || d.placeEnrichment !== null || d.mapFirstEnrichment !== null) return invalidMapPlace();
  const s = mapExact(d.sources, ['count', 'hasMore', 'items']); const count = integer(s.count, 1);
  if (!Array.isArray(s.items) || s.items.length < 1 || s.items.length > 20 || s.items.length > count || s.hasMore !== (count > s.items.length)) return invalidMapPlace();
  const items = s.items.map(parseSource);
  if (new Set(items.map(item => item.id)).size !== items.length) return invalidMapPlace();
  return {schemaVersion: version, origin: 'NAVER' as const, detail: {card, place, sources: {count, hasMore: s.hasMore as boolean, items},
    enrichment: {status: 'NOT_AVAILABLE' as const, reason: 'ENRICHMENT_ABSENT' as const}, placeEnrichment: null, mapFirstEnrichment: null}, sourceInformation: parseInformation(root.sourceInformation)};
}
export type SocialSavedPlaceDetail = ReturnType<typeof parseSocialSavedPlaceDetail>;
export type TikTokSavedPlaceDetail = ReturnType<typeof parseTikTokSavedPlaceDetail>;
export type NeutralSavedPlaceDetail = ReturnType<typeof parseNeutralSavedPlaceDetail>;
export type ClientSavedPlaceDetailResponse = AnySavedPlaceCardDetailResponse | NeutralSavedPlaceDetail;
export type ClientSavedPlaceDetailInput = AnySavedPlaceCardDetailInput | Readonly<{kind: 'DETAIL_RESPONSE'; response: NeutralSavedPlaceDetail}>;
export function admitClientDetailIdentity(response: ClientSavedPlaceDetailResponse, expectedId: string): ClientSavedPlaceDetailInput {
  if (response.schemaVersion !== 'saved-place-detail.neutral.v2') return admitSavedPlaceCardDetailResponseIdentity(response, expectedId);
  try {return {kind: 'DETAIL_RESPONSE', response: parseNeutralSavedPlaceDetail(response, expectedId)};} catch {return {kind: 'DETAIL_REQUEST_FAILURE', failure: {kind: 'INVALID_RESPONSE', retryable: false}};}
}

export function parseNeutralDetailProblem(value: unknown, status: number) {
  const r = mapExact(value, ['type', 'title', 'status', 'code', 'retryable']);
  const code = r.code;
  if (code !== 'PLACE_CONTRACT_REQUIRED' && code !== 'PLACE_DATA_EPOCH_EXPIRED' && code !== 'PLACE_CAPABILITY_UNAVAILABLE') return invalidMapPlace();
  const expected = code === 'PLACE_CONTRACT_REQUIRED' ? 409 : code === 'PLACE_DATA_EPOCH_EXPIRED' ? 410 : 503;
  if (r.type !== 'https://pinpop.example/problems/saved-place-card-query' || r.title !== 'Saved place card query failed' || r.status !== status || status !== expected || r.retryable !== false) return invalidMapPlace();
  return {type: r.type, title: r.title, code, status: expected, retryable: false as const};
}
