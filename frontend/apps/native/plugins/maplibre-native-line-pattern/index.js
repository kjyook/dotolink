const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const { createHash } = require('node:crypto');
const {
  existsSync,
  lstatSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  realpathSync,
  renameSync,
  rmSync,
  writeFileSync,
} = require('node:fs');
const { basename, dirname, join, relative, resolve } = require('node:path');
const { pathToFileURL } = require('node:url');
const { withDangerousMod, withPodfile, withFinalizedMod } = require('expo/config-plugins');

const NATIVE_ROOT = realpathSync(resolve(__dirname, '../..'));
const VENDOR_ROOT = join(NATIVE_ROOT, 'vendor/maplibre-native-line-pattern');
const LOCAL_PACKAGE_NAME = 'maplibre-native-line-pattern';
const MAPLIBRE_PLUGIN = '@maplibre/maplibre-react-native';
const PACKAGE_TAG = '6.26.0-pinpop.1';
const PACKAGE_AUTHOR = 'PinPop Local Package <local-package@pinpop.invalid>';
const PACKAGE_DATE = '2000-01-01T00:00:00Z';
const PACKAGE_MESSAGE = 'PinPop MapLibre Native 6.26.0 package';
const DEVICE_SLICE = 'ios-arm64';
const SIMULATOR_SLICE = 'ios-arm64_x86_64-simulator';

function sha256(bytes) {
  return createHash('sha256').update(bytes).digest('hex');
}

function regularFile(path) {
  assert.ok(lstatSync(path).isFile(), `Expected a regular W3 file: ${basename(path)}`);
  return readFileSync(path);
}

function readVendor(vendorRoot) {
  const manifest = JSON.parse(regularFile(join(vendorRoot, 'manifest.json')).toString('utf8'));
  assert.equal(manifest.schemaVersion, 1);
  assert.deepEqual(manifest.upstream, {
    tag: 'ios-v6.26.0',
    commit: '29f90974f05991752f8c40354ed8adc73b116b52',
  });
  assert.equal(manifest.archive?.name, 'MapLibre.xcframework.zip');
  assert.deepEqual(
    manifest.archive.slices.map(({ identifier, architectures }) => ({ identifier, architectures })),
    [
      { identifier: DEVICE_SLICE, architectures: ['arm64'] },
      { identifier: SIMULATOR_SLICE, architectures: ['arm64', 'x86_64'] },
    ],
    'W3 manifest must contain exactly the device and simulator architectures',
  );
  const template = regularFile(join(vendorRoot, 'Package.swift'));
  assert.equal(sha256(template), manifest.files.packageTemplateSha256, 'Package.swift digest mismatch');
  const archive = regularFile(join(vendorRoot, manifest.archive.name));
  assert.equal(archive.length, manifest.archive.bytes, 'W3 archive size mismatch');
  assert.equal(sha256(archive), manifest.archive.sha256, 'W3 archive digest mismatch');
  inspectArchiveEntries(archive, manifest.archive);
  return { manifest, archive, template };
}

