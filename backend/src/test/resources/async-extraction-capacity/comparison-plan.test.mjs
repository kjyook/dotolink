import test from 'node:test';
import assert from 'node:assert/strict';
import { syntheticPlan, livePlan, validateComparisonPlan, comparisonGroups, COMPARISON_CONTRACT, syntheticFaultPlan, FAULT_CASES } from './comparison-plan.mjs';
const config = plan => ({ version: 3, manifest: { count: 35 }, window: { runSeconds: 21600, cleanupSeconds: 300 },
  providers: Object.fromEntries(['apify','gemini','naver-local','tavily'].map(name => [name, {
    identity: { maxCalls: 4 }, cleanupReserveMs: 20,
    limits: { concurrency: ['apify','naver-local'].includes(name) ? 4 : 2, calls:100000,
      controlCalls:10000, cleanupCalls:10000, costMicrousd:1000000000, chargedMicrousd:0,usageMicrounits:1000000000000 },
    callCostMicrousd:1,controlCostMicrousd:1,actorMaxCostMicrousd:name==='apify'?1:0,
    callChargedMicrousd:0,controlChargedMicrousd:0,actorMaxChargedMicrousd:0,
    callUsageMicrounits:name==='tavily'?1000000:0,
  }])),
  runtime: { comparison: { budgetCaps: { apify:100,gemini:100,kakao:1000,naverLocal:3000,naverGeocode:0,tavilyBasicCredits:1000 },
    targets: plan.arms.map(a => ({ id: a.targetId,cacheStateSha256:'0'.repeat(64) })) } } });
test('synthetic matrix has two real repetitions of each cell and bounded balanced owners', () => {
  const p = syntheticPlan(), groups = comparisonGroups(p);
  assert.equal(p.arms.length, 14); assert.equal(p.jobs.length, 84);
  assert.ok(groups.worker.every(g => g.length === 2));
  assert.ok(groups.actor.every(g => g.length === 2));
  assert.ok(groups.cache.every(g => g.length === 2)); assert.equal(groups.boundary.length, 2);
  assert.strictEqual(groups.worker[2][0], groups.actor[2][0]);
  assert.strictEqual(groups.actor[2][0], groups.cache[0][0]);
  assert.equal(validateComparisonPlan(p, config(p)).jobs.length, 84);
  for (const a of p.arms) assert.deepEqual(p.jobs.filter(j => j.armId === a.id).map(({armId, ...row}) => row),
    p.jobs.slice(0, 6).map(({armId, ...row}) => row));
  assert.equal(COMPARISON_CONTRACT.schemaVersion, 32);
});
test('live exploratory plan retains all35 inputs in each N arm, full denominators and one frozen schedule', () => {
  for (const [repetitions, count] of [[1,105],[2,210]]) {
    const p = livePlan(repetitions); assert.equal(p.jobs.length,count);
    assert.equal(validateComparisonPlan(p,config(p)).jobs.length,count);
    const owners=Array(12).fill(0); for(const row of p.jobs)owners[row.ownerSlot]++;
    assert.ok(owners.every(n=>n<=20));
    for(const a of p.arms){const jobs=p.jobs.filter(j=>j.armId===a.id);assert.equal(new Set(jobs.map(j=>j.index)).size,35);
      assert.equal(jobs[9].offsetMs,0);assert.equal(jobs[10].offsetMs,5000);assert.equal(jobs[34].offsetMs,125000);}
  }
});
test('mutated comparison never changes owner/source/offset or reuses an owned target between arms', () => {
  for(const mutate of [p=>{p.jobs[6].ownerSlot=9;},p=>{p.jobs[6].index=9;},p=>{p.jobs[6].offsetMs=1;},
    p=>{p.arms[1].targetId=p.arms[0].targetId;},p=>{p.arms[0].consumers=5;},p=>{p.arms[0].apifyCap=0;},
    p=>{p.jobs[0].resultProfile='QUALITY_V2';},p=>{p.arms[0].backlogCap=7;}]){
    const p=syntheticPlan(),c=config(p);mutate(p);assert.throws(()=>validateComparisonPlan(p,c));
  }
  assert.throws(()=>syntheticPlan({repetitions:1}));assert.throws(()=>syntheticPlan({rowsPerArm:35}));
  assert.throws(()=>livePlan(3));
});

