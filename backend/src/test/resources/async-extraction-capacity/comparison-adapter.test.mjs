import test from 'node:test';import assert from 'node:assert/strict';import {assertPriorWindows,budgetCaps,checkInput} from './comparison-adapter.mjs';
const caps={apify:100,gemini:100,kakao:1000,naverLocal:3000,naverGeocode:0,tavilyBasicCredits:1000};
const row={utcHour:100,caps,used:{apify:95,gemini:95,kakao:0,naverLocal:2850,naverGeocode:0,tavilyBasicCredits:950},
 createdAt:'2026-10-17T00:00:00.000000Z',updatedAt:'2026-10-17T00:10:00.000000Z'};
test('arm quota carry cannot reset old usage caps or original timestamps',()=>{
 assertPriorWindows([row],[structuredClone(row)],caps);
 assertPriorWindows([row],[structuredClone(row)],Object.fromEntries(Object.entries(caps).reverse()));
 const micro=structuredClone(row);micro.updatedAt="2026-10-17T00:10:00.000009Z";const older=structuredClone(micro);older.updatedAt="2026-10-17T00:10:00.000008Z";assert.throws(()=>assertPriorWindows([micro],[older],caps));
 for(const mutation of [rows=>rows.pop(),rows=>rows[0].used.apify=0,rows=>rows[0].used.tavilyBasicCredits=0,
 rows=>rows[0].caps.naverLocal=9000,rows=>rows[0].createdAt='2026-10-17T00:11:00Z',rows=>rows[0].updatedAt='2026-10-17T00:01:00Z']){
  const rows=[structuredClone(row)];mutation(rows);assert.throws(()=>assertPriorWindows([row],rows,caps));
 }
 assert.throws(()=>budgetCaps({...caps,apify:101}));assert.throws(()=>budgetCaps({...caps,naverGeocode:1}));
});
test('pure source check does not read keys or grant current public status',()=>{
 const input={url:'https://www.instagram.com/p/Fixture000/',rightsReference:'synthetic-format-only',rightsExpiresAt:'2099-01-01T00:00:00Z'};
 assert.equal(checkInput(input,{version:3}).allowed,true);
 for(const mutation of [{url:input.url+'#fragment'},{rightsReference:'Pending'},{rightsExpiresAt:'2099-01-01'},{url:'http://www.instagram.com/p/Fixture000/'}])
 assert.throws(()=>checkInput({...input,...mutation},{version:3}));
});

import {mkdtempSync,mkdirSync,writeFileSync,rmSync,linkSync,unlinkSync,realpathSync} from 'node:fs';
import {tmpdir} from 'node:os';import {join} from 'node:path';import {assertStatePaths} from './comparison-adapter.mjs';
test('state writes cannot alias admin plan manifest checkpoint or another session',()=>{
 const root=realpathSync(mkdtempSync(join(tmpdir(),'w5-state-path-')));try{
  const stateDirectory=join(root,'state');mkdirSync(stateDirectory,{mode:0o700});
  const sessionPaths=Array.from({length:12},(_,i)=>join(stateDirectory,`session-${i}.json`)),quotaCheckpoint=join(stateDirectory,'quota.json');
  for(const file of [...sessionPaths,quotaCheckpoint])writeFileSync(file,'{}',{mode:0o600});
  const t={stateDirectory,sessionPaths,quotaCheckpoint,admin:{path:join(root,'admin.json')},planPath:join(root,'plan.json'),
    manifest:{path:join(root,'manifest.json')},proofDirectory:join(root,'proof')};assertStatePaths(t);
  for(const mutate of [x=>x.sessionPaths[0]=x.admin.path,x=>x.sessionPaths[0]=x.quotaCheckpoint,x=>x.sessionPaths[1]=x.sessionPaths[0],
    x=>x.admin.path=x.sessionPaths[0],x=>x.planPath=x.sessionPaths[0],x=>x.manifest.path=x.quotaCheckpoint]){
    const value=structuredClone(t);mutate(value);assert.throws(()=>assertStatePaths(value));
  }
  unlinkSync(sessionPaths[1]);linkSync(sessionPaths[0],sessionPaths[1]);assert.throws(()=>assertStatePaths(t));
 }finally{rmSync(root,{recursive:true,force:true});}
});

