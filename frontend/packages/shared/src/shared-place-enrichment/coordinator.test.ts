import { describe, expect, it } from 'vitest';
import { SharedEnrichmentCoordinator } from './coordinator';
import { parseSharedEnrichmentResponse, sharedQueryBody, sharedRevision, sharedImageOrigin } from './contract';
import { SHARED_ENRICHMENT_SCHEMA, SHARED_ENRICHMENT_ALGORITHM, type SharedEnrichmentItem, type SharedEnrichmentResponse } from './types';
const card = '10000000-0000-4000-8000-000000000001';
const other = '10000000-0000-4000-8000-000000000002';
const epoch = '20000000-0000-4000-8000-000000000001';
const place = '30000000-0000-5000-8000-000000000001';
const root = '40000000-0000-4000-8000-000000000001';
const origin = 'https://api.example.test';
const start = Date.parse('2026-10-22T00:00:00Z');
const stamp = (offset = 0) => new Date(start + offset).toISOString().replace('.000Z', 'Z');
const row = (patch: Partial<SharedEnrichmentItem> = {}): SharedEnrichmentItem => ({
  cardId: card, publicPlaceId: place, algorithmVersion: SHARED_ENRICHMENT_ALGORITHM, incarnationId: root,
  generation: '1', publicationRevision: '1', cacheState: 'REFRESHING', textStatus: 'PENDING', imageStatus: 'PENDING', textValidity:null,
  researchedAt: null, freshUntil: null, displayUntil: null, retryAfter: null, processingDeadline: stamp(300000), images: [], ...patch,
});
const response = (items: readonly SharedEnrichmentItem[], now = start, projection: 'SUMMARY' | 'DETAIL' = 'SUMMARY'): SharedEnrichmentResponse => ({
  schemaVersion: SHARED_ENRICHMENT_SCHEMA, dataEpoch: epoch, projection, evaluatedAt: stamp(now - start), items,
});
describe('shared place wire', () => {
  it('bounds request coverage, projections and bigint revisions without precision loss', () => {
    expect(sharedRevision('9223372036854775807')).toBe('9223372036854775807');
    for (const bad of ['9223372036854775808', '-1', '01', '1e3', 2]) expect(() => sharedRevision(bad)).toThrow();
    for (const ids of [[], [card, card], Array(51).fill(card)]) expect(() => sharedQueryBody(ids, 'SUMMARY')).toThrow();
    expect(() => sharedQueryBody([card, other], 'DETAIL')).toThrow();
    expect(() => parseSharedEnrichmentResponse(JSON.stringify(response([row()])), [card], 'SUMMARY', origin, epoch)).not.toThrow();
  });
  it('rejects extra keys, duplicate JSON keys and wrong owner-scoped photo URLs', () => {
    const raw = JSON.stringify(response([row()]));
    for (const bad of [raw.replace('"generation":"1"', '"generation":"1","generation":"2"'),
      raw.replace('"images":[]', '"images":[],"enrichment":null'), raw + '{}', '\ufeff' + raw]) {
      expect(() => parseSharedEnrichmentResponse(bad, [card], 'SUMMARY', origin, epoch)).toThrow();
    }
    for (const bad of [origin + '/', origin + ':443', 'https://user@api.example.test', 'https://API.example.test', 'http://api.example.test'])
      expect(() => sharedImageOrigin(bad)).toThrow();
  });
  it('accepts independent image content with suppressed text and downscaled short edge', () => {
    const imageId = '50000000-0000-4000-8000-000000000001';
    const item = row({ cacheState: 'FRESH', textStatus: 'SKIPPED', imageStatus: 'READY', processingDeadline: null,
      researchedAt: stamp(), freshUntil: stamp(60000), displayUntil: stamp(120000), enrichment: null,
      images: [{ id: imageId, url: origin + '/api/v2/saved-place-cards/' + card + '/enrichment/images/' + imageId,
        width: 1280, height: 100, order: 0, label: '장소 사진 1', displayUntil: stamp(120000) }] });
    expect(parseSharedEnrichmentResponse(JSON.stringify(response([item], start, 'DETAIL')), [card], 'DETAIL', origin, epoch).items[0]).toEqual(item);
    expect(() => parseSharedEnrichmentResponse(JSON.stringify(response([{ ...item, images: [{ ...item.images[0]!, url: item.images[0]!.url.replace(card, other) }] }], start, 'DETAIL')), [card], 'DETAIL', origin, epoch)).toThrow();
  });
});
describe('auth-scoped shared coordinator', () => {
  it('coalesces observers, prioritizes detail and bounds concurrency and 51-card pages', () => {
    const c = new SharedEnrichmentCoordinator();
    const ids = Array.from({ length: 51 }, (_, i) => '10000000-0000-4000-8000-' + String(i).padStart(12, '0'));
    c.watch(ids, 'SUMMARY', start); c.watch([ids[0]!], 'DETAIL', start);
    const detail = c.take(start)!; expect(detail.projection).toBe('DETAIL'); expect(detail.cardIds).toEqual([ids[0]]);
    const batch = c.take(start)!; expect(batch.cardIds).toHaveLength(50); expect(c.take(start)).toBeNull();
  });
  it('fences a pre-save in-flight response and preserves the pending post-save read', () => {
    const c=new SharedEnrichmentCoordinator(); c.watch([card], 'SUMMARY', start);
    const beforeSave=c.take(start)!; c.invalidate([card],start+1);
    expect(c.settle(beforeSave,response([row({incarnationId:null,generation:'0',publicationRevision:'0',cacheState:'NOT_COLLECTED',textStatus:'NOT_COLLECTED',imageStatus:'NOT_COLLECTED',processingDeadline:null})]),start+2)).toBe(false);
    expect(c.snapshot()).toEqual({}); expect(c.take(start+2)?.cardIds).toEqual([card]);
  });
  it('does not let an old failure erase a new invalidation or unsubscribed response become visible', () => {
    const c=new SharedEnrichmentCoordinator(); const stop=c.watch([card],'DETAIL',start);
    const old=c.take(start)!;c.invalidate([card],start+1);c.fail(old,start+2,'authority');
    const after=c.take(start+2)!;expect(after.projection).toBe('DETAIL');stop();
    expect(c.settle(after,response([row({enrichment:null})],start+2,'DETAIL'),start+3)).toBe(false);
    expect(c.snapshot()).toEqual({});
  });
  it('keeps polling after 40 seconds, then stops the same generation by its absolute budget', () => {
    const c = new SharedEnrichmentCoordinator(); c.watch([card], 'SUMMARY', start);
    let now = start, count = 0;
    for (;;) {
      const dispatch = c.take(now);
      if (dispatch) { count++; c.settle(dispatch, response([row()], now), now); }
      const delay = c.delay(now);
      if (delay === null) break;
      now += Math.max(1, delay);
      expect(count).toBeLessThanOrEqual(42);
    }
    expect(now - start).toBeGreaterThan(40000); expect(now - start).toBeLessThan(330001);
    expect(c.take(start + 400000)).toBeNull();
  });
  it('does not reset generation budgets on reentry; a new generation starts a fresh cycle', () => {
    const c = new SharedEnrichmentCoordinator(); const stop = c.watch([card], 'SUMMARY', start);
    c.settle(c.take(start)!, response([row()]), start);
    stop(); c.watch([card], 'SUMMARY', start + 400000);
    const reopened = c.take(start + 400000)!;
    c.settle(reopened, response([row()], start + 400000), start + 400000);
    expect(c.delay(start + 400000)).toBeNull();
    c.invalidate([card], start + 401000);
    c.settle(c.take(start + 401000)!, response([row({ generation: '2', publicationRevision: '2', processingDeadline: stamp(701000) })], start + 401000), start + 401000);
    expect(c.delay(start + 401000)).toBe(2000);
  });
  it('revalidates terminal NOT_COLLECTED, pauses hidden work and fences late auth results', () => {
    const c = new SharedEnrichmentCoordinator(); c.watch([card], 'SUMMARY', start);
    c.settle(c.take(start)!, response([row({ incarnationId: null, generation: '0', publicationRevision: '0', cacheState: 'NOT_COLLECTED', textStatus: 'NOT_COLLECTED', imageStatus: 'NOT_COLLECTED', processingDeadline: null })]), start);
    expect(c.delay(start)).toBe(60000);
    c.setForeground(false, start); expect(c.snapshot()).toEqual({}); expect(c.take(start + 60000)).toBeNull();
    c.setForeground(true, start + 60000); const late = c.take(start + 60000)!;
    c.reset(); expect(c.settle(late, response([row()]), start + 61000)).toBe(false); expect(c.snapshot()).toEqual({});
  });
  it('preserves per-card URLs while invalidating siblings after a newer publication', () => {
    const c = new SharedEnrichmentCoordinator(); c.watch([card, other], 'SUMMARY', start);
    c.settle(c.take(start)!, response([row(), row({ cardId: other })]), start);
    c.watch([card], 'DETAIL', start + 1000);
    c.settle(c.take(start + 1000)!, response([row({ publicationRevision: '2', enrichment: null })], start + 1000, 'DETAIL'), start + 1000);
    expect(c.take(start + 1000)?.cardIds).toEqual([other]);
    expect(c.snapshot()[other]).toBeUndefined();
  });
  it('uses full request RTT conservatively and removes expired content before resume', () => {
    const c = new SharedEnrichmentCoordinator(); c.watch([card], 'DETAIL', start);
    const dispatch = c.take(start)!;
    const item = row({ cacheState: 'FRESH', textStatus: 'READY', imageStatus: 'EMPTY', processingDeadline: null,
      researchedAt: stamp(), freshUntil: stamp(10000), displayUntil: stamp(20000), enrichment: null });
    c.settle(dispatch, response([item], start, 'DETAIL'), start + 5000);
    c.expire(start + 10000); expect(c.snapshot()[card]?.cacheState).toBe('STALE');
    c.setForeground(false, start + 11000); c.setForeground(true, start + 20000);
    expect(c.snapshot()[card]?.cacheState).toBe('SKIPPED'); expect(c.snapshot()[card]?.displayUntil).toBeNull();
  });
  it('rejects a late lower version from a sibling card and immediately reconciles its own URL', () => {
    const c=new SharedEnrichmentCoordinator();c.watch([card],'DETAIL',start);c.watch([other],'SUMMARY',start);
    const detail=c.take(start)!,summary=c.take(start)!;
    c.settle(detail,response([row({publicationRevision:'2',enrichment:null})],start,'DETAIL'),start+10);
    expect(c.settle(summary,response([row({cardId:other,publicationRevision:'1'})]),start+11)).toBe(false);
    expect(c.snapshot()[other]).toBeUndefined();const read=c.take(start+11)!;expect(read.cardIds).toEqual([other]);
    c.settle(read,response([row({cardId:other,publicationRevision:'2'})],start+1000),start+1010);
    expect(c.snapshot()[other]?.publicationRevision).toBe('2');
  });
  it('does not resurrect a retired incarnation or an older equal-revision observation from a sibling', () => {
    const c=new SharedEnrichmentCoordinator();c.watch([card],'DETAIL',start);c.watch([other],'SUMMARY',start);
    const old=c.take(start)!,oldSibling=c.take(start)!;
    c.settle(old,response([row({enrichment:null})],start,'DETAIL'),start+1);
    c.invalidate([card],start+2);const newer=c.take(start+2)!;
    c.settle(newer,response([row({incarnationId:'40000000-0000-4000-8000-000000000002',enrichment:null})],start+1000,'DETAIL'),start+1001);
    expect(c.settle(oldSibling,response([row({cardId:other})]),start+1002)).toBe(false);
    expect(c.snapshot()[other]).toBeUndefined();
  });
  it('keeps independently authorized images after another component expires and expires all after suspension', () => {
    const c=new SharedEnrichmentCoordinator();c.watch([card],'DETAIL',start);
    const image=(n:number,until:number)=>({id:`50000000-0000-4000-8000-00000000000${n}`,url:'https://api.example.test/synthetic',width:640,height:480,order:n-1,label:`장소 사진 ${n}`,displayUntil:stamp(until)});
    c.settle(c.take(start)!,response([row({cacheState:'FRESH',textStatus:'READY',imageStatus:'READY',processingDeadline:null,researchedAt:stamp(),freshUntil:stamp(5000),displayUntil:stamp(10000),enrichment:null,images:[image(1,10000),image(2,20000),image(3,30000)]})],start,'DETAIL'),start);
    c.expire(start+10000);expect(c.snapshot()[card]?.images.map(v=>v.id)).toEqual([image(2,20000).id,image(3,30000).id]);
    expect(c.snapshot()[card]?.images.map(v=>v.order)).toEqual([0,1]);
    c.setForeground(false,start+11000);c.setForeground(true,start+40000);expect(c.snapshot()[card]?.images).toEqual([]);
  });
  it('purges a removed private card and rejects its already dispatched callback', () => {
    const c=new SharedEnrichmentCoordinator();c.watch([card],'DETAIL',start);
    c.settle(c.take(start)!,response([row({enrichment:null})],start,'DETAIL'),start);
    c.invalidate([card],start+1);const old=c.take(start+1)!;c.forget([card],start+2);
    expect(c.snapshot()).toEqual({});expect(c.settle(old,response([row({enrichment:null})],start+1000,'DETAIL'),start+1001)).toBe(false);
    expect(c.snapshot()).toEqual({});expect(c.take(start+1001)).not.toBeNull();
  });

  it('suppresses sibling content and fences every already-started read even with a higher sequence and equal server second', () => {
    const c = new SharedEnrichmentCoordinator();
    const facts = {schemaVersion: 'pinpop-shared-place-facts.v1', graph: {marker: 'private-test-placeholder'}, freshness: {evaluatedAt: stamp(), staleCitationIds: []}} as unknown as NonNullable<SharedEnrichmentItem['enrichment']>;
    const ready = (id: string) => row({cardId:id,textValidity:{displayUntil:stamp(120000)},cacheState:'FRESH',textStatus:'READY',imageStatus:'EMPTY',processingDeadline:null,researchedAt:stamp(),freshUntil:stamp(60000),displayUntil:stamp(120000),enrichment:facts});
    const stopA=c.watch([card],'DETAIL',start), stopB=c.watch([other],'DETAIL',start);
    c.settle(c.take(start)!,response([ready(card)],start,'DETAIL'),start);
    c.settle(c.take(start)!,response([ready(other)],start,'DETAIL'),start);
    stopA();stopB();c.watch([card],'SUMMARY',start+1);c.invalidate([card],start+1);
    const suppression=c.take(start+1)!;
    c.watch([other],'DETAIL',start+1);const late=c.take(start+1)!;
    expect(late.sequence).toBeGreaterThan(suppression.sequence);
    c.settle(suppression,response([row({textStatus:'SKIPPED',imageStatus:'EMPTY',cacheState:'SKIPPED',processingDeadline:null})],start),start+2);
    expect(c.snapshot()[other]?.enrichment).toBeNull();
    expect(c.settle(late,response([ready(other)],start,'DETAIL'),start+3)).toBe(false);
    expect(c.snapshot()[other]?.enrichment).toBeNull();
    const fresh=c.take(start+3)!;expect(fresh.cardIds).toEqual([other]);
    c.settle(fresh,response([ready(other)],start,'DETAIL'),start+4);
    expect(c.snapshot()[other]?.enrichment).toEqual(facts);
  });

});

