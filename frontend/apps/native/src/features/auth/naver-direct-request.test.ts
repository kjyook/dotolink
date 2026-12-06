import {describe, it, expect, vi} from 'vitest';
import {AuthenticatedNativeSavedPlaceCardDetailRequester} from './saved-place-card-detail-request';
import {parseNativeNaverDirectDetail} from './naver-direct-response';
import {NativePlaceImagesRequester} from './place-images-request';
import {naverRaw, naverBase, naverCardId as id, naverEpoch as epoch, naverResponse} from './naver-review-summary-fixtures';
import {imageTestValue, imageTestOrigin} from './place-images-test-fixtures';
const origin = 'https://api.pinpop.test', token = `pp_at_v1.${'A'.repeat(43)}`;
const path = `/api/v2/saved-place-cards/${id}`, target = `${origin}/api/v2/saved-place-card-details/${id}?includeMapSaved=true`;
function subject(body = JSON.stringify(naverRaw()), status = 200, headers: Record<string, string> = {}, enabled = true) {
  const fetch = vi.fn<typeof globalThis.fetch>(async () => naverResponse(body, target, status, headers));
  const requester = new AuthenticatedNativeSavedPlaceCardDetailRequester({apiOrigin: origin, fetch: fetch as typeof globalThis.fetch, placeProfile: 'NAVER_V1', naverDirectEnrichmentEnabled: enabled});
  return {fetch, run: () => requester.request(token, path, id, new AbortController().signal, epoch)};
}
describe('Native direct envelope at the existing authenticated boundary', () => {
  it('opts into v4 once and uses the current neutral-v2 identity', async () => {
    const s = subject(); expect(await s.run()).toMatchObject({kind: 'detail', naverDirect: {enrichment: {status: 'READY'}}});
    expect(s.fetch).toHaveBeenCalledOnce(); expect(s.fetch.mock.calls[0]![1]?.headers).toMatchObject({'X-PinPop-Place-Contract': 'neutral-v2', 'X-PinPop-Enrichment-Projection': 'naver-direct-v2'});
  });
  it('off keeps the basic v2 reader without a direct sidecar', async () => {
    const s = subject(JSON.stringify(naverBase()), 200, {}, false);
    expect(await s.run()).toMatchObject({result: {kind: 'DETAIL_RESPONSE'}}); expect(await s.run()).not.toHaveProperty('naverDirect');
    expect(s.fetch.mock.calls[0]![1]?.headers).toMatchObject({'X-PinPop-Enrichment-Projection': 'map-first-v2'});
  });
  for (const [status, code] of [[400, 'PLACE_CARD_QUERY_INVALID'], [409, 'PLACE_CONTRACT_REQUIRED'], [410, 'PLACE_DATA_EPOCH_EXPIRED'], [503, 'PLACE_CAPABILITY_UNAVAILABLE']] as const) it(`does not downgrade/retry ${status}`, async () => {
    const s = subject(JSON.stringify({type:'https://pinpop.example/problems/saved-place-card-query',title:'Saved place card query failed',status,code,retryable:false}),status);
    expect(await s.run()).toMatchObject({result:{kind:'DETAIL_REQUEST_FAILURE'},problem:{code}});expect(s.fetch).toHaveBeenCalledOnce();
  });
  for (const header of ([{'Content-Type':'text/html'}, {'Content-Type':'application/json; charset=latin1'}, {'Content-Length':'2097153'}, {'Content-Length':'01'}] as Record<string,string>[])) it(`rejects header ${JSON.stringify(header)}`,async()=>{
    const s=subject(JSON.stringify(naverRaw()),200,header);expect(await s.run()).toMatchObject({result:{kind:'DETAIL_REQUEST_FAILURE'}});expect(s.fetch).toHaveBeenCalledOnce();
  });
  it('rejects old nested v1, future wrapper, wrong public UUID and epoch',async()=>{
    const old=naverRaw();old.detail.schemaVersion='saved-place-detail.neutral.v1';
    const future=naverRaw();future.schemaVersion='saved-place-detail.neutral.v5';
    const bad=naverRaw();bad.detail.detail.place.placeId='00000000-0000-4000-8000-000000000001';
    const wrong=naverRaw();wrong.detail.detail.place.dataEpoch='00000000-0000-4000-8000-000000000001';
    for(const value of [old,future,bad,wrong]){const s=subject(JSON.stringify(value));expect(await s.run()).toMatchObject({result:{kind:'DETAIL_REQUEST_FAILURE'}});expect(s.fetch).toHaveBeenCalledOnce();}
  });
  for(const [route,cap] of [['saved-place-cards',262144],['saved-place-card-details',1048576]] as const) it(`preserves raw nested UTF8 ${route} cap/+1`,()=>{
    const nested=JSON.stringify(naverBase()),size=new TextEncoder().encode(nested).length;
    const body=(n:number)=>`{"schemaVersion":"saved-place-detail.neutral.v4","detail":${nested.slice(0,-1)}${' '.repeat(n-size)}},"enrichment":null,"freshness":null}`;
    expect(parseNativeNaverDirectDetail(new TextEncoder().encode(body(cap)),id,`/api/v2/${route}/${id}`,epoch).enrichment).toBeNull();
    expect(()=>parseNativeNaverDirectDetail(new TextEncoder().encode(body(cap+1)),id,`/api/v2/${route}/${id}`,epoch)).toThrow();
  });
  it('bounds actual outer and problem bytes, including underreported content length', async()=>{
    const body=JSON.stringify(naverRaw()), bytes=new TextEncoder().encode(body).length;
    const s=subject(body+' '.repeat(2097152-bytes),200,{'Content-Length':'1'});expect(await s.run()).toHaveProperty('naverDirect');
    expect(await subject(body+' '.repeat(2097153-bytes)).run()).toMatchObject({result:{kind:'DETAIL_REQUEST_FAILURE'}});
    const problem=JSON.stringify({type:'https://pinpop.example/problems/saved-place-card-query',title:'Saved place card query failed',status:409,code:'PLACE_CONTRACT_REQUIRED',retryable:false});
    expect(await subject(problem+' '.repeat(8192-problem.length),409).run()).toHaveProperty('problem');
    expect(await subject(problem+' '.repeat(8193-problem.length),409).run()).not.toHaveProperty('problem');
  });
  it('parses 0..3 neutral images once with own origin and exact header; legacy/future/wrong epoch fail',async()=>{
    for(const count of [0,1,2,3]) {
      const value={...imageTestValue([id],count?'READY':'EMPTY',count),schemaVersion:'pinpop-place-images.v2',dataEpoch:epoch};
      const fetch=vi.fn<typeof globalThis.fetch>(async url=>naverResponse(JSON.stringify(value),String(url)));
      const client=new NativePlaceImagesRequester({apiOrigin:origin,fetch: fetch as typeof globalThis.fetch,placeProfile:'NAVER_V1',naverDirectEnrichmentEnabled:true},imageTestOrigin);
      expect(await client.request(token,[id],new AbortController().signal,epoch)).toMatchObject({kind:'success',response:{items:[{images:expect.any(Array)}]}});
      expect(fetch.mock.calls[0]![1]?.headers).toMatchObject({'X-PinPop-Place-Contract':'neutral-v2'});
      for(const invalid of [{...value,schemaVersion:'pinpop-place-images.v1'}, {...value,schemaVersion:'pinpop-place-images.v3'}, {...value,dataEpoch:'00000000-0000-4000-8000-000000000001'}]) {
        fetch.mockImplementation(async url=>naverResponse(JSON.stringify(invalid),String(url)));
        expect(await client.request(token,[id],new AbortController().signal,epoch)).toEqual({kind:'unavailable'});
      }
    }
  });
});
