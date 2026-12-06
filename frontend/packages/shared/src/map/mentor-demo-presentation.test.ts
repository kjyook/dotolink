import { describe, expect, expectTypeOf, it } from "vitest";

import {
  MENTOR_DEMO_MAP_ASSET_LIMITS,
  MENTOR_DEMO_MAP_ASSET_PROVENANCE,
  MENTOR_DEMO_MAP_ALLOWED_PNG_CHUNK_TYPES,
  MENTOR_DEMO_MAP_METADATA_PROFILE,
  MENTOR_DEMO_MAP_RASTER_FORMAT,
  MENTOR_DEMO_MAP_REQUIRED_PNG_CHUNK_TYPES,
  validateMentorDemoMapContract,
  validateMentorDemoMapRasterLoad,
} from "../index";
import type {
  MentorDemoMapAssetManifest,
  MentorDemoMapContractIssue,
  MentorDemoMapContractInventory,
  MentorDemoMapMeasuredRaster,
  MentorDemoMapPinPresentation,
  MentorDemoMapSelectionState,
} from "../index";

const THUMBNAIL_PATH = "map-theme/mentor-cafe.png";
const PLACEHOLDER_PATH = "map-theme/default-placeholder.png";

const createManifest = (): MentorDemoMapAssetManifest => ({
  schemaVersion: 1,
  provenance: MENTOR_DEMO_MAP_ASSET_PROVENANCE,
  ownerGenerationAttested: true,
  metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
  assets: [
    {
      schemaVersion: 1,
      assetId: "mentor-cafe-thumbnail",
      role: "selected-place-thumbnail",
      provenance: MENTOR_DEMO_MAP_ASSET_PROVENANCE,
      repositoryPath: THUMBNAIL_PATH,
      format: MENTOR_DEMO_MAP_RASTER_FORMAT,
      metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
      decorative: true,
    },
    {
      schemaVersion: 1,
      assetId: "default-placeholder",
      role: "shared-placeholder",
      provenance: MENTOR_DEMO_MAP_ASSET_PROVENANCE,
      repositoryPath: PLACEHOLDER_PATH,
      format: MENTOR_DEMO_MAP_RASTER_FORMAT,
      metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
      decorative: true,
    },
  ],
});

const createMeasuredRaster = (
  repositoryPath: string,
): MentorDemoMapMeasuredRaster => ({
  repositoryPath,
  fileInspection: {
    mode: "lstat-no-follow",
    entryKind: "regular-file",
  },
  format: MENTOR_DEMO_MAP_RASTER_FORMAT,
  encodedBytes: 32_768,
  pixelWidth: 512,
  pixelHeight: 512,
  frameCount: 1,
  metadataProfile: MENTOR_DEMO_MAP_METADATA_PROFILE,
  pngChunkInventoryComplete: true,
  observedPngChunkTypes: ["IHDR", "sRGB", "IDAT", "IEND"],
  disallowedMetadata: [],
});

const createPin = (): MentorDemoMapPinPresentation => ({
  schemaVersion: 1,
  pinId: "mentor-cafe",
  displayName: "PinPop 멘토 카페",
  origin: "repository-synthetic",
  markerKind: "platform-primitive",
  anchor: [126.9784, 37.5665],
  thumbnailAssetId: "mentor-cafe-thumbnail",
});

const createInventory = (): MentorDemoMapContractInventory => ({
  manifest: createManifest(),
  measuredRasters: [
    createMeasuredRaster(THUMBNAIL_PATH),
    createMeasuredRaster(PLACEHOLDER_PATH),
  ],
  pins: [createPin()],
});

function expectRejectedWith(
  inventory: MentorDemoMapContractInventory,
  issue: MentorDemoMapContractIssue,
): void {
  const result = validateMentorDemoMapContract(inventory);

  expect(result.kind).toBe("rejected");
  if (result.kind === "rejected") {
    expect(result.issues).toContain(issue);
  }
}

