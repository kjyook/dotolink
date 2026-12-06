import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { chmodSync, cpSync, mkdirSync, mkdtempSync, readFileSync, renameSync,
  rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const vendor = dirname(fileURLToPath(import.meta.url));
const repo = resolve(vendor, '../../../../..');
const verify = join(repo, 'scripts/native/verify-maplibre-line-pattern-xcframework.mjs');
const run = (dir) => execFileSync(process.execPath, [verify, '--vendor', dir],
  { encoding: 'utf8', stdio: 'pipe' });
const withCopy = (mutation, expectedFailure) => {
  const root = mkdtempSync(join(tmpdir(), 'pinpop-maplibre-negative-'));
  const copy = join(root, 'vendor');
  try {
    cpSync(vendor, copy, { recursive: true });
    mutation(copy);
    let failure;
    try { run(copy); } catch (error) { failure = error; }
    assert.ok(failure, 'mutated artifact must be rejected');
    if (expectedFailure) assert.match(String(failure.stderr), expectedFailure);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
};
const repackWithSliceMutation = (copy, mutation) => {
  const archive = join(copy, 'MapLibre.xcframework.zip');
  const unpacked = join(copy, 'unpacked');
  mkdirSync(unpacked);
  execFileSync('/usr/bin/unzip', ['-qq', archive, '-d', unpacked]);
  const root = join(unpacked, 'MapLibre.xcframework');
  mutation(root, unpacked);
  const replacement = join(unpacked, 'replacement.zip');
  execFileSync('/usr/bin/zip', ['-q', '-r', replacement, 'MapLibre.xcframework'],
    { cwd: unpacked });
  renameSync(replacement, archive);
  const manifestPath = join(copy, 'manifest.json');
  const manifest = JSON.parse(readFileSync(manifestPath, 'utf8'));
  const bytes = readFileSync(archive);
  manifest.archive.bytes = bytes.length;
  manifest.archive.sha256 = createHash('sha256').update(bytes).digest('hex');
  const entryNames = execFileSync('/usr/bin/unzip', ['-Z', '-1', archive],
    { encoding: 'utf8' }).trimEnd().split('\n').sort();
  manifest.archive.entryCount = entryNames.length;
  manifest.archive.entryNamesSha256 = createHash('sha256')
    .update(`${entryNames.join('\n')}\n`).digest('hex');
  writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`);
};

test('intact archive and manifest pass independently', () => {
  assert.match(run(vendor), /archive\/provenance verified/);
});

for (const name of [
  'renderer.patch', 'xcode-compatibility.patch', 'LICENSE.maplibre.md',
  'line-pattern-fixtures.test.mjs', 'Package.swift', 'MapLibre.xcframework.zip',
]) {
  test(`missing ${name} fails closed`, () => withCopy((copy) => {
    rmSync(join(copy, name));
  }));
}

test('modified archive bytes fail closed', () => withCopy((copy) => {
  const file = join(copy, 'MapLibre.xcframework.zip');
  const bytes = readFileSync(file);
  bytes[bytes.length - 1] ^= 0x01;
  chmodSync(file, 0o644);
  writeFileSync(file, bytes);
}));

test('unsafe archive entry fails before extraction', () => withCopy((copy) => {
  const file = join(copy, 'MapLibre.xcframework.zip');
  const bytes = readFileSync(file);
  const entry = Buffer.from('MapLibre.xcframework/Info.plist');
  const at = bytes.lastIndexOf(entry);
  assert.ok(at >= 0);
  bytes[at] = '/'.charCodeAt(0);
  chmodSync(file, 0o644);
  writeFileSync(file, bytes);
}));

test('safe-looking extra archive entry fails against frozen entry set', () => withCopy((copy) => {
  const archive = join(copy, 'MapLibre.xcframework.zip');
  const extra = join(copy, 'MapLibre.xcframework', 'Unexpected.txt');
  mkdirSync(dirname(extra), { recursive: true });
  writeFileSync(extra, 'unexpected');
  execFileSync('/usr/bin/zip', ['-q', '-g', archive,
    'MapLibre.xcframework/Unexpected.txt'], { cwd: copy });
  const manifestPath = join(copy, 'manifest.json');
  const manifest = JSON.parse(readFileSync(manifestPath, 'utf8'));
  const bytes = readFileSync(archive);
  manifest.archive.bytes = bytes.length;
  manifest.archive.sha256 = createHash('sha256').update(bytes).digest('hex');
  writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`);
}, /outside the frozen manifest entry set/));

test('false architecture metadata fails closed', () => withCopy((copy) => {
  const file = join(copy, 'manifest.json');
  const manifest = JSON.parse(readFileSync(file, 'utf8'));
  manifest.archive.slices[0].architectures = ['x86_64'];
  writeFileSync(file, `${JSON.stringify(manifest, null, 2)}\n`);
}));

test('device framework simulator platform metadata fails closed', () => withCopy((copy) => {
  repackWithSliceMutation(copy, (root) => {
    const plist = join(root, 'ios-arm64', 'MapLibre.framework', 'Info.plist');
    execFileSync('/usr/bin/plutil', ['-replace', 'CFBundleSupportedPlatforms',
      '-json', '["iPhoneSimulator"]', plist]);
  });
}, /Nested framework supported platform mismatch: ios-arm64/));

test('device framework simulator SDK name fails closed', () => withCopy((copy) => {
  repackWithSliceMutation(copy, (root) => {
    const plist = join(root, 'ios-arm64', 'MapLibre.framework', 'Info.plist');
    execFileSync('/usr/bin/plutil', ['-replace', 'DTSDKName',
      '-string', 'iphonesimulator27.0', plist]);
  });
}, /Nested framework SDK name mismatch: ios-arm64/));

test('simulator framework device platform metadata fails closed', () => withCopy((copy) => {
  repackWithSliceMutation(copy, (root) => {
    const plist = join(root, 'ios-arm64_x86_64-simulator', 'MapLibre.framework', 'Info.plist');
    execFileSync('/usr/bin/plutil', ['-replace', 'DTPlatformName', '-string',
      'iphoneos', plist]);
  });
}, /Nested framework platform name mismatch: ios-arm64_x86_64-simulator/));

test('missing simulator architecture in actual Mach-O fails closed', () => withCopy((copy) => {
  repackWithSliceMutation(copy, (root, unpacked) => {
    const binary = join(root, 'ios-arm64_x86_64-simulator', 'MapLibre.framework', 'MapLibre');
    const thinned = join(unpacked, 'simulator-arm64');
    execFileSync('/usr/bin/lipo', [binary, '-thin', 'arm64', '-output', thinned]);
    renameSync(thinned, binary);
  });
}, /Mach-O architectures mismatch: ios-arm64_x86_64-simulator/));

test('unexpected device architecture in actual Mach-O fails closed', () => withCopy((copy) => {
  repackWithSliceMutation(copy, (root, unpacked) => {
    const device = join(root, 'ios-arm64', 'MapLibre.framework', 'MapLibre');
    const simulator = join(root, 'ios-arm64_x86_64-simulator', 'MapLibre.framework', 'MapLibre');
    const simulatorX86 = join(unpacked, 'simulator-x86_64');
    const extraDevice = join(unpacked, 'device-with-extra-arch');
    execFileSync('/usr/bin/lipo', [simulator, '-thin', 'x86_64', '-output', simulatorX86]);
    execFileSync('/usr/bin/lipo', ['-create', device, simulatorX86, '-output', extraDevice]);
    renameSync(extraDevice, device);
  });
}, /Mach-O architectures mismatch: ios-arm64/));
