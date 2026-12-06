import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  type MentorDemoUserApprovedThemeAsset,
  type MentorDemoUserApprovedThemeAssetRole,
} from '@pinpop/shared';

import favoriteAcorn from '../../../assets/map-theme/pinpop-favorite-acorn-painted-v3.png';
import honeyGround from '../../../assets/pinpop-cartography/v3/pinpop-honey-ground-t5-v1.png';
import honeyWater from '../../../assets/pinpop-cartography/v3/pinpop-honey-water-t5-v1.png';
import subwayStation from '../../../assets/pinpop-cartography/v3/pinpop-subway-station-acorn-gateway-s3-v1.png';
import subwayTrack from '../../../assets/pinpop-cartography/v3/pinpop-v3-public-transit-subway-track-01.png';
import roadCarriageway from '../../../assets/pinpop-cartography/v3/pinpop-v3-road-carriageway-honey-clay-01.png';
import roadWalkway from '../../../assets/pinpop-cartography/v3/pinpop-v3-road-walkway-biscuit-01.png';

type NativeUserApprovedThemeFilename =
  (typeof MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets)[number]['repositoryPath'] extends `${string}/${infer Filename}`
    ? Filename
    : never;

/** Metro requires literal imports even though Shared owns the metadata inventory. */
const NATIVE_USER_APPROVED_THEME_MODULES = {
  'pinpop-favorite-acorn-painted-v3.png': favoriteAcorn,
  'pinpop-honey-ground-t5-v1.png': honeyGround,
  'pinpop-honey-water-t5-v1.png': honeyWater,
  'pinpop-subway-station-acorn-gateway-s3-v1.png': subwayStation,
  'pinpop-v3-public-transit-subway-track-01.png': subwayTrack,
  'pinpop-v3-road-carriageway-honey-clay-01.png': roadCarriageway,
  'pinpop-v3-road-walkway-biscuit-01.png': roadWalkway,
} as const satisfies Readonly<Record<NativeUserApprovedThemeFilename, number>>;

export interface NativeUserApprovedThemeAssetRegistryEntry {
  readonly logicalId: string;
  readonly role: MentorDemoUserApprovedThemeAssetRole;
  readonly filename: NativeUserApprovedThemeFilename;
  readonly width: number;
  readonly height: number;
  readonly encodedBytes: number;
  readonly sha256: string;
  readonly pixelRatio: number;
  readonly imageModule: number;
}

export type NativeUserApprovedThemeAssetSelection =
  | {
      readonly kind: 'resolved';
      readonly entries: readonly NativeUserApprovedThemeAssetRegistryEntry[];
    }
  | { readonly kind: 'rejected' };

export type NativeUserApprovedThemeImageEntry =
  | number
  | {
      readonly source: {
        readonly uri: string;
        readonly width?: number;
        readonly height?: number;
        readonly scale: number;
      };
      readonly sdf: false;
    };

export interface NativeResolvedAssetSource {
  readonly uri: string;
  readonly width?: number;
  readonly height?: number;
}

export type NativeAssetSourceResolver = (imageModule: number) => NativeResolvedAssetSource;

const EMPTY_NATIVE_USER_APPROVED_THEME_IMAGES: Readonly<
  Record<string, NativeUserApprovedThemeImageEntry>
> = Object.freeze({});

function filenameFromRepositoryPath(repositoryPath: string): NativeUserApprovedThemeFilename {
  const filename = repositoryPath.split('/').at(-1);

  if (filename === undefined || !/^[a-z0-9][a-z0-9-]*\.png$/.test(filename)) {
    throw new Error('Invalid approved Native theme asset path.');
  }

  return filename as NativeUserApprovedThemeFilename;
}

function pixelRatioFor(role: MentorDemoUserApprovedThemeAssetRole): number {
  if (role === 'subway-track') {
    return MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.subwayTrackPattern.pixelRatio;
  }

  if (role === 'subway-station') {
    const rule = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.rules.find(
      (candidate) => candidate.semanticRole === 'subway-station',
    );

    if (rule?.style.kind !== 'symbol-icon') {
      throw new Error('Approved subway station rule is missing.');
    }

    return rule.style.pixelRatio;
  }

  if (role === 'favorite-marker') {
    return MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.favorite.pixelRatio;
  }

  return 1;
}