import {createServer} from 'node:http';import {apiRequest} from './comparison-adapter.mjs';
test('real progress is the same v3 job GET with stages-v1 header and neutral-v2 contract',async()=>{
 const server=createServer((req,res)=>{assert.equal(req.url,'/api/v3/extraction-jobs/11111111-1111-4111-8111-111111111111');assert.equal(req.headers['x-pinpop-extraction-progress'],'stages-v1');assert.equal(req.headers['x-pinpop-place-contract'],'neutral-v2');res.end('{}');});
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
 try{const origin=`http://127.0.0.1:${server.address().port}`;assert.equal((await apiRequest(origin,'/api/v3/extraction-jobs/11111111-1111-4111-8111-111111111111',{progress:true,contract:'neutral-v2'})).status,200);
  await assert.rejects(apiRequest(origin,'/api/v3/extraction-jobs/11111111-1111-4111-8111-111111111111/progress',{progress:true}));
 }finally{await new Promise(resolve=>server.close(resolve));}
});

import {targetRows} from './comparison-adapter.mjs';import {createHash} from 'node:crypto';import {chmodSync,symlinkSync} from 'node:fs';
test('large arm inventory uses a private hash-bound file without relaxing the IPC limit',()=>{
 const directory=realpathSync(mkdtempSync(join(tmpdir(),'w5-arm-inventory-'))),path=join(directory,'arms.json');
 const rows=Array.from({length:14},(_,i)=>({id:'arm-'+i,targetId:'target-'+i})),raw=JSON.stringify(rows);
 const descriptor={path,sha256:createHash('sha256').update(raw).digest('hex'),count:14};
 try{writeFileSync(path,raw,{mode:0o600});assert.deepEqual(targetRows({arms:descriptor}),rows);
  assert.throws(()=>targetRows({arms:{...descriptor,count:13}}));assert.throws(()=>targetRows({arms:{...descriptor,sha256:'0'.repeat(64)}}));
  chmodSync(path,0o644);assert.throws(()=>targetRows({arms:descriptor}));chmodSync(path,0o600);
  const link=join(directory,'link.json');linkSync(path,link);assert.throws(()=>targetRows({arms:descriptor}));unlinkSync(link);
  unlinkSync(path);symlinkSync(join(directory,'missing'),path);assert.throws(()=>targetRows({arms:descriptor}));
 }finally{rmSync(directory,{recursive:true,force:true});}
});

import {waitForArmDrain} from './comparison-adapter.mjs';
test('next arm waits for actual zero counters and never treats ended process or stale sample as drain',async()=>{
 const zero={rabbit:{ready:0,unacked:0},counts:{permits:0,demands:0,flights:0,jobs:0}};
 let reads=0;const observed=await waitForArmDrain(async()=>++reads===1?{...zero,rabbit:{ready:0,unacked:1}}:zero);
 assert.equal(reads,2);assert.equal(observed.first.rabbit.unacked,1);assert.equal(observed.last.rabbit.unacked,0);
 assert.equal(observed.samples,2);
 await assert.rejects(waitForArmDrain(async()=>({...zero,counts:{...zero.counts,permits:1}}),{deadlineNs:process.hrtime.bigint()+20_000_000n}));
 await assert.rejects(waitForArmDrain(async()=>({...zero,rabbit:{ready:null,unacked:0}})));
 const stopped=new AbortController();stopped.abort();reads=0;
 await assert.rejects(waitForArmDrain(async()=>{reads++;return zero;},{signal:stopped.signal}));assert.equal(reads,0);
});

test('late zero and abort during read cannot authorize another arm; failure keeps observed counters',async()=>{
 const zero={rabbit:{ready:0,unacked:0},counts:{permits:0,demands:0,flights:0,jobs:0}};
 await assert.rejects(waitForArmDrain(async()=>{await new Promise(resolve=>setTimeout(resolve,30));return zero;},
  {deadlineNs:process.hrtime.bigint()+10_000_000n}),error=>error.drainObservation.confirmed===false&&error.drainObservation.samples===1);
 const stopped=new AbortController();
 await assert.rejects(waitForArmDrain(async()=>{stopped.abort();return zero;},{signal:stopped.signal}),
  error=>error.drainObservation.confirmed===false&&error.drainObservation.last.rabbit.unacked===0);
 await assert.rejects(waitForArmDrain(async()=>({...zero,rabbit:{ready:0,unacked:1}}),{deadlineNs:process.hrtime.bigint()+10_000_000n}),
  error=>error.drainObservation.confirmed===false&&error.drainObservation.first.rabbit.unacked===1);
});

