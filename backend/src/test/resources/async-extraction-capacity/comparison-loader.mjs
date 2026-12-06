import { apiRequest, withAccessToken, selectedTarget, boundPlan, clientRequestId, publishProgress, BoundedApiGetTimeout } from './comparison-adapter.mjs';
import { confirmHttpProof } from './comparison-proof.mjs';
import { writeFileSync, existsSync } from 'node:fs';
import { isMainThread } from 'node:worker_threads';
import { join } from 'node:path';
function resultDiagnostic(targets,arm,jobSeq,status,code,kind,phase=null){
  const selected=selectedTarget(targets,arm);check(['RESULT_UNAVAILABLE','KNOWN_RESULTLESS_TERMINAL','HTTP_READ_TIMEOUT','RESULT_CONTRACT_REJECTED'].includes(kind));
  writeFileSync(join(targets.proofDirectory,`result-${arm.id}-${jobSeq}.json`),JSON.stringify({version:3,armId:arm.id,generation:selected.ipcGeneration,jobSeq,status,code,kind,phase}),{mode:0o600,flag:'wx'});
}
const check=v=>{if(!v)throw new Error('comparison authenticated result binding unconfirmed');};
const uuid=(value,version)=>typeof value==='string'&&new RegExp(`^[0-9a-f]{8}-[0-9a-f]{4}-${version}[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`).test(value);
export function boundRow(jobSeq,targets,arm){
  const plan=boundPlan(targets),row=plan.jobs[jobSeq];
  check(Number.isSafeInteger(jobSeq)&&jobSeq>=0&&jobSeq<210&&row?.armId===arm.id&&row.resultProfile==='NAVER_V1');return row;
}
function problem(response,codes){const b=response?.body;return b&&Object.keys(b).sort().join(',')==='code,retryable,status,title,type'
  &&b.type==='https://pinpop.example/problems/extraction-job'&&b.title==='Extraction job request failed'&&b.status===response.status
  &&codes[b.code]?.[0]===response.status&&codes[b.code]?.[1]===b.retryable;}
