import { expect, it, vi } from 'vitest';
import { NativeEnrichmentIntentRequester } from './enrichment-intent-request';
const origin='https://api.pinpop.example',token=`pp_at_v1.${'A'.repeat(43)}`;
const card='30000000-0000-4000-8000-000000000001';
const status={cardId:card,generation:'1',state:'WAITING',jobState:null,textStatus:null,imageStatus:null,
  reason:null,expiresAt:null,nextCheckAt:null,retryAfter:null,canRetry:false,evaluatedAt:'2026-11-11T06:00:00Z'};
const headers={'Cache-Control':'private, no-store','Content-Type':'application/json'};
it('requests the deferred projection and accepts an unexpired durable wait',async()=>{
  const fetch=vi.fn<(_url:unknown,_options?:RequestInit)=>Promise<Response>>().mockResolvedValue(new Response(JSON.stringify({schemaVersion:'enrichment-intents.v2',items:[{...status,
    waitState:'WAITING',firstAcceptedAt:'2026-11-10T00:00:00Z',jobAdmittedAt:null,executionStartedAt:null,executionDeadline:null,terminalAt:null}]}),{headers}));
  const requester=new NativeEnrichmentIntentRequester({apiOrigin:origin,fetch});
  expect(await requester.query(token,[card],new AbortController().signal)).toMatchObject({kind:'success',value:[{state:'WAITING',expiresAt:null}]});
  expect(fetch.mock.calls[0]?.[1]).toMatchObject({body:JSON.stringify({cardIds:[card],projection:'deferred-v2'}),method:'POST',credentials:'omit',redirect:'error'});
});
it('does not fall back to another query or mutation when an old server rejects the projection',async()=>{
  const fetch=vi.fn<(_url:unknown,_options?:RequestInit)=>Promise<Response>>().mockResolvedValue(new Response(JSON.stringify({status:400,code:'REQUEST_INVALID'}),
    {status:400,headers:{...headers,'Content-Type':'application/problem+json'}}));
  const requester=new NativeEnrichmentIntentRequester({apiOrigin:origin,fetch});
  expect(await requester.query(token,[card],new AbortController().signal)).toMatchObject({kind:'problem',status:400});
  expect(fetch).toHaveBeenCalledTimes(1);
});
it('keeps retry status on the exact v1 wire and accepts nullable expiry',async()=>{
  const fetch=vi.fn<(_url:unknown,_options?:RequestInit)=>Promise<Response>>().mockResolvedValue(new Response(JSON.stringify(status),{headers}));
  const requester=new NativeEnrichmentIntentRequester({apiOrigin:origin,fetch});
  expect(await requester.retry(token,card,'1',card,new AbortController().signal)).toMatchObject({kind:'success',value:{expiresAt:null}});
  expect(fetch.mock.calls[0]?.[1]).toMatchObject({body:JSON.stringify({expectedGeneration:'1'}),headers:expect.objectContaining({'Idempotency-Key':card})});
});