/** Validate ZIP paths and types before passing a byte-for-byte copy to unzip. */
function inspectArchiveEntries(archive, expected) {
  assert.ok(archive.length >= 22, 'ZIP directory is missing');
  let eocd = -1;
  for (let cursor = archive.length - 22; cursor >= Math.max(0, archive.length - 65557); cursor--) {
    if (archive.readUInt32LE(cursor) === 0x06054b50) {
      eocd = cursor;
      break;
    }
  }
  assert.ok(eocd >= 0, 'ZIP directory is missing');
  const count = archive.readUInt16LE(eocd + 10);
  const centralLength = archive.readUInt32LE(eocd + 12);
  const centralStart = archive.readUInt32LE(eocd + 16);
  assert.equal(count, archive.readUInt16LE(eocd + 8), 'Split ZIP is unsupported');
  assert.ok(count > 0 && count < 65535, 'ZIP entry count is invalid');
  assert.equal(eocd + 22 + archive.readUInt16LE(eocd + 20), archive.length);
  assert.equal(centralStart + centralLength, eocd, 'ZIP directory length is invalid');
  const names = new Set();
  let cursor = centralStart;
  for (let index = 0; index < count; index++) {
    assert.ok(cursor + 46 <= eocd && archive.readUInt32LE(cursor) === 0x02014b50,
      'ZIP central entry is invalid');
    const flags = archive.readUInt16LE(cursor + 8);
    const method = archive.readUInt16LE(cursor + 10);
    const compressedLength = archive.readUInt32LE(cursor + 20);
    const nameLength = archive.readUInt16LE(cursor + 28);
    const extraLength = archive.readUInt16LE(cursor + 30);
    const commentLength = archive.readUInt16LE(cursor + 32);
    const mode = archive.readUInt32LE(cursor + 38) >>> 16;
    const localOffset = archive.readUInt32LE(cursor + 42);
    const nameBytes = archive.subarray(cursor + 46, cursor + 46 + nameLength);
    assert.ok(cursor + 46 + nameLength + extraLength + commentLength <= eocd,
      'ZIP central entry extends beyond its directory');
    const name = nameBytes.toString('utf8');
    assert.ok(nameBytes.equals(Buffer.from(name, 'utf8')), 'ZIP entry name must be UTF-8');
    const components = (name.endsWith('/') ? name.slice(0, -1) : name).split('/');
    assert.ok(
      name.startsWith('MapLibre.xcframework/') &&
        !name.includes('\\') &&
        !name.includes('\0') &&
        components.every((component) => component !== '' && component !== '.' && component !== '..'),
      `Unsafe ZIP entry: ${name}`,
    );
    assert.ok(!names.has(name), `Duplicate ZIP entry: ${name}`);
    assert.ok((flags & 1) === 0 && (method === 0 || method === 8), `Unsupported ZIP entry: ${name}`);
    assert.ok([0, 0o100000, 0o040000].includes(mode & 0o170000),
      `Symlink or special ZIP entry: ${name}`);
    assert.ok(localOffset + 30 <= centralStart && archive.readUInt32LE(localOffset) === 0x04034b50,
      `ZIP local entry is invalid: ${name}`);
    assert.equal(archive.readUInt16LE(localOffset + 6), flags,
      `ZIP local flags mismatch: ${name}`);
    assert.equal(archive.readUInt16LE(localOffset + 8), method,
      `ZIP local method mismatch: ${name}`);
    const localNameLength = archive.readUInt16LE(localOffset + 26);
    const localExtraLength = archive.readUInt16LE(localOffset + 28);
    assert.ok(
      archive.subarray(localOffset + 30, localOffset + 30 + localNameLength).equals(nameBytes) &&
        localOffset + 30 + localNameLength + localExtraLength + compressedLength <= centralStart,
      `ZIP local entry mismatch: ${name}`,
    );
    names.add(name);
    cursor += 46 + nameLength + extraLength + commentLength;
  }
  assert.equal(cursor, eocd, 'ZIP central directory has trailing content');
  const sorted = [...names].sort();
  assert.equal(sorted.length, expected.entryCount, 'Unexpected ZIP entry count');
  assert.equal(sha256(Buffer.from(`${sorted.join('\n')}\n`)), expected.entryNamesSha256,
    'Unexpected ZIP entry names');
  for (const slice of [DEVICE_SLICE, SIMULATOR_SLICE]) {
    assert.ok(names.has(`MapLibre.xcframework/${slice}/MapLibre.framework/MapLibre`),
      `Missing framework binary: ${slice}`);
  }
  return sorted;
}

function fileTreeDigest(root) {
  const files = [];
  const visit = (directory) => {
    for (const name of readdirSync(directory).sort()) {
      const path = join(directory, name);
      const info = lstatSync(path);
      assert.ok(!info.isSymbolicLink(), 'Extracted framework cannot contain symlinks');
      if (info.isDirectory()) visit(path);
      else {
        assert.ok(info.isFile(), 'Extracted framework contains a special file');
        files.push({ path: relative(root, path).split('\\').join('/'), bytes: info.size,
          digest: sha256(readFileSync(path)) });
      }
    }
  };
  visit(root);
  return {
    count: files.length,
    sha256: sha256(Buffer.from(files.map(({ path, bytes, digest }) =>
      `${path}\0${bytes}\0${digest}\n`).join(''))),
  };
}

function validateExtracted(packageRoot, manifest) {
  const xcframework = join(packageRoot, 'MapLibre.xcframework');
  assert.ok(lstatSync(xcframework).isDirectory(), 'Extracted XCFramework is missing');
  for (const slice of manifest.archive.slices) {
    const framework = join(xcframework, slice.identifier, 'MapLibre.framework');
    assert.deepEqual(fileTreeDigest(framework), slice.framework,
      `Extracted framework digest mismatch: ${slice.identifier}`);
    assert.equal(sha256(regularFile(join(framework, 'MapLibre'))), slice.binarySha256,
      `Extracted binary digest mismatch: ${slice.identifier}`);
  }
}

