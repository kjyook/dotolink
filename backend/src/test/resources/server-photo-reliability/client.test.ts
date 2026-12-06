import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import {afterEach,beforeAll,expect,it,vi} from 'vitest';
import {parseSharedReviewEnrichmentResponse} from '../../../../../frontend/packages/shared/src/shared-place-enrichment/contract';
import {NativeSharedEnrichmentClient} from '../../../../../frontend/apps/native/src/features/auth/shared-enrichment-client';
const directory='backend/build/server-photo-reliability/';
const manifest=JSON.parse(readFileSync(directory+'manifest.json','utf8'));
const read=(state:string,projection:'SUMMARY'|'DETAIL')=>parseSharedReviewEnrichmentResponse(readFileSync(directory+state+'-'+projection.toLowerCase()+'.json'),[manifest.cardId],projection,'https://api.example.test',manifest.dataEpoch);
let client:NativeSharedEnrichmentClient|undefined;
const flush=async()=>{for(let i=0;i<40;i++)await Promise.resolve();};
beforeAll(()=>{for(const [name,hash] of Object.entries(manifest.files))expect(createHash('sha256').update(readFileSync(directory+name)).digest('hex')).toBe(hash);});
afterEach(()=>{client?.setScope(null);client=undefined;vi.useRealTimers();});
it('accepts actual server full/repair, original graph and small photos in SUMMARY/DETAIL',()=>{
 for(const projection of ['SUMMARY','DETAIL'] as const){
  for(const state of ['full-pending','failed','repair-pending','ready','revoked'])expect(read(state,projection).items).toHaveLength(1);
  const pending=read('repair-pending',projection).items[0]!;expect(pending.cacheState).toBe('REFRESHING');expect(pending.textStatus).toMatch(/READY|PARTIAL/);expect(pending.imageStatus).toBe('PENDING');
  expect(Date.parse(pending.processingDeadline!)-Date.parse(read('repair-pending',projection).evaluatedAt)).toBeGreaterThan(1190000);
  const ready=read('ready',projection).items[0]!;expect(ready.images).toHaveLength(1);expect(ready.images[0]!.width).toBe(160);expect(ready.researchedAt).toBe(pending.researchedAt);expect(ready.freshUntil).toBe(pending.freshUntil);
  expect(read('revoked',projection).items[0]!.images).toEqual([]);
 }
 expect(read('ready','DETAIL').items[0]!.enrichment!.graph).toEqual(read('repair-pending','DETAIL').items[0]!.enrichment!.graph);
});
it('existing parser accepts resized narrow dimensions on a derived server response',()=>{
 for(const projection of ['SUMMARY','DETAIL'] as const)for(const width of [102,128,256]){
  const response=JSON.parse(readFileSync(directory+'ready-'+projection.toLowerCase()+'.json','utf8'));
  response.items[0].images[0].width=width;response.items[0].images[0].height=1280;
  const parsed=parseSharedReviewEnrichmentResponse(JSON.stringify(response),[manifest.cardId],projection,'https://api.example.test',manifest.dataEpoch);
  expect(parsed.items[0]!.images[0]!.width).toBe(width);expect(parsed.items[0]!.images[0]!.height).toBe(1280);
 }
});
it('current Native polling stops by 330 seconds and a real reopen obtains late success',async()=>{
 vi.useFakeTimers();vi.setSystemTime(Date.parse(read('repair-pending','DETAIL').evaluatedAt));let state='repair-pending';
 const query=vi.fn(async(_ids:readonly string[],projection:'SUMMARY'|'DETAIL')=>({kind:'success' as const,value:read(state,projection)}));
 const image=vi.fn(async()=>({kind:'success' as const,value:'data:image/webp;base64,UklGRg=='}));
 client=new NativeSharedEnrichmentClient({query,image,refresh:async()=>({kind:'transport' as const})},()=>Date.now());client.setScope('session/'+manifest.dataEpoch);const stop=client.watch([manifest.cardId],'DETAIL');await flush();
 await vi.advanceTimersByTimeAsync(331000);await flush();const count=query.mock.calls.length;expect(count).toBeLessThanOrEqual(42);expect(count).toBeGreaterThan(1);
 await vi.advanceTimersByTimeAsync(400000);await flush();expect(query).toHaveBeenCalledTimes(count);
 expect(client.snapshot()[manifest.cardId]?.imageStatus).toBe('PENDING');state='ready';stop();client.watch([manifest.cardId],'DETAIL');await flush();expect(client.snapshot()[manifest.cardId]?.imageStatus).toBe('READY');expect(image).toHaveBeenCalledTimes(1);
});
