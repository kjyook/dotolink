import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { utf8ByteLength } from '../extraction/code-points';
import { parseSavedPlaceCardDetailProjection, parseMapFirstSavedEnrichment } from './v4';
import { parseSavedPlaceCardDetailV2Response } from './v2-parse';
import { projectSavedPlaceCardDetailPresentation } from '../saved-place-card-detail-client/presentation';

const clone = <T>(value:T):T => JSON.parse(JSON.stringify(value)) as T;
const legacy = ():any => JSON.parse(readFileSync(new URL('./fixtures/detail-v2-ready.json', import.meta.url), { encoding: 'utf8' }));
const uuid = (n:number):string => `00000000-0000-0000-0000-${String(n).padStart(12,'0')}`;
const cite = uuid(1);
const facts = ['MENU','PRICE','PARKING','BUSINESS_HOURS'].map((field,index) => ({
  id:uuid(index+10), field, value:['감자탕','감자탕 19,000원','자체 주차장 없음·인근 유료주차장 이용 가능','월요일 11:00~20:30'][index], citationIds:[cite],
}));
const metadata = ():any => ({status:'READY',researchedAt:'2026-10-05T01:00:00Z', facts:clone(facts),
  citations:[{id:cite, sourceKind:'KAKAO_MAP_PLACE_PAGE',retrievalMethod:'TAVILY_EXTRACT',sourceUrl:'https://place.map.kakao.com/123',sourceTitle:null,publishedAt:null,observedAt:'2026-10-05T01:00:00Z'}],
  keywords:['수제버거','혼밥','친절한 서비스','매운 음식'].map(text => ({text,citationIds:[cite]})),
  conflicts:[{field:'PARKING',alternatives:[{value:'주차 불가',citationIds:[cite]},{value:'인근 유료주차 가능',citationIds:[cite]}],selectedValue:null,selectionReason:'UNRESOLVED'}],
  warnings:[{code:'CONFLICT',field:'PARKING'}],
});
const wrapper = ():any => ({schemaVersion:'pinpop-saved-place-card-detail.v4',detail:legacy(),mapFirstEnrichment:metadata()});