function isolatedGitEnvironment(templateDirectory) {
  const environment = Object.fromEntries(
    Object.entries(process.env).filter(([key]) => !key.startsWith('GIT_')),
  );
  return {
    ...environment,
    GIT_CONFIG_NOSYSTEM: '1',
    GIT_CONFIG_GLOBAL: '/dev/null',
    GIT_CONFIG_SYSTEM: '/dev/null',
    GIT_TEMPLATE_DIR: templateDirectory,
    GIT_AUTHOR_NAME: 'PinPop Local Package',
    GIT_AUTHOR_EMAIL: 'local-package@pinpop.invalid',
    GIT_AUTHOR_DATE: PACKAGE_DATE,
    GIT_COMMITTER_NAME: 'PinPop Local Package',
    GIT_COMMITTER_EMAIL: 'local-package@pinpop.invalid',
    GIT_COMMITTER_DATE: PACKAGE_DATE,
  };
}

function git(cwd, environment, args, input) {
  return execFileSync('git', [...args], {
    cwd,
    env: environment,
    encoding: 'utf8',
    input,
    maxBuffer: 1024 * 1024,
  }).trim();
}

function assertPackageIdentity(packageRoot, environment, expected, manifest, template) {
  assert.ok(lstatSync(join(packageRoot, '.git')).isDirectory(), 'Local package Git directory is missing');
  assert.deepEqual(readdirSync(packageRoot).sort(), ['.git', 'MapLibre.xcframework', 'Package.swift']);
  assert.equal(sha256(regularFile(join(packageRoot, 'Package.swift'))), sha256(template));
  validateExtracted(packageRoot, manifest);
  assert.equal(git(packageRoot, environment, ['rev-parse', 'HEAD']), expected.commit);
  assert.equal(git(packageRoot, environment, ['rev-parse', 'HEAD^{tree}']), expected.tree);
  assert.equal(git(packageRoot, environment, ['rev-parse', `refs/tags/${PACKAGE_TAG}`]), expected.commit);
  assert.equal(git(packageRoot, environment, ['cat-file', '-t', `refs/tags/${PACKAGE_TAG}`]), 'commit');
  assert.equal(git(packageRoot, environment, ['rev-list', '--parents', '-n', '1', 'HEAD']), expected.commit);
  assert.equal(git(packageRoot, environment, ['status', '--porcelain']), '');
  assert.equal(git(packageRoot, environment, ['for-each-ref', '--format=%(refname)', 'refs/tags']),
    `refs/tags/${PACKAGE_TAG}`);
  const commitBody = git(packageRoot, environment, ['cat-file', '-p', 'HEAD']);
  assert.equal(commitBody,
    `tree ${expected.tree}\n` +
      `author ${PACKAGE_AUTHOR} 946684800 +0000\n` +
      `committer ${PACKAGE_AUTHOR} 946684800 +0000\n\n${PACKAGE_MESSAGE}`);
}

/** Only exact tracked inputs may produce the ignored, reproducible SPM repository. */
function materializeNativeMapLibrePackage(packageRoot, vendorRoot = VENDOR_ROOT) {
  packageRoot = resolve(packageRoot);
  const { manifest, archive, template } = readVendor(vendorRoot);
  mkdirSync(dirname(packageRoot), { recursive: true });
  const staging = mkdtempSync(join(dirname(packageRoot), '.maplibre-line-pattern-'));
  const stagingPackage = join(staging, 'package');
  const environment = isolatedGitEnvironment(join(staging, 'empty-git-template'));
  try {
    mkdirSync(stagingPackage);
    mkdirSync(environment.GIT_TEMPLATE_DIR);
    const archiveCopy = join(staging, 'verified-archive.zip');
    writeFileSync(archiveCopy, archive);
    execFileSync('/usr/bin/unzip', ['-qq', archiveCopy, '-d', stagingPackage],
      { encoding: 'utf8', maxBuffer: 1024 * 1024 });
    writeFileSync(join(stagingPackage, 'Package.swift'), template);
    validateExtracted(stagingPackage, manifest);
    git(stagingPackage, environment, ['init', '--quiet', '--object-format=sha1',
      '--initial-branch=pinpop-local', `--template=${environment.GIT_TEMPLATE_DIR}`]);
    git(stagingPackage, environment, ['-c', 'core.autocrlf=false', '-c', 'core.filemode=true',
      'add', '--', 'Package.swift', 'MapLibre.xcframework']);
    const tree = git(stagingPackage, environment, ['write-tree']);
    const commit = git(stagingPackage, environment, ['-c', 'commit.gpgsign=false',
      'commit-tree', tree], `${PACKAGE_MESSAGE}\n`);
    git(stagingPackage, environment, ['update-ref', 'HEAD', commit]);
    git(stagingPackage, environment, ['update-ref', `refs/tags/${PACKAGE_TAG}`, commit]);
    const expected = { commit, tree };
    assertPackageIdentity(stagingPackage, environment, expected, manifest, template);
    if (existsSync(packageRoot)) {
      assert.ok(lstatSync(packageRoot).isDirectory(), 'Local package path must be a directory');
      assertPackageIdentity(packageRoot, environment, expected, manifest, template);
    } else {
      renameSync(stagingPackage, packageRoot);
      assertPackageIdentity(packageRoot, environment, expected, manifest, template);
    }
    return { url: pathToFileURL(packageRoot).href, tag: PACKAGE_TAG, commit, tree };
  } finally {
    rmSync(staging, { recursive: true, force: true });
  }
}