export const NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY = Object.freeze(
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.map((asset) => {
    const filename = filenameFromRepositoryPath(asset.repositoryPath);

    return Object.freeze({
      logicalId: asset.logicalId,
      role: asset.role,
      filename,
      width: asset.width,
      height: asset.height,
      encodedBytes: asset.encodedBytes,
      sha256: asset.sha256,
      pixelRatio: pixelRatioFor(asset.role),
      imageModule: NATIVE_USER_APPROVED_THEME_MODULES[filename],
    });
  }),
);

export const NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS = Object.freeze(
  NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.filter((entry) => entry.role !== 'favorite-marker').map(
    (entry) => entry.logicalId,
  ),
);

const NATIVE_USER_APPROVED_THEME_ASSETS_BY_ID: ReadonlyMap<
  string,
  NativeUserApprovedThemeAssetRegistryEntry
> = new Map(NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.map((entry) => [entry.logicalId, entry]));

function registryEntryMatchesAsset(
  entry: NativeUserApprovedThemeAssetRegistryEntry,
  asset: MentorDemoUserApprovedThemeAsset,
): boolean {
  return (
    entry.logicalId === asset.logicalId &&
    entry.role === asset.role &&
    entry.filename === filenameFromRepositoryPath(asset.repositoryPath) &&
    entry.width === asset.width &&
    entry.height === asset.height &&
    entry.encodedBytes === asset.encodedBytes &&
    entry.sha256 === asset.sha256
  );
}

/** Resolves only a distinct, manifest-identical subset of the frozen Shared candidate. */
export function selectNativeUserApprovedThemeAssets(
  activeAssets: readonly MentorDemoUserApprovedThemeAsset[],
): NativeUserApprovedThemeAssetSelection {
  const seen = new Set<string>();
  const entries: NativeUserApprovedThemeAssetRegistryEntry[] = [];

  for (const asset of activeAssets) {
    const entry = NATIVE_USER_APPROVED_THEME_ASSETS_BY_ID.get(asset.logicalId);

    if (
      entry === undefined ||
      seen.has(asset.logicalId) ||
      !registryEntryMatchesAsset(entry, asset)
    ) {
      return { kind: 'rejected' };
    }

    seen.add(asset.logicalId);
    entries.push(entry);
  }

  return { kind: 'resolved', entries: Object.freeze(entries) };
}

export function findNativeUserApprovedThemeAsset(
  logicalId: string,
): NativeUserApprovedThemeAssetRegistryEntry | null {
  return NATIVE_USER_APPROVED_THEME_ASSETS_BY_ID.get(logicalId) ?? null;
}

/**
 * MLRN forwards React Native's resolved scale as the MapLibre image pixel ratio.
 * Provider cartography is an atomic real-bitmap batch, so an unavailable or
 * failing resolver returns no images and lets the existing provider gate close.
 */
export function createNativeUserApprovedThemeImages(
  entries: readonly NativeUserApprovedThemeAssetRegistryEntry[],
  resolveAssetSource?: NativeAssetSourceResolver,
): Readonly<Record<string, NativeUserApprovedThemeImageEntry>> {
  if (typeof resolveAssetSource !== 'function') {
    return EMPTY_NATIVE_USER_APPROVED_THEME_IMAGES;
  }

  const images: Record<string, NativeUserApprovedThemeImageEntry> = {};

  try {
    for (const entry of entries) {
      const resolved = resolveAssetSource(entry.imageModule);

      if (typeof resolved?.uri !== 'string' || resolved.uri.length === 0) {
        return EMPTY_NATIVE_USER_APPROVED_THEME_IMAGES;
      }

      images[entry.logicalId] = {
        source: {
          uri: resolved.uri,
          width: resolved.width,
          height: resolved.height,
          scale: entry.pixelRatio,
        },
        sdf: false,
      };
    }
  } catch {
    return EMPTY_NATIVE_USER_APPROVED_THEME_IMAGES;
  }

  return Object.freeze(images);
}
