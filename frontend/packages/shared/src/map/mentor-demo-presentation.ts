import type { GeoJsonPosition } from "./types";

export const MENTOR_DEMO_MAP_ASSET_PROVENANCE = "pinpop-generated" as const;

export const MENTOR_DEMO_MAP_RASTER_FORMAT = "png" as const;

export const MENTOR_DEMO_MAP_METADATA_PROFILE = "png-safe-v1" as const;

export const MENTOR_DEMO_MAP_ALLOWED_PNG_CHUNK_TYPES = [
  "IHDR",
  "PLTE",
  "IDAT",
  "IEND",
  "tRNS",
  "sRGB",
  "gAMA",
  "cHRM",
] as const;

export const MENTOR_DEMO_MAP_REQUIRED_PNG_CHUNK_TYPES = [
  "IHDR",
  "IDAT",
  "IEND",
] as const;

export const MENTOR_DEMO_MAP_ASSET_LIMITS = {
  maxPinsPerPlatform: 100,
  maxRasterFilesPerPlatform: 100,
  maxEncodedBytesPerPlatform: 10_485_760,
  maxRasterWidth: 512,
  maxRasterHeight: 512,
  maxViewportThumbnailRequests: 0,
  maxSelectedThumbnailRequests: 1,
  maxPrefetchRequests: 0,
  maxConcurrentDecodedRasters: 2,
  maxConcurrentDecodedPixels: 524_288,
} as const;

export type MentorDemoMapRasterRole =
  | "selected-place-thumbnail"
  | "shared-placeholder";

export interface MentorDemoMapRasterManifestEntry {
  readonly schemaVersion: 1;
  readonly assetId: string;
  readonly role: MentorDemoMapRasterRole;
  readonly provenance: typeof MENTOR_DEMO_MAP_ASSET_PROVENANCE;
  readonly repositoryPath: string;
  readonly format: typeof MENTOR_DEMO_MAP_RASTER_FORMAT;
  readonly metadataProfile: typeof MENTOR_DEMO_MAP_METADATA_PROFILE;
  readonly decorative: true;
}

export interface MentorDemoMapAssetManifest {
  readonly schemaVersion: 1;
  readonly provenance: typeof MENTOR_DEMO_MAP_ASSET_PROVENANCE;
  readonly ownerGenerationAttested: true;
  readonly metadataProfile: typeof MENTOR_DEMO_MAP_METADATA_PROFILE;
  readonly assets: readonly MentorDemoMapRasterManifestEntry[];
}

export interface MentorDemoMapMeasuredRaster {
  readonly repositoryPath: string;
  readonly fileInspection: {
    readonly mode: "lstat-no-follow";
    readonly entryKind: "regular-file";
  };
  readonly format: typeof MENTOR_DEMO_MAP_RASTER_FORMAT;
  readonly encodedBytes: number;
  readonly pixelWidth: number;
  readonly pixelHeight: number;
  readonly frameCount: number;
  readonly metadataProfile: typeof MENTOR_DEMO_MAP_METADATA_PROFILE;
  readonly pngChunkInventoryComplete: true;
  readonly observedPngChunkTypes: readonly string[];
  readonly disallowedMetadata: readonly string[];
}

export interface MentorDemoMapPinPresentation {
  readonly schemaVersion: 1;
  readonly pinId: string;
  readonly displayName: string;
  readonly origin: "repository-synthetic";
  readonly markerKind: "platform-primitive";
  readonly anchor: GeoJsonPosition;
  readonly thumbnailAssetId: string;
}

export type MentorDemoMapSelectionState =
  | {
      readonly kind: "map";
      readonly selectedPinId: string | null;
      readonly returnFocusPinId: string | null;
    }
  | {
      readonly kind: "candidate";
      readonly selectedPinId: string;
      readonly returnFocusPinId: string;
    };

export interface MentorDemoMapContractInventory {
  readonly manifest: MentorDemoMapAssetManifest;
  readonly measuredRasters: readonly MentorDemoMapMeasuredRaster[];
  readonly pins: readonly MentorDemoMapPinPresentation[];
}

