import {parseNaverPracticalDetails} from '../saved-place-card-query/practical-details';
import {parseNaverFieldSummaries} from '../saved-place-card-query/field-summaries';
import {parseNeutralSavedPlaceDetail,parseTikTokSavedPlaceDetail,parseSocialSavedPlaceDetail} from './neutral';
import {decodeNaverDirectJson,naverExact,naverInvalid,naverRootValueBytes,naverUuid,NaverDirectBodyBuffer} from '../saved-place-card-query/naver-wire';
import {parseNaverDirectEnrichment,parseNaverDirectFreshness} from '../saved-place-card-query/naver-direct';
export const NAVER_DIRECT_DETAIL_SCHEMA='saved-place-detail.neutral.v3' as const;
export const NAVER_DIRECT_DETAIL_SELECTOR='naver-direct-v1' as const;
export const NAVER_DIRECT_DETAIL_MAX_BYTES={outer:2097152,card:262144,detail:1048576,problem:8192} as const;
export type NaverDirectDetailPath='card'|'detail';
export function naverDirectDetailPath(path:string,cardId:string):NaverDirectDetailPath{
  const id=naverUuid(cardId);if(path===`/api/v2/saved-place-cards/${id}`)return 'card';if(path===`/api/v2/saved-place-card-details/${id}`)return 'detail';return naverInvalid();
}
/** Explicit opt-in. Existing consumer unions and old wire parsers remain unchanged. */
export function parseNaverDirectSavedPlaceDetail(input:Uint8Array|string,expectedId:string,path:string,expectedEpoch:string){
  return readNaverDirectDetail(input,expectedId,path,expectedEpoch,NAVER_DIRECT_DETAIL_SCHEMA,parseNeutralSavedPlaceDetail);
}
export function parseTikTokNaverDirectSavedPlaceDetail(input: Uint8Array | string, expectedId: string, path: string, expectedEpoch: string) {
  return readNaverDirectDetail(input,expectedId,path,expectedEpoch,"saved-place-detail-enriched.tiktok.v1",parseTikTokSavedPlaceDetail);
}

export function parseSocialNaverDirectSavedPlaceDetail(input: Uint8Array | string, expectedId: string, path: string, expectedEpoch: string) {
  return readNaverDirectDetail(input,expectedId,path,expectedEpoch,"saved-place-detail-enriched.social.v2",parseSocialSavedPlaceDetail);
}
function readNaverDirectDetail<Version extends string, Detail extends {detail: {place: {dataEpoch: string}}}>(
  input: Uint8Array|string, expectedId: string, path: string, expectedEpoch: string, version: Version,
  parseDetail: (value: unknown, expectedId: string) => Detail,
) {
  const kind=naverDirectDetailPath(path,expectedId),decoded=decodeNaverDirectJson(input,NAVER_DIRECT_DETAIL_MAX_BYTES.outer);
  const root=naverExact(decoded.value,['schemaVersion','detail','enrichment','freshness']);
  if(root.schemaVersion!==version||naverRootValueBytes(decoded.bytes,'detail')>NAVER_DIRECT_DETAIL_MAX_BYTES[kind])return naverInvalid();
  const detail=parseDetail(root.detail,expectedId);
  if(detail.detail.place.dataEpoch!==naverUuid(expectedEpoch))return naverInvalid();
  const enrichment=root.enrichment===null?null:parseNaverDirectEnrichment(root.enrichment);
  return {schemaVersion:version,detail,enrichment,freshness:parseNaverDirectFreshness(root.freshness,enrichment)};
}
export type LegacyNaverDirectSavedPlaceDetail=ReturnType<typeof parseNaverDirectSavedPlaceDetail>;
export function createNaverDirectDetailBodyBuffer(kind:'success'|'problem',contentLength?:string|null){return new NaverDirectBodyBuffer(kind==='success'?NAVER_DIRECT_DETAIL_MAX_BYTES.outer:NAVER_DIRECT_DETAIL_MAX_BYTES.problem,contentLength);}
const problems={PLACE_CARD_QUERY_INVALID:[400,false],PLACE_CARD_NOT_FOUND:[404,false],PLACE_CONTRACT_REQUIRED:[409,false],PLACE_DATA_EPOCH_EXPIRED:[410,false],PLACE_CAPABILITY_UNAVAILABLE:[503,false],PLACE_CARD_TEMPORARILY_UNAVAILABLE:[503,true]} as const;
export function parseNaverDirectDetailProblem(input:Uint8Array|string,status:number){
  const {value}=decodeNaverDirectJson(input,8192),r=naverExact(value,['type','title','status','code','retryable']);
  const code=r.code;if(typeof code!=='string'||!Object.hasOwn(problems,code))return naverInvalid();const rule=problems[code as keyof typeof problems];
  if(r.type!=='https://pinpop.example/problems/saved-place-card-query'||r.title!=='Saved place card query failed'||r.status!==status||rule[0]!==status||rule[1]!==r.retryable)return naverInvalid();
  return {type:r.type,title:r.title,status,code:code as keyof typeof problems,retryable:rule[1]};
}