import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, rmSync, symlinkSync, copyFileSync, realpathSync, statSync, existsSync, chmodSync, unlinkSync, linkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
const sha = value=>createHash('sha256').update(value).digest('hex');
function manifestJar(classpath){
 const text='Manifest-Version: 1.0\r\nClass-Path: '+classpath+'\r\n\r\n',data=Buffer.from(text),name=Buffer.from('META-INF/MANIFEST.MF');
 let crc=0xffffffff;for(const byte of data){crc^=byte;for(let bit=0;bit<8;bit++)crc=(crc>>>1)^((crc&1)?0xedb88320:0);}crc=(crc^0xffffffff)>>>0;
 const local=Buffer.alloc(30);local.writeUInt32LE(0x04034b50);local.writeUInt16LE(20,4);local.writeUInt32LE(crc,14);local.writeUInt32LE(data.length,18);local.writeUInt32LE(data.length,22);local.writeUInt16LE(name.length,26);
 const central=Buffer.alloc(46);central.writeUInt32LE(0x02014b50);central.writeUInt16LE(20,4);central.writeUInt16LE(20,6);central.writeUInt32LE(crc,16);central.writeUInt32LE(data.length,20);central.writeUInt32LE(data.length,24);central.writeUInt16LE(name.length,28);
 const end=Buffer.alloc(22);end.writeUInt32LE(0x06054b50);end.writeUInt16LE(1,8);end.writeUInt16LE(1,10);end.writeUInt32LE(central.length+name.length,12);end.writeUInt32LE(local.length+name.length+data.length,16);
 return Buffer.concat([local,name,data,central,name,end]);
}
async function preparationFixture(sourceCount=35) {
  const dir=realpathSync(mkdtempSync(join(tmpdir(),'w5-static-preparation-'))),root=join(dir,'candidate');
  mkdirSync(root,{mode:0o700});const resources=join(root,'backend/src/test/resources/async-extraction-capacity');mkdirSync(resources,{recursive:true});
  const src=fileURLToPath(new URL('./comparison-plan.mjs',import.meta.url));copyFileSync(src,join(resources,'comparison-plan.mjs'));
  const scripts=realpathSync(fileURLToPath(new URL('../../../../../scripts',import.meta.url)));symlinkSync(scripts,join(root,'scripts'),'dir');
  writeFileSync(join(root,'.gitignore'),'/scripts\n');
  const plan=Buffer.from(JSON.stringify(livePlan(1,sourceCount),null,2)+'\n');writeFileSync(join(resources,'comparison-v1.json'),plan);
  const env={PATH:process.env.PATH,GIT_CONFIG_NOSYSTEM:'1',GIT_CONFIG_GLOBAL:'/dev/null',
    GIT_AUTHOR_NAME:'fixture',GIT_AUTHOR_EMAIL:'fixture@example.invalid',GIT_COMMITTER_NAME:'fixture',GIT_COMMITTER_EMAIL:'fixture@example.invalid'};
  const git=(...args)=>execFileSync('/usr/bin/git',args,{cwd:root,env,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim();
  git('init','-q','-b','develop');git('config','commit.gpgsign','false');git('add','-A');git('commit','-qm','static fixture only');
  const source=git('rev-parse','HEAD'),tree=git('rev-parse','HEAD^{tree}'),bundle=join(dir,'bundle');mkdirSync(bundle,{mode:0o700});
  const files=['comparison.jar','lib-000.jar','libraries.tsv'].map(name=>{const body=name==='comparison.jar'?manifestJar('lib-000.jar'):Buffer.from('synthetic bounded artifact '+name);writeFileSync(join(bundle,name),body);return{name,sha256:sha(body)};});
  writeFileSync(join(bundle,'runtime-source.json'),JSON.stringify({version:3,sourceRef:source,sourceTree:tree,comparisonPlanSha256:sha(plan),files}));
  const manifestPath=join(dir,'manifest.json');const manifest=JSON.stringify(Array.from({length:35},(_,i)=>({url:`https://example.invalid/fixture/${i}`,
    rightsReference:'synthetic-format-only',rightsExpiresAt:'2026-11-01T00:00:00Z'})));writeFileSync(manifestPath,manifest,{mode:0o600});
  const bin=join(dir,'bin');mkdirSync(bin,{mode:0o700});for(const name of ['java','psql'])writeFileSync(join(bin,name),'#!/bin/sh\nexit 0\n',{mode:0o700});
  const input={version:1,expectedSourceRef:source,bundleDirectory:bundle,manifestPath,expectedManifestSha256:sha(manifest),javaPath:join(bin,'java'),psqlPath:join(bin,'psql')};
  const inputPath=join(dir,'input.json');writeFileSync(inputPath,JSON.stringify(input),{mode:0o600});
  const module=await import(pathToFileURL(join(resources,'comparison-plan.mjs')).href);
  return {dir,root,resources,bundle,source,tree,plan,input,inputPath,module,files,writeInput:()=>writeFileSync(inputPath,JSON.stringify(input),{mode:0o600})};
}
test('static preparation binds candidate/plan/bundle and produces only private non-authorizing files',async()=>{
  const f=await preparationFixture();try{
    const out=join(f.dir,'out'),result=f.module.prepareComparison(f.inputPath,out);
    assert.equal(result.status,'PREPARED_NOT_APPROVED');assert.equal(result.plan.offers,105);
    assert.equal(result.liveCalls,0);assert.equal(result.providerCredentialReads,0);assert.equal(result.apiWorkerStarts,0);
    assert.equal(result.commonLedgerRegistrations,0);assert.ok(result.notVerified.includes('human-execution-approval'));
    assert.deepEqual(readFileSync(join(out,'candidate-plan.json')),f.plan);
    const inventory=JSON.parse(readFileSync(join(out,'runtime-artifacts.json')));
    assert.ok(inventory.classpath.split(':').every(p=>p.startsWith(join(out,'runtime')+'/')));
    for(const name of ['preparation.json','candidate-plan.json','runtime-artifacts.json','operator-instructions.txt'])
      assert.equal(statSync(join(out,name)).mode&0o777,0o600);
    assert.equal(statSync(join(out,'runtime/comparison.jar')).mode&0o777,0o400);
    assert.throws(()=>f.module.prepareComparison(f.inputPath,out)); // Existing output is never overwritten.
  }finally{rmSync(f.dir,{recursive:true,force:true});}
});
test('1000-credit campaign selects the original first33 before results and preserves the35-input master',async()=>{
  const plan=livePlan(1,33);assert.equal(plan.jobs.length,99);
  for(const arm of plan.arms){
    const rows=plan.jobs.filter(row=>row.armId===arm.id);
    assert.deepEqual(rows.map(row=>row.index),Array.from({length:33},(_,i)=>i));
    assert.equal(rows[9].offsetMs,0);assert.equal(rows[10].offsetMs,5000);assert.equal(rows[32].offsetMs,115000);
  }
  assert.throws(()=>livePlan(1,34));assert.throws(()=>livePlan(2,33));
  const f=await preparationFixture(33);try{
    const result=f.module.prepareComparison(f.inputPath,join(f.dir,'out'));
    assert.equal(result.plan.offers,99);assert.equal(result.manifest.count,35);
    assert.deepEqual(result.manifest.selectedIndices,Array.from({length:33},(_,i)=>i));
    assert.deepEqual(result.manifest.excludedIndices,[33,34]);assert.equal(result.liveCalls,0);
    assert.equal(result.contract.schemaVersion,32);assert.equal(result.contract.servicePolicy,'pinpop-naver-service-policy-v1-v32');
  }finally{rmSync(f.dir,{recursive:true,force:true});}
});
test('static preparation rejects wrong source/manifest/artifact and extra provider fields before output',async()=>{
  for(const mutate of [f=>{f.input.expectedSourceRef='0'.repeat(40);},f=>{f.input.expectedManifestSha256='0'.repeat(64);},
    f=>{f.input.apiKey='synthetic-not-a-real-key';},f=>{writeFileSync(join(f.bundle,'comparison.jar'),'tampered');},
    f=>{writeFileSync(join(f.bundle,'undeclared.jar'),'extra');},f=>{writeFileSync(join(f.resources,'comparison-v1.json'),'{}');}]){
    const f=await preparationFixture();try{mutate(f);f.writeInput();const out=join(f.dir,'out');
      assert.throws(()=>f.module.prepareComparison(f.inputPath,out));assert.equal(existsSync(out),false);
    }finally{rmSync(f.dir,{recursive:true,force:true});}
  }
});

test('comparison groups use actual settings rather than an arbitrary arm label',()=>{
 const p=syntheticPlan(),old=p.arms[0].id;p.arms[0].id='opaque-arm';
 for(const row of p.jobs)if(row.armId===old)row.armId='opaque-arm';
 assert.equal(validateComparisonPlan(p,config(p)).jobs.length,84);
 assert.strictEqual(comparisonGroups(p).worker[0][0],p.arms[0]);
 p.arms[0].consumers=4;
 assert.ok(!comparisonGroups(p).worker[0].includes(p.arms[0]));
 assert.ok(comparisonGroups(p).worker[2].includes(p.arms[0]));
});

test('static manifest uses the same absolute-time and HTTPS rules as the execution gate',async()=>{
  for(const mutate of [m=>{m[0].rightsExpiresAt='2026-11-01';},m=>{m[0].rightsExpiresAt='2026-11-01T00:00:00';},
      m=>{m[0].url+='#fragment';},m=>{m[0].rightsReference='Pending';},m=>{m[1].url=m[0].url;}]){
    const f=await preparationFixture();try{const m=JSON.parse(readFileSync(f.input.manifestPath));mutate(m);
      const b=JSON.stringify(m);writeFileSync(f.input.manifestPath,b,{mode:0o600});f.input.expectedManifestSha256=sha(b);f.writeInput();
      const out=join(f.dir,'out');assert.throws(()=>f.module.prepareComparison(f.inputPath,out));assert.equal(existsSync(out),false);
    }finally{rmSync(f.dir,{recursive:true,force:true});}
  }
});
test('static preparation rejects a colon in an individual classpath path before creating output',async()=>{
  const f=await preparationFixture();try{const out=join(f.dir,'w5:trial');assert.throws(()=>f.module.prepareComparison(f.inputPath,out));
    assert.equal(existsSync(out),false);
  }finally{rmSync(f.dir,{recursive:true,force:true});}
});

test('all136 runtime JARs stay bound while the explicit JVM classpath fits4KiB',async()=>{
 const f=await preparationFixture();try{
  const libs=Array.from({length:135},(_,i)=>`lib-${String(i).padStart(3,'0')}.jar`);
  for(const name of libs.slice(1)){const body=Buffer.from('synthetic '+name);writeFileSync(join(f.bundle,name),body);f.files.push({name,sha256:sha(body)});}
  const main=manifestJar(libs.join(' '));writeFileSync(join(f.bundle,'comparison.jar'),main);f.files.find(v=>v.name==='comparison.jar').sha256=sha(main);
  writeFileSync(join(f.bundle,'runtime-source.json'),JSON.stringify({version:3,sourceRef:f.source,sourceTree:f.tree,comparisonPlanSha256:sha(f.plan),files:f.files}));
  const out=join(f.dir,'out');f.module.prepareComparison(f.inputPath,out);const i=JSON.parse(readFileSync(join(out,'runtime-artifacts.json')));
  assert.equal(i.artifacts.filter(v=>v.path.endsWith('.jar')).length,136);assert.equal(i.classpath,join(out,'runtime/comparison.jar'));assert.ok(i.classpath.length<4096);
 }finally{rmSync(f.dir,{recursive:true,force:true});}
});
test('entry manifest cannot reference unbound remote relative or duplicate dependencies',async()=>{
 for(const classpath of ['https://example.invalid/lib-000.jar','../lib-000.jar','lib-000.jar lib-000.jar','missing.jar']){
  const f=await preparationFixture();try{const main=manifestJar(classpath);writeFileSync(join(f.bundle,'comparison.jar'),main);f.files.find(v=>v.name==='comparison.jar').sha256=sha(main);
   writeFileSync(join(f.bundle,'runtime-source.json'),JSON.stringify({version:3,sourceRef:f.source,sourceTree:f.tree,comparisonPlanSha256:sha(f.plan),files:f.files}));
   assert.throws(()=>f.module.prepareComparison(f.inputPath,join(f.dir,'out')));assert.equal(existsSync(join(f.dir,'out')),false);
  }finally{rmSync(f.dir,{recursive:true,force:true});}
 }
});

test('finite fault plans use original capacity schema and preserve hard-stop sentinel schedule',()=>{
 for(const kind of FAULT_CASES.filter(c=>c!=='NORMAL')){
  const p=syntheticFaultPlan(kind);assert.equal(validateComparisonPlan(p,config(p)).jobs.length,p.jobs.length);
  assert.ok(p.arms.every(a=>a.scenario==='capacity'&&a.backlogCap===6));
  if(!['SETTLED_MIX','STOP_BACKLOG'].includes(kind)){
   assert.equal(p.arms.length,2);assert.equal(p.jobs.length,4);
   assert.equal(p.jobs[1].offsetMs,10000);assert.deepEqual(p.jobs.slice(0,2).map(({armId,...r})=>r),p.jobs.slice(2).map(({armId,...r})=>r));
  }
 }
 assert.throws(()=>syntheticFaultPlan('NORMAL'));assert.throws(()=>syntheticFaultPlan('arbitrary-provider'));
 assert.equal(syntheticPlan().jobs.length,84);
});

import {publishProgress,readProgress} from './comparison-adapter.mjs';
import {randomUUID} from 'node:crypto';
import {Worker} from 'node:worker_threads';
function progressFixture(){
 const directory=realpathSync(mkdtempSync(join(tmpdir(),'w5-progress-')));chmodSync(directory,0o700);
 const stateDirectory=join(directory,'state');mkdirSync(stateDirectory,{mode:0o700});
 const plan={version:3,arms:[{id:'n1',targetId:'target-n1'},{id:'n2',targetId:'target-n2'}],
   jobs:[{armId:'n1',index:0},{armId:'n2',index:0}]};
 const planPath=join(directory,'plan.json');const raw=JSON.stringify(plan);writeFileSync(planPath,raw,{mode:0o600});
 const targets={version:3,sourceRef:'a'.repeat(40),planSha256:sha(raw),campaign:randomUUID(),planPath,stateDirectory,
   db:{role:'pinpop_auth_runtime',password:'fixture'},rabbit:{clusterName:'fixture'},
   arms:plan.arms.map((arm,i)=>({...arm,ipcGeneration:i+1})),sessionPaths:[]};
 const expected={sourceRef:targets.sourceRef,planSha256:targets.planSha256,campaign:targets.campaign,planned:2,
   arms:targets.arms.map(arm=>({id:arm.id,generation:arm.ipcGeneration}))};
 const metrics={cpuMillis:1,heapUsedBytes:2,gcPauseMillis:3,dbPoolWaitMillis:4,rssBytes:5,pool:{active:1,idle:1,total:2,pending:0}};
 return{directory,targets,plan,expected,path:join(stateDirectory,'progress.json'),resources:{api:metrics,worker:metrics,rabbit:{ready:1,unacked:1}}};
}
test('progress reconciles lock-contention events and preserves early terminal and late previous-arm observations',()=>{
 const f=progressFixture(),now=Date.now(),arm=f.plan.arms[0];try{
  assert.equal(publishProgress({targets:f.targets,arm,activate:true,now}),true);
  const lock=join(f.targets.stateDirectory,'progress.publish.lock');writeFileSync(lock,'fixture',{mode:0o600});
  assert.equal(publishProgress({targets:f.targets,arm,event:'TERMINAL',jobSeq:0,now}),false);
  unlinkSync(lock);
  assert.equal(publishProgress({targets:f.targets,arm,event:'ACCEPTED',jobSeq:0,resources:f.resources,now:now+1}),true);
  let observed=readProgress(f.path,f.expected,{now:now+2});assert.equal(observed.observedAccepted,1);assert.equal(observed.observedTerminal,1);
  assert.deepEqual(observed.final,{unknown:null,costMicrousd:null,validReady:null});
  const second=f.plan.arms[1];assert.equal(publishProgress({targets:f.targets,arm:second,activate:true,now:now+3}),true);
  assert.equal(publishProgress({targets:f.targets,arm,event:'PROOF_VERIFIED',jobSeq:0,resources:f.resources,now:now+4}),true);
  observed=readProgress(f.path,f.expected,{now:now+5});assert.equal(observed.armId,'n2');assert.equal(observed.generation,2);
  assert.equal(observed.observedProofVerified,1);assert.equal(observed.resources,null);assert.equal(observed.resourcesObservedAt,null);
 }finally{rmSync(f.directory,{recursive:true,force:true});}
});
test('independent callback workers cannot lose accepted or terminal events',async()=>{
 const f=progressFixture();try{
  publishProgress({targets:f.targets,arm:f.plan.arms[0],activate:true});
  const url=new URL('./comparison-adapter.mjs',import.meta.url).href;
  await Promise.all([0,1].flatMap(jobSeq=>['ACCEPTED','TERMINAL'].map(event=>new Promise((resolve,reject)=>{
   // An eval Worker has no filesystem CLI entrypoint.
   const worker=new Worker(`process.argv.splice(1);import(${JSON.stringify(url)}).then(m=>{m.publishProgress(require('node:worker_threads').workerData);})`,
    {eval:true,workerData:{targets:f.targets,arm:f.plan.arms[jobSeq],jobSeq,event}});
   worker.once('error',reject);worker.once('exit',code=>code===0?resolve():reject(new Error('fixture worker failed')));
  }))));
  assert.equal(publishProgress({targets:f.targets,arm:f.plan.arms[0],resources:f.resources}),true);
  const observed=readProgress(f.path,f.expected);assert.equal(observed.available,true);
  assert.equal(observed.observedAccepted,2);assert.equal(observed.observedTerminal,2);
 }finally{rmSync(f.directory,{recursive:true,force:true});}
});
test('read-only progress refuses stale missing malformed private and identity/sequence drift without exposing raw fields',()=>{
 const f=progressFixture(),now=Date.now();try{
  assert.equal(readProgress(f.path,f.expected).available,false);
  publishProgress({targets:f.targets,arm:f.plan.arms[0],activate:true,resources:f.resources,now});
  const raw=readFileSync(f.path),previous=JSON.parse(raw),put=value=>writeFileSync(f.path,JSON.stringify(value),{mode:0o600});
  assert.equal(readProgress(f.path,f.expected,{now:now+15001}).available,false);
  for(const mutate of [v=>v.sourceRef='b'.repeat(40),v=>v.campaign=randomUUID(),v=>v.armId='https://private.invalid',
    v=>v.caption='private-caption',v=>v.final.unknown=false,v=>v.sequence=0,v=>v.resources.api.token='secret']){
   const value=structuredClone(previous);mutate(value);put(value);
   const result=readProgress(f.path,f.expected,{now});assert.equal(result.available,false);
   assert.equal(JSON.stringify(result).includes('private-caption'),false);assert.equal(JSON.stringify(result).includes('secret'),false);
  }
  put(previous);chmodSync(f.path,0o644);assert.equal(readProgress(f.path,f.expected,{now}).available,false);chmodSync(f.path,0o600);
  const linked=join(f.targets.stateDirectory,'linked.json');linkSync(f.path,linked);assert.equal(readProgress(f.path,f.expected,{now}).available,false);unlinkSync(linked);
  const changed={...previous,sequence:previous.sequence+1,observedAt:now+16000};put(changed);
  const result=readProgress(f.path,f.expected,{now:now+16000,previous});assert.equal(result.available,true);assert.equal(result.resourcesFresh,false);assert.equal(result.resources,null);
  assert.deepEqual(readFileSync(f.path),Buffer.from(JSON.stringify(changed)));
  assert.equal(readProgress(f.path,f.expected,{now:now+16000,previous:{...previous,sequence:changed.sequence+1}}).available,false);
 }finally{rmSync(f.directory,{recursive:true,force:true});}
});

async function observationFixture(){
 const f=await preparationFixture(33);
 for(const name of ['comparison-adapter.mjs','comparison-proof.mjs'])copyFileSync(fileURLToPath(new URL('./'+name,import.meta.url)),join(f.resources,name));
 const git=(...args)=>execFileSync('/usr/bin/git',args,{cwd:f.root,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim();
 git('add','-A');git('-c','user.name=fixture','-c','user.email=fixture@example.invalid','commit','-qm','bind observation readers');
 f.source=git('rev-parse','HEAD');
 const stateDirectory=join(f.dir,'state');mkdirSync(stateDirectory,{mode:0o700});
 const planPath=join(f.dir,'observed-plan.json');writeFileSync(planPath,f.plan,{mode:0o600});
 const plan=JSON.parse(f.plan),campaign=randomUUID();
 const context={version:1,sourceRef:f.source,controlBaseRef:f.source,planSha256:sha(f.plan),campaign,planPath,
  budgetCaps:{apify:100,gemini:100,kakao:1000,naverLocal:3000,naverGeocode:0,tavilyBasicCredits:1000},
  generations:Object.fromEntries(plan.arms.map((arm,i)=>[arm.id,i+1])),stateDirectory,
  recordPath:'docs/executions/async-extraction-capacity/w5-fixture.md',
  executionCommand:'/usr/local/bin/node /opt/pinpop/control/scripts/harness/paid-work-pilot.mjs run docs/executions/async-extraction-capacity/w5-fixture.md /operator/providers.json codex-w5-naver-v32',
  receiptPath:join(stateDirectory,'receipt.json')};
 const path=join(f.dir,'context.json');writeFileSync(path,JSON.stringify(context),{mode:0o600});
 return {...f,context,path,plan};
}
test('observe and summary read bound collection files only; missing exit/receipt is unavailable',async()=>{
 const f=await observationFixture();try{
  assert.equal(f.module.loadObservationContext(f.path).plan.jobs.length,99);
  assert.equal((await f.module.observeComparison(f.path)).available,false);
  assert.equal((await f.module.summarizeComparison(f.path)).available,false);
  const contextBefore=readFileSync(f.path);
  for(const mutate of [v=>v.campaign='wrong',v=>v.planSha256='0'.repeat(64),v=>v.sourceRef='0'.repeat(40),
    v=>v.receiptPath='/tmp/other',v=>v.executionCommand+=' extra',v=>v.generations[f.plan.arms[0].id]=2,
    v=>v.apiKey='synthetic-private-raw-value']){
   const changed=structuredClone(f.context);mutate(changed);writeFileSync(f.path,JSON.stringify(changed));
   const result=await f.module.summarizeComparison(f.path);assert.equal(result.available,false);
   assert.equal(JSON.stringify(result).includes('synthetic-private-raw-value'),false);
  }
  writeFileSync(f.path,contextBefore);chmodSync(f.path,0o644);assert.throws(()=>f.module.loadObservationContext(f.path));
 }finally{rmSync(f.dir,{recursive:true,force:true});}
});
test('observation rejects dirty source readers and dynamically imported helpers',async()=>{
 const f=await observationFixture();try{
  for(const name of ['comparison-plan.mjs','comparison-proof.mjs','comparison-adapter.mjs']){
   const path=join(f.resources,name),original=readFileSync(path);
   writeFileSync(path,Buffer.concat([original,Buffer.from('\n// dirty observation input\n')]));
   assert.throws(()=>f.module.loadObservationContext(f.path));
   assert.equal((await f.module.observeComparison(f.path)).available,false);
   assert.equal((await f.module.summarizeComparison(f.path)).available,false);
   writeFileSync(path,original);
  }
  assert.equal(f.module.loadObservationContext(f.path).sourceRef,f.source);
 }finally{rmSync(f.dir,{recursive:true,force:true});}
});
function collectedFailure(f){
 const counts={offered:0,accepted:0,rejected:0,admissionUnknown:0,driverUnknown:0,terminal:0,unfinished:0,validReady:0,
  fullValidReady:0,partialValidReady:0,noCandidate:0,deadline:0,failed:0,proofNotObserved:0};
 const receipt={version:3,status:'Failed',result:'Fail',attempts:1,started:1,finished:100,unknown:false,exitCode:1,switches:0,
  providers:{},http:{},actors:{started:0,settled:0,unknown:0,upperBounds:0},armCheckpoints:[],budgetWindows:[],processesEnded:true,
  measurement:{version:3,planned:99,...counts,scheduleDropped:0,notOffered:99,protocolFailed:true,rows:[],
   arms:f.plan.arms.map(arm=>({...arm,planned:33,...counts,elapsedMs:null})),
   queueMeaning:'durable-accepted-to-claim-includes-preclaim-capacity-wait',campaignElapsedMs:null},
  overhead:{casMs:[]},httpTimings:[],resources:[]};
 const pid={version:1,pid:123,startTicks:'456',sourceRef:f.source,command:f.context.executionCommand.split(' '),startedAt:'1970-01-01T00:00:00.001Z'};
 const ended={started:true,exitCode:1,signal:null,normalizedExitStatus:1};
 const put=(name,value)=>{const raw=Buffer.from(JSON.stringify(value)+'\n');writeFileSync(join(f.context.stateDirectory,name),raw,{mode:0o600});return raw;};
 const raw=put('receipt.json',receipt),pidBytes=put('run-pid.json',pid),processBytes=put('process-exit.json',ended);
 writeFileSync(join(f.context.stateDirectory,'exit-code.txt'),'1\n',{mode:0o600});
 const marker={version:1,...Object.fromEntries(['sourceRef','controlBaseRef','planSha256','campaign','generations','recordPath','executionCommand']
  .map(key=>[key,f.context[key]])),contextSha256:sha(readFileSync(f.path)),receiptSha256:sha(raw),receiptCanonicalSha256:sha(JSON.stringify(receipt)),
  pidSha256:sha(pidBytes),processExitSha256:sha(processBytes),exitCode:1,startedAt:1,finishedAt:101};
 const markerPath=join(f.context.stateDirectory,'terminal-collection.json');
 writeFileSync(markerPath,JSON.stringify(marker)+'\n',{mode:0o400});
 return{receipt,pid,ended,marker,markerPath,put};
}
test('summary requires one sealed collection binding to the actual receipt context PID and exit',async()=>{
 const f=await observationFixture();try{
  const c=collectedFailure(f),originalContext=readFileSync(f.path);
  assert.equal((await f.module.summarizeComparison(f.path)).available,true);
  const cases=[()=>writeFileSync(f.path,JSON.stringify({...f.context,campaign:randomUUID()})),
   ()=>writeFileSync(f.path,JSON.stringify({...f.context,generations:{...f.context.generations,[f.plan.arms[0].id]:4}})),
   ()=>c.put('receipt.json',{...c.receipt,finished:101}),()=>c.put('run-pid.json',{...c.pid,pid:124}),
   ()=>c.put('process-exit.json',{...c.ended,exitCode:0}),
   ()=>writeFileSync(join(f.context.stateDirectory,'exit-code.txt'),'0\n'),()=>chmodSync(c.markerPath,0o600)];
  for(const mutate of cases){
   mutate();assert.equal((await f.module.summarizeComparison(f.path)).available,false);
   writeFileSync(f.path,originalContext);c.put('receipt.json',c.receipt);c.put('run-pid.json',c.pid);c.put('process-exit.json',c.ended);
   writeFileSync(join(f.context.stateDirectory,'exit-code.txt'),'1\n');chmodSync(c.markerPath,0o400);
  }
  unlinkSync(c.markerPath);assert.equal((await f.module.summarizeComparison(f.path)).available,false);
 }finally{rmSync(f.dir,{recursive:true,force:true});}
});

import * as collectorFs from 'node:fs';
import {spawn} from 'node:child_process';
import {collectTerminalReceipt} from './comparison-plan.mjs';
async function liveCollectorFixture(body='{"status":"Failed"}\n'){
 const state=collectorFs.mkdtempSync(join(tmpdir(),'w5-live-collector-'));collectorFs.chmodSync(state,0o700);
 const path=join(state,'receipt.json'),fd=collectorFs.openSync(path,collectorFs.constants.O_RDWR|collectorFs.constants.O_CREAT|collectorFs.constants.O_EXCL,0o600),created=collectorFs.fstatSync(fd);
 const context={sourceRef:'a'.repeat(40),controlBaseRef:'b'.repeat(40),planSha256:'c'.repeat(64),campaign:'synthetic',
  generations:{n1:1},recordPath:'synthetic',executionCommand:'synthetic'};
 const contextBytes=Buffer.from(JSON.stringify(context)),child=spawn(process.execPath,['-e','process.stdout.write('+JSON.stringify(body)+');process.exitCode=1'],{stdio:['ignore',fd,'ignore']});
 const startedAt=new Date().toISOString(),pid={version:1,pid:child.pid,startTicks:'123',sourceRef:context.sourceRef,command:['synthetic'],startedAt};
 const pidBytes=Buffer.from(JSON.stringify(pid)+'\n');collectorFs.writeFileSync(join(state,'run-pid.json'),pidBytes,{mode:0o600});
 const [exitCode,signal]=await new Promise((resolve,reject)=>{child.once('error',reject);child.once('close',(...args)=>resolve(args));});
 const ended={started:true,exitCode,signal,normalizedExitStatus:exitCode},endedBytes=Buffer.from(JSON.stringify(ended)+'\n');
 collectorFs.writeFileSync(join(state,'process-exit.json'),endedBytes,{mode:0o600});
 return{state,path,fd,created,context,contextBytes,pid,pidBytes,ended,endedBytes,finishedAt:Date.now(),
  cleanup(){collectorFs.closeSync(fd);collectorFs.rmSync(state,{recursive:true,force:true});}};
}
test('actual child close seals its own open receipt FD and exact prelaunch collection once',async()=>{
 const f=await liveCollectorFixture();try{
  collectTerminalReceipt(f);const path=join(f.state,'terminal-collection.json'),m=JSON.parse(collectorFs.readFileSync(path));
  assert.equal(collectorFs.statSync(path).mode&0o777,0o400);assert.equal(m.receiptSha256,sha(collectorFs.readFileSync(f.path)));
  assert.equal(m.contextSha256,sha(f.contextBytes));assert.equal(m.pidSha256,sha(f.pidBytes));assert.equal(m.exitCode,1);
  assert.throws(()=>collectTerminalReceipt(f));
 }finally{f.cleanup();}
});
test('partial stdout and substituted receipt/PID cannot be collected as this live launch',async()=>{
 for(const mode of ['partial','replaced','linked','pid']){
  const f=await liveCollectorFixture(mode==='partial'?'partial stdout':'{"status":"Failed"}\n');try{
   if(mode==='replaced'){collectorFs.renameSync(f.path,f.path+'.original');collectorFs.writeFileSync(f.path,'{"status":"Failed"}\n',{mode:0o600});}
   if(mode==='linked')collectorFs.linkSync(f.path,f.path+'.linked');
   if(mode==='pid')collectorFs.writeFileSync(join(f.state,'run-pid.json'),'{}\n');
   assert.throws(()=>collectTerminalReceipt(f));assert.equal(collectorFs.existsSync(join(f.state,'terminal-collection.json')),false);
  }finally{f.cleanup();}
 }
});


test('only the prepared FREE/V32 profile can consume backlog OFF without empty worker comparisons',()=>{
 const p=livePlan(1,33),c=config(p);
 assert.ok(p.arms.every(a=>a.backlogCap===0));
 assert.throws(()=>validateComparisonPlan(p,c));
 c.window.cleanupSeconds=300;
 c.runtime.comparison.schemaVersion=32;c.runtime.comparison.servicePolicy='pinpop-naver-service-policy-v1-v32';
 c.policies=[{path:'docs/specs/features/paid-pilot-apify-w5-account-credit-cap-profile/spec.md',profile:'apify-w5-free-account-credit-cap-v1'},
  {path:'docs/specs/features/paid-pilot-v3-w5-admission-readiness/spec.md',profile:'w5-v32-prepared-admission-v1'}];
 const a=c.providers.apify;Object.assign(a,{profile:'apify-w5-free-account-credit-cap-v1',identity:{maxCalls:1},callCostMicrousd:1000,
  controlCostMicrousd:1000,actorMaxCostMicrousd:10000});Object.assign(a.limits,{calls:99,controlCalls:991,cleanupCalls:1188,costMicrousd:3268000});
 assert.equal(validateComparisonPlan(p,c).jobs.length,99);
 assert.ok(comparisonGroups(p).worker.every(rows=>rows.length===1));
 const mixed=structuredClone(p);mixed.arms[1].backlogCap=6;
 assert.throws(()=>comparisonGroups(mixed));assert.throws(()=>validateComparisonPlan(mixed,c));
 const missing=structuredClone(c);missing.policies.pop();assert.throws(()=>validateComparisonPlan(p,missing));
 for(const count of [35])assert.ok(livePlan(1,count).arms.every(a=>a.backlogCap===6));
 assert.ok(syntheticPlan().arms.every(a=>a.backlogCap===6));
});
