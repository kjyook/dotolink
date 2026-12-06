import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';

if (process.argv.length !== 5) {
  console.error('usage: legacy-compatibility.mjs <root> <comparison-base> <artifact-path>');
  process.exit(2);
}
const [root, base, path] = process.argv.slice(2);
const candidatePath = join(root, path);

function baseBytes() {
  const result = spawnSync('git', ['show', `${base}:${path}`], { cwd: root, encoding: null });
  return result.status === 0 ? result.stdout : null;
}

function candidateBytes() {
  try {
    return readFileSync(candidatePath);
  } catch (error) {
    if (error?.code === 'ENOENT') return null;
    throw error;
  }
}

const legacyHeadings = new Set([
  '## Scope Amendments',
  '## Branch Impact Projections',
  '## Verification Digest',
  '## Projected Evidence',
]);

function extract(source) {
  if (source === null) return [];
  const lines = [];
  let start = 0;
  for (let index = 0; index < source.length; index += 1) {
    if (source[index] === 10) {
      lines.push({ start, end: index + 1, text: source.subarray(start, index).toString('utf8').replace(/\r$/, '') });
      start = index + 1;
    }
  }
  if (start < source.length) {
    lines.push({ start, end: source.length, text: source.subarray(start).toString('utf8').replace(/\r$/, '') });
  }

  let fence = null;
  let verificationPlan = false;
  const visible = [];
  for (const line of lines) {
    if (fence) {
      const escaped = fence.char === '`' ? '`' : '~';
      if (new RegExp(`^ {0,3}${escaped}{${fence.length},}[ \\t]*$`).test(line.text)) fence = null;
      continue;
    }
    const opening = line.text.match(/^ {0,3}(`{3,}|~{3,})/);
    if (opening) {
      fence = { char: opening[1][0], length: opening[1].length };
      continue;
    }
    const isH2 = /^##(?:[ \t]+|$)/.test(line.text);
    if (isH2) verificationPlan = line.text === '## Verification Plan';
    visible.push({ ...line, isH2, verificationPlan });
  }

  const records = [];
  for (let index = 0; index < visible.length; index += 1) {
    const line = visible[index];
    if (line.verificationPlan
        && (line.text.startsWith('- Freshness mode:') || line.text.startsWith('- Branch impact mode:'))) {
      records.push({ start: line.start, kind: 'line', bytes: source.subarray(line.start, line.end) });
    }
    if (line.isH2 && legacyHeadings.has(line.text)) {
      let end = source.length;
      for (let next = index + 1; next < visible.length; next += 1) {
        if (visible[next].isH2) {
          end = visible[next].start;
          break;
        }
      }
      records.push({ start: line.start, kind: 'section', bytes: source.subarray(line.start, end) });
    }
  }
  return records.sort((left, right) => left.start - right.start)
    .map(({ kind, bytes }) => `${kind}:${bytes.length}:${bytes.toString('base64')}`);
}

try {
  const before = extract(baseBytes());
  const after = extract(candidateBytes());
  if (before.length !== after.length || before.some((record, index) => record !== after[index])) {
    console.error(`error: ${path}: legacy compatibility records must remain byte-identical to ${base}`);
    process.exit(1);
  }
} catch (error) {
  console.error(`error: ${path}: legacy compatibility comparison failed: ${error.message}`);
  process.exit(1);
}