export function selectAutomatic(result,epoch){
  check(result?.schemaVersion==='extraction-job-selection.v4'&&Array.isArray(result.places)&&result.places.length<=10);
  const selected=[];
  for(const place of result.places){check(/^pc-(?:[1-9]|10)$/.test(place.placeContextId)&&Array.isArray(place.lookup?.candidates));
    for(const candidate of place.lookup.candidates){
      check(candidate.sourceEntryId===place.placeContextId&&candidate.identityScheme==='NAVER_LOCAL_PUBLIC_V1'
        &&candidate.evidenceKind==='NAVER_LOCAL'&&candidate.dataEpoch===epoch&&uuid(candidate.placeId,5)
        &&typeof candidate.candidateId==='string'&&candidate.candidateId.length>0
        &&['NEW','EXACT'].includes(candidate.identitySelection));
    }
    const candidate=place.lookup.candidates[0];if(candidate)selected.push({candidateId:candidate.candidateId,sourceEntryId:place.placeContextId,origin:'AUTO'});
  }
  check(new Set(selected.map(s=>s.candidateId)).size===selected.length);return selected;
}
export {offerJob} from './comparison-adapter.mjs';
export function classifyResultEnvelope(job,b,epoch,correlation){
  const result=b?.result;
  check(b?.schemaVersion==='extraction-job-selection.v4'&&b.profile==='NAVER_V1'&&b.dataEpoch===epoch
    &&b.job?.jobId===correlation&&b.job?.schemaVersion==='extraction-job.v2'&&b.job?.dataEpoch===epoch&&b.job.status===job.status
    &&Number.isSafeInteger(result?.resultRevision)&&result.resultRevision>=1&&result.jobId===correlation&&Date.parse(result.expiresAt)>Date.now());
  if(['NO_CANDIDATE','FAILED'].includes(job.status)){check(result.saveProof===null);return 'KNOWN_RESULTLESS_TERMINAL';}
  check(job.status==='READY'&&typeof result.saveProof==='string'&&result.saveProof.length>0);return 'PROOF_EXPECTED';
}
export function composeSelectionProof(origin,{token,signal,body}){
  return apiRequest(origin,'/api/v3/place-selection-proofs',{method:'POST',token,signal,timeoutMs:3000,contract:'neutral-v2',body});
}
export async function readResult({jobSeq,correlation,session,targets,arm,signal}){
  const row=boundRow(jobSeq,targets,arm),selected=selectedTarget(targets,arm);check(uuid(correlation,4));
  const origin=`http://127.0.0.1:${targets.apiPort}`;
  return withAccessToken(session,origin,signal,async(token,identity)=>{
    check(identity.ownerId===targets.owners[row.ownerSlot]);
    const get=(path,progress=false)=>apiRequest(origin,path,{token,signal,contract:'neutral-v2',progress,timeoutMs:3000});
    let phase='STATUS';try{
      const current=await get(`/api/v3/extraction-jobs/${correlation}`),job=current.body;
      if(problem(current,{FEATURE_UNAVAILABLE:[503,true],INTERNAL_RETRYABLE:[503,true]})){resultDiagnostic(targets,arm,jobSeq,current.status,current.body.code,'RESULT_UNAVAILABLE');return{failure:'RESULT_READ_FAILED'};}
      check(current.status===200&&job?.schemaVersion==='extraction-job.v2'&&job.profile==='NAVER_V1'&&job.dataEpoch===selected.epoch
        &&job.jobId===correlation&&['READY','NO_CANDIDATE','FAILED','EXPIRED','CANCELLED'].includes(job.status));
      publishProgress({targets,arm,jobSeq,event:'TERMINAL'});
      phase='PROGRESS';const progress=await get(`/api/v3/extraction-jobs/${correlation}`,true);
      check(progress.status===200&&progress.body?.schemaVersion==='extraction-job-progress.v2'&&progress.body.profile==='NAVER_V1'&&progress.body.dataEpoch===selected.epoch&&progress.body.job?.jobId===correlation);
      phase='RESULT';const response=await get(`/api/v3/extraction-jobs/${correlation}/result`);
      if(response.status!==200){
        check(problem(response,{RESULT_FAILED:[409,false],RESULT_EMPTY:[409,false],RESULT_PROJECTION_INVALID:[409,false],RESULT_EXPIRED:[410,false],FEATURE_UNAVAILABLE:[503,true],INTERNAL_RETRYABLE:[503,true]}));
        resultDiagnostic(targets,arm,jobSeq,response.status,response.body.code,['NO_CANDIDATE','FAILED','EXPIRED','CANCELLED'].includes(job.status)?'KNOWN_RESULTLESS_TERMINAL':'RESULT_UNAVAILABLE');
        // No result revision/proof exists for these known failures. Never invent revision1.
        return{failure:'RESULT_READ_FAILED'};
      }
      const b=response.body,result=b?.result;
      if(classifyResultEnvelope(job,b,selected.epoch,correlation)==='KNOWN_RESULTLESS_TERMINAL'){
        resultDiagnostic(targets,arm,jobSeq,200,job.failureCode??job.status,'KNOWN_RESULTLESS_TERMINAL');return{failure:'RESULT_READ_FAILED'};
      }
      const selections=selectAutomatic(result,selected.epoch);check(selections.length>0);
      phase='COMPOSE';const composed=await composeSelectionProof(origin,{token,signal,
        body:{selectionContext:{kind:'SOURCE_RESULT',jobId:correlation,resultRevision:result.resultRevision},
          url:result.source.normalizedUrl,baseSaveProof:result.saveProof,manualSearchProofs:[],selections}});
      check(composed.status===200&&typeof composed.body?.saveProof==='string'
        &&JSON.stringify(composed.body.selectedCandidateIds)===JSON.stringify(selections.map(s=>s.candidateId)));
      phase='PROOF_CONFIRM';const confirmed=confirmHttpProof(targets.proofDirectory,{campaign:targets.campaign,armId:arm.id,generation:selected.ipcGeneration,
        jobSeq,owner:identity.ownerId,epoch:selected.epoch,job:correlation,revision:result.resultRevision,
        sourceIndex:row.index,proof:composed.body.saveProof,selections,publicPlaceIds:selections.map(selected=>result.places.flatMap(p=>p.lookup.candidates).find(c=>c.candidateId===selected.candidateId).placeId)});
      publishProgress({targets,arm,jobSeq,event:'PROOF_VERIFIED'});return confirmed;
    }catch(error){if(error instanceof BoundedApiGetTimeout&&!signal?.aborted){resultDiagnostic(targets,arm,jobSeq,null,'HTTP_READ_TIMEOUT','HTTP_READ_TIMEOUT');return{failure:'RESULT_READ_FAILED'};}if(!existsSync(join(targets.proofDirectory,`result-${arm.id}-${jobSeq}.json`)))resultDiagnostic(targets,arm,jobSeq,null,'CONTRACT_REJECTED','RESULT_CONTRACT_REJECTED',phase);throw error;}
  });
}

