import { lstatSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';

if (process.argv.length !== 8) {
  console.error('usage: secret-scan.mjs <root> <V> <committed.nul> <staged.nul> <unstaged.nul> <untracked.nul>');
  process.exit(2);
}
const [root, comparisonBase, committedFile, stagedFile, unstagedFile, untrackedFile] = process.argv.slice(2);

const patterns = [
  ['AWS access key', /AKIA[0-9A-Z]{16}/],
  ['AWS temporary access key', /ASIA[0-9A-Z]{16}/],
  ['Anthropic API key', /sk-ant-[A-Za-z0-9_-]{20,}/],
  ['OpenAI project key', /sk-proj-[A-Za-z0-9_-]{20,}/],
  ['Slack token', /xox[baprs]-[A-Za-z0-9-]{20,}/],
  ['GitHub classic token', /ghp_[A-Za-z0-9]{36}/],
  ['GitHub fine-grained token', /github_pat_[A-Za-z0-9_]{40,}/],
  ['Private key', /-----BEGIN (?:RSA |OPENSSH |EC |DSA )?PRIVATE KEY-----/],
];
let failed = false;
let scanned = 0;
const utf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

function git(args, encoding = null) {
  const result = spawnSync('git', args, { cwd: root, encoding, maxBuffer: 64 * 1024 * 1024 });
  if (result.error || result.signal || result.status !== 0) {
    const reason = result.error ? 'spawn/buffer error' : result.signal ? 'signal' : 'nonzero exit';
    throw new Error(`Git secret query failed (${reason})`);
  }
  return result;
}

function parseNulFile(path) {
  const raw = readFileSync(path);
  return parseNul(raw, 'candidate path stream');
}

function parseNul(raw, label) {
  if (raw.length === 0) return [];
  if (raw[raw.length - 1] !== 0) throw new Error(`${label} is not NUL terminated`);
  let paths;
  try {
    paths = utf8.decode(raw.subarray(0, raw.length - 1)).split('\0');
  } catch {
    throw new Error(`${label} is not valid UTF-8`);
  }
  if (paths.some(path => path.length === 0)) throw new Error(`${label} contains an empty path`);
  return paths;
}

function scan(content, display) {
  if (content === null || content.includes(0)) return;
  scanned += 1;
  const text = content.toString('utf8');
  for (const [name, pattern] of patterns) {
    if (pattern.test(text)) {
      console.error(`possible ${name} in ${display}`);
      failed = true;
    }
  }
}

function object(path, source, allowAbsent = false) {
  if (allowAbsent) {
    const listing = git(source === ''
      ? ['--literal-pathspecs', 'ls-files', '--cached', '-z', '--', path]
      : ['--literal-pathspecs', 'ls-tree', '-r', '--full-tree', '--name-only', '-z', source, '--', path]);
    // Literal pathspecs still match descendants after a file becomes a directory.
    if (!parseNul(listing.stdout, 'object presence stream').includes(path)) return null;
  }
  return git(['cat-file', 'blob', `${source}:${path}`]).stdout;
}

function worktree(path) {
  try {
    const stat = lstatSync(join(root, path));
    if (!stat.isFile()) return null;
    return readFileSync(join(root, path));
  } catch (error) {
    if (error?.code === 'ENOENT') return null;
    throw error;
  }
}

try {
  for (const path of parseNulFile(committedFile)) scan(object(path, 'HEAD', true), `${JSON.stringify(path)} (committed HEAD)`);
  for (const path of parseNulFile(stagedFile)) scan(object(path, '', true), `${JSON.stringify(path)} (staged)`);
  for (const path of parseNulFile(unstagedFile)) scan(worktree(path), `${JSON.stringify(path)} (unstaged)`);
  for (const path of parseNulFile(untrackedFile)) scan(worktree(path), `${JSON.stringify(path)} (untracked)`);

  const commitsResult = git(['rev-list', '--reverse', `${comparisonBase}..HEAD`], 'utf8');
  if (commitsResult.status !== 0) throw new Error('failed to enumerate candidate commits for secret history');
  for (const commit of commitsResult.stdout.split('\n').filter(Boolean)) {
    const pathsResult = git([
      'diff-tree', '--root', '-m', '--no-commit-id', '--no-renames',
      '--name-only', '-z', '-r', '--diff-filter=AMT', commit,
    ]);
    if (pathsResult.status !== 0) throw new Error(`failed to enumerate secret paths for commit ${commit}`);
    for (const path of [...new Set(parseNul(pathsResult.stdout, `commit ${commit} path stream`))]) {
      const content = object(path, commit);
      if (content === null) throw new Error(`failed to read changed blob for commit ${commit}`);
      scan(content, `${JSON.stringify(path)} (commit ${commit.slice(0, 8)})`);
    }
  }
} catch (error) {
  console.error(`error: ${error.message}`);
  process.exit(1);
}

if (failed) {
  console.error('secret check failed; matched values were redacted');
  process.exit(1);
}
console.log(`secret check passed (${scanned} content sources scanned)`);
