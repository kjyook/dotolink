import { createHash } from 'node:crypto';
import { describe, expect, it, vi } from 'vitest';
import { createOriginScopedAuthStorage } from './auth-origin-storage';
import { NativeAuthVault, NATIVE_AUTH_VAULT_KEY, NATIVE_AUTH_INSTALL_MARKER_KEY } from './auth-vault';
import { NativeAuthRuntime } from './auth-runtime';
import type { NativeAuthApi } from './auth-api';
const now=Date.parse('2026-08-15T07:30:00Z');
const opaque='A'.repeat(43); const fresh='B'.repeat(42)+'A';
const tokens={kind:'session-issued' as const,accessToken:'pp_at_v1.'+fresh,accessExpiresAt:'2026-08-15T07:45:00Z',refreshToken:'pp_rt_v1.'+fresh,refreshIdleExpiresAt:'2026-08-22T07:30:00Z',sessionAbsoluteExpiresAt:'2026-09-14T07:30:00Z'};
const callback='https://dotolink.example/auth/kakao/native';
const legacy=JSON.stringify({schemaVersion:'1',refresh:{refreshToken:'pp_rt_v1.'+opaque,pendingRequestId:null},handoff:{verifier:opaque,returnTarget:'me',createdAt:'2026-08-15T07:30:00Z',signup:null}});
function fixture(values=new Map<string,string>([[NATIVE_AUTH_VAULT_KEY,legacy],[NATIVE_AUTH_INSTALL_MARKER_KEY,'1'],['legacy.job.owner.7','old-job-id']]),origin='https://dotolink.example') {
  const touched:string[]=[];
  const secure={isAvailable:async()=>true,read:async(key:string)=>{touched.push(key);return values.get(key)??null;},write:async(key:string,value:string)=>{touched.push(key);values.set(key,value);},remove:async(key:string)=>{touched.push(key);values.delete(key);}};
  const marker={read:secure.read,write:secure.write};
  const hash=async(bytes:Uint8Array)=>Uint8Array.from(createHash('sha256').update(bytes).digest('hex').match(/../g)!, pair => parseInt(pair, 16));
  const storage=createOriginScopedAuthStorage(origin,secure,marker,hash);const vault=new NativeAuthVault(storage.secureStore,storage.installMarker);
  const api={bootstrap:vi.fn(async()=>({schemaVersion:'1',provider:'kakao',enabled:true,channelReady:true,policy:{termsVersion:'2026-08-01',privacyVersion:'2026-08-01',termsPath:'/legal/terms/2026-08-01',privacyPath:'/legal/privacy/2026-08-01'}})),
    startLogin:vi.fn(async()=>({authorizationUrl:'https://kauth.kakao.com/oauth/authorize?state=opaque&code_challenge=opaque',expiresAt:'2026-08-15T07:40:00Z'})),
    exchangeTicket:vi.fn(async()=>tokens),refresh:vi.fn(async(_request:unknown,_signal?:AbortSignal)=>tokens),confirm:vi.fn(async()=>{expect(values.has([...values.keys()].find(key=>key.endsWith('.'+NATIVE_AUTH_VAULT_KEY))!)).toBe(true);}),
    me:vi.fn(async()=>({schemaVersion:'1',state:'authenticated',provider:'kakao',policyAcceptanceRequired:false,userId:7})),logout:vi.fn(async()=>undefined)};
  const jobs={list:vi.fn(async()=>({kind:'success',data:{jobs:[],nextCursor:null}})),get:vi.fn(async()=>({kind:'not-found'}))};
  const runtime=new NativeAuthRuntime({api:api as unknown as NativeAuthApi,vault,callbackUri:callback,webOrigin:origin,now:()=>now,crypto:{sha256:hash,randomBytes:async length=>new Uint8Array(length)},browser:{openAuthorization:async()=> 'returned',openPolicy:async()=>undefined},savedPlaceRequester:{} as never,savedPlaceDetailRequester:{} as never,extractionJobRequester:jobs as never,placeProducersEnabled:true});
  return {runtime,api,jobs,values,touched,vault};
}
const link=callback+'#ticket=pp_nt_v1.'+fresh+'&return=me';
describe('real vault and runtime across API switch',()=>{
  it('ignores legacy refresh, handoff and same-owner job locator; new login and restart use only new namespace',async()=>{
    const subject=fixture();await subject.runtime.boot();
    expect(subject.runtime.getSnapshot().phase).toBe('anonymous');
    await subject.runtime.handleLink(link);expect(subject.api.refresh).not.toHaveBeenCalled();expect(subject.api.exchangeTicket).not.toHaveBeenCalled();expect(subject.jobs.list).not.toHaveBeenCalled();expect(subject.jobs.get).not.toHaveBeenCalled();
    await subject.runtime.startLogin();expect(subject.runtime.getSnapshot().phase).toBe('login-recovery');
    await Promise.all([subject.runtime.handleLink(link),subject.runtime.handleLink(link)]);
    expect(subject.runtime.getSnapshot().phase).toBe('authenticated');
    const signal=new AbortController().signal;await subject.runtime.requestExtractionJobs({limit:10},signal);await subject.runtime.requestExtractionJob('fresh-job-id',signal);
    expect(subject.jobs.list).toHaveBeenCalledWith(tokens.accessToken,{limit:10},signal);expect(subject.jobs.get).toHaveBeenCalledWith(tokens.accessToken,'fresh-job-id',signal);
    expect(subject.api.exchangeTicket).toHaveBeenCalledOnce();expect(subject.api.confirm).toHaveBeenCalledOnce();
    expect(subject.touched.every(key=>key.startsWith('pinpop.android-root-https.v1.'))).toBe(true);
    expect(subject.values.get(NATIVE_AUTH_VAULT_KEY)).toBe(legacy);expect(subject.values.get('legacy.job.owner.7')).toBe('old-job-id');
    const restarted=fixture(subject.values);await restarted.runtime.boot();expect(restarted.runtime.getSnapshot().phase).toBe('authenticated');
    expect(restarted.api.refresh.mock.calls[0]?.[0]).not.toBe('pp_rt_v1.'+opaque);
    const b=fixture(subject.values,'https://other.test');await b.runtime.boot();expect(b.runtime.getSnapshot().phase).toBe('anonymous');expect(b.api.refresh).not.toHaveBeenCalled();
    await restarted.runtime.logout('current');expect(subject.values.get(NATIVE_AUTH_VAULT_KEY)).toBe(legacy);
    expect(restarted.touched.every(key=>key.startsWith('pinpop.android-root-https.v1.'))).toBe(true);
  });
  it('cold callback resumes only the newly persisted handoff and tolerates foreground callback races',async()=>{
    const warm=fixture();await warm.runtime.boot();await warm.runtime.startLogin();
    const cold=fixture(warm.values);await cold.runtime.boot();
    await Promise.all([cold.runtime.onForeground(),cold.runtime.handleLink(link)]);
    await cold.runtime.handleLink(link);expect(cold.runtime.getSnapshot().phase).toBe('authenticated');expect(cold.api.exchangeTicket).toHaveBeenCalledOnce();
    await cold.runtime.onForeground();expect(cold.api.exchangeTicket).toHaveBeenCalledOnce();expect(cold.values.get(NATIVE_AUTH_VAULT_KEY)).toBe(legacy);
  });
  it('explicit cancellation keeps legacy handoff untouched and refuses late callback',async()=>{
    const subject=fixture();await subject.runtime.boot();await subject.runtime.startLogin();await subject.runtime.cancelLoginRecovery();await subject.runtime.handleLink(link);
    expect(subject.api.exchangeTicket).not.toHaveBeenCalled();expect(subject.values.get(NATIVE_AUTH_VAULT_KEY)).toBe(legacy);
  });
});
