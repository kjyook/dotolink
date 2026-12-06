import { constants } from 'node:fs';
import { open, lstat, mkdir, mkdtemp, readdir, rename, rm, writeFile } from 'node:fs/promises';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { catalogForRelease, GEOMETRY, MAX_MANIFEST_BYTES, canonicalBytes, exact, expectedAssets,
  fail, readManifest, strictJson, validRelease, validSha, verifyImage } from './manifest.mjs';

export const REPO_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const HOME = 'frontend/apps/native/assets/my-home';
export const releasePath = releaseId => `${HOME}/delivery/${releaseId}`;

export function sourcePath(record, releaseId) {
  const catalog = catalogForRelease(releaseId);
  const legacySourceRelease = 'my-home-v2-r1';
  const sourceRelease = catalog === 'my-home-v3' ? legacySourceRelease : releaseId;
  if (record.id.startsWith('avatar.')) {
    const filename = `${record.id}${record.scale === 2 ? '@2x' : ''}.webp`;
    return /\.(clover-frog|forest-mushroom|butter-chick)$/.test(record.id)
      ? `${releasePath(sourceRelease)}/images/runtime/${filename}` : `${HOME}/runtime/${filename}`;
  }
  if (record.id.endsWith('.thumbnail')) {
    const item = record.id.slice(0, -'.thumbnail'.length);
    if (catalog === 'my-home-v3' && item.startsWith('theme.'))
      return `${releasePath(releaseId)}/images/thumbnails/${item}.webp`;
    return /^outfit\.(clover-frog|forest-mushroom|butter-chick)$/.test(item)
      ? `${releasePath(sourceRelease)}/images/thumbnails/${item}.webp` : `${HOME}/thumbnails/${item}.webp`;
  }
  const [, theme, view] = record.id.split('.');
  const room = { cozy: 'cottage', 'sunny-forest': 'greenhouse', 'starry-forest': 'moonroom', 'cozy-attic': 'cozy-attic', 'rainy-bookroom': 'rainy-bookroom' }[theme];
  if (!room || !['hero', 'preview'].includes(view)) fail('SOURCE_INVENTORY');
  if (catalog === 'my-home-v3') return `${releasePath(releaseId)}/images/themes/${room}${view === 'preview' ? '-preview' : ''}.webp`;
  return `frontend/apps/native/assets/my-page-ui/${room}${view === 'preview' ? '-preview' : ''}.webp`;
}

export async function noSymlinks(path) {
  const absolute = resolve(path), parts = absolute.split(sep).filter(Boolean);
  let cursor = sep;
  for (const part of parts) {
    cursor = join(cursor, part);
    let status;
    try { status = await lstat(cursor); }
    catch (error) { if (error.code === 'ENOENT') return; throw error; }
    // macOS /tmp is itself an OS symlink; callers use its physical /private/tmp path.
    if (status.isSymbolicLink()) fail('FILE_SYMLINK');
  }
}

