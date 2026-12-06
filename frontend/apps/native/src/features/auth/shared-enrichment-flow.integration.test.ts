import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {afterEach,beforeAll,beforeEach,describe,expect,it,vi} from 'vitest';
import {parseSharedReviewEnrichmentResponse,parseSharedEnrichmentResponse,parseSharedRefreshReceipt,type SharedEnrichmentResponse} from '@pinpop/shared';
import {NativeSharedEnrichmentClient} from './shared-enrichment-client';
const enabled=process.env.PINPOP_SHARED_ENRICHMENT_FLOW_INTEGRATION==='1';
const root=decodeURIComponent(new URL('../../../../../../',import.meta.url).pathname),directory=root+'backend/build/shared-enrichment-flow';
const git=(...args:string[])=>execFileSync('git',args,{cwd:root,encoding:'utf8'}).trim();
type Manifest={schemaVersion:string;sourceSha:string;sourceDirty:boolean;generatedAt:string;runId:string;cardId:string;dataEpoch:string;files:Record<string,string>};
let manifest:Manifest,client:NativeSharedEnrichmentClient|undefined;
const bytes=(name:string)=>new Uint8Array(readFileSync(directory+'/'+name));
const actual=(name:string,projection:'SUMMARY'|'DETAIL'):SharedEnrichmentResponse=>parseSharedReviewEnrichmentResponse(bytes(name),[manifest.cardId],projection,'https://api.example.test',manifest.dataEpoch);
const flush=async()=>{for(let i=0;i<30;i++)await Promise.resolve();};
describe.runIf(enabled)('V35 save/outbox/Rabbit/Worker/owned HTTP → Shared → Native',()=>{
 beforeAll(()=>{
  manifest=JSON.parse(readFileSync(directory+'/manifest.json','utf8'));
  expect(manifest.schemaVersion).toBe('shared-enrichment-flow.v1');expect(manifest.sourceSha).toBe(git('rev-parse','HEAD'));expect(manifest.sourceDirty).toBe(false);expect(git('status','--porcelain','--untracked-files=all')).toBe('');
  expect(Date.now()-Date.parse(manifest.generatedAt)).toBeGreaterThanOrEqual(0);expect(Date.now()-Date.parse(manifest.generatedAt)).toBeLessThan(30*60*1000);
  for(const [name,hash] of Object.entries(manifest.files))expect(createHash('sha256').update(bytes(name)).digest('hex')).toBe(hash);
 });
 beforeEach(()=>{vi.useFakeTimers();vi.setSystemTime(Date.parse(actual('pending-summary.json','SUMMARY').evaluatedAt));});
 afterEach(()=>{client?.setScope(null);client=undefined;vi.useRealTimers();expect(git('rev-parse','HEAD')).toBe(manifest.sourceSha);expect(git('status','--porcelain','--untracked-files=all')).toBe('');});
 it('accepts actual Backend maximum SUMMARY50/DETAIL1 and every refresh receipt, rejecting graph cap plus one',()=>{
  const location=root+'backend/build/shared-enrichment-contract/';
  const fixture=JSON.parse(readFileSync(location+'manifest.json','utf8')) as {sourceSha:string;origin:string;dataEpoch:string;cardIds:string[];requestId:string;files:Record<string,string>};
  expect(fixture.sourceSha).toBe(manifest.sourceSha);
  for(const [name,hash] of Object.entries(fixture.files))expect(createHash('sha256').update(readFileSync(location+name)).digest('hex')).toBe(hash);
  const summary=parseSharedEnrichmentResponse(readFileSync(location+'summary50.json'),fixture.cardIds,'SUMMARY',fixture.origin,fixture.dataEpoch);expect(summary.items).toHaveLength(50);expect(summary.items.every(i=>i.images.length===3)).toBe(true);
  const detailBytes=readFileSync(location+'detail1.json');const detail=parseSharedEnrichmentResponse(detailBytes,[fixture.cardIds[0]!],'DETAIL',fixture.origin,fixture.dataEpoch);expect(detail.items[0]!.enrichment!.graph.facts).toHaveLength(32);expect(detail.items[0]!.enrichment!.graph.keywords).toHaveLength(16);expect(detail.items[0]!.enrichment!.graph.warnings).toHaveLength(512);
  const hostile=JSON.parse(readFileSync(location+'detail1.json','utf8'));hostile.items[0].enrichment.graph.conflicts[0].alternatives[0].value+='x';
  expect(()=>parseSharedEnrichmentResponse(JSON.stringify(hostile),[fixture.cardIds[0]!],'DETAIL',fixture.origin,fixture.dataEpoch)).toThrow();
  for(const decision of ['CACHE_HIT','COOLDOWN','SKIPPED','SCHEDULED','JOINED'])expect(parseSharedRefreshReceipt(readFileSync(location+'refresh-'+decision+'.json'),['SCHEDULED','JOINED'].includes(decision)?202:200,fixture.cardIds[0]!,fixture.requestId,fixture.dataEpoch).decision).toBe(decision);
 });
 it('keeps polling through forty seconds and supplies the same persisted photos to detail and archive',async()=>{
  const start=Date.now();const query=vi.fn(async(_ids:readonly string[],projection:'SUMMARY'|'DETAIL')=>({kind:'success' as const,value:actual((Date.now()-start<40000?'pending-':'ready-')+projection.toLowerCase()+'.json',projection)}));
  const image=vi.fn(async(_card:string,photo:{id:string})=>({kind:'success' as const,value:'data:image/webp;base64,'+globalThis.btoa(Array.from(bytes(photo.id+'.webp'),v=>String.fromCharCode(v)).join(''))}));
  client=new NativeSharedEnrichmentClient({query,image,refresh:vi.fn(async()=>({kind:'transport' as const}))},()=>Date.now());client.setScope('owned-session/'+manifest.dataEpoch);
  const {NativeArchiveListController}=await import('../archive/archive-controller');const {naverLibrary}=await import('./naver-direct-test-fixtures');const base=naverLibrary();
  const list=vi.fn(async()=>({kind:'success' as const,value:{...base,dataEpoch:manifest.dataEpoch,items:[{...base.items[0]!,cardId:manifest.cardId,displayKeywords:client!.snapshot()[manifest.cardId]?.enrichment?.graph.keywords.map(k=>k.text)??[]}]}}));
  const archiveController=new NativeArchiveListController(7,{list,keywords:async()=>({kind:'transport',outcomeUnknown:false}),favorite:async()=>({kind:'transport',outcomeUnknown:false}),remove:async()=>({kind:'transport',outcomeUnknown:false}),recoverAuth:async()=>false,confirmSession:async()=>false,requestAuthHandoff:async()=>{},now:()=>Date.now(),createIdempotencyKey:async()=>manifest.cardId});archiveController.setVisible(true);await flush();
  let libraryVersion=client.coordinator.libraryVersion;const unsubscribe=client.subscribe(()=>{const current=client!.coordinator.libraryVersion;if(current!==libraryVersion){libraryVersion=current;archiveController.invalidateShared();}});
  client.watch([manifest.cardId],'SUMMARY');client.watch([manifest.cardId],'DETAIL');await flush();expect(client.photos([manifest.cardId],'SUMMARY')[manifest.cardId]?.images).toEqual([]);
  await vi.advanceTimersByTimeAsync(40000);await flush();
  const detail=client.photos([manifest.cardId],'DETAIL')[manifest.cardId]!.images,archive=client.photos([manifest.cardId],'SUMMARY')[manifest.cardId]!.images;
  expect(detail.length).toBeGreaterThan(0);expect(archive[0]?.id).toBe(detail[0]?.id);expect(archive[0]?.url).toMatch(/^data:image\/webp;base64,/);expect(image.mock.calls.length).toBeLessThanOrEqual(2);expect(query.mock.calls.length).toBeLessThanOrEqual(15);
  expect(list.mock.calls.length).toBeGreaterThan(1);expect(archiveController.snapshot().items[0]?.cardId).toBe(manifest.cardId);unsubscribe();archiveController.dispose();
  expect(client.snapshot()[manifest.cardId]?.enrichment?.graph.facts.length).toBeGreaterThan(0);client.setScope(null);expect(client.snapshot()).toEqual({});expect(client.photos([manifest.cardId])).toEqual({});
 });
 it('preserves actual old-photo identities after a failed recollection and retains fresh text',async()=>{
  const ready=actual('ready-detail.json','DETAIL'),failed=actual('failed-detail.json','DETAIL');expect(failed.items[0]?.imageStatus).toBe('FAILED');expect(failed.items[0]?.cacheState).toBe('FRESH');expect(failed.items[0]?.images).toEqual(ready.items[0]?.images);
  let state='ready';const image=vi.fn(async(_card:string,photo:{id:string})=>({kind:'success' as const,value:'data:image/webp;base64,'+globalThis.btoa(Array.from(bytes(photo.id+'.webp'),v=>String.fromCharCode(v)).join(''))}));
  client=new NativeSharedEnrichmentClient({query:async(_ids,projection)=>({kind:'success' as const,value:actual(state+'-'+projection.toLowerCase()+'.json',projection)}),image,refresh:async()=>({kind:'transport' as const})},()=>Date.now());client.setScope('owned-session/'+manifest.dataEpoch);client.watch([manifest.cardId],'DETAIL');client.watch([manifest.cardId],'SUMMARY');await flush();const first=client.photos([manifest.cardId],'SUMMARY')[manifest.cardId]!.images[0];
  state='failed';client.invalidate([manifest.cardId]);await flush();expect(client.photos([manifest.cardId],'SUMMARY')[manifest.cardId]!.images[0]).toEqual(first);expect(client.snapshot()[manifest.cardId]?.imageStatus).toBe('FAILED');expect(client.snapshot()[manifest.cardId]?.enrichment?.graph.facts.length).toBeGreaterThan(0);
 });
});