export type MentorDemoMapContractIssue =
  | "INVALID_MANIFEST_CONTRACT"
  | "RASTER_FILE_LIMIT_EXCEEDED"
  | "INVALID_ASSET_ID"
  | "DUPLICATE_ASSET_ID"
  | "INVALID_ASSET_PATH"
  | "DUPLICATE_ASSET_PATH"
  | "INVALID_ASSET_CONTRACT"
  | "INVALID_PLACEHOLDER_COUNT"
  | "MISSING_MEASURED_RASTER"
  | "ORPHAN_MEASURED_RASTER"
  | "INVALID_RASTER_FILE_INSPECTION"
  | "INVALID_ENCODED_BYTES"
  | "ENCODED_BYTES_LIMIT_EXCEEDED"
  | "INVALID_RASTER_DIMENSIONS"
  | "RASTER_DIMENSION_LIMIT_EXCEEDED"
  | "INVALID_FRAME_COUNT"
  | "UNCLASSIFIED_METADATA"
  | "INCOMPLETE_PNG_CHUNK_INVENTORY"
  | "UNSUPPORTED_PNG_CHUNK"
  | "DISALLOWED_METADATA"
  | "PIN_LIMIT_EXCEEDED"
  | "INVALID_PIN_ID"
  | "DUPLICATE_PIN_ID"
  | "INVALID_PIN_CONTRACT"
  | "INVALID_PIN_ANCHOR"
  | "INVALID_THUMBNAIL_REFERENCE"
  | "UNREFERENCED_THUMBNAIL";

export type MentorDemoMapContractValidation =
  | {
      readonly kind: "valid";
      readonly stats: {
        readonly pinCount: number;
        readonly rasterFileCount: number;
        readonly thumbnailCount: number;
        readonly encodedBytes: number;
        readonly placeholderAssetId: string;
      };
    }
  | {
      readonly kind: "rejected";
      readonly issues: readonly MentorDemoMapContractIssue[];
    };

export interface MentorDemoMapDecodedRaster {
  readonly assetId: string;
  readonly pixelWidth: number;
  readonly pixelHeight: number;
}

export interface MentorDemoMapRasterLoadSnapshot {
  readonly viewportThumbnailRequests: number;
  readonly selectedThumbnailRequests: number;
  readonly prefetchRequests: number;
  readonly decodedRasters: readonly MentorDemoMapDecodedRaster[];
}

export type MentorDemoMapRasterLoadIssue =
  | "INVALID_REQUEST_COUNT"
  | "VIEWPORT_THUMBNAIL_REQUEST_LIMIT_EXCEEDED"
  | "SELECTED_THUMBNAIL_REQUEST_LIMIT_EXCEEDED"
  | "PREFETCH_REQUEST_LIMIT_EXCEEDED"
  | "CONCURRENT_RASTER_LIMIT_EXCEEDED"
  | "CONCURRENT_PIXEL_LIMIT_EXCEEDED"
  | "INVALID_DECODED_RASTER"
  | "DUPLICATE_DECODED_ASSET"
  | "UNKNOWN_DECODED_ASSET"
  | "MULTIPLE_SELECTED_THUMBNAILS_DECODED";

export type MentorDemoMapRasterLoadValidation =
  | {
      readonly kind: "valid";
      readonly decodedRasterCount: number;
      readonly decodedPixels: number;
    }
  | {
      readonly kind: "rejected";
      readonly issues: readonly MentorDemoMapRasterLoadIssue[];
    };

const ASSET_ID_PATTERN = /^[a-z0-9][a-z0-9-]{0,127}$/;
const PIN_ID_PATTERN = /^[a-z0-9][a-z0-9-]{0,127}$/;
const ASSET_PATH_PATTERN =
  /^map-theme\/(?:[a-z0-9][a-z0-9_-]*\/)*[a-z0-9][a-z0-9._-]*\.png$/;
const ALLOWED_PNG_CHUNK_TYPES = new Set<string>(
  MENTOR_DEMO_MAP_ALLOWED_PNG_CHUNK_TYPES,
);
const [
  REQUIRED_PNG_HEADER_CHUNK_TYPE,
  REQUIRED_PNG_DATA_CHUNK_TYPE,
  REQUIRED_PNG_END_CHUNK_TYPE,
] = MENTOR_DEMO_MAP_REQUIRED_PNG_CHUNK_TYPES;

function isPositiveInteger(value: number): boolean {
  return Number.isSafeInteger(value) && value > 0;
}

function isNonNegativeInteger(value: number): boolean {
  return Number.isSafeInteger(value) && value >= 0;
}

function isValidAnchor(anchor: GeoJsonPosition): boolean {
  const [longitude, latitude] = anchor;

  return (
    Number.isFinite(longitude) &&
    longitude >= -180 &&
    longitude <= 180 &&
    Number.isFinite(latitude) &&
    latitude >= -90 &&
    latitude <= 90
  );
}

