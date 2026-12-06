import { execFile } from 'node:child_process';
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import { closeSync, constants, existsSync, fstatSync, fsyncSync, linkSync, lstatSync, openSync, readFileSync, realpathSync, renameSync, unlinkSync, writeFileSync } from 'node:fs';
import { request } from 'node:http';
import { connect } from 'node:net';
import { basename, dirname, isAbsolute, join } from 'node:path';
import { promisify } from 'node:util';
class BoundedApiGetTimeout extends Error { }
// The supervisor loads a fresh Git-verified module for every callback. Keep the
// frequent HTTP and observation paths in this single blob, without bypassing
// candidate verification or increasing the supervisor's one-second send bound.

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
  async function apiRequest(origin, path, { method = 'GET', token, body, signal, timeoutMs = 5000 } = {}) {
    check(path.startsWith('/api/') && !path.includes('://') && !path.startsWith('//'));
    const url = new URL(path, apiOrigin(origin));
    const data = body === undefined ? undefined : Buffer.from(JSON.stringify(body));
    return new Promise((resolve, reject) => {
      const headers = { Accept: 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}),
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
  async function withAccessToken(path, origin, signal, use, { now = Date.now } = {}) {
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
        state = { ...state, accessToken: next.accessToken, accessExpiresAt: next.accessExpiresAt,
          refreshToken: next.refreshToken, refreshIdleExpiresAt: next.refreshIdleExpiresAt, refreshInFlight: false };
        replaceState(path, state);
      }
      check(!signal?.aborted);
      captured = { token: state.accessToken, ownerId: state.ownerId, sessionId: state.sessionId };
    } finally {
      if (descriptor !== undefined) { closeSync(descriptor); unlinkSync(lock); }
    }
    // Serialize token rotation only. A slow result/proof read must not hold the
    // next independent offer for the same owner behind its HTTP response.
    check(!signal?.aborted);
    return await use(captured.token, { ownerId: captured.ownerId, sessionId: captured.sessionId });
  }
  return { privateBinding, apiOrigin, apiRequest, withAccessToken };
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
        || !Number.isSafeInteger(sequence) || sequence < 0 || sequence >= 500) throw new Error('invalid pilot row binding');
    const bytes = createHash('sha256').update(`pinpop-w1-client-request-v1:${campaign}:${sequence}`).digest().subarray(0, 16);
    bytes[6] = (bytes[6] & 0x0f) | 0x40; bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = bytes.toString('hex');
    return `${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`;
  }
  return { bindingDigest, clientRequestId };
})();
export const { bindingDigest, clientRequestId } = identity;

// Proof callbacks share one verified module to keep request preparation bounded.
const proof = (() => {
  const requireValue = value => { if (!value) throw new Error('pilot HTTP proof binding unconfirmed'); };
  function proofDigest({ campaign, jobSeq, profile, owner, job, proof, candidate }) {
    const hash = createHash('sha256');
    for (const value of ['pinpop-w1-result-proof-v1', campaign, String(jobSeq), profile, owner, job, proof, candidate]) {
      requireValue(value === null || typeof value === 'string');
      const data = value === null ? null : Buffer.from(value, 'utf8'), length = Buffer.alloc(4);
      length.writeInt32BE(data === null ? -1 : data.length); hash.update(length); if (data) hash.update(data);
    }
    return hash.digest('hex');
  }

  // Values passed here come from the actual authenticated HTTP body and session,
  // not from the file. Java publishes the verdict before returning that same body.
  // The parent still independently requires the matching private JOB_END event.
  function confirmHttpProof(directory, observed) {
    requireValue(Number.isSafeInteger(observed.jobSeq) && observed.jobSeq >= 0 && observed.jobSeq < 500
      && ['LEGACY_V1', 'QUALITY_V2'].includes(observed.profile) && typeof observed.eligible === 'boolean');
    const path = privateBinding(join(directory, `proof-${observed.jobSeq}.json`));
    const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW);
    try {
      const stat = fstatSync(fd);
      requireValue(stat.isFile() && stat.uid === process.getuid() && !(stat.mode & 0o077) && stat.size > 0 && stat.size <= 2048);
      const value = JSON.parse(readFileSync(fd, 'utf8'));
      requireValue(Object.keys(value).sort().join(',') === ['version', 'campaign', 'jobSeq', 'profile', 'eligible', 'proof', 'digest'].sort().join(',')
        && value.version === 1 && value.campaign === observed.campaign && value.jobSeq === observed.jobSeq
        && value.profile === observed.profile && value.eligible === observed.eligible
        && ['valid', 'proof-failed', 'not-eligible'].includes(value.proof)
        && (value.eligible ? value.proof !== 'not-eligible' : value.proof === 'not-eligible')
        && /^[0-9a-f]{64}$/.test(value.digest));
      requireValue(timingSafeEqual(Buffer.from(value.digest, 'hex'), Buffer.from(proofDigest(observed), 'hex')));
      return { proof: value.proof, eligible: value.eligible };
    } catch { throw new Error('pilot HTTP proof binding unconfirmed'); }
    finally { closeSync(fd); }
  }
  return { proofDigest, confirmHttpProof };
})();
export const { proofDigest, confirmHttpProof } = proof;

