import { mkdtempSync, readFileSync, rmSync, writeFileSync, lstatSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';

if (process.argv.length !== 7) {
  console.error('usage: validate-current-content.mjs <committed.nul> <staged.nul> <unstaged.nul> <untracked.nul> <root>');
  process.exit(2);
}

const [committedFile, stagedFile, unstagedFile, untrackedFile, root] = process.argv.slice(2);
const temp = mkdtempSync(join(tmpdir(), 'pinpop-current-content-'));
let failed = false;

function fail(message) {
  console.error(`error: ${message}`);
  failed = true;
}

function run(command, args, options = {}) {
  return spawnSync(command, args, { cwd: root, ...options });
}

function pathsFrom(file) {
  const raw = readFileSync(file);
  if (raw.length === 0) return [];
  if (raw[raw.length - 1] !== 0) throw new Error(`${file} is not NUL terminated`);
  return raw.subarray(0, raw.length - 1).toString('utf8').split('\0');
}

function git(args) {
  const result = run('git', args, { encoding: null, maxBuffer: 64 * 1024 * 1024 });
  if (result.error) throw new GitContentError(result.error.code === 'ENOBUFS' ? 'buffer overflow' : 'spawn error');
  if (result.signal) throw new GitContentError('signal');
  if (result.status !== 0) throw new GitContentError('nonzero exit');
  return result;
}

class GitContentError extends Error {
  constructor(kind) {
    super(`Git content query failed (${kind})`);
  }
}

function presencePaths(raw) {
  if (raw.length === 0) return [];
  try {
    if (raw[raw.length - 1] !== 0) throw new Error();
    const paths = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true })
      .decode(raw.subarray(0, raw.length - 1)).split('\0');
    if (paths.some(path => path.length === 0)) throw new Error();
    return paths;
  } catch {
    throw new GitContentError('invalid presence stream');
  }
}

function gitBlob(path, source) {
  const listing = git(source === ''
    ? ['--literal-pathspecs', 'ls-files', '--cached', '-z', '--', path]
    : ['--literal-pathspecs', 'ls-tree', '-r', '--full-tree', '--name-only', '-z', source, '--', path]);
  // A successful recursive listing proves absence only by exact path membership.
  if (!presencePaths(listing.stdout).includes(path)) return null;
  return git(['cat-file', 'blob', `${source}:${path}`]).stdout;
}

function worktreeBlob(path) {
  try {
    const stat = lstatSync(join(root, path));
    if (stat.isSymbolicLink() || !stat.isFile()) return null;
    return readFileSync(join(root, path));
  } catch (error) {
    if (error?.code === 'ENOENT') return null;
    throw error;
  }
}

function isText(content) {
  return !content.includes(0);
}

function checkWhitespace(content, display) {
  if (!isText(content)) return;
  const text = content.toString('utf8');
  const lines = text.split('\n');
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index].endsWith('\r') ? lines[index].slice(0, -1) : lines[index];
    if (/[\t ]+$/.test(line)) fail(`${display}:${index + 1}: trailing whitespace`);
  }
}

let ordinal = 0;
function checkContent(path, source, content) {
  if (content === null) return;
  const display = `${JSON.stringify(path)} (${source})`;
  checkWhitespace(content, display);
  if (!isText(content)) return;
  ordinal += 1;
  const snapshot = join(temp, `snapshot-${ordinal}`);
  writeFileSync(snapshot, content);
  if (path.endsWith('.sh')) {
    const result = run('bash', ['-n', snapshot], { encoding: 'utf8' });
    if (result.status !== 0) fail(`${display}: shell syntax failed`);
  }
  if (path.endsWith('.json')) {
    try {
      JSON.parse(content.toString('utf8'));
    } catch {
      fail(`${display}: JSON parse failed`);
    }
  }
}

try {
  for (const path of pathsFrom(committedFile)) checkContent(path, 'committed HEAD', gitBlob(path, 'HEAD'));
  for (const path of pathsFrom(stagedFile)) checkContent(path, 'staged index', gitBlob(path, ''));
  for (const path of pathsFrom(unstagedFile)) checkContent(path, 'unstaged worktree', worktreeBlob(path));
  for (const path of pathsFrom(untrackedFile)) checkContent(path, 'untracked worktree', worktreeBlob(path));
} catch (error) {
  fail(error instanceof GitContentError ? error.message : 'current content inspection failed');
} finally {
  rmSync(temp, { recursive: true, force: true });
}

if (failed) process.exit(1);
console.log('current content checks passed');