import {bindingDigest,verifyAccount} from './comparison-adapter.mjs';
const accountFields=['scope','profile','eligible','retentionVerified','externalUsageKnown','noOverageVerified',
 'availableMicrousd','availableCalls','availableConcurrency','availableUsageMicrounits'];
const w5CreditProfile='apify-w5-free-account-credit-cap-v1',w5ValidityMs=(21600+300)*1000;
function accountFixture(now,{provider='apify',profile=w5CreditProfile,validityMs=w5ValidityMs}={}){
 const raw=provider==='naver-local'?JSON.stringify({clientId:'synthetic-id',clientSecret:'synthetic-secret'}):'synthetic-account-fixture';
 const policy={profile,eligibility:'synthetic-reviewed-reference-only',identity:{method:'reviewed-binding',endpoint:'reviewed-binding-digest',responseFields:[...accountFields]},
  callCostMicrousd:1000,callChargedMicrousd:0,controlChargedMicrousd:0,limits:{chargedMicrousd:0}};
 const evidence={version:3,provider,credentialSha256:createHash('sha256').update(raw).digest('hex'),eligibilityReference:policy.eligibility,
  verifiedAt:new Date(now-1).toISOString(),validUntil:new Date(now+validityMs).toISOString(),policySha256:'',
  httpAdditionalChargeZeroVerified:true,actorHardCapVerified:true,actorNoOverageVerified:true,
  scope:'synthetic-account-scope',profile,eligible:true,retentionVerified:true,externalUsageKnown:true,noOverageVerified:true,
  availableMicrousd:5000000,availableCalls:99,availableConcurrency:4,availableUsageMicrounits:0};
 return{provider,raw,policy,evidence};
}
function boundAccount(value){
 value.evidence.policySha256=bindingDigest({...value.policy,identity:{...value.policy.identity,endpoint:'reviewed-binding-digest'}});
 value.policy.identity.endpoint=`sha256:${bindingDigest(value.evidence)}`;
 return{provider:value.provider,policy:value.policy,credential:JSON.stringify({credential:value.raw,accountEvidence:value.evidence})};
}
async function fixedAccountClock(callback){
 const original=Date.now,now=Date.parse('2026-10-20T00:00:00Z');Date.now=()=>now;
 try{await callback(now);}finally{Date.now=original;}
}
test('only exact W5 Apify evidence uses the approved six-hour run plus cleanup horizon',async()=>fixedAccountClock(async now=>{
 const sufficient=boundAccount(accountFixture(now));assert.equal((await verifyAccount(sufficient)).profile,w5CreditProfile);
 await assert.rejects(verifyAccount(boundAccount(accountFixture(now,{validityMs:w5ValidityMs-1}))));
 for(const options of [{profile:'synthetic-generic-apify'},{profile:w5CreditProfile.toUpperCase()},
  {provider:'naver-local',profile:'synthetic-local-policy'}]){
  await assert.rejects(verifyAccount(boundAccount(accountFixture(now,options))));
  await assert.rejects(verifyAccount(boundAccount(accountFixture(now,{...options,validityMs:25*3600000-1}))));
  assert.equal((await verifyAccount(boundAccount(accountFixture(now,{...options,validityMs:25*3600000})))).eligible,true);
 }
 for(const provider of ['gemini','naver-local','tavily'])for(const validityMs of [w5ValidityMs,25*3600000])
  await assert.rejects(verifyAccount(boundAccount(accountFixture(now,{provider,validityMs}))));
}));
test('short W5 horizon still rejects unverified account cash cap retention and changed bindings',async()=>fixedAccountClock(async now=>{
 for(const field of ['eligible','retentionVerified','externalUsageKnown','noOverageVerified','httpAdditionalChargeZeroVerified','actorHardCapVerified','actorNoOverageVerified']){
  const value=accountFixture(now);value.evidence[field]=false;
  await assert.rejects(verifyAccount(boundAccount(value)));
 }
 for(const mutate of [v=>{v.raw+='-changed';},v=>{v.evidence.profile='foreign';},v=>{v.evidence.provider='tavily';},
  v=>{v.policy.eligibility='foreign';},v=>{v.evidence.verifiedAt=new Date(now+1).toISOString();}]){
  const value=accountFixture(now);mutate(value);await assert.rejects(verifyAccount(boundAccount(value)));
 }
 let value=accountFixture(now),args=boundAccount(value);args.policy.identity.endpoint='sha256:'+'0'.repeat(64);await assert.rejects(verifyAccount(args));
 value=accountFixture(now);args=boundAccount(value);value.evidence.policySha256='0'.repeat(64);
 args.policy.identity.endpoint=`sha256:${bindingDigest(value.evidence)}`;args.credential=JSON.stringify({credential:value.raw,accountEvidence:value.evidence});
 await assert.rejects(verifyAccount(args));
}));

