export const PINPOP_V3_CARTOGRAPHY_REVISION =
  "pinpop-v3-cartography/v1" as const;

export const PINPOP_V3_CARTOGRAPHY_PROVENANCE =
  "owner-generated-repository-owned" as const;

export const PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS = {
  maxCanonicalAssets: 32,
  maxCanonicalEncodedBytes: 8_388_608,
  maxAssetDimension: 512,
  maxActiveAssets: 16,
  maxActiveEncodedBytes: 4_194_304,
  maxActiveDecodedPixels: 2_097_152,
} as const;

export type PinpopV3CartographyCategory =
  | "surface"
  | "vegetation"
  | "water"
  | "building"
  | "road"
  | "poi"
  | "public-transit";

export type PinpopV3CartographyRenderKind =
  "background-pattern" | "fill-pattern" | "line-pattern" | "symbol-icon";

export type PinpopV3CartographySemanticRole =
  | "surface-background"
  | "water-area"
  | "waterway-line"
  | "road-line"
  | "road-area"
  | "vegetation-area"
  | "building-area"
  | "poi-symbol"
  | "public-transit-symbol"
  | "public-transit-line";

export interface PinpopV3CartographyAsset {
  readonly logicalId: string;
  readonly filename: string;
  readonly category: PinpopV3CartographyCategory;
  readonly renderKind: PinpopV3CartographyRenderKind;
  readonly semanticRole: PinpopV3CartographySemanticRole;
  readonly width: number;
  readonly height: number;
  readonly encodedBytes: number;
  readonly sha256: string;
}

export interface PinpopV3CartographyManifest {
  readonly schemaVersion: 1;
  readonly revision: typeof PINPOP_V3_CARTOGRAPHY_REVISION;
  readonly provenance: typeof PINPOP_V3_CARTOGRAPHY_PROVENANCE;
  readonly ownerGenerationAttested: true;
  readonly assets: readonly PinpopV3CartographyAsset[];
}

export type PinpopV3CartographyManifestIssue =
  | "INVALID_MANIFEST_HEADER"
  | "INVALID_MANIFEST_ASSETS"
  | "INVALID_LOGICAL_ID"
  | "DUPLICATE_LOGICAL_ID"
  | "INVALID_FILENAME"
  | "DUPLICATE_FILENAME"
  | "INVALID_CATEGORY"
  | "INVALID_RENDER_KIND"
  | "INVALID_SEMANTIC_ROLE"
  | "INVALID_ROLE_BINDING"
  | "INVALID_DIMENSIONS"
  | "ASSET_DIMENSION_LIMIT_EXCEEDED"
  | "INVALID_ENCODED_BYTES"
  | "INVALID_SHA256"
  | "CANONICAL_ASSET_LIMIT_EXCEEDED"
  | "CANONICAL_ENCODED_BYTES_LIMIT_EXCEEDED";

export type PinpopV3CartographyManifestValidation =
  | {
      readonly kind: "valid";
      readonly manifest: PinpopV3CartographyManifest;
      readonly stats: {
        readonly assetCount: number;
        readonly encodedBytes: number;
        readonly decodedPixels: number;
      };
    }
  | {
      readonly kind: "rejected";
      readonly issues: readonly PinpopV3CartographyManifestIssue[];
    };

export type PinpopV3CartographyBudgetIssue =
  | "INVALID_MANIFEST"
  | "INVALID_ACTIVE_ASSET_ID"
  | "UNKNOWN_ACTIVE_ASSET_ID"
  | "ACTIVE_ASSET_LIMIT_EXCEEDED"
  | "ACTIVE_ENCODED_BYTES_LIMIT_EXCEEDED"
  | "ACTIVE_DECODED_PIXELS_LIMIT_EXCEEDED";

export type PinpopV3CartographyBudgetValidation =
  | {
      readonly kind: "valid";
      readonly activeAssets: readonly PinpopV3CartographyAsset[];
      readonly stats: {
        readonly activeAssetCount: number;
        readonly activeEncodedBytes: number;
        readonly activeDecodedPixels: number;
      };
    }
  | {
      readonly kind: "rejected";
      readonly issues: readonly PinpopV3CartographyBudgetIssue[];
    };

type OwnDataResult =
  | { readonly kind: "absent" }
  | { readonly kind: "data"; readonly value: unknown }
  | { readonly kind: "invalid" };

