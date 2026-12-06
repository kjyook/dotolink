import { execFile } from 'node:child_process';
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import { closeSync, constants, existsSync, fstatSync, fsyncSync, linkSync, lstatSync, mkdirSync, openSync, readFileSync, readdirSync, realpathSync, renameSync, unlinkSync, writeFileSync } from 'node:fs';
import { request } from 'node:http';
import { connect } from 'node:net';
import { basename, dirname, isAbsolute, join } from 'node:path';
import { promisify } from 'node:util';
export class BoundedApiGetTimeout extends Error { }
// Auth callbacks share one verified module to keep request preparation bounded.
const auth = (() => {
  const check = value => { if (!value) throw new Error('pilot auth binding unavailable'); };
  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
  const exact = (value, keys) => check(value && Object.keys(value).sort().join(',') === keys.sort().join(','));

  function privateBinding(path) {
    check(typeof path === 'string' && isAbsolute(path) && realpathSync(path) === path);
    const directory = lstatSync(dirname(path)), stat = lstatSync(path);
    check(directory.isDirectory() && directory.uid === process.getuid() && !(directory.mode & 0o077));
    check(stat.isFile() && !stat.isSymbolicLink() && stat.uid === process.getuid() && !(stat.mode & 0o077));
    return path;
  }

  function apiOrigin(value) {
    const url = new URL(value);
    check(url.protocol === 'http:' && ['127.0.0.1', '[::1]'].includes(url.hostname)
      && url.port && !url.username && !url.password && !url.search && !url.hash && url.pathname === '/');
    return url.origin;
  }

  // Only the already bound disposable API, no redirects, a full-body deadline,
  // and a small bounded JSON response. Nothing received is printed or persisted.
  async function apiRequest(origin, path, { method = 'GET', token, body, signal, timeoutMs = 5000, contract = null, progress = false } = {}) {
    check(typeof progress === 'boolean' && (!progress || method === 'GET' && /^\/api\/v3\/extraction-jobs\/[0-9a-f-]{36}$/.test(path)));
    check(path.startsWith('/api/') && !path.includes('://') && !path.startsWith('//'));
    const url = new URL(path, apiOrigin(origin));
    const data = body === undefined ? undefined : Buffer.from(JSON.stringify(body));
    return new Promise((resolve, reject) => {
      const headers = { Accept: 'application/json', ...(progress ? {'X-PinPop-Extraction-Progress':'stages-v1'}:{}), ...(contract ? {'X-PinPop-Place-Contract':contract}:{}), ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...(data ? { 'Content-Type': 'application/json', 'Content-Length': String(data.length) } : {}) };
      const fail = () => { clearTimeout(timer); outgoing.destroy(); reject(new Error('pilot API exchange unconfirmed')); };
      const outgoing = request(url, { method, headers, signal }, response => {
        const chunks = []; let bytes = 0;
        response.on('data', chunk => { bytes += chunk.length; if (bytes > 1024 * 1024) fail(); else chunks.push(chunk); });
        response.on('error', fail); response.on('aborted', fail);
        response.on('end', () => {
          clearTimeout(timer);
          try { resolve({ status: response.statusCode, body: bytes ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : null }); }
          catch { reject(new Error('pilot API response invalid')); }
        });
      });
      // The local full-body deadline is observed before destroy emits a socket error.
      const timer = setTimeout(() => {
        reject(new BoundedApiGetTimeout('pilot bounded API GET timeout'));
        outgoing.destroy();
      }, timeoutMs);
      outgoing.on('error', () => { clearTimeout(timer); reject(new Error('pilot API exchange unconfirmed')); });
      outgoing.end(data);
    });
  }

  function readState(path) {
    privateBinding(path);
    const state = JSON.parse(readFileSync(path, 'utf8'));
    exact(state, ['version', 'ownerId', 'sessionId', 'accessToken', 'accessExpiresAt', 'refreshToken',
      'refreshIdleExpiresAt', 'sessionAbsoluteExpiresAt', 'refreshInFlight']);
    check(state.version === 1 && /^[0-9a-f-]{36}$/.test(state.ownerId) && /^[0-9a-f-]{36}$/.test(state.sessionId)
      && typeof state.accessToken === 'string' && state.accessToken.length > 0
      && typeof state.refreshToken === 'string' && state.refreshToken.length > 0
      && state.refreshInFlight === false);
    for (const key of ['accessExpiresAt', 'refreshIdleExpiresAt', 'sessionAbsoluteExpiresAt']) check(Number.isFinite(Date.parse(state[key])));
    return state;
  }

  function replaceState(path, state) {
    const temporary = join(dirname(path), `.auth-${randomUUID()}`);
    let descriptor;
    try {
      descriptor = openSync(temporary, constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | constants.O_NOFOLLOW, 0o600);
      writeFileSync(descriptor, JSON.stringify(state)); fsyncSync(descriptor); closeSync(descriptor); descriptor = undefined;
      renameSync(temporary, path);
      descriptor = openSync(dirname(path), constants.O_RDONLY | constants.O_NOFOLLOW);
      fsyncSync(descriptor); closeSync(descriptor); descriptor = undefined;
    } finally {
      if (descriptor !== undefined) closeSync(descriptor);
      try { unlinkSync(temporary); } catch { /* Renamed files no longer have a temporary name. */ }
    }
  }

  // The supervisor captures a stable path to a single test owner/session. Access
  // credentials rotate through the unchanged production Native refresh endpoint.
  // A lost callback leaves either the lock or refreshInFlight marker: never steal
  // its lock or guess whether an opaque refresh credential was already consumed.
  async function withAccessToken(path, origin, signal, use, { now = Date.now, preparedIdentity = null } = {}) {
    privateBinding(path); apiOrigin(origin);
    const lock = `${path}.lock`, deadline = performance.now() + 5000;
    let descriptor, captured;
    try {
      for (;;) {
        check(!signal?.aborted && performance.now() < deadline);
        try { descriptor = openSync(lock, constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | constants.O_NOFOLLOW, 0o600); break; }
        catch (error) { if (error.code !== 'EEXIST') throw new Error('pilot auth lock unavailable'); await pause(10); }
      }
      let state = readState(path);
      if(preparedIdentity)check(state.ownerId===preparedIdentity.ownerId&&state.sessionId===preparedIdentity.sessionId);
      check(Date.parse(state.refreshIdleExpiresAt) > now() && Date.parse(state.sessionAbsoluteExpiresAt) > now());
      if (Date.parse(state.accessExpiresAt) <= now() + 30000) {
        replaceState(path, { ...state, refreshInFlight: true });
        const result = await apiRequest(origin, '/api/v1/auth/session/refresh', {
          method: 'POST', body: { refreshToken: state.refreshToken,
            requestId: `pp_rq_v1.${randomBytes(16).toString('base64url')}` }, signal });
        check(result.status === 200);
        const next = result.body;
        exact(next, ['kind', 'accessToken', 'accessExpiresAt', 'refreshToken', 'refreshIdleExpiresAt',
          'sessionAbsoluteExpiresAt']);
        check(next.kind === 'session-issued'
          && typeof next.accessToken === 'string' && next.accessToken.length > 0
          && typeof next.refreshToken === 'string' && next.refreshToken.length > 0
          && next.refreshToken !== state.refreshToken && Date.parse(next.accessExpiresAt) > now()
          && Date.parse(next.accessExpiresAt) <= now() + 905000
          && next.sessionAbsoluteExpiresAt === state.sessionAbsoluteExpiresAt);
        if(preparedIdentity)check(Date.parse(next.accessExpiresAt)>now()+30000
          &&Date.parse(next.refreshIdleExpiresAt)>now()&&Date.parse(next.sessionAbsoluteExpiresAt)>now());
        state = { ...state, accessToken: next.accessToken, accessExpiresAt: next.accessExpiresAt,
          refreshToken: next.refreshToken, refreshIdleExpiresAt: next.refreshIdleExpiresAt, refreshInFlight: false };
        replaceState(path, state);
      }
      check(!signal?.aborted);
      if(preparedIdentity)check(Date.parse(state.accessExpiresAt)>now()+30000);
      captured = { token: state.accessToken, ownerId: state.ownerId, sessionId: state.sessionId,
        ...(preparedIdentity?{accessExpiresAt:state.accessExpiresAt,refreshIdleExpiresAt:state.refreshIdleExpiresAt,
          sessionAbsoluteExpiresAt:state.sessionAbsoluteExpiresAt}:{}) };
    } finally {
      if (descriptor !== undefined) { closeSync(descriptor); unlinkSync(lock); }
    }
    // Serialize token rotation only. A slow result/proof read must not hold the
    // next independent offer for the same owner behind its HTTP response.
    check(!signal?.aborted);
    const {token,...identity}=captured;
    return await use(token, identity);
  }
  function assertSessionIdentity(path,identity){
    const state=readState(path),now=Date.now();
    check(state.ownerId===identity.ownerId&&state.sessionId===identity.sessionId
      &&Date.parse(identity.accessExpiresAt)>now+30000&&Date.parse(identity.refreshIdleExpiresAt)>now
      &&Date.parse(identity.sessionAbsoluteExpiresAt)>now&&Date.parse(state.refreshIdleExpiresAt)>now
      &&Date.parse(state.sessionAbsoluteExpiresAt)>now);
  }
  return { privateBinding, apiOrigin, apiRequest, withAccessToken, assertSessionIdentity };
})();
export const { privateBinding, apiOrigin, apiRequest, withAccessToken } = auth;

