import { createHash, timingSafeEqual } from 'node:crypto';
import { constants, openSync, closeSync, fstatSync, readFileSync, realpathSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { isPreparedLivePlan } from './comparison-plan.mjs';
import { validateNaverBudgetWindows } from '../../../../../scripts/harness/paid-pilot-contract.mjs';
const check=v=>{if(!v)throw new Error('comparison proof observation unconfirmed');};
export function proofDigest({campaign,armId,generation,jobSeq,owner,epoch,job,revision,proof,selections,publicPlaceIds}){
  const hash=createHash('sha256');
  for(const value of ['pinpop-w5-result-proof-v3',campaign,armId,String(generation),String(jobSeq),owner,epoch,job,String(revision),proof,JSON.stringify(selections),JSON.stringify(publicPlaceIds)]){
    check(typeof value==='string');const b=Buffer.from(value),length=Buffer.alloc(4);length.writeInt32BE(b.length);hash.update(length);hash.update(b);
  }return hash.digest('hex');
}
export function confirmHttpProof(directory,observed){
  check(realpathSync(directory)===directory && (statSync(directory).mode&0o777)===0o700 && statSync(directory).uid===process.getuid());
  const path=join(directory,`proof-${observed.armId}-${observed.jobSeq}.json`);
  const fd=openSync(path,constants.O_RDONLY|constants.O_NOFOLLOW);try{
    const st=fstatSync(fd);check(st.isFile()&&st.uid===process.getuid()&&(st.mode&0o777)===0o600&&st.size<=8192);
    const value=JSON.parse(readFileSync(fd));
    check(Object.keys(value).sort().join(',')==='binding,campaign,digest,eligible,generation,jobSeq,proof,publicPlaceIds,version'
      &&value.version===3&&value.campaign===observed.campaign&&value.generation===observed.generation
      &&value.jobSeq===observed.jobSeq&&value.eligible===true&&value.proof==='valid'&&/^[0-9a-f]{64}$/.test(value.digest));
    check(Array.isArray(observed.publicPlaceIds)&&observed.publicPlaceIds.length===observed.selections.length&&JSON.stringify(value.publicPlaceIds)===JSON.stringify(observed.publicPlaceIds));
    check(timingSafeEqual(Buffer.from(value.digest,'hex'),Buffer.from(proofDigest(observed),'hex')));
    const b=value.binding;
    check(b.profile==='NAVER_V1'&&b.placeContract==='neutral-v2'&&b.resultSchema==='instagram-place-candidate-resolution.v6'
      &&b.selectionSchema==='extraction-job-selection.v4'&&b.purpose==='PLACE_SAVE_SELECTION_V6'
      &&b.correlation===observed.job&&b.resultRevision===observed.revision&&b.sourceIndex===observed.sourceIndex
      &&b.ownerEpochSha256===createHash('sha256').update(`${observed.owner}:${observed.epoch}`).digest('hex')
      &&b.sourceEntryCount===new Set(observed.selections.map(s=>s.sourceEntryId)).size&&b.signatureVerified===true
      &&b.publicUuidScheme==='NAVER_LOCAL_PUBLIC_V1'&&b.internalUuidScheme==='UUIDv4');
    return {proof:value.proof,eligible:value.eligible,binding:b};
  }finally{closeSync(fd);}
}
export function summarize(rows,planned,elapsedMs){
  check(Number.isSafeInteger(planned)&&planned>=rows.length&&(elapsedMs==null||(Number.isFinite(elapsedMs)&&elapsedMs>=0)));
  const count=f=>rows.filter(f).length,terminal=rows.filter(r=>r.accepted&&r.drainConfirmed===true);
  const valid=terminal.filter(r=>r.executionEnded===true&&['READY','PARTIAL_READY'].includes(r.outcome)
    &&r.proof==='valid'&&r.eligible===true&&Number.isFinite(r.e2eMs)&&r.e2eMs>=0&&r.e2eMs<=900000);
  const distribution=(population,key)=>{const values=population.map(r=>r[key]).filter(v=>Number.isFinite(v)&&v>=0).sort((a,b)=>a-b);
    return {observed:values.length,missing:population.length-values.length,
      mean:values.length?values.reduce((a,b)=>a+b,0)/values.length:null,
      p50:values.length?values[Math.ceil(values.length*.5)-1]:null,
      p95:values.length?values[Math.ceil(values.length*.95)-1]:null,max:values.at(-1)??null};};
  const latency=population=>({population:population.length,queueMs:distribution(population,'queueMs'),serviceMs:distribution(population,'serviceMs'),e2eMs:distribution(population,'e2eMs')});
  return {planned,offered:count(r=>r.posted),accepted:count(r=>r.accepted),rejected:count(r=>r.rejected),
    admissionUnknown:count(r=>r.admissionUnknown),notPosted:planned-count(r=>r.posted),
    unfinished:count(r=>r.accepted&&r.drainConfirmed!==true),terminal:terminal.length,validReady:valid.length,
    full:valid.filter(r=>r.outcome==='READY').length,partial:valid.filter(r=>r.outcome==='PARTIAL_READY').length,
    noCandidate:count(r=>r.outcome==='NO_CANDIDATE'),failed:count(r=>r.outcome==='FAILED'),
    deadline:count(r=>r.outcome==='EXPIRED'||r.failureCode==='PROCESSING_DEADLINE_EXCEEDED'),
    elapsedMs:elapsedMs??null,validGoodputPerMinute:elapsedMs>0?valid.length/(elapsedMs/60000):null,latency:{allTerminal:latency(terminal),validReady:latency(valid)}};
}

const receiptProviders=['apify','gemini','naver-local','tavily'];
const operationProvider={create:'apify',observe:'apify',result:'apify',abort:'apify',cleanupObserve:'apify',
  deleteRun:'apify',deleteDataset:'apify',deleteStore:'apify',deleteQueue:'apify',generate:'gemini',naverLocal:'naver-local',tavilyExtract:'tavily'};
const failures=['SOURCE_UNAVAILABLE','EXTRACTION_UNAVAILABLE','PLACE_PROVIDER_UNAVAILABLE','RESULT_INVALID','RESULT_TOO_LARGE',
  'PROCESSING_OUTCOME_UNKNOWN','PROCESSING_DEADLINE_EXCEEDED','INFRASTRUCTURE_UNAVAILABLE','PROVIDER_BUDGET_EXHAUSTED','RETENTION_NOT_AUTHORIZED'];
const workerFailures=['PREPARATION_EXCEPTION','COMPLETION_EXCEPTION','COMPLETION_REJECTED'];
const tallyFields=['calls','controlCalls','cleanupCalls','identityCalls','binds','costMicrousd','chargedMicrousd',
  'chargedReservedMicrousd','billingExceptions','observedOverageMicrousd','inflight','cleanupInflight','maxInflight',
  'usageMicrounits','reportedUsageMicrounits'];
const countFields=['offered','accepted','rejected','admissionUnknown','terminal','unfinished','validReady','fullValidReady',
  'partialValidReady','noCandidate','deadline','failed','proofNotObserved'];
const closed=(value,keys,required=keys)=>{
  check(value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).every(key=>keys.includes(key))
    &&required.every(key=>Object.hasOwn(value,key)));
};
const nonnegative=value=>Number.isSafeInteger(value)&&value>=0;
const finiteOrNull=value=>value===null||typeof value==='number'&&Number.isFinite(value)&&value>=0;
const distribution=(rows,key)=>{
  const values=rows.map(row=>row[key]).filter(value=>value!==null).sort((a,b)=>a-b);
  return{observed:values.length,missing:rows.length-values.length,mean:values.length?values.reduce((a,b)=>a+b,0)/values.length:null,
    p50:values.length?values[Math.ceil(values.length*.5)-1]:null,p95:values.length?values[Math.ceil(values.length*.95)-1]:null,max:values.at(-1)??null};
};
const validReceiptRow=row=>row.accepted&&row.drainConfirmed&&row.executionEnded&&['READY','PARTIAL_READY'].includes(row.outcome)
  &&row.proof==='valid'&&row.e2eMs!==null&&row.e2eMs<=900000;
