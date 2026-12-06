import {describe,it,expect} from 'vitest';
import {neutralDetailFixture} from './neutral-detail.test-fixtures';
import {parseNaverDirectSavedPlaceDetail,parseNaverDirectDetailProblem} from './naver-direct';
import {encodeNaverDirectJsonText} from '../saved-place-card-query/naver-wire';
import graph from '../saved-place-card-query/fixtures/naver-direct-result-cases.json';
const detail=neutralDetailFixture(),id=detail.detail.card.id,epoch=detail.detail.place.dataEpoch;
const path=(kind:'card'|'detail')=>`/api/v2/${kind==='card'?'saved-place-cards':'saved-place-card-details'}/${id}`;
const wrapper=(nested:string,extra='')=>`{"schemaVersion":"saved-place-detail.neutral.v3","detail":${nested},"enrichment":null,"freshness":null}${extra}`;
const nested=(bytes:number)=>{const json=JSON.stringify(detail);return json.slice(0,-1)+' '.repeat(bytes-encodeNaverDirectJsonText(json).length)+'}';};
describe('neutral detail v3 received wire',()=>{
  it('keeps the nested v2 and independent enrichment authority',()=>{
    const raw=JSON.stringify({schemaVersion:'saved-place-detail.neutral.v3',detail,enrichment:graph.ready,freshness:{evaluatedAt:'2026-10-17T00:00:00Z',staleCitationIds:[]}});
    expect(parseNaverDirectSavedPlaceDetail(raw,id,path('detail'),epoch).enrichment?.status).toBe('READY');
    expect(()=>parseNaverDirectSavedPlaceDetail(raw,id,path('detail'),'00000000-0000-4000-8000-000000000000')).toThrow();
    expect(()=>parseNaverDirectSavedPlaceDetail(JSON.stringify(detail),id,path('detail'),epoch)).toThrow();
    expect(()=>parseNaverDirectSavedPlaceDetail(raw,id,`/api/v1/saved-place-cards/${id}`,epoch)).toThrow();
  });
  it('rejects the old nested v1 and preserves public identity validation',()=>{
    const old={...detail,schemaVersion:'saved-place-detail.neutral.v1'};
    expect(()=>parseNaverDirectSavedPlaceDetail(wrapper(JSON.stringify(old)),id,path('detail'),epoch)).toThrow();
    const wrong={...detail,detail:{...detail.detail,place:{...detail.detail.place,placeId:'00000000-0000-4000-8000-000000000001'}}};
    expect(()=>parseNaverDirectSavedPlaceDetail(wrapper(JSON.stringify(wrong)),id,path('detail'),epoch)).toThrow();
  });
  for(const [kind,cap] of [['card',262144],['detail',1048576]] as const)it(`enforces actual nested ${kind} UTF8 bytes at cap/+1`,()=>{
    expect(parseNaverDirectSavedPlaceDetail(wrapper(nested(cap)),id,path(kind),epoch).detail).toEqual(detail);
    expect(()=>parseNaverDirectSavedPlaceDetail(wrapper(nested(cap+1)),id,path(kind),epoch)).toThrow();
    if(kind==='detail')expect(()=>parseNaverDirectSavedPlaceDetail(wrapper(nested(cap)),id,path('card'),epoch)).toThrow();
  });
  it('bounds the full received body, including whitespace, at 2MiB',()=>{
    const body=wrapper(JSON.stringify(detail)),space=2097152-encodeNaverDirectJsonText(body).length;
    expect(parseNaverDirectSavedPlaceDetail(body+' '.repeat(space),id,path('detail'),epoch).enrichment).toBeNull();
    expect(()=>parseNaverDirectSavedPlaceDetail(body+' '.repeat(space+1),id,path('detail'),epoch)).toThrow();
  });
  it('bounds problem bodies at 8KiB and never changes selector',()=>{
    const raw=JSON.stringify({type:'https://pinpop.example/problems/saved-place-card-query',title:'Saved place card query failed',status:409,code:'PLACE_CONTRACT_REQUIRED',retryable:false});
    expect(parseNaverDirectDetailProblem(raw+' '.repeat(8192-raw.length),409).code).toBe('PLACE_CONTRACT_REQUIRED');
    expect(()=>parseNaverDirectDetailProblem(raw+' '.repeat(8193-raw.length),409)).toThrow();
  });
});
