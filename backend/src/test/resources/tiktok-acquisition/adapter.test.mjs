import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createServer } from 'node:http';
import { mkdtempSync, readFileSync, realpathSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { bindingDigest, boundedJson, checkInput, compareSample, createPilotAdapter } from './adapter.mjs';
import { TIKTOK_W6_CREDIT_POLICY, TIKTOK_W6_CREDIT_SPEC, parsePilotPlan } from '../../../../../scripts/harness/paid-pilot-contract.mjs';
import { PilotLedger } from '../../../../../scripts/harness/paid-pilot-ledger.mjs';
import { PilotSupervisor } from '../../../../../scripts/harness/paid-pilot-supervisor.mjs';
import { runMeasurement } from '../../../../../scripts/harness/paid-work-pilot.mjs';

const identityFields = ['scope', 'profile', 'eligible', 'retentionVerified', 'externalUsageKnown',
  'noOverageVerified', 'availableMicrousd', 'availableCalls', 'availableConcurrency'];
const token = ['apify', 'api', 'loopback_fixture_001'].join('_');
const at = delta => new Date(Date.now() + delta).toISOString();
const budget = () => process.hrtime.bigint() + 97_000_000_000n;

function inputs(dir, { availableCalls, availableMicrousd, rightsValidFor, accountValidFor, mutateEvidence, mutateAccount }) {
  const utc = delta => new Date(Math.floor((Date.now() + delta) / 1000) * 1000).toISOString().replace('.000Z', 'Z');
  const samples = [
    { ordinal: 1, type: 'video', url: 'https://www.tiktok.com/@synthetic/video/123', caption: ' 캡션 📍\n ' },
    { ordinal: 2, type: 'photo', url: 'https://www.tiktok.com/@synthetic/video/124', caption: '사진 ☕' },
  ].map(sample => ({ ...sample, rightsReference: 'tiktok-pilot:' + sample.type + ':' + 'a'.repeat(32),
    rightsExpiresAt: at(rightsValidFor), publicVerifiedAt: at(-3_600_000) }));
  const evidence = { plan: 'FREE', periodStart: utc(-86_400_000), periodEnd: utc(86_400_000),
    observedAt: utc(-2_000), validUntil: utc(accountValidFor), limitMicrousd: 5_000_000,
    usedMicrousd: 5_000_000 - availableMicrousd, remainingMicrousd: availableMicrousd,
    cashOverageMicrousd: 0, allPathsCapped: true, dedicated: true, settingsUnchanged: true,
    retentionVerified: true, actorBuild: '0.0.650', actorMaxChargeMicrousd: 500_000 };
  mutateEvidence?.(evidence);
  const policy = { profile: TIKTOK_W6_CREDIT_POLICY, eligibility: JSON.stringify(evidence), maxCallMs: 100_000, cleanupReserveMs: 20_000,
    callCostMicrousd: 550_000, controlCostMicrousd: 25_000, callChargedMicrousd: 0, controlChargedMicrousd: 0,
    limits: { concurrency: 1, ratePerSecond: 2, calls: 2, controlCalls: 1, cleanupCalls: 1, costMicrousd: 1_150_000, chargedMicrousd: 0 },
    identity: { maxCalls: 1, method: 'reviewed-binding', endpoint: 'reviewed-binding-digest', timeoutMs: 2500,
      chargedMicrousd: 0, responseFields: identityFields } };
  const account = { version: 1, provider: 'apify', tokenSha256: createHash('sha256').update(token).digest('hex'),
    policySha256: bindingDigest(policy), scope: 'acct123', profile: policy.profile, eligibilityReference: policy.eligibility,
    eligible: true, retentionVerified: true, externalUsageKnown: true, noOverageVerified: true, actorHardCapVerified: true,
    cleanupCostBoundVerified: true, availableMicrousd, availableCalls, availableConcurrency: 1,
    verifiedAt: evidence.observedAt, validUntil: evidence.validUntil, samplesSha256: bindingDigest(samples), apifyUserId: 'acct123',
    proofDirectory: dir };
  mutateAccount?.(account);
  policy.identity.endpoint = 'sha256:' + bindingDigest(account);
  const manifest = samples.map(({ ordinal, type, caption, publicVerifiedAt, ...input }) => input);
  return { policy, credential: JSON.stringify({ token, account, samples }), samples, manifest };
}

const run = () => ({
  id: 'run123', status: 'SUCCEEDED', buildNumber: '0.0.650', buildId: 'G7c7OdjXMkEbmmohr',
  finishedAt: at(-30_000), usageTotalUsd: 0.0047, options: { maxTotalChargeUsd: 0.50 },
  stats: { restartCount: 0, rebootCount: 0, resurrectCount: 0 },
  pricingInfo: { pricingModel: 'PAY_PER_EVENT' }, defaultDatasetId: 'data123',
  defaultKeyValueStoreId: 'kv123', defaultRequestQueueId: 'queue123'
});

async function fixture(t, { item, finalCost, returnedCap = 0.50, createCap = 0.50, pollCap, brokenDelete = false, publicStatus = 200, publicId,
  availableCalls = 46, availableMicrousd = 1_150_000, identityId = 'acct123', identityPlan = 'FREE',
  rightsValidFor = 450_000, accountValidFor = 900_000, advanceAfterPublic = 0, mutateEvidence, mutateAccount } = {}) {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), 'pinpop-tiktok-pilot-test-')));
  const recorded = [];
  const record = run();
  record.options.maxTotalChargeUsd = returnedCap;
  const server = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const url = new URL(req.url, 'http://127.0.0.1');
    recorded.push({ method: req.method, url, body: Buffer.concat(chunks).toString(), authorized: !!req.headers.authorization });
    let status = 200, data;
    if (url.pathname === '/oembed') {
      status = publicStatus;
      data = { provider_name: 'TikTok', embed_product_id: publicId ?? url.searchParams.get('url').split('/').at(-1) };
    } else if (url.pathname === '/v2/users/me') data = { data: { id: identityId, plan: { tier: identityPlan } } };
    else if (req.method === 'POST') {
      status = 201;
      data = { data: { ...record, status: pollCap === undefined ? record.status : 'RUNNING',
        options: { maxTotalChargeUsd: createCap } } };
    }
    else if (req.method === 'DELETE') { status = brokenDelete && url.pathname.includes('datasets') ? 500 : 204; }
    else if (url.pathname.endsWith('/items')) data = [item];
    else if (url.searchParams.get('waitForFinish') === '5' && pollCap !== undefined) {
      data = { data: { ...record, options: { maxTotalChargeUsd: pollCap } } };
    } else data = { data: { ...record, usageTotalUsd: finalCost === undefined ? record.usageTotalUsd : finalCost } };
    res.writeHead(status, { 'Content-Type': 'application/json' });
    res.end(data == null ? undefined : JSON.stringify(data));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => { server.closeAllConnections(); server.close(); rmSync(dir, { recursive: true, force: true }); });
  let clockOffset = 0;
  const transport = async (url, ...rest) => {
    const endpoint = new URL(url);
    const result = await boundedJson('http://127.0.0.1:' + server.address().port + endpoint.pathname + endpoint.search, ...rest);
    if (endpoint.pathname === '/oembed') clockOffset += advanceAfterPublic;
    return result;
  };
  const adapter = createPilotAdapter({ transport, now: () => Date.now() + clockOffset });
  return { dir, recorded, ...inputs(dir, { availableCalls, availableMicrousd, rightsValidFor, accountValidFor, mutateEvidence, mutateAccount }),
    adapter, advanceClock: ms => { clockOffset += ms; } };
}

