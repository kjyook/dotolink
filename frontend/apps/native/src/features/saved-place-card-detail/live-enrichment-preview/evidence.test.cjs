const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const evidence = require('./evidence.cjs');
const response = texts => ({enrichment: {status: 'PARTIAL', keywords: texts.map(text => ({text}))}});

test('summary waits for real photo verification before capture', async () => {
 const order = []; let release;
 const ready = new Promise(resolve => {release = resolve;});
 const result = evidence.captureSummary([{id: 'photo'}], async () => {order.push('waiting'); await ready; order.push('decoded'); return {sha256: 'actual-observation'};}, async () => order.push('captured'));
 assert.deepEqual(order, ['waiting']); release();
 assert.deepEqual(await result, {sha256: 'actual-observation'});
 assert.deepEqual(order, ['waiting', 'decoded', 'captured']);
});
test('decode failure cannot produce a successful summary', async () => {
 let captured = false;
 await assert.rejects(evidence.captureSummary([{}], async () => {throw new Error('decode failed');}, async () => {captured = true;}));
 assert.equal(captured, false);
});
test('zero photos require no manufactured photo', async () => {
 let captured = false;
 assert.equal(await evidence.captureSummary([], async () => {throw new Error('must not call');}, async () => {captured = true;}), null);
 assert.equal(captured, true);
});
test('legitimate empty keywords and required-positive cases are distinct', () => {
 assert.deepEqual(evidence.assertKeywords(response([]), ''), {count: 0, displayed: 0});
 assert.throws(() => evidence.assertKeywords(response([]), '', true));
 assert.deepEqual(evidence.assertKeywords(response(['조용한 평일','#야외석','주말 대기','추가 특징']), '#조용한 평일 · #야외석 · #주말 대기', true), {count: 4, displayed: 3});
 assert.throws(() => evidence.assertKeywords(response(['실제 특징']), '#다른 특징', true));
 assert.throws(() => evidence.assertKeywords(response(['실제 특징']), '#실제 특징', 'yes'));
});
for (const [verification, cleanup, expected] of [['PASS','PASS','PASS'], ['PASS','FAILED','FAILED'], ['FAILED','PASS','FAILED'], ['FAILED','FAILED','FAILED']]) {
 test(`product ${verification} / cleanup ${cleanup} => ${expected}`, async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pinpop-preview-evidence-'));
  try {
   const report = {result: verification, cases: [{case: 'fixture', result: verification}]};
   const final = await evidence.finishEvidence(dir, report, async () => {
    assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'native-verification.json'), 'utf8')), report);
    if (cleanup === 'FAILED') throw new Error('closed acknowledgement unavailable');
    return {confirmed: true};
   });
   assert.equal(final.result, expected);
   assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'native-verification.json'), 'utf8')).result, verification);
   assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'native-cleanup.json'), 'utf8')).result, cleanup);
   assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'native-preview.json'), 'utf8')).result, expected);
   assert.equal(fs.readdirSync(dir).some(name => name.startsWith('.browser-cleanup-')), false);
  } finally {fs.rmSync(dir, {recursive: true, force: true});}
 });
}
test('unconfirmed cleanup is failure, not a successful empty return', async () => {
 const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pinpop-preview-evidence-'));
 try {const final = await evidence.finishEvidence(dir, {result: 'PASS'}, async () => undefined); assert.equal(final.result, 'FAILED');}
 finally {fs.rmSync(dir, {recursive: true, force: true});}
});
test('an evidence write failure still runs cleanup and remains a failure', async () => {
 const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'pinpop-preview-evidence-')); let cleaned = false;
 try {
  fs.writeFileSync(path.join(dir, 'native-verification.json'), 'existing evidence');
  await assert.rejects(evidence.finishEvidence(dir, {result: 'PASS'}, async () => {cleaned = true; return {confirmed: true};}));
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'native-preview.json'), 'utf8')).result, 'FAILED');
  assert.equal(cleaned, true); assert.equal(fs.readFileSync(path.join(dir, 'native-verification.json'), 'utf8'), 'existing evidence');
 } finally {fs.rmSync(dir, {recursive: true, force: true});}
});

test('missing callback and malformed sidecars fail, legitimate missing sidecars remain fallback', () => {
 assert.throws(()=>evidence.assertSelection({selectedImageId:'a',selectionEvents:[]},'a'),/CALLBACK/);
 assert.throws(()=>evidence.assertSelection({selectedImageId:'a'},'a'),/CALLBACK/);
 evidence.assertSelection({selectedImageId:'a',selectionEvents:['a']},'a');
 evidence.assertStructured({});
 assert.throws(()=>evidence.assertStructured({},true),/SIDECAR/);
 assert.throws(()=>evidence.assertStructured({fieldSummaries:{MENU:{text:{wrong:'shape'}}}}),/SUMMARY/);
 assert.throws(()=>evidence.assertStructured({practicalDetails:{PRICE:[{factId:'a',menuName:'커피',priceText:6000}]}}),/DETAIL/);
});