it('does not invalidate the library or ping-pong identical terminal suppression reads',()=>{
 const c=new SharedEnrichmentCoordinator(); c.watch([card,other],'SUMMARY',start);
 const skipped=(id:string)=>row({cardId:id,cacheState:'SKIPPED',textStatus:'SKIPPED',imageStatus:'SKIPPED',processingDeadline:null});
 c.settle(c.take(start)!,response([skipped(card),skipped(other)]),start);
 expect(c.take(start)).toBeNull();const version=c.libraryVersion;
 for(let i=1;i<=3;i++){
   const now=start+i*60000;
   c.settle(c.take(now)!,response([skipped(card),skipped(other)],now),now);
   expect(c.take(now)).toBeNull();expect(c.libraryVersion).toBe(version);
 }
});

describe('shared policy and refresh boundary regressions',()=>{
 it('does not turn ordinary pending siblings into revocation or immediate read loops',()=>{
  const c=new SharedEnrichmentCoordinator();c.watch([card,other],'SUMMARY',start);
  c.settle(c.take(start)!,response([row(),row({cardId:other})]),start);
  expect(c.snapshot()[card]?.textStatus).toBe('PENDING');expect(c.snapshot()[other]?.textStatus).toBe('PENDING');
  expect(c.take(start)).toBeNull();expect(c.delay(start)).toBe(2000);
  const next=c.take(start+2000)!;c.settle(next,response([row(),row({cardId:other})],start+2000),start+2000);
  expect(c.take(start+2000)).toBeNull();expect(c.snapshot()[other]?.cacheState).toBe('REFRESHING');
 });
 it('continues the original refresh when old text and images expire before replacement',()=>{
  const c=new SharedEnrichmentCoordinator();c.watch([card],'DETAIL',start);
  const image={id:'50000000-0000-4000-8000-000000000001',url:origin+'/synthetic',width:640,height:480,order:0,label:'장소 사진 1',displayUntil:stamp(1000)};
  c.settle(c.take(start)!,response([row({textStatus:'READY',imageStatus:'PROCESSING',textValidity:{displayUntil:stamp(1000)},researchedAt:stamp(-60000),freshUntil:stamp(-1000),displayUntil:stamp(1000),images:[image],enrichment:null})],start,'DETAIL'),start);
  c.expire(start+1000);const item=c.snapshot()[card]!;
  expect(item.cacheState).toBe('REFRESHING');expect(item.processingDeadline).toBe(stamp(300000));expect(item.imageStatus).toBe('PROCESSING');expect(item.images).toEqual([]);
  expect(c.delay(start+1000)).toBeLessThanOrEqual(1000);expect(c.take(start+2000)).not.toBeNull();
 });
 it('accepts null external limits, ninety-day freshness, and a shorter independent photo limit',()=>{
  const id='50000000-0000-4000-8000-000000000001';
  const item=row({cacheState:'FRESH',textStatus:'READY',imageStatus:'READY',processingDeadline:null,textValidity:{displayUntil:null},researchedAt:stamp(),freshUntil:stamp(7776000000),displayUntil:stamp(60000),images:[{id,url:origin+'/api/v2/saved-place-cards/'+card+'/enrichment/images/'+id,width:640,height:480,order:0,label:'장소 사진 1',displayUntil:stamp(60000)}]});
  expect(()=>parseSharedEnrichmentResponse(JSON.stringify(response([item])),[card],'SUMMARY',origin,epoch)).not.toThrow();
  expect(()=>parseSharedEnrichmentResponse(JSON.stringify(response([{...item,freshUntil:stamp(7776001000)}])),[card],'SUMMARY',origin,epoch)).toThrow();
  const missing={...item};Reflect.deleteProperty(missing,'textValidity');
  expect(()=>parseSharedEnrichmentResponse(JSON.stringify(response([missing])),[card],'SUMMARY',origin,epoch)).toThrow();
 });
});

