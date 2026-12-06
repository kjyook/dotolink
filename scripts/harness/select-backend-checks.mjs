import { execFileSync } from 'node:child_process';
import {
  lstatSync,
  readFileSync,
  writeFileSync,
} from 'node:fs';
import { TextDecoder } from 'node:util';

const MAX_SOURCE_BYTES = 1024 * 1024;
const MAX_SELECTORS = 32;
const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

function usage() {
  console.error('usage: select-backend-checks.mjs prepare <root> <paths> <committed> <staged> <unstaged> <untracked> <breadth-in> <breadth-out> <selectors-out> <seeds-out>');
  console.error('   or: select-backend-checks.mjs select <breadth-in> <selectors-in> <seeds-in> <aux-snapshot> <breadth-out> <selectors-out>');
  process.exit(2);
}

function decode(buffer, label) {
  try {
    return decoder.decode(buffer);
  } catch {
    throw new Error(`${label} must be valid UTF-8`);
  }
}

function readExactBreadth(path) {
  const value = readFileSync(path, 'utf8');
  if (!['none\n', 'focused\n', 'aggregate\n'].includes(value)) {
    throw new Error('application breadth must be exact none, focused or aggregate');
  }
  return value.slice(0, -1);
}

function readNulFields(path, label, allowEmpty = false) {
  const raw = readFileSync(path);
  if (raw.length === 0) return [];
  if (raw[raw.length - 1] !== 0) throw new Error(`${label} must be NUL terminated`);
  const fields = [];
  let start = 0;
  for (let index = 0; index < raw.length; index += 1) {
    if (raw[index] !== 0) continue;
    const field = raw.subarray(start, index);
    if (!allowEmpty && field.length === 0) throw new Error(`${label} contains an empty field`);
    fields.push(Buffer.from(field));
    start = index + 1;
  }
  return fields;
}

function readCanonicalPathDataset(path, label) {
  const fields = readNulFields(path, label);
  let previous = null;
  const values = [];
  for (const field of fields) {
    if (previous !== null && Buffer.compare(previous, field) >= 0) {
      throw new Error(`${label} must be sorted and unique`);
    }
    const value = decode(field, label);
    if (value.includes('\0')) throw new Error(`${label} contains an invalid path`);
    values.push(value);
    previous = field;
  }
  return values;
}

function readCanonicalLines(path, label) {
  const raw = readFileSync(path, 'utf8');
  if (raw === '') return [];
  if (!raw.endsWith('\n') || raw.endsWith('\n\n')) {
    throw new Error(`${label} must use exact one-line records`);
  }
  const values = raw.slice(0, -1).split('\n');
  const canonical = [...new Set(values)].sort();
  if (JSON.stringify(values) !== JSON.stringify(canonical)) {
    throw new Error(`${label} must be sorted and unique`);
  }
  return values;
}

function writeLines(path, values) {
  const canonical = [...new Set(values)].sort();
  writeFileSync(path, canonical.length === 0 ? '' : `${canonical.join('\n')}\n`);
}

function writeNulRecords(path, records) {
  const sorted = [...records].sort((left, right) => Buffer.compare(left[0], right[0])
    || Buffer.compare(left[1], right[1])
    || Buffer.compare(left[2], right[2]));
  const fields = [];
  for (const record of sorted) {
    for (const field of record) fields.push(Buffer.from(field), Buffer.from([0]));
  }
  writeFileSync(path, fields.length === 0 ? Buffer.alloc(0) : Buffer.concat(fields));
}

function writePrepareAggregate(breadthOut, selectorsOut, seedsOut) {
  writeFileSync(breadthOut, 'aggregate\n');
  writeFileSync(selectorsOut, '');
  writeFileSync(seedsOut, Buffer.alloc(0));
}

function sourceText(buffer) {
  if (buffer.length > MAX_SOURCE_BYTES) return null;
  let value;
  try {
    value = decoder.decode(buffer);
  } catch {
    return null;
  }
  if (/\\+u+/.test(value)) return null;
  return value;
}