// Identity callbacks share one verified module to keep request preparation bounded.
const identity = (() => {
  function canonical(value) {
    if (Array.isArray(value)) return value.map(canonical);
    if (value !== null && typeof value === 'object') return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])]));
    return value;
  }
  const bindingDigest = value => createHash('sha256').update(JSON.stringify(canonical(value))).digest('hex');

  function clientRequestId(campaign, sequence) {
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(campaign)
        || !Number.isSafeInteger(sequence) || sequence < 0 || sequence >= 210) throw new Error('invalid pilot row binding');
    const bytes = createHash('sha256').update(`pinpop-w5-client-request-v3:${campaign}:${sequence}`).digest().subarray(0, 16);
    bytes[6] = (bytes[6] & 0x0f) | 0x40; bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = bytes.toString('hex');
    return `${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`;
  }
  return { bindingDigest, clientRequestId };
})();
export const { bindingDigest, clientRequestId } = identity;


const check=v=>{if(!v)throw new Error('comparison target binding unconfirmed');};
export function runtimeBindingDigest(targets,sessions){return bindingDigest({targets,sessions});}
export function targetRows(targets){
  if(Array.isArray(targets.arms))return targets.arms;
  const artifact=targets.arms;exact(artifact,['path','sha256','count']);
  check(/^[0-9a-f]{64}$/.test(artifact.sha256)&&Number.isSafeInteger(artifact.count)&&artifact.count>0&&artifact.count<=210);
  privateBinding(artifact.path);const fd=openSync(artifact.path,constants.O_RDONLY|constants.O_NOFOLLOW);
  try{const st=fstatSync(fd);check(st.isFile()&&st.nlink===1&&st.size<=65536&&st.uid===process.getuid()&&(st.mode&0o777)===0o600);
    const raw=readFileSync(fd);check(createHash('sha256').update(raw).digest('hex')===artifact.sha256);
    const rows=JSON.parse(raw);check(Array.isArray(rows)&&rows.length===artifact.count);return rows;
  }finally{closeSync(fd);}
}
export function selectedTarget(targets,arm){
  check(targets?.version===3 && arm?.id);
  const selected=targetRows(targets).filter(t=>t.id===arm.id && t.targetId===arm.targetId);
  check(selected.length===1);const row=selected[0],digest=runtimeBindingDigest(targets,targets.sessionPaths);
  return {...targets,...row,arms:undefined,ownedDatabaseComment:`pinpop-w5:${targets.campaign}:target32:${row.targetId}`,
    db:{...targets.db,database:row.database,databaseOid:row.databaseOid,port:row.port,systemIdentifier:row.systemIdentifier,identity:`pinpop-w5-app:v3:${bindingDigest({digest,systemIdentifier:row.systemIdentifier,databaseOid:row.databaseOid,port:row.port})}`},
    rabbit:{...targets.rabbit,vhost:row.vhost,identity:`pinpop-w5-rabbit:v3:${bindingDigest({digest,clusterName:targets.rabbit.clusterName,vhost:row.vhost})}`}};
}
export function boundPlan(targets){
  privateBinding(targets.planPath);const raw=readFileSync(targets.planPath);
  check(createHash('sha256').update(raw).digest('hex')===targets.planSha256);
  const plan=JSON.parse(raw);check(plan.version===3&&Array.isArray(plan.jobs)&&plan.jobs.length<=210);return plan;
}

const execute=promisify(execFile);
const meters={apify:'apify',gemini:'gemini',kakao:'kakao',naverLocal:'naver_local',naverGeocode:'naver_geocode',tavilyBasicCredits:'tavily_basic_credit'};
function exact(value,keys){check(value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).sort().join(',')===[...keys].sort().join(','));}
function readPrivate(path,max=65536){privateBinding(path);const fd=openSync(path,constants.O_RDONLY|constants.O_NOFOLLOW);try{const st=fstatSync(fd);check(st.size<=max&&st.nlink===1&&(st.mode&0o777)===0o600);return JSON.parse(readFileSync(fd));}finally{closeSync(fd);}}
export function assertStatePaths(targets){
  const directory=targets.stateDirectory;check(typeof directory==='string'&&isAbsolute(directory)&&realpathSync(directory)===directory);
  const stat=lstatSync(directory);check(stat.isDirectory()&&stat.uid===process.getuid()&&(stat.mode&0o777)===0o700);
  const expected=Array.from({length:12},(_,i)=>join(directory,`session-${i}.json`));
  check(JSON.stringify(targets.sessionPaths)===JSON.stringify(expected)&&targets.quotaCheckpoint===join(directory,'quota.json'));
  const writable=[...expected,targets.quotaCheckpoint];
  const readonly=[targets.admin.path,targets.planPath,targets.manifest.path];
  if(targets.arms&&!Array.isArray(targets.arms))readonly.push(targets.arms.path);
  check(targets.proofDirectory!==directory&&!targets.proofDirectory.startsWith(directory+'/')
    &&readonly.every(path=>typeof path==='string'&&path!==directory&&!path.startsWith(directory+'/')));
  const inodes=new Set();for(const path of writable){privateBinding(path);const st=lstatSync(path);check(st.nlink===1&&(st.mode&0o777)===0o600);
    const inode=`${st.dev}:${st.ino}`;check(!inodes.has(inode));inodes.add(inode);}
}
function atomicPrivate(path,value){privateBinding(path);const temp=join(dirname(path),`.w5-${randomUUID()}`);const fd=openSync(temp,constants.O_CREAT|constants.O_EXCL|constants.O_WRONLY|constants.O_NOFOLLOW,0o600);
  try{writeFileSync(fd,JSON.stringify(value));fsyncSync(fd);}finally{closeSync(fd);}try{renameSync(temp,path);const parent=openSync(dirname(path),constants.O_RDONLY|constants.O_NOFOLLOW);try{fsyncSync(parent);}finally{closeSync(parent);}}finally{if(existsSync(temp))unlinkSync(temp);}}

const progressKinds=['ACCEPTED','REJECTED','TERMINAL','PROOF_VERIFIED'];
const progressCounters=['observedAccepted','observedRejected','observedTerminal','observedProofVerified'];
const progressKeys=['version','sourceRef','planSha256','campaign','armId','generation','sequence','observedAt',
  'resourcesObservedAt','planned',...progressCounters,'resources','final'];
