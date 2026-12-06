import naverFixtures from '../saved-place-card-query/fixtures/naver-direct-result-cases.json';
import {describe,expect,it} from 'vitest';
import {utf8} from '../place-images/validation';
import {parseSharedReviewEnrichmentResponse,parseSharedEnrichmentResponse,parseSharedRefreshReceipt,sharedEnrichmentBodyBuffer,sharedQueryBody,sharedRefreshBody} from './contract';
import {SHARED_ENRICHMENT_LIMITS as LIMIT} from './types';
const card='10000000-0000-4000-8000-000000000001',epoch='20000000-0000-4000-8000-000000000001',place='30000000-0000-5000-8000-000000000001',root='40000000-0000-4000-8000-000000000001',request='50000000-0000-4000-8000-000000000001';
const origin='https://'+'a'.repeat(60)+'.'+'b'.repeat(54)+'.test',now='2026-10-22T00:00:00Z',until='9999-12-31T23:59:59Z';
const row=(id=card)=>({cardId:id,publicPlaceId:place,algorithmVersion:'shared-place-enrichment.v1',incarnationId:root,generation:'9223372036854775807',publicationRevision:'9223372036854775807',cacheState:'FRESH',textStatus:'SKIPPED',imageStatus:'READY',textValidity:null,researchedAt:now,freshUntil:'2027-01-20T00:00:00Z',displayUntil:until,retryAfter:null,processingDeadline:null,images:Array.from({length:3},(_,i)=>{const image='60000000-0000-4000-8000-'+String(i+1).padStart(12,'0');return {id:image,url:origin+'/api/v2/saved-place-cards/'+id+'/enrichment/images/'+image,width:1280,height:1280,order:i,label:'장소 사진 '+(i+1),displayUntil:until};})});
const response=(rows=[row()],projection='SUMMARY')=>({schemaVersion:'pinpop-shared-place-enrichment.v1',dataEpoch:epoch,projection,evaluatedAt:now,items:rows});
const parse=(value:unknown)=>parseSharedEnrichmentResponse(JSON.stringify(value),[card],'SUMMARY',origin,epoch);
const receipt=(decision='CACHE_HIT')=>({schemaVersion:'pinpop-shared-place-refresh.v1',dataEpoch:epoch,cardId:card,requestId:request,decision,reason:decision==='SKIPPED'?'CAPABILITY_UNAVAILABLE':null,publicPlaceId:place,incarnationId:root,generation:'9223372036854775807',publicationRevision:'9223372036854775807',retryAfter:decision==='COOLDOWN'?'2026-10-22T00:01:00Z':null});
describe('shared wire maximum and hostile matrices',()=>{
 it('accepts fifty cards with three maximal photos, bigint revisions and bounded origins in request order',()=>{
  const ids=Array.from({length:50},(_,i)=>'10000000-0000-4000-8000-'+String(i+1).padStart(12,'0'));const value=response(ids.map(row));
  expect(utf8(origin)).toHaveLength(128);expect(utf8(JSON.stringify(value)).length).toBeLessThan(110*1024);
  const parsed=parseSharedEnrichmentResponse(JSON.stringify(value),ids,'SUMMARY',origin,epoch);expect(parsed.items.map(i=>i.cardId)).toEqual(ids);expect(parsed.items.every(i=>i.images.length===3)).toBe(true);
  expect(()=>parseSharedEnrichmentResponse(JSON.stringify({...value,items:[...value.items].reverse()}),ids,'SUMMARY',origin,epoch)).toThrow();
 });
 it.each(['SUMMARY','DETAIL'] as const)('enforces exact received %s byte cap, +1 and chunked/lying length bodies',projection=>{
  const item=projection==='DETAIL'?{...row(),enrichment:null}:row();const raw=JSON.stringify({...response(),projection,items:[item]});const cap=projection==='SUMMARY'?LIMIT.summary:LIMIT.detail;const padded=raw+' '.repeat(cap-utf8(raw).length);
  expect(()=>parseSharedEnrichmentResponse(padded,[card],projection,origin,epoch)).not.toThrow();expect(()=>parseSharedEnrichmentResponse(padded+' ',[card],projection,origin,epoch)).toThrow();
  const buffer=sharedEnrichmentBodyBuffer(projection,'0'),bytes=utf8(padded);buffer.append(bytes.subarray(0,123));buffer.append(bytes.subarray(123));expect(buffer.finish()).toHaveLength(cap);expect(()=>buffer.append(new Uint8Array([32]))).toThrow();expect(()=>buffer.finish()).toThrow();
  expect(()=>sharedEnrichmentBodyBuffer(projection,String(cap+1))).toThrow();
 });
 it('rejects UUID, enum, decimal, timestamp, state, photo ordering and foreign URL mutations',()=>{
  const mutations=[
   (r:ReturnType<typeof row>)=>{r.publicPlaceId=card;},(r:ReturnType<typeof row>)=>{r.incarnationId=place;},
   (r:ReturnType<typeof row>)=>{r.generation='9223372036854775808';},(r:ReturnType<typeof row>)=>{r.publicationRevision='01';},
   (r:ReturnType<typeof row>)=>{r.cacheState='UNKNOWN';},(r:ReturnType<typeof row>)=>{r.textStatus='UNKNOWN';},
   (r:ReturnType<typeof row>)=>{r.researchedAt='2026-02-30T00:00:00Z';},(r:ReturnType<typeof row>)=>{r.freshUntil='2027-01-20T00:00:01Z';},
   (r:ReturnType<typeof row>)=>{r.cacheState='NOT_COLLECTED';},(r:ReturnType<typeof row>)=>{r.imageStatus='PROCESSING';},
   (r:ReturnType<typeof row>)=>{r.images[1]!.order=0;},(r:ReturnType<typeof row>)=>{r.images[1]!.id=r.images[0]!.id;},
   (r:ReturnType<typeof row>)=>{r.images[0]!.width=1281;},(r:ReturnType<typeof row>)=>{r.images[0]!.height=0;},
   (r:ReturnType<typeof row>)=>{r.images[0]!.url+='?token=synthetic';},(r:ReturnType<typeof row>)=>{r.images[0]!.url=r.images[0]!.url.replace(origin,'https://foreign.test');},
   (r:ReturnType<typeof row>)=>{r.images[0]!.displayUntil=now;},(r:ReturnType<typeof row>)=>{r.images[0]!.label='filename';},
  ];expect(()=>parse(response())).not.toThrow();for(const change of mutations){const bad=row();change(bad);expect(()=>parse(response([bad]))).toThrow();}
  const raw=JSON.stringify(response());for(const bad of [raw.replace('"generation":','"generation":"1","generation":'),raw.replace('"items":','"unknown":0,"items":'),'\ufeff'+raw,raw+'{}'])expect(()=>parseSharedEnrichmentResponse(bad,[card],'SUMMARY',origin,epoch)).toThrow();
  expect(()=>sharedQueryBody([card,card],'SUMMARY')).toThrow();expect(()=>sharedQueryBody([card,request],'DETAIL')).toThrow();expect(()=>sharedRefreshBody(place)).toThrow();
 });
 it.each(['CACHE_HIT','COOLDOWN','SKIPPED','SCHEDULED','JOINED'])('validates %s receipt status and all bound identities',decision=>{
  const status=['SCHEDULED','JOINED'].includes(decision)?202:200;const good=receipt(decision);const read=(value:unknown,s=status)=>parseSharedRefreshReceipt(JSON.stringify(value),s,card,request,epoch);
  expect(read(good).decision).toBe(decision);expect(()=>read(good,status===200?202:200)).toThrow();
  const mutations=[{cardId:request},{requestId:card},{dataEpoch:request},{publicPlaceId:card},{incarnationId:place},{generation:'9223372036854775808'},{publicationRevision:'01'},{decision:'UNKNOWN'},{incarnationId:null},{publicPlaceId:null},{retryAfter:decision==='COOLDOWN'?null:until},{reason:decision==='SKIPPED'?null:'CAPABILITY_UNAVAILABLE'},{retryAfter:'2026-10-22T00:01:00.000Z'},{extra:1}];
  for(const patch of mutations)expect(()=>read({...good,...patch})).toThrow();
  const raw=JSON.stringify(good);expect(()=>parseSharedRefreshReceipt(raw.replace('"decision":','"decision":"SKIPPED","decision":'),status,card,request,epoch)).toThrow();
  const padded=raw+' '.repeat(LIMIT.problem-utf8(raw).length);expect(()=>parseSharedRefreshReceipt(padded,status,card,request,epoch)).not.toThrow();expect(()=>parseSharedRefreshReceipt(padded+' ',status,card,request,epoch)).toThrow();
 });
});

 it('carries long Naver v2 introductions through the shared detail envelope without changing its shape',()=>{
  for(const count of [500,501]){
   const text='😀'.repeat(count),graph={...naverFixtures.ready,policyVersion:'shared-place-enrichment.v1',researchedAt:now,description:{text,citationIds:[naverFixtures.ready.citations[0]!.id]}};
   const enrichment={schemaVersion:'pinpop-shared-place-facts.v1',graph,freshness:{evaluatedAt:now,staleCitationIds:[]}};
   const item={...row(),textStatus:'READY',textValidity:{displayUntil:until},enrichment};
   const parsed=parseSharedEnrichmentResponse(JSON.stringify({...response(),projection:'DETAIL',items:[item]}),[card],'DETAIL',origin,epoch);
   expect(parsed.items[0]!.enrichment?.graph.description?.text??null).toBe(count===500?text:null);
   expect(parsed.items[0]!.enrichment?.graph.facts).toEqual(naverFixtures.ready.facts);
  }
 });


