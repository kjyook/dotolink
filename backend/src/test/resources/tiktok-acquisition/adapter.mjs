import { createHash } from 'node:crypto';
import { constants, lstatSync, openSync, readFileSync, realpathSync, writeFileSync, fsyncSync, closeSync } from 'node:fs';
import { basename, isAbsolute, join } from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { TIKTOK_W6_CREDIT_POLICY, TIKTOK_W6_CREDIT_SPEC, tiktokW6CreditPolicy } from '../../../../../scripts/harness/paid-pilot-contract.mjs';

const exec = promisify(execFile);
const BASE = 'https://api.apify.com/v2';
const OEMBED = 'https://www.tiktok.com/oembed';
const BUILD = '0.0.650';
const BUILD_ID = 'G7c7OdjXMkEbmmohr';
const ACTOR_CAP_MICROUSD = 500_000;
const ACTOR_CAP_USD = ACTOR_CAP_MICROUSD / 1e6;
const PILOT_WINDOW = { runSeconds: 300, cleanupSeconds: 60 };
const RUN_CAP = 256 * 1024;
const DATA_CAP = 128 * 1024;
const MAX_OBSERVES = 9;
const MAX_CLEANUP_OBSERVES = 3;
const MAX_DELETE_ATTEMPTS = 2;
// After the identity lookup, two samples each allow one create, one
// dataset read, one abort and at most four storage/run deletion targets.
const REMAINING_REQUEST_BUDGET = 2 * (3 + MAX_OBSERVES + MAX_CLEANUP_OBSERVES + 4 * MAX_DELETE_ATTEMPTS);
const FINISHED = new Set(['SUCCEEDED', 'FAILED', 'TIMED-OUT', 'ABORTED']);
const IDENTITY_FIELDS = ['scope', 'profile', 'eligible', 'retentionVerified', 'externalUsageKnown',
  'noOverageVerified', 'availableMicrousd', 'availableCalls', 'availableConcurrency'];
const sha = bytes => createHash('sha256').update(bytes).digest('hex');
const stable = value => Array.isArray(value) ? value.map(stable)
  : value && typeof value === 'object'
    ? Object.fromEntries(Object.keys(value).sort().map(key => [key, stable(value[key])]))
    : value;
export const bindingDigest = value => sha(JSON.stringify(stable(value)));
const fail = () => { throw new Error('TikTok pilot binding or protocol unconfirmed'); };
const requireVerified = condition => { if (!condition) fail(); };
const uint = value => Number.isSafeInteger(value) && value >= 0;
const tokenId = id => typeof id === 'string' && /^[A-Za-z0-9]{1,64}$/.test(id);
const localPort = port => Number.isInteger(port) && port > 1024 && port < 65536;
const dbName = value => typeof value === 'string' && /^[a-z_][a-z0-9_]{0,62}$/.test(value);
const expires = value => typeof value === 'string' && /(?:Z|[+-]\d\d:\d\d)$/.test(value) ? Date.parse(value) : NaN;
const msLeft = deadline => Math.floor(Number(deadline - process.hrtime.bigint()) / 1_000_000);
const deadlineFrom = milliseconds => process.hrtime.bigint() + BigInt(milliseconds) * 1_000_000n;
const earlier = (a, b) => a < b ? a : b;

function post(url) {
  if (typeof url !== 'string') return null;
  const match = /^https:\/\/www\.tiktok\.com\/@([A-Za-z0-9_.]{1,24})\/(video|photo)\/([1-9][0-9]{0,19})$/.exec(url);
  return match && !match[1].endsWith('.') ? { id: match[3], route: match[2] } : null;
}

export function checkInput(input, config) {
  try {
    const evidence = tiktokW6CreditPolicy(config);
    const target = post(input?.url);
    const sampleType = /^tiktok-pilot:(video|photo):[a-f0-9]{32}$/.exec(input?.rightsReference)?.[1];
    const cutoff = expires(input?.rightsExpiresAt);
    const now = Date.now();
    return !!(evidence && target && sampleType && (target.route === 'video' || sampleType === 'photo')
      && evidence.observedAt <= now && cutoff <= evidence.lastStart && cutoff > now);
  } catch { return false; }
}