it.each([[card,other],[other,card]])('keeps sibling photo deadlines after text expires in either card order %s',(a,b)=>{
 const c=new SharedEnrichmentCoordinator();c.watch([a,b],'SUMMARY',start);
 const item=(id:string)=>row({cardId:id,cacheState:'FRESH',textStatus:'READY',imageStatus:'READY',processingDeadline:null,textValidity:{displayUntil:stamp(1000)},researchedAt:stamp(),freshUntil:stamp(500),displayUntil:stamp(1000),images:[{id:'50000000-0000-4000-8000-000000000001',url:origin+'/synthetic',width:640,height:480,order:0,label:'장소 사진 1',displayUntil:stamp(5000)}]});
 c.settle(c.take(start)!,response([item(a),item(b)]),start);c.expire(start+1000);
 expect(c.snapshot()[a]?.images).toHaveLength(1);expect(c.snapshot()[b]?.images).toHaveLength(1);
 c.expire(start+4999);expect(c.snapshot()[a]?.images).toHaveLength(1);expect(c.snapshot()[b]?.images).toHaveLength(1);
 c.expire(start+5000);expect(c.snapshot()[a]?.images).toHaveLength(0);expect(c.snapshot()[b]?.images).toHaveLength(0);
});

it('does not reset polling or library invalidation for already stale content during refresh',()=>{
 const c=new SharedEnrichmentCoordinator();c.watch([card],'SUMMARY',start);
 const stale=row({textStatus:'READY',textValidity:{displayUntil:null},researchedAt:stamp(-7776001000),freshUntil:stamp(-1000)});
 c.settle(c.take(start)!,response([stale]),start);expect(c.take(start)).toBeNull();expect(c.delay(start)).toBe(2000);
 const revision=c.libraryVersion;let now=start,count=1;
 while(c.delay(now)!==null){now+=Math.max(1,c.delay(now)!);const next=c.take(now);if(next){count++;c.settle(next,response([stale],now),now);}expect(count).toBeLessThanOrEqual(42);}
 expect(now-start).toBeGreaterThan(40000);expect(c.libraryVersion).toBe(revision);
});
