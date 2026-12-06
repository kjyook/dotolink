import test from 'node:test';import assert from 'node:assert/strict';
import {summarize,proofDigest} from './comparison-proof.mjs';
test('valid goodput retains offered/failed/rejected/unfinished denominator and rejects late/invalid proof',()=>{
 const rows=[{posted:true,accepted:true,outcome:'READY',publicPlaceIds:['11111111-1111-5111-8111-111111111111'],proof:'valid',eligible:true,e2eMs:100,queueMs:60,drainConfirmed:true,executionEnded:true},
 {posted:true,accepted:true,outcome:'PARTIAL_READY',publicPlaceIds:['11111111-1111-5111-8111-111111111111'],proof:'valid',eligible:true,e2eMs:200,queueMs:80,drainConfirmed:true,executionEnded:true},
 {posted:true,accepted:true,outcome:'READY',publicPlaceIds:['11111111-1111-5111-8111-111111111111'],proof:'valid',eligible:true,e2eMs:900001,queueMs:100,drainConfirmed:true,executionEnded:true},
 {posted:true,accepted:true,outcome:'FAILED',drainConfirmed:true,executionEnded:true},{posted:true,rejected:true},
 {posted:true,admissionUnknown:true},{posted:true,accepted:true,outcome:'unfinished'}];
 const s=summarize(rows,10,60000);assert.equal(s.validReady,2);assert.equal(s.validGoodputPerMinute,2);assert.equal(s.full,1);assert.equal(s.partial,1);
 assert.equal(s.planned,10);assert.equal(s.offered,7);assert.equal(s.accepted,5);assert.equal(s.rejected,1);assert.equal(s.admissionUnknown,1);
 assert.equal(s.notPosted,3);assert.equal(s.unfinished,1);assert.equal(s.failed,1);assert.equal(s.latency.validReady.queueMs.mean,70);
 assert.deepEqual(summarize([],3,1000).latency.allTerminal.queueMs,{observed:0,missing:0,mean:null,p50:null,p95:null,max:null});assert.throws(()=>summarize(rows,6,100));
});
test('terminal latency includes slow failures and late results, while unfinished proof cannot inflate goodput',()=>{
 const settled={posted:true,accepted:true,drainConfirmed:true,executionEnded:true};
 const ready={...settled,outcome:'READY',proof:'valid',eligible:true,queueMs:10,e2eMs:100};
 const rows=[ready,{...ready,queueMs:900,e2eMs:900001},
  {...settled,outcome:'FAILED',failureCode:'PROCESSING_DEADLINE_EXCEEDED',queueMs:800,e2eMs:900000},
  {...settled,outcome:'NO_CANDIDATE',queueMs:null,e2eMs:200},
  {...ready,drainConfirmed:false,queueMs:1,e2eMs:2},
  {...ready,executionEnded:false,queueMs:30,e2eMs:150},
  {...ready,queueMs:-1,e2eMs:-1}];
 const s=summarize(rows,9,60000);
 assert.equal(s.terminal,6);assert.equal(s.unfinished,1);assert.equal(s.validReady,1);assert.equal(s.deadline,1);
 assert.equal(s.latency.allTerminal.population,6);assert.equal(s.latency.allTerminal.queueMs.observed,4);
 assert.equal(s.latency.allTerminal.queueMs.missing,2);assert.equal(s.latency.allTerminal.queueMs.mean,435);
 assert.equal(s.latency.allTerminal.queueMs.p95,900);assert.equal(s.latency.allTerminal.e2eMs.max,900001);
 assert.equal(s.latency.allTerminal.e2eMs.missing,1);assert.equal(s.latency.validReady.queueMs.mean,10);
 assert.equal(s.validGoodputPerMinute,1);assert.equal(s.notPosted,2);
 assert.throws(()=>summarize([],0,Infinity));
});
test('unposted is distinct from original schedule drops and missing elapsed never becomes one millisecond',()=>{
 const rows=Array.from({length:5},()=>({posted:true,rejected:true}));
 for(const elapsed of [null,undefined,0]){
  const s=summarize(rows,6,elapsed);assert.equal(s.notPosted,1);assert.equal(s.validGoodputPerMinute,null);
  assert.equal(Object.hasOwn(s,'notOffered'),false);assert.equal(Object.hasOwn(s,'scheduleDropped'),false);
  assert.equal(s.elapsedMs,elapsed??null);
 }
 const ready={posted:true,accepted:true,drainConfirmed:true,executionEnded:true,outcome:'READY',proof:'valid',eligible:true,e2eMs:100};
 assert.equal(summarize([ready],1,null).validReady,1);assert.equal(summarize([ready],1,null).validGoodputPerMinute,null);
});
test('proof digest binds original owner epoch arm generation job revision and ordered selections',()=>{
 const observed={campaign:'synthetic',armId:'n1',generation:1,jobSeq:0,owner:'owner',epoch:'epoch',job:'job',revision:2,publicPlaceIds:['11111111-1111-5111-8111-111111111111'],proof:'opaque',
 selections:[{candidateId:'one',sourceEntryId:'pc-1',origin:'AUTO'},{candidateId:'two',sourceEntryId:'pc-2',origin:'AUTO'}]};
 const original=proofDigest(observed);for(const change of [{owner:'other'},{epoch:'other'},{armId:'n2'},{generation:2},{revision:1},
 {jobSeq:1},{publicPlaceIds:['22222222-2222-5222-8222-222222222222']},{publicPlaceIds:['11111111-1111-5111-8111-111111111111'],proof:'other'},{selections:[...observed.selections].reverse()}])assert.notEqual(proofDigest({...observed,...change}),original);
});