const metricKeys=['cpuMillis','heapUsedBytes','gcPauseMillis','dbPoolWaitMillis','rssBytes'];
const numberOrNull=value=>value===null||typeof value==='number'&&Number.isFinite(value)&&value>=0;
function progressResources(value){
  exact(value,['api','worker','rabbit']);
  for(const role of ['api','worker']){
    exact(value[role],[...metricKeys,'pool']);check(metricKeys.every(key=>numberOrNull(value[role][key])));
    const pool=value[role].pool;if(pool!==null){exact(pool,['active','idle','total','pending']);check(Object.values(pool).every(n=>Number.isSafeInteger(n)&&n>=0));}
  }
  exact(value.rabbit,['ready','unacked']);check(Object.values(value.rabbit).every(n=>Number.isSafeInteger(n)&&n>=0));
  return value;
}
function progressIdentity(targets){
  const plan=boundPlan(targets);check(/^[0-9a-f]{40}$/.test(targets.sourceRef)&&/^[0-9a-f]{64}$/.test(targets.planSha256)
    &&/^[0-9a-f-]{36}$/.test(targets.campaign));
  return{sourceRef:targets.sourceRef,planSha256:targets.planSha256,campaign:targets.campaign,planned:plan.jobs.length,
    arms:plan.arms.map(arm=>({id:arm.id,generation:selectedTarget(targets,arm).ipcGeneration}))};
}
function progressExpected(expected){
  exact(expected,['sourceRef','planSha256','campaign','planned','arms']);
  check(/^[0-9a-f]{40}$/.test(expected.sourceRef)&&/^[0-9a-f]{64}$/.test(expected.planSha256)
    &&/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(expected.campaign)
    &&Number.isSafeInteger(expected.planned)&&expected.planned>0&&expected.planned<=210
    &&Array.isArray(expected.arms)&&expected.arms.length>0&&expected.arms.length<=210);
  for(const arm of expected.arms){exact(arm,['id','generation']);check(/^[a-z0-9-]{1,100}$/.test(arm.id)
    &&Number.isSafeInteger(arm.generation)&&arm.generation>0);}
  check(new Set(expected.arms.map(a=>a.id)).size===expected.arms.length
    &&new Set(expected.arms.map(a=>a.generation)).size===expected.arms.length);
}
function validatedProgress(value,expected){
  progressExpected(expected);
  exact(value,progressKeys);check(value.version===1&&['sourceRef','planSha256','campaign','planned'].every(key=>value[key]===expected[key]));
  check(expected.arms.some(arm=>arm.id===value.armId&&arm.generation===value.generation)
    &&Number.isSafeInteger(value.sequence)&&value.sequence>0&&value.sequence<1000000000
    &&Number.isSafeInteger(value.observedAt)&&value.observedAt>0
    &&progressCounters.every(key=>Number.isSafeInteger(value[key])&&value[key]>=0&&value[key]<=value.planned));
  check(['observedAccepted','observedTerminal','observedProofVerified'].every(key=>value[key]+value.observedRejected<=value.planned));
  exact(value.final,['unknown','costMicrousd','validReady']);check(Object.values(value.final).every(n=>n===null));
  if(value.resources===null)check(value.resourcesObservedAt===null);
  else{check(Number.isSafeInteger(value.resourcesObservedAt)&&value.resourcesObservedAt>0&&value.resourcesObservedAt<=value.observedAt);progressResources(value.resources);}
  return value;
}
/** Read-only view; previous, when used, is the preceding raw private snapshot. */
export function readProgress(path,expected,{now=Date.now(),maxAgeMs=15000,previous=null}={}){
  try{
    exact(expected,['sourceRef','planSha256','campaign','planned','arms']);
    check(Number.isSafeInteger(maxAgeMs)&&maxAgeMs>0&&maxAgeMs<=60000&&Number.isFinite(now));
    const value=validatedProgress(readPrivate(path,32768),expected);
    check(value.observedAt<=now+1000&&now-value.observedAt<=maxAgeMs);
    if(previous){validatedProgress(previous,expected);check(value.sequence>=previous.sequence&&value.observedAt>=previous.observedAt&&value.generation>=previous.generation
      &&progressCounters.every(key=>value[key]>=previous[key]));}
    const resourcesFresh=value.resourcesObservedAt!==null&&now-value.resourcesObservedAt<=maxAgeMs;
    return{available:true,...value,resourcesFresh,resources:resourcesFresh?value.resources:null};
  }catch{return{available:false,reason:'missing-stale-or-invalid',final:{unknown:null,costMicrousd:null,validReady:null}};}
}
function putProgress(path,value,replace=true){
  if(existsSync(path)){if(!replace){check(JSON.stringify(readPrivate(path,2048))===JSON.stringify(value));return;}atomicPrivate(path,value);return;}
  const temp=join(dirname(path),`.progress-tmp-${randomUUID()}`),fd=openSync(temp,constants.O_CREAT|constants.O_EXCL|constants.O_WRONLY|constants.O_NOFOLLOW,0o600);
  try{writeFileSync(fd,JSON.stringify(value));fsyncSync(fd);}finally{closeSync(fd);}
  try{linkSync(temp,path);}finally{unlinkSync(temp);}
}
/** Display-only publication. Its failure never hides a real202 or changes admission/settlement. */
export function publishProgress({targets,arm,event=null,jobSeq=null,resources=null,activate=false,now=Date.now()}){
  let lock=null,ownedLock=null;
  try{
    const expected=progressIdentity(targets),plan=boundPlan(targets),selected=selectedTarget(targets,arm);
    const parent=lstatSync(targets.stateDirectory);check(realpathSync(targets.stateDirectory)===targets.stateDirectory
      &&parent.isDirectory()&&parent.uid===process.getuid()&&(parent.mode&0o777)===0o700);
    const directory=join(targets.stateDirectory,'progress-events');
    try{mkdirSync(directory,{mode:0o700});}catch(error){if(error.code!=='EEXIST')throw error;}
    const ds=lstatSync(directory);check(ds.isDirectory()&&!ds.isSymbolicLink()&&ds.uid===process.getuid()&&(ds.mode&0o777)===0o700);
    if(event!==null){
      check(progressKinds.includes(event)&&Number.isSafeInteger(jobSeq)&&jobSeq>=0&&jobSeq<plan.jobs.length&&plan.jobs[jobSeq].armId===arm.id);
      const value={version:1,sourceRef:expected.sourceRef,planSha256:expected.planSha256,campaign:expected.campaign,
        armId:arm.id,generation:selected.ipcGeneration,jobSeq,event};
      const path=join(directory,`e${jobSeq}-${event}.json`);
      try{putProgress(path,value,false);}catch(error){if(error.code!=='EEXIST')throw error;}
      check(JSON.stringify(readPrivate(path,2048))===JSON.stringify(value));
    }
    lock=join(targets.stateDirectory,'progress.publish.lock');
    const descriptor=openSync(lock,constants.O_CREAT|constants.O_EXCL|constants.O_WRONLY|constants.O_NOFOLLOW,0o600);
    ownedLock=fstatSync(descriptor);closeSync(descriptor);
    const path=join(targets.stateDirectory,'progress.json');
    const prior=existsSync(path)?validatedProgress(readPrivate(path,32768),expected):null;
    if(activate&&prior)check(selected.ipcGeneration>=prior.generation);
    if(!prior&&!activate&&resources===null)return false;
    const current=activate||!prior?{armId:arm.id,generation:selected.ipcGeneration}:prior;
    const value={version:1,sourceRef:expected.sourceRef,planSha256:expected.planSha256,campaign:expected.campaign,
      armId:current.armId,generation:current.generation,sequence:(prior?.sequence??0)+1,observedAt:Math.max(now,prior?.observedAt??0),
      resourcesObservedAt:activate?null:prior?.resourcesObservedAt??null,planned:expected.planned,
      ...Object.fromEntries(progressCounters.map(key=>[key,0])),resources:activate?null:prior?.resources??null,
      final:{unknown:null,costMicrousd:null,validReady:null}};
    const names=readdirSync(directory);check(names.length<=plan.jobs.length*8+32);
    const flags=new Map();
    for(const name of names){
      if(/^\.progress-tmp-[0-9a-f-]{36}$/.test(name))continue;
      const match=/^e(\d+)-(ACCEPTED|REJECTED|TERMINAL|PROOF_VERIFIED)\.json$/.exec(name);check(match);
      const index=Number(match[1]),row=plan.jobs[index];check(row);
      const item=readPrivate(join(directory,name),2048);exact(item,['version','sourceRef','planSha256','campaign','armId','generation','jobSeq','event']);
      check(item.version===1&&item.sourceRef===expected.sourceRef&&item.planSha256===expected.planSha256&&item.campaign===expected.campaign
        &&item.armId===row.armId&&item.generation===expected.arms.find(a=>a.id===row.armId).generation&&item.jobSeq===index&&item.event===match[2]);
      const types=flags.get(index)??new Set();types.add(item.event);flags.set(index,types);
      value[progressCounters[progressKinds.indexOf(item.event)]]++;
    }
    check([...flags.values()].every(types=>!(types.has('ACCEPTED')&&types.has('REJECTED'))));
    if(prior)check(progressCounters.every(key=>value[key]>=prior[key]));
    if(resources!==null&&value.armId===arm.id&&value.generation===selected.ipcGeneration){
      value.resources=progressResources(resources);value.resourcesObservedAt=now;
    }
    validatedProgress(value,expected);putProgress(path,value);return true;
  }catch{return false;}finally{
    if(ownedLock&&lock){try{const stat=lstatSync(lock);if(stat.dev===ownedLock.dev&&stat.ino===ownedLock.ino)unlinkSync(lock);}catch{/* Never steal an abandoned lock. */}}
  }
}
export function budgetCaps(caps){exact(caps,Object.keys(meters));check(Object.values(caps).every(n=>Number.isSafeInteger(n)&&n>=0&&n<=2147483647)
  &&caps.apify===100&&caps.gemini===100&&caps.kakao===1000&&caps.naverGeocode===0&&caps.naverLocal>=30&&caps.tavilyBasicCredits>=10);return caps;}