describe('map-first detail projection', () => {
  it('filters map-first chips without fallback or changing facts, warnings and source connections', () => {
    const input=wrapper();
    input.mapFirstEnrichment.keywords=['긴 후기．','가'.repeat(17),'주차 불가','조건부 주차 가능','혼밥','네 번째'].map(text=>({text,citationIds:[cite]}));
    const parsed=parseSavedPlaceCardDetailProjection(input,2);
    const options={currentEpochMs:Date.parse('2026-10-05T02:00:00Z')};
    const body=projectSavedPlaceCardDetailPresentation(parsed,options);
    expect(body.hero.keywords).toEqual(['주차 불가','조건부 주차 가능','혼밥']);
    expect(parsed.mapFirstEnrichment).toEqual(input.mapFirstEnrichment);
    expect(body.infoGrid.find(cell=>cell.id==='PARKING')?.unresolvedAlternatives).toEqual(['주차 불가','인근 유료주차 가능']);
    input.mapFirstEnrichment.keywords=[{text:'긴 후기．',citationIds:[cite]}];
    expect(projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailProjection(input,2),options).hero.keywords).toEqual([]);
    input.detail.placeEnrichment.status='FAILED';
    input.detail.placeEnrichment.researchedAt=null;
    input.detail.placeEnrichment.facts=[]; input.detail.placeEnrichment.summaryItems=[]; input.detail.placeEnrichment.keywords=[];
    input.detail.placeEnrichment.citations=[];
    input.detail.placeEnrichment.businessHours={status:'FAILED'};
    input.mapFirstEnrichment={...input.mapFirstEnrichment,status:'FAILED',facts:[],citations:[],keywords:[],conflicts:[],warnings:[{code:'STAGE_FAILURE',field:null}]};
    expect(projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailProjection(input,2),options).webInformation.kind).toBe('FAILED');
  });
  it('accepts legacy-server fallback and null metadata without a second request', () => {
    const original=legacy(); expect(parseSavedPlaceCardDetailProjection(original,2)).toEqual(original);
    const wrapped=wrapper(); wrapped.mapFirstEnrichment=null;
    expect(parseSavedPlaceCardDetailProjection(wrapped,2)).toEqual({...original,mapFirstEnrichment:null});
  });
  it('keeps READY, literal parking and only three visible model keywords with unresolved alternatives', () => {
    const parsed=parseSavedPlaceCardDetailProjection(wrapper(),2);
    const view=projectSavedPlaceCardDetailPresentation(parsed,{currentEpochMs:Date.parse('2026-10-05T02:00:00Z')});
    expect(view.phase).toBe('READY');
    expect(view.hero.keywords).toEqual(['수제버거','혼밥','친절한 서비스']);
    const parking=view.infoGrid.find(cell=>cell.id==='PARKING')!;
    expect(parking.value).toBe('자체 주차장 없음·인근 유료주차장 이용 가능');
    expect(parking.notice).toContain('확인');
    expect(parking.unresolvedAlternatives).toEqual(['주차 불가','인근 유료주차 가능']);
    expect(view.businessHours.kind).toBe('MAP_FIRST');
    expect(view.webInformation.keywordLine).toBeNull();
    expect(parsed.mapFirstEnrichment?.keywords).toHaveLength(4);
    expect(parsed.mapFirstEnrichment?.facts[0]?.citationIds).toEqual([cite]);
    expect(view.webInformation.units.map(unit=>unit.text)).toEqual(legacy().placeEnrichment.summaryItems.map((item:any)=>item.text));
  });
  it('rejects malformed v4 instead of falling back, and enforces the requested legacy path', () => {
    for(const change of [(v:any)=>v.extra=true,(v:any)=>delete v.mapFirstEnrichment,(v:any)=>v.mapFirstEnrichment.warnings[0].code='raw error',
      (v:any)=>v.mapFirstEnrichment.facts[0].citationIds=[uuid(99)],(v:any)=>v.mapFirstEnrichment.conflicts[0].selectedValue='not provided',
      (v:any)=>v.mapFirstEnrichment.citations[0].observedAt='2026-10-04T01:00:00Z']) {
      const value=wrapper(); change(value); expect(()=>parseSavedPlaceCardDetailProjection(value,2)).toThrow();
    }
    expect(()=>parseSavedPlaceCardDetailProjection(wrapper(),3)).toThrow();
    expect(()=>parseSavedPlaceCardDetailProjection(legacy(),3)).toThrow();
  });
  it('preserves 16 keywords at 64 UTF-8 bytes and rejects 65 bytes or keyword 17', () => {
    const value=metadata(); value.keywords=Array.from({length:16},()=>({text:'가'.repeat(21)+'a',citationIds:[cite]}));
    expect(parseMapFirstSavedEnrichment(value).keywords).toHaveLength(16);
    value.keywords[0].text+='a'; expect(()=>parseMapFirstSavedEnrichment(value)).toThrow();
    value.keywords[0].text='가'; value.keywords.push({text:'나',citationIds:[cite]}); expect(()=>parseMapFirstSavedEnrichment(value)).toThrow();
  });
  it('applies the legacy aggregate byte cap to valid nested v2 and server fallback', () => {
    const detail=legacy();
    const preview='https://scontent.cdninstagram.com/'+'x'.repeat(130000);
    detail.sources.items[0].preview.url=preview;
    detail.representativeSource.preview.url=preview;
    detail.presentation.thumbnail.url=preview;
    // Each leaf is accepted by the existing parser; aggregate size is the rejection.
    expect(parseSavedPlaceCardDetailV2Response(detail).card.id).toBe(detail.card.id);
    expect(utf8ByteLength(JSON.stringify(detail))).toBeGreaterThan(262144);
    const value=wrapper(); value.detail=detail;
    expect(utf8ByteLength(JSON.stringify(value))).toBeLessThan(2097152);
    expect(()=>parseSavedPlaceCardDetailProjection(value,2)).toThrow();
    expect(()=>parseSavedPlaceCardDetailProjection(detail,2)).toThrow();
  });
  it('reuses the public canonical citation URL policy for map-first sources', () => {
    for (const url of ['http://localhost/info','http://127.0.0.1/info','http://169.254.169.254/info',
      'http://[::1]/info','https://example.org:443/info','https://example.org/a/../info','https://example.org/%61']) {
      const value=metadata(); const citation=value.citations[0];
      citation.sourceKind='GENERAL_WEB_PAGE'; citation.sourceUrl=url;
      expect(()=>parseMapFirstSavedEnrichment(value)).toThrow();
    }
    const value=metadata(); value.citations[0].sourceKind='GENERAL_WEB_PAGE';
    value.citations[0].sourceUrl='https://example.org/menu?day=mon';
    expect(parseMapFirstSavedEnrichment(value).citations[0]?.sourceUrl).toBe('https://example.org/menu?day=mon');
  });
  it('enforces the exact whole-wrapper 2 MiB limit and legacy-server/nested limits independently', () => {
    const value=wrapper();
    value.mapFirstEnrichment.conflicts=Array.from({length:32},()=>({field:'PARKING',selectedValue:null,selectionReason:'UNRESOLVED',
      alternatives:Array.from({length:48},()=>({value:'x'.repeat(1200),citationIds:[cite]}))}));
    let remaining=2097152-utf8ByteLength(JSON.stringify(value));
    for(const conflict of value.mapFirstEnrichment.conflicts) for(const alt of conflict.alternatives) {
      const extra=Math.min(4096-alt.value.length,remaining); alt.value+='x'.repeat(extra); remaining-=extra;
    }
    expect(remaining).toBe(0); expect(utf8ByteLength(JSON.stringify(value))).toBe(2097152);
    expect(parseSavedPlaceCardDetailProjection(value,2).mapFirstEnrichment).not.toBeNull();
    const last=value.mapFirstEnrichment.conflicts.at(-1).alternatives.at(-1); last.value+='x';
    expect(()=>parseSavedPlaceCardDetailProjection(value,2)).toThrow();
    const oversized=legacy(); oversized.sourceContexts[0].summary='x'.repeat(262144);
    expect(()=>parseSavedPlaceCardDetailProjection(oversized,2)).toThrow();
    const nested=wrapper(); nested.detail=oversized; expect(()=>parseSavedPlaceCardDetailProjection(nested,2)).toThrow();
  });
});