// Loader callbacks share one verified module to keep request preparation bounded.
const loader = (() => {
  const plan = JSON.parse(readFileSync(new URL('./live-plan.json', import.meta.url), 'utf8'));
  const check = value => { if (!value) throw new Error('pilot HTTP loader binding unconfirmed'); };
  const uuid = value => typeof value === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(value);
  const prefix = row => `/api/${row.resultProfile === 'QUALITY_V2' ? 'v2' : 'v1'}/extraction-jobs`;
  function boundRow(jobSeq, targets) {
    check(Number.isSafeInteger(jobSeq) && jobSeq >= 0 && jobSeq < 500
      && Number.isSafeInteger(targets.apiPort) && targets.apiPort > 1024 && targets.apiPort <= 65535
      && typeof targets.campaign === 'string' && Array.isArray(targets.owners) && targets.owners.length === 12);
    return plan.jobs[jobSeq];
  }

  function problem(response, codes) {
    const value = response.body;
    return value && Object.keys(value).sort().join(',') === 'code,retryable,status,title,type'
      && value.type === 'https://pinpop.example/problems/extraction-job'
      && value.title === 'Extraction job request failed' && value.status === response.status
      && codes[value.code]?.[0] === response.status && codes[value.code][1] === value.retryable;
  }

  function httpEvidence(targets, jobSeq, row, stage, response) {
    const known = { REQUEST_INVALID: [400, false], IDEMPOTENCY_CONFLICT: [409, false], RATE_LIMITED: [429, true],
      RESULT_NOT_READY: [409, false], RESULT_PROFILE_UNSUPPORTED: [409, false], RESULT_FAILED: [409, false],
      RESULT_EMPTY: [409, false], RESULT_PROJECTION_INVALID: [409, false], RESULT_EXPIRED: [410, false],
      NOT_FOUND: [404, false], FEATURE_UNAVAILABLE: [503, true], INTERNAL_RETRYABLE: [503, true] };
    const code = response === null ? 'TRANSPORT_UNCONFIRMED'
      : problem(response, known) ? response.body.code : [200, 202].includes(response.status) ? 'NONE' : 'UNRECOGNIZED';
    const temporary = join(targets.proofDirectory, `.http-${randomUUID()}.json`);
    const fd = openSync(temporary, constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | constants.O_NOFOLLOW, 0o600);
    try {
      writeFileSync(fd, JSON.stringify({ version: 1, campaign: targets.campaign, jobSeq,
        profile: row.resultProfile, stage, status: response?.status ?? null, code })); fsyncSync(fd);
      linkSync(temporary, join(targets.proofDirectory, `http-${stage}-${jobSeq}.json`));
    } finally { closeSync(fd); unlinkSync(temporary); }
  }
  async function exchange(targets, jobSeq, row, stage, origin, path, options) {
    let response;
    try { response = await apiRequest(origin, path, options); }
    catch (error) { httpEvidence(targets, jobSeq, row, stage, null); throw error; }
    httpEvidence(targets, jobSeq, row, stage, response); return response;
  }

  // Native refresh completes before the supervisor's single-use send grant.
  // There is no blind POST retry or local adjustment to the arrival schedule.
  async function offerJob({ jobSeq, row, input, session, targets, signal, beforeSend }) {
    const expected = boundRow(jobSeq, targets);
    check(JSON.stringify(row) === JSON.stringify(expected) && typeof beforeSend === 'function'
      && typeof input.url === 'string' && Date.parse(input.rightsExpiresAt) > Date.now());
    const origin = `http://127.0.0.1:${targets.apiPort}`;
    return withAccessToken(session, origin, signal, async (token, identity) => {
      check(identity.ownerId === targets.owners[row.ownerSlot]);
      // Prepare/validate the entire request before asking for admission.
      const path = prefix(row), body = { url: input.url,
        clientRequestId: clientRequestId(targets.campaign, jobSeq), deviceRegistrationId: null };
      if (!await beforeSend()) return { status: 0, correlation: null, typedRejection: false };
      const response = await exchange(targets, jobSeq, row, 'admission', origin, path, { method: 'POST', token, body, signal });
      if (response.status === 202) {
        check(response.body?.schemaVersion === 'extraction-job.v1' && uuid(response.body.jobId));
        return { status: 202, correlation: response.body.jobId, typedRejection: false };
      }
      check(problem(response, { REQUEST_INVALID: [400, false], IDEMPOTENCY_CONFLICT: [409, false], RATE_LIMITED: [429, true] }));
      return { status: response.status, correlation: null, typedRejection: true };
    });
  }

  // The real owner-facing Job and result endpoints are read only after the
  // supervisor observes the independent durable terminal event.
  async function readResult({ jobSeq, correlation, session, targets, signal }) {
    const row = boundRow(jobSeq, targets); check(uuid(correlation));
    const origin = `http://127.0.0.1:${targets.apiPort}`;
    return withAccessToken(session, origin, signal, async (token, identity) => {
      check(identity.ownerId === targets.owners[row.ownerSlot]);
      const boundedGet = async (stage, path) => {
        let observed;
        try { observed = await exchange(targets, jobSeq, row, stage, origin, path, { token, signal }); }
        catch (error) {
          if (error instanceof BoundedApiGetTimeout && !signal?.aborted) return null;
          throw error;
        }
        // Only the real endpoint's exact retryable problem contract is a
        // settled per-row read failure. An arbitrary 5xx JSON body could be an
        // auth, identity or schema mismatch and must stop the campaign.
        if (problem(observed, { FEATURE_UNAVAILABLE: [503, true], INTERNAL_RETRYABLE: [503, true] })) return null;
        return observed;
      };
      const current = await boundedGet('job', `/api/v1/extraction-jobs/${correlation}`);
      if (current === null) return { failure: 'RESULT_READ_FAILED' };
      check(current.status === 200 && current.body?.schemaVersion === 'extraction-job.v1'
        && current.body.jobId === correlation && ['READY', 'NO_CANDIDATE', 'FAILED', 'EXPIRED'].includes(current.body.status));
      const eligible = current.body.status === 'READY' && Number.isSafeInteger(current.body.candidateCount)
        && current.body.candidateCount > 0 && current.body.candidateCount <= 50
        && Number.isFinite(Date.parse(current.body.completedAt)) && Date.parse(current.body.expiresAt) > Date.now();
      const response = await boundedGet('result', `${prefix(row)}/${correlation}/result`);
      if (response === null) return { failure: 'RESULT_READ_FAILED' };
      let proof = null, candidate = null;
      if (response.status === 200) {
        let result = response.body;
        if (row.resultProfile === 'QUALITY_V2') {
          check(result?.schemaVersion === 'extraction-job-selection.v2' && result.profile === 'QUALITY_V2'); result = result.result;
        }
        check(result?.schemaVersion === `extraction-job-selection.${row.resultProfile === 'QUALITY_V2' ? 'v2' : 'v1'}`
          && result.jobId === correlation && Array.isArray(result.places));
        const candidates = result.places.flatMap(place => {
          const values = row.resultProfile === 'QUALITY_V2' ? place.lookup?.candidates : place.candidates;
          check(Array.isArray(values));
          return values.map(item => {
            check(item && typeof item.candidateId === 'string');
            if (row.resultProfile !== 'QUALITY_V2') return item.candidateId;
            // QUALITY lookup IDs are not the inventory proof's selection IDs.
            check(typeof place.placeContextId === 'string' && place.placeContextId.length > 0
              && item.provider === 'KAKAO' && typeof item.providerPlaceId === 'string' && item.providerPlaceId.length > 0);
            return `${place.placeContextId}:kakao:${item.providerPlaceId}`;
          });
        });
        check(result.saveProof === null || typeof result.saveProof === 'string');
        proof = result.saveProof; candidate = candidates[0] ?? null;
      } else check(problem(response, { RESULT_FAILED: [409, false], RESULT_EMPTY: [409, false],
        RESULT_PROJECTION_INVALID: [409, false], RESULT_EXPIRED: [410, false] }));
      return confirmHttpProof(targets.proofDirectory, { campaign: targets.campaign, jobSeq, profile: row.resultProfile,
        owner: identity.ownerId, job: correlation, eligible, proof, candidate });
    });
  }
  return { offerJob, readResult };
})();
export const { offerJob, readResult } = loader;