type RoleBinding = {
  readonly category: PinpopV3CartographyCategory;
  readonly renderKind: PinpopV3CartographyRenderKind;
};

const LOGICAL_ID_PATTERN = /^pinpop-v3-[a-z0-9]+(?:-[a-z0-9]+)*$/;
const SHA256_PATTERN = /^[a-f0-9]{64}$/;

const CATEGORIES = new Set<PinpopV3CartographyCategory>([
  "surface",
  "vegetation",
  "water",
  "building",
  "road",
  "poi",
  "public-transit",
]);

const RENDER_KINDS = new Set<PinpopV3CartographyRenderKind>([
  "background-pattern",
  "fill-pattern",
  "line-pattern",
  "symbol-icon",
]);

const ROLE_BINDINGS = {
  "surface-background": {
    category: "surface",
    renderKind: "background-pattern",
  },
  "water-area": {
    category: "water",
    renderKind: "fill-pattern",
  },
  "waterway-line": {
    category: "water",
    renderKind: "line-pattern",
  },
  "road-line": {
    category: "road",
    renderKind: "line-pattern",
  },
  "road-area": {
    category: "road",
    renderKind: "fill-pattern",
  },
  "vegetation-area": {
    category: "vegetation",
    renderKind: "fill-pattern",
  },
  "building-area": {
    category: "building",
    renderKind: "fill-pattern",
  },
  "poi-symbol": {
    category: "poi",
    renderKind: "symbol-icon",
  },
  "public-transit-symbol": {
    category: "public-transit",
    renderKind: "symbol-icon",
  },
  "public-transit-line": {
    category: "public-transit",
    renderKind: "line-pattern",
  },
} as const satisfies Record<PinpopV3CartographySemanticRole, RoleBinding>;

export const PINPOP_V3_CARTOGRAPHY_MANIFEST = {
  schemaVersion: 1,
  revision: PINPOP_V3_CARTOGRAPHY_REVISION,
  provenance: PINPOP_V3_CARTOGRAPHY_PROVENANCE,
  ownerGenerationAttested: true,
  assets: [
    {
      logicalId: "pinpop-v3-surface-base-ground-01",
      filename: "pinpop-v3-surface-base-ground-01.png",
      category: "surface",
      renderKind: "background-pattern",
      semanticRole: "surface-background",
      width: 256,
      height: 256,
      encodedBytes: 110_527,
      sha256:
        "1e5ecb39d0052ddd6e49e31e2c374ea844008710b1617653f0cbc517c076d438",
    },
    {
      logicalId: "pinpop-v3-water-lake-pond-01",
      filename: "pinpop-v3-water-lake-pond-01.png",
      category: "water",
      renderKind: "fill-pattern",
      semanticRole: "water-area",
      width: 256,
      height: 256,
      encodedBytes: 116_520,
      sha256:
        "dcdfdc3030e52bd49dd23e5c04ec8fac434090c75ac644eb1993eb09f9a3147a",
    },
    {
      logicalId: "pinpop-v3-waterway-stream-01",
      filename: "pinpop-v3-waterway-stream-01.png",
      category: "water",
      renderKind: "line-pattern",
      semanticRole: "waterway-line",
      width: 256,
      height: 256,
      encodedBytes: 139_660,
      sha256:
        "3f52b93ee02bf2d76e5650fc8e84e5adfe0d3d7a678c795fef4488339fd4ee88",
    },
    {
      logicalId: "pinpop-v3-road-secondary-01",
      filename: "pinpop-v3-road-secondary-01.png",
      category: "road",
      renderKind: "line-pattern",
      semanticRole: "road-line",
      width: 256,
      height: 256,
      encodedBytes: 83_040,
      sha256:
        "baa57c09140b78087c6764e8b203d2720d9cee99a1eec033c9a74d591f40d251",
    },
    {
      logicalId: "pinpop-v3-road-pedestrian-plaza-01",
      filename: "pinpop-v3-road-pedestrian-plaza-01.png",
      category: "road",
      renderKind: "fill-pattern",
      semanticRole: "road-area",
      width: 256,
      height: 256,
      encodedBytes: 133_758,
      sha256:
        "eb6f30f46887b1effa840f43f54cf481cc7fa5b5e8df7b98643052a8a8001417",
    },
    {
      logicalId: "pinpop-v3-vegetation-grass-meadow-01",
      filename: "pinpop-v3-vegetation-grass-meadow-01.png",
      category: "vegetation",
      renderKind: "fill-pattern",
      semanticRole: "vegetation-area",
      width: 256,
      height: 256,
      encodedBytes: 126_610,
      sha256:
        "d21e9696e23d00cacc040a5723342a0d8a9aa0e2f9da7f04348013da472434e2",
    },
    {
      logicalId: "pinpop-v3-building-commercial-01",
      filename: "pinpop-v3-building-commercial-01.png",
      category: "building",
      renderKind: "fill-pattern",
      semanticRole: "building-area",
      width: 256,
      height: 256,
      encodedBytes: 126_990,
      sha256:
        "5fa25a54a987b739d60293e245ad140ba69e8fb73acdc85bdf755dc43f0b31c7",
    },
    {
      logicalId: "pinpop-v3-poi-attraction",
      filename: "pinpop-v3-poi-attraction.png",
      category: "poi",
      renderKind: "symbol-icon",
      semanticRole: "poi-symbol",
      width: 256,
      height: 256,
      encodedBytes: 69_011,
      sha256:
        "3ba5d922fdf569558225230f1d88be90cd9669cfdfa4b79183e4b210c067e8c5",
    },
    {
      logicalId: "pinpop-v3-public-transit-rail-subway",
      filename: "pinpop-v3-public-transit-rail-subway.png",
      category: "public-transit",
      renderKind: "symbol-icon",
      semanticRole: "public-transit-symbol",
      width: 256,
      height: 256,
      encodedBytes: 81_959,
      sha256:
        "50a0e6bcf46fbf57108937e8885cf6744c159766a6165a459ec55fed21deb770",
    },
    {
      logicalId: "pinpop-v3-public-transit-railway-01",
      filename: "pinpop-v3-public-transit-railway-01.png",
      category: "public-transit",
      renderKind: "line-pattern",
      semanticRole: "public-transit-line",
      width: 256,
      height: 256,
      encodedBytes: 121_822,
      sha256:
        "9c3fc5f979b0e6cc1af967fc6ec30a4e8d9b4eea3b71997ece6c02adef23a3c7",
    },
  ],
} as const satisfies PinpopV3CartographyManifest;

