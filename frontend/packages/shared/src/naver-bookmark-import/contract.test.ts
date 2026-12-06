import {describe,it,expect} from 'vitest';
import {naverBookmarkUrl,naverImportPreviewBody,parseNaverImportPreview,parseNaverImportResolution,naverImportSaveBody,parseNaverImportSaveResult,naverImportBodyBuffer} from './index';
import {parseEnrichmentIntentStatus,parseEnrichmentIntentQuery,enrichmentIntentRetryRequest} from '../enrichment-intent';
import {parseNeutralSavedPlaceDetail} from '../saved-place-card-detail-client/neutral';
import {savedPlaceContractUtf8} from '../saved-place-visit/contract';
const id='10000000-0000-4000-8000-000000000001',second='20000000-0000-4000-8000-000000000001',at='2026-11-09T01:00:00Z',until='2026-11-09T01:30:00Z';
const bytes=(v:unknown)=>savedPlaceContractUtf8(JSON.stringify(v));
const item={itemId:id,position:0,name:'합성 카페',address:'서울특별시 중구 세종대로 1',eligibility:'IMPORTABLE',reason:null,itemToken:'fixture'};
const preview={schemaVersion:'naver-bookmark-import.v1',snapshotId:second,observedAt:at,expiresAt:until,listTitle:'합성 목록',reportedCount:1,collectedCount:1,completeness:'COMPLETE',selectionScope:'COMPLETE_LIST',reason:null,items:[item]};
const saveRequest={saveProof:'ppsp1.test.AAAAAAAAAAAAAAAA.'+'A'.repeat(24),selectedCandidateIds:['candidate'] as [string],identityChoices:[]};
const row={itemId:id,idempotencyKey:second,saveAuthorizationToken:'fixture',saveRequest};
const status={cardId:id,generation:'1',state:'FAILED',jobState:'FAILED',textStatus:'READY',imageStatus:'FAILED',reason:'PROVIDER_BLOCKED',expiresAt:until,nextCheckAt:null,retryAfter:null,canRetry:true,evaluatedAt:at};
describe('Naver import private wire',()=>{
 it('serializes plain links and pasted Naver share text without changing the input', () => {
   const url = 'https://naver.me/AbCd1234';
   for (const input of [url, `[네이버지도] 내카페 ${url}`, `\t[네이버지도]\r\n내카페\u00a0${url}\u3000`,
     `${'가'.repeat(2047 - url.length)} ${url}`]) {
     expect(JSON.parse(naverImportPreviewBody(input))).toEqual({ url: input });
   }
   expect(() => naverBookmarkUrl(`[네이버지도] 내카페 ${url}`)).toThrow();
 });
 it('rejects ambiguous links, malformed share text and unsupported URL candidates', () => {
   const url = 'https://naver.me/AbCd1234';
   for (const input of ['내카페', `title${url}`, `${url} ${url}`, `HTTP://example.com ${url}`,
     `${url}?q=1`, `${url}#x`, `${url}.`, '내카페 https://naver.me.example/AbCd1234',
     `\u0000 ${url}`, `\ud800 ${url}`, `${url}${' '.repeat(2049 - url.length)}`]) {
     expect(() => naverImportPreviewBody(input)).toThrow();
   }
 });
 it('accepts only observed raw share paths and preserves case-sensitive tokens',()=>{
  expect(naverBookmarkUrl('https://NAVER.ME/52aBVC4d')).toBe('https://NAVER.ME/52aBVC4d');expect(naverBookmarkUrl('https://map.naver.com:443/p/favorite/myPlace/folder/'+'a'.repeat(32))).toContain(':443');
  for(const url of ['http://naver.me/52aBVC4d','https://naver.me/52aBVC4d?q=1','https://naver.me/52aBVC4d#x','https://naver.me:444/52aBVC4d','https://user@naver.me/52aBVC4d','https://naver.me/%35%32aBVC4d','https://naver.me/short','https://map.naver.com/p/place/123','https://naver.me.evil/52aBVC4d'])expect(()=>naverBookmarkUrl(url)).toThrow();
 });
 it('keeps observed partial rows selectable but refuses changed or complete-forged coverage',()=>{
  expect(parseNaverImportPreview(bytes(preview)).items).toHaveLength(1);
  expect(parseNaverImportPreview(bytes({...preview,reportedCount:20,completeness:'PARTIAL',selectionScope:'OBSERVED_ROWS',reason:'FETCH_INCOMPLETE'})).selectionScope).toBe('OBSERVED_ROWS');
  for(const patch of [{reportedCount:2},{completeness:'PARTIAL'},{reason:'SOURCE_CHANGED',completeness:'PARTIAL'},{selectionScope:'NONE'},{reason:'SOURCE_CHANGED',completeness:'PARTIAL',selectionScope:'OBSERVED_ROWS'}])expect(()=>parseNaverImportPreview(bytes({...preview,...patch}))).toThrow();
  expect(parseNaverImportPreview(bytes({...preview,completeness:'PARTIAL',selectionScope:'NONE',reason:'SOURCE_CHANGED',items:[{...item,itemToken:null}]})).items[0]?.itemToken).toBeNull();
 });
 it('bounds 1000 rows, item ordering, duplicate IDs and UTF-8 without tolerating duplicate JSON keys',()=>{
  const items=Array.from({length:1000},(_,position)=>({...item,itemId:'10000000-0000-4000-8000-'+String(position+1).padStart(12,'0'),position}));
  expect(parseNaverImportPreview(bytes({...preview,items,collectedCount:1000,reportedCount:1000})).items).toHaveLength(1000);
  for(const patch of [{collectedCount:1001},{items:[{...item,position:1}]},{items:[item,{...item,position:1}],collectedCount:2,reportedCount:2},{items:[{...item,ownerId:id}]}])expect(()=>parseNaverImportPreview(bytes({...preview,...patch}))).toThrow();
  const malformed=savedPlaceContractUtf8(JSON.stringify(preview).replace('"collectedCount":1','"collectedCount":1,"collectedCount":1'));expect(()=>parseNaverImportPreview(malformed)).toThrow();
  expect(()=>parseNaverImportPreview(new Uint8Array([0xff]))).toThrow();
 });
 it('permits empty complete lists without inventing selectable rows',()=>{
  const p=parseNaverImportPreview(bytes({...preview,items:[],reportedCount:0,collectedCount:0}));expect(p.items).toEqual([]);
 });
 it('requires every READY authorization field and forbids saving fields on non-ready results',()=>{
  const ready={state:'READY',reason:null,saveRequest,saveAuthorizationToken:'fixture',dataEpoch:id,expiresAt:until};expect(parseNaverImportResolution(bytes(ready)).state).toBe('READY');
  for(const key of ['saveRequest','saveAuthorizationToken','dataEpoch','expiresAt']){const v={...ready} as Record<string,unknown>;delete v[key];expect(()=>parseNaverImportResolution(bytes(v))).toThrow();}
  expect(()=>parseNaverImportResolution(bytes({...ready,state:'NEEDS_CHECK'}))).toThrow();expect(parseNaverImportResolution(bytes({state:'NEEDS_CHECK',reason:'NO_UNIQUE_MATCH'})).state).toBe('NEEDS_CHECK');
 });
 it('preflights all rows, duplicate keys and 1..10 bounds before producing an immutable wire body',()=>{
  expect(JSON.parse(naverImportSaveBody([row])).rows[0]).toEqual(row);
  expect(()=>naverImportSaveBody([])).toThrow();expect(()=>naverImportSaveBody([row,row])).toThrow();expect(()=>naverImportSaveBody(Array.from({length:11},()=>row))).toThrow();
  expect(()=>naverImportSaveBody([{...row,saveAuthorizationToken:'A'.repeat(32769)}])).toThrow();expect(()=>naverImportSaveBody([{...row,idempotencyKey:'bad'}])).toThrow();
 });
 it('binds outcomes to request order and never presents unknown outcomes as saved cards',()=>{
  const response={schemaVersion:'naver-bookmark-save-batch.v1',rows:[{itemId:id,state:'UNKNOWN',reason:'UNAVAILABLE'}]};expect(parseNaverImportSaveResult(bytes(response),[id])[0]?.state).toBe('UNKNOWN');
  expect(()=>parseNaverImportSaveResult(bytes(response),[second])).toThrow();expect(()=>parseNaverImportSaveResult(bytes({...response,rows:[{...response.rows[0],cardId:id}]}),[id])).toThrow();
  expect(()=>parseNaverImportSaveResult(bytes({...response,rows:[{itemId:id,state:'SAVED'}]}),[id])).toThrow();
  const saved={itemId:id,state:'SAVED',cardId:id,placeId:second,revision:1,enrichment:status};expect(parseNaverImportSaveResult(bytes({...response,rows:[saved]}),[id])[0]?.state).toBe('SAVED');
  expect(()=>parseNaverImportSaveResult(bytes({...response,rows:[{...saved,enrichment:{...status,cardId:second}}]}),[id])).toThrow();
 });
 it('accepts both durable-null and historical finite expiry in embedded saved-card status',()=>{
  for(const expiresAt of [null,until]){
   const enrichment={...status,state:'WAITING',jobState:null,textStatus:null,imageStatus:null,reason:null,expiresAt,canRetry:false};
   const saved={itemId:id,state:'SAVED',cardId:id,placeId:second,revision:1,enrichment};
   expect(parseNaverImportSaveResult(bytes({schemaVersion:'naver-bookmark-save-batch.v1',rows:[saved]}),[id])[0]).toMatchObject({state:'SAVED',enrichment:{expiresAt}});
  }
 });
 it('keeps direct save proof opaque and accepts a bookmark-only saved card without enrichment',()=>{
  const directRequest={...saveRequest,selectedCandidateIds:[second] as [string]};
  const ready={state:'READY',reason:null,saveRequest:directRequest,saveAuthorizationToken:saveRequest.saveProof,dataEpoch:id,expiresAt:until};
  expect(parseNaverImportResolution(bytes(ready))).toEqual(ready);
  expect(JSON.parse(naverImportSaveBody([{...row,saveRequest:directRequest,saveAuthorizationToken:ready.saveAuthorizationToken}])).rows[0].saveRequest).toEqual(directRequest);
  const enrichment={cardId:id,generation:'0',state:'NOT_REQUESTED',jobState:null,textStatus:null,imageStatus:null,reason:null,
   expiresAt:null,nextCheckAt:null,retryAfter:null,canRetry:false,evaluatedAt:at};
  const saved={itemId:id,state:'SAVED',cardId:id,placeId:'30000000-0000-5000-8000-000000000001',revision:1,enrichment};
  expect(parseNaverImportSaveResult(bytes({schemaVersion:'naver-bookmark-save-batch.v1',rows:[saved]}),[id])[0]).toEqual(saved);
 });
 it('reads a Bookmark-only card with the existing strict detail parser',()=>{
  const place={
   cardId:id,placeId:'30000000-0000-5000-8000-000000000001',dataEpoch:second,origin:'NAVER',identityStatus:'CONFIRMED',
   rewardGroupId:second,visitAvailability:'LOCATION_UNVERIFIED',name:item.name,roadAddress:item.address,lotAddress:null,
   providerCategoryRaw:null,category:{name:null,groupCode:null,groupName:null},libraryCategory:'OTHER',displayCategoryLabel:'기타',
   categoryPolicyVersion:'saved-place-library-category.v2',location:null,coordinateKind:null,
   mapAction:{provider:'NAVER',mode:'SEARCH',url:'https://map.naver.com/p/search/'+encodeURIComponent(item.name+' '+item.address),provenance:'NAME_ADDRESS'},
   revision:1,identityScheme:'NAVER_LOCAL_PUBLIC_V1',
  };
  const detail={
   card:{id,relationship:'OWNED',storageState:'ACTIVE',savedAt:at,lastSavedAt:at,updatedAt:at,revision:1},place,
   sources:{count:1,hasMore:false,items:[{id:second,platform:'PINPOP_MAP',url:null,comparison:null}]},
   enrichment:{status:'NOT_AVAILABLE',reason:'ENRICHMENT_ABSENT'},placeEnrichment:null,mapFirstEnrichment:null,
  };
  expect(parseNeutralSavedPlaceDetail({
   schemaVersion:'saved-place-detail.neutral.v2',origin:'NAVER',detail,sourceInformation:null,
  },id).detail.place).toEqual(place);
 });
 it('bounds received bytes even when content-length is absent or lies',()=>{
  expect(()=>naverImportBodyBuffer('result','65537')).toThrow();const buffer=naverImportBodyBuffer('result','1');expect(()=>buffer.append(new Uint8Array(65537))).toThrow();expect(()=>buffer.finish()).toThrow();
 });
});
describe('private intent status contract',()=>{
 it('keeps ready text on image failure and blocks unknown retry',()=>{
  expect(parseEnrichmentIntentStatus(status).textStatus).toBe('READY');expect(()=>parseEnrichmentIntentStatus({...status,reason:'JOB_UNKNOWN',jobState:'UNKNOWN'})).toThrow();
  expect(parseEnrichmentIntentStatus({...status,reason:'JOB_UNKNOWN',jobState:'UNKNOWN',canRetry:false}).canRetry).toBe(false);
 });
 it('does not turn outages into NOT_REQUESTED and binds every returned card',()=>{
  expect(()=>parseEnrichmentIntentStatus({...status,state:'NOT_REQUESTED'})).toThrow();expect(()=>parseEnrichmentIntentStatus({...status,state:'WAITING'})).toThrow();
  expect(parseEnrichmentIntentQuery(bytes({schemaVersion:'enrichment-intent-status.v1',items:[status]}),[id])).toHaveLength(1);
  expect(()=>parseEnrichmentIntentQuery(bytes({schemaVersion:'enrichment-intent-status.v1',items:[status]}),[second])).toThrow();
 });
 it('uses decimal bigint generation and UUIDv4 retry identity without number truncation',()=>{
  expect(enrichmentIntentRetryRequest(id,'9223372036854775807',second).body).toBe('{"expectedGeneration":"9223372036854775807"}');
  for(const g of ['01','-1','9223372036854775808','1e3'])expect(()=>enrichmentIntentRetryRequest(id,g,second)).toThrow();
 });
});