import {mkdtempSync,realpathSync,chmodSync,writeFileSync,rmSync} from 'node:fs';import {tmpdir} from 'node:os';import {join} from 'node:path';import {createHash} from 'node:crypto';import {confirmHttpProof} from './comparison-proof.mjs';
test('private original proof handoff rejects a changed public UUID and stale owner/schema/selection binding',()=>{
 const directory=realpathSync(mkdtempSync(join(tmpdir(),'w5-proof-handoff-')));chmodSync(directory,0o700);
 const observed={campaign:'synthetic',armId:'n1',generation:1,jobSeq:0,owner:'owner',epoch:'epoch',job:'job',revision:2,sourceIndex:0,
  publicPlaceIds:['11111111-1111-5111-8111-111111111111'],proof:'synthetic-opaque',selections:[{candidateId:'one',sourceEntryId:'pc-1',origin:'AUTO'}]};
 const value={version:3,campaign:observed.campaign,generation:1,jobSeq:0,eligible:true,proof:'valid',publicPlaceIds:observed.publicPlaceIds,digest:proofDigest(observed),
  binding:{profile:'NAVER_V1',placeContract:'neutral-v2',resultSchema:'instagram-place-candidate-resolution.v6',selectionSchema:'extraction-job-selection.v4',purpose:'PLACE_SAVE_SELECTION_V6',
   correlation:'job',resultRevision:2,sourceIndex:0,ownerEpochSha256:createHash('sha256').update('owner:epoch').digest('hex'),sourceEntryCount:1,signatureVerified:true,publicUuidScheme:'NAVER_LOCAL_PUBLIC_V1',internalUuidScheme:'UUIDv4'}};
 const path=join(directory,'proof-n1-0.json'),put=v=>writeFileSync(path,JSON.stringify(v),{mode:0o600});
 try{put(value);assert.equal(confirmHttpProof(directory,observed).proof,'valid');
  const changed='22222222-2222-5222-8222-222222222222';
  put({...value,publicPlaceIds:[changed]});assert.throws(()=>confirmHttpProof(directory,observed));
  assert.throws(()=>confirmHttpProof(directory,{...observed,publicPlaceIds:[changed]})); // Same UUID in both channels still has the original digest.
  for(const change of [{ownerEpochSha256:'0'.repeat(64)},{publicUuidScheme:'UUIDv4'},{placeContract:'neutral-v1'},{resultRevision:1},{sourceIndex:1},{signatureVerified:false}]){
   put({...value,binding:{...value.binding,...change}});assert.throws(()=>confirmHttpProof(directory,observed));
  }
  put(value);assert.throws(()=>confirmHttpProof(directory,{...observed,selections:[{...observed.selections[0],sourceEntryId:'pc-2'}]}));
 }finally{rmSync(directory,{recursive:true,force:true});}
});

import {summarizeReceipt as summarizeCollectedReceipt} from './comparison-proof.mjs';
// These unit fixtures model a collector, not a way to seal historical files.
// The file/PID/actual-launch boundary is exercised separately by plan tests.
function collectionFixture(receipt,context,exitCode){return{version:1,sourceRef:context.sourceRef,controlBaseRef:context.controlBaseRef,
 planSha256:context.planSha256,campaign:context.campaign,generations:{...context.generations},recordPath:context.recordPath,
 executionCommand:context.executionCommand,contextSha256:'d'.repeat(64),receiptSha256:'e'.repeat(64),
 receiptCanonicalSha256:createHash('sha256').update(JSON.stringify(receipt)).digest('hex'),pidSha256:'f'.repeat(64),
 processExitSha256:'0'.repeat(64),exitCode,startedAt:1,finishedAt:101};}