/** The active V3 theme selection is explicit so future same-role variants remain valid. */
export const PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS = {
  "surface-background": "pinpop-v3-surface-base-ground-01",
  "water-area": "pinpop-v3-water-lake-pond-01",
  "waterway-line": "pinpop-v3-waterway-stream-01",
  "road-line": "pinpop-v3-road-secondary-01",
  "road-area": "pinpop-v3-road-pedestrian-plaza-01",
  "vegetation-area": "pinpop-v3-vegetation-grass-meadow-01",
  "building-area": "pinpop-v3-building-commercial-01",
  "poi-symbol": "pinpop-v3-poi-attraction",
  "public-transit-symbol": "pinpop-v3-public-transit-rail-subway",
  "public-transit-line": "pinpop-v3-public-transit-railway-01",
} as const satisfies Record<PinpopV3CartographySemanticRole, string>;

function isJsonRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return false;
  }

  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
}

function readOwnEnumerableData(record: object, key: string): OwnDataResult {
  const descriptor = Object.getOwnPropertyDescriptor(record, key);

  if (descriptor === undefined || !descriptor.enumerable) {
    return { kind: "absent" };
  }

  if (!("value" in descriptor)) {
    return { kind: "invalid" };
  }

  return { kind: "data", value: descriptor.value };
}

function appendIssue<T extends string>(issues: T[], issue: T): void {
  if (!issues.includes(issue)) {
    issues.push(issue);
  }
}

function isPositiveSafeInteger(value: unknown): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value > 0;
}

function isPowerOfTwo(value: number): boolean {
  return (value & (value - 1)) === 0;
}

function readRequiredValue(record: object, key: string): unknown {
  const result = readOwnEnumerableData(record, key);
  return result.kind === "data" ? result.value : undefined;
}

