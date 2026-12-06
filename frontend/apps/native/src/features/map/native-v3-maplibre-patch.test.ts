import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

const REPOSITORY_ROOT = new URL('../../../../../../', import.meta.url);
const PATCH_PATH = new URL('patches/maplibre-react-native-11.3.6.patch', REPOSITORY_ROOT);

const EXPECTED_PATCH_FILES = [
  'android/src/main/java/org/maplibre/reactnative/components/images/MLRNImages.kt',
  'android/src/main/java/org/maplibre/reactnative/components/images/MLRNImagesManager.kt',
  'android/src/main/java/org/maplibre/reactnative/utils/DownloadMapImageTask.java',
  'ios/components/images/MLRNImageLoader.h',
  'ios/components/images/MLRNImageLoader.m',
  'ios/components/images/MLRNImageQueueOperation.m',
  'ios/components/images/MLRNImages.h',
  'ios/components/images/MLRNImages.m',
  'ios/components/images/MLRNImagesComponentView.mm',
  'lib/commonjs/components/images/Images.js',
  'lib/commonjs/components/images/ImagesNativeComponent.ts',
  'lib/module/components/images/Images.js',
  'lib/module/components/images/ImagesNativeComponent.ts',
  'lib/typescript/commonjs/components/images/Images.d.ts',
  'lib/typescript/commonjs/components/images/ImagesNativeComponent.d.ts',
  'lib/typescript/module/components/images/Images.d.ts',
  'lib/typescript/module/components/images/ImagesNativeComponent.d.ts',
  'src/components/images/Images.tsx',
  'src/components/images/ImagesNativeComponent.ts',
] as const;

function readRepositoryFile(path: string): string {
  return readFileSync(new URL(path, REPOSITORY_ROOT), 'utf8');
}

function patchSection(patch: string, path: string): string {
  const start = patch.indexOf(`diff --git a/${path} b/${path}`);
  if (start < 0) throw new Error(`Missing patch section: ${path}`);
  const next = patch.indexOf('\ndiff --git ', start + 1);
  return patch.slice(start, next < 0 ? undefined : next);
}

