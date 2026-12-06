import { PINPOP_V3_CARTOGRAPHY_MANIFEST, type PinpopV3CartographyAsset } from '@pinpop/shared';

import buildingCommercial from '../../../assets/pinpop-cartography/v3/pinpop-v3-building-commercial-01.png';
import poiAttraction from '../../../assets/pinpop-cartography/v3/pinpop-v3-poi-attraction.png';
import publicTransitRailSubway from '../../../assets/pinpop-cartography/v3/pinpop-v3-public-transit-rail-subway.png';
import publicTransitRailway from '../../../assets/pinpop-cartography/v3/pinpop-v3-public-transit-railway-01.png';
import roadPedestrianPlaza from '../../../assets/pinpop-cartography/v3/pinpop-v3-road-pedestrian-plaza-01.png';
import roadSecondary from '../../../assets/pinpop-cartography/v3/pinpop-v3-road-secondary-01.png';
import surfaceBaseGround from '../../../assets/pinpop-cartography/v3/pinpop-v3-surface-base-ground-01.png';
import vegetationGrassMeadow from '../../../assets/pinpop-cartography/v3/pinpop-v3-vegetation-grass-meadow-01.png';
import waterLakePond from '../../../assets/pinpop-cartography/v3/pinpop-v3-water-lake-pond-01.png';
import waterwayStream from '../../../assets/pinpop-cartography/v3/pinpop-v3-waterway-stream-01.png';

type NativeV3CartographyFilename =
  (typeof PINPOP_V3_CARTOGRAPHY_MANIFEST.assets)[number]['filename'];

/**
 * Metro requires every bundled image path to be a source literal. The manifest
 * remains the only metadata inventory; this table is only the platform module
 * binding and `satisfies` makes a missing or stale filename a type error.
 */
const NATIVE_V3_CARTOGRAPHY_MODULES = {
  'pinpop-v3-building-commercial-01.png': buildingCommercial,
  'pinpop-v3-poi-attraction.png': poiAttraction,
  'pinpop-v3-public-transit-rail-subway.png': publicTransitRailSubway,
  'pinpop-v3-public-transit-railway-01.png': publicTransitRailway,
  'pinpop-v3-road-pedestrian-plaza-01.png': roadPedestrianPlaza,
  'pinpop-v3-road-secondary-01.png': roadSecondary,
  'pinpop-v3-surface-base-ground-01.png': surfaceBaseGround,
  'pinpop-v3-vegetation-grass-meadow-01.png': vegetationGrassMeadow,
  'pinpop-v3-water-lake-pond-01.png': waterLakePond,
  'pinpop-v3-waterway-stream-01.png': waterwayStream,
} as const satisfies Readonly<Record<NativeV3CartographyFilename, number>>;

export interface NativeV3CartographyAssetRegistryEntry {
  readonly logicalId: string;
  readonly filename: NativeV3CartographyFilename;
  readonly width: number;
  readonly height: number;
  readonly encodedBytes: number;
  readonly sha256: string;
  readonly imageModule: number;
}

export type NativeV3CartographyAssetSelection =
  | {
      readonly kind: 'resolved';
      readonly entries: readonly NativeV3CartographyAssetRegistryEntry[];
    }
  | { readonly kind: 'rejected' };

export const NATIVE_V3_CARTOGRAPHY_ASSET_REGISTRY = Object.freeze(
  PINPOP_V3_CARTOGRAPHY_MANIFEST.assets.map((asset) =>
    Object.freeze({
      logicalId: asset.logicalId,
      filename: asset.filename,
      width: asset.width,
      height: asset.height,
      encodedBytes: asset.encodedBytes,
      sha256: asset.sha256,
      imageModule: NATIVE_V3_CARTOGRAPHY_MODULES[asset.filename],
    }),
  ),
);

const NATIVE_V3_CARTOGRAPHY_ASSETS_BY_ID: ReadonlyMap<
  string,
  NativeV3CartographyAssetRegistryEntry
> = new Map(NATIVE_V3_CARTOGRAPHY_ASSET_REGISTRY.map((entry) => [entry.logicalId, entry]));

function registryEntryMatchesAsset(
  entry: NativeV3CartographyAssetRegistryEntry,
  asset: PinpopV3CartographyAsset,
): boolean {
  return (
    entry.logicalId === asset.logicalId &&
    entry.filename === asset.filename &&
    entry.width === asset.width &&
    entry.height === asset.height &&
    entry.encodedBytes === asset.encodedBytes &&
    entry.sha256 === asset.sha256
  );
}

/** Resolves only the distinct bundled assets selected by the current attempt. */
export function selectNativeV3CartographyAssets(
  activeAssets: readonly PinpopV3CartographyAsset[],
): NativeV3CartographyAssetSelection {
  const seen = new Set<string>();
  const entries: NativeV3CartographyAssetRegistryEntry[] = [];

  for (const asset of activeAssets) {
    const entry = NATIVE_V3_CARTOGRAPHY_ASSETS_BY_ID.get(asset.logicalId);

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

export function createNativeV3CartographyImages(
  entries: readonly NativeV3CartographyAssetRegistryEntry[],
): Readonly<Record<string, number>> {
  const images: Record<string, number> = {};

  for (const entry of entries) {
    images[entry.logicalId] = entry.imageModule;
  }

  return Object.freeze(images);
}