function stripJava(source) {
  let output = '';
  let index = 0;
  const blank = (text) => text.replace(/[^\r\n]/g, ' ');
  while (index < source.length) {
    if (source.startsWith('//', index)) {
      const lineFeed = source.indexOf('\n', index + 2);
      const carriageReturn = source.indexOf('\r', index + 2);
      const end = lineFeed === -1 ? carriageReturn
        : carriageReturn === -1 ? lineFeed
          : Math.min(lineFeed, carriageReturn);
      if (end === -1) {
        output += ' '.repeat(source.length - index);
        index = source.length;
      } else {
        output += ' '.repeat(end - index);
        index = end;
      }
      continue;
    }
    if (source.startsWith('/*', index)) {
      const end = source.indexOf('*/', index + 2);
      if (end === -1) return null;
      output += blank(source.slice(index, end + 2));
      index = end + 2;
      continue;
    }
    if (source.startsWith('"""', index)) {
      let cursor = index + 3;
      let closed = false;
      while (cursor < source.length) {
        if (source.startsWith('"""', cursor)) {
          cursor += 3;
          closed = true;
          break;
        }
        if (source[cursor] === '\\') {
          if (cursor + 1 >= source.length) return null;
          cursor += 2;
        } else {
          cursor += 1;
        }
      }
      if (!closed) return null;
      output += blank(source.slice(index, cursor));
      index = cursor;
      continue;
    }
    if (source[index] === '"' || source[index] === "'") {
      const quote = source[index];
      let cursor = index + 1;
      let closed = false;
      while (cursor < source.length) {
        if (source[cursor] === '\r' || source[cursor] === '\n') return null;
        if (source[cursor] === '\\') {
          if (cursor + 1 >= source.length
              || source[cursor + 1] === '\r' || source[cursor + 1] === '\n') return null;
          cursor += 2;
          continue;
        }
        if (source[cursor] === quote) {
          cursor += 1;
          closed = true;
          break;
        }
        cursor += 1;
      }
      if (!closed) return null;
      output += ' '.repeat(cursor - index);
      index = cursor;
      continue;
    }
    output += source[index];
    index += 1;
  }
  return output;
}

function parseJava(buffer, expectedPackage, expectedName) {
  const source = sourceText(buffer);
  if (source === null) return null;
  const code = stripJava(source);
  if (code === null) return null;
  if (/[^\x09\x0a\x0d\x20-\x7e]/.test(code)) return null;

  const packageMatch = code.match(/^\s*package\s+([A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)*)\s*;/);
  if (packageMatch === null || packageMatch[1] !== expectedPackage) return null;
  if ((code.match(/\bpackage\b/g) || []).length !== 1) return null;

  const tokenPattern = /[A-Za-z_$][A-Za-z0-9_$]*|\S/g;
  const tokens = [];
  for (const match of code.matchAll(tokenPattern)) {
    tokens.push({ value: match[0], offset: match.index, braceDepth: 0 });
  }
  let braces = 0;
  let parens = 0;
  let brackets = 0;
  for (const token of tokens) {
    token.braceDepth = braces;
    if (token.value === '{') braces += 1;
    if (token.value === '}') braces -= 1;
    if (token.value === '(') parens += 1;
    if (token.value === ')') parens -= 1;
    if (token.value === '[') brackets += 1;
    if (token.value === ']') brackets -= 1;
    if (braces < 0 || parens < 0 || brackets < 0) return null;
  }
  if (braces !== 0 || parens !== 0 || brackets !== 0) return null;

  const declarations = [];
  let boundary = 0;
  for (let index = 0; index < tokens.length; index += 1) {
    const token = tokens[index];
    if (token.braceDepth === 0 && (token.value === ';' || token.value === '}')) {
      boundary = token.offset + 1;
      continue;
    }
    if (token.braceDepth !== 0 || !['class', 'interface', 'enum', 'record'].includes(token.value)) continue;
    const nameToken = tokens.slice(index + 1).find((candidate) => candidate.braceDepth === 0
      && /^[A-Za-z_$][A-Za-z0-9_$]*$/.test(candidate.value));
    if (nameToken === undefined) return null;
    let hasBody = false;
    let bodyOpen = null;
    let bodyClose = null;
    for (let cursor = index + 1; cursor < tokens.length; cursor += 1) {
      const candidate = tokens[cursor];
      if (candidate.braceDepth !== 0) continue;
      if (candidate.value === '{') {
        hasBody = true;
        bodyOpen = candidate.offset;
        const closing = tokens.slice(cursor + 1)
          .find((closingToken) => closingToken.value === '}' && closingToken.braceDepth === 1);
        if (closing === undefined) return null;
        bodyClose = closing.offset;
        break;
      }
      if (candidate.value === ';' || candidate.value === '}') break;
    }
    const prefix = code.slice(boundary, token.offset);
    declarations.push({
      kind: token.value,
      name: nameToken.value,
      packagePrivate: !/\b(?:public|protected|private)\b/.test(prefix),
      hasBody,
      bodyOpen,
      bodyClose,
    });
  }
  if (declarations.length !== 1) return null;
  const declaration = declarations[0];
  if (declaration.kind !== 'class' || declaration.name !== expectedName
      || !declaration.packagePrivate || !declaration.hasBody) return null;
  const referenceCode = `${' '.repeat(packageMatch[0].length)}${code.slice(packageMatch[0].length)}`;
  return { referenceCode };
}

