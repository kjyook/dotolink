import squirrelImage from '../../../assets/map-location/pinpop-current-location-squirrel-acorn.png';
import { MENTOR_DEMO_MAP_OVERLAY_PLACEMENT } from '@pinpop/shared';

import type {
  NativeAssetSourceResolver,
  NativeUserApprovedThemeImageEntry,
} from './native-user-approved-theme-assets';

type NativeUserLocationZoomScale = [
  'interpolate',
  ['linear'],
  ['zoom'],
  number,
  number,
  number,
  number,
  number,
  number,
  number,
  number,
  number,
  number,
];

export const NATIVE_USER_LOCATION_SQUIRREL_MANIFEST = Object.freeze({
  schemaVersion: 1,
  revision: 'native-user-location-squirrel-acorn-v2',
  candidateId: 'my-home-acorn',
  manifestDigest: 'cc90fa118044b8cc695433460d90cdb8d5bc6b4b73093ed43229bfaa00fb8c9c',
  asset: Object.freeze({
    logicalId: 'pinpop-native-current-location-squirrel-acorn',
    filename: 'pinpop-current-location-squirrel-acorn.png',
    role: 'current-location-squirrel',
    provenance: 'pinpop-generated',
    format: 'png',
    metadataProfile: 'png-safe-v1',
    width: 256,
    height: 256,
    encodedBytes: 49_551,
    sha256: '5aaeda34f3767f2e70e946712d24c3b59f13b6908c4757cd73a62c5e478ab712',
    pixelRatio: 4,
    anchor: 'bottom',
    zoomScale: [
      'interpolate',
      ['linear'],
      ['zoom'],
      12,
      0.68,
      14,
      0.74,
      16,
      0.82,
      18,
      0.9,
      20,
      0.96,
    ] as NativeUserLocationZoomScale,
  }),
});

export const NATIVE_USER_LOCATION_SQUIRREL_MODULE = squirrelImage;

/** Bundled branding or a verified public file; account ownership remains in app composition. */
export interface NativeUserLocationAvatar {
  readonly id: string;
  readonly source: number | { readonly uri: string };
  readonly width: number;
  readonly height: number;
  readonly pixelRatio: number;
}

export const NATIVE_USER_LOCATION_SQUIRREL_LAYER_ID = 'pinpop-native-current-location-squirrel';

export const NATIVE_USER_LOCATION_SQUIRREL_LAYER_LAYOUT = Object.freeze({
  'icon-image': NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
  'icon-size': NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.zoomScale,
  'icon-anchor': NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.anchor,
  'icon-offset': [
    MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel.iconOffset[0],
    MENTOR_DEMO_MAP_OVERLAY_PLACEMENT.squirrel.iconOffset[1],
  ] as [number, number],
  'icon-allow-overlap': true,
  'icon-ignore-placement': true,
});

const EMPTY_NATIVE_USER_LOCATION_IMAGES: Readonly<
  Record<string, NativeUserApprovedThemeImageEntry>
> = Object.freeze({});

export function createNativeUserLocationSquirrelImages(
  resolveAssetSource?: (imageModule: number) => ReturnType<NativeAssetSourceResolver> & {
    readonly scale?: number;
  },
  avatar?: NativeUserLocationAvatar | null,
  imageId: string = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId,
): Readonly<Record<string, NativeUserApprovedThemeImageEntry>> {
  const { asset } = NATIVE_USER_LOCATION_SQUIRREL_MANIFEST;
  const source = avatar?.source ?? NATIVE_USER_LOCATION_SQUIRREL_MODULE;
  if (avatar === null) return EMPTY_NATIVE_USER_LOCATION_IMAGES;
  if (typeof source === 'object') {
    if (!/^file:\/\//.test(source.uri) || source.uri.includes('?') || source.uri.includes('#'))
      return EMPTY_NATIVE_USER_LOCATION_IMAGES;
    return Object.freeze({
      [imageId]: {
        source: {
          uri: source.uri,
          width: avatar!.width,
          height: avatar!.height,
          scale: avatar!.pixelRatio,
        },
        sdf: false as const,
      },
    });
  }

  if (typeof resolveAssetSource !== 'function') {
    return Object.freeze({ [imageId]: source });
  }

  try {
    const resolved = resolveAssetSource(source);
    if (typeof resolved?.uri !== 'string' || resolved.uri.length === 0) {
      return EMPTY_NATIVE_USER_LOCATION_IMAGES;
    }

    return Object.freeze({
      [imageId]: {
        source: {
          uri: resolved.uri,
          width: avatar?.width ?? asset.width,
          height: avatar?.height ?? asset.height,
          scale: avatar ? avatar.pixelRatio * (resolved.scale ?? 1) : asset.pixelRatio,
        },
        sdf: false as const,
      },
    });
  } catch {
    return EMPTY_NATIVE_USER_LOCATION_IMAGES;
  }
}

export function hasNativeUserLocationSquirrelImage(
  images: Readonly<Record<string, NativeUserApprovedThemeImageEntry>>,
): boolean {
  return Object.hasOwn(images, NATIVE_USER_LOCATION_SQUIRREL_MANIFEST.asset.logicalId);
}

export interface NativeUserLocationImageRegistrationGate {
  readonly onNativeRegistration: (event: unknown) => void;
  readonly onImageMissing: (imageId: string) => void;
  readonly dispose: () => void;
}

interface NativeUserLocationImageRegistrationGateOptions {
  readonly imageId: string;
  readonly registrationId: string;
  readonly isCurrent: () => boolean;
  readonly onReady: () => void;
  readonly onFailure: () => void;
}

export function createNativeUserLocationRegistrationId(rendererRevision: number): string | null {
  return Number.isSafeInteger(rendererRevision) && rendererRevision >= 0
    ? `pinpop-user-location-squirrel-${rendererRevision}`
    : null;
}

/** The decoration fails independently and never enters the provider/theme gate. */
export function createNativeUserLocationImageRegistrationGate(
  options: NativeUserLocationImageRegistrationGateOptions,
): NativeUserLocationImageRegistrationGate {
  let disposed = false;
  let terminal = false;

  const fail = () => {
    if (disposed || terminal || !options.isCurrent()) return;
    terminal = true;
    options.onFailure();
  };

  return {
    onNativeRegistration: (event) => {
      if (disposed || terminal || !options.isCurrent()) return;

      if (event == null || typeof event !== 'object') {
        fail();
        return;
      }

      const candidate = event as Record<string, unknown>;
      if (
        candidate.registrationId !== options.registrationId ||
        candidate.requestedImageCount !== 1 ||
        candidate.status !== 'ready'
      ) {
        fail();
        return;
      }

      terminal = true;
      options.onReady();
    },
    onImageMissing: (imageId) => {
      if (imageId === options.imageId) fail();
    },
    dispose: () => {
      disposed = true;
    },
  };
}