export async function boundedJson(url, source, deadline, timeout, cap, opts = {}) {
  const remaining = Math.min(timeout, msLeft(deadline));
  requireVerified(remaining > 0 && !source?.aborted);
  const signals = [AbortSignal.timeout(remaining)];
  if (source) signals.push(source);
  const response = await fetch(url, { ...opts, credentials: 'omit', redirect: 'error', signal: AbortSignal.any(signals) });
  const reader = response.body?.getReader();
  if (!reader) return { status: response.status, value: null };
  let size = 0;
  const chunks = [];
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      requireVerified(size <= cap);
      chunks.push(value);
    }
    if (!size) return { status: response.status, value: null };
    return { status: response.status, value: JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks))) };
  } finally {
    await reader.cancel().catch(() => {});
  }
}

export async function verifyTargets({ credentials, targets, signal, deadlineNs }) {
  const { application, rabbit, psql } = credentials.targets ?? {};
  requireVerified(application && rabbit && psql && isAbsolute(psql.path) && basename(psql.path) === 'psql'
    && realpathSync(psql.path) === psql.path && lstatSync(psql.path).isFile()
    && sha(readFileSync(psql.path)) === psql.sha256
    && localPort(application.port) && localPort(rabbit.port) && application.port !== rabbit.port
    && dbName(application.database) && dbName(application.role)
    && typeof application.systemIdentifier === 'string' && /^[1-9][0-9]{9,19}$/.test(application.systemIdentifier)
    && uint(application.databaseOid) && application.systemIdentifier !== targets.controlBinding.systemIdentifier
    && typeof application.password === 'string' && !!application.password
    && typeof rabbit.username === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(rabbit.username)
    && typeof rabbit.password === 'string' && !!rabbit.password
    && /^pinpop-tiktok-pilot-[a-z0-9-]+$/.test(targets.rabbit));
  // The approved target string cryptographically binds the local ports and client executable.
  const binding = { systemIdentifier: application.systemIdentifier, databaseOid: application.databaseOid,
    database: application.database, role: application.role, dbPort: application.port,
    rabbit: targets.rabbit, rabbitPort: rabbit.port, rabbitRole: rabbit.username, psqlSha256: psql.sha256 };
  requireVerified(targets.application === `pinpop-tiktok-db:${bindingDigest(binding)}`);
  const query = "SELECT system_identifier || ':' || (SELECT oid FROM pg_catalog.pg_database WHERE datname = current_database()) || ':' || current_user FROM pg_catalog.pg_control_system()";
  const timeout = Math.min(3500, msLeft(deadlineNs));
  requireVerified(timeout > 0);
  const [{ stdout }, broker] = await Promise.all([
    exec(psql.path, ['-X', '-Atw', '-h', '127.0.0.1', '-p', String(application.port),
      '-U', application.role, '-d', application.database, '-c', query],
    { env: { PGPASSWORD: application.password, PGCONNECT_TIMEOUT: '2', PGSSLMODE: 'disable' }, signal, timeout, maxBuffer: 4096 }),
    boundedJson(`http://127.0.0.1:${rabbit.port}/api/overview`, signal, deadlineNs, 3500, RUN_CAP,
      { headers: { Authorization: 'Basic ' + Buffer.from(rabbit.username + ':' + rabbit.password).toString('base64') } })
  ]);
  requireVerified(stdout.trim() === `${application.systemIdentifier}:${application.databaseOid}:${application.role}`
    && broker.status === 200 && broker.value?.cluster_name === targets.rabbit);
  return targets;
}

