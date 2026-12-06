import {mapExact as exact,mapUuid as uuid,mapText as text,mapTimestamp as timestamp,mapCap,mapBytes,invalidMapPlace as invalid} from '../map-place-search/wire';
import {naverEnum as choice,NaverDirectBodyBuffer} from '../saved-place-card-query/naver-wire';
import {neutralUuidV4} from '../place-resolution/neutral';
import {parseNeutralMapSaveRequest,type NeutralMapSaveRequest} from '../saved-place-card-client/neutral';
import {parseEnrichmentIntentStatus,type EnrichmentIntentStatus} from '../enrichment-intent';
import { isWellFormedUnicode, utf8ByteLength } from '../extraction/code-points';
export const NAVER_IMPORT_PATHS=Object.freeze({preview:'/api/v3/naver-bookmark-imports/preview',resolve:'/api/v3/naver-bookmark-imports/resolve',save:'/api/v3/naver-bookmark-imports/save-batches'});
export const NAVER_IMPORT_LIMITS=Object.freeze({items:1000,batch:10,preview:16_777_216,resolution:196_608,request:2_097_152,result:65_536,itemToken:32768});
const ITEM_REASONS=['UNAVAILABLE','ADDRESS_ONLY','FIELD_UNVERIFIED','MISMATCHED','NO_UNIQUE_MATCH'] as const;
const integer=(v:unknown,min:number,max:number):number=>typeof v==='number'&&Number.isSafeInteger(v)&&v>=min&&v<=max?v:invalid();
/** Exact raw URL grammar. This is an input check; server DNS/redirect validation remains authoritative. */
export function naverBookmarkUrl(value:unknown):string{
  const url=text(value,8192);if(url.length>2048)return invalid();
  const m=/^https:\/\/([^/?#]+)(\/[^?#]*)$/u.exec(url);if(!m)return invalid();
  const host=m[1]!.toLowerCase().replace(/:443$/u,'');const path=m[2]!;
  if(!(host==='naver.me'&&/^\/[A-Za-z0-9]{8}$/u.test(path)||host==='map.naver.com'&&/^\/p\/favorite\/myPlace\/folder\/[0-9a-f]{32}$/u.test(path)||host==='pages.map.naver.com'&&/^\/save-pages\/pc\/detail-list\/[0-9a-f]{32}$/u.test(path)))return invalid();
  return url;
}
const SHARE_SEPARATOR = /[ \t\n\r\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]/u;
const SHARE_CONTROL = /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f]/u;

/** Validates the pasted text while leaving server-side URL extraction authoritative. */
export function naverBookmarkPreviewInput(value: unknown): string {
  if (typeof value !== 'string' || value.length > 2048 || !isWellFormedUnicode(value) || SHARE_CONTROL.test(value)
      || utf8ByteLength(value) > 8192) return invalid();

  const [scheme, extra] = value.matchAll(/https?:\/\//gi);
  if (!scheme || extra) return invalid();
  const start = scheme.index;
  if (start > 0 && !SHARE_SEPARATOR.test(value.charAt(start - 1))) return invalid();
  const candidate = value.slice(start);
  const separator = candidate.search(SHARE_SEPARATOR);
  naverBookmarkUrl(separator === -1 ? candidate : candidate.slice(0, separator));
  return value;
}

export const naverImportPreviewBody = (url: string) => JSON.stringify({ url: naverBookmarkPreviewInput(url) });
export const naverImportResolveBody=(itemToken:string)=>JSON.stringify({itemToken:text(itemToken,32768)});
export function parseNaverImportPreview(bytes:Uint8Array){
  const r=exact(mapBytes(bytes,NAVER_IMPORT_LIMITS.preview),['schemaVersion','snapshotId','observedAt','expiresAt','listTitle','reportedCount','collectedCount','completeness','selectionScope','reason','items']);
  if(r.schemaVersion!=='naver-bookmark-import.v1')return invalid();
  const snapshotId=uuid(r.snapshotId),observedAt=timestamp(r.observedAt),expiresAt=timestamp(r.expiresAt),listTitle=r.listTitle===null?null:text(r.listTitle,1024);
  const reportedCount=r.reportedCount===null?null:integer(r.reportedCount,0,1000),collectedCount=integer(r.collectedCount,0,1000);
  const completeness=choice(r.completeness,['COMPLETE','PARTIAL']),selectionScope=choice(r.selectionScope,['COMPLETE_LIST','OBSERVED_ROWS','NONE']);
  const reason=r.reason===null?null:choice(r.reason,['SOURCE_CHANGED','COUNT_MISMATCH','FETCH_INCOMPLETE','COUNT_UNVERIFIED']);
  if(!Array.isArray(r.items)||r.items.length!==collectedCount||Date.parse(expiresAt)<=Date.parse(observedAt)||Date.parse(expiresAt)-Date.parse(observedAt)>1800000)return invalid();
  if(completeness==='COMPLETE'&&(reason!==null||reportedCount!==collectedCount)||completeness==='PARTIAL'&&reason===null||selectionScope==='COMPLETE_LIST'&&completeness!=='COMPLETE'||selectionScope==='OBSERVED_ROWS'&&completeness!=='PARTIAL'||reason==='SOURCE_CHANGED'&&selectionScope!=='NONE')return invalid();
  const items=r.items.map((v,position)=>{
    const i=exact(v,['itemId','position','name','address','eligibility','reason','itemToken']);if(i.position!==position)return invalid();
    const itemId=uuid(i.itemId),name=text(i.name,1024),address=i.address===null?null:text(i.address,4096),eligibility=choice(i.eligibility,['IMPORTABLE','UNAVAILABLE','ADDRESS_ONLY','NEEDS_CHECK']);
    const itemReason=i.reason===null?null:choice(i.reason,ITEM_REASONS),itemToken=i.itemToken===null?null:text(i.itemToken,32768);
    if((itemToken!==null)!==(selectionScope!=='NONE'&&eligibility==='IMPORTABLE')||eligibility==='IMPORTABLE'&&(address===null||itemReason!==null))return invalid();
    return {itemId,position,name,address,eligibility,reason:itemReason,itemToken};
  });
  if(new Set(items.map(i=>i.itemId)).size!==items.length)return invalid();
  return {schemaVersion:'naver-bookmark-import.v1' as const,snapshotId,observedAt,expiresAt,listTitle,reportedCount,collectedCount,completeness,selectionScope,reason,items};
}
export type NaverImportPreview=ReturnType<typeof parseNaverImportPreview>;
export type NaverImportItem=NaverImportPreview['items'][number];
export type NaverImportResolution={state:'READY';reason:null;saveRequest:NeutralMapSaveRequest;saveAuthorizationToken:string;dataEpoch:string;expiresAt:string}|{state:'NEEDS_CHECK'|'UNAVAILABLE';reason:typeof ITEM_REASONS[number]|null};
export function parseNaverImportResolution(bytes:Uint8Array):NaverImportResolution{
  const value=mapBytes(bytes,NAVER_IMPORT_LIMITS.resolution);if(value===null||typeof value!=='object'||Array.isArray(value))return invalid();
  const ready=(value as Record<string,unknown>).state==='READY';const r=exact(value,ready?['state','reason','saveRequest','saveAuthorizationToken','dataEpoch','expiresAt']:['state','reason']);
  if(ready){if(r.reason!==null)return invalid();return {state:'READY',reason:null,saveRequest:parseNeutralMapSaveRequest(r.saveRequest),saveAuthorizationToken:text(r.saveAuthorizationToken,32768),dataEpoch:uuid(r.dataEpoch),expiresAt:timestamp(r.expiresAt)};}
  return {state:choice(r.state,['NEEDS_CHECK','UNAVAILABLE']),reason:r.reason===null?null:choice(r.reason,ITEM_REASONS)};
}
export type NaverImportSaveRow=Readonly<{itemId:string;idempotencyKey:string;saveAuthorizationToken:string;saveRequest:NeutralMapSaveRequest}>;
export function naverImportSaveBody(rows:readonly NaverImportSaveRow[]):string{
  if(rows.length<1||rows.length>10)return invalid();
  const validated=rows.map(v=>{const r=exact(v,['itemId','idempotencyKey','saveAuthorizationToken','saveRequest']);return {itemId:uuid(r.itemId),idempotencyKey:neutralUuidV4(r.idempotencyKey),saveAuthorizationToken:text(r.saveAuthorizationToken,32768),saveRequest:parseNeutralMapSaveRequest(r.saveRequest)};});
  if(new Set(validated.map(r=>r.itemId)).size!==rows.length||new Set(validated.map(r=>r.idempotencyKey)).size!==rows.length)return invalid();
  const body={schemaVersion:'naver-bookmark-save-batch.v1',rows:validated};mapCap(body,NAVER_IMPORT_LIMITS.request);return JSON.stringify(body);
}
export const SAVE_REASONS=['REQUEST_INVALID','IDEMPOTENCY_CONFLICT','SOURCE_INFORMATION_CHANGED','IDENTITY_SELECTION_CHANGED','IDENTITY_CONFLICT','PLACE_DATA_EPOCH_EXPIRED','PLACE_CAPABILITY_UNAVAILABLE','PROOF_INVALID','PROOF_EXPIRED','CATEGORY_POLICY_CHANGED','PAYLOAD_TOO_LARGE','TOKEN_INVALID','SNAPSHOT_EXPIRED','IMPORT_ACCESS_DENIED','EPOCH_CHANGED','DEADLINE_EXCEEDED','UNAVAILABLE'] as const;
export type NaverImportSaveResult={itemId:string;state:'SAVED'|'ALREADY_SAVED';cardId:string;placeId:string;revision:number;enrichment?:EnrichmentIntentStatus}|{itemId:string;state:'REJECTED'|'NOT_ATTEMPTED'|'UNKNOWN';reason:typeof SAVE_REASONS[number]};
export function parseNaverImportSaveResult(bytes:Uint8Array,expectedIds:readonly string[]):NaverImportSaveResult[]{
  if(expectedIds.length<1||expectedIds.length>10||new Set(expectedIds).size!==expectedIds.length)return invalid();expectedIds.forEach(uuid);
  const r=exact(mapBytes(bytes,NAVER_IMPORT_LIMITS.result),['schemaVersion','rows']);if(r.schemaVersion!=='naver-bookmark-save-batch.v1'||!Array.isArray(r.rows)||r.rows.length!==expectedIds.length)return invalid();
  return r.rows.map((value,index)=>{
    if(value===null||typeof value!=='object'||Array.isArray(value))return invalid();const raw=value as Record<string,unknown>,saved=raw.state==='SAVED'||raw.state==='ALREADY_SAVED';
    const i=exact(raw,saved?['itemId','state','cardId','placeId','revision',...(Object.hasOwn(raw,'enrichment')?['enrichment']:[])]:['itemId','state','reason']);
    const itemId=uuid(i.itemId);if(itemId!==expectedIds[index])return invalid();
    if(saved){const cardId=uuid(i.cardId);return {itemId,state:choice(i.state,['SAVED','ALREADY_SAVED']),cardId,placeId:uuid(i.placeId),revision:integer(i.revision,1,Number.MAX_SAFE_INTEGER),...(Object.hasOwn(i,'enrichment')?{enrichment:parseEnrichmentIntentStatus(i.enrichment,cardId)}:{})};}
    return {itemId,state:choice(i.state,['REJECTED','NOT_ATTEMPTED','UNKNOWN']),reason:choice(i.reason,SAVE_REASONS)};
  });
}
export function naverImportBodyBuffer(kind:'preview'|'resolution'|'result',contentLength?:string|null){return new NaverDirectBodyBuffer(NAVER_IMPORT_LIMITS[kind],contentLength);}