function summarizeReceipt(receipt,context,exitCode){return summarizeCollectedReceipt(receipt,context,exitCode,collectionFixture(receipt,context,exitCode));}
function receiptFixture(){
 const arm={id:'n1',consumers:1,apifyCap:4,backlogCap:6,cacheFlights:false,repetition:1,scenario:'capacity',targetId:'target-n1'};
 const context={sourceRef:'a'.repeat(40),controlBaseRef:'b'.repeat(40),planSha256:'c'.repeat(64),campaign:'fixture',
  generations:{n1:1},recordPath:'docs/executions/async-extraction-capacity/fixture.md',executionCommand:'synthetic-command',
  budgetCaps:{apify:100,gemini:100,kakao:1000,naverLocal:3000,naverGeocode:0,tavilyBasicCredits:1000},
  plan:{arms:[arm],jobs:Array.from({length:7},()=>({armId:'n1'}))}};
 const row={armId:'n1',posted:true,accepted:true,rejected:false,admissionUnknown:false,outcome:'READY',proof:'valid',cache:'MISS',
  failureCode:null,workerFailure:null,executionEnded:true,drainConfirmed:true,waits:null,cacheDetails:null,queueMs:10,serviceMs:20,e2eMs:30,resultFailure:null,budgetReserved:true};
 const rows=[row,{...row,outcome:'unfinished',proof:'not-observed',executionEnded:false,drainConfirmed:false},
  {...row,outcome:'FAILED',proof:'not-eligible',failureCode:'PROCESSING_DEADLINE_EXCEEDED',queueMs:500,e2eMs:900000},
  {...row,outcome:'NO_CANDIDATE',proof:'not-eligible',queueMs:null},
  {...row,accepted:false,rejected:true,outcome:'unfinished',proof:'not-observed',executionEnded:false,drainConfirmed:false,queueMs:null,serviceMs:null,e2eMs:null}]
  // Explicit fixture identities are deliberately sparse and differ from row positions.
  .map((value,i)=>({...value,jobSeq:[6,0,4,2,1][i]}));
 const counts={offered:5,accepted:4,rejected:1,admissionUnknown:0,terminal:3,unfinished:1,validReady:1,fullValidReady:1,partialValidReady:0,noCandidate:1,deadline:1,failed:1,proofNotObserved:1};
 const tally={calls:5,controlCalls:1,cleanupCalls:0,identityCalls:1,binds:1,costMicrousd:50,chargedMicrousd:3,chargedReservedMicrousd:7,
  billingExceptions:0,observedOverageMicrousd:0,inflight:0,cleanupInflight:0,usageMicrounits:1000000,reportedUsageMicrounits:0};
 const receipt={version:3,status:'Failed',result:'Fail',attempts:1,started:1,finished:100,unknown:true,exitCode:0,switches:0,
  providers:{tavily:tally},http:{tavilyExtract:{reserved:5,confirmed:5,notSent:0}},actors:{started:4,settled:3,unknown:1,upperBounds:0},armCheckpoints:[],budgetWindows:[],processesEnded:true,
  measurement:{version:3,planned:7,...counts,scheduleDropped:1,notOffered:1,protocolFailed:true,rows,
   arms:[{...arm,planned:7,...counts,elapsedMs:100}],queueMeaning:'durable-accepted-to-claim-includes-preclaim-capacity-wait',campaignElapsedMs:100},
  overhead:{casMs:[1,3]},httpTimings:[{provider:'tavily',operation:'tavilyExtract',armId:'n1',usageMicrounits:1000000,inputTokens:null,outputTokens:null,transportMs:3,parentObservedMs:5,confirmed:true}],resources:[]};
 return {context,receipt};
}
test('terminal summary preserves sparse actual request identities without reconstructing absent rows',()=>{
 const {receipt,context}=receiptFixture(),before=structuredClone(receipt),summary=summarizeReceipt(receipt,context,1);
 assert.deepEqual(receipt,before);assert.deepEqual(receipt.measurement.rows.map(row=>row.jobSeq),[6,0,4,2,1]);
 assert.equal(summary.planned,7);assert.equal(summary.offered,5);assert.equal(summary.failed,1);assert.equal(summary.unfinished,1);
 assert.equal(summary.notOffered,1);assert.equal(summary.scheduleDropped,1);
 receipt.measurement.rows.reverse();assert.deepEqual(summarizeReceipt(receipt,context,1),summary);
});
test('terminal summary rejects missing duplicate or invalid actual request identities with unchanged counts',()=>{
 for(const mutate of [r=>delete r.measurement.rows[0].jobSeq,
  r=>r.measurement.rows[0].jobSeq=r.measurement.rows[1].jobSeq,
  ...[-1,1.5,NaN,Infinity,Number.MAX_SAFE_INTEGER,Number.MAX_SAFE_INTEGER+1,7,'0',null]
   .map(value=>r=>r.measurement.rows[0].jobSeq=value)]){
  const {receipt,context}=receiptFixture();mutate(receipt);
  assert.throws(()=>summarizeReceipt(receipt,context,1));
 }
});
test('terminal summary rejects a valid request number attributed to the wrong comparison arm',()=>{
 const {receipt,context}=receiptFixture(),arm={...context.plan.arms[0],id:'n2',consumers:2,targetId:'target-n2'};
 context.plan.arms.push(arm);for(const job of context.plan.jobs.slice(5))job.armId=arm.id;
 context.generations.n2=2;
 receipt.measurement.arms[0].planned=5;
 receipt.measurement.arms.push({...arm,planned:2,offered:0,accepted:0,rejected:0,admissionUnknown:0,terminal:0,
  unfinished:0,validReady:0,fullValidReady:0,partialValidReady:0,noCandidate:0,deadline:0,failed:0,proofNotObserved:0,elapsedMs:0});
 receipt.measurement.rows.forEach((row,i)=>{row.jobSeq=i;});
 assert.equal(summarizeReceipt(receipt,context,1).available,true);
 receipt.measurement.rows[0].jobSeq=5;
 assert.throws(()=>summarizeReceipt(receipt,context,1));
});
test('terminal summary preserves parent counts, overlapping deadlines, unrun and actual exit separately',()=>{
 const {context,receipt}=receiptFixture(),s=summarizeReceipt(receipt,context,1);
 assert.equal(s.available,true);assert.equal(s.status,'Failed');assert.equal(s.unknown,true);assert.equal(s.validReady,1);
 assert.equal(s.unfinished,1);assert.equal(s.latency.validReady.population,1);assert.equal(s.latency.allTerminal.population,3);
 assert.equal(s.latency.allTerminal.queueMs.observed,2);assert.equal(s.latency.allTerminal.queueMs.missing,1);
 assert.equal(s.latency.allTerminal.queueMs.mean,255);assert.equal(s.latency.validReady.serviceMs.mean,20);
 assert.equal(s.failed,1);assert.equal(s.deadline,1);assert.equal(s.otherFailed,0);
 assert.equal(s.notOffered,1);assert.equal(s.scheduleDropped,1);assert.equal(s.neverPosted,2);
 assert.equal(s.processExitCode,1);assert.equal(s.receiptExitCode,0);assert.equal(s.exitMatchesReceiptStatus,true);
 assert.equal(s.providers.tavily.bookedCostMicrousd,50);assert.equal(s.providers.tavily.settledChargeMicrousd,3);
 assert.equal(s.providers.tavily.reservedChargeMicrousd,7);assert.equal(s.providers.tavily.reportedUsageMicrounits,0);
 assert.equal(s.httpTimings[0].usageMicrounits.reportedSum,1000000);assert.equal(s.httpTimings[0].inputTokens.reportedSum,0);
 assert.equal(s.resources[0].api.heapUsedBytes.mean,null);assert.equal(s.identityBasis,'reviewed-operator-live-collection-binding-not-supervisor-cryptographic-attestation');
 assert.deepEqual(summarizeReceipt({status:'Approved'},context,1),{available:false,reason:'receipt-is-not-terminal'});
});
test('terminal collection rejects foreign campaign, plan, generation, source, command and replaced receipt',()=>{
 const {receipt,context}=receiptFixture(),marker=collectionFixture(receipt,context,1);
 assert.equal(summarizeCollectedReceipt(receipt,context,1,marker).available,true);
 assert.throws(()=>summarizeCollectedReceipt(receipt,context,1));
 for(const mutate of [m=>m.campaign='other',m=>m.planSha256='1'.repeat(64),m=>m.sourceRef='2'.repeat(40),
  m=>m.controlBaseRef='3'.repeat(40),m=>m.generations.n1=2,m=>delete m.generations.n1,m=>m.generations.other=1,
  m=>m.recordPath+='-other',m=>m.executionCommand+=' extra',m=>m.exitCode=0,
  m=>m.receiptCanonicalSha256='4'.repeat(64),m=>m.finishedAt=0,m=>m.caption='private']){
   const changed=structuredClone(marker);mutate(changed);assert.throws(()=>summarizeCollectedReceipt(receipt,context,1,changed));
 }
 const other=structuredClone(receipt);other.overhead.casMs.push(9);
 assert.throws(()=>summarizeCollectedReceipt(other,context,1,marker));
});
test('Apify cash zero and ledger booking cannot attest actual credit consumption',()=>{
 const {context,receipt}=receiptFixture();
 receipt.providers.apify={...receipt.providers.tavily,chargedMicrousd:0,usageMicrounits:0,reportedUsageMicrounits:0};
 receipt.http.create={reserved:5,confirmed:5,notSent:0};
 const apify=summarizeReceipt(receipt,context,1).providers.apify;
 assert.equal(apify.bookedCostMicrousd,50);assert.equal(apify.settledChargeMicrousd,0);
 assert.equal(apify.actualCreditConsumedMicrousd,null);
 assert.equal(apify.actualCreditConsumptionBasis,'unavailable-without-provider-account-evidence');
 assert.equal(Object.hasOwn(apify,'conservativeBookedMicrousd'),false);
});
test('terminal summary rejects malformed, foreign, raw or inconsistent receipt instead of printing or inventing zero',()=>{
 for(const mutate of [r=>r.measurement.accepted++,r=>r.measurement.rows[0].armId='foreign',r=>r.measurement.rows[0].queueMs=-1,
   r=>r.measurement.rows[0].caption='synthetic-raw-private',r=>r.providers.tavily.apiKey='synthetic-key',r=>r.measurement.arms[0].consumers=4,
   r=>r.httpTimings[0].operation='foreign',r=>r.httpTimings[0].transportMs=Infinity,r=>r.measurement.rows[0].failureCode='untrusted-raw',
   r=>r.measurement.notOffered=7,r=>r.result='Pass',r=>r.resources=[{raw:'synthetic-private'}]]){
  const {receipt,context}=receiptFixture();mutate(receipt);assert.throws(()=>summarizeReceipt(receipt,context,1));
 }
});
test('valid proof cannot turn an undrained or unended row into terminal goodput',()=>{
 for(const field of ['drainConfirmed','executionEnded']){
  const {receipt,context}=receiptFixture();receipt.measurement.rows[0][field]=false;
  assert.throws(()=>summarizeReceipt(receipt,context,1));
 }
});
function completedReceiptFixture(){
  const f=receiptFixture(),r=f.receipt;r.status='Executed';r.result='Pass';r.unknown=false;r.measurement.protocolFailed=false;
  r.actors.unknown=0;r.actors.settled=r.actors.started;
  r.measurement.rows[1].drainConfirmed=true;r.measurement.rows[1].executionEnded=true;
  r.measurement.rows[1].outcome='NO_CANDIDATE';
  r.measurement.noCandidate++;r.measurement.arms[0].noCandidate++;
  for(const counts of [r.measurement,r.measurement.arms[0]]){counts.terminal=4;counts.unfinished=0;}
  for(const name of ['apify','gemini','naver-local'])r.providers[name]={...r.providers.tavily,calls:0,chargedReservedMicrousd:0};
  r.providers.tavily.chargedReservedMicrousd=0;
  r.providers.apify.calls=3;r.providers.apify.controlCalls=4;
  r.providers.apify.reportedUsageMicrounits=0;
  for(const name of ['gemini','naver-local'])r.providers[name].reportedUsageMicrounits=0;
  r.http.create={reserved:3,confirmed:3,notSent:0};r.http.result={reserved:3,confirmed:3,notSent:0};
  const timing={...r.httpTimings[0],provider:'apify',usageMicrounits:0};
  r.httpTimings.push(...Array.from({length:4},()=>({...r.httpTimings[0],usageMicrounits:0})),
    ...Array.from({length:3},()=>({...timing,operation:'create'})),...Array.from({length:3},()=>({...timing,operation:'result'})));
  r.providers.tavily.reportedUsageMicrounits=1000000;
  r.actors={started:3,settled:3,unknown:0,upperBounds:0};
  r.armCheckpoints=[{armId:'n1',entered:2}];
  r.budgetWindows=[{utcHour:0,caps:{...f.context.budgetCaps},used:Object.fromEntries(Object.keys(f.context.budgetCaps).map(key=>[key,0])),
    createdAt:'1970-01-01T00:00:00.001Z',updatedAt:'1970-01-01T00:00:00.090Z'}];
  const metrics={cpuMillis:1,rssBytes:2,heapUsedBytes:3,gcPauseMillis:4,dbPoolWaitMillis:5};
  r.resources=[{armId:'n1',elapsedMs:10,api:metrics,worker:{...metrics},rabbit:{ready:0,unacked:0}}];
  return f;
}
test('Executed requires settled work, ended processes, successful protocol and zero receipt exit',()=>{
 const completed=completedReceiptFixture;
 const f=completed();assert.equal(summarizeReceipt(f.receipt,f.context,0).status,'Executed');
 assert.throws(()=>summarizeReceipt(f.receipt,f.context,1));
 for(const mutate of [r=>r.unknown=true,r=>r.processesEnded=false,r=>r.measurement.protocolFailed=true,r=>r.exitCode=1,r=>r.measurement.unfinished=1,
  r=>r.actors.unknown=1,r=>r.actors.settled--,r=>r.providers.tavily.inflight=1,r=>r.providers.tavily.cleanupInflight=1]){
  const {receipt,context}=completed();mutate(receipt);assert.throws(()=>summarizeReceipt(receipt,context,0));
 }
});
test('Executed requires every ordered arm checkpoint and the closed approved quota authority',()=>{
 for(const mutate of [r=>r.armCheckpoints=[],r=>r.armCheckpoints[0].armId='foreign',r=>r.armCheckpoints.push({...r.armCheckpoints[0]}),
  r=>r.armCheckpoints[0].entered=101,r=>r.armCheckpoints[0].raw='private',r=>r.budgetWindows=[],
  r=>r.budgetWindows[0].used.apify=101,r=>r.budgetWindows[0].caps.apify=200,r=>r.budgetWindows[0].used.raw=1,
  r=>r.budgetWindows[0].utcHour=1,r=>r.budgetWindows.push(structuredClone(r.budgetWindows[0]))]){
  const {receipt,context}=completedReceiptFixture();mutate(receipt);assert.throws(()=>summarizeReceipt(receipt,context,0));
 }
});
test('Executed cannot omit a bound provider or any arm resource sample',()=>{
 for(const mutate of [r=>r.providers={},...['apify','gemini','naver-local','tavily'].map(name=>r=>delete r.providers[name]),
  r=>r.resources=[],r=>r.resources[0].armId='foreign',r=>r.resources[0].elapsedMs=null]){
  const {receipt,context}=completedReceiptFixture();mutate(receipt);assert.throws(()=>summarizeReceipt(receipt,context,0));
 }
});
test('Executed reconciles HTTP reservations, bindings and settled billing',()=>{
 for(const mutate of [r=>r.http={},r=>r.http.tavilyExtract.confirmed--,r=>r.http.tavilyExtract.reserved++,
  r=>r.providers.apify.identityCalls=0,r=>r.providers.gemini.binds=0,r=>r.providers.tavily.chargedReservedMicrousd=1,
  r=>r.providers.tavily.billingExceptions=1,r=>r.providers.tavily.observedOverageMicrousd=1,
  r=>r.measurement.campaignElapsedMs=null,r=>r.measurement.arms[0].elapsedMs=null]){
  const {receipt,context}=completedReceiptFixture();mutate(receipt);assert.throws(()=>summarizeReceipt(receipt,context,0));
 }
});
test('Executed rejects missing fresh acquisition evidence even when all provider totals agree at zero',()=>{
 const {receipt:r,context}=completedReceiptFixture();
 r.http={};r.httpTimings=[];r.actors={started:0,settled:0,unknown:0,upperBounds:0};
 for(const tally of Object.values(r.providers))Object.assign(tally,{calls:0,controlCalls:1,cleanupCalls:0,reportedUsageMicrounits:0});
 assert.throws(()=>summarizeReceipt(r,context,0));
});
test('Executed reconciles every timing and usage row and the acquired Actor population',()=>{
 for(const mutate of [r=>r.httpTimings=[],r=>r.httpTimings.pop(),r=>r.httpTimings.push({...r.httpTimings[0]}),
  r=>r.httpTimings[0].confirmed=false,r=>r.httpTimings[0].parentObservedMs=null,
  r=>r.httpTimings[0].usageMicrounits=null,r=>r.httpTimings[0].usageMicrounits++,
  r=>r.httpTimings[0].inputTokens=1,r=>r.providers.tavily.reportedUsageMicrounits++,
  r=>r.actors.started=0,r=>r.actors.settled++,r=>r.actors.upperBounds=4,
  r=>r.httpTimings.find(t=>t.operation==='create').transportMs=null]){
   const {receipt,context}=completedReceiptFixture();mutate(receipt);assert.throws(()=>summarizeReceipt(receipt,context,0));
 }
 const {receipt,context}=completedReceiptFixture();
 // A no-send settlement consumes its reservation and has a callback, but
 // cannot stand in for the fresh acquisition of the valid READY row.
 receipt.http.generate={reserved:1,confirmed:0,notSent:1};receipt.providers.gemini.calls=1;
 receipt.httpTimings.push({provider:'gemini',operation:'generate',armId:'n1',usageMicrounits:0,inputTokens:null,outputTokens:null,
  transportMs:null,parentObservedMs:1,confirmed:true});
 assert.equal(summarizeReceipt(receipt,context,0).available,true);
});
test('an unused bound provider can omit its uninitialized reported usage without inventing a measured zero',()=>{
 const {receipt,context}=completedReceiptFixture();
 for(const name of ['gemini','naver-local'])delete receipt.providers[name].reportedUsageMicrounits;
 const summary=summarizeReceipt(receipt,context,0);
 assert.equal(summary.providers.gemini.calls,0);assert.equal(summary.providers.gemini.reportedUsageMicrounits,null);
 delete receipt.providers.tavily.reportedUsageMicrounits;
 assert.throws(()=>summarizeReceipt(receipt,context,0));
});
test('W5 sent and notSent timing populations exactly match the actual Java transport producer',()=>{
 const {receipt,context}=completedReceiptFixture();
 receipt.http.generate={reserved:2,confirmed:1,notSent:1};receipt.providers.gemini.calls=2;
 const timing={provider:'gemini',operation:'generate',armId:'n1',usageMicrounits:0,inputTokens:null,outputTokens:null,
  parentObservedMs:2,confirmed:true};
 receipt.httpTimings.push({...timing,transportMs:1},{...timing,transportMs:null});
 assert.equal(summarizeReceipt(receipt,context,0).available,true);
 receipt.httpTimings.at(-1).usageMicrounits=1;receipt.providers.gemini.reportedUsageMicrounits=1;
 assert.throws(()=>summarizeReceipt(receipt,context,0));
 receipt.httpTimings.at(-1).usageMicrounits=0;receipt.providers.gemini.reportedUsageMicrounits=0;
 receipt.httpTimings.at(-1).transportMs=1;
 assert.throws(()=>summarizeReceipt(receipt,context,0));
 receipt.httpTimings.at(-1).transportMs=null;receipt.httpTimings.at(-2).transportMs=null;
 assert.throws(()=>summarizeReceipt(receipt,context,0));
});
test('a terminal without Worker execution must be the exact unclaimed failure tuple',()=>{
 for(const mutate of [row=>{},row=>row.outcome='READY',row=>row.serviceMs=0,row=>row.cache='MISS',row=>row.budgetReserved=true]){
  const {receipt,context}=receiptFixture(),row=receipt.measurement.rows[2];
  Object.assign(row,{executionEnded:false,serviceMs:null,cache:'NONE',budgetReserved:false});mutate(row);
  if(row.outcome==='FAILED'&&row.serviceMs===null&&row.cache==='NONE'&&row.budgetReserved===false)
   assert.equal(summarizeReceipt(receipt,context,1).available,true);
  else assert.throws(()=>summarizeReceipt(receipt,context,1));
 }
});
test('offered denominators require exactly one admission outcome even with matching aggregate counters',()=>{
 for(const mode of ['missing','overlap']){
  const {receipt:r,context}=receiptFixture(),row=r.measurement.rows[0];
  if(mode==='overlap')row.admissionUnknown=true;
  else{
   Object.assign(row,{accepted:false,outcome:'unfinished',proof:'not-observed',executionEnded:false,drainConfirmed:false});
   if(mode==='unposted-unknown'){row.posted=false;row.admissionUnknown=true;}
  }
  for(const counts of [r.measurement,r.measurement.arms[0]]){
   counts.offered=r.measurement.rows.filter(row=>row.posted).length;
   counts.accepted=r.measurement.rows.filter(row=>row.accepted).length;
   counts.admissionUnknown=r.measurement.rows.filter(row=>row.admissionUnknown).length;
   counts.terminal=mode==='overlap'?3:2;counts.unfinished=1;
   counts.validReady=mode==='overlap'?1:0;counts.fullValidReady=counts.validReady;
  }
  r.measurement.notOffered=r.measurement.planned-r.measurement.offered-r.measurement.scheduleDropped;
  assert.throws(()=>summarizeReceipt(r,context,1));
 }
});
test('Failed preserves a pre-admission driver unknown without calling it an offered request',()=>{
 const {receipt:r,context}=receiptFixture();
 Object.assign(r.measurement.rows[0],{posted:false,accepted:false,admissionUnknown:true,outcome:'unfinished',proof:'not-observed',executionEnded:false,drainConfirmed:false});
 for(const counts of [r.measurement,r.measurement.arms[0]])Object.assign(counts,{offered:4,accepted:3,admissionUnknown:1,terminal:2,validReady:0,fullValidReady:0});
 const s=summarizeReceipt(r,context,1);assert.equal(s.offered,4);assert.equal(s.admissionUnknown,1);assert.equal(s.driverUnknown,1);
 assert.equal(s.planned,s.offered+s.scheduleDropped+s.notOffered+s.driverUnknown);
});
test('terminal rows preserve actual producer outcome and evidence tuples',()=>{
 for(const mutate of [r=>r.measurement.rows[0].failureCode='PROCESSING_DEADLINE_EXCEEDED',
  r=>r.measurement.rows[2].failureCode=null,r=>r.measurement.rows[1].drainConfirmed=true,
  r=>r.measurement.rows[0].workerFailure='PREPARATION_EXCEPTION',r=>r.measurement.rows[0].resultFailure='RESULT_READ_FAILED']){
  const {receipt,context}=receiptFixture();mutate(receipt);assert.throws(()=>summarizeReceipt(receipt,context,1));
 }
});

