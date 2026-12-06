import { execFileSync } from 'node:child_process';
import { constants, openSync, closeSync, fstatSync, readFileSync, readSync, fsyncSync, lstatSync, realpathSync, statSync, readdirSync, mkdirSync, writeFileSync, copyFileSync, chmodSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { dirname, basename, join, resolve, isAbsolute } from 'node:path';
import { fileURLToPath } from 'node:url';
import { constants as osConstants } from 'node:os';
import { parsePilotPlan, rightsExpiryMs, git as pilotGit, verifiedBlobBytes, sha256, SYSTEM_GIT, SYSTEM_BASH } from '../../../../../scripts/harness/paid-pilot-contract.mjs';

export const COMPARISON_CONTRACT = Object.freeze({ version: 3, profile: 'NAVER_V1',
  placeContract: 'neutral-v2', resultSchema: 'instagram-place-candidate-resolution.v6',
  selectionSchema: 'extraction-job-selection.v4', schemaVersion: 32, servicePolicy: 'pinpop-naver-service-policy-v1-v32',
  apiReplicas: 1, workerReplicas: 1, sourceInputs: 35, owners: 12, seed: 794 });
export const COMPARISON_PLAN_PATH = 'backend/src/test/resources/async-extraction-capacity/comparison-v1.json';
const fail = message => { throw new Error(message); };
const integer = (value, min, max) => Number.isSafeInteger(value) && value >= min && value <= max;
const cells = Object.freeze([
  [1, 4, false], [2, 4, false], [4, 4, false],
  [4, 1, false], [4, 2, false], [4, 4, true],
]);
function arm(consumers, apifyCap, cacheFlights, repetition) {
  const id = `n${consumers}-a${apifyCap}-${cacheFlights ? 'on' : 'off'}-r${repetition}`;
  return { id, consumers, apifyCap, backlogCap: 6, cacheFlights, repetition,
    scenario: 'capacity', targetId: `target-${id}` };
}
function rows(arms, count, offset) {
  return arms.flatMap(value => Array.from({ length: count }, (_, ordinal) => ({
    index: ordinal, resultProfile: 'NAVER_V1', ownerSlot: ordinal % 12,
    armId: value.id, ordinal, offsetMs: offset(ordinal),
  })));
}
export function syntheticPlan({ repetitions = 2, rowsPerArm = 6, boundary = true } = {}) {
  if (!integer(repetitions, 2, 2) || !integer(rowsPerArm, 1, 12) || typeof boundary !== 'boolean')
    fail('synthetic comparison requires two repetitions and a bounded identical fixture');
  const selected = boundary ? [...cells, [3, 3, true]] : cells;
  const arms = Array.from({ length: repetitions }, (_, i) => selected.map(cell => arm(...cell, i + 1))).flat();
  return { version: 3, arms, jobs: rows(arms, rowsPerArm, i => i < 4 ? 0 : (i - 3) * 100) };
}
export const FAULT_CASES=Object.freeze(['NORMAL','SETTLED_MIX','CREATE_401','CREATE_403','CREATE_429','CREATE_EOF','GEMINI_EOF','STOP_BACKLOG']);
export function syntheticFaultPlan(faultCase){
  if(!FAULT_CASES.includes(faultCase)||faultCase==='NORMAL')fail('unknown synthetic fault');
  const mixed=faultCase==='SETTLED_MIX',stop=faultCase==='STOP_BACKLOG';
  const make=repetition=>arm(stop?4:mixed||faultCase==='GEMINI_EOF'?2:1,mixed||faultCase==='GEMINI_EOF'?2:1,mixed||faultCase==='GEMINI_EOF',repetition);
  const arms=mixed||stop?[make(1)]:[make(1),make(2)];
  return {version:3,arms,jobs:rows(arms,stop?8:mixed?6:2,i=>stop?0:mixed?[0,0,0,100,600,800][i]:i*10000)};
}
export function livePlan(repetitions = 1, sourceCount = 35) {
  if (![33,35].includes(sourceCount) || sourceCount === 33 && repetitions !== 1) fail('only the closed 99/105/210 source schedules are supported');
  if (!integer(repetitions, 1, 2)) fail('live comparison supports only the separately approved 105 or 210 offers');
  const arms = Array.from({ length: repetitions }, (_, i) => [1, 2, 4].map(n => arm(n, 4, false, i + 1))).flat();
  if (sourceCount === 33) for (const value of arms) value.backlogCap = 0;
  return { version: 3, arms, jobs: rows(arms, sourceCount, i => i < 10 ? 0 : (i - 9) * 5000) };
}
// This exact schedule alone consumes the reviewed prepared-admission profile.
export function isPreparedLivePlan(plan) {
  return JSON.stringify(plan) === JSON.stringify(livePlan(1, 33));
}
export function validateComparisonPlan(plan, config) {
  return parsePilotPlan(JSON.stringify(plan), config);
}
export function comparisonGroups(plan) {
  if (!Array.isArray(plan.arms)) fail('comparison arms absent');
  const prepared = plan.arms.some(a => a.backlogCap === 0);
  if (prepared && !isPreparedLivePlan(plan)) fail('mixed or incomplete prepared comparison');
  const by = (n, cap, flights) => plan.arms.filter(a => a.consumers === n && a.apifyCap === cap
    && a.cacheFlights === flights && a.backlogCap === (prepared ? 0 : 6) && a.scenario === 'capacity');
  return { worker: [by(1,4,false), by(2,4,false), by(4,4,false)],
    actor: [by(4,1,false), by(4,2,false), by(4,4,false)],
    cache: [by(4,4,false), by(4,4,true)], boundary: by(3,3,true) };
}

const digest = /^[0-9a-f]{64}$/;
function exact(value, fields) {
  if (!value || typeof value !== 'object' || Array.isArray(value)
      || JSON.stringify(Object.keys(value).sort()) !== JSON.stringify([...fields].sort())) fail('comparison input fields differ');
}
function opened(path, maxBytes, privateFile, callback) {
  if (!isAbsolute(path) || realpathSync(path) !== path) fail('comparison artifact path must be canonical');
  const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW);
  try {
    const st = fstatSync(fd);
    if (!st.isFile() || st.size > maxBytes) fail('comparison artifact is not a bounded regular file');
    if (privateFile) {
      const parent = statSync(dirname(path));
      if (st.nlink !== 1 || st.uid !== process.getuid() || (st.mode & 0o777) !== 0o600 || parent.uid !== st.uid
          || (parent.mode & 0o777) !== 0o700) fail('comparison input must be private');
    }
    return callback(fd, st);
  } finally { closeSync(fd); }
}
function bytes(path, maxBytes, privateFile = false) {
  return opened(path, maxBytes, privateFile, fd => readFileSync(fd));
}
function fileDigest(path) {
  return opened(path, 512 * 1024 * 1024, false, fd => {
    const hash = createHash('sha256'), buffer = Buffer.alloc(1024 * 1024); let size;
    while ((size = readSync(fd, buffer, 0, buffer.length, null)) > 0) hash.update(buffer.subarray(0, size));
    return hash.digest('hex');
  });
}
// The governor fixes /bin/bash. On usrmerge Linux its parent /bin may be a link;
// the final executable itself must still be regular and O_NOFOLLOW-protected.
function systemDigest(path) {
  if (![SYSTEM_GIT,SYSTEM_BASH].includes(path)) fail('unknown fixed system executable');
  const fd=openSync(path,constants.O_RDONLY|constants.O_NOFOLLOW);
  try {
    const st=fstatSync(fd);if(!st.isFile()||st.size>512*1024*1024)fail('system executable differs');
    const hash=createHash('sha256'),buffer=Buffer.alloc(1024*1024);let size;
    while((size=readSync(fd,buffer,0,buffer.length,null))>0)hash.update(buffer.subarray(0,size));
    return hash.digest('hex');
  } finally {closeSync(fd);}
}
function executable(path, name) {
  const real = realpathSync(path);
  if (basename(real) !== name || !(statSync(real).mode & 0o111)) fail('comparison executable differs');
  return { path: real, sha256: fileDigest(real) };
}
export function inventoryBundle(directory, expectedSource, expectedTree, planSha256) {
  const root = realpathSync(directory);
  if (root !== directory || !statSync(root).isDirectory()) fail('comparison bundle is not canonical');
  const metadata = JSON.parse(bytes(join(root, 'runtime-source.json'), 1024 * 1024));
  exact(metadata, ['version', 'sourceRef', 'sourceTree', 'comparisonPlanSha256', 'files']);
  if (metadata.version !== 3 || metadata.sourceRef !== expectedSource || metadata.sourceTree !== expectedTree
      || metadata.comparisonPlanSha256 !== planSha256 || !Array.isArray(metadata.files)
      || metadata.files.length < 3 || metadata.files.length > 256) fail('comparison bundle source binding differs');
  const names = new Set(), artifacts = [];
  for (const file of metadata.files) {
    exact(file, ['name', 'sha256']);
    if (!/^(comparison\.jar|lib-\d{3}\.jar|libraries\.tsv)$/.test(file.name)
        || names.has(file.name) || !digest.test(file.sha256)) fail('comparison bundle inventory differs');
    names.add(file.name); const path = join(root, file.name);
    if (fileDigest(path) !== file.sha256) fail('comparison bundle artifact digest differs');
    artifacts.push({ path, sha256: file.sha256 });
  }
  if (!names.has('comparison.jar') || !names.has('libraries.tsv')
      || ![...names].some(n => /^lib-\d{3}\.jar$/.test(n))) fail('comparison bundle is incomplete');
  const actual = readdirSync(root).sort(), declared = [...names, 'runtime-source.json'].sort();
  if (JSON.stringify(actual) !== JSON.stringify(declared)) fail('comparison bundle has undeclared files');
  const jars = artifacts.filter(f => f.path.endsWith('.jar')).sort((a,b) => a.path.localeCompare(b.path));
  // The single explicit entry JAR names every source-bound dependency through a closed relative manifest.
  // Wildcards/argfiles are never used; the governor still hashes all dependency artifacts.
  const entry=join(root,'comparison.jar');
  const manifest=execFileSync('/usr/bin/unzip',['-p',entry,'META-INF/MANIFEST.MF'],{timeout:1000,maxBuffer:65536,stdio:['ignore','pipe','pipe']}).toString('utf8').replace(/\r\n/g,'\n').replace(/\n /g,'');
  const headers=manifest.split('\n').filter(line=>/^class-path:/i.test(line));
  const expected=jars.filter(f=>basename(f.path)!=='comparison.jar').map(f=>basename(f.path));
  if(headers.length!==1 || JSON.stringify(headers[0].slice(headers[0].indexOf(':')+1).trim().split(/ +/))!==JSON.stringify(expected))
    fail('comparison manifest dependency inventory differs');
  return { artifacts, classpath: entry };
}