export const NAVER_REVIEW_DETAIL_SCHEMA = 'saved-place-detail.neutral.v4' as const;
export const NAVER_REVIEW_DETAIL_SELECTOR = 'naver-direct-v2' as const;
export function parseNaverReviewSavedPlaceDetail(input: Uint8Array | string, expectedId: string, path: string, expectedEpoch: string) {
  return readNaverReviewDetail(input,expectedId,path,expectedEpoch,NAVER_REVIEW_DETAIL_SCHEMA,parseNeutralSavedPlaceDetail);
}
export function parseTikTokNaverReviewSavedPlaceDetail(input: Uint8Array | string, expectedId: string, path: string, expectedEpoch: string) {
  return readNaverReviewDetail(input,expectedId,path,expectedEpoch,"saved-place-detail-enriched.tiktok.v2",parseTikTokSavedPlaceDetail);
}

export function parseSocialNaverReviewSavedPlaceDetail(input: Uint8Array | string, expectedId: string, path: string, expectedEpoch: string) {
  return readNaverReviewDetail(input,expectedId,path,expectedEpoch,"saved-place-detail-enriched.social.v3",parseSocialSavedPlaceDetail);
}
function readNaverReviewDetail<Version extends string, Detail extends {detail: {place: {dataEpoch: string}}}>(
  input: Uint8Array|string, expectedId: string, path: string, expectedEpoch: string, version: Version,
  parseDetail: (value: unknown, expectedId: string) => Detail,
) {
  const kind = naverDirectDetailPath(path, expectedId), decoded = decodeNaverDirectJson(input, NAVER_DIRECT_DETAIL_MAX_BYTES.outer);
  const value = decoded.value;
  const hasSummaries = typeof value === 'object' && value !== null && Object.hasOwn(value, 'fieldSummaries');
  const hasDetails = typeof value === 'object' && value !== null && Object.hasOwn(value, 'practicalDetails');
  const root = naverExact(value, ['schemaVersion', 'detail', 'enrichment', 'freshness', ...(hasSummaries ? ['fieldSummaries'] : []), ...(hasDetails ? ['practicalDetails'] : [])]);
  if (root.schemaVersion !== version || naverRootValueBytes(decoded.bytes, 'detail') > NAVER_DIRECT_DETAIL_MAX_BYTES[kind]) return naverInvalid();
  const detail = parseDetail(root.detail, expectedId);
  if (detail.detail.place.dataEpoch !== naverUuid(expectedEpoch)) return naverInvalid();
  const enrichment = root.enrichment === null ? null : parseNaverDirectEnrichment(root.enrichment);
  return {schemaVersion: version, detail, enrichment, freshness: parseNaverDirectFreshness(root.freshness, enrichment),
    fieldSummaries: parseNaverFieldSummaries(root.fieldSummaries, enrichment), practicalDetails: parseNaverPracticalDetails(root.practicalDetails, enrichment)};
}
export type NaverReviewSavedPlaceDetail = ReturnType<typeof parseNaverReviewSavedPlaceDetail>;
export type NaverDirectSavedPlaceDetail = LegacyNaverDirectSavedPlaceDetail | NaverReviewSavedPlaceDetail;
export type AnyNaverDirectSavedPlaceDetail = NaverDirectSavedPlaceDetail;