describe('Native V3 exact MapLibre patch contract', () => {
  const patch = readFileSync(PATCH_PATH, 'utf8');

  it('pins one exact package version and binds the tracked patch in workspace and lockfile', () => {
    const nativePackage = JSON.parse(readRepositoryFile('frontend/apps/native/package.json')) as {
      dependencies?: Record<string, string>;
    };
    const workspace = readRepositoryFile('pnpm-workspace.yaml');
    const lockfile = readRepositoryFile('pnpm-lock.yaml');

    expect(nativePackage.dependencies?.['@maplibre/maplibre-react-native']).toBe('11.3.6');
    expect(workspace).toMatch(
      /["']@maplibre\/maplibre-react-native@11\.3\.6["']: patches\/maplibre-react-native-11\.3\.6\.patch/,
    );
    expect(lockfile).toMatch(/'@maplibre\/maplibre-react-native@11\.3\.6': [a-f0-9]{64}/);
    const patchHash = createHash('sha256').update(readFileSync(PATCH_PATH)).digest('hex');
    expect(lockfile).toContain(`'@maplibre/maplibre-react-native@11.3.6': ${patchHash}`);
    expect(lockfile).toContain(`@maplibre/maplibre-react-native@11.3.6(patch_hash=${patchHash})`);
  });

  it('changes only the approved Images acknowledgement implementation surface', () => {
    const patchedFiles = [...patch.matchAll(/^diff --git a\/(.+?) b\//gm)]
      .map((match) => match[1]!)
      .sort();

    expect(patchedFiles).toEqual([...EXPECTED_PATCH_FILES].sort());
  });

  it('delivers distinct Android missing-image events without changing registration events', () => {
    const source = readRepositoryFile(
      'frontend/apps/native/node_modules/@maplibre/maplibre-react-native/android/src/main/java/org/maplibre/reactnative/components/images/MLRNImages.kt',
    );
    const missing = source.match(/inner class OnImageMissingEvent\([\s\S]*?\n    }/)?.[0];
    const registration = source.match(/inner class OnImageRegistrationEvent\([\s\S]*?\n    }/)?.[0];

    expect(missing).toContain('override fun canCoalesce(): Boolean = false');
    expect(missing).toContain('override fun getEventName() = "onImageMissing"');
    expect(registration).toContain('override fun getEventName() = "onImageRegistration"');
    expect(registration).not.toContain('canCoalesce');
    expect(patch.match(/^\+.*override fun canCoalesce/gm)).toHaveLength(1);
  });

  it('keeps source, runtime builds, declarations and Codegen on the same event shape', () => {
    for (const marker of [
      'export type ImageRegistrationEvent',
      'registrationId?: string',
      'onImageRegistration?:',
      'requestedImageCount: number',
      'requestedImageCount: CodegenTypes.Int32',
      'onImageRegistration?: CodegenTypes.DirectEventHandler<ImageRegistrationEvent>',
      'registrationId: registrationId',
      'onImageRegistration: onImageRegistration',
    ]) {
      expect(patch).toContain(marker);
    }

    expect(patch).not.toContain('imageIds:');
    expect(patch).not.toContain('rawError:');
    expect(patch).not.toContain('imageUri:');
  });

  it('makes Android ready depend on full decode, replacement and current style identity', () => {
    expect(patch).toContain('requested == requestedImageCount');
    expect(patch).toContain('loaded == requestedImageCount');
    expect(patch).toContain('applied == requestedImageCount');
    expect(patch).toContain('candidateMap.style === candidateStyle');
    expect(patch).toContain('candidateStyle === style');
    expect(patch).toContain('registrationTerminalGeneration != generation');
    expect(patch).toContain('finishRegistration(currentRegistrationId, generation');
    expect(patch).toContain('Failed to load registration bitmap');
  });

  it('starts Android registration only after one complete React prop transaction', () => {
    expect(patch).toContain('private val pendingImages = mutableMapOf<String, ImageEntry>()');
    expect(patch).toContain('fun onAfterUpdateTransaction(context: Context)');
    expect(patch).toContain('override fun onAfterUpdateTransaction(view: MLRNImages)');
    expect(patch).toContain('view.onAfterUpdateTransaction(context)');
    expect(patch).toContain('pendingImages.putAll(images)');
    expect(patch).not.toMatch(/map\?\.let \{ mapInstance ->\s+if \(mapInstance\.style != null\)/);
  });

  it('schedules iOS registration after map, props and current style converge', () => {
    expect(patch).toContain('registrationScheduledGeneration');
    expect(patch).toContain('[self _scheduleRegistration];');
    expect(patch).toContain('[map getStyle:^(MLNStyle *style)');
    expect(patch).toContain('strongSelf.map.style != style');
    expect(patch).toContain('requestedImageCount:strongSelf.images.count');
    expect(patch).not.toContain('[_view addToMap];');
  });

  it('makes iOS finish every success/failure slot and reject stale style completion', () => {
    expect(patch).toContain('imageLoadedBlock(img != nil, applied);');
    expect(patch).toContain('imagesLeftToLoad--;');
    expect(patch).toContain('remoteLoadedCount == remoteImages.count');
    expect(patch).toContain('remoteAppliedCount == remoteImages.count');
    expect(patch).toContain('strongSelf.map.style == candidateStyle && candidateStyle == style');
    expect(patch).toContain('strongSelf.registrationGeneration == generation');
    expect(patch).toContain('strongSelf.registrationTerminalGeneration != generation');
  });

  it('preserves the requested iOS logical image scale before existing SDF and style registration', () => {
    const queue = patchSection(patch, 'ios/components/images/MLRNImageQueueOperation.m');
    const normalizeIndex = queue.indexOf('isfinite(requestedScale) && requestedScale > 0.0');
    const rebuildIndex = queue.indexOf('imageWithCGImage:image.CGImage');
    const renderingModeIndex = queue.indexOf('imageWithRenderingMode:renderingMode');
    const sdfIndex = queue.indexOf('if (image && strongSelf.sdf)');

    expect(queue).toContain('#import <math.h>');
    expect(queue).toContain('CGFloat requestedScale = strongSelf.scale;');
    expect(queue).toContain('? requestedScale');
    expect(queue).toContain(': 1.0;');
    expect(queue).toContain('scale:imageScale');
    expect(queue).toContain('orientation:image.imageOrientation');
    expect(queue).toContain('UIImageRenderingMode renderingMode = image.renderingMode;');
    expect(normalizeIndex).toBeGreaterThan(-1);
    expect(rebuildIndex).toBeGreaterThan(normalizeIndex);
    expect(renderingModeIndex).toBeGreaterThan(rebuildIndex);
    expect(sdfIndex).toBeGreaterThan(renderingModeIndex);
    expect(patch).toContain('[currentStyle setImage:img forName:imageName];');
  });

  it('absorbs transient missing callbacks only for images owned by the active registration', () => {
    expect(patch).toContain('if (registrationId != null) return images.containsKey(id)');
    expect(patch).toContain(
      'if (self.registrationId != nil) return self.images[imageName] != nil;',
    );
    expect(patch).not.toContain('if (registrationId != null) return false');
    expect(patch).not.toContain('if (self.registrationId != nil) return false;');
  });
});