const itemFor = sample => ({ id: sample.url.split('/').at(-1), isSlideshow: sample.type === 'photo', text: sample.caption,
  videoMeta: { coverUrl: 'https://p16-common-sign.tiktokcdn.com/cover?sig=fixture' } });
const call = (context, index) => context.adapter.dispatch({ provider: 'apify', credential: context.credential,
  input: context.manifest[index], policy: context.policy, deadlineNs: budget() });
const pilotConfig = policy => ({ version: 1, manifest: { count: 2 }, targets: {},
  window: { runSeconds: 300, cleanupSeconds: 60 }, providers: { apify: policy },
  policies: [{ path: TIKTOK_W6_CREDIT_SPEC, profile: TIKTOK_W6_CREDIT_POLICY }] });

test('reviewed identity and a single fixed-build photo create produce sanitized evidence', async t => {
  const item = { id: '124', isSlideshow: true, text: '사진 ☕', videoMeta: { coverUrl: 'https://p16-common-sign.tiktokcdn.com/cover?sig=fixture' } };
  const f = await fixture(t, { item });
  assert.equal(checkInput(f.manifest[1], pilotConfig(f.policy)), true);
  const account = await f.adapter.verifyAccount({ provider: 'apify', credential: f.credential, policy: f.policy, deadlineNs: budget() });
  assert.equal(account.availableMicrousd, 1_150_000);
  assert.equal((await call(f, 1)).ok, true);
  assert.deepEqual(f.recorded.slice(0, 3).map(request => [request.url.pathname, request.authorized]),
    [['/v2/users/me', true], ['/oembed', false], ['/v2/acts/clockworks~tiktok-scraper/runs', true]]);
  const create = f.recorded.filter(request => request.method === 'POST');
  assert.equal(create.length, 1);
  assert.equal(create[0].url.searchParams.get('build'), '0.0.650');
  assert.equal(create[0].url.searchParams.get('maxTotalChargeUsd'), '0.50');
  assert.deepEqual(JSON.parse(create[0].body).postURLs, [f.samples[1].url]);
  assert.equal(JSON.parse(create[0].body).shouldDownloadSlideshowImages, false);
  assert.equal(f.recorded.filter(request => request.method === 'DELETE').length, 4);
  const raw = readFileSync(join(f.dir, 'sample-2.json'), 'utf8');
  for (const value of [f.samples[1].url, item.text, item.videoMeta.coverUrl, token, 'run123']) assert.equal(raw.includes(value), false);
  const proof = JSON.parse(raw);
  assert.equal(proof.capMicrousd, 500_000);
  assert.equal(proof.actorUsageMicrousd, 4700);
  assert.equal(proof.pilotReservationMicrousd, 1_150_000);
  assert.equal(proof.reviewedPeriodRemainingMicrousd, 1_150_000);
  assert.equal(proof.chargedMicrousd, 0);
  await assert.rejects(call(f, 1));
  assert.equal(f.recorded.filter(request => request.method === 'POST').length, 1);
});