import {assertSameBudgetCaps,assertSameBudgetWindows} from './comparison-adapter.mjs';
import {livePlan} from './comparison-plan.mjs';
import {readFileSync,statSync} from 'node:fs';
import {randomUUID} from 'node:crypto';
import {Worker} from 'node:worker_threads';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
test('closed quota equality ignores JSONB object order while preserving every value and microsecond',()=>{
 const reverse=value=>Object.fromEntries(Object.entries(value).reverse());
 const original={...row,caps:reverse(row.caps),used:reverse(row.used)};
 assertSameBudgetCaps(caps,reverse(caps));assertSameBudgetWindows([row],[reverse(original)]);
 assertSameBudgetWindows([],[]);assertPriorWindows([],[],caps);
 const next={...structuredClone(row),utcHour:101,used:Object.fromEntries(Object.keys(caps).map(k=>[k,0]))};
 assertPriorWindows([row],[row,next],caps);
 assert.throws(()=>assertSameBudgetWindows([row],[row,next]));
 for(const mutate of [v=>v[0].used.apify--,v=>v[0].caps.naverLocal++,v=>v[0].used.extra=0,
  v=>v[0].createdAt='2026-10-17T00:00:00.000001Z',v=>v[0].updatedAt='2026-10-17T00:10:00.000001Z',
  v=>v.reverse(),v=>v.pop()]){
  const value=structuredClone([row,next]);mutate(value);assert.throws(()=>assertSameBudgetWindows([row,next],value));
 }
 assert.throws(()=>assertSameBudgetCaps(caps,{...caps,extra:0}));
});
async function preparedAuthFixture(mode='normal'){
 const directory=realpathSync(mkdtempSync(join(tmpdir(),'w5-prepared-auth-')));chmodSync(directory,0o700);
 const stateDirectory=join(directory,'state');mkdirSync(stateDirectory,{mode:0o700});
 const plan=livePlan(1,33),planPath=join(directory,'plan.json'),raw=JSON.stringify(plan);
 writeFileSync(planPath,raw,{mode:0o600});
 const owners=Array.from({length:12},()=>randomUUID()),epoch=randomUUID(),now=Date.now();
 const session=join(stateDirectory,'session-0.json'),state={version:1,ownerId:owners[0],sessionId:randomUUID(),
  accessToken:'fixture-ready-access',accessExpiresAt:new Date(now+600000).toISOString(),refreshToken:'fixture-refresh',
  refreshIdleExpiresAt:new Date(now+3600000).toISOString(),sessionAbsoluteExpiresAt:new Date(now+7200000).toISOString(),refreshInFlight:false};
 writeFileSync(session,JSON.stringify(state),{mode:0o600});
 const observed={posts:0,refreshes:0,tokens:[]};
 const server=createServer(async(req,res)=>{
  for await(const _chunk of req){};
  if(req.url==='/api/v1/auth/session/refresh'){
   observed.refreshes++;
   if(mode==='refresh-failed'){res.destroy();return;}
   res.end(JSON.stringify({kind:'session-issued',accessToken:'fixture-refreshed-access',
    accessExpiresAt:new Date(Date.now()+(mode==='short-refresh'?5000:600000)).toISOString(),refreshToken:'fixture-next-refresh',
    refreshIdleExpiresAt:state.refreshIdleExpiresAt,sessionAbsoluteExpiresAt:state.sessionAbsoluteExpiresAt}));return;
  }
  assert.equal(req.url,'/api/v3/extraction-jobs');assert.equal(req.method,'POST');
  observed.posts++;observed.tokens.push(req.headers.authorization);
  res.statusCode=202;res.end(JSON.stringify({schemaVersion:'extraction-job.v2',profile:'NAVER_V1',dataEpoch:epoch,jobId:randomUUID()}));
 });
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
 const targets={version:3,campaign:randomUUID(),sourceRef:'a'.repeat(40),planPath,planSha256:createHash('sha256').update(raw).digest('hex'),
  stateDirectory,sessionPaths:Array.from({length:12},(_,i)=>join(stateDirectory,`session-${i}.json`)),owners,
  db:{role:'fixture',password:'fixture'},rabbit:{clusterName:'fixture'},apiPort:server.address().port,
  arms:plan.arms.map((a,i)=>({...a,epoch,ipcGeneration:i+1,database:'fixture',databaseOid:'1',port:20000+i,systemIdentifier:'1',vhost:'/fixture'}))};
 const args={jobSeq:0,row:plan.jobs[0],arm:plan.arms[0],session,targets,
  input:{url:'https://www.instagram.com/p/FixtureOnly/',rightsReference:'synthetic-loopback-only',rightsExpiresAt:new Date(now+3600000).toISOString()}};
 const adapter=await import(new URL('./comparison-adapter.mjs?fixture='+randomUUID(),import.meta.url));
 return{directory,session,state,observed,args,adapter,write(value){writeFileSync(session,JSON.stringify(value),{mode:0o600});},
  async close(){server.closeAllConnections();await new Promise(resolve=>server.close(resolve));rmSync(directory,{recursive:true,force:true});}};
}
test('selected prepare warms Native auth then START reopens the current private session',async()=>{
 for(const expiry of [-1,1000]){
  const f=await preparedAuthFixture();try{
   await f.adapter.prepareOfferJob(f.args);assert.equal(f.observed.posts,0);assert.equal(f.observed.refreshes,0);
   f.write({...f.state,accessExpiresAt:new Date(Date.now()+expiry).toISOString()});
   let grants=0;const result=await f.adapter.offerJob({...f.args,beforeSend:async()=>{grants++;return true;}});
   assert.equal(result.status,202);assert.equal(grants,1);assert.equal(f.observed.refreshes,1);assert.equal(f.observed.posts,1);
   assert.deepEqual(f.observed.tokens,['Bearer fixture-refreshed-access']);
   assert.equal(JSON.parse(readFileSync(f.session)).refreshInFlight,false);assert.equal(statSync(f.session).mode&0o777,0o600);
  }finally{await f.close();}
 }
});
test('selected START refuses drift expiry refresh uncertainty missing preparation and cancelled grants before workload POST',async()=>{
 for(const mode of ['owner-drift','session-drift','idle-expired','absolute-expired','refresh-failed','short-refresh','rights-expired','missing','cancelled','denied','grant-drift']){
  const f=await preparedAuthFixture(mode);try{
   if(mode!=='missing')await f.adapter.prepareOfferJob(f.args);
   const changed={...f.state};
   if(mode==='owner-drift')changed.ownerId=randomUUID();
   if(mode==='session-drift')changed.sessionId=randomUUID();
   if(mode==='idle-expired')changed.refreshIdleExpiresAt=new Date(Date.now()-1).toISOString();
   if(mode==='absolute-expired')changed.sessionAbsoluteExpiresAt=new Date(Date.now()-1).toISOString();
   if(['refresh-failed','short-refresh'].includes(mode))changed.accessExpiresAt=new Date(Date.now()-1).toISOString();
   f.write(changed);
   if(mode==='rights-expired')f.args.input.rightsExpiresAt=new Date(Date.now()-1).toISOString();
   const controller=new AbortController();if(mode==='cancelled')controller.abort();
   const action=()=>f.adapter.offerJob({...f.args,signal:controller.signal,beforeSend:async()=>{
    if(mode==='grant-drift')f.write({...changed,sessionId:randomUUID()});return mode!=='denied';}});
   if(mode==='denied')assert.equal((await action()).status,0);else await assert.rejects(action());
   assert.equal(f.observed.posts,0,mode);
   assert.equal(f.observed.refreshes,['refresh-failed','short-refresh'].includes(mode)?1:0,mode);
   if(['refresh-failed','short-refresh'].includes(mode))assert.equal(JSON.parse(readFileSync(f.session)).refreshInFlight,true);
  }finally{await f.close();}
 }
});
test('the actual trusted Worker keeps W5 prepare READY and START in one module and reads current Native auth',async()=>{
 const root=realpathSync(fileURLToPath(new URL('../../../../../',import.meta.url)));
 const candidate=execFileSync('/usr/bin/git',['-C',root,'rev-parse','HEAD'],{encoding:'utf8'}).trim();
 for(const mode of ['expired','session-drift','denied','missing']){
  const f=await preparedAuthFixture();let worker;
  try{
   const now=process.hrtime.bigint(),ready=Promise.withResolvers(),done=Promise.withResolvers();
   worker=new Worker(new URL('../../../../../scripts/harness/paid-pilot-adapter-worker.mjs',import.meta.url),{
    workerData:{root,candidate,adapter:'backend/src/test/resources/async-extraction-capacity/comparison-adapter.mjs',method:'offerJob',
     version:3,prepared:mode!=='missing',args:[f.args],deadlineNs:now+10_000_000_000n,campaignDeadlineNs:now+15_000_000_000n},stdout:true,stderr:true});
   worker.stdout.resume();worker.stderr.resume();
   worker.on('error',error=>{ready.reject(error);done.reject(error);});
   worker.on('message',message=>{
    if(message.event==='offer-ready')ready.resolve(message);
    else if(message.event==='admission-request')worker.postMessage({event:'admission-grant',allowed:mode!=='denied'});
    else if(Object.hasOwn(message,'ok')){ready.resolve(null);done.resolve(message);}
   });
   const timeout=setTimeout(()=>{ready.reject(new Error('trusted worker callback timeout'));done.reject(new Error('trusted worker callback timeout'));},10000);
   try{
    void done.promise.catch(()=>{});
    const prepared=await ready.promise;
    if(mode!=='missing'){
     assert.equal(prepared.jobSeq,0);assert.equal(f.observed.posts,0);
     f.write({...f.state,accessExpiresAt:new Date(Date.now()-1).toISOString(),
      ...(mode==='session-drift'?{sessionId:randomUUID()}:{})});
     const start=process.hrtime.bigint();worker.postMessage({event:'offer-start',jobSeq:0,deadlineNs:start+5_000_000_000n,latestStartNs:start+1_000_000_000n});
    }
    const result=await done.promise;
    assert.equal(result.ok,['expired','denied'].includes(mode),mode);
    if(mode==='expired'){assert.equal(result.value.status,202);assert.equal(result.value.sent,true);assert.equal(f.observed.refreshes,1);assert.deepEqual(f.observed.tokens,['Bearer fixture-refreshed-access']);}
    if(mode==='denied'){assert.equal(result.value.status,0);assert.equal(result.value.sent,false);}
    assert.equal(f.observed.posts,mode==='expired'?1:0,mode);
   }finally{clearTimeout(timeout);}
  }finally{if(worker)await worker.terminate();await f.close();}
 }
});