function appendIssue<T extends string>(issues: T[], issue: T): void {
  if (!issues.includes(issue)) {
    issues.push(issue);
  }
}

function validateManifestHeader(
  manifest: MentorDemoMapAssetManifest,
  issues: MentorDemoMapContractIssue[],
): void {
  if (
    manifest.schemaVersion !== 1 ||
    manifest.provenance !== MENTOR_DEMO_MAP_ASSET_PROVENANCE ||
    manifest.ownerGenerationAttested !== true ||
    manifest.metadataProfile !== MENTOR_DEMO_MAP_METADATA_PROFILE ||
    !Array.isArray(manifest.assets)
  ) {
    appendIssue(issues, "INVALID_MANIFEST_CONTRACT");
  }
}

function validateManifestEntry(
  entry: MentorDemoMapRasterManifestEntry,
  issues: MentorDemoMapContractIssue[],
): void {
  if (!ASSET_ID_PATTERN.test(entry.assetId)) {
    appendIssue(issues, "INVALID_ASSET_ID");
  }

  if (!ASSET_PATH_PATTERN.test(entry.repositoryPath)) {
    appendIssue(issues, "INVALID_ASSET_PATH");
  }

  if (
    entry.schemaVersion !== 1 ||
    (entry.role !== "selected-place-thumbnail" &&
      entry.role !== "shared-placeholder") ||
    entry.provenance !== MENTOR_DEMO_MAP_ASSET_PROVENANCE ||
    entry.format !== MENTOR_DEMO_MAP_RASTER_FORMAT ||
    entry.metadataProfile !== MENTOR_DEMO_MAP_METADATA_PROFILE ||
    entry.decorative !== true
  ) {
    appendIssue(issues, "INVALID_ASSET_CONTRACT");
  }
}

function validateMeasuredRaster(
  raster: MentorDemoMapMeasuredRaster,
  issues: MentorDemoMapContractIssue[],
): number {
  if (!ASSET_PATH_PATTERN.test(raster.repositoryPath)) {
    appendIssue(issues, "INVALID_ASSET_PATH");
  }

  if (
    raster.fileInspection?.mode !== "lstat-no-follow" ||
    raster.fileInspection.entryKind !== "regular-file"
  ) {
    appendIssue(issues, "INVALID_RASTER_FILE_INSPECTION");
  }

  if (!isPositiveInteger(raster.encodedBytes)) {
    appendIssue(issues, "INVALID_ENCODED_BYTES");
  }

  if (
    !isPositiveInteger(raster.pixelWidth) ||
    !isPositiveInteger(raster.pixelHeight)
  ) {
    appendIssue(issues, "INVALID_RASTER_DIMENSIONS");
  } else if (
    raster.pixelWidth > MENTOR_DEMO_MAP_ASSET_LIMITS.maxRasterWidth ||
    raster.pixelHeight > MENTOR_DEMO_MAP_ASSET_LIMITS.maxRasterHeight
  ) {
    appendIssue(issues, "RASTER_DIMENSION_LIMIT_EXCEEDED");
  }

  if (raster.frameCount !== 1) {
    appendIssue(issues, "INVALID_FRAME_COUNT");
  }

  if (
    raster.format !== MENTOR_DEMO_MAP_RASTER_FORMAT ||
    raster.metadataProfile !== MENTOR_DEMO_MAP_METADATA_PROFILE ||
    raster.pngChunkInventoryComplete !== true ||
    !Array.isArray(raster.observedPngChunkTypes)
  ) {
    appendIssue(issues, "UNCLASSIFIED_METADATA");
  }

  const observedPngChunkTypes = Array.isArray(
    raster.observedPngChunkTypes,
  )
    ? raster.observedPngChunkTypes
    : [];

  if (
    observedPngChunkTypes[0] !== REQUIRED_PNG_HEADER_CHUNK_TYPE ||
    observedPngChunkTypes.at(-1) !== REQUIRED_PNG_END_CHUNK_TYPE ||
    !observedPngChunkTypes.includes(REQUIRED_PNG_DATA_CHUNK_TYPE)
  ) {
    appendIssue(issues, "INCOMPLETE_PNG_CHUNK_INVENTORY");
  }

  if (
    observedPngChunkTypes.some(
      (chunkType) => !ALLOWED_PNG_CHUNK_TYPES.has(chunkType),
    )
  ) {
    appendIssue(issues, "UNSUPPORTED_PNG_CHUNK");
  }

  if (
    !Array.isArray(raster.disallowedMetadata) ||
    raster.disallowedMetadata.length > 0
  ) {
    appendIssue(issues, "DISALLOWED_METADATA");
  }

  return isPositiveInteger(raster.encodedBytes) ? raster.encodedBytes : 0;
}