function adminBinding(targets,selected){
  privateBinding(targets.admin.path);check(createHash('sha256').update(readFileSync(targets.admin.path)).digest('hex')===targets.admin.sha256);
  const value=readPrivate(targets.admin.path);exact(value,['version','campaign','targets']);check(value.version===3&&value.campaign===targets.campaign);
  const matches=value.targets.filter(t=>t.id===selected.id);check(matches.length===1);const db=matches[0];
  exact(db,['id','port','database','role','password']);check(db.port===selected.db.port&&db.database===selected.db.database&&db.role==='pinpop_migrator'
    &&typeof db.password==='string'&&db.password.length>0);return db;
}
async function sql(targets,selected,statement,signal,{readonly=true}={}){
  const db=adminBinding(targets,selected);check(/^[a-z][a-z0-9_]{0,62}$/.test(db.database));
  const identity=`SELECT system_identifier::text||':'||d.oid::text||':'||coalesce(pg_catalog.shobj_description(d.oid,'pg_database'),'') FROM pg_catalog.pg_control_system(),pg_catalog.pg_database d WHERE d.datname=current_database();`;
  const quote=value=>"'"+String(value).replaceAll("'","''")+"'";
  const expected=`${selected.db.systemIdentifier}:${selected.db.databaseOid}:${selected.ownedDatabaseComment}`;
  check(!expected.includes('$w5_guard$'));
  const guard=`DO $w5_guard$ BEGIN IF (SELECT system_identifier::text||':'||d.oid::text||':'||coalesce(pg_catalog.shobj_description(d.oid,'pg_database'),'') FROM pg_catalog.pg_control_system(),pg_catalog.pg_database d WHERE d.datname=current_database()) IS DISTINCT FROM ${quote(expected)} THEN RAISE EXCEPTION 'owned measurement identity mismatch'; END IF; END $w5_guard$;`;
  const {stdout}=await execute(targets.psqlPath,['-X','--no-password','-Atq','-v','ON_ERROR_STOP=1','-c',guard+identity+statement],{signal,timeout:3500,killSignal:'SIGKILL',maxBuffer:1024*1024,
    env:{LANG:'C',PGHOST:'127.0.0.1',PGPORT:String(db.port),PGDATABASE:db.database,PGUSER:db.role,PGPASSWORD:db.password,
      PGPASSFILE:'/dev/null',PGSSLMODE:'disable',PGGSSENCMODE:'disable',PGCONNECT_TIMEOUT:'2',PGAPPNAME:'pinpop-w5-owned-measurement',
      PGOPTIONS:`-c default_transaction_read_only=${readonly?'on':'off'} -c statement_timeout=2000 -c lock_timeout=500 -c timezone=UTC -c search_path=pg_catalog`}});
  const [actual,...rows]=stdout.trim().split('\n');check(actual===`${selected.db.systemIdentifier}:${selected.db.databaseOid}:${selected.ownedDatabaseComment}`);return rows.join('\n');
}
const jsonObject=(entries)=>`json_build_object(${entries.flatMap(([key,value])=>[`'${key}'`,value]).join(',')})`;
const capObject=jsonObject(Object.entries(meters).map(([key,col])=>[key,`${col}_cap`]));
const usedObject=jsonObject(Object.entries(meters).map(([key,col])=>[key,`${col}_used`]));
const timestamp=col=>`to_char(${col} AT TIME ZONE 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')`;
const snapshotSql=`BEGIN READ ONLY; SELECT json_build_object('utcHour',floor(extract(epoch from clock_timestamp())/3600)::bigint,'windows',coalesce((SELECT json_agg(${jsonObject([
  ['utcHour',"floor(extract(epoch from window_started_at)/3600)::bigint"],['caps',capObject],['used',usedObject],['createdAt',timestamp('created_at')],['updatedAt',timestamp('updated_at')]
])} ORDER BY window_started_at) FROM pinpop.paid_extraction_budget_windows),'[]'::json)); COMMIT;`;
async function snapshot(targets,selected,signal){const value=JSON.parse(await sql(targets,selected,snapshotSql,signal));
  // Preserve every actual value; bind only object key order to the already captured control contract.
  for(const window of value.windows){exact(window.caps,Object.keys(meters));window.caps=Object.fromEntries(Object.keys(targets.budgetCaps).map(key=>[key,window.caps[key]]));}
  return value;}
export function assertSameBudgetCaps(left,right){
  budgetCaps(left);budgetCaps(right);check(Object.keys(meters).every(key=>left[key]===right[key]));
}
// Independent closed checks keep the original short adapter import path. The
// trusted supervisor validates the actual returned quota again at its boundary.
function validateBudgetWindows(windows,caps){
  budgetCaps(caps);check(Array.isArray(windows)&&windows.length>0&&windows.length<=49);
  let previous=-1;
  for(const window of windows){
    exact(window,['utcHour','caps','used','createdAt','updatedAt']);assertSameBudgetCaps(window.caps,caps);exact(window.used,Object.keys(meters));
    check(Number.isSafeInteger(window.utcHour)&&window.utcHour>=0&&window.utcHour>previous
      &&Object.keys(meters).every(key=>Number.isSafeInteger(window.used[key])&&window.used[key]>=0&&window.used[key]<=caps[key])
      &&typeof window.createdAt==='string'&&typeof window.updatedAt==='string'
      &&Number.isFinite(Date.parse(window.createdAt))&&Number.isFinite(Date.parse(window.updatedAt))
      &&Date.parse(window.createdAt)<=Date.parse(window.updatedAt));previous=window.utcHour;
  }
}
export function assertSameBudgetWindows(left,right){
  check(Array.isArray(left)&&Array.isArray(right));
  if(left.length===0||right.length===0){check(left.length===0&&right.length===0);return;}
  const caps=left.at(-1).caps;validateBudgetWindows(left,caps);validateBudgetWindows(right,caps);
  check(left.length===right.length&&left.every((before,i)=>{
    const after=right[i];return before.utcHour===after.utcHour&&before.createdAt===after.createdAt&&before.updatedAt===after.updatedAt
      &&Object.keys(meters).every(key=>before.used[key]===after.used[key]);
  }));
}
export function assertPriorWindows(prior,current,caps){
  budgetCaps(caps);check(Array.isArray(prior)&&Array.isArray(current));
  for(const rows of [prior,current])if(rows.length)validateBudgetWindows(rows,caps);
  for(const old of prior){const next=current.find(w=>w.utcHour===old.utcHour);check(next&&next.createdAt===old.createdAt
    &&next.updatedAt>=old.updatedAt&&Date.parse(next.updatedAt)>=Date.parse(old.updatedAt)
    &&Object.keys(meters).every(k=>next.used[k]>=old.used[k]));}
  if(prior.length)check(current.filter(w=>!prior.some(old=>old.utcHour===w.utcHour)).every(w=>w.utcHour>prior.at(-1).utcHour));
}
function assertBudgetCarry(prior,current){
  check(Array.isArray(prior)&&prior.length>0&&Array.isArray(current)&&current.length>0);
  const caps=prior.at(-1).caps;validateBudgetWindows(prior,caps);validateBudgetWindows(current,caps);
  assertSameBudgetWindows(prior,current.filter(w=>prior.some(old=>old.utcHour===w.utcHour)));
  const additions=current.filter(w=>!prior.some(old=>old.utcHour===w.utcHour));
  check(additions.length<=1&&additions.every(w=>w.utcHour>prior.at(-1).utcHour&&Object.values(w.used).every(value=>value===0)));
}
function seedCurrentSql(caps){return `WITH now AS (SELECT clock_timestamp() AS t) INSERT INTO pinpop.paid_extraction_budget_windows(window_started_at,${Object.values(meters).map(c=>c+'_cap').join(',')},created_at,updated_at)
  SELECT date_trunc('hour',t,'UTC'),${Object.keys(meters).map(k=>caps[k]).join(',')},t,t FROM now ON CONFLICT(window_started_at) DO NOTHING;`;}