// Observations callbacks share one verified module to keep request preparation bounded.
const observations = (() => {
  const execute = promisify(execFile), pause = ms => new Promise(resolve => setTimeout(resolve, ms));
  const check = value => { if (!value) throw new Error('pilot resource observation unconfirmed'); };
  const exact = (value, fields) => check(value && typeof value === 'object'
    && Object.keys(value).sort().join(',') === fields.sort().join(','));
  const finite = value => typeof value === 'number' && Number.isFinite(value) && value >= 0;
  function read(path) {
    privateBinding(path); const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW);
    try { check(fstatSync(fd).size <= 8192); return JSON.parse(readFileSync(fd, 'utf8')); } finally { closeSync(fd); }
  }
  function freshness(value) {
    check(Number.isSafeInteger(value) && value <= Date.now() + 1000 && Date.now() - value < 4000);
  }

  // Core enforces the outer absolute deadline by terminating its callback Worker;
  // it passes signal but no deadlineNs. Keep a shorter local bound for our I/O.
  async function readQuota({ targets, signal, deadlineNs = process.hrtime.bigint() + 4_500_000_000n }) {
    const nonce = randomUUID(), path = join(targets.proofDirectory, 'quota-request.json');
    const response = join(targets.proofDirectory, `quota-response-${nonce}.json`);
    // This read-only request uses a fresh nonce. The actual API pool performs one
    // current DB-clock query after receiving it; cached samples cannot admit a block.
    const expiry = Date.now() + Math.min(4500, Number(deadlineNs - process.hrtime.bigint()) / 1e6);
    check(!signal?.aborted && expiry > Date.now());
    const directory = lstatSync(targets.proofDirectory);
    check(realpathSync(targets.proofDirectory) === targets.proofDirectory && directory.isDirectory()
      && directory.uid === process.getuid() && !(directory.mode & 0o077));
    const temporary = join(targets.proofDirectory, `.quota-${nonce}.json`);
    const fd = openSync(temporary, constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | constants.O_NOFOLLOW, 0o600);
    try {
      writeFileSync(fd, JSON.stringify({ version: 1, campaign: targets.campaign, nonce, expiresAt: Math.floor(expiry) }));
      fsyncSync(fd); linkSync(temporary, path);
    } finally { closeSync(fd); unlinkSync(temporary); }
    // A killed callback may leave this marker. Preparation must reconcile it;
    // another callback never steals an in-flight observation request.
    try {
      while (!existsSync(response)) {
        check(!signal?.aborted && process.hrtime.bigint() < deadlineNs && Date.now() < expiry); await pause(10);
      }
      check(!signal?.aborted && process.hrtime.bigint() < deadlineNs && Date.now() < expiry);
      const result = read(response); exact(result, ['version', 'campaign', 'nonce', 'quota', 'observedAt']);
      check(result.version === 1 && result.campaign === targets.campaign && result.nonce === nonce); freshness(result.observedAt);
      exact(result.quota, ['utcHour', 'apify', 'gemini', 'kakao']);
      check(Number.isSafeInteger(result.quota.utcHour) && result.quota.utcHour === Math.floor(Date.now() / 3600000)
        && ['apify', 'gemini', 'kakao'].every(key => Number.isSafeInteger(result.quota[key]) && result.quota[key] >= 0));
      check(!signal?.aborted && process.hrtime.bigint() < deadlineNs && Date.now() < expiry);
      return result.quota;
    } finally { unlinkSync(path); if (existsSync(response)) unlinkSync(response); }
  }

  async function processObservation(targets, role, signal) {
    const sample = read(join(targets.proofDirectory, `observation-${role}.json`));
    exact(sample, ['version', 'campaign', 'role', 'pid', 'startedAt', 'metrics', 'observedAt']);
    check(sample.version === 1 && sample.campaign === targets.campaign && sample.role === role
      && Number.isSafeInteger(sample.pid) && sample.pid > 0 && Number.isSafeInteger(sample.startedAt)); freshness(sample.observedAt);
    exact(sample.metrics, ['cpuMillis', 'heapUsedBytes', 'gcPauseMillis', 'dbPoolWaitMillis']);
    check(Object.values(sample.metrics).every(finite));
    // /bin/ps must also be listed/hash-bound in the reviewed runtime artifacts.
    const { stdout } = await execute('/bin/ps', ['-p', String(sample.pid), '-o', 'uid=', '-o', 'rss=', '-o', 'lstart='], {
      signal, timeout: 1000, maxBuffer: 2048, env: { PATH: '/usr/bin:/bin', LC_ALL: 'C', TZ: 'UTC' } });
    const match = stdout.trim().match(/^(\d+)\s+(\d+)\s+([A-Za-z]{3}\s+[A-Za-z]{3}\s+\d+\s+\d{2}:\d{2}:\d{2}\s+\d{4})$/);
    check(match && Number(match[1]) === process.getuid() && Number.isSafeInteger(Number(match[2])) && Number(match[2]) > 0
      && Math.abs(Date.parse(`${match[3]} UTC`) - sample.startedAt) < 1500);
    freshness(sample.observedAt);
    return { observedAt: sample.observedAt, metrics: { ...sample.metrics, rssBytes: Number(match[2]) * 1024 } };
  }

  async function rabbitObservation(targets, signal) {
    const rabbit = targets.rabbit;
    check(Number.isSafeInteger(rabbit.managementPort) && rabbit.managementPort > 1024 && rabbit.managementPort <= 65535
      && rabbit.vhost === '/' && typeof rabbit.username === 'string' && typeof rabbit.password === 'string');
    const result = await new Promise((resolve, reject) => {
      const req = request({ hostname: '127.0.0.1', port: rabbit.managementPort, method: 'GET',
        path: '/api/queues/%2F/pinpop.extraction.jobs.v1.ready?columns=name,vhost,messages_ready,messages_unacknowledged',
        headers: { Authorization: `Basic ${Buffer.from(`${rabbit.username}:${rabbit.password}`).toString('base64')}`, Accept: 'application/json' }, signal }, response => {
        let bytes = 0; const chunks = [];
        response.on('data', chunk => { bytes += chunk.length; if (bytes > 8192) fail(); else chunks.push(chunk); });
        response.on('error', fail); response.on('aborted', fail);
        response.on('end', () => {
          clearTimeout(timer);
          try { check(response.statusCode === 200); resolve(JSON.parse(Buffer.concat(chunks).toString('utf8'))); }
          catch { reject(new Error('pilot Rabbit observation unconfirmed')); }
        });
      });
      const fail = () => { clearTimeout(timer); req.destroy(); reject(new Error('pilot Rabbit observation unconfirmed')); };
      const timer = setTimeout(fail, 2000); req.on('error', fail); req.end();
    });
    check(result.name === 'pinpop.extraction.jobs.v1.ready' && result.vhost === '/'
      && Number.isSafeInteger(result.messages_ready) && result.messages_ready >= 0
      && Number.isSafeInteger(result.messages_unacknowledged) && result.messages_unacknowledged >= 0);
    return { ready: result.messages_ready, unacked: result.messages_unacknowledged };
  }

  async function observeResources({ targets, signal, deadlineNs = process.hrtime.bigint() + 4_500_000_000n }) {
    check(!signal?.aborted && typeof deadlineNs === 'bigint' && process.hrtime.bigint() < deadlineNs);
    const [api, worker, rabbit] = await Promise.all([
      processObservation(targets, 'api', signal), processObservation(targets, 'worker', signal), rabbitObservation(targets, signal)]);
    check(!signal?.aborted && process.hrtime.bigint() < deadlineNs);
    freshness(api.observedAt); freshness(worker.observedAt);
    return { api: api.metrics, worker: worker.metrics, rabbit };
  }
  return { readQuota, observeResources };
})();
export const { readQuota, observeResources } = observations;

