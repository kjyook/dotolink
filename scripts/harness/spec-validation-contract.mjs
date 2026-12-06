import { readFileSync, realpathSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });
export const TARGETS = ['backend', 'frontend', 'harness', 'native', 'repository', 'shared', 'web'];
const MARKER = 'Validation contract: spec-impact-v1';
const HEADER = '| Phase | Work ID | Targets |';
export function decode(source) { return typeof source === 'string' ? source : decoder.decode(source); }

// Preserve line positions while excluding fenced examples from declaration authority.
export function visibleLines(source) {
  let fence = null;
  return decode(source).split('\n').map((line) => {
    if (fence) {
      if (new RegExp(`^ {0,3}${fence[0]}{${fence.length},}[ \\t]*$`).test(line)) fence = null;
      return '';
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) { fence = opening[1]; return ''; }
    return line;
  });
}
export function metadataField(source, key) {
  const lines = decode(source).split('\n');
  const end = lines.findIndex((line) => /^##(?:\s|$)/.test(line));
  return lines.slice(0, end < 0 ? lines.length : end)
    .find((line) => line.startsWith(`${key}: `))?.slice(key.length + 2) || '';
}
export function sectionLines(source, heading) {
  const lines = visibleLines(source);
  const starts = lines.flatMap((line, index) => line === heading ? [index] : []);
  if (starts.length !== 1) throw new Error(`${heading} must occur exactly once`);
  const start = starts[0] + 1;
  const end = lines.findIndex((line, index) => index >= start && /^##(?:\s|$)/.test(line));
  return lines.slice(start, end < 0 ? lines.length : end);
}
function paidRequire(ok, message) { if (!ok) throw new Error(message); }
// Missing declarations never opt a historical Approved spec into paid execution.
export function parsePaidPilotOptIn(source, liveIds) {
  const candidates = visibleLines(source).filter((line) => /^\s*Paid pilot work items\s*:/.test(line));
  if (!candidates.length) return [];
  const lines = sectionLines(source, '## Requirements');
  paidRequire(candidates.length === 1 && lines.includes(candidates[0]), 'paid pilot declaration must occur once inside Requirements');
  const declaration = candidates[0];
  paidRequire(declaration.startsWith('Paid pilot work items: '), 'invalid paid pilot declaration');
  const csv = declaration.slice('Paid pilot work items: '.length);
  if (csv === 'none') return [];
  const ids = csv.split(', ');
  paidRequire(ids.every((id) => /^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(id) && liveIds.includes(id))
    && JSON.stringify(ids) === JSON.stringify([...new Set(ids)].sort()), 'paid pilot declaration must list sorted unique live Work IDs');
  return ids;
}


function declarationLines(source) {
  return visibleLines(source).filter((line) => /^\s*Validation contract\s*:/.test(line)
    || /^\s*\|\s*Phase\s*\|\s*Work ID\s*\|\s*Targets\s*\|/.test(line));
}

export function parseValidationContract(source, works, { draft = false } = {}) {
  const declarations = declarationLines(source);
  if (declarations.length === 0) return null;
  if (declarations.length !== 2 || declarations[0] !== MARKER || declarations[1] !== HEADER) {
    throw new Error('validation declaration requires one exact spec-impact-v1 marker and target table');
  }
  const lines = sectionLines(source, '## Verification Plan');
  const marker = lines.indexOf(MARKER), header = lines.indexOf(HEADER);
  if (marker < 0 || header <= marker || lines[header + 1] !== '| --- | --- | --- |') {
    throw new Error('validation declaration must be inside the canonical Verification Plan');
  }
  const rows = [];
  let tableEnd = header + 2;
  for (; tableEnd < lines.length && /^\s*\|/.test(lines[tableEnd]); tableEnd += 1) {
    const index = tableEnd;
    const match = lines[index].match(/^\| (work|closure) \| ([a-z0-9]+(?:-[a-z0-9]+)*|N\/A) \| ([^|]+) \|$/);
    if (!match) throw new Error('malformed validation target row');
    const [, phase, id, csv] = match;
    if ((phase === 'closure') !== (id === 'N/A')) throw new Error('invalid validation phase/work ID');
    const targets = csv.split(', ');
    const incomplete = draft && csv === 'TODO';
    if (!incomplete && (targets.join(', ') !== csv
        || JSON.stringify(targets) !== JSON.stringify([...new Set(targets)].sort())
        || (csv !== 'none' && targets.some((target) => !TARGETS.includes(target))))) {
      throw new Error('validation targets must be a sorted unique closed CSV, or none alone');
    }
    if (rows.some((row) => row.phase === phase && row.id === id)) throw new Error('duplicate validation target row');
    rows.push({ phase, id, targets: csv === 'none' || incomplete ? [] : targets, incomplete });
  }
  if (lines.some((line, index) => (index < header || index >= tableEnd) && /^\s*\|\s*(work|closure)\s*\|/.test(line))) {
    throw new Error('validation row occurs outside the canonical table');
  }
  const live = works.filter((work) => work.status !== 'Superseded').map((work) => work.id).sort();
  const workRows = rows.filter((row) => row.phase === 'work').map((row) => row.id).sort();
  if (workRows.some((id) => !live.includes(id) && (!draft || works.some((work) => work.id === id)
      || !rows.find((row) => row.phase === 'work' && row.id === id).incomplete))) throw new Error('validation row references unknown or Superseded work');
  const complete = JSON.stringify(live) === JSON.stringify(workRows)
    && rows.filter((row) => row.phase === 'closure').length === 1 && !rows.some((row) => row.incomplete);
  if (!draft && !complete) throw new Error('validation table must cover every live work and exactly one closure');
  return { contract: 'spec-impact-v1', rows, complete };
}

function gitBytes(root, ref, path) {
  try { return execFileSync('git', ['show', ref === 'index' ? `:${path}` : `${ref}:${path}`],
    { cwd: root, env: { ...process.env, GIT_NO_REPLACE_OBJECTS: '1' }, maxBuffer: 16 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] }); }
  catch (cause) {
    // Absence cannot grant legacy authority. Existing component gates diagnose ref/source failures.
    if (cause.status !== undefined) return null;
    throw cause;
  }
}
export function workRecords(root, specPath, source, snapshot = 'current') {
  const ids = sectionLines(source, '## Work Items').flatMap((line) => {
    const match = line.match(/^- `([a-z0-9]+(?:-[a-z0-9]+)*)`$/);
    return match ? [match[1]] : [];
  });
  if (ids.length !== new Set(ids).size) throw new Error('duplicate declared Work ID');
  return ids.map((id) => {
    const path = `${dirname(specPath)}/work-items/${id}.md`;
    const bytes = snapshot === 'current' ? readFileSync(join(root, path)) : gitBytes(root, snapshot, path);
    if (bytes === null) throw new Error(`missing declared work: ${path}`);
    const source = decode(bytes), status = metadataField(source, 'Status');
    if (!['Planned', 'Implemented', 'Merged', 'Superseded'].includes(status)) throw new Error(`invalid work status: ${path}`);
    return { id, path, status, source };
  });
}

// One base-relative compatibility policy for schema, lifecycle and selection.
// No-marker Approved plans keep their old execution obligations. Draft/Ready
// bytes can remain inert in the corpus, but cannot acquire first-approval authority.
export function validateSpecDeclaration(root, specPath, base, { source, works } = {}) {
  const bytes = source === undefined ? readFileSync(join(root, specPath)) : Buffer.from(source);
  const text = decode(bytes), status = metadataField(text, 'Status');
  // Historical specs without this opt-in keep their inert legacy shape; some
  // pre-v2 snapshots never had a Work Items section at all.
  if (visibleLines(text).some((line) => /^\s*Paid pilot work items\s*:/.test(line))) {
    const declaredWorks = works || workRecords(root, specPath, text);
    parsePaidPilotOptIn(text, declaredWorks.filter((work) => work.status !== 'Superseded').map((work) => work.id));
  }
  const before = base ? gitBytes(root, base, specPath) : null;
  const oldHasDeclaration = before !== null && declarationLines(before).length !== 0;
  const hasDeclaration = declarationLines(text).length !== 0;
  if (!hasDeclaration) {
    if (oldHasDeclaration) throw new Error('validation declaration cannot be removed or downgraded to legacy');
    const oldStatus = before === null ? '' : metadataField(before, 'Status');
    if (oldStatus === 'Approved' && ['Approved', 'Implemented', 'Reviewed'].includes(status)) return null;
    if (['Draft', 'Ready'].includes(status) && status === oldStatus && before.equals(bytes)
        && ['HEAD', 'index'].every((ref) => gitBytes(root, ref, specPath)?.equals(before))
        && readFileSync(join(root, specPath)).equals(before)) return null;
    throw new Error('new or changed planning/approval requires spec-impact-v1 declaration');
  }
  return parseValidationContract(text, works || workRecords(root, specPath, text), { draft: status === 'Draft' });
}

export function mutableProjection(source, allowedFields, allowedSections) {
  const lines = source.split('\n');
  const result = [];
  let skippedSection = null;
  let metadata = true;
  let fence = null;
  for (const line of lines) {
    if (fence) {
      if (!skippedSection) result.push(line);
      if (new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`).test(line)) fence = null;
      continue;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { character: opening[1][0], length: opening[1].length };
      if (!skippedSection) result.push(line);
      continue;
    }
    if (/^##(?:[ \t]+|$)/.test(line)) {
      metadata = false;
      skippedSection = allowedSections.has(line) ? line : null;
      result.push(line);
      if (skippedSection) result.push('<allowed-section>');
      continue;
    }
    if (skippedSection) continue;
    const separator = line.indexOf(': ');
    if (metadata && separator > 0 && allowedFields.has(line.slice(0, separator))) {
      result.push(`${line.slice(0, separator)}: <allowed-field>`);
    } else {
      result.push(line);
    }
  }
  return result.join('\n');
}

function normalizeAcceptanceCheckboxes(source) {
  const lines = source.split('\n');
  let inAcceptance = false;
  let fence = null;
  return lines.map((line) => {
    if (fence) {
      if (new RegExp(`^ {0,3}${fence.character}{${fence.length},}[ \\t]*$`).test(line)) fence = null;
      return line;
    }
    const opening = line.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { character: opening[1][0], length: opening[1].length };
      return line;
    }
    if (/^##(?:[ \t]+|$)/.test(line)) inAcceptance = line === '## Acceptance Criteria';
    return inAcceptance ? line.replace(/^- \[[ xX]\] (AC\d+)/, '- [ ] $1') : line;
  }).join('\n');
}

export function specContract(source) {
  const allowedFields = new Set(['Status', 'Implementation ref', 'Review result', 'Reviewed by', 'Reviewed at']);
  const allowedSections = new Set(['## Verification Results', '## Verification Review']);
  return mutableProjection(normalizeAcceptanceCheckboxes(source), allowedFields, allowedSections);
}

if (process.argv[1] && process.argv[1] !== '-' && fileURLToPath(import.meta.url) === realpathSync(process.argv[1])) {
  if (process.argv.length !== 5) {
    console.error('usage: spec-validation-contract.mjs <root> <base> <spec-path>');
    process.exit(2);
  }
  try {
    const [root, base, path] = process.argv.slice(2);
    validateSpecDeclaration(root, relative(root, join(root, path)), base);
  } catch (cause) { console.error(`error: ${cause.message}`); process.exit(1); }
}