function normalizeAsset(
  value: unknown,
  issues: PinpopV3CartographyManifestIssue[],
): PinpopV3CartographyAsset | null {
  if (!isJsonRecord(value)) {
    appendIssue(issues, "INVALID_MANIFEST_ASSETS");
    return null;
  }

  const logicalId = readRequiredValue(value, "logicalId");
  const filename = readRequiredValue(value, "filename");
  const category = readRequiredValue(value, "category");
  const renderKind = readRequiredValue(value, "renderKind");
  const semanticRole = readRequiredValue(value, "semanticRole");
  const width = readRequiredValue(value, "width");
  const height = readRequiredValue(value, "height");
  const encodedBytes = readRequiredValue(value, "encodedBytes");
  const sha256 = readRequiredValue(value, "sha256");

  if (typeof logicalId !== "string" || !LOGICAL_ID_PATTERN.test(logicalId)) {
    appendIssue(issues, "INVALID_LOGICAL_ID");
  }

  if (
    typeof filename !== "string" ||
    typeof logicalId !== "string" ||
    filename !== `${logicalId}.png`
  ) {
    appendIssue(issues, "INVALID_FILENAME");
  }

  if (
    typeof category !== "string" ||
    !CATEGORIES.has(category as PinpopV3CartographyCategory)
  ) {
    appendIssue(issues, "INVALID_CATEGORY");
  }

  if (
    typeof renderKind !== "string" ||
    !RENDER_KINDS.has(renderKind as PinpopV3CartographyRenderKind)
  ) {
    appendIssue(issues, "INVALID_RENDER_KIND");
  }

  const roleBinding =
    typeof semanticRole === "string"
      ? ROLE_BINDINGS[semanticRole as PinpopV3CartographySemanticRole]
      : undefined;

  if (roleBinding === undefined) {
    appendIssue(issues, "INVALID_SEMANTIC_ROLE");
  } else if (
    category !== roleBinding.category ||
    renderKind !== roleBinding.renderKind
  ) {
    appendIssue(issues, "INVALID_ROLE_BINDING");
  }

  if (
    !isPositiveSafeInteger(width) ||
    !isPositiveSafeInteger(height) ||
    width !== height ||
    !isPowerOfTwo(width)
  ) {
    appendIssue(issues, "INVALID_DIMENSIONS");
  } else if (width > PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxAssetDimension) {
    appendIssue(issues, "ASSET_DIMENSION_LIMIT_EXCEEDED");
  }

  if (!isPositiveSafeInteger(encodedBytes)) {
    appendIssue(issues, "INVALID_ENCODED_BYTES");
  }

  if (typeof sha256 !== "string" || !SHA256_PATTERN.test(sha256)) {
    appendIssue(issues, "INVALID_SHA256");
  }

  if (
    typeof logicalId !== "string" ||
    typeof filename !== "string" ||
    typeof category !== "string" ||
    !CATEGORIES.has(category as PinpopV3CartographyCategory) ||
    typeof renderKind !== "string" ||
    !RENDER_KINDS.has(renderKind as PinpopV3CartographyRenderKind) ||
    typeof semanticRole !== "string" ||
    roleBinding === undefined ||
    !isPositiveSafeInteger(width) ||
    !isPositiveSafeInteger(height) ||
    !isPositiveSafeInteger(encodedBytes) ||
    typeof sha256 !== "string"
  ) {
    return null;
  }

  return {
    logicalId,
    filename,
    category: category as PinpopV3CartographyCategory,
    renderKind: renderKind as PinpopV3CartographyRenderKind,
    semanticRole: semanticRole as PinpopV3CartographySemanticRole,
    width,
    height,
    encodedBytes,
    sha256,
  };
}