test('caption diagnostics distinguish unavailable, missing, blank, formatting and different text', () => {
  const sample = { type: 'video', url: 'https://www.tiktok.com/@synthetic/video/123', caption: 'fixture public caption' };
  const { text, ...row } = itemFor(sample);
  for (const [items, classification, exact] of [
    [[], 'single-result-unavailable', false],
    [[row, row], 'single-result-unavailable', false],
    [[row], 'missing', false],
    [[{ ...row, text: null }], 'null', false],
    [[{ ...row, text: 123 }], 'non-string', false],
    [[{ ...row, text: '' }], 'empty', false],
    [[{ ...row, text }], 'exact', true],
    [[{ ...row, text: 'fixture\r\npublic\u00a0caption' }], 'whitespace-only', false],
    [[{ ...row, text: 'fixture silent caption' }], 'different', false],
    [[{ ...row, id: '124', text }], 'not-compared', true],
    [[{ ...row, isSlideshow: true, text }], 'not-compared', true],
    [[{ ...row, error: 'fixture-error', text }], 'not-compared', true]
  ]) {
    const result = compareSample(items, sample);
    assert.equal(result.captionComparison, classification);
    assert.equal(result.captionMatches, exact);
  }
  const emptyReference = compareSample([{ ...row, text: '' }], { ...sample, caption: '' });
  assert.equal(emptyReference.captionComparison, 'empty');
  assert.equal(emptyReference.captionMatches, true);
  const whitespaceReference = compareSample([{ ...row, text: ' ' }], { ...sample, caption: '\n' });
  assert.equal(whitespaceReference.captionComparison, 'different');
  assert.equal(whitespaceReference.captionMatches, false);
});