// Static preparation creates files only. It cannot register a ledger, start a
// target/JVM, read provider configuration or grant a provider call.
export function prepareComparison(inputPath, outputPath) {
  const input = JSON.parse(bytes(inputPath, 65536, true));
  exact(input, ['version', 'expectedSourceRef', 'bundleDirectory', 'manifestPath', 'expectedManifestSha256', 'javaPath', 'psqlPath']);
  if (input.version !== 1 || !/^[0-9a-f]{40}$/.test(input.expectedSourceRef)
      || !digest.test(input.expectedManifestSha256)) fail('comparison preparation identity differs');
  const root = realpathSync(fileURLToPath(new URL('../../../../../', import.meta.url)));
  const source = pilotGit(root, ['rev-parse', 'HEAD']).trim();
  if (source !== input.expectedSourceRef || pilotGit(root, ['status', '--porcelain=v1', '--untracked-files=normal']).trim())
    fail('comparison preparation requires the clean exact candidate');
  const tree = pilotGit(root, ['rev-parse', `${source}^{tree}`]).trim();
  const planBytes = bytes(join(root, COMPARISON_PLAN_PATH), 1024 * 1024);
  if (!planBytes.equals(verifiedBlobBytes(root, source, COMPARISON_PLAN_PATH))) fail('comparison plan differs from candidate');
  const plan = JSON.parse(planBytes);
  if (![livePlan(1,33),livePlan(1),livePlan(2)].some(expected => JSON.stringify(plan) === JSON.stringify(expected))) fail('tracked exploratory plan differs');
  const manifestBytes = bytes(input.manifestPath, 1024 * 1024, true);
  const manifest = JSON.parse(manifestBytes);
  if (sha256(manifestBytes) !== input.expectedManifestSha256 || !Array.isArray(manifest) || manifest.length !== 35)
    fail('comparison manifest identity differs');
  for (const item of manifest) {
    exact(item,['url','rightsReference','rightsExpiresAt']);
    const url=new URL(item.url);
    if(url.protocol!=='https:' || url.username || url.password || url.hash || typeof item.rightsReference!=='string'
        || !item.rightsReference.trim() || /^(TODO|N\/A|Pending)$/.test(item.rightsReference))
      fail('comparison manifest format differs');
    rightsExpiryMs(item.rightsExpiresAt);
  }
  if(new Set(manifest.map(item=>new URL(item.url).href)).size!==manifest.length) fail('comparison manifest contains repeated URLs');
  const inventory = inventoryBundle(input.bundleDirectory, source, tree, sha256(planBytes));
  const binaries = [executable(process.execPath, 'node'), executable(input.javaPath, 'java'),
    executable(input.psqlPath, 'psql'), {path:SYSTEM_GIT,sha256:systemDigest(SYSTEM_GIT)},
    {path:SYSTEM_BASH,sha256:systemDigest(SYSTEM_BASH)}];
  const parent = realpathSync(dirname(outputPath));
  if (!isAbsolute(outputPath) || join(parent, basename(outputPath)) !== outputPath) fail('comparison output must be canonical');
  const runtime = join(outputPath, 'runtime');
  const runtimePaths = inventory.artifacts.filter(f=>f.path.endsWith('.jar')).map(f=>join(runtime,basename(f.path))).sort();
  if(runtimePaths.some(path=>/[:\r\n\0]/.test(path))) fail('comparison runtime path contains a classpath separator');
  const classpath = runtimePaths.find(path=>basename(path)==='comparison.jar');
  if(!classpath)fail('comparison entry JAR missing');
  if (classpath.length > 4096 || /[\r\n\0]/.test(classpath)) fail('use a shorter private runtime preparation directory');
  mkdirSync(outputPath, { mode: 0o700 });
  mkdirSync(runtime, { mode: 0o700 });
  const copied = inventory.artifacts.map(file => {
    const path=join(runtime,basename(file.path));copyFileSync(file.path,path,constants.COPYFILE_EXCL);chmodSync(path,0o400);
    if(fileDigest(path)!==file.sha256)fail('comparison artifact changed while copying');
    return {path,sha256:file.sha256};
  });
  const put = (name, value) => writeFileSync(join(outputPath,name), value, {mode:0o600,flag:'wx'});
  put('candidate-plan.json', planBytes);
  put('runtime-artifacts.json', JSON.stringify({version:3,sourceRef:source,sourceTree:tree,
    artifacts:[...binaries,...copied],classpath},null,2)+'\n');
  put('operator-instructions.txt', [
    'PREPARED_NOT_APPROVED: actual provider calls=0; provider credentials read=0.',
    'This preparation does not register the common ledger, provision targets or start API/Worker.',
    'The candidate plan is copied byte-identically from '+COMPARISON_PLAN_PATH+'.',
    'Before execution: Reviewed governor, Approved/Planned W5, independently reviewed/merged Approved v3 record and separate human approval.',
    'The later exact command uses only the trusted control paid-work-pilot.mjs run entrypoint.',
    'The new record must bind current provider accounts/rights/remaining quota/prices and the existing cumulative common ledger.',
    'Owned target32 DB/Rabbit identity/catalog/ACL/rights/epoch/producer and actual budget carry remain execution preflight checks.',
    'After the operator runs: collect sanitized terminal receipt/logs; W5 live AC9 remains Pending until verified.',
  ].join('\n')+'\n');
  const preparation = {version:3,status:'PREPARED_NOT_APPROVED',sourceRef:source,sourceTree:tree,
    contract:COMPARISON_CONTRACT,plan:{sourcePath:COMPARISON_PLAN_PATH,sha256:sha256(planBytes),offers:plan.jobs.length},
    manifest:{sha256:input.expectedManifestSha256,count:manifest.length,selectedIndices:[...new Set(plan.jobs.map(row=>row.index))],
      excludedIndices:Array.from({length:manifest.length},(_,i)=>i).filter(i=>!plan.jobs.some(row=>row.index===i))},
    liveCalls:0,providerCredentialReads:0,apiWorkerStarts:0,commonLedgerRegistrations:0,
    notVerified:['current-public-and-rights','actual-provider-accounts-prices-remaining-quota',
      'existing-cumulative-control-ledger','finite-approved-budget-and-window','owned-target32-preflight',
      'exact-merged-Approved-pilot-record','human-execution-approval']};
  if (pilotGit(root,['rev-parse','HEAD']).trim() !== source || pilotGit(root,['status','--porcelain=v1','--untracked-files=normal']).trim())
    fail('comparison candidate changed during preparation');
  put('preparation.json',JSON.stringify(preparation,null,2)+'\n');
  return preparation;
}
// The context records how the operator collected the receipt. The supervisor
// receipt itself does not attest a Git revision or campaign identity.
export function loadObservationContext(path) {
  const value=JSON.parse(bytes(path,65536,true));
  exact(value,['version','sourceRef','controlBaseRef','planSha256','campaign','planPath','generations',
    'stateDirectory','recordPath','executionCommand','receiptPath','budgetCaps']);
  const root=realpathSync(fileURLToPath(new URL('../../../../../',import.meta.url)));
  if(value.version!==1||!/^[0-9a-f]{40}$/.test(value.sourceRef)||!/^[0-9a-f]{40}$/.test(value.controlBaseRef)
      ||!digest.test(value.planSha256)||!/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(value.campaign)
      ||pilotGit(root,['rev-parse','HEAD']).trim()!==value.sourceRef
      ||pilotGit(root,['status','--porcelain=v1','--untracked-files=normal']).trim())fail('observation source differs');
  for(const name of ['comparison-plan.mjs','comparison-proof.mjs','comparison-adapter.mjs']){
    const path='backend/src/test/resources/async-extraction-capacity/'+name;
    if(!bytes(join(root,path),1024*1024).equals(verifiedBlobBytes(root,value.sourceRef,path)))fail('observation reader differs');
  }
  exact(value.budgetCaps,['apify','gemini','kakao','naverLocal','naverGeocode','tavilyBasicCredits']);
  if(!Object.values(value.budgetCaps).every(n=>integer(n,0,2147483647))||value.budgetCaps.apify!==100
      ||value.budgetCaps.gemini!==100||value.budgetCaps.kakao!==1000||value.budgetCaps.naverGeocode!==0
      ||value.budgetCaps.naverLocal<30||value.budgetCaps.tavilyBasicCredits<10)fail('observation quota authority differs');
  pilotGit(root,['merge-base','--is-ancestor',value.controlBaseRef,value.sourceRef]);
  const planBytes=bytes(value.planPath,1024*1024,true);
  if(sha256(planBytes)!==value.planSha256||!planBytes.equals(verifiedBlobBytes(root,value.sourceRef,COMPARISON_PLAN_PATH)))fail('observation plan differs');
  const plan=JSON.parse(planBytes);
  if(![livePlan(1,33),livePlan(1),livePlan(2)].some(expected=>JSON.stringify(expected)===JSON.stringify(plan)))fail('observation schedule differs');
  exact(value.generations,plan.arms.map(arm=>arm.id));
  if(!Object.values(value.generations).every(generation=>integer(generation,1,210))
      ||new Set(Object.values(value.generations)).size!==plan.arms.length)fail('observation generations differ');
  const state=statSync(value.stateDirectory);
  if(!isAbsolute(value.stateDirectory)||realpathSync(value.stateDirectory)!==value.stateDirectory||!state.isDirectory()
      ||state.uid!==process.getuid()||(state.mode&0o777)!==0o700
      ||value.receiptPath!==join(value.stateDirectory,'receipt.json')
      ||!/^docs\/executions\/async-extraction-capacity\/[a-z0-9-]+\.md$/.test(value.recordPath)
      ||value.executionCommand!==`/usr/local/bin/node /opt/pinpop/control/scripts/harness/paid-work-pilot.mjs run ${value.recordPath} /operator/providers.json ${isPreparedLivePlan(plan)?'codex-w5-naver-v32':'diwoni-w5-naver-v32'}`)
    fail('observation collection context differs');
  return {...value,plan};
}
export async function observeComparison(contextPath,options={}) {
  try {
    const context=loadObservationContext(contextPath),{readProgress}=await import('./comparison-adapter.mjs');
    return readProgress(join(context.stateDirectory,'progress.json'),{sourceRef:context.sourceRef,planSha256:context.planSha256,
      campaign:context.campaign,planned:context.plan.jobs.length,arms:context.plan.arms.map(arm=>({id:arm.id,generation:context.generations[arm.id]}))},options);
  } catch {return {available:false,reason:'observation-context-or-snapshot-unavailable'};}
}
// Called only for the still-open FD created by this launch, after child close.
// No path-only API exists to retroactively seal a historical receipt.
export function collectTerminalReceipt({fd,created,state,context,contextBytes,pid,pidBytes,ended,endedBytes,finishedAt}){
 const check=value=>{if(!value)fail('live terminal collection differs');},sha=sha256;
 fsyncSync(fd);const s=fstatSync(fd),at=lstatSync(join(state,'receipt.json'));
 check(s.isFile()&&s.uid===process.getuid()&&(s.mode&511)===384&&s.nlink===1&&s.dev===created.dev&&s.ino===created.ino
  &&at.isFile()&&at.dev===s.dev&&at.ino===s.ino&&s.size>0&&s.size<=64*1024*1024);
 const raw=Buffer.alloc(s.size);let offset=0;
 while(offset<raw.length){const n=readSync(fd,raw,offset,raw.length-offset,offset);check(n>0);offset+=n;}
 const receipt=JSON.parse(raw);check(['Executed','Failed','Cancelled'].includes(receipt.status));
 check(pid&&ended.started===true&&Number.isInteger(ended.normalizedExitStatus)&&ended.normalizedExitStatus>=0&&ended.normalizedExitStatus<=255);
 check(readFileSync(join(state,'run-pid.json')).equals(pidBytes)&&readFileSync(join(state,'process-exit.json')).equals(endedBytes));
 const marker={version:1,...Object.fromEntries(['sourceRef','controlBaseRef','planSha256','campaign','generations','recordPath','executionCommand']
  .map(key=>[key,context[key]])),contextSha256:sha(contextBytes),receiptSha256:sha(raw),receiptCanonicalSha256:sha(JSON.stringify(receipt)),
  pidSha256:sha(pidBytes),processExitSha256:sha(endedBytes),exitCode:ended.normalizedExitStatus,startedAt:Date.parse(pid.startedAt),finishedAt};
 check(Number.isSafeInteger(marker.startedAt)&&Number.isSafeInteger(finishedAt)&&finishedAt>=marker.startedAt);
 writeFileSync(join(state,'terminal-collection.json'),JSON.stringify(marker)+'\n',{mode:0o400,flag:'wx'});
}
export async function summarizeComparison(contextPath) {
  try {
    const context=loadObservationContext(contextPath),{summarizeReceipt}=await import('./comparison-proof.mjs');
    const raw=bytes(context.receiptPath,64*1024*1024,true),receipt=JSON.parse(raw);
    const exit=bytes(join(context.stateDirectory,'exit-code.txt'),4,true).toString('utf8');
    if(!/^(0|[1-9][0-9]{0,2})\n$/.test(exit)||Number(exit.trim())>255)fail('actual exit code unavailable');
    const marker=join(context.stateDirectory,'terminal-collection.json');
    const collection=opened(marker,16384,false,(fd,st)=>{
      const parent=statSync(dirname(marker));
      if(st.nlink!==1||st.uid!==process.getuid()||(st.mode&0o777)!==0o400||parent.uid!==st.uid
        ||(parent.mode&0o777)!==0o700)fail('terminal collection is not sealed');
      return JSON.parse(readFileSync(fd));
    });
    const pidBytes=bytes(join(context.stateDirectory,'run-pid.json'),16384,true),pid=JSON.parse(pidBytes);
    const processBytes=bytes(join(context.stateDirectory,'process-exit.json'),16384,true),ended=JSON.parse(processBytes);
    exact(pid,['version','pid','startTicks','sourceRef','command','startedAt']);
    exact(ended,['started','exitCode','signal','normalizedExitStatus']);
    const status=ended.signal===null?ended.exitCode:128+osConstants.signals[ended.signal];
    if(collection.receiptSha256!==sha256(raw)||collection.contextSha256!==sha256(bytes(contextPath,65536,true))
      ||collection.pidSha256!==sha256(pidBytes)||collection.processExitSha256!==sha256(processBytes)
      ||pid.version!==1||!integer(pid.pid,2,2147483647)||!/^\d+$/.test(pid.startTicks)
      ||pid.sourceRef!==context.sourceRef||!Array.isArray(pid.command)||pid.command.join(' ')!==context.executionCommand
      ||!Number.isFinite(Date.parse(pid.startedAt))||Date.parse(pid.startedAt)!==collection.startedAt
      ||ended.started!==true||(ended.signal===null?!integer(ended.exitCode,0,255):ended.exitCode!==null)
      ||!integer(status,0,255)||ended.normalizedExitStatus!==status||status!==Number(exit.trim()))
      fail('terminal collection differs from its actual launch');
    return summarizeReceipt(receipt,context,Number(exit.trim()),collection);
  } catch {return {available:false,reason:'terminal-receipt-or-collection-context-unavailable'};}
}
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    if(process.argv.length===4&&['observe','summary'].includes(process.argv[2])){
      const result=await (process.argv[2]==='observe'?observeComparison:summarizeComparison)(resolve(process.argv[3]));
      process.stdout.write(JSON.stringify(result)+'\n');if(!result.available)process.exitCode=2;
    } else {
    if(process.argv.length===5&&process.argv[2]==='fault-plan'){writeFileSync(resolve(process.argv[4]),JSON.stringify(syntheticFaultPlan(process.argv[3]))+'\n',{mode:0o600,flag:'wx'});process.exit(0);}
    if(process.argv.length===4&&process.argv[2]==='synthetic-plan'){writeFileSync(resolve(process.argv[3]),JSON.stringify(syntheticPlan())+'\n',{mode:0o600,flag:'wx'});process.exit(0);}
    if (process.argv.length !== 5 || process.argv[2] !== 'prepare') fail('expected prepare input output');
    const result = prepareComparison(resolve(process.argv[3]),resolve(process.argv[4]));
    process.stdout.write(JSON.stringify({status:result.status,offers:result.plan.offers,liveCalls:0,providerCredentialReads:0})+'\n');
    }
  } catch { process.stderr.write('comparison preparation rejected; verify source, bundle and private input identities\n'); process.exitCode=1; }
}