// Fault tests preserve the original receipt. Satisfied expectation is separate from run success.
export function assertFaultReceipt(faultCase,report){
  const m=report.measurement,s=report.faultSnapshots?.[0];
  check(m&&s&&!s.unavailable&&report.liveProviderCalls===0&&report.realCredentialReads===0);
  if(['CREATE_EOF','GEMINI_EOF','STOP_BACKLOG'].includes(faultCase)){
    const ended=report.fixtureProcessObservations;check(Array.isArray(ended)&&ended.length===2&&new Set(ended.map(p=>p.role)).size===2
      &&ended.every(p=>['api','worker'].includes(p.role)&&p.exited===true&&p.channelsClosed===true&&p.processGroupAlive===false));
  }else check(report.processesEnded===true);
  check(m.planned===m.offered+m.notOffered+m.scheduleDropped&&m.accepted+m.rejected+m.admissionUnknown===m.offered);
  check(m.terminal+m.unfinished===m.accepted);
  const worker=report.fixtureProviders.filter(p=>p.role==='worker');check(worker.length===1);
  const calls=worker[0].calls,states=s.permitsByState,flights=s.flightsByState;
  check(s.runtimeConnections===0&&s.idleInTransaction===0);
  if(faultCase==='SETTLED_MIX'){
    // The third Actor is conclusively TIMED-OUT and cleaned, but provides no
    // public-post evidence. The trusted supervisor must preserve that unknown
    // acquisition boundary instead of allowing the queued suffix to dispatch.
    const k=report.actors.started;
    check(Number.isSafeInteger(k)&&k>=1&&k<=6&&report.status==='Failed'&&report.unknown&&m.offered===6&&m.accepted===6
      &&m.terminal===k&&m.unfinished===6-k&&m.failed>=1);
    check(report.actors.settled===k&&report.actors.unknown===0
      &&report.ledgerRetention.unsettledOperations===0
      &&['apify','gemini','naver-local','tavily'].every(provider=>report.ledgerRetention.unreleasedByProvider[provider]===true));
    check(s.claimed===k&&(s.jobsByStatus.QUEUED??0)===6-k);
    check(calls['apify.create']===k&&calls['apify.cleanup_delete']===4*k);
    check(m.rows.length===6&&m.rows.every(row=>row.accepted)
      &&m.rows.filter(row=>row.drainConfirmed&&row.executionEnded).length===k
      &&m.rows.filter(row=>!row.drainConfirmed&&!row.executionEnded&&row.outcome==='unfinished').length===6-k);
    const timeout=m.rows[2];check(timeout.drainConfirmed&&timeout.executionEnded&&timeout.outcome==='FAILED'&&timeout.failureCode==='EXTRACTION_UNAVAILABLE');
    check(report.acquisitionObservations.some(value=>value.jobSeq===2&&value.status==='TIMED_OUT'
      &&value.reason==='APIFY_RUN_TIMED_OUT'&&value.cleanup==='SUCCEEDED'));
    // Simultaneous offers have no guaranteed claim order. A branch not reached
    // before the hard stop remains unobserved; never invent its HTTP response.
    if(m.rows[0].drainConfirmed)check(calls['naver-local.slowHeader']>=1&&calls['naver-local.slowBody']>=1);
    if(m.rows[1].drainConfirmed)check(calls['naver-local.http500']>=1);
    check(s.demands===0&&s.leases===0&&Object.entries(states).every(([state,count])=>state==='RELEASED'||count===0));
  }else if(faultCase==='STOP_BACKLOG'){
    const before=report.beforeStop,cancelled=report.waitersCancelled;
    check(report.status==='Failed'&&before&&cancelled&&m.offered===8&&m.accepted===6&&m.rejected===2);
    check(before.demands>=1&&before.claimed===1&&before.idleInTransaction===0&&before.rabbit.unacked<=4&&cancelled.demands===0&&s.claimed===before.claimed);
    check(calls['apify.create']===1&&s.demands===0&&s.leases===0&&s.jobsByStatus.QUEUED>=1);
    check(report.actors.started===1&&report.actors.settled===1&&report.actors.unknown===0
      &&calls['apify.cleanup_delete']===4&&report.ledgerRetention.unsettledOperations===0);
    if(report.unknown){
      check(m.unfinished>0&&['apify','gemini','naver-local','tavily'].every(provider=>report.ledgerRetention.unreleasedByProvider[provider]===true));
    }else{
      check(report.processesEnded===true&&m.terminal===1&&m.rows.filter(row=>row.executionEnded).length===1);
    }
    // Physical process exit does not replace a missing original quiescence seal.
    // Keep the supervisor's literal UNKNOWN/processesEnded and unfinished rows.
    check(Object.entries(states).every(([state,count])=>state==='RELEASED'||count===0));
  }else{
    check(report.status==='Failed'&&m.offered===1&&m.notOffered===3&&m.arms[1].offered===0&&calls['apify.create']===1);
    check(report.faultSnapshots[1]&&!report.faultSnapshots[1].unavailable&&report.faultSnapshots[1].claimed===0&&report.faultSnapshots[1].rabbit?.namespace==='KNOWN_UNUSED');
    if(['CREATE_EOF','GEMINI_EOF'].includes(faultCase)){const provider=faultCase==='CREATE_EOF'?'apify':'gemini';
      check(report.originalReceipt?.providers?.[provider]?.chargedReservedMicrousd>0&&report.ledgerRetention?.unreleasedByProvider?.[provider]===true&&report.ledgerRetention.unsettledOperations>=1);}
    if(faultCase==='CREATE_EOF')check(report.unknown&&(states.UNKNOWN??0)+(states.DISPATCHING??0)+(states.ARMED??0)>0);
    else if(faultCase==='GEMINI_EOF')check(report.unknown&&calls['gemini.generate']===1&&(flights.UNKNOWN??0)+(flights.ARMED??0)>0);
    else{check(['CREATE_401','CREATE_403','CREATE_429'].includes(faultCase));check(!calls['gemini.generate']&&!calls['naver-local.keyword']);}
  }
  return true;
}