function backendSourcePath(path) {
  const prefix = 'backend/src/test/java/';
  if (!path.startsWith(prefix) || !path.endsWith('.java')) return null;
  const relative = path.slice(prefix.length);
  const segments = relative.split('/');
  if (segments.length < 3 || segments[0] !== 'com' || segments[1] !== 'pinpop') return null;
  if (segments.some((segment) => segment === '')) return null;
  const file = segments.at(-1);
  const packageSegments = segments.slice(0, -1);
  if (packageSegments.some((segment) => !/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(segment))) return null;
  const name = file.slice(0, -'.java'.length);
  if (!/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(name)) return null;
  const testMatch = name.match(/^(.*?)(Tests|Test)$/);
  return {
    path,
    directory: `${prefix}${packageSegments.join('/')}`,
    packageName: packageSegments.join('.'),
    name,
    isTestNamed: testMatch !== null,
    testPrefix: testMatch?.[1] ?? null,
  };
}

function runGit(root, args) {
  return execFileSync('git', args, {
    cwd: root,
    encoding: null,
    maxBuffer: MAX_SOURCE_BYTES * 2,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}

function readBlob(root, oid) {
  const rawSize = runGit(root, ['cat-file', '-s', oid]).toString('ascii');
  if (!/^[0-9]+\n$/.test(rawSize)) throw new Error('Git returned an invalid blob size');
  const size = Number(rawSize.slice(0, -1));
  if (!Number.isSafeInteger(size)) throw new Error('Git returned an unsafe blob size');
  if (size > MAX_SOURCE_BYTES) return null;
  const content = runGit(root, ['cat-file', 'blob', oid]);
  if (content.length !== size) throw new Error('Git returned an inconsistent blob size');
  return content;
}

function readCommitted(root, path) {
  const raw = runGit(root, ['ls-tree', '-z', 'HEAD', '--', `:(literal)${path}`]);
  if (raw.length === 0) return null;
  if (raw[raw.length - 1] !== 0) throw new Error('Git returned an unterminated tree record');
  const records = raw.subarray(0, -1).toString('utf8').split('\0');
  if (records.length !== 1) throw new Error('Git returned multiple exact tree records');
  const separator = records[0].indexOf('\t');
  if (separator === -1 || records[0].slice(separator + 1) !== path) {
    throw new Error('Git returned a mismatched exact tree record');
  }
  const [mode, type, oid, extra] = records[0].slice(0, separator).split(' ');
  if (extra !== undefined || !/^[0-9a-f]{40,64}$/.test(oid)) {
    throw new Error('Git returned a malformed exact tree record');
  }
  if (type !== 'blob' || !['100644', '100755'].includes(mode)) return null;
  return readBlob(root, oid);
}

function readStaged(root, path) {
  const raw = runGit(root, ['ls-files', '--stage', '-z', '--', `:(literal)${path}`]);
  if (raw.length === 0) return null;
  if (raw[raw.length - 1] !== 0) throw new Error('Git returned an unterminated index record');
  const records = raw.subarray(0, -1).toString('utf8').split('\0');
  if (records.length !== 1) return null;
  const separator = records[0].indexOf('\t');
  if (separator === -1 || records[0].slice(separator + 1) !== path) {
    throw new Error('Git returned a mismatched exact index record');
  }
  const [mode, oid, stage, extra] = records[0].slice(0, separator).split(' ');
  if (extra !== undefined || !/^[0-9a-f]{40,64}$/.test(oid)) {
    throw new Error('Git returned a malformed exact index record');
  }
  if (stage !== '0' || !['100644', '100755'].includes(mode)) return null;
  return readBlob(root, oid);
}

function makeCurrentReader(root) {
  const cache = new Map();
  return (path) => {
    if (cache.has(path)) return cache.get(path);
    let result = null;
    try {
      const absolute = Buffer.from(`${root}/${path}`);
      const stat = lstatSync(absolute);
      if (stat.isFile() && stat.size <= MAX_SOURCE_BYTES) {
        result = readFileSync(absolute);
        if (result.length !== stat.size) throw new Error(`current source size drifted: ${path}`);
      }
    } catch (cause) {
      if (cause?.code !== 'ENOENT' && cause?.code !== 'ENOTDIR') throw cause;
    }
    cache.set(path, result);
    return result;
  };
}

function prepare() {
  if (process.argv.length !== 13) usage();
  const [root, pathsFile, committedFile, stagedFile, unstagedFile, untrackedFile,
    breadthIn, breadthOut, selectorsOut, seedsOut] = process.argv.slice(3);
  const breadth = readExactBreadth(breadthIn);
  if (breadth !== 'focused') {
    writeFileSync(breadthOut, `${breadth}\n`);
    writeFileSync(selectorsOut, '');
    writeFileSync(seedsOut, Buffer.alloc(0));
    return;
  }

  const paths = readCanonicalPathDataset(pathsFile, 'changed paths');
  const sources = [
    ['committed', readCanonicalPathDataset(committedFile, 'committed paths')],
    ['staged', readCanonicalPathDataset(stagedFile, 'staged paths')],
    ['unstaged', readCanonicalPathDataset(unstagedFile, 'unstaged paths')],
    ['untracked', readCanonicalPathDataset(untrackedFile, 'untracked paths')],
  ];
  const pathSet = new Set(paths);
  const membershipUnion = new Set();
  for (const [, members] of sources) {
    if (members.some((path) => !pathSet.has(path))) throw new Error('source membership is not a subset of changed paths');
    for (const path of members) membershipUnion.add(path);
  }
  if (membershipUnion.size !== pathSet.size
      || paths.some((path) => !membershipUnion.has(path))) {
    throw new Error('source memberships must have the exact changed-path union');
  }

  const backendPaths = paths.filter((path) => path.startsWith('backend/'));
  const descriptions = new Map();
  for (const path of backendPaths) {
    const description = backendSourcePath(path);
    if (description === null || (description.isTestNamed && description.testPrefix === '')) {
      writePrepareAggregate(breadthOut, selectorsOut, seedsOut);
      return;
    }
    descriptions.set(path, description);
  }

  const readCurrent = makeCurrentReader(root);
  const currentContents = new Map();
  for (const [path, description] of descriptions) {
    const content = readCurrent(path);
    if (content === null || parseJava(content, description.packageName, description.name) === null) {
      writePrepareAggregate(breadthOut, selectorsOut, seedsOut);
      return;
    }
    currentContents.set(path, content);
  }

  for (const [source, members] of sources) {
    for (const path of members) {
      const description = descriptions.get(path);
      if (description === undefined) continue;
      let content;
      if (source === 'committed') content = readCommitted(root, path);
      else if (source === 'staged') content = readStaged(root, path);
      else content = readCurrent(path);
      if (content === null || parseJava(content, description.packageName, description.name) === null) {
        writePrepareAggregate(breadthOut, selectorsOut, seedsOut);
        return;
      }
    }
  }

  const selectors = new Set();
  const seeds = [];
  for (const [path, description] of descriptions) {
    if (description.isTestNamed) {
      selectors.add(`${description.packageName}.${description.name}`);
      continue;
    }
    const paired = [`${description.directory}/${description.name}Test.java`,
      `${description.directory}/${description.name}Tests.java`]
      .filter((candidate) => descriptions.get(candidate)?.isTestNamed === true);
    if (paired.length === 0) {
      writePrepareAggregate(breadthOut, selectorsOut, seedsOut);
      return;
    }
    for (const pairedPath of paired) {
      const pairedDescription = descriptions.get(pairedPath);
      selectors.add(`${pairedDescription.packageName}.${pairedDescription.name}`);
      seeds.push([
        Buffer.from(description.directory),
        Buffer.from(description.name),
        Buffer.from(pairedPath),
        Buffer.from(currentContents.get(pairedPath).toString('base64')),
      ]);
    }
  }
  if (selectors.size > MAX_SELECTORS) {
    writePrepareAggregate(breadthOut, selectorsOut, seedsOut);
    return;
  }
  writeFileSync(breadthOut, 'focused\n');
  writeLines(selectorsOut, selectors);
  writeNulRecords(seedsOut, seeds);
}

function readSeeds(path) {
  const fields = readNulFields(path, 'Backend helper seeds');
  if (fields.length % 4 !== 0) throw new Error('Backend helper seeds must use four-field records');
  const records = [];
  let previousKey = null;
  for (let index = 0; index < fields.length; index += 4) {
    const directory = decode(fields[index], 'Backend helper directory');
    const helper = decode(fields[index + 1], 'Backend helper name');
    const pairedPath = decode(fields[index + 2], 'Backend paired test path');
    const pairedContent = fields[index + 3].toString('ascii');
    const key = `${directory}\0${helper}\0${pairedPath}`;
    if (previousKey !== null && previousKey >= key) throw new Error('Backend helper seeds must be sorted and unique');
    if (!/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(helper)
        || !pairedPath.startsWith(`${directory}/`)
        || !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(pairedContent)) {
      throw new Error('Backend helper seed is malformed');
    }
    records.push({ directory, helper, pairedPath, pairedContent });
    previousKey = key;
  }
  return records;
}

function readAuxiliary(path) {
  const fields = readNulFields(path, 'Backend auxiliary snapshot', true);
  if (fields.length % 3 !== 0) throw new Error('Backend auxiliary snapshot must use three-field records');
  const records = [];
  let previous = null;
  for (let index = 0; index < fields.length; index += 3) {
    const pathBuffer = fields[index];
    if (pathBuffer.length === 0 || fields[index + 1].length === 0) {
      throw new Error('Backend auxiliary snapshot record is malformed');
    }
    if (previous !== null && Buffer.compare(previous, pathBuffer) >= 0) {
      throw new Error('Backend auxiliary snapshot must be sorted and unique');
    }
    const filePath = decode(pathBuffer, 'Backend auxiliary path');
    const type = decode(fields[index + 1], 'Backend auxiliary type');
    const encoded = fields[index + 2].toString('ascii');
    if (!['regular', 'missing', 'nonregular', 'oversized'].includes(type)
        || (type === 'regular'
          ? !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(encoded)
          : encoded !== '')) {
      throw new Error('Backend auxiliary snapshot record is malformed');
    }
    records.push({ path: filePath, type, encoded });
    previous = pathBuffer;
  }
  return records;
}

function writeSelectAggregate(breadthOut, selectorsOut) {
  writeFileSync(breadthOut, 'aggregate\n');
  writeFileSync(selectorsOut, '');
}

function select() {
  if (process.argv.length !== 9) usage();
  const [breadthIn, selectorsIn, seedsIn, auxiliaryIn, breadthOut, selectorsOut] = process.argv.slice(3);
  const breadth = readExactBreadth(breadthIn);
  const changedSelectors = readCanonicalLines(selectorsIn, 'Backend changed selectors');
  const seeds = readSeeds(seedsIn);
  const auxiliary = readAuxiliary(auxiliaryIn);
  if (breadth !== 'focused') {
    if (changedSelectors.length !== 0 || seeds.length !== 0 || auxiliary.length !== 0) {
      throw new Error('non-focused Backend selection must have empty selector inputs');
    }
    writeFileSync(breadthOut, `${breadth}\n`);
    writeFileSync(selectorsOut, '');
    return;
  }
  if (auxiliary.length > MAX_SELECTORS) {
    writeSelectAggregate(breadthOut, selectorsOut);
    return;
  }
  if (seeds.length === 0) {
    if (auxiliary.length !== 0 || changedSelectors.length > MAX_SELECTORS) {
      writeSelectAggregate(breadthOut, selectorsOut);
      return;
    }
    writeFileSync(breadthOut, 'focused\n');
    writeLines(selectorsOut, changedSelectors);
    return;
  }
  if (auxiliary.length === 0) {
    writeSelectAggregate(breadthOut, selectorsOut);
    return;
  }

  const directories = new Set(seeds.map((seed) => seed.directory));
  const auxiliaryByPath = new Map();
  const parsedAuxiliary = [];
  for (const record of auxiliary) {
    const description = backendSourcePath(record.path);
    if (description === null || !description.isTestNamed || description.testPrefix === ''
        || !directories.has(description.directory) || record.type !== 'regular') {
      writeSelectAggregate(breadthOut, selectorsOut);
      return;
    }
    const content = Buffer.from(record.encoded, 'base64');
    const parsed = parseJava(content, description.packageName, description.name);
    if (parsed === null) {
      writeSelectAggregate(breadthOut, selectorsOut);
      return;
    }
    auxiliaryByPath.set(record.path, record);
    parsedAuxiliary.push({ ...record, ...description, referenceCode: parsed.referenceCode });
  }

  const selectors = new Set(changedSelectors);
  for (const seed of seeds) {
    const paired = auxiliaryByPath.get(seed.pairedPath);
    if (paired === undefined || paired.encoded !== seed.pairedContent) {
      writeSelectAggregate(breadthOut, selectorsOut);
      return;
    }
    for (const candidate of parsedAuxiliary) {
      if (candidate.directory !== seed.directory) continue;
      const tokens = [...candidate.referenceCode.matchAll(/[A-Za-z_$][A-Za-z0-9_$]*|\S/g)]
        .map((match) => match[0]);
      if (tokens.some((token, index) => token === seed.helper
          && !['class', 'interface', 'enum', 'record'].includes(tokens[index - 1]))) {
        selectors.add(`${candidate.packageName}.${candidate.name}`);
      }
    }
  }
  if (selectors.size === 0 || selectors.size > MAX_SELECTORS) {
    writeSelectAggregate(breadthOut, selectorsOut);
    return;
  }
  writeFileSync(breadthOut, 'focused\n');
  writeLines(selectorsOut, selectors);
}

try {
  if (process.argv[2] === 'prepare') prepare();
  else if (process.argv[2] === 'select') select();
  else usage();
} catch (cause) {
  console.error(`error: Backend selector failed: ${cause.message}`);
  process.exit(1);
}
