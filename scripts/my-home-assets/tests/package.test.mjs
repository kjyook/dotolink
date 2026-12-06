import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdir, mkdtemp, readFile, realpath, rm, symlink, unlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { canonicalBytes, CATALOG, createManifest, DEFAULT_RELEASE, expectedAssets, GEOMETRY, objectKey, sha256 } from '../manifest.mjs';
import { packRelease, readRelease, releasePath, sourcePath, verifyPackage } from '../package.mjs';
import { runCli } from '../cli.mjs';

export async function fixture(t) {
  const directory = await mkdtemp(join(await realpath(tmpdir()), 'pinpop-my-home-test-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const repoRoot = join(directory, 'repo'), root = join(directory, 'package'), releaseId = DEFAULT_RELEASE, sources = [];
  const assets = [];
  for (const metadata of expectedAssets()) {
    // The fake package exercises filesystem/publication, never claims successful native decoding.
    const bytes = Buffer.alloc(26); bytes.write('RIFF'); bytes.writeUInt32LE(18, 4); bytes.write('WEBPVP8L', 8);
    bytes.writeUInt32LE(5, 16); bytes[20] = 0x2f;
    bytes.writeUInt32LE(((metadata.height - 1) << 14) | (metadata.width - 1), 21);
    const record = { ...metadata, bytes: bytes.length, sha256: sha256(bytes), mime: 'image/webp' };
    assets.push({ ...record, key: objectKey(record) });
    const file = sourcePath(metadata, releaseId);
    sources.push({ id: record.id, scale: record.scale, file });
    await mkdir(dirname(join(repoRoot, file)), { recursive: true }); await writeFile(join(repoRoot, file), bytes);
  }
  const release = createManifest(assets, releaseId), directoryPath = join(repoRoot, releasePath(releaseId));
  await mkdir(directoryPath, { recursive: true });
  await writeFile(join(directoryPath, 'manifest.json'), release.bytes);
  const descriptor = { schemaVersion: 'pinpop-my-home-release.v1', catalogVersion: CATALOG,
    geometryVersion: GEOMETRY, releaseId, manifestSha256: release.sha256, sources };
  await writeFile(join(directoryPath, 'release.json'), canonicalBytes(descriptor));
  return { directory, repoRoot, root, output: root, releaseId, manifestSha256: release.sha256, release, sources, descriptor };
}

// Shared fixture is imported by the other three finite test entrypoints without registering these tests twice.
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  test('audits actual 36 PNG masters and source/export provenance with the pinned encoder identity', async () => {
    const repo = fileURLToPath(new URL('../../../', import.meta.url));
    const directory = join(repo, releasePath('my-home-v2-r1'));
    const provenance = JSON.parse(await readFile(join(directory, 'provenance.json'), 'utf8'));
    assert.deepEqual(provenance.encoder, { pillow: '12.3.0', libwebp: '1.6.0',
      avatar: { quality: 95, method: 6, alpha_quality: 100 }, thumbnail: { lossless: true, method: 6 } });
    assert.equal(provenance.portraits.length, 36); const seen = new Set();
    for (const portrait of provenance.portraits) {
      assert.ok(['clover-frog','forest-mushroom','butter-chick'].includes(portrait.outfit));
      assert.ok(expectedAssets().some(asset => asset.id === `avatar.${portrait.body}.${portrait.outfit}`));
      const pair = `${portrait.body}.${portrait.outfit}`; assert.ok(!seen.has(pair)); seen.add(pair);
      for (const [kind, entry] of [['sources', portrait.source], ['masters', portrait.master]]) {
        assert.equal(entry.file, `authoring/${kind}/avatar.${pair}.png`);
        const bytes = await readFile(join(directory, entry.file));
        assert.equal(bytes.length, entry.bytes); assert.equal(sha256(bytes), entry.sha256);
        assert.equal(bytes.subarray(0,8).toString('hex'),'89504e470d0a1a0a');
        assert.deepEqual([bytes.readUInt32BE(16),bytes.readUInt32BE(20)],[entry.width,entry.height]);
        if (kind === 'masters') assert.deepEqual([entry.width,entry.height],[1024,1024]);
      }
      assert.equal(portrait.runtime.length,2);
      for (const record of portrait.runtime) {
        assert.equal(record.file, `images/runtime/avatar.${pair}${record.scale===2?'@2x':''}.webp`);
        const bytes=await readFile(join(directory,record.file));
        assert.equal(bytes.length,record.bytes); assert.equal(sha256(bytes),record.sha256);
      }
    }
    assert.equal(seen.size,36);
  });

  test('actual v2 remains reproducible and v3 changes exactly fifteen theme images, adding six', async t => {
    const repoRoot = fileURLToPath(new URL('../../../', import.meta.url));
    const directory = await mkdtemp(join(await realpath(tmpdir()), 'pinpop-theme-actual-'));
    t.after(() => rm(directory, { recursive: true, force: true }));
    const pins = [
      ['my-home-v2-r1', '49f24180a51b6bf6df8b70abcb2790e22cf4667baa4b631146b34881e4cc4d7b', 195],
      ['my-home-v3-r1', '76eb18b843d9752b7aa5a4162e0f000339a043e2b43daaeb91ac3ec90493afc6', 201],
    ];
    const manifests = [];
    for (const [releaseId, manifestSha256, count] of pins) {
      const output = join(directory, releaseId);
      const packed = await packRelease({ repoRoot, releaseId, output });
      const verified = await verifyPackage({ root: output, releaseId, manifestSha256 });
      assert.equal(packed.sha256, manifestSha256);
      assert.equal(verified.manifest.assets.length, count);
      assert.equal(verified.files.size, count + 1);
      manifests.push(verified.manifest);
    }
    const old = new Map(manifests[0].assets.map(asset => [`${asset.id}@${asset.scale}`, asset.sha256]));
    const unchanged = manifests[1].assets.filter(asset => old.get(`${asset.id}@${asset.scale}`) === asset.sha256);
    assert.equal(unchanged.length, 186);
    assert.ok(unchanged.every(asset => !asset.id.startsWith('theme.') && !asset.id.startsWith('thumbnail.theme.')));
    const changed = manifests[1].assets.filter(asset => old.get(`${asset.id}@${asset.scale}`) !== asset.sha256);
    assert.equal(changed.length, 15);
    assert.ok(changed.every(asset => asset.id.includes('theme.')));
    const input = await fixture(t);
    input.descriptor.catalogVersion = 'my-home-v2';
    await writeFile(join(input.repoRoot, releasePath(input.releaseId), 'release.json'), canonicalBytes(input.descriptor));
    await assert.rejects(readRelease(input.repoRoot, input.releaseId));
  });

  test('packs and reuses exactly the pinned 202-file tree without exporting source or furniture', async t => {
    const input = await fixture(t), first = await packRelease(input), second = await packRelease(input);
    assert.equal(first.files.size, 202); assert.equal(first.sha256, second.sha256);
    assert.ok([...first.files.keys()].every(file => !/furniture|authoring|release\.json/.test(file)));
    assert.deepEqual(await readFile(join(input.root, `my-home/${input.releaseId}/manifest.json`)), input.release.bytes);
    assert.equal((await verifyPackage(input)).sha256, first.sha256);
    const another = await packRelease({ ...input, output: join(input.directory, 'another') });
    assert.deepEqual(first.bytes, another.bytes);
  });

  test('rejects extra furniture, corrupt or missing files and symlink input/output', async t => {
    const input = await fixture(t); const release = await packRelease(input);
    const extra = join(input.root, `my-home/${input.releaseId}/furniture.bed.webp`);
    await writeFile(extra, 'not artwork'); await assert.rejects(verifyPackage(input), /PACKAGE_INVENTORY/); await unlink(extra);
    const file = [...release.files.keys()][0], bytes = await readFile(join(input.root, file));
    await writeFile(join(input.root, file), Buffer.alloc(bytes.length)); await assert.rejects(verifyPackage(input), /IMAGE_HASH/);
    await unlink(join(input.root, file)); await assert.rejects(verifyPackage(input), /PACKAGE_INVENTORY/);
    await writeFile(join(input.root, file), bytes);
    const linked = join(input.directory, 'linked'); await symlink(input.root, linked);
    await assert.rejects(verifyPackage({ ...input, root: linked }), /FILE_SYMLINK/);
    const source = join(input.repoRoot, input.sources[0].file);
    await unlink(source); await symlink(join(input.root, file), source);
    await assert.rejects(packRelease({ ...input, output: join(input.directory, 'fresh') }), /FILE_SYMLINK/);
  });

  test('source descriptor cannot smuggle a furniture or arbitrary filesystem path', async t => {
    const input = await fixture(t);
    input.descriptor.sources[0].file = 'frontend/apps/native/assets/my-home/runtime/furniture.bed.webp';
    await writeFile(join(input.repoRoot, releasePath(input.releaseId), 'release.json'), canonicalBytes(input.descriptor));
    await assert.rejects(readRelease(input.repoRoot, input.releaseId), /SOURCE_INVENTORY/);
    await assert.rejects(verifyPackage({ ...input, manifestSha256: undefined }), /RELEASE_PIN/);
  });

  test('rejects a FIFO without waiting for a writer', async t => {
    const input = await fixture(t), file = 'pipe-input';
    execFileSync('mkfifo', [join(input.repoRoot, file)]);
    // A child deadline makes a regression fail instead of blocking the test runner.
    const module = new URL('../package.mjs', import.meta.url).href;
    execFileSync(process.execPath, ['--input-type=module', '-e',
      `import assert from 'node:assert/strict';
       import { readRegularFile } from ${JSON.stringify(module)};
       await assert.rejects(readRegularFile(process.argv[1], process.argv[2], 1024), /FILE_SIZE/);`,
      input.repoRoot, file], { timeout: 3000 });
  });

  test('CLI defaults publish to offline plan and emits no source path or cloud request', async t => {
    const input = await fixture(t), output = [];
    await runCli(['pack', '--output', input.root], { repoRoot: input.repoRoot, output: value => output.push(value) });
    const result = await runCli(['publish', '--root', input.root], { repoRoot: input.repoRoot, output: value => output.push(value) });
    assert.equal(result.executed, false); assert.equal(result.objectCount, 202);
    assert.ok(!JSON.stringify(output).includes(input.directory));
    await assert.rejects(runCli(['serve', '--root', input.root, '--port', '0'], { repoRoot: input.repoRoot }), /CLI_PORT/);
    await assert.rejects(runCli(['pack', '--unknown', 'x']), /CLI_ARGUMENT/);
    await assert.rejects(runCli(['delete']), /CLI_COMMAND/);
  });
}