async function currentSnapshot(targets,selected,prior,signal){
  const caps=budgetCaps(targets.budgetCaps);
  for(let attempt=0;attempt<3;attempt++){
    let observed=await snapshot(targets,selected,signal);assertPriorWindows(prior,observed.windows,caps);
    if(!observed.windows.some(w=>w.utcHour===observed.utcHour)){
      check(!prior.some(w=>w.utcHour>=observed.utcHour));
      await sql(targets,selected,seedCurrentSql(caps),signal,{readonly:false});observed=await snapshot(targets,selected,signal);
    }
    assertPriorWindows(prior,observed.windows,caps);
    check(observed.windows.length>0&&observed.windows.length<=49&&observed.windows.every(w=>Object.keys(meters).every(k=>w.caps[k]===caps[k])));
    if(observed.windows.at(-1)?.utcHour===observed.utcHour)return observed;
  }throw new Error('comparison UTC boundary snapshot unconfirmed');
}
async function lockedCheckpoint(targets,callback){
  assertStatePaths(targets);const path=targets.quotaCheckpoint,lock=path+'.lock';privateBinding(path);
  const fd=openSync(lock,constants.O_CREAT|constants.O_EXCL|constants.O_WRONLY|constants.O_NOFOLLOW,0o600);
  try{return await callback(readPrivate(path));}finally{closeSync(fd);unlinkSync(lock);}
}
export async function readQuota({targets,arm,signal}){
  const selected=selectedTarget(targets,arm);
  return lockedCheckpoint(targets,async checkpoint=>{
    check(checkpoint.version===3&&checkpoint.armId===arm.id&&checkpoint.campaign===targets.campaign);
    const result=await currentSnapshot(targets,selected,checkpoint.windows,signal);
    atomicPrivate(targets.quotaCheckpoint,{...checkpoint,windows:result.windows});return result;
  });
}
async function rabbitCounts(selected,signal,{unused=false}={}){
  const rabbit=selected.rabbit;
  const fetch=path=>new Promise((resolve,reject)=>{
    const fail=()=>{clearTimeout(timer);req.destroy();reject(new Error('comparison Rabbit observation unconfirmed'));};
    const req=request({hostname:'127.0.0.1',port:rabbit.managementPort,method:'GET',
      path,
      headers:{Authorization:`Basic ${Buffer.from(`${rabbit.username}:${rabbit.password}`).toString('base64')}`},signal},res=>{
      let size=0;const chunks=[];res.on('data',chunk=>{size+=chunk.length;if(size>8192)fail();else chunks.push(chunk);});res.on('error',fail);res.on('aborted',fail);
      res.on('end',()=>{clearTimeout(timer);try{check(res.statusCode===200);resolve(JSON.parse(Buffer.concat(chunks)));}catch{reject(new Error('comparison Rabbit response unconfirmed'));}});
    });const timer=setTimeout(fail,1500);req.on('error',fail);req.end();
  });
  const overview=await fetch('/api/overview?columns=cluster_name');check(overview.cluster_name===rabbit.clusterName);
  if(unused){const queues=await fetch(`/api/queues/${encodeURIComponent(rabbit.vhost)}?columns=name,vhost`);check(Array.isArray(queues)&&queues.length===0);return{namespace:'KNOWN_UNUSED',queues:0,ready:null,unacked:null};}
  const result=await fetch(`/api/queues/${encodeURIComponent(rabbit.vhost)}/pinpop.extraction.jobs.v1.ready?columns=name,vhost,messages_ready,messages_unacknowledged`);
  check(result.vhost===rabbit.vhost&&result.name==='pinpop.extraction.jobs.v1.ready'&&Number.isSafeInteger(result.messages_ready)&&result.messages_ready>=0
    &&Number.isSafeInteger(result.messages_unacknowledged)&&result.messages_unacknowledged>=0);return{ready:result.messages_ready,unacked:result.messages_unacknowledged};
}
export async function waitForArmDrain(read,{signal,deadlineNs=process.hrtime.bigint()+8_000_000_000n}={}){
  const began=process.hrtime.bigint(),end=deadlineNs<began+8_000_000_000n?deadlineNs:began+8_000_000_000n;
  let first=null,last=null,samples=0;
  try{
  while(!signal?.aborted&&process.hrtime.bigint()<end){
    const value=await read();exact(value,['rabbit','counts']);exact(value.rabbit,['ready','unacked']);exact(value.counts,['permits','demands','flights','jobs']);
    check([...Object.values(value.rabbit),...Object.values(value.counts)].every(n=>Number.isSafeInteger(n)&&n>=0));
    first??=value;last=value;samples++;
    check(!signal?.aborted&&process.hrtime.bigint()<end);
    if([...Object.values(value.rabbit),...Object.values(value.counts)].every(n=>n===0))return{confirmed:true,first,last,samples,elapsedMs:Number(process.hrtime.bigint()-began)/1e6};
    await new Promise(resolve=>setTimeout(resolve,Math.min(100,Math.max(1,Number(end-process.hrtime.bigint())/1e6))));
  }
  throw new Error('comparison arm drain not observed within original callback deadline');
  }catch{
    const failure=new Error('comparison arm drain unavailable or not observed before deadline');
    failure.drainObservation={confirmed:false,first,last,samples,elapsedMs:Number(process.hrtime.bigint()-began)/1e6};throw failure;
  }
}
async function actualDrain(targets,selected,signal,deadlineNs){
  const path=join(targets.proofDirectory,`drain-${selected.id}-${selected.ipcGeneration}.json`);
  const publish=observed=>{try{if(!existsSync(path))putProgress(path,{version:1,armId:selected.id,generation:selected.ipcGeneration,...observed},false);}catch{/* Diagnostic publication is not drain authority. */}};
  let observed;try{observed=await waitForArmDrain(async()=>{
  const [rabbit,raw]=await Promise.all([rabbitCounts(selected,signal),sql(targets,selected,`SELECT json_build_object(
    'permits',(SELECT count(*) FROM pinpop.apify_run_permits WHERE state<>'RELEASED'),
    'demands',(SELECT count(*) FROM pinpop.apify_run_start_demands),
    'flights',(SELECT count(*) FROM pinpop.source_context_cache_flights WHERE state IN ('ARMED','UNKNOWN')),
    'jobs',(SELECT count(*) FROM pinpop.extraction_jobs WHERE status IS NULL OR status NOT IN ('READY','NO_CANDIDATE','FAILED','EXPIRED','CANCELLED')));`,signal)]);
  return{rabbit,counts:JSON.parse(raw)};
  },{signal,deadlineNs});}catch(error){publish(error.drainObservation);throw error;}
  publish(observed);
  return true;
}
export async function prepareArm({comparison,arm,previousArm,previousWindows,targets,signal,deadlineNs}){
  assertSameBudgetCaps(comparison.budgetCaps,targets.budgetCaps);const selected=selectedTarget(targets,arm);
  return lockedCheckpoint(targets,async checkpoint=>{
    check(checkpoint.version===3&&checkpoint.campaign===targets.campaign);
    if(previousArm){check(checkpoint.armId===previousArm.id);assertSameBudgetWindows(checkpoint.windows,previousWindows);
      const previous=selectedTarget(targets,previousArm);await actualDrain(targets,previous,signal,deadlineNs);
      const last=await snapshot(targets,previous,signal);assertSameBudgetWindows(previousWindows,last.windows);
    }else check(checkpoint.armId===null&&previousWindows===null&&checkpoint.windows.length===0);
    const unused=JSON.parse(await sql(targets,selected,`SELECT json_build_object('jobs',(SELECT count(*) FROM pinpop.extraction_jobs),
      'sessions',(SELECT count(*) FROM pinpop.auth_sessions),'budgets',(SELECT count(*) FROM pinpop.paid_extraction_budget_windows),
      'flights',(SELECT count(*) FROM pinpop.source_context_cache_flights),'permits',(SELECT count(*) FROM pinpop.apify_run_permits));`,signal));
    check(Object.values(unused).every(n=>n===0));
    if(previousWindows?.length){
      const rows=JSON.stringify(previousWindows);check(!rows.includes('$w5$'));
      const records=`jsonb_to_recordset($w5$${rows}$w5$::jsonb) AS w("utcHour" bigint,caps jsonb,used jsonb,"createdAt" text,"updatedAt" text)`;
      const columns=Object.values(meters).flatMap(col=>[col+'_cap',col+'_used']);
      const values=Object.entries(meters).flatMap(([key])=>[`(caps->>'${key}')::integer`,`(used->>'${key}')::integer`]);
      await sql(targets,selected,`BEGIN; INSERT INTO pinpop.paid_extraction_budget_windows(window_started_at,${columns.join(',')},created_at,updated_at)
        SELECT to_timestamp("utcHour"*3600),${values.join(',')},"createdAt"::timestamptz,"updatedAt"::timestamptz FROM ${records}; COMMIT;`,signal,{readonly:false});
    }
    const observed=await currentSnapshot(targets,selected,previousWindows??[],signal);
    // Session files are fresh for this unused DB only; previous process/queue/provider drain was verified above.
    for(let slot=0;slot<targets.owners.length;slot++)atomicPrivate(targets.sessionPaths[slot],{version:0,ownerId:targets.owners[slot],issueInFlight:false});
    atomicPrivate(targets.quotaCheckpoint,{version:3,campaign:targets.campaign,armId:arm.id,windows:observed.windows});
    publishProgress({targets,arm,activate:true});
    return{armId:arm.id,windows:observed.windows,verified:true,binding:{targetId:arm.targetId,fixtureSha256:comparison.fixtureSha256,
      cacheStateSha256:selected.cacheStateSha256,ownerEpochSha256:targets.owners.map(owner=>createHash('sha256').update(`${owner}:${selected.epoch}`).digest('hex'))}};
  });
}
export async function observeResources({targets,arm,signal}){
  const pools={};const selected=selectedTarget(targets,arm),processMetrics=async role=>{
    const sample=readPrivate(join(targets.proofDirectory,`observation-${role}.json`),8192);
    check(sample.campaign===targets.campaign&&sample.role===role&&Date.now()-sample.observedAt<4000&&sample.observedAt<=Date.now()+1000);
    const {stdout}=await execute('/bin/ps',['-p',String(sample.pid),'-o','uid=','-o','rss=','-o','lstart='],{signal,timeout:1000,maxBuffer:2048,env:{PATH:'/usr/bin:/bin',LC_ALL:'C',TZ:'UTC'}});
    const match=stdout.trim().match(/^(\d+)\s+(\d+)\s+(.+)$/);check(match&&Number(match[1])===process.getuid()&&Math.abs(Date.parse(`${match[3]} UTC`)-sample.startedAt)<1500);
    check(sample.generation===selected.ipcGeneration);
    const poolPath=join(targets.proofDirectory,`pool-${selected.ipcGeneration}-${role}.json`);
    const pool={version:3,role,generation:sample.generation,observedAt:sample.observedAt,pool:sample.pool??null};
    if(existsSync(poolPath))atomicPrivate(poolPath,pool);else writeFileSync(poolPath,JSON.stringify(pool),{mode:0o600,flag:'wx'});
    pools[role]=sample.pool??null;return{...sample.metrics,rssBytes:Number(match[2])*1024};
  };
  const [api,worker,rabbit]=await Promise.all([processMetrics('api'),processMetrics('worker'),rabbitCounts(selected,signal)]);
  publishProgress({targets,arm,resources:{api:{...api,pool:pools.api},worker:{...worker,pool:pools.worker},rabbit}});return{api,worker,rabbit};
}