/** STOP observes every HTTP admission response before cancelling callbacks. */
export function stopAdmissionsSettled(jobs){
  return jobs.length===8&&jobs.every(job=>job.posted===true&&!job.unknown&&!job.dropped&&(job.accepted===true||job.rejected===true))
    &&jobs.filter(job=>job.accepted===true).length===6&&jobs.filter(job=>job.rejected===true).length===2;
}

/** Normal fixture has four named, one address discovery and one empty result per arm. */
export function assertNormalReceipt(report,armCount){
  const m=report.measurement;check(Number.isSafeInteger(armCount)&&armCount>=1&&m);
  check(report.status==='Executed'&&report.unknown===false&&report.processesEnded===true&&m.protocolFailed===false);
  check(m.planned===armCount*6&&m.arms.length===armCount&&m.scheduleDropped===0&&m.notOffered===0);
  for(const arm of m.arms){
    check(arm.planned===6&&arm.offered===6&&arm.accepted===6&&arm.terminal===6&&arm.validReady===5&&arm.noCandidate===1);
    check(['failed','deadline','rejected','admissionUnknown','unfinished'].every(key=>arm[key]===0));
  }
  const workers=report.fixtureProviders.filter(p=>p.role==='worker');
  check(workers.length===armCount&&workers.every(p=>p.calls['apify.create']===6&&p.calls['tavily.extract']>=1&&p.calls['naver-local.keyword']>=5));
  return true;
}

