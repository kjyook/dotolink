import {describe,it,expect} from 'vitest';
import {parseNaverDirectSavedPlaceDetail} from '@pinpop/shared/saved-place-card-detail-client';
import {naverRaw,naverParsed,naverCardId as id,naverEpoch as epoch} from '../auth/naver-direct-test-fixtures';
import {NaverFreshnessClock,projectNaverDirectInformation,projectNaverDirectSelectedPost} from './naver-direct-presentation';
describe('Native reference freshness without any IO/timer',()=>{
  it('retains warnings across the exact boundary, phone-clock rollback and a late response',()=>{
    const base=naverRaw();
    const raw={...base,enrichment:{...base.enrichment,citations:base.enrichment.citations.map(c=>({...c,publishedAt:'2026-09-17T00:00:00Z'})),description:{text:'조용한 장소예요.',citationIds:[base.enrichment.citations[0]!.id]}}};
    raw.freshness!.evaluatedAt='2026-10-17T00:00:00Z';raw.freshness!.staleCitationIds=raw.enrichment.citations.map(c=>c.id);
    const value=parseNaverDirectSavedPlaceDetail(JSON.stringify(raw),id,`/api/v2/saved-place-card-details/${id}`,epoch);
    const clock=new NaverFreshnessClock();clock.accept(value.freshness!.evaluatedAt,100);
    let view=projectNaverDirectInformation(value,clock.now(100))!;
    expect(view.fields.flatMap(f=>f.values).every(v=>v.stale)).toBe(true);expect(view.keywords.every(v=>v.stale)).toBe(true);
    expect(view.description?.stale).toBe(true);expect(view.status).toBe('READY');
    expect(view.collectedAt).toBe(raw.enrichment.citations.map(c=>c.observedAt).sort().at(-1));
    const high=clock.now(1000);clock.accept('2026-09-01T00:00:00Z',50);expect(clock.now(10)).toBeGreaterThanOrEqual(high);
  });
  it('advances on existing render/foreground elapsed time, without expiring values or status',()=>{
    const value=naverParsed(),clock=new NaverFreshnessClock();clock.accept(value.freshness!.evaluatedAt,0);
    const reference=Date.parse(value.enrichment!.citations[0]!.publishedAt??value.enrichment!.citations[0]!.observedAt),boundary=reference+2592000000;
    expect(projectNaverDirectInformation(value,boundary-1)!.fields.flatMap(f=>f.values).some(v=>v.stale)).toBe(false);
    expect(projectNaverDirectInformation(value,clock.now(boundary-Date.parse(value.freshness!.evaluatedAt)))!.fields.flatMap(f=>f.values).some(v=>v.stale)).toBe(true);
    expect(value.enrichment!.status).toBe('READY');
  });
  it('uses only displayed reference observation times and does not invent timestamps for empty fields',()=>{
    const raw=naverRaw();const used=raw.enrichment.citations[0]!;
    const unused={...used,id:'60000000-0000-4000-8000-000000000099',observedAt:raw.enrichment.researchedAt!};
    const withUnused={...raw,enrichment:{...raw.enrichment,citations:[...raw.enrichment.citations,unused]}};
    const parsed=parseNaverDirectSavedPlaceDetail(JSON.stringify(withUnused),id,`/api/v2/saved-place-card-details/${id}`,epoch);
    const view=projectNaverDirectInformation(parsed,Date.parse(parsed.freshness!.evaluatedAt))!;
    expect(view.collectedAt).toBe(used.observedAt);expect(view.fields.filter(f=>f.empty).every(f=>f.values.length===0)).toBe(true);
  });
  for(const status of ['PENDING','PROCESSING','RETRY_WAIT','FAILED','SKIPPED'])it(`presents ${status} without empty-description sections`,()=>{
    const value=projectNaverDirectInformation(naverParsed(status),0);
    if(status==='SKIPPED')expect(value).toBeNull();else{expect(value!.message).toBeTruthy();expect(value!.description).toBeNull();expect(value!.collectedAt).toBeNull();}
  });
});