describe('opt-in review summaries preserve strict legacy wire and full keyword list',()=>{
 const review=()=>{
  const graph={...JSON.parse(JSON.stringify(naverFixtures.ready)),policyVersion:'shared-place-enrichment.v1',researchedAt:now};
  graph.keywords=Array.from({length:16},(_,i)=>({id:'70000000-0000-4000-8000-'+String(i+1).padStart(12,'0'),text:'방문 특징'+i,citationIds:[graph.citations[0]!.id]}));
  const field='PARKING',ids=graph.fields.PARKING.factIds;
  return {...response(),schemaVersion:'pinpop-shared-place-enrichment.v2',projection:'DETAIL',items:[{...row(),textStatus:'READY',textValidity:{displayUntil:until},enrichment:{schemaVersion:'pinpop-shared-place-facts.v2',graph,freshness:{evaluatedAt:now,staleCitationIds:[]},fieldSummaries:{[field]:{text:'주차 조건 전체 요약',factIds:ids}}}}]};
 };
 const read=(raw:unknown)=>parseSharedReviewEnrichmentResponse(JSON.stringify(raw),[card],'DETAIL',origin,epoch);
 it('retains fourth/sixteenth keywords and binds summaries to the same complete field',()=>{
  const raw=review(),parsed=read(raw),facts=parsed.items[0]!.enrichment!;
  expect(facts.graph.keywords).toHaveLength(16);expect(facts.graph.keywords[3]!.text).toBe('방문 특징3');expect(facts.graph.keywords[15]!.text).toBe('방문 특징15');
  expect(facts.fieldSummaries.PARKING?.factIds).toEqual(facts.graph.fields.PARKING.factIds);
  expect(()=>parseSharedEnrichmentResponse(JSON.stringify(raw),[card],'DETAIL',origin,epoch)).toThrow();
 });
 it('drops only bad optional members while base graph, legacy strictness and original byte limits remain strict',()=>{
  for(const bad of [null,7,[],{text:7,factIds:[]},{text:'x',factIds:[]},{text:'x'.repeat(4097),factIds:naverFixtures.ready.fields.PARKING.factIds}]){
   const raw=review();(raw.items[0]!.enrichment.fieldSummaries as Record<string,unknown>).PARKING=bad;
   expect(read(raw).items[0]!.enrichment!.fieldSummaries).toEqual({});expect(read(raw).items[0]!.enrichment!.graph.keywords).toHaveLength(16);
  }
  const raw=review();raw.items[0]!.enrichment.graph.facts[0]!.citationIds=['10000000-0000-4000-8000-000000000099'];expect(()=>read(raw)).toThrow();
  const legacy={...review(),schemaVersion:'pinpop-shared-place-enrichment.v1'};expect(()=>read(legacy)).toThrow();
  const source=JSON.stringify(review());expect(()=>parseSharedReviewEnrichmentResponse(source+' '.repeat(LIMIT.detail-source.length+1),[card],'DETAIL',origin,epoch)).toThrow();
 });
});
