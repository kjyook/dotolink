import {describe,expect,it,vi} from 'vitest';
import {NativeSupportController,type NativeSupportPort} from './model';
import type {NativeCommunicationRequest,NativeCommunicationResponse} from '../auth';
const ID='71000000-0000-4000-8000-000000000001',OTHER='71000000-0000-4000-8000-000000000002';
const receivedAt='2026-10-22T00:00:00.000Z',expiresAt=new Date(Date.parse(receivedAt)+90*86400000).toISOString();
const receipt={schemaVersion:1,ticketId:ID,ticketNumber:'SUP-ABCDEFGH2345',receivedAt,expiresAt};
const summary={ticketId:ID,ticketNumber:receipt.ticketNumber,receivedAt,expiresAt,category:'BUG',title:'합성 문의',replyState:'WAITING_FOR_REPLY'};
const detail={...summary,schemaVersion:1,body:'비공개 본문',diagnostics:null,reply:null};
const ok=(body:unknown,status=200):NativeCommunicationResponse=>({kind:'response',status,body,retryAfterSeconds:null});
const problem=(code:string,status:number,retryAfterSeconds:number|null=null):NativeCommunicationResponse=>({kind:'response',status,body:{schemaVersion:1,code,field:null},retryAfterSeconds});
function deferred<T>() {let resolve!:(value:T)=>void;const promise=new Promise<T>(r=>{resolve=r;});return {promise,resolve};}
function fixture() {
 let owner=1,ready=true,now=Date.parse(receivedAt),keys=0;
 const request=vi.fn<NativeSupportPort['request']>().mockResolvedValue(ok(receipt,201));
 const diagnostics=vi.fn(()=>({platform:'IOS' as const,appVersion:'1.2.3',buildVersion:'40',osMajor:27,screen:'MY_PAGE' as const}));
 const createKey=vi.fn(async()=>`support-v1.${now}.71000000-0000-4000-8000-${String(++keys).padStart(12,'0')}`);
 const port:NativeSupportPort={currentOwner:()=>owner,ready:()=>ready,now:()=>now,createKey,diagnostics,request};
 const controller=new NativeSupportController(port,owner);controller.open();
 return {controller,request,diagnostics,createKey,owner:(value:number)=>{owner=value;},ready:(value:boolean)=>{ready=value;controller.setReady(value);},time:(value:number)=>{now=value;}};
}
const draft=(c:NativeSupportController)=>c.draft({title:'  제목 😀  ',body:'  첫째\r\n둘째  '});
const flush=async()=>{for(let i=0;i<5;i++)await Promise.resolve();};
describe('Native support session memory and recovery',()=>{
 it('coalesces repeated submit and normalizes the one frozen payload before the first dispatch',async()=>{
  const f=fixture(),pending=deferred<NativeCommunicationResponse>();f.request.mockReturnValue(pending.promise);draft(f.controller);
  const first=f.controller.submit();expect(f.controller.submit()).toBe(first);await flush();expect(f.request).toHaveBeenCalledOnce();expect(f.createKey).toHaveBeenCalledOnce();
  expect(JSON.parse((f.request.mock.calls[0]![0] as Extract<NativeCommunicationRequest,{kind:'create-ticket'}>).body)).toEqual({schemaVersion:1,category:'BUG',title:'제목 😀',body:'첫째\n둘째',diagnostics:null});expect(f.diagnostics).not.toHaveBeenCalled();
  pending.resolve(ok(receipt,201));await first;expect(f.controller.snapshot()).toMatchObject({view:'receipt',busy:false,uncertain:false,receipt,draft:{title:'',body:''}});
 });
 it('keeps the exact body/key after unknown outcome, close and reopen without an automatic retry',async()=>{
  const f=fixture();f.request.mockResolvedValueOnce({kind:'transport',outcomeUnknown:true}).mockResolvedValue(ok(receipt,201));draft(f.controller);await f.controller.submit();
  const original=f.request.mock.calls[0]![0];f.controller.draft({body:'바뀌면 안 됨'});f.controller.close();f.controller.open();expect(f.request).toHaveBeenCalledOnce();expect(f.controller.snapshot()).toMatchObject({open:true,uncertain:true,view:'compose'});expect(f.controller.snapshot().draft.body).toContain('첫째');
  await f.controller.submit();expect(f.request.mock.calls[1]![0]).toEqual(original);expect(f.createKey).toHaveBeenCalledOnce();expect(f.controller.snapshot().view).toBe('receipt');
 });
 it('cannot discard a live uncertain mutation through either clear entry point or reopen to create a new key',async()=>{
  const f=fixture();f.request.mockResolvedValueOnce({kind:'transport',outcomeUnknown:true}).mockResolvedValue(ok(receipt,201));draft(f.controller);await f.controller.submit();const original=f.request.mock.calls[0]![0];
  expect(f.controller.canClear()).toBe(false);f.controller.clear();expect(f.controller.snapshot().confirm).toBeNull();f.controller.confirmClear();f.controller.close();f.controller.open();f.controller.draft({title:'다른 접수로 바꾸기'});
  expect(f.controller.snapshot()).toMatchObject({uncertain:true,draft:{title:'  제목 😀  '}});expect(f.controller.locked()).toBe(true);await f.controller.submit();expect(f.request.mock.calls[1]![0]).toEqual(original);expect(f.createKey).toHaveBeenCalledOnce();expect(f.controller.snapshot().view).toBe('receipt');
 });
 it('publishes no reopened UI when a same-owner pending POST finishes after dismiss',async()=>{
  const f=fixture(),pending=deferred<NativeCommunicationResponse>();f.request.mockReturnValue(pending.promise);draft(f.controller);const p=f.controller.submit();await flush();f.controller.close();pending.resolve(ok(receipt,201));await p;
  expect(f.controller.snapshot()).toMatchObject({open:false,view:'receipt',receipt});f.controller.open();expect(f.controller.snapshot().view).toBe('receipt');
 });
 it('requires an explicit reset after the receipt window expires and never sends another key silently',async()=>{
  const f=fixture();f.request.mockResolvedValue(problem('IDEMPOTENCY_EXPIRED',410));draft(f.controller);await f.controller.submit();expect(f.controller.snapshot()).toMatchObject({expired:true,uncertain:true});await f.controller.submit();expect(f.request).toHaveBeenCalledOnce();
  f.controller.list();f.request.mockResolvedValue(ok({schemaVersion:1,items:[],nextCursor:null}));await f.controller.refresh();f.controller.compose();expect(f.controller.locked()).toBe(true);f.controller.clear();expect(f.controller.snapshot().confirm).toBe('clear');f.controller.confirmClear();expect(f.controller.snapshot()).toMatchObject({expired:false,uncertain:false,draft:{title:'',body:''}});expect(f.controller.locked()).toBe(false);
 });
 it('keeps a long Retry-After without a timer or auto submission',async()=>{
  const f=fixture();f.request.mockResolvedValue(problem('RATE_LIMITED',429,172801));draft(f.controller);await f.controller.submit();const request=f.request.mock.calls[0]![0];await f.controller.submit();f.time(Date.parse(receivedAt)+172800000);await f.controller.submit();expect(f.request).toHaveBeenCalledOnce();
  f.time(Date.parse(receivedAt)+172801000);f.request.mockResolvedValue(ok(receipt,201));await f.controller.submit();expect(f.request.mock.calls[1]![0]).toEqual(request);
 });
 it('unlocks only a known rejected validation attempt and gives the edited submission a fresh key',async()=>{
  const f=fixture();f.request.mockResolvedValueOnce(problem('INVALID_REQUEST',400)).mockResolvedValue(ok(receipt,201));draft(f.controller);await f.controller.submit();expect(f.controller.locked()).toBe(false);f.controller.draft({title:'수정 제목'});await f.controller.submit();expect(f.createKey).toHaveBeenCalledTimes(2);expect(f.request.mock.calls[1]![0]).not.toEqual(f.request.mock.calls[0]![0]);
 });
 it.each(['FEATURE_UNAVAILABLE','WRITE_DISABLED'])('keeps the draft editable and discardable after an initial definitive %s rejection',async code=>{
  const f=fixture();f.request.mockResolvedValueOnce(problem(code,503)).mockResolvedValue(ok(receipt,201));draft(f.controller);const original=f.controller.snapshot().draft;await f.controller.submit();
  expect(f.controller.snapshot()).toMatchObject({draft:original,busy:false,uncertain:false,expired:false,view:'compose'});expect(f.controller.locked()).toBe(false);expect(f.controller.canClear()).toBe(true);expect(f.request).toHaveBeenCalledOnce();
  f.controller.draft({title:'거절 뒤 수정한 제목'});await f.controller.submit();expect(f.createKey).toHaveBeenCalledTimes(2);const first=f.request.mock.calls[0]![0] as {body:string;key:string},second=f.request.mock.calls[1]![0] as {body:string;key:string};expect(second.key).not.toBe(first.key);expect(JSON.parse(second.body).title).toBe('거절 뒤 수정한 제목');expect(f.controller.snapshot().view).toBe('receipt');
 });
 it.each(['FEATURE_UNAVAILABLE','WRITE_DISABLED'])('can explicitly discard an initial %s rejection without another POST',async code=>{
  const f=fixture();f.request.mockResolvedValue(problem(code,503));draft(f.controller);await f.controller.submit();f.controller.clear();expect(f.controller.snapshot().confirm).toBe('clear');f.controller.confirmClear();expect(f.controller.snapshot()).toMatchObject({draft:{title:'',body:''},uncertain:false});expect(f.request).toHaveBeenCalledOnce();
 });
 it.each(['FEATURE_UNAVAILABLE','WRITE_DISABLED','TEMPORARILY_UNAVAILABLE'])('does not erase a preceding unknown result when recovery receives %s',async code=>{
  const f=fixture();f.request.mockResolvedValueOnce({kind:'transport',outcomeUnknown:true}).mockResolvedValueOnce(problem(code,503)).mockResolvedValue(ok(receipt,201));draft(f.controller);await f.controller.submit();const original=f.request.mock.calls[0]![0];await f.controller.submit();
  expect(f.controller.snapshot().uncertain).toBe(true);expect(f.controller.locked()).toBe(true);expect(f.controller.canClear()).toBe(false);f.controller.clear();f.controller.confirmClear();f.controller.draft({title:'다른 접수로 바뀌면 안 됨'});f.controller.close();f.controller.open();expect(f.request).toHaveBeenCalledTimes(2);expect(f.createKey).toHaveBeenCalledOnce();
  await f.controller.submit();expect(f.request.mock.calls.map(call=>call[0])).toEqual([original,original,original]);expect(f.createKey).toHaveBeenCalledOnce();expect(f.controller.snapshot().view).toBe('receipt');
 });
 it('retains body and key when a temporary transaction failure cannot prove commit outcome',async()=>{
  const f=fixture();f.request.mockResolvedValueOnce(problem('TEMPORARILY_UNAVAILABLE',503)).mockResolvedValue(ok(receipt,201));draft(f.controller);await f.controller.submit();expect(f.controller.snapshot().uncertain).toBe(true);expect(f.controller.locked()).toBe(true);expect(f.controller.canClear()).toBe(false);const original=f.request.mock.calls[0]![0];await f.controller.submit();expect(f.request.mock.calls[1]![0]).toEqual(original);expect(f.createKey).toHaveBeenCalledOnce();
 });
 it('does not truncate Unicode and blocks invalid input before creating a key or requesting diagnostics',async()=>{
  const f=fixture();f.controller.draft({title:'😀'.repeat(81),body:'내용',diagnostics:true});await f.controller.submit();expect(f.controller.snapshot().field).toBe('title');expect(f.createKey).not.toHaveBeenCalled();expect(f.request).not.toHaveBeenCalled();
  f.controller.draft({title:'😀'.repeat(80),body:'😀'.repeat(5000)});await f.controller.submit();expect(f.request).toHaveBeenCalledOnce();expect(f.diagnostics).toHaveBeenCalledOnce();const payload=JSON.parse((f.request.mock.calls[0]![0] as {body:string}).body);expect([...payload.body]).toHaveLength(5000);expect(payload.diagnostics).toEqual(f.diagnostics.mock.results[0]!.value);
 });
 it('preserves input when moving to my tickets and prompts before closing a dirty composition',async()=>{
  const f=fixture();draft(f.controller);f.controller.requestClose();expect(f.controller.snapshot()).toMatchObject({open:true,confirm:'close'});f.controller.cancelConfirm();f.request.mockResolvedValue(ok({schemaVersion:1,items:[],nextCursor:null}));f.controller.list();await f.controller.refresh();f.controller.compose();expect(f.controller.snapshot().draft.title).toContain('제목');f.controller.requestClose();f.controller.close();f.controller.open();expect(f.controller.snapshot().draft.title).toContain('제목');
 });
 it('coalesces refresh and aborts the old list before detail; stale ignored responses cannot overwrite detail',async()=>{
  const f=fixture(),list=deferred<NativeCommunicationResponse>();f.request.mockReturnValueOnce(list.promise).mockResolvedValue(ok(detail));f.controller.list();const a=f.controller.refresh(),b=f.controller.refresh();expect(a).toBe(b);expect(f.request).toHaveBeenCalledOnce();const oldSignal=f.request.mock.calls[0]![1];
  f.controller.detail(ID);await f.controller.refresh();expect(oldSignal.aborted).toBe(true);list.resolve(ok({schemaVersion:1,items:[summary],nextCursor:null}));await a;expect(f.controller.snapshot()).toMatchObject({view:'detail',detail,items:[]});
 });
 it('refreshes the current detail after foreground recovery and discards the previous generation',async()=>{
  const f=fixture(),pending=deferred<NativeCommunicationResponse>();f.request.mockReturnValueOnce(pending.promise).mockResolvedValue(ok({...detail,replyState:'REPLIED',reply:{body:'운영팀 답변',publishedAt:receivedAt,authorLabel:'운영팀'}}));f.controller.detail(ID);f.ready(false);expect(f.request.mock.calls[0]![1].aborted).toBe(true);f.ready(true);await f.controller.refresh();pending.resolve(ok(detail));await flush();expect(f.controller.snapshot().detail?.reply?.body).toBe('운영팀 답변');
 });
 it('discards hidden read completion and refreshes the same visible detail when presented again without losing a pending mutation',async()=>{
  const f=fixture(),p=deferred<NativeCommunicationResponse>();f.request.mockReturnValueOnce(p.promise).mockResolvedValue(ok(detail));f.controller.detail(ID);const old=f.controller.refresh();f.controller.setPresented(false);expect(f.request.mock.calls[0]![1].aborted).toBe(true);p.resolve(ok({...detail,body:'숨겨진 이전 원문'}));await old;expect(f.controller.snapshot().detail).toBeNull();await f.controller.refresh();expect(f.request).toHaveBeenCalledOnce();f.controller.setPresented(true);await f.controller.refresh();expect(f.controller.snapshot().detail?.body).toBe('비공개 본문');
  f.controller.compose();draft(f.controller);f.request.mockResolvedValue({kind:'transport',outcomeUnknown:true});await f.controller.submit();const attempt=f.request.mock.calls.at(-1)![0];f.controller.setPresented(false);f.controller.setPresented(true);f.request.mockResolvedValue(ok(receipt,201));await f.controller.submit();expect(f.request.mock.calls.at(-1)![0]).toEqual(attempt);
 });
 it('retains a usable page if the next page repeats an earlier ticket',async()=>{
  const f=fixture();f.request.mockResolvedValueOnce(ok({schemaVersion:1,items:[summary],nextCursor:'YQ'})).mockResolvedValue(ok({schemaVersion:1,items:[summary],nextCursor:null}));f.controller.list();await f.controller.refresh();f.controller.next();await flush();expect(f.controller.snapshot().items).toEqual([summary]);expect(f.controller.snapshot().error).not.toBeNull();
 });
 it('rejects mismatched owner details and preserves specific absent/expired errors',async()=>{
  const f=fixture();f.request.mockResolvedValue(ok({...detail,ticketId:OTHER}));f.controller.detail(ID);await f.controller.refresh();expect(f.controller.snapshot().detail).toBeNull();f.request.mockResolvedValue(problem('NOT_FOUND',404));await f.controller.refresh();expect(f.controller.snapshot().error).toContain('보관 기간');
 });
 it('disposes draft/key, aborts the in-flight request and discards late owner A completion',async()=>{
  const f=fixture(),pending=deferred<NativeCommunicationResponse>();f.request.mockReturnValue(pending.promise);draft(f.controller);const p=f.controller.submit();await flush();const signal=f.request.mock.calls[0]![1];f.owner(2);f.controller.dispose();expect(signal.aborted).toBe(true);pending.resolve(ok(receipt,201));await p;expect(f.controller.snapshot()).toMatchObject({open:false,receipt:null,draft:{title:'',body:''}});f.controller.open();await f.controller.submit();expect(f.request).toHaveBeenCalledOnce();
 });
 it('closes detail through list on Back while the close affordance dismisses the whole modal',async()=>{
  const f=fixture();f.request.mockResolvedValue(ok(detail));f.controller.detail(ID);await f.controller.refresh();f.request.mockResolvedValue(ok({schemaVersion:1,items:[],nextCursor:null}));f.controller.back();await f.controller.refresh();expect(f.controller.snapshot().view).toBe('list');f.controller.requestClose();expect(f.controller.snapshot().open).toBe(false);
 });
});