test('actual cold trusted input callback retains its original one-second deadline',async()=>{
 const root=realpathSync(fileURLToPath(new URL('../../../../../',import.meta.url)));
 const candidate=execFileSync('/usr/bin/git',['-C',root,'rev-parse','HEAD'],{encoding:'utf8'}).trim();
 const now=process.hrtime.bigint();
 const worker=new Worker(new URL('../../../../../scripts/harness/paid-pilot-adapter-worker.mjs',import.meta.url),{
  workerData:{root,candidate,adapter:'backend/src/test/resources/async-extraction-capacity/comparison-adapter.mjs',method:'checkInput',version:3,
   args:[{url:'https://www.instagram.com/p/FixtureOnly/',rightsReference:'synthetic-loopback-only',rightsExpiresAt:new Date(Date.now()+60000).toISOString()},{version:3}],
   deadlineNs:now+1_000_000_000n},stdout:true,stderr:true});
 worker.stdout.resume();worker.stderr.resume();
 try{
  const result=await new Promise((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error('input callback stalled')),2000);
   worker.once('message',value=>{clearTimeout(timer);resolve(value);});worker.once('error',error=>{clearTimeout(timer);reject(error);});});
  assert.equal(result.ok,true);assert.equal(result.value.allowed,true);
 }finally{await worker.terminate();}
});