// Targets callbacks use the same verified blob and original I/O bounds.
const targets = (() => {
  const execute = promisify(execFile);
  const check = value => { if (!value) throw new Error('pilot isolated target unconfirmed'); };
  const exact = (value, keys) => check(value && typeof value === 'object' && !Array.isArray(value)
    && Object.keys(value).sort().join(',') === [...keys].sort().join(','));
  const uuid = value => typeof value === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value);
  const port = value => Number.isSafeInteger(value) && value > 1024 && value <= 65535;
  const nonempty = value => typeof value === 'string' && value.length > 0;
  const sha = bytes => createHash('sha256').update(bytes).digest('hex');

  // One digest binds the complete captured runtime configuration, including
  // secrets and the ordered owner/session paths. Rotating token file bytes are
  // excluded. The two identity labels are replaced to avoid self-reference.
  function runtimeBindingDigest(targets, sessions) {
    return bindingDigest({ targets: { ...targets, db: { ...targets.db, identity: 'application' },
      rabbit: { ...targets.rabbit, identity: 'rabbit' } }, sessions });
  }
  function applicationIdentity(targets, sessions, psql) {
    return `pinpop-w1-app:v1:${targets.db.systemIdentifier}:${targets.db.databaseOid}:${bindingDigest(psql)}:${runtimeBindingDigest(targets, sessions)}`;
  }
  function identity(value) {
    const match = typeof value === 'string' && value.match(/^pinpop-w1-app:v1:([1-9][0-9]{9,19}):([1-9][0-9]{0,9}):([0-9a-f]{64}):([0-9a-f]{64})$/);
    check(match && Number(match[2]) <= 4294967295); return match;
  }
  function verifyTargetArtifacts(config) {
    const expected = identity(config.targets.application);
    const psql = config.runtime.artifacts.filter(value => basename(value.path) === 'psql');
    check(psql.length === 1 && bindingDigest(psql[0]) === expected[3]);
  }

  const QUERY = `SELECT json_build_object('systemIdentifier', s.system_identifier::text,
    'databaseOid', d.oid::bigint, 'database', current_database(), 'role', current_user,
    'inRecovery', pg_is_in_recovery(), 'readOnly', current_setting('transaction_read_only'))
    FROM pg_catalog.pg_control_system() s, pg_catalog.pg_database d WHERE d.datname = current_database()`;
  async function postgres(db, executable, signal) {
    // Native libpq and server deadlines also bound the subprocess if the outer
    // callback Worker is terminated before its JavaScript timer can fire.
    const { stdout } = await execute(executable, ['-X', '--no-password', '-Atq', '-v', 'ON_ERROR_STOP=1', '-c', QUERY], {
      signal, timeout: 3500, killSignal: 'SIGKILL', maxBuffer: 4096,
      env: { LANG: 'C', PGHOST: '127.0.0.1', PGPORT: String(db.port), PGDATABASE: db.database, PGUSER: db.role,
        PGPASSWORD: db.password, PGPASSFILE: '/dev/null', PGSSLMODE: 'disable', PGGSSENCMODE: 'disable',
        PGCONNECT_TIMEOUT: '2', PGAPPNAME: 'pinpop-w1-target-probe',
        PGOPTIONS: '-c default_transaction_read_only=on -c statement_timeout=1000 -c lock_timeout=500 -c search_path=pg_catalog' } });
    const result = JSON.parse(stdout); exact(result, ['systemIdentifier', 'databaseOid', 'database', 'role', 'inRecovery', 'readOnly']);
    check(result.systemIdentifier === db.systemIdentifier && result.databaseOid === db.databaseOid
      && result.database === db.database && result.role === db.role && result.inRecovery === false && result.readOnly === 'on');
  }

  function management(rabbit, signal) {
    return new Promise((resolve, reject) => {
      const fail = () => { clearTimeout(timer); req.destroy(); reject(new Error('pilot isolated target unconfirmed')); };
      const req = request({ hostname: '127.0.0.1', port: rabbit.managementPort, path: '/api/overview', method: 'GET',
        headers: { Authorization: `Basic ${Buffer.from(`${rabbit.username}:${rabbit.password}`).toString('base64')}` }, signal }, response => {
        let size = 0; const chunks = [];
        response.on('data', chunk => { size += chunk.length; if (size > 65536) fail(); else chunks.push(chunk); });
        response.on('error', fail); response.on('aborted', fail);
        response.on('end', () => {
          clearTimeout(timer);
          try { check(response.statusCode === 200); resolve(JSON.parse(Buffer.concat(chunks)).cluster_name); } catch { fail(); }
        });
      });
      const timer = setTimeout(fail, 1500); req.on('error', fail); req.end();
    });
  }

  // RabbitMQ 4.1.4 exposes cluster_name in connection.start before authentication.
  // Send only the protocol header; never start-ok, declare a queue or consume.
  function amqpCluster(rabbit, signal) {
    return new Promise((resolve, reject) => {
      let bytes = Buffer.alloc(0), settled = false;
      const finish = (value, failed = false) => {
        if (settled) return; settled = true; clearTimeout(timer); socket.destroy();
        failed ? reject(new Error('pilot isolated target unconfirmed')) : resolve(value);
      };
      const socket = connect({ host: '127.0.0.1', port: rabbit.port, signal }, () => socket.write(Buffer.from([65,77,81,80,0,0,9,1])));
      const timer = setTimeout(() => finish(null, true), 1500);
      socket.on('error', () => finish(null, true)); socket.on('end', () => finish(null, true));
      socket.on('data', chunk => {
        try {
          bytes = Buffer.concat([bytes, chunk]); check(bytes.length <= 16384);
          if (bytes.length < 7) return;
          const length = bytes.readUInt32BE(3); check(bytes[0] === 1 && bytes.readUInt16BE(1) === 0 && length >= 10 && length <= 16376);
          if (bytes.length < length + 8) return;
          check(bytes.length === length + 8 && bytes[length + 7] === 0xce
            && bytes.readUInt16BE(7) === 10 && bytes.readUInt16BE(9) === 10 && bytes[11] === 0 && bytes[12] === 9);
          const end = 17 + bytes.readUInt32BE(13); check(end <= length + 7);
          const fields = table(bytes.subarray(17, end)); check(nonempty(fields.cluster_name));
          let cursor = end;
          for (let field = 0; field < 2; field++) {
            check(cursor + 4 <= length + 7); const size = bytes.readUInt32BE(cursor); cursor += 4;
            check(size > 0 && size <= 1024 && cursor + size <= length + 7
              && /^[A-Za-z0-9_ -]+$/.test(bytes.subarray(cursor, cursor + size).toString('utf8')));
            cursor += size;
          }
          check(cursor === length + 7); finish(fields.cluster_name);
        } catch { finish(null, true); }
      });
    });
  }
  function table(bytes, depth = 0) {
    check(depth < 4); let offset = 0; const fields = Object.create(null);
    while (offset < bytes.length) {
      const size = bytes[offset++]; check(size > 0 && offset + size + 1 <= bytes.length);
      const key = bytes.subarray(offset, offset + size).toString('utf8'); offset += size;
      check(/^[A-Za-z_][A-Za-z0-9_.-]*$/.test(key) && !Object.hasOwn(fields, key));
      const type = String.fromCharCode(bytes[offset++]);
      if (type === 'S' || type === 'F') {
        check(offset + 4 <= bytes.length); const length = bytes.readUInt32BE(offset); offset += 4;
        check(offset + length <= bytes.length); const value = bytes.subarray(offset, offset + length); offset += length;
        fields[key] = type === 'S' ? value.toString('utf8') : table(value, depth + 1);
      } else if (type === 't') { check(offset < bytes.length && bytes[offset] <= 1); fields[key] = bytes[offset++] === 1; }
      else throw new Error('pilot isolated target unconfirmed');
    }
    return fields;
  }

  async function verifyTargets({ credentials, targets, signal }) {
    const started = performance.now();
    try {
      check(!signal?.aborted); const expected = identity(targets.application), runtime = credentials.targets;
      exact(runtime, ['version', 'campaign', 'owners', 'proofDirectory', 'apiPort', 'workerPort', 'db', 'rabbit', 'secrets', 'providerSettings']);
      exact(runtime.db, ['port', 'database', 'role', 'password', 'identity', 'systemIdentifier', 'databaseOid']);
      exact(runtime.rabbit, ['port', 'managementPort', 'vhost', 'username', 'password', 'identity']);
      exact(credentials.targetProbe, ['psql']); const psql = credentials.targetProbe.psql; exact(psql, ['path', 'sha256']);
      const db = runtime.db, rabbit = runtime.rabbit;
      check(runtime.version === 1 && uuid(runtime.campaign) && runtime.owners.length === 12 && runtime.owners.every(uuid)
        && new Set(runtime.owners).size === 12 && credentials.sessions.length === 12
        && credentials.sessions.every(nonempty) && new Set(credentials.sessions).size === 12
        && [runtime.apiPort, runtime.workerPort, db.port, rabbit.port, rabbit.managementPort].every(port)
        && new Set([runtime.apiPort, runtime.workerPort, db.port, rabbit.port, rabbit.managementPort]).size === 5
        && db.database === 'pinpop' && db.role === 'pinpop_auth_runtime' && nonempty(db.password)
        && db.systemIdentifier === expected[1] && db.databaseOid === Number(expected[2])
        && db.systemIdentifier !== targets.controlBinding.systemIdentifier && db.identity === targets.application
        && rabbit.vhost === '/' && /^[A-Za-z0-9_-]{1,64}$/.test(rabbit.username) && nonempty(rabbit.password)
        && rabbit.identity === targets.rabbit && /^pinpop-w1-rabbit-[a-z0-9-]{8,64}$/.test(rabbit.identity)
        && bindingDigest(psql) === expected[3] && runtimeBindingDigest(runtime, credentials.sessions) === expected[4]);
      check(isAbsolute(psql.path) && basename(psql.path) === 'psql' && realpathSync(psql.path) === psql.path);
      const binary = lstatSync(psql.path); check(binary.isFile() && !binary.isSymbolicLink() && binary.size <= 134217728
        && sha(readFileSync(psql.path)) === psql.sha256);
      const directory = lstatSync(runtime.proofDirectory);
      check(directory.isDirectory() && directory.uid === process.getuid() && !(directory.mode & 0o077)
        && realpathSync(runtime.proofDirectory) === runtime.proofDirectory);
      credentials.sessions.forEach(privateBinding);
      const [, managementName, amqpName] = await Promise.all([
        postgres(db, psql.path, signal), management(rabbit, signal), amqpCluster(rabbit, signal)]);
      check(managementName === rabbit.identity && amqpName === rabbit.identity && !signal?.aborted && performance.now() - started < 4000);
      return targets;
    } catch { throw new Error('pilot isolated target unconfirmed'); }
  }
  return { runtimeBindingDigest, applicationIdentity, verifyTargetArtifacts, verifyTargets };
})();
export const { runtimeBindingDigest, applicationIdentity, verifyTargetArtifacts, verifyTargets } = targets;