const secondId = '10000000-0000-4000-8000-000000000002';
const unusedId = '10000000-0000-4000-8000-000000000099';
const parseSourceDisclosure = (raw: unknown) => parseNaverDirectSavedPlaceDetail(JSON.stringify(raw), id, `/api/v2/saved-place-card-details/${id}`, epoch);

describe('reference-derived information source disclosure', () => {
  it('deduplicates an origin, unions contributions and uses the latest referenced observation date in Korea', () => {
    const base = naverRaw(); const first = {...base.enrichment.citations[0]!, observedAt: '2026-10-16T14:40:00Z', publishedAt: '2026-10-01T00:00:00Z'};
    const second = {...first, id: secondId, observedAt: '2026-10-16T15:20:00Z'};
    const unused = {...first, id: unusedId, observedAt: '2026-10-18T16:00:00Z'};
    const raw = {...base, enrichment: {...base.enrichment, researchedAt: '2026-10-19T00:00:00Z', citations: [first, second, unused],
      facts: base.enrichment.facts.map((fact, index) => index === 1 ? {...fact, citationIds: [secondId]} : fact),
      description: {text: '조용한 장소예요.', citationIds: [secondId]}}, freshness: {evaluatedAt: '2026-10-19T00:00:00Z', staleCitationIds: []}};
    const view = projectNaverDirectInformation(parseSourceDisclosure(raw), Date.parse(raw.freshness!.evaluatedAt))!;
    expect(view.informationSources).toEqual([{id: first.sourceOrigin, label: '네이버 장소 정보', domain: 'm.place.naver.com',
      items: expect.arrayContaining(['주차', '운영시간', '장소 키워드', '장소 소개']), checkedOn: '2026-10-17'}]);
    expect(view.informationSources[0]!.items).toHaveLength(4);
    expect(view.collectedAt).toBe(second.observedAt);
  });
  it('includes an unresolved displayed alternative, then excludes its citation once that alternative is no longer displayed', () => {
    const base = naverRaw(); const first = base.enrichment.citations[0]!;
    const second = {...first, id: secondId, sourceKind: 'GENERAL_WEB_PAGE', retrievalMethod: 'TAVILY_EXTRACT', sourceOrigin: 'https://blog.naver.com'};
    const conflict = {field: 'PARKING', alternatives: [{value: '주차 불가', citationIds: [first.id]}, {value: '주차 가능', citationIds: [secondId]}], selectedValue: null, selectionReason: 'UNRESOLVED'};
    const raw = {...base, enrichment: {...base.enrichment, status: 'PARTIAL', reason: 'SOURCE_INCOMPLETE',
      fields: {...base.enrichment.fields, PARKING: {...base.enrichment.fields.PARKING, status: 'PARTIAL'}}, citations: [first, second], conflicts: [conflict]}};
    const view = projectNaverDirectInformation(parseSourceDisclosure(raw), Date.parse(raw.freshness!.evaluatedAt))!;
    expect(view.informationSources.find(source => source.domain === 'blog.naver.com')).toMatchObject({label: '네이버 블로그', items: ['주차']});
    const resolvedRaw = {...raw, enrichment: {...raw.enrichment, conflicts: [{...conflict, selectionReason: 'OFFICIAL', selectedValue: '주차 불가'}]}};
    const resolved = projectNaverDirectInformation(parseSourceDisclosure(resolvedRaw), Date.parse(raw.freshness!.evaluatedAt))!;
    expect(resolved.informationSources.map(source => source.domain)).toEqual(['m.place.naver.com']);
  });
  for (const [domain, label] of [['blog.naver.com', '네이버 블로그'], ['m.blog.naver.com', '네이버 블로그'], ['actual.tistory.com', '티스토리'], ['example.org', '웹 자료']])
    it(`identifies the observed ${domain} source without presenting Tavily as the publisher`, () => {
      const raw = naverRaw(); raw.enrichment.citations[0] = {...raw.enrichment.citations[0]!, sourceKind: 'GENERAL_WEB_PAGE', retrievalMethod: 'TAVILY_EXTRACT', sourceOrigin: `https://${domain}`};
      const sources = projectNaverDirectInformation(parseSourceDisclosure(raw), Date.parse(raw.freshness!.evaluatedAt))!.informationSources;
      expect(sources).toHaveLength(1); expect(sources[0]).toMatchObject({domain, label}); expect(sources[0]).not.toHaveProperty('action');
    });
  for (const status of ['PENDING', 'PROCESSING', 'RETRY_WAIT', 'FAILED'])
    it(`hides sources for an empty ${status} graph`, () => {
      expect(projectNaverDirectInformation(parseSourceDisclosure(naverRaw(status)), 0)!.informationSources).toEqual([]);
    });
});