test('AC15 accepts a whitespace-only difference while recording exact mismatch without text', async t => {
  const text = '사진\n☕';
  const f = await fixture(t, { item: { id: '124', isSlideshow: true, text } });
  assert.equal((await call(f, 1)).ok, true);
  const raw = readFileSync(join(f.dir, 'sample-2.json'), 'utf8');
  const proof = JSON.parse(raw);
  assert.equal(proof.captionComparison, 'whitespace-only');
  assert.equal(proof.captionMatches, false);
  assert.equal(proof.ok, true);
  assert.equal(proof.cleaned, true);
  assert.equal(raw.includes(JSON.stringify(text).slice(1, -1)), false);
  assert.equal(raw.includes(f.samples[1].caption), false);
});

test('AC15 rejects different non-whitespace characters', async t => {
  const text = '다른 사진 ☕';
  const f = await fixture(t, { item: { id: '124', isSlideshow: true, text } });
  assert.equal((await call(f, 1)).ok, false);
  const raw = readFileSync(join(f.dir, 'sample-2.json'), 'utf8');
  const proof = JSON.parse(raw);
  assert.equal(proof.captionComparison, 'different');
  assert.equal(proof.captionMatches, false);
  assert.equal(proof.ok, false);
  assert.equal(proof.cleaned, true);
  assert.equal(raw.includes(text), false);
});

test('only the approved pilot budget is admitted and the two samples fit with both control reserves', async t => {
  const f = await fixture(t);
  const measurement = readFileSync(new URL('./plan.json', import.meta.url), 'utf8');
  assert.deepEqual(parsePilotPlan(measurement, pilotConfig(f.policy)).batches,
    [[{ provider: 'apify', index: 0 }], [{ provider: 'apify', index: 1 }]]);

  for (const changes of [
    policy => { policy.limits.costMicrousd = 250_000; policy.callCostMicrousd = 100_000; },
    policy => { policy.limits.costMicrousd += 1; },
    policy => { policy.callCostMicrousd += 1; },
    policy => { policy.controlCostMicrousd += 1; },
    policy => { policy.identity.chargedMicrousd = 1; },
  ]) {
    const policy = structuredClone(f.policy);
    changes(policy);
    assert.equal(checkInput(f.manifest[0], pilotConfig(policy)), false);
    await assert.rejects(call({ ...f, policy }, 0));
  }
  f.policy.limits.costMicrousd -= 1;
  assert.throws(() => parsePilotPlan(measurement, pilotConfig(f.policy)), /TikTok W6/);
  assert.equal(f.recorded.length, 0);
});

test('identity binding must cover the physical requests and full credit budget', async t => {
  for (const allowance of [{ availableCalls: 45 }, { availableMicrousd: 1_149_999 },
    { mutateEvidence: evidence => { evidence.allPathsCapped = false; } },
    { mutateEvidence: evidence => { evidence.periodEnd = evidence.observedAt; } },
    { mutateAccount: account => { account.validUntil = at(950_000); } },
    { mutateAccount: account => { account.scope = 'different-scope'; } }]) {
    const f = await fixture(t, allowance);
    await assert.rejects(f.adapter.verifyAccount({
      provider: 'apify', credential: f.credential, policy: f.policy, deadlineNs: budget()
    }));
    assert.equal(f.recorded.length, 0);
  }
});