export async function verifyTargets({targets:declared,credentials,comparison,signal}){
  const targets=credentials.targets;check(targets?.version===3&&/^[0-9a-f]{40}$/.test(targets.sourceRef)&&targets.servicePolicy==='pinpop-naver-service-policy-v1-v32'
    &&comparison.schemaVersion===32&&comparison.servicePolicy===targets.servicePolicy
    &&targetRows(targets).length===comparison.targets.length&&JSON.stringify(targets.sessionPaths)===JSON.stringify(credentials.sessions)
    &&targets.owners.length===12&&new Set(targets.owners).size===12);
  check(/^[A-Za-z0-9_-]{1,64}$/.test(targets.capacityScope)&&Number.isSafeInteger(targets.capacityGeneration)&&targets.capacityGeneration>0);
  assertStatePaths(targets);budgetCaps(targets.budgetCaps);assertSameBudgetCaps(targets.budgetCaps,comparison.budgetCaps);
  const binary=targets.psql;check(binary&&binary.path===targets.psqlPath&&basename(binary.path)==='psql'
    &&realpathSync(binary.path)===binary.path&&createHash('sha256').update(readFileSync(binary.path)).digest('hex')===binary.sha256);
  await Promise.all(targetRows(targets).map(async row=>{
    const selected=selectedTarget(targets,row);
    const target=comparison.targets.find(t=>t.id===selected.targetId);
    check(target&&target.application===selected.db.identity&&target.rabbit===selected.rabbit.identity&&target.cacheStateSha256===selected.cacheStateSha256
      &&selected.db.systemIdentifier!==declared.controlBinding.systemIdentifier&&selected.ownedDatabaseComment===`pinpop-w5:${targets.campaign}:target32:${selected.targetId}`);
    const overview=await new Promise((resolve,reject)=>{const req=request({hostname:'127.0.0.1',port:selected.rabbit.managementPort,path:'/api/overview?columns=cluster_name',headers:{Authorization:`Basic ${Buffer.from(`${selected.rabbit.username}:${selected.rabbit.password}`).toString('base64')}`},signal},res=>{let body='';res.on('data',chunk=>{body+=chunk;if(body.length>8192)req.destroy();});res.on('end',()=>{try{check(res.statusCode===200);resolve(JSON.parse(body));}catch{reject(new Error('comparison Rabbit identity unavailable'));}});});req.on('error',reject);req.setTimeout(1500,()=>req.destroy());req.end();});check(overview.cluster_name===selected.rabbit.clusterName);
    const initial=JSON.parse(await sql(targets,selected,`SELECT json_build_object(
      'epoch',(SELECT epoch::text FROM pinpop.place_runtime_state WHERE singleton AND contract_profile='NAVER_V1' AND producer_enabled),
      'capacity',(SELECT capacity FROM pinpop.apify_run_capacity WHERE singleton AND dispatch_enabled AND account_scope='${targets.capacityScope}' AND generation=${targets.capacityGeneration}),
      'sourceContext',(SELECT count(*) FROM pinpop.source_context_snapshots),
      'sourceFlights',(SELECT count(*) FROM pinpop.source_context_cache_flights),
      'publicPlaces',(SELECT count(*) FROM pinpop.naver_public_places),
      'publicObservations',(SELECT count(*) FROM pinpop.naver_public_place_observations),
      'identities',(SELECT count(*) FROM pinpop.place_identities),
      'rewards',(SELECT count(*) FROM pinpop.place_reward_groups),
      'sessions',(SELECT count(*) FROM pinpop.auth_sessions),
      'jobs',(SELECT count(*) FROM pinpop.extraction_jobs));`,signal));
    const arm=boundPlan(targets).arms.find(a=>a.id===row.id);
    check(/^[A-Za-z0-9_-]{1,64}$/.test(targets.capacityScope)&&Number.isSafeInteger(targets.capacityGeneration)&&targets.capacityGeneration>0
      &&initial.epoch===selected.epoch&&initial.capacity===arm.apifyCap
      &&['sourceContext','sourceFlights','publicPlaces','publicObservations','identities','rewards','sessions','jobs'].every(k=>initial[k]===0)
      &&createHash('sha256').update(JSON.stringify(Object.fromEntries(['sourceContext','sourceFlights','publicPlaces','publicObservations'].map(k=>[k,initial[k]])))).digest('hex')===selected.cacheStateSha256);
    const history=JSON.parse(await sql(targets,selected,`SELECT json_agg(json_build_object('version',version::integer,'script',script,'checksum',checksum,'success',success) ORDER BY version::integer) FROM public.flyway_schema_history;`,signal));
    check(Array.isArray(history)&&history.length===32&&history.every((m,i)=>m.version===i+1&&m.success===true)
      &&createHash('sha256').update(JSON.stringify(history)).digest('hex')===targets.schemaHistorySha256);
  }));
  // Refuse oversized BIND before provider identity callbacks or any JVM launch.
  for(const arm of boundPlan(targets).arms){for(const role of ['api','worker']){
    const frame={type:'BIND',nonce:'00000000-0000-4000-8000-000000000000',generation:32,sequence:1,candidate:'0'.repeat(40),
      planDigest:'0'.repeat(64),role,failurePolicy:'naver-parallel-comparison-v3',manifest:targets.manifest,targets,
      sessions:role==='api'?credentials.sessions:[],providers:role==='worker'?credentials.providers:{},comparison,arm};
    const size=Buffer.byteLength(JSON.stringify(frame));
    if(size>16384)throw new Error(`comparison BIND bytes ${size} exceed 16384`);
  }}
  return declared;
}
export function checkInput(input,config){
  exact(input,['url','rightsReference','rightsExpiresAt']);check(config.version===3);
  const match=typeof input.url==='string'&&input.url.match(/^https:\/\/www\.instagram\.com\/(?:p|reel|reels)\/([A-Za-z0-9_-]{5,64})\/$/);
  check(match&&typeof input.rightsReference==='string'&&input.rightsReference.trim()&&!/^(TODO|N\/A|Pending)$/.test(input.rightsReference)
    &&/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,3})?(?:Z|[+-]\d{2}:\d{2})$/.test(input.rightsExpiresAt)&&Date.parse(input.rightsExpiresAt)>Date.now());
  return{allowed:true,canonicalSourceDigest:createHash('sha256').update(`instagram:${match[1]}`).digest('hex')};
}
const identityFields=['scope','profile','eligible','retentionVerified','externalUsageKnown','noOverageVerified',
  'availableMicrousd','availableCalls','availableConcurrency','availableUsageMicrounits'];