function localMapLibreSpmSpec(packageRoot) {
  // Xcode passes file repository references to Git as filesystem paths. A URL-
  // encoded Korean/space-containing path is otherwise looked up literally.
  const url = `file://${resolve(packageRoot)}`;
  // This string is embedded in a Ruby Podfile, whose interpolation syntax must
  // stay literal even if the checkout directory contains a '#' character.
  const rubyUrl = JSON.stringify(url).replaceAll('#', '\\#');
  return `{ url: ${rubyUrl}, requirement: { kind: "exactVersion", version: "${PACKAGE_TAG}" }, product_name: "MapLibre" }`;
}

function installQuotedNativeBundlePath(project) {
  const phases = Object.values(project.hash.project.objects.PBXShellScriptBuildPhase);
  const bundle = phases.filter((phase) => typeof phase === 'object' && phase.name === '"Bundle React Native code and images"');
  assert.equal(bundle.length, 1, 'Expected one Native bundle phase');
  const script = JSON.parse(bundle[0].shellScript);
  const lines = script.split('\n');
  const index = lines.findIndex((line) => line.includes('/scripts/react-native-xcode.sh'));
  assert.ok(index >= 0, 'Missing Native bundle invocation');
  const invocation = lines[index].trim();
  if (invocation.startsWith('`') && invocation.endsWith('`')) {
    lines[index] = '/bin/bash "$(' + invocation.slice(1, -1) + ')"';
  } else {
    assert.ok(invocation.startsWith('/bin/bash "$('), 'Unexpected Native bundle invocation');
  }
  bundle[0].shellScript = JSON.stringify(lines.join('\n'));
  return project;
}

function installExpoConstantsPathSupport(podfile) {
  const marker = '# pinpop-expo-constants-paths';
  if (podfile.includes(marker)) return podfile;
  const hook = 'post_install do |installer|';
  assert.equal(podfile.split(hook).length, 2, 'Expected one CocoaPods post-install hook');
  // SDK 57's Constants phase executes an unquoted path through bash -c and its
  // script also calls basename without quoting PROJECT_DIR. Patch only this
  // generated phase; never modify dependency files shared by other checkouts.
  const patch = String.raw`
    ${marker}
    constants = installer.pod_targets.find { |target| target.pod_name == 'EXConstants' }
    raise 'Missing EXConstants pod target' unless constants
    root = constants.file_accessors.first.path_list.root
    script = File.read(root.join('../scripts/get-app-config-ios.sh'))
    basename = 'PROJECT_DIR_BASENAME=$(basename $PROJECT_DIR)'
    package_root = 'EXPO_CONSTANTS_PACKAGE_DIR="$(cd "$(dirname "${'${BASH_SOURCE[0]}'}")/.." && pwd -P)"'
    raise 'Unexpected Expo Constants script layout' unless script.include?(basename) && script.include?(package_root)
    script = script.sub(basename, 'PROJECT_DIR_BASENAME=$(basename "$PROJECT_DIR")')
    script = script.sub(package_root, 'EXPO_CONSTANTS_PACKAGE_DIR="$PODS_TARGET_SRCROOT/.."')
    target = installer.pods_project.native_targets.find { |candidate| candidate.name == 'EXConstants' }
    phases = target.shell_script_build_phases.select { |phase| phase.shell_script.include?('get-app-config-ios.sh') }
    raise 'Expected one Expo Constants config phase' unless phases.length == 1
    phases.first.shell_path = '/bin/bash'
    phases.first.shell_script = script
`;
  return podfile.replace(hook, hook + patch);
}

