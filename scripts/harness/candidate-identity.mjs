import { createHash } from 'node:crypto';
import { lstatSync, readFileSync, readlinkSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';

if (process.argv.length !== 7) {
  console.error('usage: candidate-identity.mjs <output> <trusted-endpoint-input> <expected-endpoint> <expected-head> <expected-trusted-main|->');
  process.exit(2);
}

const [output, trustedEndpointInput, expectedEndpoint, expectedHead, expectedTrustedMain] = process.argv.slice(2);

function git(args, encoding = 'utf8', allowedStatuses = [0]) {
  const result = spawnSync('git', args, { encoding, maxBuffer: 64 * 1024 * 1024 });
  if (result.error || result.signal || !allowedStatuses.includes(result.status)
    || (result.status !== 0 && result.stdout.length !== 0)) {
    const reason = result.error ? 'spawn/buffer error' : result.signal ? 'signal' : 'nonzero exit';
    console.error(`error: git identity command failed (${reason})`);
    process.exit(1);
  }
  return result.stdout;
}

function sha256(value) {
  return createHash('sha256').update(value).digest('hex');
}

function graphControlState() {
  const controls = {};
  for (const [name, gitPath, mustBeEmpty] of [
    ['grafts', 'info/grafts', true],
    ['shallow', 'shallow', false],
  ]) {
    const path = git(['rev-parse', '--git-path', gitPath]).trim();
    try {
      const stat = lstatSync(path);
      if (!stat.isFile() || stat.isSymbolicLink()) {
        console.error(`error: Git graph control must be a regular file: ${name}`);
        process.exit(1);
      }
      const content = readFileSync(path);
      if (mustBeEmpty && content.length !== 0) {
        console.error('error: legacy Git grafts are not allowed');
        process.exit(1);
      }
      controls[name] = {
        exists: true,
        mode: stat.mode & 0o111 ? '100755' : '100644',
        hash: sha256(content),
      };
    } catch (cause) {
      if (cause?.code !== 'ENOENT') throw cause;
      controls[name] = { exists: false };
    }
  }
  return controls;
}

const graphBefore = graphControlState();

function assertEndpoints() {
  const endpoint = git(['rev-parse', '--verify', `${trustedEndpointInput}^{commit}`]).trim();
  const head = git(['rev-parse', 'HEAD']).trim();
  if (endpoint !== expectedEndpoint || head !== expectedHead) {
    console.error('error: trusted endpoint or HEAD drifted before candidate snapshot');
    process.exit(1);
  }
  if (expectedTrustedMain !== '-') {
    const trustedMain = git(['rev-parse', '--verify', 'refs/remotes/origin/main^{commit}']).trim();
    if (trustedMain !== expectedTrustedMain) {
      console.error('error: trusted main ref drifted before candidate snapshot');
      process.exit(1);
    }
  }
}

assertEndpoints();

const indexStateRaw = git(['ls-files', '--stage', '-v', '-z'], null);
if (indexStateRaw.length > 0 && indexStateRaw[indexStateRaw.length - 1] !== 0) {
  console.error('error: index identity stream is not NUL terminated');
  process.exit(1);
}
const indexStateRecords = indexStateRaw.length === 0
  ? []
  : indexStateRaw.subarray(0, indexStateRaw.length - 1).toString('utf8').split('\0');
for (const record of indexStateRecords) {
  const tag = record[0];
  if (tag === 'S' || /[a-z]/.test(tag)) {
    console.error('error: assume-unchanged and skip-worktree entries are not allowed');
    process.exit(1);
  }
}

const untrackedRaw = git(['ls-files', '--others', '--exclude-standard', '-z'], null);
if (untrackedRaw.length > 0 && untrackedRaw[untrackedRaw.length - 1] !== 0) {
  console.error('error: untracked identity stream is not NUL terminated');
  process.exit(1);
}
const untrackedPaths = untrackedRaw.length === 0
  ? []
  : untrackedRaw.subarray(0, untrackedRaw.length - 1).toString('utf8').split('\0');
const untracked = [];
for (const path of untrackedPaths.sort()) {
  const stat = lstatSync(path);
  if (stat.isFile()) {
    untracked.push({
      path,
      type: 'file',
      mode: stat.mode & 0o111 ? '100755' : '100644',
      hash: sha256(readFileSync(path)),
    });
  } else if (stat.isSymbolicLink()) {
    untracked.push({ path, type: 'symlink', hash: sha256(Buffer.from(readlinkSync(path))) });
  } else {
    console.error(`error: unsupported untracked special type: ${JSON.stringify(path)}`);
    process.exit(1);
  }
}

const unmergedRaw = git(['ls-files', '--unmerged', '-z'], null);
if (unmergedRaw.length !== 0) {
  console.error('error: unmerged index entries are not a valid harness candidate');
  process.exit(1);
}

const branch = git(['symbolic-ref', '-q', 'HEAD'], 'utf8', [0, 1]).trim();
const identity = {
  trustedEndpoint: expectedEndpoint,
  trustedMain: expectedTrustedMain,
  head: expectedHead,
  graph: graphBefore,
  branch,
  // `-v` includes the assume-unchanged/skip-worktree tag as well as the
  // staged blob, mode and conflict stage emitted by `--stage`.
  index: sha256(indexStateRaw),
  trackedWorktree: sha256(git(['diff', '--no-ext-diff', '--no-textconv', '--binary', expectedHead], null)),
  staged: sha256(git(['diff', '--cached', '--no-ext-diff', '--no-textconv', '--binary', expectedHead], null)),
  untracked,
};
assertEndpoints();
const graphAfter = graphControlState();
if (JSON.stringify(graphAfter) !== JSON.stringify(graphBefore)) {
  console.error('error: Git graph controls drifted during candidate snapshot');
  process.exit(1);
}
writeFileSync(output, `${JSON.stringify(identity)}\n`);
