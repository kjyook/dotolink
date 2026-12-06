import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { bindingDigest, checkInput, verifyAccount } from './pilot-preflight.mjs';

test('input gate is canonical, rights-bounded and counts route aliases once', () => {
  const psql = { path: '/fixture/psql', sha256: 'b'.repeat(64) };
  const config = { version: 2, runtime: { artifacts: [{ path: '/bin/ps', sha256: 'a'.repeat(64) }, psql] },
    targets: { application: `pinpop-w1-app:v1:1234567890123456789:16384:${bindingDigest(psql)}:${'c'.repeat(64)}` } };
  const value = { url: 'https://www.instagram.com/p/Fixture01/', rightsReference: 'synthetic-rights',
    rightsExpiresAt: new Date(Date.now() + 60000).toISOString() };
  assert.deepEqual(checkInput(value, config), checkInput({ ...value, url: value.url.replace('/p/', '/reel/') }, config));
  for (const url of [value.url + '?img_index=1', 'https://evil.invalid/p/Fixture01/', value.url.replace('Fixture01', '%46ixture01')])
    assert.throws(() => checkInput({ ...value, url }, config));
  assert.throws(() => checkInput({ ...value, rightsExpiresAt: new Date(Date.now() - 1).toISOString() }, config));
});

test('reviewed identity binds exact credential, policy, immutable facts and validity; flags alone cannot authorize', async () => {
  const credential = 'synthetic-key';
  const policy = { profile: 'synthetic-profile', eligibility: 'synthetic-reviewed-eligibility', identity: { method: 'reviewed-binding',
    endpoint: 'reviewed-binding-digest', responseFields: ['scope', 'profile', 'eligible', 'retentionVerified', 'externalUsageKnown',
      'noOverageVerified', 'availableMicrousd', 'availableCalls', 'availableConcurrency'] }, limits: { concurrency: 1 } };
  const evidence = { version: 1, provider: 'apify', credentialSha256: createHash('sha256').update(credential).digest('hex'),
    eligibilityReference: policy.eligibility, verifiedAt: new Date(Date.now() - 1000).toISOString(),
    validUntil: new Date(Date.now() + 25 * 3600000).toISOString(), policySha256: bindingDigest(policy),
    httpAdditionalChargeZeroVerified: true, actorHardCapVerified: true, actorNoOverageVerified: true,
    scope: 'synthetic-account', profile: policy.profile, eligible: true, retentionVerified: true, externalUsageKnown: true,
    noOverageVerified: true, availableMicrousd: 1000000, availableCalls: 20000, availableConcurrency: 1 };
  policy.identity.endpoint = `sha256:${bindingDigest(evidence)}`;
  const args = () => ({ provider: 'apify', credential: JSON.stringify({ credential, accountEvidence: evidence }),
    policy, deadlineNs: process.hrtime.bigint() + 1_000_000_000n });
  assert.equal((await verifyAccount(args())).scope, evidence.scope);
  const coreArguments = args(); delete coreArguments.deadlineNs;
  assert.equal((await verifyAccount(coreArguments)).scope, evidence.scope);
  await assert.rejects(verifyAccount({ ...args(), credential: JSON.stringify({ credential: 'other-key', accountEvidence: evidence }) }));
  await assert.rejects(verifyAccount({ ...args(), policy: { ...policy, limits: { concurrency: 2 } } }));
  await assert.rejects(verifyAccount({ ...args(), deadlineNs: process.hrtime.bigint() - 1n }));
  for (const field of ['externalUsageKnown', 'noOverageVerified', 'actorHardCapVerified']) {
    const denied = { ...evidence, [field]: false };
    await assert.rejects(verifyAccount({ ...args(), credential: JSON.stringify({ credential, accountEvidence: denied }),
      policy: { ...policy, identity: { ...policy.identity, endpoint: `sha256:${bindingDigest(denied)}` } } }));
  }
});

test('paid Gemini requires exact tariff and positive reserved charges, without inventing no-overage', async () => {
  const key = 'synthetic-paid-key';
  const profile = 'gemini-3.5-flash-lite-standard-usd-0.30-0.03-2.50-v1';
  const policy = { profile, eligibility: 'synthetic-paid-project-review', identity: { method: 'reviewed-binding',
    endpoint: 'reviewed-binding-digest', responseFields: ['scope','profile','eligible','retentionVerified','externalUsageKnown',
      'noOverageVerified','availableMicrousd','availableCalls','availableConcurrency'] },
    callCostMicrousd: 335053, callChargedMicrousd: 335053, controlChargedMicrousd: 0,
    limits: { concurrency: 1, chargedMicrousd: 167526500 } };
  const evidence = { version: 1, provider: 'gemini', credentialSha256: createHash('sha256').update(key).digest('hex'),
    eligibilityReference: policy.eligibility, verifiedAt: new Date(Date.now()-1000).toISOString(),
    validUntil: new Date(Date.now()+25*3600000).toISOString(), policySha256: bindingDigest(policy),
    httpAdditionalChargeZeroVerified: false, actorHardCapVerified: false, actorNoOverageVerified: false,
    scope: 'synthetic-paid-project', profile, eligible: true, retentionVerified: true, externalUsageKnown: true,
    noOverageVerified: false, availableMicrousd: 167526500, availableCalls: 1000, availableConcurrency: 1 };
  const args = (p = policy, e = evidence) => ({ provider: 'gemini', policy: { ...p,
    identity: { ...p.identity, endpoint: `sha256:${bindingDigest(e)}` } },
    credential: JSON.stringify({ credential: key, accountEvidence: e }) });
  assert.equal((await verifyAccount(args())).noOverageVerified, false);
  for (const patch of [{ callChargedMicrousd: 0 }, { callChargedMicrousd: 335052 }, { callCostMicrousd: 0 }, { profile: 'unreviewed-price' },
    { controlChargedMicrousd: 1 }, { limits: { concurrency: 1, chargedMicrousd: 0 } }]) {
    const p = { ...policy, ...patch }, e = { ...evidence, profile: p.profile, policySha256: bindingDigest(p) };
    await assert.rejects(verifyAccount(args(p, e)));
  }
  const e = { ...evidence, httpAdditionalChargeZeroVerified: true };
  await assert.rejects(verifyAccount(args(policy, e)));
  await assert.rejects(verifyAccount({ ...args(), provider: 'kakao' }));
});
