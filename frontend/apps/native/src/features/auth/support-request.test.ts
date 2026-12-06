import {afterEach,describe,expect,it,vi} from 'vitest';
import {NativeSupportRequester,type NativeCommunicationRequest} from './support-request';
const TOKEN='pp_at_v1.'+'A'.repeat(43),ID='abcdef00-0000-4000-8000-000000000001',KEY='support-v1.1792627200000.abcdef00-0000-4000-8000-000000000002';
const BODY=JSON.stringify({schemaVersion:1,category:'BUG',title:'제목',body:'비공개 문의',diagnostics:null});
function response(body:unknown,status=200,extra:Record<string,string>={}) {const text=JSON.stringify(body);return new Response(text,{status,headers:{'Content-Type':'application/json','Cache-Control':'no-store','Referrer-Policy':'no-referrer','Content-Length':String(new TextEncoder().encode(text).length),...extra}});}
afterEach(()=>vi.useRealTimers());
describe('Native announcement/support exact credential boundary',()=>{
 it.each([{kind:'announcements'} as const,{kind:'announcement',id:ID} as const])('omits credentials and Bearer from public %j',async request=>{
  const fetch=vi.fn(async()=>response({schemaVersion:1})),port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch});
  expect((await port.request(TOKEN,request,new AbortController().signal)).kind).toBe('response');const [url,init]=fetch.mock.calls[0]! as unknown as [string,RequestInit];
  expect(url).toBe('https://api.pinpop.example/api/v1/announcements'+(request.kind==='announcements'?'?pageSize=20':'/'+ID));expect(init).toMatchObject({credentials:'omit',cache:'no-store',redirect:'error',method:'GET'});expect(new Headers(init.headers).has('Authorization')).toBe(false);expect(new Headers(init.headers).has('Cookie')).toBe(false);
 });
 it('admits only the exact owner creation path with one frozen body/key',async()=>{
  const fetch=vi.fn(async()=>response({schemaVersion:1},201)),port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch});
  await port.request(TOKEN,{kind:'create-ticket',body:BODY,key:KEY},new AbortController().signal);expect(fetch).toHaveBeenCalledOnce();const [url,init]=fetch.mock.calls[0]! as unknown as [string,RequestInit];
  expect(url).toBe('https://api.pinpop.example/api/v1/support/tickets');expect(init.body).toBe(BODY);expect(new Headers(init.headers).get('Authorization')).toBe('Bearer '+TOKEN);expect(new Headers(init.headers).get('Idempotency-Key')).toBe(KEY);
 });
 it.each([{kind:'ops'},{kind:'ticket',id:'../other'},{kind:'tickets',owner:'other'},{kind:'tickets',cursor:'x&owner=other'},{kind:'create-ticket',body:BODY,key:'bad'},{kind:'tickets',method:'DELETE'}])('rejects closed route injection before HTTP %j',async request=>{
  const fetch=vi.fn(async()=>response({})),port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch});expect((await port.request(TOKEN,request as never,new AbortController().signal)).kind).toBe('transport');expect(fetch).not.toHaveBeenCalled();
 });
 it.each<Record<string,string>>([{'Cache-Control':'public'},{'Referrer-Policy':'unsafe-url'},{'Content-Type':'text/html'},{'Content-Type':'application/json; profile=other'},{'Content-Length':'999999'}])('rejects invalid envelopes and never auto-retries %j',async headers=>{
  const fetch=vi.fn(async()=>response({schemaVersion:1},201,headers)),port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch});expect(await port.request(TOKEN,{kind:'create-ticket',body:BODY,key:KEY},new AbortController().signal)).toEqual({kind:'transport',outcomeUnknown:true});expect(fetch).toHaveBeenCalledOnce();
 });
 it('caps streaming replies and detects fatal UTF8/duplicates',async()=>{
  for(const bytes of [new Uint8Array(262145),new Uint8Array([0xc3,0x28]),new TextEncoder().encode('{"schemaVersion":1,"schemaVersion":1}')]) {
   const fetch=vi.fn(async()=>new Response(bytes,{headers:{'Content-Type':'application/json','Cache-Control':'no-store','Referrer-Policy':'no-referrer'}})),port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch});expect((await port.request(TOKEN,{kind:'tickets'},new AbortController().signal)).kind).toBe('transport');expect(fetch).toHaveBeenCalledOnce();
  }
 });
 it('has an eight-second deadline even when fetch ignores abort and leaves uncertain mutations on the same key',async()=>{
  vi.useFakeTimers();let signal:AbortSignal|undefined;const fetch=vi.fn((_url:unknown,init?:RequestInit)=>{signal=init?.signal??undefined;return new Promise<Response>(()=>{});});const port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch});
  const pending=port.request(TOKEN,{kind:'create-ticket',body:BODY,key:KEY},new AbortController().signal);await vi.advanceTimersByTimeAsync(8000);expect(await pending).toEqual({kind:'transport',outcomeUnknown:true});expect(signal?.aborted).toBe(true);expect(fetch).toHaveBeenCalledOnce();
 });
 it('does not dispatch a pre-aborted request or a private request without credentials',async()=>{
  const fetch=vi.fn(async()=>response({})),port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch}),abort=new AbortController();abort.abort();
  expect(await port.request(TOKEN,{kind:'tickets'},abort.signal)).toEqual({kind:'transport',outcomeUnknown:false});expect(await port.request(null,{kind:'tickets'},new AbortController().signal)).toEqual({kind:'auth-required'});expect(fetch).not.toHaveBeenCalled();
 });
 it('preserves a safe integer Retry-After longer than a day without clamping',async()=>{
  const port=new NativeSupportRequester({apiOrigin:'https://api.pinpop.example',fetch:async()=>response({schemaVersion:1,code:'RATE_LIMITED',field:null},429,{'Retry-After':'172801'})});
  expect(await port.request(TOKEN,{kind:'create-ticket',body:BODY,key:KEY},new AbortController().signal)).toMatchObject({kind:'response',status:429,retryAfterSeconds:172801});
 });
});
