const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {execFileSync} = require('node:child_process');
const {digest} = require('./browser-observations.cjs');
const root = path.resolve(__dirname,'../../../../../../..');
const git = (...args) => execFileSync('git',args,{cwd:root,encoding:'utf8'}).trim();
function artifacts(name) {
 const dir=path.join(root,'backend/build',name), raw=fs.readFileSync(path.join(dir,'manifest.json')), manifest=JSON.parse(raw);
 assert.equal(manifest.sourceDirty,false,'Backend artifact producer must be clean');
 assert.equal(git('status','--porcelain','--untracked-files=all'),'','run from a clean source snapshot');
 // Evidence-only commits may follow the source that produced these exact artifacts.
 git('merge-base','--is-ancestor',manifest.sourceSha,'HEAD');
 const changed=git('diff','--name-only',manifest.sourceSha,'HEAD').split('\n').filter(Boolean);
 assert.ok(changed.every(f=>['docs/specs/features/naver-enrichment-output-polish/work-items/repair-native-gallery-preview.md','docs/specs/features/naver-output-contract-recovery/work-items/recover-enrichment-output-contract.md'].includes(f)),'source changed since Backend artifacts');
 const files=new Map();
 for(const [file,hash] of Object.entries(manifest.files)) {
  assert.match(file,/^(?:[a-z-]+\.json|[0-9a-f-]+\.webp)$/);
  const bytes=fs.readFileSync(path.join(dir,file));assert.equal(digest(bytes),hash,file);files.set(file,bytes);
 }
 return {manifest,files,manifestSha256:digest(raw),json:file=>JSON.parse(files.get(file))};
}
module.exports={artifacts};
