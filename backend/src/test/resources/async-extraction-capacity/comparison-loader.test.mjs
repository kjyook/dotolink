import test from 'node:test';import assert from 'node:assert/strict';import {selectAutomatic,classifyResultEnvelope,assertFaultReceipt,stopAdmissionsSettled,composeSelectionProof,assertNormalReceipt} from './comparison-loader.mjs';
import {execFileSync} from 'node:child_process';import {realpathSync} from 'node:fs';import {fileURLToPath,pathToFileURL} from 'node:url';import {join} from 'node:path';
test('the actual frozen candidate callback graph imports through the trusted paid module loader',()=>{
 const root=realpathSync(fileURLToPath(new URL('../../../../../',import.meta.url)));
 const candidate=execFileSync('/usr/bin/git',['-C',root,'rev-parse','HEAD'],{encoding:'utf8'}).trim();
 const hook=pathToFileURL(join(root,'scripts/harness/paid-pilot-module-loader.mjs')).href;
 const modules=['comparison-adapter.mjs','comparison-loader.mjs','comparison-proof.mjs','comparison-plan.mjs']
  .map(name=>pathToFileURL(join(root,'backend/src/test/resources/async-extraction-capacity',name)).href);
 const source=`import{register}from'node:module';register(${JSON.stringify(hook)},import.meta.url,{data:${JSON.stringify({root,candidate})}});`
  +modules.map(url=>`await import(${JSON.stringify(url)});`).join('')+`process.stdout.write('candidate-imports-ok');`;
 assert.equal(execFileSync(process.execPath,['--input-type=module','-e',source],{cwd:root,encoding:'utf8',timeout:10000,
  stdio:['ignore','pipe','pipe']}),'candidate-imports-ok');
});
const epoch='11111111-1111-4111-8111-111111111111';
const candidate={candidateId:'fixture-candidate',sourceEntryId:'pc-1',identityScheme:'NAVER_LOCAL_PUBLIC_V1',evidenceKind:'NAVER_LOCAL',dataEpoch:epoch,
 placeId:'11111111-1111-5111-8111-111111111111',identitySelection:'NEW'};
const result=()=>({schemaVersion:'extraction-job-selection.v4',places:[{placeContextId:'pc-1',lookup:{candidates:[{...candidate}]}}]});
test('Naver selection uses actual source entries and UUIDv5 public identity without card writes',()=>{
 assert.deepEqual(selectAutomatic(result(),epoch),[{candidateId:candidate.candidateId,sourceEntryId:'pc-1',origin:'AUTO'}]);
 for(const mutation of [r=>r.schemaVersion='instagram-place-candidate-resolution.v6',r=>r.places[0].lookup.candidates[0].dataEpoch='other',
 r=>r.places[0].lookup.candidates[0].sourceEntryId='pc-2',r=>r.places[0].lookup.candidates[0].placeId='11111111-1111-4111-8111-111111111111',
 r=>r.places[0].lookup.candidates[0].identityScheme='UUIDv4',r=>r.places[0].lookup.candidates[0].evidenceKind='SERP_ADDRESS_BLOCK']){
  const r=result();mutation(r);assert.throws(()=>selectAutomatic(r,epoch));
 }
});

test('actual durable200 no-candidate and typed failure are resultless observations rather than protocol exceptions',()=>{
 const id='11111111-1111-4111-8111-111111111112';
 for(const status of ['NO_CANDIDATE','FAILED']){
   const job={jobId:id,status,schemaVersion:'extraction-job.v2',dataEpoch:epoch};
   const body={schemaVersion:'extraction-job-selection.v4',profile:'NAVER_V1',dataEpoch:epoch,job,
     result:{jobId:id,resultRevision:1,expiresAt:new Date(Date.now()+60000).toISOString(),saveProof:null,places:[]}};
   assert.equal(classifyResultEnvelope(job,body,epoch,id),'KNOWN_RESULTLESS_TERMINAL');
   assert.throws(()=>classifyResultEnvelope(job,{...body,dataEpoch:'wrong'},epoch,id));
   assert.throws(()=>classifyResultEnvelope(job,{...body,result:{...body.result,resultRevision:0}},epoch,id));
   assert.throws(()=>classifyResultEnvelope({...job,status:'READY'},{...body,job:{...job,status:'READY'}},epoch,id));
 }
});