export function validateMentorDemoMapContract(
  inventory: MentorDemoMapContractInventory,
): MentorDemoMapContractValidation {
  const issues: MentorDemoMapContractIssue[] = [];
  const { manifest, measuredRasters, pins } = inventory;
  const assets = Array.isArray(manifest.assets) ? manifest.assets : [];

  validateManifestHeader(manifest, issues);

  if (
    assets.length > MENTOR_DEMO_MAP_ASSET_LIMITS.maxRasterFilesPerPlatform
  ) {
    appendIssue(issues, "RASTER_FILE_LIMIT_EXCEEDED");
  }

  const assetsById = new Map<string, MentorDemoMapRasterManifestEntry>();
  const assetsByPath = new Map<string, MentorDemoMapRasterManifestEntry>();
  const thumbnailAssetIds = new Set<string>();
  const placeholderEntries: MentorDemoMapRasterManifestEntry[] = [];

  for (const entry of assets) {
    validateManifestEntry(entry, issues);

    if (assetsById.has(entry.assetId)) {
      appendIssue(issues, "DUPLICATE_ASSET_ID");
    } else {
      assetsById.set(entry.assetId, entry);
    }

    if (assetsByPath.has(entry.repositoryPath)) {
      appendIssue(issues, "DUPLICATE_ASSET_PATH");
    } else {
      assetsByPath.set(entry.repositoryPath, entry);
    }

    if (entry.role === "selected-place-thumbnail") {
      thumbnailAssetIds.add(entry.assetId);
    } else if (entry.role === "shared-placeholder") {
      placeholderEntries.push(entry);
    }
  }

  if (placeholderEntries.length !== 1) {
    appendIssue(issues, "INVALID_PLACEHOLDER_COUNT");
  }

  const measuredByPath = new Map<string, MentorDemoMapMeasuredRaster>();
  let encodedBytes = 0;

  for (const raster of measuredRasters) {
    if (measuredByPath.has(raster.repositoryPath)) {
      appendIssue(issues, "DUPLICATE_ASSET_PATH");
      continue;
    }

    measuredByPath.set(raster.repositoryPath, raster);
    encodedBytes += validateMeasuredRaster(raster, issues);

    if (!assetsByPath.has(raster.repositoryPath)) {
      appendIssue(issues, "ORPHAN_MEASURED_RASTER");
    }
  }

  for (const entry of assets) {
    if (!measuredByPath.has(entry.repositoryPath)) {
      appendIssue(issues, "MISSING_MEASURED_RASTER");
    }
  }

  if (
    encodedBytes > MENTOR_DEMO_MAP_ASSET_LIMITS.maxEncodedBytesPerPlatform
  ) {
    appendIssue(issues, "ENCODED_BYTES_LIMIT_EXCEEDED");
  }

  if (pins.length > MENTOR_DEMO_MAP_ASSET_LIMITS.maxPinsPerPlatform) {
    appendIssue(issues, "PIN_LIMIT_EXCEEDED");
  }

  const pinIds = new Set<string>();
  const referencedThumbnailIds = new Set<string>();

  for (const pin of pins) {
    if (!PIN_ID_PATTERN.test(pin.pinId)) {
      appendIssue(issues, "INVALID_PIN_ID");
    }

    if (pinIds.has(pin.pinId)) {
      appendIssue(issues, "DUPLICATE_PIN_ID");
    } else {
      pinIds.add(pin.pinId);
    }

    if (
      pin.schemaVersion !== 1 ||
      pin.origin !== "repository-synthetic" ||
      pin.markerKind !== "platform-primitive" ||
      pin.displayName.trim() === ""
    ) {
      appendIssue(issues, "INVALID_PIN_CONTRACT");
    }

    if (!isValidAnchor(pin.anchor)) {
      appendIssue(issues, "INVALID_PIN_ANCHOR");
    }

    const thumbnail = assetsById.get(pin.thumbnailAssetId);

    if (thumbnail?.role !== "selected-place-thumbnail") {
      appendIssue(issues, "INVALID_THUMBNAIL_REFERENCE");
    } else {
      referencedThumbnailIds.add(pin.thumbnailAssetId);
    }
  }

  for (const thumbnailAssetId of thumbnailAssetIds) {
    if (!referencedThumbnailIds.has(thumbnailAssetId)) {
      appendIssue(issues, "UNREFERENCED_THUMBNAIL");
    }
  }

  if (issues.length > 0) {
    return { kind: "rejected", issues };
  }

  const placeholder = placeholderEntries[0];

  if (placeholder === undefined) {
    return { kind: "rejected", issues: ["INVALID_PLACEHOLDER_COUNT"] };
  }

  return {
    kind: "valid",
    stats: {
      pinCount: pins.length,
      rasterFileCount: assets.length,
      thumbnailCount: thumbnailAssetIds.size,
      encodedBytes,
      placeholderAssetId: placeholder.assetId,
    },
  };
}