export async function readRegularFile(root, file, limit) {
  if (typeof file !== 'string' || isAbsolute(file) || file.split('/').some(part => !part || part === '.' || part === '..')
    || file.includes('\\') || file.includes('\0')) fail('FILE_PATH');
  const target = resolve(root, file), inside = relative(resolve(root), target);
  if (!inside || inside.startsWith(`..${sep}`) || isAbsolute(inside)) fail('FILE_PATH');
  await noSymlinks(target);
  let handle;
  try {
    // A FIFO replacement must not block before fstat can reject nonregular input.
    // O_NONBLOCK is ignored for regular files and also closes the lstat/open race.
    handle = await open(target, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
    const status = await handle.stat();
    if (!status.isFile() || status.size > limit) fail('FILE_SIZE');
    const bytes = Buffer.alloc(status.size + 1);
    let offset = 0;
    while (offset < bytes.length) {
      const { bytesRead } = await handle.read(bytes, offset, bytes.length - offset, null);
      if (bytesRead === 0) break;
      offset += bytesRead;
    }
    if (offset !== status.size) fail('FILE_CHANGED');
    return bytes.subarray(0, offset);
  } finally { await handle?.close(); }
}

export async function readRelease(repoRoot, releaseId) {
  if (!validRelease(releaseId)) fail('RELEASE_ID');
  const directory = releasePath(releaseId);
  const descriptor = strictJson(await readRegularFile(repoRoot, `${directory}/release.json`, MAX_MANIFEST_BYTES));
  exact(descriptor, ['schemaVersion', 'releaseId', 'catalogVersion', 'geometryVersion', 'manifestSha256', 'sources'], 'RELEASE_SHAPE');
  if (descriptor.schemaVersion !== 'pinpop-my-home-release.v1' || descriptor.releaseId !== releaseId
    || descriptor.catalogVersion !== catalogForRelease(releaseId) || descriptor.geometryVersion !== GEOMETRY
    || !validSha(descriptor.manifestSha256)) fail('RELEASE_PIN');
  if (!Array.isArray(descriptor.sources) || descriptor.sources.length !== expectedAssets(descriptor.catalogVersion).length) fail('SOURCE_INVENTORY');
  const manifest = readManifest(await readRegularFile(repoRoot, `${directory}/manifest.json`, MAX_MANIFEST_BYTES),
    { releaseId, manifestSha256: descriptor.manifestSha256 });
  const sources = new Map();
  const expected = new Map(expectedAssets(descriptor.catalogVersion).map(record => [`${record.id}@${record.scale}`, record]));
  for (const source of descriptor.sources) {
    exact(source, ['id', 'scale', 'file'], 'SOURCE_SHAPE');
    const identity = `${source.id}@${source.scale}`, metadata = expected.get(identity);
    if (!metadata || source.scale !== metadata.scale || sources.has(identity)
      || source.file !== sourcePath(metadata, releaseId)) fail('SOURCE_INVENTORY');
    sources.set(identity, source.file);
  }
  return { ...manifest, sources };
}

export function packageFiles(release) {
  const prefix = `my-home/${release.manifest.releaseId}/`;
  const files = new Map(release.manifest.assets.map(record => [`${prefix}${record.key}`, record]));
  files.set(`${prefix}manifest.json`, null);
  return files;
}

async function treeFiles(root, expected) {
  const directories = new Set();
  for (const file of expected.keys()) {
    let directory = dirname(file);
    while (directory !== '.') { directories.add(directory); directory = dirname(directory); }
  }
  const found = new Set();
  const visit = async (path = '') => {
    for (const entry of await readdir(join(root, path), { withFileTypes: true })) {
      const file = path ? `${path}/${entry.name}` : entry.name;
      if (entry.isDirectory() && directories.has(file)) await visit(file);
      else if (entry.isFile() && expected.has(file)) found.add(file);
      else fail('PACKAGE_INVENTORY');
    }
  };
  await noSymlinks(root);
  await visit();
  if (found.size !== expected.size) fail('PACKAGE_INVENTORY');
}

export async function verifyPackage({ root, releaseId, manifestSha256 }) {
  if (!validRelease(releaseId) || !validSha(manifestSha256)) fail('RELEASE_PIN');
  const result = readManifest(await readRegularFile(root, `my-home/${releaseId}/manifest.json`, MAX_MANIFEST_BYTES),
    { releaseId, manifestSha256 });
  const files = packageFiles(result);
  await treeFiles(root, files);
  for (const [file, record] of files) if (record)
    verifyImage(await readRegularFile(root, file, record.bytes), record);
  return { ...result, root: resolve(root), files };
}

export async function packRelease({ repoRoot = REPO_ROOT, releaseId, output }) {
  const release = await readRelease(repoRoot, releaseId), destination = resolve(output);
  await noSymlinks(destination);
  let existing = false;
  try { await lstat(destination); existing = true; } catch (error) { if (error.code !== 'ENOENT') throw error; }
  if (existing) return verifyPackage({ root: destination, releaseId, manifestSha256: release.sha256 });
  await mkdir(dirname(destination), { recursive: true });
  const temporary = await mkdtemp(join(dirname(destination), '.my-home-part-'));
  try {
    for (const record of release.manifest.assets) {
      const bytes = await readRegularFile(repoRoot, release.sources.get(`${record.id}@${record.scale}`), record.bytes);
      verifyImage(bytes, record);
      const file = join(temporary, `my-home/${releaseId}/${record.key}`);
      await mkdir(dirname(file), { recursive: true });
      await writeFile(file, bytes, { flag: 'wx' });
    }
    await writeFile(join(temporary, `my-home/${releaseId}/manifest.json`), canonicalBytes(release.manifest), { flag: 'wx' });
    await verifyPackage({ root: temporary, releaseId, manifestSha256: release.sha256 });
    await rename(temporary, destination);
  } finally { await rm(temporary, { recursive: true, force: true }); }
  return verifyPackage({ root: destination, releaseId, manifestSha256: release.sha256 });
}