test('expected transport loss retains failed unknown receipt and full denominator',()=>{
 const report={status:'Failed',unknown:true,processesEnded:false,liveProviderCalls:0,realCredentialReads:0,
  fixtureProcessObservations:['api','worker'].map(role=>({role,exited:true,channelsClosed:true,processGroupAlive:false,exitCode:role==='worker'?1:0,signal:null})),
  originalReceipt:{providers:{apify:{chargedReservedMicrousd:50000}}},ledgerRetention:{unsettledOperations:1,unreleasedByProvider:{apify:true}},
  measurement:{planned:4,offered:1,notOffered:3,scheduleDropped:0,accepted:1,rejected:0,admissionUnknown:0,terminal:0,unfinished:1,arms:[{offered:1},{offered:0}]},
  faultSnapshots:[{permitsByState:{UNKNOWN:1},flightsByState:{},runtimeConnections:0,idleInTransaction:0},{claimed:0,rabbit:{namespace:'KNOWN_UNUSED'}}],
  fixtureProviders:[{role:'worker',calls:{'apify.create':1}}]};
 assert.equal(assertFaultReceipt('CREATE_EOF',report),true);assert.equal(report.status,'Failed');assert.equal(report.unknown,true);
 for(const mutate of [r=>r.unknown=false,r=>r.status='Executed',r=>r.measurement.notOffered=0,r=>r.measurement.unfinished=0,
 r=>r.fixtureProviders[0].calls['apify.create']=2,r=>r.faultSnapshots[0].permitsByState={RELEASED:1},r=>r.faultSnapshots[1].claimed=1,r=>r.faultSnapshots[0].unavailable=true,r=>r.fixtureProcessObservations[1].processGroupAlive=true,r=>r.fixtureProcessObservations[1].channelsClosed=false,r=>r.originalReceipt.providers.apify.chargedReservedMicrousd=0,r=>r.ledgerRetention.unreleasedByProvider.apify=false,r=>r.ledgerRetention.unsettledOperations=0]){
  const invalid=structuredClone(report);mutate(invalid);assert.throws(()=>assertFaultReceipt('CREATE_EOF',invalid));
 }
});

test('STOP waits for both delayed backlog rejections before cancelling admission callbacks',async()=>{
 const jobs=Array.from({length:8},(_,i)=>({posted:true,accepted:i<6,rejected:false,unknown:false}));
 let rejectFirst,rejectSecond;
 const responses=[new Promise(resolve=>{rejectFirst=()=>{jobs[6].rejected=true;resolve();};}),new Promise(resolve=>{rejectSecond=()=>{jobs[7].rejected=true;resolve();};})];
 assert.equal(stopAdmissionsSettled(jobs),false);
 rejectFirst();await responses[0];assert.equal(stopAdmissionsSettled(jobs),false);
 rejectSecond();await responses[1];assert.equal(stopAdmissionsSettled(jobs),true);
 for(const mutate of [j=>j.pop(),j=>j[7].unknown=true,j=>j[7].posted=false,j=>j[7].rejected=false,j=>j[7].accepted=true]){
  const altered=structuredClone(jobs);mutate(altered);assert.equal(stopAdmissionsSettled(altered),false);
 }
});

test('settled Actor timeout cannot authorize an unknown acquisition or dispatch the queued suffix',()=>{
 const report={status:'Failed',unknown:true,processesEnded:true,liveProviderCalls:0,realCredentialReads:0,
  acquisitionObservations:[{jobSeq:2,status:'TIMED_OUT',reason:'APIFY_RUN_TIMED_OUT',cleanup:'SUCCEEDED'}],
  actors:{started:3,settled:3,unknown:0},ledgerRetention:{unsettledOperations:0,unreleasedByProvider:Object.fromEntries(['apify','gemini','naver-local','tavily'].map(p=>[p,true]))},
  measurement:{planned:6,offered:6,notOffered:0,scheduleDropped:0,accepted:6,rejected:0,admissionUnknown:0,terminal:3,unfinished:3,validReady:1,failed:2,
   rows:Array.from({length:6},(_,i)=>({accepted:true,drainConfirmed:i<3,executionEnded:i<3,outcome:i<3?'FAILED':'unfinished',failureCode:i===2?'EXTRACTION_UNAVAILABLE':null}))},
  faultSnapshots:[{permitsByState:{RELEASED:3},flightsByState:{},runtimeConnections:0,idleInTransaction:0,claimed:3,jobsByStatus:{READY:1,FAILED:2,QUEUED:3},demands:0,leases:0}],
  fixtureProviders:[{role:'worker',calls:{'apify.create':3,'apify.cleanup_delete':12,'gemini.generate':2,'naver-local.keyword':2,'naver-local.http500':1,'naver-local.slowHeader':1,'naver-local.slowBody':1}}]};
 const before=structuredClone(report);assert.equal(assertFaultReceipt('SETTLED_MIX',report),true);assert.deepEqual(report,before);
 for(const mutate of [r=>r.unknown=false,r=>r.status='Executed',r=>r.actors.unknown=1,
  r=>r.ledgerRetention.unreleasedByProvider.apify=false,r=>r.measurement.rows[3].executionEnded=true,
  r=>r.fixtureProviders[0].calls['apify.create']=4,r=>r.fixtureProviders[0].calls['naver-local.http500']=0,r=>r.acquisitionObservations[0].reason='NONE']){
  const invalid=structuredClone(report);mutate(invalid);assert.throws(()=>assertFaultReceipt('SETTLED_MIX',invalid));
 }
});

