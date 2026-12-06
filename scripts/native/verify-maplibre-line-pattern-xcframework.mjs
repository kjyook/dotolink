#!/usr/bin/env node
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { existsSync, lstatSync, mkdtempSync, readFileSync, readdirSync,
  rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, dirname, join, posix, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const defaultVendor = join(repoRoot, 'frontend/apps/native/vendor/maplibre-native-line-pattern');
const args = process.argv.slice(2);
const write = args.includes('--write-manifest');
const vendorIndex = args.indexOf('--vendor');
const vendor = vendorIndex < 0 ? defaultVendor : resolve(args[vendorIndex + 1] ?? '');
const bazelIndex = args.indexOf('--bazel');
const bazel = bazelIndex < 0 ? 'bazel' : args[bazelIndex + 1];
const manifestPath = join(vendor, 'manifest.json');
const sha = (buffer) => createHash('sha256').update(buffer).digest('hex');
const fileSha = (file) => sha(readFileSync(file));
const run = (binary, argv, options = {}) =>
  execFileSync(binary, argv, { encoding: 'utf8', maxBuffer: 128 * 1024 * 1024, ...options }).trim();
const requireFile = (name) => {
  const file = join(vendor, name);
  assert.ok(existsSync(file) && lstatSync(file).isFile() && statSync(file).size > 0,
    `Missing or non-regular W3 file: ${name}`);
  return file;
};

function archiveEntries(archive) {
  const zip = readFileSync(archive);
  let eocd = -1;
  for (let at = zip.length - 22; at >= Math.max(0, zip.length - 65557); at--) {
    if (zip.readUInt32LE(at) === 0x06054b50) { eocd = at; break; }
  }
  assert.ok(eocd >= 0, 'ZIP end-of-central-directory missing');
  const count = zip.readUInt16LE(eocd + 10);
  const centralLength = zip.readUInt32LE(eocd + 12);
  const centralStart = zip.readUInt32LE(eocd + 16);
  assert.ok(count > 0 && centralStart + centralLength <= eocd, 'Malformed ZIP central directory');
  const names = new Set();
  let at = centralStart;
  for (let i = 0; i < count; i++) {
    assert.equal(zip.readUInt32LE(at), 0x02014b50, 'Malformed ZIP entry');
    const flags = zip.readUInt16LE(at + 8);
    const method = zip.readUInt16LE(at + 10);
    const nameLength = zip.readUInt16LE(at + 28);
    const extraLength = zip.readUInt16LE(at + 30);
    const commentLength = zip.readUInt16LE(at + 32);
    const unixMode = zip.readUInt32LE(at + 38) >>> 16;
    const localOffset = zip.readUInt32LE(at + 42);
    const name = zip.subarray(at + 46, at + 46 + nameLength).toString('utf8');
    const components = (name.endsWith('/') ? name.slice(0, -1) : name).split('/');
    assert.ok(name && name === posix.normalize(name) &&
      name.startsWith('MapLibre.xcframework/') &&
      !name.includes('\\') && !name.includes('\0') &&
      !components.includes('..') && !components.includes(''),
      `Unsafe ZIP entry: ${name}`);
    assert.ok(!names.has(name), `Duplicate ZIP entry: ${name}`);
    assert.ok((flags & 1) === 0 && (method === 0 || method === 8),
      `Unsupported ZIP entry: ${name}`);
    assert.notEqual(unixMode & 0o170000, 0o120000, `Symlink ZIP entry: ${name}`);
    assert.ok([0, 0o100000, 0o040000].includes(unixMode & 0o170000),
      `Non-file ZIP entry: ${name}`);
    assert.equal(zip.readUInt32LE(localOffset), 0x04034b50, `Missing local ZIP header: ${name}`);
    const localNameLength = zip.readUInt16LE(localOffset + 26);
    const localName = zip.subarray(localOffset + 30,
      localOffset + 30 + localNameLength).toString('utf8');
    assert.equal(localName, name, `Local/central ZIP entry mismatch: ${name}`);
    names.add(name);
    at += 46 + nameLength + extraLength + commentLength;
  }
  assert.equal(at, centralStart + centralLength, 'ZIP central directory length mismatch');
  assert.ok(names.has('MapLibre.xcframework/Info.plist'), 'XCFramework Info.plist missing');
  return [...names].sort();
}

function fileTreeDigest(root) {
  const files = [];
  const walk = (directory) => {
    for (const name of readdirSync(directory).sort()) {
      const file = join(directory, name);
      const stats = lstatSync(file);
      assert.ok(!stats.isSymbolicLink(), `Unexpected extracted symlink: ${file}`);
      if (stats.isDirectory()) walk(file);
      else {
        assert.ok(stats.isFile(), `Unexpected extracted file type: ${file}`);
        files.push({ path: relative(root, file).split('\\').join('/'),
          bytes: stats.size, sha256: fileSha(file) });
      }
    }
  };
  walk(root);
  const canonical = files.map(({ path, bytes, sha256 }) =>
    `${path}\0${bytes}\0${sha256}\n`).join('');
  return { count: files.length, sha256: sha(Buffer.from(canonical)) };
}

function inspectArchive(archive, trustedManifest) {
  const names = archiveEntries(archive);
  const entryNamesSha256 = sha(Buffer.from(`${names.join('\n')}\n`));
  if (trustedManifest) {
    assert.equal(entryNamesSha256, trustedManifest.archive?.entryNamesSha256,
      'ZIP contains an entry outside the frozen manifest entry set');
  }
  const temporary = mkdtempSync(join(tmpdir(), 'pinpop-maplibre-verify-'));
  try {
    run('/usr/bin/unzip', ['-qq', archive, '-d', temporary]);
    const root = join(temporary, 'MapLibre.xcframework');
    const plist = JSON.parse(run('/usr/bin/plutil',
      ['-convert', 'json', '-o', '-', join(root, 'Info.plist')]));
    const libraries = plist.AvailableLibraries;
    assert.ok(Array.isArray(libraries) && libraries.length === 2,
      'Expected exactly device and simulator framework slices');
    const slices = libraries.map((entry) => {
      const id = entry.LibraryIdentifier;
      assert.ok(id === 'ios-arm64' || id === 'ios-arm64_x86_64-simulator',
        `Unexpected XCFramework slice: ${id}`);
      assert.equal(entry.LibraryPath, 'MapLibre.framework');
      assert.equal(entry.SupportedPlatform, 'ios');
      assert.equal(entry.SupportedPlatformVariant ?? null,
        id.endsWith('-simulator') ? 'simulator' : null);
      const expectedArchs = id.endsWith('-simulator') ? ['arm64', 'x86_64'] : ['arm64'];
      assert.deepEqual([...entry.SupportedArchitectures].sort(), expectedArchs);
      const framework = join(root, id, entry.LibraryPath);
      const isSimulator = id.endsWith('-simulator');
      const nestedPlist = JSON.parse(run('/usr/bin/plutil',
        ['-convert', 'json', '-o', '-', join(framework, 'Info.plist')]));
      assert.equal(nestedPlist.CFBundlePackageType, 'FMWK',
        `Nested framework type mismatch: ${id}`);
      assert.deepEqual(nestedPlist.CFBundleSupportedPlatforms,
        [isSimulator ? 'iPhoneSimulator' : 'iPhoneOS'],
        `Nested framework supported platform mismatch: ${id}`);
      assert.equal(nestedPlist.DTPlatformName,
        isSimulator ? 'iphonesimulator' : 'iphoneos',
        `Nested framework platform name mismatch: ${id}`);
      assert.match(nestedPlist.DTPlatformVersion ?? '', /^\d+\.\d+$/,
        `Nested framework SDK version missing: ${id}`);
      assert.equal(nestedPlist.DTSDKName,
        `${isSimulator ? 'iphonesimulator' : 'iphoneos'}${nestedPlist.DTPlatformVersion}`,
        `Nested framework SDK name mismatch: ${id}`);
      const binary = join(framework, 'MapLibre');
      assert.ok(lstatSync(binary).isFile(), `Missing slice binary: ${id}`);
      const archs = run('/usr/bin/xcrun', ['lipo', '-archs', binary]).split(/\s+/).sort();
      assert.deepEqual(archs, expectedArchs, `Mach-O architectures mismatch: ${id}`);
      const buildVersions = archs.map((arch) => {
        const text = run('/usr/bin/xcrun', ['vtool', '-arch', arch, '-show-build', binary]);
        const platform = text.match(/platform\s+(\S+)/)?.[1];
        const minos = text.match(/minos\s+(\S+)/)?.[1];
        const sdk = text.match(/sdk\s+(\S+)/)?.[1];
        assert.equal(platform, id.endsWith('-simulator') ? 'IOSSIMULATOR' : 'IOS');
        assert.match(minos ?? '', /^\d+\.\d+(?:\.\d+)?$/);
        assert.match(sdk ?? '', /^\d+\.\d+(?:\.\d+)?$/);
        return { arch, platform, minos, sdk };
      });
      return { identifier: id, architectures: archs, buildVersions,
        binarySha256: fileSha(binary), framework: fileTreeDigest(framework) };
    }).sort((a, b) => a.identifier.localeCompare(b.identifier));
    assert.equal(slices[0].identifier, 'ios-arm64');
    assert.equal(slices[1].identifier, 'ios-arm64_x86_64-simulator');
    return { entryCount: names.length, entryNamesSha256, slices };
  } finally {
    rmSync(temporary, { recursive: true, force: true });
  }
}

try {
  const renderer = requireFile('renderer.patch');
  const compatibility = requireFile('xcode-compatibility.patch');
  const license = requireFile('LICENSE.maplibre.md');
  const template = requireFile('Package.swift');
  const fixtures = requireFile('line-pattern-fixtures.test.mjs');
  const negatives = requireFile('artifact-negatives.test.mjs');
  const archive = requireFile('MapLibre.xcframework.zip');
  const manifest = write ? null : JSON.parse(readFileSync(requireFile('manifest.json'), 'utf8'));
  if (manifest) {
    assert.equal(manifest.archive?.name, basename(archive));
    assert.equal(manifest.archive?.bytes, statSync(archive).size);
    assert.equal(manifest.archive?.sha256, fileSha(archive),
      'Archive digest differs from the frozen manifest before extraction');
  }
  const measured = {
    schemaVersion: 1,
    upstream: { tag: 'ios-v6.26.0',
      commit: '29f90974f05991752f8c40354ed8adc73b116b52' },
    files: {
      rendererPatchSha256: fileSha(renderer),
      compatibilityPatchSha256: fileSha(compatibility),
      licenseSha256: fileSha(license),
      packageTemplateSha256: fileSha(template),
      fixturesSha256: fileSha(fixtures),
      negativeTestsSha256: fileSha(negatives),
      buildScriptSha256: fileSha(join(repoRoot,
        'scripts/native/build-maplibre-line-pattern-xcframework.sh')),
      verifyScriptSha256: fileSha(fileURLToPath(import.meta.url)),
    },
    archive: { name: basename(archive), bytes: statSync(archive).size,
      sha256: fileSha(archive), ...inspectArchive(archive, manifest) },
  };
  if (write) {
    const manifest = {
      ...measured,
      build: {
        command: 'bazel build -c opt --config=macos //platform/ios:MapLibre.dynamic',
        rendererBackend: 'drawable/OpenGL',
        bazel: run(bazel, ['--version']),
        xcode: run('/usr/bin/xcodebuild', ['-version']),
        clang: run('/usr/bin/xcrun', ['clang', '--version']).split('\n')[0],
        iphoneosSdk: run('/usr/bin/xcrun', ['--sdk', 'iphoneos', '--show-sdk-version']),
        iphonesimulatorSdk: run('/usr/bin/xcrun',
          ['--sdk', 'iphonesimulator', '--show-sdk-version']),
        minimumIOSSupportClaim: null,
      },
    };
    writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`);
  } else {
    for (const key of ['schemaVersion', 'upstream', 'files', 'archive']) {
      assert.deepEqual(manifest[key], measured[key], `Manifest ${key} does not match W3 artifact`);
    }
    assert.equal(manifest.build?.command,
      'bazel build -c opt --config=macos //platform/ios:MapLibre.dynamic');
    assert.equal(manifest.build?.rendererBackend, 'drawable/OpenGL');
    assert.match(manifest.build?.bazel ?? '', /^bazel 8\.5\.0$/);
    assert.match(manifest.build?.xcode ?? '', /^Xcode \d+\.\d+/);
    assert.match(manifest.build?.clang ?? '', /Apple clang version/);
    assert.match(manifest.build?.iphoneosSdk ?? '', /^\d+\.\d+$/);
    assert.match(manifest.build?.iphonesimulatorSdk ?? '', /^\d+\.\d+$/);
    assert.equal(manifest.build?.minimumIOSSupportClaim, null);
  }
  console.log(`W3 archive/provenance verified: ${measured.archive.sha256}`);
} catch (error) {
  console.error(`W3 XCFramework verification failed: ${error.message}`);
  process.exitCode = 1;
}
