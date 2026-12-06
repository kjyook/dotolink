import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  type MentorDemoUserApprovedThemeAsset,
  type MentorDemoUserApprovedThemeAssetRole,
} from '@pinpop/shared';

export const WEB_USER_APPROVED_CARTOGRAPHY_ASSET_BASE_PATH = '/pinpop-cartography/v3/' as const;
export const WEB_USER_APPROVED_OVERLAY_ASSET_BASE_PATH = '/map-theme/' as const;

export interface WebV3CartographyAssetRegistryEntry {
  readonly logicalId: string;
  readonly role: MentorDemoUserApprovedThemeAssetRole;
  readonly filename: string;
  readonly url: string;
  readonly width: number;
  readonly height: number;
  readonly encodedBytes: number;
  readonly sha256: string;
  readonly pixelRatio: number;
}

export type WebV3CartographyAssetSelection =
  | {
      readonly kind: 'resolved';
      readonly entries: readonly WebV3CartographyAssetRegistryEntry[];
    }
  | { readonly kind: 'rejected' };

function filenameFromRepositoryPath(repositoryPath: string): string {
  const filename = repositoryPath.split('/').at(-1);

  if (filename === undefined || !/^[a-z0-9][a-z0-9-]*\.png$/.test(filename)) {
    throw new Error('Invalid approved theme asset path.');
  }

  return filename;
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

/**
 * The browser inventory is derived from the frozen Shared candidate. The six
 * cartography images and saved-place marker use their approved same-origin
 * roots; no Web-owned design inventory exists beside this mapping.
 */
export const WEB_V3_CARTOGRAPHY_ASSET_REGISTRY = Object.freeze(
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.map((asset) => {
    const filename = filenameFromRepositoryPath(asset.repositoryPath);
    const basePath =
      asset.role === 'favorite-marker'
        ? WEB_USER_APPROVED_OVERLAY_ASSET_BASE_PATH
        : WEB_USER_APPROVED_CARTOGRAPHY_ASSET_BASE_PATH;

    return Object.freeze({
      logicalId: asset.logicalId,
      role: asset.role,
      filename,
      url: `${basePath}${filename}`,
      width: asset.width,
      height: asset.height,
      encodedBytes: asset.encodedBytes,
      sha256: asset.sha256,
      pixelRatio: pixelRatioFor(asset.role),
    });
  }),
);

const WEB_V3_CARTOGRAPHY_ASSETS_BY_ID: ReadonlyMap<string, WebV3CartographyAssetRegistryEntry> =
  new Map(WEB_V3_CARTOGRAPHY_ASSET_REGISTRY.map((entry) => [entry.logicalId, entry]));

function registryEntryMatchesAsset(
  entry: WebV3CartographyAssetRegistryEntry,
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

/** Resolves only a distinct, manifest-identical subset of the approved candidate. */
export function selectWebV3CartographyAssets(
  activeAssets: readonly MentorDemoUserApprovedThemeAsset[],
): WebV3CartographyAssetSelection {
  const seen = new Set<string>();
  const entries: WebV3CartographyAssetRegistryEntry[] = [];

  for (const asset of activeAssets) {
    const entry = WEB_V3_CARTOGRAPHY_ASSETS_BY_ID.get(asset.logicalId);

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

  return { kind: 'resolved', entries };
}

export function findWebV3CartographyAsset(
  logicalId: string,
): WebV3CartographyAssetRegistryEntry | null {
  return WEB_V3_CARTOGRAPHY_ASSETS_BY_ID.get(logicalId) ?? null;
}