it.each([30*86400000-1,30*86400000,45*86400000,90*86400000-1,90*86400000])('keeps shared ninety-day freshness separate from private thirty-day freshness at %s',age=>{
 const value=naverParsed();const graph=value.enrichment!;const observed=Date.parse(graph.citations[0]!.publishedAt??graph.citations[0]!.observedAt);const evaluated=observed+age;const freshness={evaluatedAt:new Date(evaluated).toISOString(),staleCitationIds:[]};
 const shared=projectNaverDirectInformation({enrichment:{...graph,policyVersion:'shared-place-enrichment.v1'},freshness},evaluated)!;
 const legacy=projectNaverDirectInformation({...value,freshness},evaluated)!;
 expect(shared.fields.flatMap(f=>f.values).some(v=>v.stale)).toBe(age>=90*86400000);expect(legacy.fields.flatMap(f=>f.values).some(v=>v.stale)).toBe(age>=30*86400000);
});


it('projects two owners from the same shared graph without changing storage, freshness or practical values',()=>{
 const value=naverParsed();const graph={...value.enrichment!,policyVersion:'shared-place-enrichment.v1',description:{text:'야외 좌석이 있어요. 창가 좌석도 있어요.',citationIds:[value.enrichment!.citations[0]!.id]}};
 const input={enrichment:graph,freshness:value.freshness};const before=JSON.stringify(input),at=Date.parse(value.freshness!.evaluatedAt);
 const ownerA=projectNaverDirectInformation(input,at,false,true,[{summary:'야외 좌석이 있어요.',keywordLine:null}])!;
 const ownerB=projectNaverDirectInformation(input,at,false,true,[{summary:'다른 장소 특징이에요.',keywordLine:null}])!;
 expect(ownerA.description?.text).toBe('창가 좌석도 있어요.');expect(ownerB.description?.text).toBe(graph.description.text);
 expect(ownerA.description?.sources).toEqual(ownerB.description?.sources);expect(ownerA.description?.stale).toBe(true);
 expect(ownerA.fields).toEqual(ownerB.fields);expect(JSON.stringify(input)).toBe(before);
 const hidden=projectNaverDirectInformation(input,at,false,false,[{summary:graph.description.text,keywordLine:null}])!;
 expect(hidden.description).toBeNull();expect(hidden.informationSources.every(source=>!source.items.includes('장소 소개'))).toBe(true);
});