function reviewedBinding(provider, credential, policy) {
  requireVerified(provider === 'apify' && policy?.profile === TIKTOK_W6_CREDIT_POLICY
    && typeof credential === 'string' && credential.length <= 100_000);
  // The control-side gate verifies the real Approved policy ref and Work before keys.
  // Worker callbacks receive only the provider contract, so reuse its value checks.
  const timing = tiktokW6CreditPolicy({ version: 1, manifest: { count: 2 }, window: PILOT_WINDOW,
    policies: [{ path: TIKTOK_W6_CREDIT_SPEC, profile: TIKTOK_W6_CREDIT_POLICY }], providers: { apify: policy } });
  const evidence = JSON.parse(policy.eligibility);
  const { token, account, samples } = JSON.parse(credential);
  const normalizedPolicy = { ...policy, identity: { ...policy.identity, endpoint: 'reviewed-binding-digest' } };
  requireVerified(typeof token === 'string' && /^apify_api_[A-Za-z0-9_-]{10,128}$/.test(token)
    && account?.version === 1 && account.provider === provider && account.tokenSha256 === sha(token)
    && policy.identity.endpoint === 'sha256:' + bindingDigest(account)
    && account.policySha256 === bindingDigest(normalizedPolicy)
    && JSON.stringify([...policy.identity.responseFields].sort()) === JSON.stringify([...IDENTITY_FIELDS].sort())
    && tokenId(account.apifyUserId) && account.scope === account.apifyUserId
    && account.eligibilityReference === policy.eligibility && account.profile === policy.profile
    && account.eligible === true && account.retentionVerified === true && account.externalUsageKnown === true
    && account.noOverageVerified === true && account.actorHardCapVerified === true && account.cleanupCostBoundVerified === true
    && account.verifiedAt === evidence.observedAt && account.validUntil === evidence.validUntil
    && account.availableMicrousd === evidence.remainingMicrousd
    && uint(account.availableCalls) && account.availableCalls >= REMAINING_REQUEST_BUDGET
    && uint(account.availableConcurrency) && account.availableConcurrency >= 1
    && Array.isArray(samples) && samples.length === 2 && account.samplesSha256 === bindingDigest(samples));
  return { token, account, samples, evidence, timing };
}

function bindings(provider, credential, policy, now) {
  const binding = reviewedBinding(provider, credential, policy);
  const { account, samples, timing } = binding;
  requireVerified(timing.observedAt <= now && now < timing.lastStart);
  const seen = new Set();
  for (const [index, sample] of samples.entries()) {
    const type = index === 0 ? 'video' : 'photo';
    const target = post(sample.url);
    requireVerified(target && !seen.has(target.id) && sample.ordinal === index + 1 && sample.type === type
      && (target.route === 'video' || type === 'photo')
      && new RegExp(`^tiktok-pilot:${type}:[a-f0-9]{32}$`).test(sample.rightsReference)
      && expires(sample.rightsExpiresAt) > now && expires(sample.rightsExpiresAt) <= timing.lastStart
      && expires(sample.publicVerifiedAt) <= now
      && expires(sample.publicVerifiedAt) < expires(sample.rightsExpiresAt) && typeof sample.caption === 'string'
      && Buffer.byteLength(sample.caption) <= 16_384);
    seen.add(target.id);
  }
  const directory = account.proofDirectory;
  requireVerified(typeof directory === 'string' && isAbsolute(directory) && realpathSync(directory) === directory);
  const stats = lstatSync(directory);
  requireVerified(stats.isDirectory() && stats.uid === process.getuid() && (stats.mode & 0o077) === 0);
  return { ...binding, directory };
}

const createBody = url => ({
  postURLs: [url], scrapeRelatedVideos: false, scrapeAdditionalAuthorMeta: false, shouldDownloadVideos: false,
  shouldDownloadCovers: false, shouldDownloadSlideshowImages: false, shouldDownloadAvatars: false,
  shouldDownloadMusicCovers: false, aiVideoDescription: false, aiVideoSummary: false,
  downloadSubtitlesOptions: 'NEVER_DOWNLOAD_SUBTITLES', commentsPerPost: 0, topLevelCommentsPerPost: 0,
  maxRepliesPerComment: 0, proxyCountryCode: 'None'
});

function runIdentity(run, id) {
  return tokenId(run?.id) && run.id === id && tokenId(run.defaultDatasetId)
    && tokenId(run.defaultKeyValueStoreId) && tokenId(run.defaultRequestQueueId);
}

function sameRun(left, right) {
  return runIdentity(right, left?.id) && ['defaultDatasetId', 'defaultKeyValueStoreId', 'defaultRequestQueueId']
    .every(key => !tokenId(left[key]) || left[key] === right[key]);
}

function consistentRunConfiguration(run) {
  return (run.buildNumber === undefined || run.buildNumber === BUILD)
    && (run.buildId === undefined || run.buildId === BUILD_ID)
    && (run.options?.maxTotalChargeUsd === undefined || run.options.maxTotalChargeUsd === ACTOR_CAP_USD);
}

function fullRun(run) {
  return run.buildNumber === BUILD && run.buildId === BUILD_ID && run.options?.maxTotalChargeUsd === ACTOR_CAP_USD
    && run.pricingInfo?.pricingModel === 'PAY_PER_EVENT'
    && ['restartCount', 'resurrectCount', 'rebootCount'].every(key => run.stats?.[key] === 0);
}