const evidenceFields=['version','provider','credentialSha256','eligibilityReference','verifiedAt','validUntil','policySha256',
  'httpAdditionalChargeZeroVerified','actorHardCapVerified','actorNoOverageVerified',...identityFields];
export async function verifyAccount({provider,credential,policy,signal,deadlineNs=process.hrtime.bigint()+1_000_000_000n}){
  check(['apify','gemini','naver-local','tavily'].includes(provider)&&!signal?.aborted&&process.hrtime.bigint()<deadlineNs);
  check(policy.profile!=='apify-w5-free-account-credit-cap-v1'||provider==='apify');
  const now=Date.now();
  // The governor closes this exact profile to 21600s run + 300s cleanup.
  // Other profiles retain their original 25-hour evidence horizon.
  const minimumValidityMs=provider==='apify'&&policy.profile==='apify-w5-free-account-credit-cap-v1'
    ?(21600+300)*1000:25*3600000;
  const captured=JSON.parse(credential);exact(captured,['credential','accountEvidence']);const evidence=captured.accountEvidence;exact(evidence,evidenceFields);
  check(typeof captured.credential==='string'&&captured.credential.length>0&&captured.credential.length<=16384
    &&JSON.stringify(policy.identity.responseFields)===JSON.stringify(identityFields)&&policy.identity.method==='reviewed-binding'&&policy.identity.endpoint===`sha256:${bindingDigest(evidence)}`
    &&evidence.version===3&&evidence.provider===provider&&evidence.credentialSha256===createHash('sha256').update(captured.credential).digest('hex')
    &&evidence.profile===policy.profile&&evidence.eligibilityReference===policy.eligibility
    &&evidence.policySha256===bindingDigest({...policy,identity:{...policy.identity,endpoint:'reviewed-binding-digest'}})
    &&Date.parse(evidence.verifiedAt)<=now&&Date.parse(evidence.validUntil)>=now+minimumValidityMs
    &&['eligible','retentionVerified','externalUsageKnown'].every(k=>evidence[k]===true)
    &&['noOverageVerified','httpAdditionalChargeZeroVerified','actorHardCapVerified','actorNoOverageVerified'].every(k=>typeof evidence[k]==='boolean')
    &&['availableMicrousd','availableCalls','availableConcurrency','availableUsageMicrounits'].every(k=>Number.isSafeInteger(evidence[k])&&evidence[k]>=0));
  check(evidence.httpAdditionalChargeZeroVerified&&evidence.noOverageVerified||provider==='gemini'&&evidence.httpAdditionalChargeZeroVerified===false
    &&policy.profile==='gemini-3.5-flash-lite-standard-usd-0.30-0.03-2.50-v1'&&policy.callChargedMicrousd>=335053&&policy.callCostMicrousd>=policy.callChargedMicrousd&&policy.limits.chargedMicrousd>=policy.callChargedMicrousd&&policy.controlChargedMicrousd===0);
  check(provider!=='apify'||evidence.actorHardCapVerified&&evidence.actorNoOverageVerified);
  check(provider!=='naver-local'||(()=>{const local=JSON.parse(captured.credential);exact(local,['clientId','clientSecret']);return Object.values(local).every(v=>typeof v==='string'&&v.length>0);})());
  // The reviewed binding/record supplies current account, credit and tariff evidence; this is not a console lookup.
  return Object.fromEntries(identityFields.map(key=>[key,evidence[key]]));
}

// One reviewed offer Worker owns one preparation; never retain an access token across READY.
const preparedOffers=new Map();
let preparedPlanModule;
const preparedPlan=()=>preparedPlanModule??=import('./comparison-plan.mjs');
async function offerBinding({jobSeq,row,input,session,targets,arm}){
  const plan=boundPlan(targets),expected=plan.jobs[jobSeq];
  check(Number.isSafeInteger(jobSeq)&&jobSeq>=0&&jobSeq<210&&expected?.armId===arm.id
    &&expected.resultProfile==='NAVER_V1'&&JSON.stringify(row)===JSON.stringify(expected)
    &&Date.parse(input.rightsExpiresAt)>Date.now());
  const selected=plan.arms.some(value=>value.backlogCap===0)
    &&(await preparedPlan()).isPreparedLivePlan(plan);
  check(!plan.arms.some(value=>value.backlogCap===0)||selected);
  if(selected)check(session===targets.sessionPaths[row.ownerSlot]
    &&JSON.stringify(arm)===JSON.stringify(plan.arms.find(value=>value.id===arm.id)));
  return{selected,key:`${targets.campaign}:${jobSeq}`,digest:bindingDigest({jobSeq,row,input,session,arm,
    runtime:runtimeBindingDigest(targets,targets.sessionPaths)})};
}
export async function prepareOfferJob(args){
  const {input,session,targets,arm,signal}=args,binding=await offerBinding(args);
  check(binding.selected&&preparedOffers.size===0&&!signal?.aborted);selectedTarget(targets,arm);
  await withAccessToken(session,`http://127.0.0.1:${targets.apiPort}`,signal,async(_token,identity)=>{
    check(identity.ownerId===targets.owners[args.row.ownerSlot]&&!signal?.aborted
      &&Date.parse(input.rightsExpiresAt)>Date.now());
    preparedOffers.set(binding.key,{digest:binding.digest,ownerId:identity.ownerId,sessionId:identity.sessionId});
  },{preparedIdentity:{ownerId:targets.owners[args.row.ownerSlot],sessionId:readPrivate(session).sessionId}});
}
function admissionProblem(response,codes){const b=response?.body;return b&&Object.keys(b).sort().join(',')==='code,retryable,status,title,type'&&b.type==='https://pinpop.example/problems/extraction-job'&&b.title==='Extraction job request failed'&&b.status===response.status&&codes[b.code]?.[0]===response.status&&codes[b.code]?.[1]===b.retryable;}
export async function offerJob({jobSeq,row,input,session,targets,arm,signal,beforeSend}){
  const binding=await offerBinding({jobSeq,row,input,session,targets,arm}),prepared=preparedOffers.get(binding.key);
  if(binding.selected){preparedOffers.delete(binding.key);check(prepared?.digest===binding.digest);}
  const selected=selectedTarget(targets,arm),origin=`http://127.0.0.1:${targets.apiPort}`;
  const stillAllowed=identity=>{if(binding.selected){check(!signal?.aborted&&Date.parse(input.rightsExpiresAt)>Date.now());auth.assertSessionIdentity(session,identity);}};
  return withAccessToken(session,origin,signal,async(token,identity)=>{
    check(identity.ownerId===targets.owners[row.ownerSlot]);
    const body={url:input.url,clientRequestId:clientRequestId(targets.campaign,jobSeq),deviceRegistrationId:null};
    stillAllowed(identity);
    if(!await beforeSend())return{status:0,correlation:null,typedRejection:false};
    stillAllowed(identity);
    const response=await apiRequest(origin,'/api/v3/extraction-jobs',{method:'POST',token,body,signal,contract:'neutral-v2'});
    if(response.status===202){const b=response.body;check(b?.schemaVersion==='extraction-job.v2'&&b.profile==='NAVER_V1'&&b.dataEpoch===selected.epoch&&/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(b.jobId));
      publishProgress({targets,arm,jobSeq,event:'ACCEPTED'});return{status:202,correlation:b.jobId,typedRejection:false};}
    check(admissionProblem(response,{REQUEST_INVALID:[400,false],IDEMPOTENCY_CONFLICT:[409,false],RATE_LIMITED:[429,true]}));
    publishProgress({targets,arm,jobSeq,event:'REJECTED'});return{status:response.status,correlation:null,typedRejection:true};
  },binding.selected?{preparedIdentity:prepared}:{});
}

export async function readResult(args){return (await import('./comparison-loader.mjs')).readResult(args);}

