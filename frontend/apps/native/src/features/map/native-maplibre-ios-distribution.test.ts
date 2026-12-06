import type { ExpoConfig } from 'expo/config';
import { describe, expect, it } from 'vitest';

import {
  inspectArchiveEntries,
  localMapLibreSpmSpec,
  installQuotedNativeBundlePath,
  installExpoConstantsPathSupport,
  materializeNativeMapLibrePackage,
  withNativeMapLibreLinePattern,
} from '../../../plugins/maplibre-native-line-pattern';

interface TestFiles {
  copyFileSync(source: string, target: string): void;
  mkdtempSync(prefix: string): string;
  mkdirSync(path: string, options?: { recursive: boolean }): void;
  readFileSync(path: string): Uint8Array;
  readFileSync(path: string, encoding: 'utf8'): string;
  writeFileSync(path: string, data: Uint8Array | string): void;
  rmSync(path: string, options: { recursive: boolean; force: boolean }): void;
}

interface ZipBytes extends Uint8Array {
  readUInt32LE(offset: number): number;
}

const builtin = process as unknown as {
  getBuiltinModule(name: 'node:fs'): TestFiles;
  getBuiltinModule(name: 'node:path'): { join(...paths: string[]): string };
  getBuiltinModule(name: 'node:os'): { tmpdir(): string };
  getBuiltinModule(name: 'node:buffer'): { Buffer: { from(value: Uint8Array): ZipBytes } };
  getBuiltinModule(name: 'node:url'): { fileURLToPath(value: URL): string };
  getBuiltinModule(name: 'node:child_process'): {
    execFileSync(command: string, args: string[], options: { encoding: 'utf8' }): string;
  };
};
const files = builtin.getBuiltinModule('node:fs');
const { join } = builtin.getBuiltinModule('node:path');
const { tmpdir } = builtin.getBuiltinModule('node:os');
const { Buffer: NodeBuffer } = builtin.getBuiltinModule('node:buffer');
const { fileURLToPath } = builtin.getBuiltinModule('node:url');
const VENDOR = fileURLToPath(new URL('../../../vendor/maplibre-native-line-pattern/', import.meta.url));
const MANIFEST = JSON.parse(files.readFileSync(join(VENDOR, 'manifest.json'), 'utf8')) as {
  archive: { entryCount: number; entryNamesSha256: string; slices: unknown[] };
};

function disposableRoot(): string {
  return files.mkdtempSync(join(tmpdir(), 'pinpop-w4-local-spm-'));
}

function removeDisposable(root: string): void {
  files.rmSync(root, { recursive: true, force: true });
}

function copyVendor(root: string): string {
  const vendor = join(root, 'vendor');
  files.mkdirSync(vendor);
  for (const name of ['manifest.json', 'Package.swift', 'MapLibre.xcframework.zip']) {
    files.copyFileSync(join(VENDOR, name), join(vendor, name));
  }
  return vendor;
}

function centralEntry(zip: ZipBytes, selectedName: string): {
  readonly cursor: number;
  readonly localName: number;
  readonly length: number;
} {
  const view = new DataView(zip.buffer, zip.byteOffset, zip.byteLength);
  let eocd = zip.length - 22;
  while (eocd >= 0 && view.getUint32(eocd, true) !== 0x06054b50) eocd -= 1;
  if (eocd < 0) throw new Error('ZIP directory missing in fixture');
  const count = view.getUint16(eocd + 10, true);
  let cursor = view.getUint32(eocd + 16, true);
  for (let index = 0; index < count; index += 1) {
    const length = view.getUint16(cursor + 28, true);
    const extra = view.getUint16(cursor + 30, true);
    const comment = view.getUint16(cursor + 32, true);
    const name = new TextDecoder().decode(zip.subarray(cursor + 46, cursor + 46 + length));
    if (name === selectedName) {
      const local = view.getUint32(cursor + 42, true);
      return { cursor, localName: local + 30, length };
    }
    cursor += 46 + length + extra + comment;
  }
  throw new Error('W3 ZIP test entry missing');
}

const config = {
  name: 'native',
  slug: 'native',
  plugins: ['@maplibre/maplibre-react-native', 'expo-font'],
  android: { package: 'com.anonymous.xnative' },
} satisfies ExpoConfig;