test('captured credentials must belong to the independently reviewed Free account', async t => {
  for (const identity of [{ identityId: 'other123' }, { identityPlan: 'STARTER' }]) {
    const f = await fixture(t, identity);
    await assert.rejects(f.adapter.verifyAccount({
      provider: 'apify', credential: f.credential, policy: f.policy, deadlineNs: budget()
    }));
    assert.deepEqual(f.recorded.map(request => request.url.pathname), ['/v2/users/me']);
  }
});

test('missing or excessive usage and a mismatched returned cap prevent dataset reads while allowing cleanup', async t => {
  for (const response of [{ finalCost: null }, { finalCost: 0.500001 }, { returnedCap: 0.05 }]) {
    const f = await fixture(t, response);
    const result = await call(f, 0);
    assert.deepEqual([result.public, result.ok, result.chargedMicrousd], [true, false, null]);
    assert.equal(f.recorded.some(request => request.url.pathname.endsWith('/items')), false);
    assert.equal(f.recorded.filter(request => request.method === 'DELETE').length, 4);
  }
});

test('a contradictory create or poll cap cannot be cleared by a later correct terminal cap', async t => {
  for (const response of [{ createCap: 0.51 }, { pollCap: 0.51 }]) {
    const f = await fixture(t, { ...response, item: { id: '123', isSlideshow: false, text: ' 캡션 📍\n ' } });
    const result = await call(f, 0);
    assert.deepEqual([result.ended, result.cleaned, result.ok, result.chargedMicrousd], [true, true, false, null]);
    assert.equal(f.recorded.some(request => request.url.pathname === '/v2/actor-runs/run123'
      && request.method === 'GET' && !request.url.search), false);
    assert.equal(f.recorded.some(request => request.url.pathname.endsWith('/items')), false);
    assert.equal(f.recorded.filter(request => request.method === 'DELETE').length, 4);
  }
});

test('an unresolved video cleanup retains the reservation and prevents the photo create', async t => {
  const f = await fixture(t, { item: { id: '123', isSlideshow: false, text: ' 캡션 📍\n ' }, brokenDelete: true });
  const config = pilotConfig(f.policy);
  const measurement = parsePilotPlan(readFileSync(new URL('./plan.json', import.meta.url), 'utf8'), config);
  const plan = { config, inputs: f.manifest, measurement, recordKey: 'fixture', approvalHash: 'fixture-approval' };
  let state = { records: {}, accounts: {} };
  const store = { async transaction(change) {
    const next = structuredClone(state);
    const result = change(next, Date.now());
    state = next;
    return result;
  } };
  const ledger = new PilotLedger(store, plan, 'fixture');
  await ledger.register();
  const supervisor = new PilotSupervisor({ plan, ledger,
    adapter: { ...f.adapter, checkInput, verifyTargets: () => config.targets },
    readCredentials: () => ({ providers: { apify: f.credential } }) });
  t.after(() => supervisor.stop());
  await supervisor.prepare();
  await supervisor.begin();
  assert.deepEqual(await runMeasurement('', plan, supervisor), { complete: false, exitCode: 'Unknown' });
  assert.deepEqual(f.recorded.filter(request => request.method === 'POST')
    .map(request => JSON.parse(request.body).postURLs), [[f.samples[0].url]]);
  const row = state.records.fixture;
  assert.equal(row.phase, 'cleanup');
  assert.equal(row.providers.apify.costMicrousd, 575_000);
  assert.equal(Object.values(row.operations).find(operation => operation.kind === 'data')?.unknown, true);
});