/** Opt-in fixture regression, never a core callback or an operator paid entrypoint. */
export async function quotaCarryFixture(targets){
  check(targets.capacityScope==='w5_synthetic');const plan=boundPlan(targets);check(plan.arms.length===2);
  const first=plan.arms[0],second=plan.arms[1],selected=selectedTarget(targets,first);
  const comparison={budgetCaps:targets.budgetCaps,fixtureSha256:'a'.repeat(64)};
  await new Promise((resolve,reject)=>{const body=JSON.stringify({durable:true,auto_delete:false,arguments:{}});
    const req=request({hostname:'127.0.0.1',port:selected.rabbit.managementPort,method:'PUT',
      path:`/api/queues/${encodeURIComponent(selected.rabbit.vhost)}/pinpop.extraction.jobs.v1.ready`,
      headers:{Authorization:`Basic ${Buffer.from(`${selected.rabbit.username}:${selected.rabbit.password}`).toString('base64')}`,
        'Content-Type':'application/json','Content-Length':Buffer.byteLength(body)}},res=>{res.resume();res.on('end',()=>{try{check([201,204].includes(res.statusCode));resolve();}catch(e){reject(e);}});});req.on('error',reject);req.setTimeout(2000,()=>req.destroy());req.end(body);
  });
  const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),15000),signal=controller.signal;
  try{
    let ready=false;for(let attempt=0;attempt<50;attempt++){try{const counts=await rabbitCounts(selected,signal);if(counts.ready===0&&counts.unacked===0){ready=true;break;}}catch{}await new Promise(r=>setTimeout(r,100));}check(ready);
    await prepareArm({comparison,arm:first,previousArm:null,previousWindows:null,targets,signal});
    // Only this provider-free owned fixture seeds a real prior UTC window. No clock replacement.
    // The initial current row has zero usage; move it to the prior hour before any reservations.
    const initial=await snapshot(targets,selected,signal);
    check(initial.windows.length===1&&initial.windows[0].utcHour===initial.utcHour&&Object.values(initial.windows[0].used).every(n=>n===0));
    await sql(targets,selected,`UPDATE pinpop.paid_extraction_budget_windows SET window_started_at=window_started_at-interval '1 hour',apify_used=95,gemini_used=95,naver_local_used=2850,tavily_basic_credit_used=950,created_at=created_at-interval '1 hour',updated_at=updated_at-interval '1 hour';`,signal,{readonly:false});
    const priorOnly=await snapshot(targets,selected,signal);
    check(priorOnly.windows.length===1&&priorOnly.windows[0].utcHour===priorOnly.utcHour-1&&priorOnly.windows[0].used.apify===95);
    // Bind actual seeded SQL state as the fixture's prior observation, then call the original adapter.
    atomicPrivate(targets.quotaCheckpoint,{version:3,campaign:targets.campaign,armId:first.id,windows:priorOnly.windows});
    const rollover=await readQuota({targets,arm:first,signal});
    check(rollover.windows.length===2&&rollover.windows[1].utcHour===rollover.utcHour&&Object.values(rollover.windows[1].used).every(n=>n===0));
    assertSameBudgetWindows([rollover.windows[0]],priorOnly.windows);
    assertSameBudgetCaps(rollover.windows[1].caps,priorOnly.windows[0].caps);
    await sql(targets,selected,`UPDATE pinpop.paid_extraction_budget_windows SET apify_used=95,gemini_used=95,naver_local_used=2850,tavily_basic_credit_used=950,updated_at=clock_timestamp() WHERE window_started_at=to_timestamp(${rollover.utcHour}*3600);`,signal,{readonly:false});
    const before=await readQuota({targets,arm:first,signal});check(before.windows.length===2&&before.windows.at(-1).used.apify===95);
    const expectRejected=async action=>{let rejected=false;try{await action();}catch{rejected=true;}check(rejected);};
    // A concurrent reader must not steal or clear another reader's original lock.
    const lock=targets.quotaCheckpoint+'.lock';writeFileSync(lock,'fixture-owned-reader',{mode:0o600,flag:'wx'});
    try{await expectRejected(()=>readQuota({targets,arm:first,signal}));check(readFileSync(lock,'utf8')==='fixture-owned-reader');}
    finally{unlinkSync(lock);}
    assertSameBudgetWindows((await readQuota({targets,arm:first,signal})).windows,before.windows);
    // Mutate only this owned, provider-free fixture; each real SQL mutation has an exact inverse.
    // In a live campaign none of these operations is an allowed recovery/reset.
    const currentHour=before.utcHour;
    const restore=async windows=>{
      const data=JSON.stringify(windows);check(!data.includes('$w5$'));
      const columns=Object.values(meters).flatMap(col=>[col+'_cap',col+'_used']);
      const values=Object.entries(meters).flatMap(([key])=>[`(caps->>'${key}')::integer`,`(used->>'${key}')::integer`]);
      await sql(targets,selected,`INSERT INTO pinpop.paid_extraction_budget_windows(window_started_at,${columns.join(',')},created_at,updated_at)
        SELECT to_timestamp("utcHour"*3600),${values.join(',')},"createdAt"::timestamptz,"updatedAt"::timestamptz
        FROM jsonb_to_recordset($w5$${data}$w5$::jsonb) AS w("utcHour" bigint,caps jsonb,used jsonb,"createdAt" text,"updatedAt" text);`,signal,{readonly:false});
    };
    const mutation=async statement=>{
      await sql(targets,selected,statement,signal,{readonly:false});
      try{await expectRejected(()=>readQuota({targets,arm:first,signal}));}
      finally{
        await sql(targets,selected,`DELETE FROM pinpop.paid_extraction_budget_windows WHERE window_started_at=to_timestamp(${currentHour}*3600);`,signal,{readonly:false});
        await restore(before.windows.filter(w=>w.utcHour===currentHour));
      }
      assertSameBudgetWindows((await readQuota({targets,arm:first,signal})).windows,before.windows);
    };
    await mutation(`DELETE FROM pinpop.paid_extraction_budget_windows WHERE window_started_at=to_timestamp(${currentHour}*3600);`);
    await mutation(`UPDATE pinpop.paid_extraction_budget_windows SET apify_used=94 WHERE window_started_at=to_timestamp(${currentHour}*3600);`);
    await mutation(`UPDATE pinpop.paid_extraction_budget_windows SET naver_local_cap=3001 WHERE window_started_at=to_timestamp(${currentHour}*3600);`);
    const after=await prepareArm({comparison,arm:second,previousArm:first,previousWindows:before.windows,targets,signal});
    assertBudgetCarry(before.windows,after.windows);
    // This read succeeds with neither application JVM running, matching real closeArm ordering.
    const stopped=await readQuota({targets,arm:second,signal});check(stopped.windows.at(-1).used.apify===95);
    return {version:3,kind:'owned-actual-quota-carry',windows:stopped.windows,cap:100,usedBefore:95,remaining:5,applicationJvms:0,providerCalls:0,utcRollover:{priorWindowCount:1,priorUsage:95,priorCapUsedAndTimestampsPreserved:true,currentHour:rollover.utcHour,currentUsageZero:true,sameCaps:true,originalAdapter:true},negativeCases:{concurrentCheckpointLock:'rejected-preserved-lock',knownMissingWindow:'rejected-no-reseed',lowerUsage:'rejected',capDrift:'rejected',exactRestoreAfterEach:true}};
  }finally{clearTimeout(timer);}
}

/** Content-free actual state, only for the owned synthetic fault driver. No mutation. */
export async function readSyntheticFaultSnapshot({targets,arm,signal,unused=false}){
  check(targets.capacityScope==='w5_synthetic'&&typeof unused==='boolean');const selected=selectedTarget(targets,arm);
  const state=JSON.parse(await sql(targets,selected,`BEGIN READ ONLY; SELECT json_build_object(
    'jobsByStatus',(SELECT coalesce(json_object_agg(status,n),'{}'::json) FROM(SELECT coalesce(status,'TOMBSTONE') status,count(*) n FROM pinpop.extraction_jobs GROUP BY status)s),
    'sessions',(SELECT count(*) FROM pinpop.auth_sessions),
    'claimed',(SELECT count(*) FROM pinpop.extraction_jobs WHERE processing_fence>0),
    'leases',(SELECT count(*) FROM pinpop.extraction_jobs WHERE lease_token IS NOT NULL),
    'permitsByState',(SELECT coalesce(json_object_agg(state,n),'{}'::json)FROM(SELECT state,count(*) n FROM pinpop.apify_run_permits GROUP BY state)s),
    'demands',(SELECT count(*) FROM pinpop.apify_run_start_demands),
    'flightsByState',(SELECT coalesce(json_object_agg(state,n),'{}'::json)FROM(SELECT state,count(*) n FROM pinpop.source_context_cache_flights GROUP BY state)s),
    'runtimeConnections',(SELECT count(*) FROM pg_catalog.pg_stat_activity WHERE datname=current_database() AND usename='pinpop_auth_runtime'),
    'idleInTransaction',(SELECT count(*) FROM pg_catalog.pg_stat_activity WHERE datname=current_database() AND usename='pinpop_auth_runtime' AND state IN('idle in transaction','idle in transaction (aborted)'))); COMMIT;`,signal));
  if(unused)check(state.sessions===0&&state.claimed===0&&state.demands===0&&state.runtimeConnections===0&&Object.keys(state.jobsByStatus).length===0&&Object.keys(state.permitsByState).length===0&&Object.keys(state.flightsByState).length===0);
  const rabbit=await rabbitCounts(selected,signal,{unused});return{armId:arm.id,...state,rabbit};
}
