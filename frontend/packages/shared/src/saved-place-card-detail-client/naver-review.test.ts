import {describe,it,expect} from 'vitest';
import {parseNaverReviewSavedPlaceDetail,parseNaverDirectSavedPlaceDetail} from './naver-direct';
import legacy from './fixtures/naver-review-summary.json';
const id=legacy.detail.detail.card.id,epoch=legacy.detail.detail.place.dataEpoch;
const raw=()=>({schemaVersion:'saved-place-detail.neutral.v4',detail:JSON.parse(JSON.stringify(legacy.detail)),enrichment:JSON.parse(JSON.stringify(legacy.graph.ready)),freshness:{evaluatedAt:'2026-10-17T00:00:00Z',staleCitationIds:[]},fieldSummaries:{PARKING:{text:'주차 조건 요약',factIds:legacy.graph.ready.fields.PARKING.factIds}}});
const read=(value:unknown)=>parseNaverReviewSavedPlaceDetail(JSON.stringify(value),id,`/api/v2/saved-place-card-details/${id}`,epoch);
describe('private opt-in v4 optional same-field summaries',()=>{
 it('keeps complete field ids and legacy readers strict',()=>{const value=raw();expect(read(value).fieldSummaries.PARKING?.text).toBe('주차 조건 요약');expect(()=>parseNaverDirectSavedPlaceDetail(JSON.stringify(value),id,`/api/v2/saved-place-card-details/${id}`,epoch)).toThrow();});
 it('omits only mismatched/unsafe/overbound optional summary, without changing normal detail',()=>{for(const text of ['x'.repeat(4097),'https://bad.test']){const value=raw();value.fieldSummaries.PARKING.text=text;expect(read(value).fieldSummaries).toEqual({});expect(read(value).enrichment!.facts).toEqual(value.enrichment.facts);}const value=raw();value.fieldSummaries.PARKING.factIds=['00000000-0000-4000-8000-000000000001'];expect(read(value).fieldSummaries).toEqual({});});
});
