// Authoring-only preparation. The app does not import this helper or source images.
import { readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

if (process.argv.length !== 3) throw new Error('usage: prepare-delivery-manifest.mjs REPOSITORY_ROOT');
const repoRoot = resolve(process.argv[2]);
const { DEFAULT_RELEASE, CATALOG, GEOMETRY, canonicalBytes, createManifest, expectedAssets,
  objectKey, sha256, verifyImage } = await import(pathToFileURL(resolve(repoRoot, 'scripts/my-home-assets/manifest.mjs')));
const { releasePath, sourcePath, readRegularFile } = await import(pathToFileURL(resolve(repoRoot, 'scripts/my-home-assets/package.mjs')));
const assets = [], sources = [];
for (const metadata of expectedAssets()) {
  const file = sourcePath(metadata, DEFAULT_RELEASE);
  const bytes = await readRegularFile(repoRoot, file, 8 * 1024 * 1024);
  const record = { ...metadata, bytes: bytes.length, mime: 'image/webp', sha256: sha256(bytes) };
  record.key = objectKey(record);
  verifyImage(bytes, record);
  assets.push(record); sources.push({ id: record.id, scale: record.scale, file });
}
const release = createManifest(assets, DEFAULT_RELEASE);
const descriptor = canonicalBytes({ schemaVersion: 'pinpop-my-home-release.v1', releaseId: DEFAULT_RELEASE,
  catalogVersion: CATALOG, geometryVersion: GEOMETRY, manifestSha256: release.sha256, sources });
// An existing prepared pin can only be reproduced exactly; change bytes under a new release.
for (const [filename, bytes] of [['manifest.json', release.bytes], ['release.json', descriptor]]) {
  const target = resolve(repoRoot, releasePath(DEFAULT_RELEASE), filename);
  try { await writeFile(target, bytes, { flag: 'wx' }); }
  catch (error) { if (error.code !== 'EEXIST' || !(await readFile(target)).equals(bytes)) throw error; }
}
console.log(JSON.stringify({ releaseId: DEFAULT_RELEASE, imageCount: assets.length,
  imageBytes: assets.reduce((sum, record) => sum + record.bytes, 0), manifestSha256: release.sha256 }));