/** Explicit loopback-only integration. The live operator uses the trusted pilot run entrypoint. */
export async function runSynthetic(inputPath){
  const {readFileSync,writeFileSync,readdirSync,existsSync}=await import('node:fs');
  const {execFileSync}=await import('node:child_process');const {join}=await import('node:path');
  const {pathToFileURL}=await import('node:url');const {createHash,randomUUID}=await import('node:crypto');
  const {bindingDigest,selectedTarget}=await import('./comparison-adapter.mjs');
  const {COMPARISON_CONTRACT,validateComparisonPlan,FAULT_CASES}=await import('./comparison-plan.mjs');
  const {summarize}=await import('./comparison-proof.mjs');
  const settings=JSON.parse(readFileSync(inputPath));check(settings.mode==='synthetic-loopback-only');
  const faultCase=settings.faultCase??'NORMAL';check(FAULT_CASES.includes(faultCase));
  const root=settings.sourceRoot,sha=x=>createHash('sha256').update(x).digest('hex');
  const candidate=execFileSync('/usr/bin/git',['rev-parse','HEAD'],{cwd:root,encoding:'utf8'}).trim();check(/^[0-9a-f]{40}$/.test(candidate));
  const {adapterProxy,runNaverMeasurement}=await import(pathToFileURL(join(root,'scripts/harness/paid-work-pilot.mjs')));
  const {AsyncPilotSupervisor}=await import(pathToFileURL(join(root,'scripts/harness/paid-pilot-supervisor.mjs')));
  const {AsyncPilotLedger}=await import(pathToFileURL(join(root,'scripts/harness/paid-pilot-ledger.mjs')));
  const measurement=JSON.parse(readFileSync(settings.targets.planPath));
  const psql=settings.targets.psql;
  const {version,sourceInputs,owners,seed,...contract}=COMPARISON_CONTRACT;
  const comparison={...contract,seed,fixtureSha256:sha(faultCase==='NORMAL'?'w5-synthetic-four-named-address-empty-loopback-40ms-v1':`w5-fault-v1:${faultCase}:40-40-25-25ms:8s-latch`),budgetCaps:settings.targets.budgetCaps,
    targets:measurement.arms.map(arm=>{const t=selectedTarget(settings.targets,arm);return{id:arm.targetId,application:t.db.identity,rabbit:t.rabbit.identity,cacheStateSha256:t.cacheStateSha256};})};
  const targets={application:comparison.targets[0].application,rabbit:comparison.targets[0].rabbit,control:'synthetic-memory-control-no-live-authority',
    controlBinding:{systemIdentifier:'2234567890123456789'}};
  const fields=['scope','profile','eligible','retentionVerified','externalUsageKnown','noOverageVerified','availableMicrousd','availableCalls','availableConcurrency','availableUsageMicrounits'];
  const providers={},secrets={};
  for(const provider of ['apify','gemini','naver-local','tavily']){
    const paidGemini=provider==='gemini',apify=provider==='apify',credits=provider==='tavily';
    const concurrency=apify?4:paidGemini||credits?2:4;
    const policy={profile:paidGemini?'gemini-3.5-flash-lite-standard-usd-0.30-0.03-2.50-v1':'synthetic-only-v3',eligibility:'synthetic-loopback-only-no-live-permission',
      identity:{method:'reviewed-binding',endpoint:'reviewed-binding-digest',responseFields:fields,timeoutMs:2000,maxCalls:4,chargedMicrousd:0},
      limits:{concurrency,ratePerSecond:1000,calls:measurement.jobs.length*(provider==='naver-local'?30:credits?10:1),controlCalls:4+(apify?measurement.jobs.length*10:0),cleanupCalls:apify?measurement.jobs.length*12:0,
        costMicrousd:500000000,chargedMicrousd:500000000,usageMicrounits:credits?10000000000:0},
      maxCallMs:10000,cleanupReserveMs:apify?5000:0,callCostMicrousd:paidGemini?335053:1,controlCostMicrousd:1,
      callChargedMicrousd:paidGemini?335053:0,controlChargedMicrousd:0,callUsageMicrounits:credits?1000000:0,
      ...(apify?{actorMaxCostMicrousd:50000,actorMaxChargedMicrousd:50000}:{})};
    const credential=provider==='naver-local'?JSON.stringify({clientId:'synthetic-fixture',clientSecret:'synthetic-fixture'}):'synthetic-fixture';
    const evidence={version:3,provider,credentialSha256:sha(credential),eligibilityReference:policy.eligibility,
      verifiedAt:new Date(Date.now()-1000).toISOString(),validUntil:new Date(Date.now()+26*3600000).toISOString(),
      policySha256:bindingDigest(policy),httpAdditionalChargeZeroVerified:!paidGemini,actorHardCapVerified:true,actorNoOverageVerified:true,
      scope:`synthetic-${settings.targets.campaign}-${provider}`,profile:policy.profile,eligible:true,retentionVerified:true,externalUsageKnown:true,
      noOverageVerified:!paidGemini,availableMicrousd:500000000,availableCalls:50000,availableConcurrency:concurrency,
      availableUsageMicrounits:credits?10000000000:0};
    policy.identity.endpoint=`sha256:${bindingDigest(evidence)}`;providers[provider]=policy;secrets[provider]=JSON.stringify({credential,accountEvidence:evidence});
  }
  const classpath=[settings.fixtureJar,join(settings.bundle,'comparison.jar')].join(':');
  const jvm=['-Xms128m','-Xmx512m','-Duser.timezone=UTC','-Djdk.httpclient.disableRetryConnect=true','-Djdk.httpclient.redirects.retrylimit=1',
    '--add-opens=java.base/java.io=ALL-UNNAMED','-cp',classpath,'com.pinpop.extractionjob.benchmark.comparison.ComparisonLoopbackRuntime'];
  const policies=[['paid-work-pilot-naver-parallel-comparison','naver-parallel-comparison-v3'],
    ['paid-work-pilot-naver-v32-comparison','naver-parallel-comparison-v32-v1']].map(([slug,profile])=>{
      const path=`docs/specs/features/${slug}/spec.md`;
      const ref=execFileSync('/usr/bin/git',['log','-1','--format=%H','--',path],{cwd:root,encoding:'utf8'}).trim();
      const bytes=execFileSync('/usr/bin/git',['show',`${ref}:${path}`],{cwd:root});check(bytes.equals(readFileSync(join(root,path))));
      return{path,ref,sha256:sha(bytes),profile};
    });
  const config={version:3,manifest:settings.targets.manifest,targets,providers,policies,
    window:{runSeconds:21600,cleanupSeconds:360},runtime:{adapter:'backend/src/test/resources/async-extraction-capacity/comparison-adapter.mjs',
      artifacts:[psql,{path:'/bin/ps',sha256:sha(readFileSync('/bin/ps'))}],comparison,
      processes:Object.fromEntries(['api','worker'].map(role=>[role,{executable:settings.java,args:[...jvm,role,...(faultCase==='NORMAL'?[]:[faultCase])]}]))}};
  validateComparisonPlan(measurement,config);
  const plan={candidate,config,measurement,inputs:JSON.parse(readFileSync(settings.targets.manifest.path)),recordKey:`synthetic-${randomUUID()}`,approvalHash:'synthetic-not-human-live-approval'};
  class MemoryStore{state={records:{},accounts:{}};queue=Promise.resolve();transaction(change){const result=this.queue.then(()=>{const next=structuredClone(this.state);const value=change(next,Date.now());this.state=next;return value;});this.queue=result.catch(()=>{});return result;}}
  const store=new MemoryStore(),ledger=new AsyncPilotLedger(store,plan,'synthetic-loopback-only');await ledger.register();
  const proxy=adapterProxy(root,plan),adapter={...proxy};
  let inputCount=0;adapter.checkInput=async(...args)=>{const ordinal=inputCount++;try{return await proxy.checkInput(...args);}catch(error){console.error('fixture input callback failed',ordinal);throw error;}};
  for(const name of ['verifyTargets','verifyAccount','prepareArm','readQuota','observeResources','offerJob','readResult']){adapter[name]=async args=>{try{return await proxy[name](args);}catch(error){console.error('fixture callback failed',name,error.message);if(name==='verifyTargets'){try{await(await import('./comparison-adapter.mjs')).verifyTargets({...args,signal:new AbortController().signal});}catch(detail){console.error('fixture target diagnostic',detail.name,detail.code??null,String(detail.stderr??'').split('\n')[0].replace(/https?:\/\/\S+/g,'[url]').slice(0,200),String(detail.stack).split('\n').filter(line=>line.trim().startsWith('at ')).slice(0,4).join('\n'));}}throw error;}};}
  const supervisor=new AsyncPilotSupervisor({root,plan,ledger,adapter,readCredentials:()=>({targets:settings.targets,sessions:settings.targets.sessionPaths,providers:secrets})});
  for(const method of ['openArm','closeArm','readQuota']){const call=supervisor[method].bind(supervisor);supervisor[method]=async(...args)=>{try{return await call(...args);}catch(error){console.error('fixture supervisor phase',method,error.message);throw error;}};}
  let beforeStop=null,waitersCancelled=null,stopWatcher=null,stopWatcherFailed=false;
  const state=(arm,unused=false)=>import('./comparison-adapter.mjs').then(module=>module.readSyntheticFaultSnapshot({targets:settings.targets,arm,signal:AbortSignal.timeout(3500),unused}));
  const maybeStopWatcher=(role,message)=>{
    if(faultCase!=='STOP_BACKLOG'||stopWatcher||role!=='worker'||message.type!=='HTTP_REQUEST'||message.operation!=='create')return;
    stopWatcher=(async()=>{
      const arm=measurement.arms[0],generation=selectedTarget(settings.targets,arm).ipcGeneration;
      const entered=join(settings.targets.proofDirectory,`fixture-${generation}-STOP_BACKLOG-entered.json`),release=join(settings.targets.proofDirectory,`fixture-${generation}-STOP_BACKLOG-release`);
      const until=performance.now()+6500;
      while(performance.now()<until){
        const snapshot=await state(arm),jobs=[...supervisor.jobs.values()];
        if(stopAdmissionsSettled(jobs)&&existsSync(entered)&&snapshot.claimed===1&&snapshot.demands>=1&&(snapshot.permitsByState.DISPATCHING??0)===1){
          await Promise.all(jobs.map(job=>job.admission));check(performance.now()<until);
          check(snapshot.rabbit.unacked<=4);beforeStop=snapshot;await supervisor.stop();
          while(performance.now()<until){const next=await state(arm);if(next.demands===0){waitersCancelled=next;break;}await new Promise(resolve=>setTimeout(resolve,40));}
          check(waitersCancelled);writeFileSync(release,'release',{mode:0o600,flag:'wx'});return;
        }
        await new Promise(resolve=>setTimeout(resolve,40));
      }
      throw new Error('actual stop/backlog milestone not observed');
    })().catch(async()=>{stopWatcherFailed=true;await supervisor.stop();});
  };
  const original=supervisor.handle.bind(supervisor);supervisor.handle=async(...args)=>{try{const result=await original(...args);maybeStopWatcher(args[0],args[1]);return result;}catch(error){console.error('fixture event failed',args[0],args[1].type,error.message);throw error;}};
  let measured={complete:false,exitCode:1},receipt,report;
  const watchdog=setTimeout(()=>void supervisor.stop(),3600000);
  try{await supervisor.prepare();await supervisor.begin();console.log('W5 synthetic target/account preflight complete');measured=await runNaverMeasurement(plan,supervisor);}
  finally{clearTimeout(watchdog);receipt=await supervisor.finish(measured.complete,measured.exitCode);if(stopWatcher)await stopWatcher;
    for(const role of ['api','worker']){const p=join(settings.targets.proofDirectory,`fixture-failure-${role}.txt`);if(existsSync(p))console.error(readFileSync(p,'utf8'));}
    const rows=receipt.measurement?.rows??[];
    const faultSnapshots=faultCase==='NORMAL'?[]:await Promise.all(measurement.arms.map(async (arm,index)=>{try{return await state(arm,index>0);}catch{return{armId:arm.id,unavailable:true};}}));
    const fixtureProcessObservations=[...supervisor.children.values()].map(child=>({role:child.role,exited:child.exited===true,channelsClosed:child.channelClosed===true,
      processGroupAlive:child.alive(),exitCode:child.exitCode??null,signal:child.signal??null}));
    const ledgerRow=store.state.records[plan.recordKey];
    const ledgerRetention={unsettledOperations:Object.values(ledgerRow.operations).filter(op=>!op.cleaned).length,
      unreleasedByProvider:Object.fromEntries(Object.entries(ledgerRow.accounts).map(([provider,key])=>[provider,store.state.accounts[key]?.released!==true]))};
    report={version:3,originalReceipt:receipt,ledgerRetention,fixtureProcessObservations,faultCase,fixtureExpectationSatisfied:false,beforeStop,waitersCancelled,stopWatcherFailed,faultSnapshots,kind:'synthetic-loopback-only',sourceRef:candidate,planSha256:settings.targets.planSha256,
      status:receipt.status,unknown:receipt.unknown,processesEnded:receipt.processesEnded,measurement:receipt.measurement,
      arms:(receipt.measurement?.arms??[]).map(arm=>({...arm,summary:summarize(rows.filter(r=>r.armId===arm.id).map(r=>({...r,eligible:r.proof==='valid'})),arm.planned,arm.elapsedMs??null)})),
      resultObservations:readdirSync(settings.targets.proofDirectory).filter(n=>/^result-.*\.json$/.test(n)).sort().map(n=>JSON.parse(readFileSync(join(settings.targets.proofDirectory,n)))),
      poolObservations:readdirSync(settings.targets.proofDirectory).filter(n=>/^pool-.*\.json$/.test(n)).sort().map(n=>JSON.parse(readFileSync(join(settings.targets.proofDirectory,n)))),
      drainObservations:readdirSync(settings.targets.proofDirectory).filter(n=>/^drain-[a-z0-9-]+-\d+\.json$/.test(n)).sort().map(n=>JSON.parse(readFileSync(join(settings.targets.proofDirectory,n)))),
      sourceReadiness:readdirSync(settings.targets.proofDirectory).filter(n=>/^source-readiness-\d+\.json$/.test(n)).sort().map(n=>JSON.parse(readFileSync(join(settings.targets.proofDirectory,n)))),
      workerDiagnostics:readdirSync(settings.targets.proofDirectory).filter(n=>/^worker-diagnostics-\d+\.json$/.test(n)).sort().map(n=>JSON.parse(readFileSync(join(settings.targets.proofDirectory,n)))),
      acquisitionObservations:readdirSync(settings.targets.proofDirectory).filter(n=>/^acquisition-\d+\.json$/.test(n)).sort().map(n=>JSON.parse(readFileSync(join(settings.targets.proofDirectory,n)))),
      providerHTTP:receipt.httpTimings??[],resources:receipt.resources??[],actors:receipt.actors,liveProviderCalls:0,realCredentialReads:0,
      controlStore:'synthetic-memory; durable PG CAS and UNKNOWN verified by Reviewed governor',
      fixtureProviders:readdirSync(settings.targets.proofDirectory).filter(n=>/^fixture-provider-counts-\d+-(?:api|worker)\.json$/.test(n)).sort().map(n=>JSON.parse(readFileSync(join(settings.targets.proofDirectory,n))))};
    if(faultCase==='SETTLED_MIX'){
      const calls=report.fixtureProviders.find(value=>value.role==='worker')?.calls??{};
      report.faultBranchObservations=Object.fromEntries(['http500','slowHeader','slowBody'].map(branch=>[branch,
        (calls[`naver-local.${branch}`]??0)>0?'OBSERVED':'UNOBSERVED']));
    }
    if(faultCase!=='NORMAL'){try{report.fixtureExpectationSatisfied=!stopWatcherFailed&&assertFaultReceipt(faultCase,report);}catch{/* Preserve original failed/UNKNOWN evidence and expectation failure. */}}
    writeFileSync(settings.output,JSON.stringify(report,null,2)+'\n',{mode:0o600,flag:'wx'});
  }
  if(faultCase!=='NORMAL'){check(report.fixtureExpectationSatisfied);return receipt;}
  assertNormalReceipt(report,measurement.arms.length);check(receipt.actors.started>0);
  return receipt;
}
if(isMainThread&&process.argv[1]&&new URL(import.meta.url).pathname===process.argv[1]){
  if(process.argv.length===4&&process.argv[2]==='quota-fixture'){void(async()=>{const fs=await import('node:fs');const input=JSON.parse(fs.readFileSync(process.argv[3]));const result=await(await import('./comparison-adapter.mjs')).quotaCarryFixture(input.targets);fs.writeFileSync(input.output,JSON.stringify(result,null,2)+'\n',{mode:0o600,flag:'wx'});})().catch(error=>{console.error(error.stack);process.exitCode=1;});}
  else if(process.argv.length!==4||process.argv[2]!=='synthetic')throw new Error('synthetic fixture input required');
  else void runSynthetic(process.argv[3]).catch(error=>{console.error(error.stack);process.exitCode=1;});
}