describe('W4 repository-owned iOS MapLibre distribution', () => {
  it('patches only the generated Expo Constants phase, idempotently and fail-closed', () => {
    const source = 'target "native" do\n  post_install do |installer|\n  end\nend\n';
    const patched = installExpoConstantsPathSupport(source);
    expect(patched).toContain("candidate.name == 'EXConstants'");
    expect(patched).toContain('PROJECT_DIR_BASENAME=$(basename "$PROJECT_DIR")');
    expect(patched).toContain('EXPO_CONSTANTS_PACKAGE_DIR="$PODS_TARGET_SRCROOT/.."');
    expect(patched).toContain("phases.first.shell_path = '/bin/bash'");
    expect(patched).not.toContain('File.write');
    expect(installExpoConstantsPathSupport(patched)).toBe(patched);
    expect(() => installExpoConstantsPathSupport('')).toThrow(/post-install hook/);
  });
  it('quotes the generated RN bundle command without changing its bundling mode', () => {
    const invocation = '`"$NODE_BINARY" --print "require(\'path\').dirname(require.resolve(\'react-native/package.json\')) + \'/scripts/react-native-xcode.sh\'"`';
    const phase = { name: '"Bundle React Native code and images"', shellScript: JSON.stringify(`export BUNDLE_COMMAND=export:embed\n${invocation}\n`) };
    const project = { hash: { project: { objects: { PBXShellScriptBuildPhase: { key: phase } } } } };
    installQuotedNativeBundlePath(project);
    expect(JSON.parse(phase.shellScript)).toContain('/bin/bash "$(');
    expect(JSON.parse(phase.shellScript)).toContain('BUNDLE_COMMAND=export:embed');
    const once = phase.shellScript;
    installQuotedNativeBundlePath(project);
    expect(phase.shellScript).toBe(once);
  });
  it('uses the official ios.spmSpec exactly once and preserves Android configuration', () => {
    const configured = withNativeMapLibreLinePattern(config);
    const maplibre = configured.plugins?.filter((entry) =>
      Array.isArray(entry) ? entry[0] === '@maplibre/maplibre-react-native' :
        entry === '@maplibre/maplibre-react-native');

    expect(maplibre).toHaveLength(1);
    expect(maplibre?.[0]).toEqual([
      '@maplibre/maplibre-react-native',
      { ios: { spmSpec: expect.stringMatching(
        /^\{ url: "file:\/\/\/.*\/\.expo\/maplibre-native-line-pattern", requirement: \{ kind: "exactVersion", version: "6\.26\.0-pinpop\.1" \}, product_name: "MapLibre" \}$/,
      ) } },
    ]);
    expect(configured.android).toEqual(config.android);
    expect(config.plugins).toEqual(['@maplibre/maplibre-react-native', 'expo-font']);
    expect(JSON.stringify(maplibre)).not.toContain('maplibre-gl-native-distribution');
    expect(() => withNativeMapLibreLinePattern({ ...config, plugins: [
      ['@maplibre/maplibre-react-native', { ios: { spmSpec: '{ url: "https://remote.invalid" }' } }],
    ] })).toThrow(/remote fallback is forbidden/);
    expect(() => withNativeMapLibreLinePattern({ ...config, plugins: [
      '@maplibre/maplibre-react-native', '@maplibre/maplibre-react-native',
    ] })).toThrow(/exactly one/);
  });

  it('recreates the same rootless unsigned package and tag at two clean paths', () => {
    const first = disposableRoot();
    const second = disposableRoot();
    const previousConfigCount = process.env.GIT_CONFIG_COUNT;
    const previousConfigKey = process.env.GIT_CONFIG_KEY_0;
    const previousConfigValue = process.env.GIT_CONFIG_VALUE_0;
    try {
      process.env.GIT_CONFIG_COUNT = '1';
      process.env.GIT_CONFIG_KEY_0 = 'commit.gpgsign';
      process.env.GIT_CONFIG_VALUE_0 = 'true';
      const a = materializeNativeMapLibrePackage(join(first, 'package'));
      const b = materializeNativeMapLibrePackage(join(second, 'package'));
      const repeated = materializeNativeMapLibrePackage(join(first, 'package'));
      expect(a).toMatchObject({ tag: '6.26.0-pinpop.1', commit: b.commit, tree: b.tree });
      expect(repeated).toEqual(a);
      expect(a.url).not.toBe(b.url);
      expect(localMapLibreSpmSpec(join(first, 'package'))).toContain(a.url);
      expect(files.readFileSync(join(first, 'package/.git/refs/tags/6.26.0-pinpop.1'),
        'utf8').trim()).toBe(a.commit);
      expect(files.readFileSync(join(first, 'package/.git/refs/heads/pinpop-local'),
        'utf8').trim()).toBe(a.commit);
    } finally {
      for (const [key, previous] of [
        ['GIT_CONFIG_COUNT', previousConfigCount],
        ['GIT_CONFIG_KEY_0', previousConfigKey],
        ['GIT_CONFIG_VALUE_0', previousConfigValue],
      ] as const) {
        if (previous === undefined) delete process.env[key];
        else process.env[key] = previous;
      }
      removeDisposable(first);
      removeDisposable(second);
    }
  }, 30_000);

  it('keeps Unicode and spaces in the Git-facing local repository path', () => {
    const root = disposableRoot();
    try {
      const packageRoot = join(root, '핀팝 local package');
      const identity = materializeNativeMapLibrePackage(packageRoot);
      const spec = localMapLibreSpmSpec(packageRoot);
      const url = `file://${packageRoot}`;
      expect(spec).toContain(JSON.stringify(url));
      expect(spec).not.toContain('%');
      const { execFileSync } = builtin.getBuiltinModule('node:child_process');
      expect(execFileSync('git', ['ls-remote', url, 'refs/tags/6.26.0-pinpop.1'],
        { encoding: 'utf8' })).toContain(identity.commit);
      expect(localMapLibreSpmSpec(join(root, '#{notRuby}'))).toContain('\\#{notRuby}');
    } finally {
      removeDisposable(root);
    }
  }, 30_000);

  it('rejects missing/tampered archive, wrong architecture, and changed local tag/commit', () => {
    const root = disposableRoot();
    try {
      const vendor = copyVendor(root);
      const output = join(root, 'package');
      files.rmSync(join(vendor, 'MapLibre.xcframework.zip'), { force: true, recursive: false });
      expect(() => materializeNativeMapLibrePackage(output, vendor)).toThrow();
      files.copyFileSync(join(VENDOR, 'MapLibre.xcframework.zip'), join(vendor, 'MapLibre.xcframework.zip'));
      const archive = NodeBuffer.from(files.readFileSync(join(vendor, 'MapLibre.xcframework.zip')));
      archive[123] = archive[123]! ^ 1;
      files.writeFileSync(join(vendor, 'MapLibre.xcframework.zip'), archive);
      expect(() => materializeNativeMapLibrePackage(output, vendor)).toThrow(/digest mismatch/);
      files.copyFileSync(join(VENDOR, 'MapLibre.xcframework.zip'), join(vendor, 'MapLibre.xcframework.zip'));
      const wrong = JSON.parse(files.readFileSync(join(vendor, 'manifest.json'), 'utf8')) as {
        archive: { slices: { architectures: string[] }[] };
      };
      wrong.archive.slices[1]!.architectures = ['arm64'];
      files.writeFileSync(join(vendor, 'manifest.json'), `${JSON.stringify(wrong)}\n`);
      expect(() => materializeNativeMapLibrePackage(output, vendor)).toThrow(/architectures/);
      files.copyFileSync(join(VENDOR, 'manifest.json'), join(vendor, 'manifest.json'));
      const generated = materializeNativeMapLibrePackage(output, vendor);
      files.writeFileSync(join(output, '.git/refs/tags/6.26.0-pinpop.1'), `${'0'.repeat(40)}\n`);
      expect(() => materializeNativeMapLibrePackage(output, vendor)).toThrow();
      files.writeFileSync(join(output, '.git/refs/tags/6.26.0-pinpop.1'), `${generated.commit}\n`);
      files.writeFileSync(join(output, '.git/refs/heads/pinpop-local'), `${'0'.repeat(40)}\n`);
      expect(() => materializeNativeMapLibrePackage(output, vendor)).toThrow();
      expect(generated.commit).toMatch(/^[0-9a-f]{40}$/);
    } finally {
      removeDisposable(root);
    }
  }, 30_000);

  it('rejects traversal, symlink and unexpected ZIP entries before extraction', () => {
    const baseline = files.readFileSync(join(VENDOR, 'MapLibre.xcframework.zip'));
    const expected = MANIFEST.archive;
    expect(inspectArchiveEntries(baseline, expected)).toHaveLength(expected.entryCount);
    const entryName = 'MapLibre.xcframework/Info.plist';
    const traversing = NodeBuffer.from(baseline);
    const entry = centralEntry(traversing, entryName);
    traversing.set(new TextEncoder().encode('../'), entry.cursor + 46);
    expect(() => inspectArchiveEntries(traversing, expected)).toThrow(/Unsafe ZIP entry/);

    const symlink = NodeBuffer.from(baseline);
    const symlinkEntry = centralEntry(symlink, entryName);
    new DataView(symlink.buffer, symlink.byteOffset, symlink.byteLength)
      .setUint32(symlinkEntry.cursor + 38, 0o120777 * 65536, true);
    expect(() => inspectArchiveEntries(symlink, expected)).toThrow(/Symlink or special/);

    const unexpected = NodeBuffer.from(baseline);
    const unexpectedEntry = centralEntry(unexpected, entryName);
    const renamed = new TextEncoder().encode('MapLibre.xcframework/Info.plisx');
    expect(renamed.length).toBe(unexpectedEntry.length);
    unexpected.set(renamed, unexpectedEntry.cursor + 46);
    unexpected.set(renamed, unexpectedEntry.localName);
    expect(() => inspectArchiveEntries(unexpected, expected)).toThrow(/Unexpected ZIP entry names/);
  });
});