test('a denied or mismatched public lookup settles with zero Apify calls and zero cost', async t => {
  for (const observation of [{ publicStatus: 404 }, { publicId: '999' }]) {
    const f = await fixture(t, observation);
    const outcome = await call(f, 0);
    assert.deepEqual(outcome, { ended: true, cleaned: true, chargedMicrousd: 0, ok: false, public: false, rights: true });
    assert.deepEqual(f.recorded.map(request => [request.url.pathname, request.authorized]), [['/oembed', false]]);
    const proof = JSON.parse(readFileSync(join(f.dir, 'sample-1.json'), 'utf8'));
    assert.equal(proof.createAttempts, 0);
    assert.equal(proof.publicVerified, false);
  }
});

test('failed deletion retains cleanup state without exposing raw response', async t => {
  const f = await fixture(t, { item: { id: '123', isSlideshow: false, text: ' 캡션 📍\n ' }, brokenDelete: true });
  const result = await call(f, 0);
  assert.deepEqual([result.ended, result.cleaned, result.ok], [true, false, false]);
  assert.deepEqual(Object.keys(result.value.state.run).sort(), ['defaultDatasetId', 'defaultKeyValueStoreId',
    'defaultRequestQueueId', 'id', 'status']);
  const deletes = f.recorded.filter(request => request.url.pathname === '/v2/datasets/data123');
  assert.equal(deletes.length, 2);
});

test('crossing the last permitted start during the public lookup blocks the Actor POST', async t => {
  const f = await fixture(t, { accountValidFor: 480_000, rightsValidFor: 110_000, advanceAfterPublic: 130_000 });
  const outcome = await call(f, 0);
  assert.deepEqual(outcome, { ended: true, cleaned: true, chargedMicrousd: 0, ok: false, public: true, rights: false });
  assert.deepEqual(f.recorded.map(request => request.url.pathname), ['/oembed']);
  const proof = JSON.parse(readFileSync(join(f.dir, 'sample-1.json'), 'utf8'));
  assert.equal(proof.createAttempts, 0);
});

test('expired rights block new runs, and emergency cleanup cannot cross the evidence window', async t => {
  for (const expiry of [{ advance: 60_000, canClean: true }, { advance: 1_000_000, canClean: false }]) {
    const f = await fixture(t, { rightsValidFor: 50_000 });
    f.advanceClock(expiry.advance);
    await assert.rejects(call(f, 0));
    assert.equal(f.recorded.length, 0);

    const result = await f.adapter.cleanup({
      provider: 'apify', credential: f.credential, policy: f.policy, deadlineNs: budget(),
      response: { value: { confirmed: true, state: {
        run: run(), aborted: false, cleanupPolls: 0,
        deletes: [0, 0, 0, 0], deleted: [false, false, false, false],
        cleanupDeadlineNs: process.hrtime.bigint() + 15_000_000_000n
      } } }
    });
    assert.deepEqual(result, { ended: expiry.canClean, cleaned: expiry.canClean, chargedMicrousd: 0,
      originalChargedMicrousd: expiry.canClean ? 0 : null });
    assert.deepEqual(f.recorded.map(request => request.method), expiry.canClean ? ['DELETE', 'DELETE', 'DELETE', 'DELETE'] : []);
  }
});

test('exact caption and type, absent cover, duplicate item and non-TikTok CDN are distinct', () => {
  const sample = { type: 'photo', url: 'https://www.tiktok.com/@synthetic/video/124', caption: '  ☕\n' };
  const item = itemFor(sample);
  assert.equal(compareSample([item], sample).cover, 'valid');
  assert.equal(compareSample([{ ...item, text: '☕\n' }], sample).captionMatches, false);
  assert.equal(compareSample([{ ...item, isSlideshow: false }], sample).typeMatches, false);
  assert.equal(compareSample([{ ...item, videoMeta: {} }], sample).cover, 'absent');
  assert.equal(compareSample([{ ...item, videoMeta: { coverUrl: 'https://tiktokcdn-us.com.invalid/x' } }], sample).cover, 'invalid');
  assert.equal(compareSample([item, item], sample).resultShapeValid, false);
});