describe('selected-post filtering retains only displayed collection dates', () => {
  function information(sameOrigin: boolean) {
    const base=naverRaw();
    const first={...base.enrichment.citations[0]!,observedAt:'2026-10-16T14:40:00Z'};
    const latest={...first,id:secondId,observedAt:'2026-10-18T16:00:00Z',
      ...(!sameOrigin?{sourceKind:'GENERAL_WEB_PAGE',retrievalMethod:'TAVILY_EXTRACT',sourceOrigin:'https://blog.naver.com'}:{})};
    const raw={...base,enrichment:{...base.enrichment,researchedAt:'2026-10-19T00:00:00Z',citations:[first,latest],
      description:{text:'야외 좌석이 있어요. 창가 자리도 있어요.',citationIds:[latest.id]}},freshness:{evaluatedAt:'2026-10-19T00:00:00Z',staleCitationIds:[]}};
    return projectNaverDirectInformation(parseSourceDisclosure(raw),Date.parse(raw.freshness.evaluatedAt))!;
  }
  it.each([false,true])('removes the newer description date, including an origin shared with older practical facts: %s',sameOrigin=>{
    const original=information(sameOrigin),before=JSON.stringify(original);
    const view=projectNaverDirectSelectedPost(original,[{summary:original.description!.text,keywordLine:null}]);
    expect(original.collectedAt).toBe('2026-10-18T16:00:00Z');
    expect(view.description).toBeNull();expect(view.collectedAt).toBe('2026-10-16T14:40:00Z');
    expect(view.informationSources).toHaveLength(1);
    expect(view.informationSources[0]).toMatchObject({domain:'m.place.naver.com',checkedOn:'2026-10-16'});
    expect(view.informationSources[0]!.items).not.toContain('장소 소개');
    expect(view.fields).toBe(original.fields);expect(view.keywords).toBe(original.keywords);
    expect(JSON.stringify(original)).toBe(before);
  });
  it('keeps the aggregate source union, stale state and date when any introduction prose remains',()=>{
    const original=information(false),view=projectNaverDirectSelectedPost(original,[{summary:'야외 좌석이 있어요.',keywordLine:null}]);
    expect(view.description).toEqual({...original.description,text:'창가 자리도 있어요.'});
    expect(view.informationSources).toBe(original.informationSources);expect(view.collectedAt).toBe(original.collectedAt);
    expect(view.collectionContributions).toBe(original.collectionContributions);
  });
  it('does not retain unsupported dates in a legacy view without per-citation contributions',()=>{
    const {collectionContributions: _contributions,...legacy}=information(true);
    const view=projectNaverDirectSelectedPost(legacy,[{summary:legacy.description!.text,keywordLine:null}]);
    expect(view.description).toBeNull();expect(view.collectedAt).toBeNull();
    expect(view.informationSources).toHaveLength(1);expect(view.informationSources[0]!.checkedOn).toBeNull();
    expect(view.fields).toBe(legacy.fields);
  });
  it('clears the collection date when no displayed contribution remains',()=>{
    const original=information(false);
    const onlyIntroduction={...original,fields:[],keywords:[],
      informationSources:original.informationSources.filter(source=>source.domain==='blog.naver.com'),
      collectionContributions:original.collectionContributions!.filter(contribution=>contribution.sourceOrigin==='https://blog.naver.com')};
    const view=projectNaverDirectSelectedPost(onlyIntroduction,[{summary:onlyIntroduction.description!.text,keywordLine:null}]);
    expect(view.description).toBeNull();expect(view.informationSources).toEqual([]);expect(view.collectedAt).toBeNull();
  });
});

it('projects structured fourth price and free-form fees while only the no-summary preview is limited to three',()=>{
 const value=naverParsed(),graph=value.enrichment!;const original={field:'PRICE' as const,citationIds:[graph.citations[0]!.id]};
 const ids=Array.from({length:5},(_,i)=>`71000000-0000-4000-8000-${String(i+1).padStart(12,'0')}`);
 const prices=['6,000원','시가','변동','L 7.5'];
 const facts=ids.map((id,i)=>({...original,id,value:i===4?'추가 옵션 별도':`호환 가격 ${i}`}));
 const current={...value,enrichment:{...graph,facts:[...graph.facts.filter(f=>f.field!=='PRICE'),...facts],fields:{...graph.fields,PRICE:{applicability:'APPLICABLE' as const,status:'PRESENT' as const,factIds:ids}}},
  practicalDetails:{PRICE:prices.map((priceText,i)=>({factId:ids[i]!,menuName:'메뉴'+i,priceText}))}};
 const view=projectNaverDirectInformation(current,Date.parse('2026-10-17T00:00:00Z'))!,price=view.fields.find(f=>f.label==='가격')!;
 expect(price.values.map(v=>v.text)).toEqual(['메뉴0 - 6,000원','메뉴1 - 시가','메뉴2 - 변동','메뉴3 - L 7.5','추가 옵션 별도']);
 expect(price.summary!.text).toBe('메뉴0 - 6,000원 · 메뉴1 - 시가 · 메뉴2 - 변동');expect(price.values).toHaveLength(5);
 const summarized=projectNaverDirectInformation({...current,fieldSummaries:{PRICE:{text:'대표 가격 세 가지 안내',factIds:ids}}},Date.parse('2026-10-17T00:00:00Z'))!.fields.find(f=>f.label==='가격')!;
 expect(summarized.summary!.text).toBe('대표 가격 세 가지 안내');expect(summarized.values).toHaveLength(5);
});