function cost(run) {
  if (typeof run?.usageTotalUsd !== 'number' || !Number.isFinite(run.usageTotalUsd) || run.usageTotalUsd < 0) return null;
  const micro = Math.ceil(run.usageTotalUsd * 1e6);
  return uint(micro) ? micro : null;
}

function validCover(value) {
  if (typeof value !== 'string' || !value || Buffer.byteLength(value) > 4096 || /[\s\p{C}"<>^`{|}\[\]\\]/u.test(value)) return false;
  return /^https:\/\/(p16-common-sign\.tiktokcdn\.com|p19-common-sign\.tiktokcdn\.com|[a-z0-9-]+(?:\.[a-z0-9-]+)*\.tiktokcdn-(?:eu|us)\.com)(?::443)?(?:[/?][^#]*)?$/.test(value)
    && !/%(?![\da-f]{2})/i.test(value);
}

function classifyCaption(item, reference) {
  if (!Object.hasOwn(item, 'text')) return 'missing';
  const { text } = item;
  if (text === null) return 'null';
  if (typeof text !== 'string') return 'non-string';
  if (text === '') return 'empty';
  if (text === reference) return 'exact';
  const withoutWhitespace = value => value.replace(/\p{White_Space}+/gu, '');
  const comparableReference = withoutWhitespace(reference);
  return comparableReference !== '' && withoutWhitespace(text) === comparableReference
    ? 'whitespace-only' : 'different';
}

export function compareSample(items, sample) {
  const item = Array.isArray(items) && items.length === 1 ? items[0] : null;
  const expectedId = post(sample.url).id;
  const returnedUrl = typeof item?.webVideoUrl === 'string' ? item.webVideoUrl.split(/[?#]/, 1)[0].replace(/\/$/, '') : null;
  const postIdMatches = item?.id === expectedId
    && (item?.webVideoUrl == null || returnedUrl !== null && post(returnedUrl)?.id === expectedId);
  const typeMatches = typeof item?.isSlideshow === 'boolean' && item.isSlideshow === (sample.type === 'photo');
  const resultShapeValid = !!item && item.error == null && item.errorDescription == null;
  let captionComparison = 'not-compared';
  if (!item || typeof item !== 'object' || Array.isArray(item)) captionComparison = 'single-result-unavailable';
  else if (resultShapeValid && postIdMatches && typeMatches) captionComparison = classifyCaption(item, sample.caption);
  return {
    postIdMatches,
    typeMatches,
    captionMatches: typeof item?.text === 'string' && item.text === sample.caption,
    captionComparison,
    cover: item?.videoMeta?.coverUrl == null ? 'absent' : validCover(item.videoMeta.coverUrl) ? 'valid' : 'invalid',
    resultShapeValid
  };
}

export function createPilotAdapter({ transport = boundedJson, now = Date.now, sleep = ms => new Promise(done => setTimeout(done, ms)) } = {}) {
  const requests = (token, validUntil) => (signal, deadline, path, method = 'GET', timeout = 20_000, cap = RUN_CAP, payload) => {
    const remaining = validUntil - now();
    requireVerified(remaining > 0 && !signal?.aborted);
    return transport(BASE + path, signal, earlier(deadline, deadlineFrom(remaining)), timeout, cap, { method,
      headers: { Authorization: 'Bearer ' + token, ...(payload ? { 'Content-Type': 'application/json' } : {}) },
      ...(payload ? { body: JSON.stringify(payload) } : {}) });
  };

  async function verifyPublicPost(url, signal, deadlineNs) {
    const endpoint = new URL(OEMBED);
    endpoint.searchParams.set('url', url);
    try {
      const result = await transport(endpoint.href, signal, deadlineNs, 3500, 64 * 1024,
        { method: 'GET', headers: { Accept: 'application/json', 'Cache-Control': 'no-cache, no-store' } });
      return result.status === 200 && result.value?.provider_name === 'TikTok'
        && result.value.embed_product_id === post(url).id;
    } catch {
      return false;
    }
  }

  async function verifyAccount({ provider, credential, policy, signal, deadlineNs }) {
    const { account, token, timing } = bindings(provider, credential, policy, now());
    const request = requests(token, timing.lastStart);
    const result = await request(signal, deadlineNs, '/users/me', 'GET', policy.identity.timeoutMs);
    requireVerified(now() < timing.lastStart && result.status === 200 && result.value?.data?.id === account.apifyUserId
      && result.value.data.plan?.tier === 'FREE');
    return Object.fromEntries(IDENTITY_FIELDS.map(key => [key, account[key]]));
  }

  async function settle(request, signal, deadline, state) {
    let run = state.run;
    if (!tokenId(run?.id)) return false;
    const remote = '/actor-runs/' + run.id;
    if (!FINISHED.has(run.status)) {
      if (!state.aborted) {
        state.aborted = true;
        try { await request(signal, deadline, remote + '/abort', 'POST', 5000); } catch {}
      }
    }
    while ((!FINISHED.has(run.status) || !runIdentity(run, run.id)) && state.cleanupPolls < MAX_CLEANUP_OBSERVES && msLeft(deadline) > 0) {
      state.cleanupPolls++;
      try {
        const reply = await request(signal, deadline, remote + '?waitForFinish=2', 'GET', 5000);
        if (reply.status === 200 && sameRun(run, reply.value?.data)) run = state.run = reply.value.data;
      } catch {}
    }
    if (!FINISHED.has(run.status) || !runIdentity(run, run.id)) return false;
    const targets = ['/datasets/' + run.defaultDatasetId, '/key-value-stores/' + run.defaultKeyValueStoreId,
      '/request-queues/' + run.defaultRequestQueueId, remote];
    for (const [index, path] of targets.entries()) {
      while (!state.deleted[index] && state.deletes[index] < MAX_DELETE_ATTEMPTS && msLeft(deadline) > 0) {
        state.deletes[index]++;
        try {
          const result = await request(signal, deadline, path, 'DELETE', 5000);
          state.deleted[index] = result.status === 204
            || result.status === 404 && result.value?.error?.type === 'record-not-found';
        } catch {}
      }
    }
    return state.deleted.every(Boolean);
  }

  async function dispatch({ provider, credential, input, policy, signal, deadlineNs }) {
    const { token, samples, directory, evidence, timing } = bindings(provider, credential, policy, now());
    const request = requests(token, expires(evidence.validUntil));
    const sample = samples.find(value => value.url === input.url && value.rightsReference === input.rightsReference
      && value.rightsExpiresAt === input.rightsExpiresAt);
    requireVerified(sample && !signal?.aborted && msLeft(deadlineNs) >= 94_000);
    const file = openSync(join(directory, `sample-${sample.ordinal}.json`),
      constants.O_CREAT | constants.O_WRONLY | constants.O_EXCL | constants.O_NOFOLLOW, 0o600);
    const acquireBy = earlier(deadlineNs - 20_000_000_000n, deadlineFrom(75_000));
    let createAttempts = 0, polls = 0, amount = null, confirmed = false, invariant = false, cleaned = false;
    let facts = null, publicVerified = false;
    const state = { run: null, aborted: false, cleanupPolls: 0, deletes: [0, 0, 0, 0],
      deleted: [false, false, false, false], cleanupDeadlineNs: null };
    try {
      try {
        requireVerified(expires(input.rightsExpiresAt) > now() && !signal?.aborted && msLeft(acquireBy) > 0);
        publicVerified = await verifyPublicPost(input.url, signal, acquireBy);
        const authorizedAt = now();
        requireVerified(publicVerified && expires(input.rightsExpiresAt) > authorizedAt
          && timing.lastStart > authorizedAt && !signal?.aborted && msLeft(acquireBy) > 0);
        createAttempts++;
        const created = await request(signal, acquireBy,
          `/acts/clockworks~tiktok-scraper/runs?build=${BUILD}&timeout=60&waitForFinish=5&maxTotalChargeUsd=${ACTOR_CAP_USD.toFixed(2)}&restartOnError=false`,
          'POST', 30_000, RUN_CAP, createBody(input.url));
        let run = created.value?.data;
        requireVerified(created.status === 201 && tokenId(run?.id));
        state.run = run;
        requireVerified(consistentRunConfiguration(run));
        while (!FINISHED.has(run.status) && polls < MAX_OBSERVES - 1 && msLeft(acquireBy) > 0) {
          polls++;
          const next = await request(signal, acquireBy, '/actor-runs/' + run.id + '?waitForFinish=5');
          requireVerified(next.status === 200 && sameRun(run, next.value?.data));
          run = state.run = next.value.data;
          requireVerified(consistentRunConfiguration(run));
        }
        const finished = expires(run.finishedAt);
        if (FINISHED.has(run.status) && Number.isFinite(finished) && finished <= now()) {
          const wait = Math.max(0, finished + 10_000 - now());
          requireVerified(wait < msLeft(acquireBy));
          if (wait) await sleep(wait);
          polls++;
          const next = await request(signal, acquireBy, '/actor-runs/' + run.id);
          requireVerified(next.status === 200 && sameRun(run, next.value?.data) && run.status === next.value.data.status
            && run.finishedAt === next.value.data.finishedAt);
          run = state.run = next.value.data;
          amount = cost(run);
          invariant = fullRun(run);
          confirmed = amount !== null && amount <= ACTOR_CAP_MICROUSD && invariant;
          if (confirmed && run.status === 'SUCCEEDED') {
            const fields = 'id,isSlideshow,text,videoMeta,webVideoUrl,error,errorDescription';
            const dataset = await request(signal, acquireBy, '/datasets/' + run.defaultDatasetId
              + '/items?limit=2&fields=' + encodeURIComponent(fields), 'GET', 20_000, DATA_CAP);
            requireVerified(dataset.status === 200);
            facts = compareSample(dataset.value, sample);
          }
        }
      } catch {
        // Unknown create/run/billing stays unknown. Cleanup uses only exact, captured IDs.
      }
      state.cleanupDeadlineNs = earlier(deadlineNs, deadlineFrom(20_000));
      const notSent = createAttempts === 0;
      cleaned = notSent || await settle(request, signal, state.cleanupDeadlineNs, state);
      const ended = notSent || FINISHED.has(state.run?.status);
      const chargedMicrousd = notSent || confirmed ? 0 : null;
      const captionAccepted = facts?.captionMatches === true || facts?.captionComparison === 'whitespace-only';
      const ok = !!facts && facts.postIdMatches && facts.typeMatches && captionAccepted
        && facts.resultShapeValid && facts.cover !== 'invalid' && ended && cleaned && confirmed;
      // This private single-use sidecar contains only sanitized outcomes. Reuse of the
      // same directory cannot replay a create after a Worker/host interruption.
      writeFileSync(file, JSON.stringify({ ordinal: sample.ordinal, type: sample.type, publicVerified,
        captionComparison: 'not-compared', ...facts,
        build: invariant ? BUILD : null, capMicrousd: invariant ? ACTOR_CAP_MICROUSD : null, ended, cleaned, createAttempts, polls,
        pilotReservationMicrousd: policy.limits.costMicrousd, sampleReservationMicrousd: policy.callCostMicrousd,
        reviewedPeriodLimitMicrousd: evidence.limitMicrousd, reviewedPeriodUsedMicrousd: evidence.usedMicrousd,
        reviewedPeriodRemainingMicrousd: evidence.remainingMicrousd,
        actorUsageMicrousd: amount, chargedMicrousd, cleanupPolls: state.cleanupPolls,
        deleteAttempts: state.deletes.reduce((total, count) => total + count, 0), ok }) + '\n');
      fsyncSync(file);
      return { ended, cleaned, chargedMicrousd, ok, public: publicVerified, rights: expires(input.rightsExpiresAt) > now(),
        ...(cleaned || !state.run ? {} : { value: { confirmed, state: { ...state, run: {
          id: state.run.id, status: state.run.status, defaultDatasetId: state.run.defaultDatasetId,
          defaultKeyValueStoreId: state.run.defaultKeyValueStoreId, defaultRequestQueueId: state.run.defaultRequestQueueId
        } } } }) };
    } finally { closeSync(file); }
  }

  async function cleanup({ provider, credential, response, policy, signal, deadlineNs }) {
    // Source rights govern acquisition. Removal remains bounded by the
    // original cleanup deadline and the same account evidence window.
    const { token, evidence } = reviewedBinding(provider, credential, policy);
    const validUntil = expires(evidence.validUntil);
    const state = response?.value?.state;
    if (!state?.run || now() >= validUntil)
      return { ended: false, cleaned: false, chargedMicrousd: 0, originalChargedMicrousd: null };
    const cleaned = await settle(requests(token, validUntil), signal, earlier(deadlineNs, state.cleanupDeadlineNs), state);
    return { ended: FINISHED.has(state.run?.status), cleaned, chargedMicrousd: 0,
      originalChargedMicrousd: response.value.confirmed ? 0 : null };
  }
  return { verifyAccount, dispatch, cleanup };
}

export const { verifyAccount, dispatch, cleanup } = createPilotAdapter();