test('physical backlog stop retains missing protocol seal and account claims as unknown',()=>{
 const report={status:'Failed',unknown:true,processesEnded:false,liveProviderCalls:0,realCredentialReads:0,
  fixtureProcessObservations:['api','worker'].map(role=>({role,exited:true,channelsClosed:true,processGroupAlive:false})),
  actors:{started:1,settled:1,unknown:0},ledgerRetention:{unsettledOperations:0,unreleasedByProvider:Object.fromEntries(['apify','gemini','naver-local','tavily'].map(p=>[p,true]))},
  beforeStop:{demands:1,claimed:1,idleInTransaction:0,rabbit:{unacked:1}},waitersCancelled:{demands:0},
  measurement:{planned:8,offered:8,notOffered:0,scheduleDropped:0,accepted:6,rejected:2,admissionUnknown:0,terminal:0,unfinished:6,rows:[]},
  faultSnapshots:[{runtimeConnections:0,idleInTransaction:0,permitsByState:{RELEASED:1},flightsByState:{},demands:0,leases:0,claimed:1,jobsByStatus:{QUEUED:5}}],
  fixtureProviders:[{role:'worker',calls:{'apify.create':1,'apify.cleanup_delete':4}}]};
 const before=structuredClone(report);assert.equal(assertFaultReceipt('STOP_BACKLOG',report),true);assert.deepEqual(report,before);
 for(const mutate of [r=>r.fixtureProcessObservations[1].processGroupAlive=true,r=>r.fixtureProcessObservations[1].channelsClosed=false,
  r=>r.ledgerRetention.unreleasedByProvider.apify=false,r=>r.unknown=false,r=>r.actors.unknown=1,
  r=>r.faultSnapshots[0].claimed=2,r=>r.fixtureProviders[0].calls['apify.create']=2]){
  const invalid=structuredClone(report);mutate(invalid);assert.throws(()=>assertFaultReceipt('STOP_BACKLOG',invalid));
 }
});

import {createServer} from 'node:http';
test('selection proof POST sends the required neutral-v2 contract on its actual HTTP boundary',async()=>{
 let calls=0;const body={selectionContext:{kind:'SOURCE_RESULT'},selections:[]};
 const server=createServer((req,res)=>{
  calls++;assert.equal(req.method,'POST');assert.equal(req.url,'/api/v3/place-selection-proofs');
  assert.equal(req.headers['x-pinpop-place-contract'],'neutral-v2');assert.equal(req.headers.authorization,'Bearer fixture');
  let received='';req.on('data',chunk=>received+=chunk);req.on('end',()=>{assert.deepEqual(JSON.parse(received),body);res.end('{}');});
 });
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
 try{const response=await composeSelectionProof(`http://127.0.0.1:${server.address().port}`,{token:'fixture',signal:AbortSignal.timeout(2000),body});assert.equal(response.status,200);assert.equal(calls,1);}
 finally{await new Promise(resolve=>server.close(resolve));}
});

test('normal fixture rejects partial success and missing address discovery without rewriting the receipt',()=>{
 const arm={planned:6,offered:6,accepted:6,terminal:6,validReady:5,noCandidate:1,
  failed:0,deadline:0,rejected:0,admissionUnknown:0,unfinished:0};
 const report={status:'Executed',unknown:false,processesEnded:true,measurement:{planned:6,protocolFailed:false,scheduleDropped:0,notOffered:0,arms:[arm]},
  fixtureProviders:[{role:'worker',calls:{'apify.create':6,'tavily.extract':1,'naver-local.keyword':6}}]};
 assert.equal(assertNormalReceipt(report,1),true);
 for(const mutate of [r=>{r.measurement.arms[0].validReady=3;r.measurement.arms[0].failed=3;},r=>r.measurement.arms[0].noCandidate=2,
  r=>r.fixtureProviders[0].calls['tavily.extract']=0,r=>r.measurement.arms[0].rejected=1,r=>r.unknown=true]){
  const invalid=structuredClone(report);mutate(invalid);const prior=structuredClone(invalid);assert.throws(()=>assertNormalReceipt(invalid,1));assert.deepEqual(invalid,prior);
 }
});