function withNativeMapLibreLinePattern(config) {
  const packageRoot = join(NATIVE_ROOT, '.expo', LOCAL_PACKAGE_NAME);
  const spec = localMapLibreSpmSpec(packageRoot);
  const plugins = config.plugins ?? [];
  const matches = plugins.filter((plugin) =>
    Array.isArray(plugin) ? plugin[0] === MAPLIBRE_PLUGIN : plugin === MAPLIBRE_PLUGIN);
  assert.equal(matches.length, 1, 'Expected exactly one official MapLibre Expo plugin');
  const updated = plugins.map((plugin) => {
    const name = Array.isArray(plugin) ? plugin[0] : plugin;
    if (name !== MAPLIBRE_PLUGIN) return plugin;
    const props = Array.isArray(plugin) ? plugin[1] : undefined;
    assert.ok(props === undefined || (typeof props === 'object' && props !== null));
    const ios = props?.ios;
    assert.ok(ios === undefined || typeof ios === 'object');
    assert.ok(ios?.spmSpec === undefined || ios.spmSpec === spec,
      'Unexpected MapLibre Swift package override; remote fallback is forbidden');
    return [MAPLIBRE_PLUGIN, { ...props, ios: { ...ios, spmSpec: spec } }];
  });
  const encoded = withPodfile({ ...config, plugins: updated }, (mod) => {
    // CocoaPods 1.17 captures node stdout as BINARY; RN interpolates its resolved
    // Unicode path into UTF-8 Ruby strings. Normalize text at that boundary only.
    const marker = '# pinpop-node-path-utf8';
    if (!mod.modResults.contents.includes(marker)) {
      mod.modResults.contents = `${marker}
module PinPopNodePathEncoding
  def execute_command(executable, command, *arguments)
    output = super
    return output unless File.basename(executable.to_s) == 'node'
    text = output.dup.force_encoding(Encoding::UTF_8)
    raise 'Node path output is not valid UTF-8' unless text.valid_encoding?
    text
  end
end
Pod::Executable.singleton_class.prepend(PinPopNodePathEncoding)
\n${mod.modResults.contents}`;
    }
    mod.modResults.contents = installExpoConstantsPathSupport(mod.modResults.contents);
    return mod;
  });
  const generated = withDangerousMod(encoded, [
    'ios',
    async (mod) => {
      assert.equal(realpathSync(mod.modRequest.projectRoot), NATIVE_ROOT,
        'MapLibre package must use the current Native checkout');
      const expoRoot = dirname(packageRoot);
      if (existsSync(expoRoot)) {
        assert.ok(lstatSync(expoRoot).isDirectory(), 'Local Expo output must not be a symlink');
      }
      materializeNativeMapLibrePackage(packageRoot);
      return mod;
    },
  ]);
  // Expo's late bundle-phase mod replaces the template script; quote its final
  // generated form after all ordinary Xcode mods have finished.
  return withFinalizedMod(generated, ['ios', async (mod) => {
    const file = join(mod.modRequest.platformProjectRoot, `${mod.modRequest.projectName}.xcodeproj`, 'project.pbxproj');
    let matches = 0;
    const source = readFileSync(file, 'utf8').replace(/shellScript = ("(?:\\.|[^"\\])*");/g, (line, serialized) => {
      if (!JSON.parse(serialized).includes('/scripts/react-native-xcode.sh')) return line;
      matches += 1;
      const phase = { name: '"Bundle React Native code and images"', shellScript: serialized };
      installQuotedNativeBundlePath({ hash: { project: { objects: { PBXShellScriptBuildPhase: { bundle: phase } } } } });
      return `shellScript = ${phase.shellScript};`;
    });
    assert.equal(matches, 1, 'Expected one finalized Native bundle invocation');
    writeFileSync(file, source, 'utf8');
    return mod;
  }]);
}

module.exports = {
  inspectArchiveEntries,
  materializeNativeMapLibrePackage,
  localMapLibreSpmSpec,
  installQuotedNativeBundlePath,
  installExpoConstantsPathSupport,
  withNativeMapLibreLinePattern,
};