describe("mentor demo map shared contract", () => {
  it("publishes the approved closed vocabulary and numeric ceilings", () => {
    expect(MENTOR_DEMO_MAP_ASSET_PROVENANCE).toBe("pinpop-generated");
    expect(MENTOR_DEMO_MAP_RASTER_FORMAT).toBe("png");
    expect(MENTOR_DEMO_MAP_METADATA_PROFILE).toBe("png-safe-v1");
    expect(MENTOR_DEMO_MAP_ALLOWED_PNG_CHUNK_TYPES).toEqual([
      "IHDR",
      "PLTE",
      "IDAT",
      "IEND",
      "tRNS",
      "sRGB",
      "gAMA",
      "cHRM",
    ]);
    expect(MENTOR_DEMO_MAP_REQUIRED_PNG_CHUNK_TYPES).toEqual([
      "IHDR",
      "IDAT",
      "IEND",
    ]);
    expect(MENTOR_DEMO_MAP_ASSET_LIMITS).toEqual({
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
    });

    const mapState: MentorDemoMapSelectionState = {
      kind: "map",
      selectedPinId: null,
      returnFocusPinId: null,
    };
    const candidateState: MentorDemoMapSelectionState = {
      kind: "candidate",
      selectedPinId: "mentor-cafe",
      returnFocusPinId: "mentor-cafe",
    };

    expect(mapState.kind).toBe("map");
    expect(candidateState.selectedPinId).toBe("mentor-cafe");
    expectTypeOf(candidateState.returnFocusPinId).toEqualTypeOf<string>();
  });

  it("accepts a complete generated manifest, measured file bijection and non-raster pin", () => {
    expect(validateMentorDemoMapContract(createInventory())).toEqual({
      kind: "valid",
      stats: {
        pinCount: 1,
        rasterFileCount: 2,
        thumbnailCount: 1,
        encodedBytes: 65_536,
        placeholderAssetId: "default-placeholder",
      },
    });
  });

  it("fails closed for non-generated provenance and missing owner attestation", () => {
    const inventory = createInventory();

    expectRejectedWith(
      {
        ...inventory,
        manifest: {
          ...inventory.manifest,
          provenance: "third-party" as "pinpop-generated",
          ownerGenerationAttested: false as true,
        },
      },
      "INVALID_MANIFEST_CONTRACT",
    );

    expectRejectedWith(
      {
        ...inventory,
        manifest: {
          ...inventory.manifest,
          assets: inventory.manifest.assets.map((asset, index) =>
            index === 0
              ? {
                  ...asset,
                  provenance: "provider-derived" as "pinpop-generated",
                }
              : asset,
          ),
        },
      },
      "INVALID_ASSET_CONTRACT",
    );
  });

  it("rejects remote, traversing, duplicate and non-bijective asset paths", () => {
    const inventory = createInventory();

    for (const repositoryPath of [
      "https://example.com/thumbnail.png",
      "map-theme/../thumbnail.png",
      "map-theme/thumbnail.jpg",
    ]) {
      expectRejectedWith(
        {
          ...inventory,
          manifest: {
            ...inventory.manifest,
            assets: inventory.manifest.assets.map((asset, index) =>
              index === 0 ? { ...asset, repositoryPath } : asset,
            ),
          },
        },
        "INVALID_ASSET_PATH",
      );
    }

    expectRejectedWith(
      {
        ...inventory,
        manifest: {
          ...inventory.manifest,
          assets: inventory.manifest.assets.map((asset) => ({
            ...asset,
            repositoryPath: THUMBNAIL_PATH,
          })),
        },
      },
      "DUPLICATE_ASSET_PATH",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.slice(0, 1),
      },
      "MISSING_MEASURED_RASTER",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: [
          ...inventory.measuredRasters,
          createMeasuredRaster("map-theme/orphan.png"),
        ],
      },
      "ORPHAN_MEASURED_RASTER",
    );
  });

  it("enforces file count, encoded-byte, dimensions and single-frame ceilings", () => {
    const inventory = createInventory();
    const oversizedInventory: MentorDemoMapContractInventory = {
      ...inventory,
      manifest: {
        ...inventory.manifest,
        assets: Array.from(
          {
            length:
              MENTOR_DEMO_MAP_ASSET_LIMITS.maxRasterFilesPerPlatform + 1,
          },
          (_, index) => ({
            ...inventory.manifest.assets[0]!,
            assetId: `thumbnail-${index}`,
            repositoryPath: `map-theme/thumbnail-${index}.png`,
          }),
        ),
      },
    };

    expectRejectedWith(
      oversizedInventory,
      "RASTER_FILE_LIMIT_EXCEEDED",
    );

    expectRejectedWith(
      {
        ...inventory,
        pins: Array.from(
          { length: MENTOR_DEMO_MAP_ASSET_LIMITS.maxPinsPerPlatform + 1 },
          (_, index) => ({
            ...createPin(),
            pinId: `mentor-place-${index}`,
          }),
        ),
      },
      "PIN_LIMIT_EXCEEDED",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0
            ? {
                ...raster,
                encodedBytes:
                  MENTOR_DEMO_MAP_ASSET_LIMITS.maxEncodedBytesPerPlatform,
              }
            : raster,
        ),
      },
      "ENCODED_BYTES_LIMIT_EXCEEDED",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0
            ? {
                ...raster,
                pixelWidth:
                  MENTOR_DEMO_MAP_ASSET_LIMITS.maxRasterWidth + 1,
              }
            : raster,
        ),
      },
      "RASTER_DIMENSION_LIMIT_EXCEEDED",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0 ? { ...raster, frameCount: 2 } : raster,
        ),
      },
      "INVALID_FRAME_COUNT",
    );
  });

  it("rejects unclassified or disallowed raster metadata", () => {
    const inventory = createInventory();

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0
            ? {
                ...raster,
                pngChunkInventoryComplete: false as true,
              }
            : raster,
        ),
      },
      "UNCLASSIFIED_METADATA",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0
            ? {
                ...raster,
                observedPngChunkTypes: [
                  "IHDR",
                  "eXIf",
                  "IDAT",
                  "IEND",
                ],
              }
            : raster,
        ),
      },
      "UNSUPPORTED_PNG_CHUNK",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0
            ? {
                ...raster,
                observedPngChunkTypes: ["IHDR", "IDAT"],
              }
            : raster,
        ),
      },
      "INCOMPLETE_PNG_CHUNK_INVENTORY",
    );

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0
            ? { ...raster, disallowedMetadata: ["eXIf", "tEXt"] }
            : raster,
        ),
      },
      "DISALLOWED_METADATA",
    );
  });

  it("rejects measured entries that did not use a no-follow regular-file inspection", () => {
    const inventory = createInventory();

    expectRejectedWith(
      {
        ...inventory,
        measuredRasters: inventory.measuredRasters.map((raster, index) =>
          index === 0
            ? {
                ...raster,
                fileInspection: {
                  mode: "stat-follow" as "lstat-no-follow",
                  entryKind: "symbolic-link" as "regular-file",
                },
              }
            : raster,
        ),
      },
      "INVALID_RASTER_FILE_INSPECTION",
    );
  });

  it("rejects raster markers, invalid coordinates and thumbnail reference drift", () => {
    const inventory = createInventory();

    expectRejectedWith(
      {
        ...inventory,
        pins: [
          {
            ...createPin(),
            markerKind: "raster" as "platform-primitive",
          },
        ],
      },
      "INVALID_PIN_CONTRACT",
    );

    expectRejectedWith(
      {
        ...inventory,
        pins: [{ ...createPin(), anchor: [181, 37.5665] }],
      },
      "INVALID_PIN_ANCHOR",
    );

    expectRejectedWith(
      {
        ...inventory,
        pins: [
          { ...createPin(), thumbnailAssetId: "default-placeholder" },
        ],
      },
      "INVALID_THUMBNAIL_REFERENCE",
    );

    expectRejectedWith(
      { ...inventory, pins: [] },
      "UNREFERENCED_THUMBNAIL",
    );
  });
});

