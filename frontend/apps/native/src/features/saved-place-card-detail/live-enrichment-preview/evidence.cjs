const fs = require('node:fs');
const path = require('node:path');

// The oracle reads the actual owner response; it never supplies replacement keywords.
function keywordLine(response) {
 const graph = response?.enrichment?.graph ?? response?.enrichment;
 const keywords = graph && ['READY', 'PARTIAL'].includes(graph.status) ? graph.keywords : [];
 if (!Array.isArray(keywords) || keywords.some(value => typeof value?.text !== 'string')) throw new Error('Invalid owner keywords');
 return {count: keywords.length, line: keywords.slice(0, 3).map(value => value.text.startsWith('#') ? value.text : '#' + value.text).join(' · ')};
}
function assertKeywords(response, displayedLine, requireKeywords = false) {
 if (typeof requireKeywords !== 'boolean') throw new Error('Invalid positive keyword requirement');
 const expected = keywordLine(response);
 if (requireKeywords && !expected.count) throw new Error('Required positive keywords missing');
 if (expected.line !== displayedLine) throw new Error('Displayed representative keywords differ');
 return {count: expected.count, displayed: Math.min(expected.count, 3)};
}
function assertSelection(current, imageId) {
 if (current?.selectedImageId !== imageId || current?.selectionEvents?.at(-1) !== imageId) throw new Error('PHOTO_SELECTION_CALLBACK_MISMATCH');
}
function assertStructured(value, required = false) {
 for (const field of ['MENU','PRICE','BUSINESS_HOURS','PARKING']) {
  const summary=value.fieldSummaries?.[field], rows=value.practicalDetails?.[field];
  if (required && (!summary || !rows?.length)) throw new Error('POSITIVE_SIDECAR_MISSING');
  if (summary && (typeof summary.text!=='string' || !summary.text.trim())) throw new Error('INVALID_SUMMARY');
  if (rows && (!Array.isArray(rows) || rows.some(row => typeof row.factId!=='string' ||
   (field==='MENU' ? typeof row.menuName!=='string' : field==='PRICE' ? typeof row.menuName!=='string' || typeof row.priceText!=='string' : typeof row.label!=='string' || typeof row.value!=='string')))) throw new Error('INVALID_DETAIL');
 }
}
async function captureSummary(photos, verifyPhoto, capture) {
 const first = photos.length ? await verifyPhoto(photos[0]) : null;
 await capture();
 return first;
}
function overallResult(verification, cleanup) {
 return verification === 'PASS' && cleanup === 'PASS' ? 'PASS' : 'FAILED';
}
async function finishEvidence(output, report, cleanup) {
 const write = (name, value) => fs.writeFileSync(path.join(output, name), JSON.stringify(value, null, 2) + '\n', {flag: 'wx', mode: 0o600});
 let evidenceError;
 try {write('native-verification.json', report);} catch (error) {evidenceError = error;}
 let closing = {result: 'FAILED', reason: 'BROWSER_CLEANUP_UNCONFIRMED'};
 try {
  const stopped = await cleanup();
  if (stopped?.confirmed === true) closing = {result: 'PASS', reason: null};
 } catch (_) { /* Retain product evidence even when process-owner cleanup throws. */ }
 const final = {...report, verificationResult: report.result, cleanup: closing, result: evidenceError ? 'FAILED' : overallResult(report.result, closing.result)};
 write('native-cleanup.json', closing);
 write('native-preview.json', final);
 if (evidenceError) throw evidenceError;
 return final;
}
module.exports = {assertSelection, assertStructured, keywordLine, assertKeywords, captureSummary, overallResult, finishEvidence};