export function validatePinpopV3CartographyManifest(
  value: unknown,
): PinpopV3CartographyManifestValidation {
  const issues: PinpopV3CartographyManifestIssue[] = [];

  if (!isJsonRecord(value)) {
    return { kind: "rejected", issues: ["INVALID_MANIFEST_HEADER"] };
  }

  const schemaVersion = readRequiredValue(value, "schemaVersion");
  const revision = readRequiredValue(value, "revision");
  const provenance = readRequiredValue(value, "provenance");
  const ownerGenerationAttested = readRequiredValue(
    value,
    "ownerGenerationAttested",
  );
  const assetsValue = readRequiredValue(value, "assets");

  if (
    schemaVersion !== 1 ||
    revision !== PINPOP_V3_CARTOGRAPHY_REVISION ||
    provenance !== PINPOP_V3_CARTOGRAPHY_PROVENANCE ||
    ownerGenerationAttested !== true
  ) {
    appendIssue(issues, "INVALID_MANIFEST_HEADER");
  }

  if (!Array.isArray(assetsValue)) {
    appendIssue(issues, "INVALID_MANIFEST_ASSETS");
    return { kind: "rejected", issues };
  }

  const assets: PinpopV3CartographyAsset[] = [];
  const logicalIds = new Set<string>();
  const filenames = new Set<string>();
  let encodedBytes = 0;
  let decodedPixels = 0;

  for (let index = 0; index < assetsValue.length; index += 1) {
    const assetValue = readOwnEnumerableData(assetsValue, String(index));

    if (assetValue.kind !== "data") {
      appendIssue(issues, "INVALID_MANIFEST_ASSETS");
      continue;
    }

    const asset = normalizeAsset(assetValue.value, issues);

    if (asset === null) {
      continue;
    }

    if (logicalIds.has(asset.logicalId)) {
      appendIssue(issues, "DUPLICATE_LOGICAL_ID");
    }
    logicalIds.add(asset.logicalId);

    if (filenames.has(asset.filename)) {
      appendIssue(issues, "DUPLICATE_FILENAME");
    }
    filenames.add(asset.filename);

    encodedBytes += asset.encodedBytes;
    decodedPixels += asset.width * asset.height;
    assets.push(asset);
  }

  if (
    assetsValue.length > PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxCanonicalAssets
  ) {
    appendIssue(issues, "CANONICAL_ASSET_LIMIT_EXCEEDED");
  }

  if (
    encodedBytes > PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxCanonicalEncodedBytes
  ) {
    appendIssue(issues, "CANONICAL_ENCODED_BYTES_LIMIT_EXCEEDED");
  }

  if (issues.length > 0) {
    return { kind: "rejected", issues };
  }

  return {
    kind: "valid",
    manifest: {
      schemaVersion: 1,
      revision: PINPOP_V3_CARTOGRAPHY_REVISION,
      provenance: PINPOP_V3_CARTOGRAPHY_PROVENANCE,
      ownerGenerationAttested: true,
      assets,
    },
    stats: {
      assetCount: assets.length,
      encodedBytes,
      decodedPixels,
    },
  };
}

export function validatePinpopV3CartographyBudget(
  manifest: unknown,
  activeAssetIds: readonly string[],
): PinpopV3CartographyBudgetValidation {
  const manifestValidation = validatePinpopV3CartographyManifest(manifest);

  if (manifestValidation.kind === "rejected") {
    return { kind: "rejected", issues: ["INVALID_MANIFEST"] };
  }

  const issues: PinpopV3CartographyBudgetIssue[] = [];
  const requestedIds = new Set<string>();

  for (const activeAssetId of activeAssetIds) {
    if (
      typeof activeAssetId !== "string" ||
      !LOGICAL_ID_PATTERN.test(activeAssetId)
    ) {
      appendIssue(issues, "INVALID_ACTIVE_ASSET_ID");
      continue;
    }
    requestedIds.add(activeAssetId);
  }

  const knownIds = new Set(
    manifestValidation.manifest.assets.map((asset) => asset.logicalId),
  );

  for (const requestedId of requestedIds) {
    if (!knownIds.has(requestedId)) {
      appendIssue(issues, "UNKNOWN_ACTIVE_ASSET_ID");
    }
  }

  const activeAssets = manifestValidation.manifest.assets.filter((asset) =>
    requestedIds.has(asset.logicalId),
  );
  const activeEncodedBytes = activeAssets.reduce(
    (sum, asset) => sum + asset.encodedBytes,
    0,
  );
  const activeDecodedPixels = activeAssets.reduce(
    (sum, asset) => sum + asset.width * asset.height,
    0,
  );

  if (
    activeAssets.length > PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxActiveAssets
  ) {
    appendIssue(issues, "ACTIVE_ASSET_LIMIT_EXCEEDED");
  }

  if (
    activeEncodedBytes >
    PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxActiveEncodedBytes
  ) {
    appendIssue(issues, "ACTIVE_ENCODED_BYTES_LIMIT_EXCEEDED");
  }

  if (
    activeDecodedPixels >
    PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxActiveDecodedPixels
  ) {
    appendIssue(issues, "ACTIVE_DECODED_PIXELS_LIMIT_EXCEEDED");
  }

  if (issues.length > 0) {
    return { kind: "rejected", issues };
  }

  return {
    kind: "valid",
    activeAssets,
    stats: {
      activeAssetCount: activeAssets.length,
      activeEncodedBytes,
      activeDecodedPixels,
    },
  };
}