describe("mentor demo map raster loading budget", () => {
  it("accepts one selected thumbnail plus one shared placeholder at the exact pixel ceiling", () => {
    const manifest = createManifest();

    expect(
      validateMentorDemoMapRasterLoad(manifest, {
        viewportThumbnailRequests: 0,
        selectedThumbnailRequests: 1,
        prefetchRequests: 0,
        decodedRasters: manifest.assets.map(({ assetId }) => ({
          assetId,
          pixelWidth: 512,
          pixelHeight: 512,
        })),
      }),
    ).toEqual({
      kind: "valid",
      decodedRasterCount: 2,
      decodedPixels: 524_288,
    });
  });

  it("rejects viewport loading, prefetch, extra selection loads and concurrent decode overflow", () => {
    const manifest = createManifest();
    const result = validateMentorDemoMapRasterLoad(manifest, {
      viewportThumbnailRequests: 1,
      selectedThumbnailRequests: 2,
      prefetchRequests: 1,
      decodedRasters: [
        {
          assetId: "mentor-cafe-thumbnail",
          pixelWidth: 512,
          pixelHeight: 512,
        },
        {
          assetId: "other-thumbnail",
          pixelWidth: 512,
          pixelHeight: 512,
        },
        {
          assetId: "default-placeholder",
          pixelWidth: 512,
          pixelHeight: 512,
        },
      ],
    });

    expect(result.kind).toBe("rejected");
    if (result.kind === "rejected") {
      expect(result.issues).toEqual(
        expect.arrayContaining([
          "VIEWPORT_THUMBNAIL_REQUEST_LIMIT_EXCEEDED",
          "SELECTED_THUMBNAIL_REQUEST_LIMIT_EXCEEDED",
          "PREFETCH_REQUEST_LIMIT_EXCEEDED",
          "CONCURRENT_RASTER_LIMIT_EXCEEDED",
          "CONCURRENT_PIXEL_LIMIT_EXCEEDED",
          "UNKNOWN_DECODED_ASSET",
        ]),
      );
    }
  });

  it("rejects two selected thumbnails even when the decoded count is two", () => {
    const manifest: MentorDemoMapAssetManifest = {
      ...createManifest(),
      assets: [
        createManifest().assets[0]!,
        {
          ...createManifest().assets[0]!,
          assetId: "second-thumbnail",
          repositoryPath: "map-theme/second-thumbnail.png",
        },
        createManifest().assets[1]!,
      ],
    };
    const result = validateMentorDemoMapRasterLoad(manifest, {
      viewportThumbnailRequests: 0,
      selectedThumbnailRequests: 1,
      prefetchRequests: 0,
      decodedRasters: [
        {
          assetId: "mentor-cafe-thumbnail",
          pixelWidth: 128,
          pixelHeight: 128,
        },
        {
          assetId: "second-thumbnail",
          pixelWidth: 128,
          pixelHeight: 128,
        },
      ],
    });

    expect(result.kind).toBe("rejected");
    if (result.kind === "rejected") {
      expect(result.issues).toContain(
        "MULTIPLE_SELECTED_THUMBNAILS_DECODED",
      );
    }
  });
});