function receiptCounts(rows,prepared=false){
  const count=predicate=>rows.filter(predicate).length;
  const valid=rows.filter(validReceiptRow);
  return{offered:count(row=>row.posted),accepted:count(row=>row.accepted),rejected:count(row=>row.rejected),
    admissionUnknown:count(row=>row.admissionUnknown),...(prepared?{driverUnknown:count(row=>row.driverUnknown)}:{}),terminal:count(row=>row.accepted&&row.drainConfirmed),
    unfinished:count(row=>row.accepted&&!row.drainConfirmed),validReady:valid.length,
    fullValidReady:valid.filter(row=>row.outcome==='READY').length,partialValidReady:valid.filter(row=>row.outcome==='PARTIAL_READY').length,
    noCandidate:count(row=>row.outcome==='NO_CANDIDATE'),deadline:count(row=>row.outcome==='EXPIRED'||row.failureCode==='PROCESSING_DEADLINE_EXCEEDED'),
    failed:count(row=>row.outcome==='FAILED'),proofNotObserved:count(row=>row.accepted&&!['valid','not-eligible','proof-failed'].includes(row.proof))};
}
function receiptLatencies(rows){
  const populations={allTerminal:rows.filter(row=>row.accepted&&row.drainConfirmed),
    validReady:rows.filter(validReceiptRow)};
  return Object.fromEntries(Object.entries(populations).map(([key,values])=>[key,{population:values.length,
    ...Object.fromEntries(['queueMs','serviceMs','e2eMs'].map(metric=>[metric,distribution(values,metric)]))}]));
}
/** Bind this receipt to the reviewed launcher's one-time live collection. */
export function confirmTerminalCollection(receipt,context,processExitCode,collection){
  closed(collection,['version','sourceRef','controlBaseRef','planSha256','campaign','generations','recordPath','executionCommand',
    'contextSha256','receiptSha256','receiptCanonicalSha256','pidSha256','processExitSha256','exitCode','startedAt','finishedAt']);
  check(collection.version===1&&collection.exitCode===processExitCode);
  for(const key of ['sourceRef','controlBaseRef','planSha256','campaign','recordPath','executionCommand'])check(collection[key]===context[key]);
  closed(collection.generations,context.plan.arms.map(arm=>arm.id));
  check(Object.entries(context.generations).every(([arm,generation])=>collection.generations[arm]===generation));
  check(['contextSha256','receiptSha256','receiptCanonicalSha256','pidSha256','processExitSha256']
    .every(key=>/^[0-9a-f]{64}$/.test(collection[key]))
    &&collection.receiptCanonicalSha256===createHash('sha256').update(JSON.stringify(receipt)).digest('hex'));
  check(nonnegative(collection.startedAt)&&nonnegative(collection.finishedAt)&&collection.finishedAt>=collection.startedAt);
}
export function summarizeReceipt(receipt,context,processExitCode,collection){
  check(nonnegative(processExitCode)&&processExitCode<=255);
  confirmTerminalCollection(receipt,context,processExitCode,collection);
  if(receipt?.status==='Approved')return{available:false,reason:'receipt-is-not-terminal'};
  closed(receipt,['status','result','attempts','started','finished','unknown','exitCode','providers','switches','version',
    'http','actors','armCheckpoints','budgetWindows','processesEnded','measurement','overhead','httpTimings','resources']);
  check(['Executed','Failed','Cancelled'].includes(receipt.status)&&receipt.version===3&&typeof receipt.unknown==='boolean'
    &&typeof receipt.processesEnded==='boolean'&&nonnegative(receipt.attempts)&&nonnegative(receipt.finished)
    &&(receipt.started===null||nonnegative(receipt.started)&&receipt.started<=receipt.finished)
    &&(nonnegative(receipt.exitCode)||['N/A','Unknown'].includes(receipt.exitCode))
    &&receipt.result===({Executed:'Pass',Failed:'Fail',Cancelled:'Not run'})[receipt.status]);
  const plan=context.plan,m=receipt.measurement,armIds=plan.arms.map(arm=>arm.id),prepared=isPreparedLivePlan(plan);
  check(!plan.arms.some(arm=>arm.backlogCap===0)||prepared);
  const fields=[...countFields,...(prepared?['driverUnknown']:[])];
  check(Array.isArray(receipt.armCheckpoints)&&receipt.armCheckpoints.length<=armIds.length);
  let entered=receipt.started;
  for(const [index,checkpoint] of receipt.armCheckpoints.entries()){
    closed(checkpoint,['armId','entered']);
    check(checkpoint.armId===armIds[index]&&nonnegative(checkpoint.entered)&&entered!==null
      &&checkpoint.entered>=entered&&checkpoint.entered<=receipt.finished);
    entered=checkpoint.entered;
  }
  if(receipt.status==='Executed')check(receipt.armCheckpoints.length===armIds.length);
  check(Array.isArray(receipt.budgetWindows));
  if(receipt.budgetWindows.length){
    const latest=receipt.budgetWindows.at(-1)?.utcHour;
    validateNaverBudgetWindows(receipt.budgetWindows,context.budgetCaps,latest);
    check(latest<=Math.floor(receipt.finished/3600000));
    if(receipt.armCheckpoints.length)check(latest>=Math.floor(entered/3600000));
  }else check(receipt.armCheckpoints.length===0&&receipt.status!=='Executed');
  closed(m,['version','planned',...fields,'scheduleDropped','notOffered','protocolFailed','rows','arms','queueMeaning','campaignElapsedMs']);
  check(m.version===3&&m.planned===plan.jobs.length&&typeof m.protocolFailed==='boolean'&&finiteOrNull(m.campaignElapsedMs)
    &&Array.isArray(m.rows)&&m.rows.length<=m.planned&&Array.isArray(m.arms)&&m.arms.length===plan.arms.length
    &&m.queueMeaning==='durable-accepted-to-claim-includes-preclaim-capacity-wait');
  if(receipt.status==='Executed')check(receipt.unknown===false&&receipt.processesEnded===true
    &&m.protocolFailed===false&&receipt.exitCode===0&&processExitCode===0&&m.unfinished===0&&m.admissionUnknown===0
    &&m.campaignElapsedMs!==null&&(!prepared||m.driverUnknown===0));
  const rowFields=['jobSeq','armId','posted','accepted','rejected','admissionUnknown',...(prepared?['driverUnknown']:[]),'outcome','proof','cache','failureCode','workerFailure',
    'executionEnded','drainConfirmed','waits','cacheDetails','queueMs','serviceMs','e2eMs','resultFailure','budgetReserved'];
  const seenJobSeq=new Set();
  for(const row of m.rows){
    closed(row,rowFields);
    check(nonnegative(row.jobSeq)&&row.jobSeq<plan.jobs.length&&!seenJobSeq.has(row.jobSeq)
      &&plan.jobs[row.jobSeq].armId===row.armId);
    seenJobSeq.add(row.jobSeq);
    if(prepared)check(typeof row.driverUnknown==='boolean'&&(!row.driverUnknown||!row.posted&&!row.accepted&&!row.rejected)
      &&(row.posted?!row.driverUnknown:!row.admissionUnknown));
    check(armIds.includes(row.armId)&&['posted','accepted','rejected','admissionUnknown','executionEnded','drainConfirmed'].every(key=>typeof row[key]==='boolean')
      &&(row.posted?Number(row.accepted)+Number(row.rejected)+Number(row.admissionUnknown)===1:
        !row.accepted&&!row.rejected&&(!row.admissionUnknown||receipt.status==='Failed'))
      &&(!row.drainConfirmed&&!row.executionEnded||row.accepted)
      &&(!row.drainConfirmed||row.outcome!=='unfinished')
      &&(row.outcome==='unfinished'||row.accepted)
      &&['READY','PARTIAL_READY','NO_CANDIDATE','FAILED','EXPIRED','CANCELLED','unfinished'].includes(row.outcome)
      &&['valid','not-eligible','proof-failed','not-observed'].includes(row.proof)&&[null,'HIT','MISS','NONE'].includes(row.cache)
      &&(row.failureCode===null||failures.includes(row.failureCode))&&(row.workerFailure===null||workerFailures.includes(row.workerFailure))
      &&[null,'RESULT_READ_FAILED'].includes(row.resultFailure)&&[null,true,false].includes(row.budgetReserved)
      &&['queueMs','serviceMs','e2eMs'].every(key=>finiteOrNull(row[key])));
    check(row.outcome==='FAILED'?row.failureCode!==null:row.failureCode===null);
    if(row.workerFailure!==null)check(row.executionEnded);
    if(row.drainConfirmed&&!row.executionEnded)check(['FAILED','CANCELLED','EXPIRED'].includes(row.outcome)
      &&row.serviceMs===null&&row.cache==='NONE'&&row.budgetReserved===false);
    if(row.drainConfirmed&&row.executionEnded)check((row.failureCode==='PROCESSING_OUTCOME_UNKNOWN')===(row.workerFailure!==null));
    if(row.resultFailure!==null)check(row.drainConfirmed&&row.proof==='not-observed');
    if(row.proof==='valid')check(row.accepted&&row.drainConfirmed&&row.executionEnded&&['READY','PARTIAL_READY'].includes(row.outcome));
    if(row.waits!==null){closed(row.waits,['brokerWaitMs','workerStartMs','capacityWaitMs']);check(Object.values(row.waits).every(finiteOrNull));}
    if(row.cacheDetails!==null){closed(row.cacheDetails,['geminiContext','naverProjection']);check(Object.values(row.cacheDetails).every(value=>[null,'HIT','MISS','NONE'].includes(value)));}
  }
  const counts=receiptCounts(m.rows,prepared);check(fields.every(key=>nonnegative(m[key])&&m[key]===counts[key]));
  if(prepared)check(m.offered===m.accepted+m.rejected+m.admissionUnknown);
  const driverUnknown=prepared?counts.driverUnknown:m.rows.filter(row=>!row.posted&&row.admissionUnknown).length;
  check(nonnegative(m.scheduleDropped)&&nonnegative(m.notOffered)&&m.planned===m.offered+m.scheduleDropped+m.notOffered+driverUnknown
    &&m.notOffered+m.rows.length<=m.planned&&m.planned-m.rows.length-m.notOffered<=m.scheduleDropped);
  const arms=m.arms.map((actual,i)=>{
    const expected=plan.arms[i],rows=m.rows.filter(row=>row.armId===expected.id),armCounts=receiptCounts(rows,prepared);
    closed(actual,[...Object.keys(expected),'planned',...fields,'elapsedMs']);
    check(Object.keys(expected).every(key=>actual[key]===expected[key])&&actual.planned===plan.jobs.filter(row=>row.armId===expected.id).length
      &&rows.length<=actual.planned&&fields.every(key=>nonnegative(actual[key])&&actual[key]===armCounts[key])&&finiteOrNull(actual.elapsedMs));
    if(prepared)check(actual.offered===actual.accepted+actual.rejected+actual.admissionUnknown);
    if(receipt.status==='Executed')check(actual.elapsedMs!==null);
    return{...expected,planned:actual.planned,...armCounts,driverUnknown:prepared?armCounts.driverUnknown:rows.filter(row=>!row.posted&&row.admissionUnknown).length,
      ...(prepared?{scheduleDropped:null,notOffered:null,dropAttribution:'unavailable'}:{}),
      neverPosted:actual.planned-armCounts.offered,elapsedMs:actual.elapsedMs,latency:receiptLatencies(rows)};
  });
  closed(receipt.providers,receiptProviders,receipt.status==='Executed'?receiptProviders:[]);
  const providers=Object.fromEntries(Object.entries(receipt.providers).map(([name,value])=>{
    closed(value,tallyFields,['calls','controlCalls','cleanupCalls','identityCalls','binds','costMicrousd','chargedMicrousd','chargedReservedMicrousd',
      'billingExceptions','observedOverageMicrousd','inflight','cleanupInflight']);check(Object.values(value).every(nonnegative));
    check(value.controlCalls>=value.identityCalls&&value.binds<=value.identityCalls);
    if(receipt.status==='Executed')check(value.identityCalls===1&&value.binds===1&&value.chargedReservedMicrousd===0
      &&value.billingExceptions===0&&value.observedOverageMicrousd===0);
    return[name,{calls:value.calls,controlCalls:value.controlCalls,cleanupCalls:value.cleanupCalls,identityCalls:value.identityCalls,
      maxInflight:value.maxInflight??null,inflight:value.inflight,cleanupInflight:value.cleanupInflight,
      bookedCostMicrousd:value.costMicrousd,settledChargeMicrousd:value.chargedMicrousd,
      ...(name==='apify'?{actualCreditConsumedMicrousd:null,actualCreditConsumptionBasis:'unavailable-without-provider-account-evidence'}:{}),
      reservedChargeMicrousd:value.chargedReservedMicrousd,billingExceptions:value.billingExceptions,observedOverageMicrousd:value.observedOverageMicrousd,
      bookedUsageMicrounits:value.usageMicrounits??null,reportedUsageMicrounits:value.reportedUsageMicrounits??null}];
  }));
  closed(receipt.http,Object.keys(operationProvider),[]);
  const operationKind=operation=>['create','generate','naverLocal','tavilyExtract'].includes(operation)?'calls':
    ['observe','result'].includes(operation)?'controlCalls':'cleanupCalls';
  for(const value of Object.values(receipt.http)){
    closed(value,['reserved','confirmed','notSent']);check(Object.values(value).every(nonnegative)
      &&value.confirmed+value.notSent<=value.reserved);
    if(receipt.status==='Executed')check(value.reserved===value.confirmed+value.notSent);
  }
  for(const [name,tally] of Object.entries(receipt.providers))for(const kind of ['calls','controlCalls','cleanupCalls']){
    const reserved=Object.entries(receipt.http).filter(([operation])=>operationProvider[operation]===name&&operationKind(operation)===kind)
      .reduce((total,[,value])=>total+value.reserved,0);
    check(reserved===tally[kind]-(kind==='controlCalls'?tally.identityCalls:0));
  }
  closed(receipt.actors,['started','settled','unknown','upperBounds']);check(Object.values(receipt.actors).every(nonnegative));
  if(receipt.status==='Executed')check(receipt.actors.unknown===0&&receipt.actors.settled>=receipt.actors.started
    &&Object.values(receipt.providers).every(value=>value.inflight===0&&value.cleanupInflight===0));
  closed(receipt.overhead,['casMs']);check(Array.isArray(receipt.overhead.casMs)&&receipt.overhead.casMs.length<=500000
    &&receipt.overhead.casMs.every(value=>typeof value==='number'&&Number.isFinite(value)&&value>=0));
  check(Array.isArray(receipt.httpTimings)&&receipt.httpTimings.length<=50000&&Array.isArray(receipt.resources)&&receipt.resources.length<=100000);
  const http=new Map();
  for(const row of receipt.httpTimings){
    closed(row,['provider','operation','armId','usageMicrounits','inputTokens','outputTokens','transportMs','parentObservedMs','confirmed']);
    check(Object.hasOwn(operationProvider,row.operation)&&operationProvider[row.operation]===row.provider&&armIds.includes(row.armId)
      &&typeof row.confirmed==='boolean'&&['transportMs','parentObservedMs'].every(key=>finiteOrNull(row[key]))
      &&['usageMicrounits','inputTokens','outputTokens'].every(key=>row[key]===null||nonnegative(row[key])));
    const key=JSON.stringify([row.armId,row.provider,row.operation]),rows=http.get(key)??[];rows.push(row);http.set(key,rows);
  }
  if(receipt.status==='Executed'){
    // Every granted operation has exactly one settled callback in a completed
    // supervisor run, including requests proved not sent. Identity probes are
    // ledger control calls and deliberately have no transport callback here.
    for(const operation of Object.keys(operationProvider)){
      const timings=receipt.httpTimings.filter(row=>row.operation===operation),total=receipt.http[operation];
      check(timings.length===(total?.reserved??0)&&timings.every(row=>row.confirmed
        &&row.parentObservedMs!==null&&row.usageMicrounits!==null
        &&(row.transportMs!==null||row.usageMicrounits===0)));
      // ComparisonHttpAdmission publishes transportMs iff its sent flag is
      // true. Match that concrete W5 producer, not the governor's broader
      // accepted-settlement boolean (which also includes notSent).
      if(total)check(timings.filter(row=>row.transportMs!==null).length===total.confirmed
        &&timings.filter(row=>row.transportMs===null).length===total.notSent);
    }
    for(const name of receiptProviders){
      const timings=receipt.httpTimings.filter(row=>row.provider===name);
      const usage=receipt.providers[name].reportedUsageMicrounits;
      check(timings.length===0&&usage===undefined||nonnegative(usage)
        &&timings.reduce((sum,row)=>sum+row.usageMicrounits,0)===usage);
      if(name!=='gemini')check(timings.every(row=>row.inputTokens===null&&row.outputTokens===null));
    }
    // Gemini/context and Naver projection reuse may skip those downstream
    // calls. Successful W5 rows still need a fresh Apify acquisition.
    const successes=m.rows.filter(row=>row.accepted&&row.executionEnded
      &&['READY','PARTIAL_READY','NO_CANDIDATE'].includes(row.outcome));
    for(const operation of ['create','result']){
      check((receipt.http[operation]?.confirmed??0)>=successes.length);
      for(const armId of armIds)check(receipt.httpTimings.filter(row=>row.operation===operation
        &&row.armId===armId&&row.confirmed&&row.transportMs!==null).length>=successes.filter(row=>row.armId===armId).length);
    }
    const creates=receipt.http.create;
    check(receipt.actors.started>=successes.length&&receipt.actors.started<=(creates?.confirmed??0)
      &&receipt.actors.settled===(creates?.reserved??0)&&receipt.actors.upperBounds<=receipt.actors.started);
  }
  const httpSummary=[...http.values()].map(rows=>({armId:rows[0].armId,provider:rows[0].provider,operation:rows[0].operation,
    count:rows.length,confirmed:rows.filter(row=>row.confirmed).length,transportMs:distribution(rows,'transportMs'),parentObservedMs:distribution(rows,'parentObservedMs'),
    ...Object.fromEntries(['usageMicrounits','inputTokens','outputTokens'].map(key=>[key,{reported:rows.filter(row=>row[key]!==null).length,
      missing:rows.filter(row=>row[key]===null).length,reportedSum:rows.filter(row=>row[key]!==null).reduce((total,row)=>total+row[key],0)}]))}));
  const metrics=['cpuMillis','rssBytes','heapUsedBytes','gcPauseMillis','dbPoolWaitMillis'];
  for(const row of receipt.resources){
    closed(row,['elapsedMs','armId','api','worker','rabbit']);check(armIds.includes(row.armId)&&row.elapsedMs!==null&&finiteOrNull(row.elapsedMs));
    for(const role of ['api','worker']){closed(row[role],metrics);check(Object.values(row[role]).every(finiteOrNull));}
    closed(row.rabbit,['ready','unacked']);check(Object.values(row.rabbit).every(value=>value===null||nonnegative(value)));
  }
  if(receipt.status==='Executed')check(armIds.every(armId=>receipt.resources.some(row=>row.armId===armId)));
  const resourceSummary=armIds.map(armId=>{
    const rows=receipt.resources.filter(row=>row.armId===armId);
    return{armId,samples:rows.length,...Object.fromEntries(['api','worker','rabbit'].map(role=>[role,
      Object.fromEntries((role==='rabbit'?['ready','unacked']:metrics).map(key=>[key,distribution(rows.map(row=>row[role]),key)]))]))};
  });
  const categories=field=>Object.fromEntries([...new Set(m.rows.map(row=>row[field]).filter(value=>value!==null))].map(value=>[value,m.rows.filter(row=>row[field]===value).length]));
  return{available:true,sourceRef:context.sourceRef,controlBaseRef:context.controlBaseRef,planSha256:context.planSha256,campaign:context.campaign,
    identityBasis:'reviewed-operator-live-collection-binding-not-supervisor-cryptographic-attestation',status:receipt.status,result:receipt.result,
    processExitCode,receiptExitCode:receipt.exitCode,exitMatchesReceiptStatus:processExitCode===(receipt.status==='Executed'?0:1),
    unknown:receipt.unknown,processesEnded:receipt.processesEnded,protocolFailed:m.protocolFailed,planned:m.planned,...counts,driverUnknown,
    scheduleDropped:m.scheduleDropped,notOffered:m.notOffered,neverPosted:m.planned-m.offered,campaignElapsedMs:m.campaignElapsedMs,
    deadlineIsPossiblyIncludedInFailed:true,otherFailed:m.rows.filter(row=>row.outcome==='FAILED'&&row.failureCode!=='PROCESSING_DEADLINE_EXCEEDED').length,
    latency:receiptLatencies(m.rows),failureCodes:categories('failureCode'),workerFailures:categories('workerFailure'),
    cache:Object.fromEntries(['geminiContext','naverProjection'].map(key=>[key,Object.fromEntries(['HIT','MISS','NONE','unavailable'].map(value=>[value,
      m.rows.filter(row=>(row.cacheDetails?.[key]??'unavailable')===value).length]))])),
    queueMeaning:m.queueMeaning,arms,providers,costBasis:'controller-ledger-booking-and-settlement-not-provider-invoice',
    actors:{...receipt.actors},casMs:distribution(receipt.overhead.casMs.map(casMs=>({casMs})),'casMs'),httpTimings:httpSummary,resources:resourceSummary};
}
