import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, realpathSync, writeFileSync, rmSync, chmodSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { proofDigest, confirmHttpProof } from './pilot-proof.mjs';

const observed = { campaign: '00000000-0000-4000-8000-000000000001', jobSeq: 7, profile: 'QUALITY_V2',
  owner: '00000000-0000-4000-8000-000000000002', job: '00000000-0000-4000-8000-000000000003',
  proof: 'synthetic-invalid-proof', candidate: 'synthetic-candidate', eligible: true };
test('proof digest matches the Java wire vector and separates nullable values', () => {
  assert.equal(proofDigest(observed), '76113b9966afcc03362066a337ff6c04ea859dc427a592f1dc3c1161fc8de18c');
  assert.notEqual(proofDigest({ ...observed, proof: null, candidate: '' }), proofDigest({ ...observed, proof: '', candidate: null }));
});
test('actual HTTP invalid proof is a matched failed proof, while changed body or owner fails closed', () => {
  const directory = realpathSync(mkdtempSync(join(tmpdir(), 'pinpop-w1-proof-'))), path = join(directory, 'proof-7.json');
  try {
    for (const profile of ['LEGACY_V1', 'QUALITY_V2']) {
      const value = { ...observed, profile };
      writeFileSync(path, JSON.stringify({ version: 1, campaign: value.campaign, jobSeq: value.jobSeq, profile,
        eligible: true, proof: 'proof-failed', digest: proofDigest(value) }), { mode: 0o600 });
      assert.deepEqual(confirmHttpProof(directory, value), { proof: 'proof-failed', eligible: true });
      for (const changed of [{ proof: 'altered' }, { candidate: 'altered' }, { owner: value.job }, { job: value.owner },
        { campaign: value.owner }, { profile: profile === 'QUALITY_V2' ? 'LEGACY_V1' : 'QUALITY_V2' }, { eligible: false }])
        assert.throws(() => confirmHttpProof(directory, { ...value, ...changed }));
    }
    chmodSync(path, 0o644); assert.throws(() => confirmHttpProof(directory, observed));
    rmSync(path); assert.throws(() => confirmHttpProof(directory, observed));
  } finally { rmSync(directory, { recursive: true, force: true }); }
});