// Preflight callbacks use the same verified blob and original I/O bounds.
const preflight = (() => {
  const check = value => { if (!value) throw new Error('pilot reviewed binding unconfirmed'); };
  const hash = value => createHash('sha256').update(value).digest('hex');
  const exact = (value, fields) => check(value && typeof value === 'object'
    && Object.keys(value).sort().join(',') === [...fields].sort().join(','));
  const finiteCount = value => Number.isSafeInteger(value) && value >= 0;
  const timestamp = value => typeof value === 'string' && /Z$/.test(value) && Number.isFinite(Date.parse(value));

  // Accept only a canonical subset of the production normalizer's grammar.
  // Runtime acquisition reuses the production validator and exact normalized URL.
  // No lookup, public-status assumption, or provider identity I/O happens here.
  function checkInput(input, config) {
    exact(input, ['url', 'rightsReference', 'rightsExpiresAt']);
    check(config.version === 2 && config.runtime.artifacts.some(artifact => artifact.path === '/bin/ps' && /^[0-9a-f]{64}$/.test(artifact.sha256)));
    verifyTargetArtifacts(config);
    const source = typeof input.url === 'string' && input.url.match(/^https:\/\/www\.instagram\.com\/(p|reel|reels)\/([A-Za-z0-9_-]{5,64})\/$/);
    check(source && typeof input.rightsReference === 'string' && input.rightsReference.trim().length > 0
      && timestamp(input.rightsExpiresAt) && Date.parse(input.rightsExpiresAt) > Date.now());
    // Route aliases cannot inflate the number of distinct posts.
    return { allowed: true, canonicalSourceDigest: hash(`instagram:${source[2]}`) };
  }

  const IDENTITY = ['scope', 'profile', 'eligible', 'retentionVerified', 'externalUsageKnown', 'noOverageVerified',
    'availableMicrousd', 'availableCalls', 'availableConcurrency'];
  const EVIDENCE = ['version', 'provider', 'credentialSha256', 'eligibilityReference', 'verifiedAt', 'validUntil',
    'policySha256', 'httpAdditionalChargeZeroVerified', 'actorHardCapVerified', 'actorNoOverageVerified', ...IDENTITY];

  // Reviewed binding is an existing core identity method. Its digest must be in
  // the separately human-approved record, binding this exact credential hash and
  // operator-reviewed account facts. A self-asserted JSON flag is insufficient.
  // These facts need real account/retention/quota review; this function does
  // not manufacture a Kakao/Google identity endpoint or infer account eligibility.
  async function verifyAccount({ provider, credential, policy, signal,
    deadlineNs = process.hrtime.bigint() + 1_000_000_000n }) {
    check(!signal?.aborted && typeof deadlineNs === 'bigint' && process.hrtime.bigint() < deadlineNs
      && ['apify', 'gemini', 'kakao'].includes(provider) && typeof credential === 'string' && credential.length <= 16384);
    const captured = JSON.parse(credential); exact(captured, ['credential', 'accountEvidence']);
    check(typeof captured.credential === 'string' && captured.credential.length > 0);
    const evidence = captured.accountEvidence; exact(evidence, EVIDENCE);
    check(policy.identity.method === 'reviewed-binding'
      && policy.identity.endpoint === `sha256:${bindingDigest(evidence)}`
      && [...policy.identity.responseFields].sort().join(',') === [...IDENTITY].sort().join(',')
      && evidence.version === 1 && evidence.provider === provider && evidence.credentialSha256 === hash(captured.credential)
      && evidence.profile === policy.profile && evidence.eligibilityReference === policy.eligibility
      && typeof evidence.scope === 'string' && evidence.scope.trim().length > 0
      && timestamp(evidence.verifiedAt) && Date.parse(evidence.verifiedAt) <= Date.now()
      && timestamp(evidence.validUntil) && Date.parse(evidence.validUntil) >= Date.now() + 24 * 3600000);
    const approvedPolicy = { ...policy, identity: { ...policy.identity, endpoint: 'reviewed-binding-digest' } };
    check(evidence.policySha256 === bindingDigest(approvedPolicy)
      && ['eligible', 'retentionVerified', 'externalUsageKnown'].every(key => evidence[key] === true)
      && ['noOverageVerified', 'httpAdditionalChargeZeroVerified'].every(key => typeof evidence[key] === 'boolean')
      && (evidence.httpAdditionalChargeZeroVerified && evidence.noOverageVerified
        || provider === 'gemini' && evidence.httpAdditionalChargeZeroVerified === false
          && policy.profile === 'gemini-3.5-flash-lite-standard-usd-0.30-0.03-2.50-v1'
          // Full model-input/output ceiling; a shorter caption is not an exact tokenizer bound.
          && Number.isSafeInteger(policy.callChargedMicrousd) && policy.callChargedMicrousd >= 335053
          && policy.callCostMicrousd >= policy.callChargedMicrousd
          && policy.limits.chargedMicrousd >= policy.callChargedMicrousd
          && policy.controlChargedMicrousd === 0)
      && ['actorHardCapVerified', 'actorNoOverageVerified'].every(key => typeof evidence[key] === 'boolean')
      && (provider !== 'apify' || evidence.actorHardCapVerified && evidence.actorNoOverageVerified)
      && ['availableMicrousd', 'availableCalls', 'availableConcurrency'].every(key => finiteCount(evidence[key])));
    check(!signal?.aborted && process.hrtime.bigint() < deadlineNs);
    return Object.fromEntries(IDENTITY.map(key => [key, evidence[key]]));
  }
  return { checkInput, verifyAccount };
})();
export const { checkInput, verifyAccount } = preflight;