export function validateMentorDemoMapRasterLoad(
  manifest: MentorDemoMapAssetManifest,
  snapshot: MentorDemoMapRasterLoadSnapshot,
): MentorDemoMapRasterLoadValidation {
  const issues: MentorDemoMapRasterLoadIssue[] = [];
  const requestCounts = [
    snapshot.viewportThumbnailRequests,
    snapshot.selectedThumbnailRequests,
    snapshot.prefetchRequests,
  ];

  if (!requestCounts.every(isNonNegativeInteger)) {
    appendIssue(issues, "INVALID_REQUEST_COUNT");
  }

  if (
    snapshot.viewportThumbnailRequests >
    MENTOR_DEMO_MAP_ASSET_LIMITS.maxViewportThumbnailRequests
  ) {
    appendIssue(issues, "VIEWPORT_THUMBNAIL_REQUEST_LIMIT_EXCEEDED");
  }

  if (
    snapshot.selectedThumbnailRequests >
    MENTOR_DEMO_MAP_ASSET_LIMITS.maxSelectedThumbnailRequests
  ) {
    appendIssue(issues, "SELECTED_THUMBNAIL_REQUEST_LIMIT_EXCEEDED");
  }

  if (
    snapshot.prefetchRequests >
    MENTOR_DEMO_MAP_ASSET_LIMITS.maxPrefetchRequests
  ) {
    appendIssue(issues, "PREFETCH_REQUEST_LIMIT_EXCEEDED");
  }

  if (
    snapshot.decodedRasters.length >
    MENTOR_DEMO_MAP_ASSET_LIMITS.maxConcurrentDecodedRasters
  ) {
    appendIssue(issues, "CONCURRENT_RASTER_LIMIT_EXCEEDED");
  }

  const assetsById = new Map(
    manifest.assets.map((entry) => [entry.assetId, entry] as const),
  );
  const decodedAssetIds = new Set<string>();
  let decodedPixels = 0;
  let decodedThumbnailCount = 0;

  for (const raster of snapshot.decodedRasters) {
    if (decodedAssetIds.has(raster.assetId)) {
      appendIssue(issues, "DUPLICATE_DECODED_ASSET");
    } else {
      decodedAssetIds.add(raster.assetId);
    }

    const manifestEntry = assetsById.get(raster.assetId);

    if (manifestEntry === undefined) {
      appendIssue(issues, "UNKNOWN_DECODED_ASSET");
    } else if (manifestEntry.role === "selected-place-thumbnail") {
      decodedThumbnailCount += 1;
    }

    if (
      !isPositiveInteger(raster.pixelWidth) ||
      !isPositiveInteger(raster.pixelHeight) ||
      raster.pixelWidth > MENTOR_DEMO_MAP_ASSET_LIMITS.maxRasterWidth ||
      raster.pixelHeight > MENTOR_DEMO_MAP_ASSET_LIMITS.maxRasterHeight
    ) {
      appendIssue(issues, "INVALID_DECODED_RASTER");
      continue;
    }

    decodedPixels += raster.pixelWidth * raster.pixelHeight;
  }

  if (decodedThumbnailCount > 1) {
    appendIssue(issues, "MULTIPLE_SELECTED_THUMBNAILS_DECODED");
  }

  if (
    decodedPixels >
    MENTOR_DEMO_MAP_ASSET_LIMITS.maxConcurrentDecodedPixels
  ) {
    appendIssue(issues, "CONCURRENT_PIXEL_LIMIT_EXCEEDED");
  }

  return issues.length > 0
    ? { kind: "rejected", issues }
    : {
        kind: "valid",
        decodedRasterCount: snapshot.decodedRasters.length,
        decodedPixels,
      };
}