import {livePlan} from './comparison-plan.mjs';
function preparedReceiptFixture(){
 const f=receiptFixture(),plan=livePlan(1,33),m=f.receipt.measurement;
 f.context.plan=plan;f.context.generations=Object.fromEntries(plan.arms.map((a,i)=>[a.id,i+1]));
 for(const row of m.rows){row.armId=plan.arms[0].id;row.driverUnknown=false;}
 for(const timing of f.receipt.httpTimings)timing.armId=plan.arms[0].id;
 m.planned=99;m.notOffered=93;m.driverUnknown=0;
 const zero={offered:0,accepted:0,rejected:0,admissionUnknown:0,driverUnknown:0,terminal:0,unfinished:0,validReady:0,
  fullValidReady:0,partialValidReady:0,noCandidate:0,deadline:0,failed:0,proofNotObserved:0};
 m.arms=plan.arms.map((a,i)=>({...a,planned:33,...(i===0?Object.fromEntries([...Object.keys(zero)].map(key=>[key,m[key]])):zero),elapsedMs:i===0?100:null}));
 return f;
}
test('prepared receipts require explicit root arm and row driverUnknown, including zero',()=>{
 const f=preparedReceiptFixture(),s=summarizeReceipt(f.receipt,f.context,1);
 assert.equal(s.driverUnknown,0);assert.equal(s.planned,99);assert.equal(s.arms.length,3);
 assert.equal(s.arms[0].dropAttribution,'unavailable');assert.equal(s.arms[0].scheduleDropped,null);assert.equal(s.arms[0].notOffered,null);
 for(const mutate of [r=>delete r.measurement.driverUnknown,r=>delete r.measurement.arms[0].driverUnknown,
  r=>delete r.measurement.rows[0].driverUnknown,r=>r.measurement.driverUnknown=1,
  r=>r.measurement.rows[0].driverUnknown=true,r=>r.measurement.arms[0].driverUnknown='0',
  r=>r.measurement.arms[1].scheduleDropped=0,r=>r.measurement.rows[0].driverUnknown='false']){
  const changed=structuredClone(f.receipt);mutate(changed);assert.throws(()=>summarizeReceipt(changed,f.context,1));
 }
 const mixed=structuredClone(f.context);mixed.plan.arms[1].backlogCap=6;assert.throws(()=>summarizeReceipt(f.receipt,mixed,1));
 const legacy=receiptFixture();legacy.receipt.measurement.driverUnknown=0;assert.throws(()=>summarizeReceipt(legacy.receipt,legacy.context,1));
});
test('prepared driver uncertainty is unposted while admission uncertainty is posted, without double counting',()=>{
 const {receipt,context}=preparedReceiptFixture(),m=receipt.measurement;
 Object.assign(m.rows[1],{posted:false,accepted:false,driverUnknown:true,admissionUnknown:false});
 Object.assign(m.rows[4],{posted:true,rejected:false,admissionUnknown:true});
 Object.assign(m,{offered:4,accepted:3,rejected:0,admissionUnknown:1,driverUnknown:1,unfinished:0,proofNotObserved:0});
 for(const key of countFieldsForTest())m.arms[0][key]=m[key];
 const s=summarizeReceipt(receipt,context,1);assert.equal(s.driverUnknown,1);assert.equal(s.admissionUnknown,1);
 assert.equal(s.planned,s.offered+s.scheduleDropped+s.notOffered+s.driverUnknown);
 assert.equal(s.offered,s.accepted+s.rejected+s.admissionUnknown);
 assert.equal(s.arms[0].neverPosted,29);assert.equal(s.arms[0].driverUnknown,1);
 for(const mutate of [r=>r.measurement.rows[1].admissionUnknown=true,r=>r.measurement.rows[4].driverUnknown=true,
  r=>r.measurement.notOffered++,r=>r.measurement.arms[0].offered++]){
  const changed=structuredClone(receipt);mutate(changed);assert.throws(()=>summarizeReceipt(changed,context,1));
 }
});
function countFieldsForTest(){return ['offered','accepted','rejected','admissionUnknown','driverUnknown','terminal','unfinished',
 'validReady','fullValidReady','partialValidReady','noCandidate','deadline','failed','proofNotObserved'];}
