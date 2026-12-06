import { describe, expect, it } from "vitest";

import {
  PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS,
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
  PINPOP_V3_CARTOGRAPHY_PROVENANCE,
  PINPOP_V3_CARTOGRAPHY_REVISION,
  PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS,
  validatePinpopV3CartographyBudget,
  validatePinpopV3CartographyManifest,
} from "./v3-cartography-assets";

function cloneManifest(): {
  schemaVersion: number;
  revision: string;
  provenance: string;
  ownerGenerationAttested: boolean;
  assets: Array<{
    logicalId: string;
    filename: string;
    category: string;
    renderKind: string;
    semanticRole: string;
    width: number;
    height: number;
    encodedBytes: number;
    sha256: string;
  }>;
} {
  return JSON.parse(
    JSON.stringify(PINPOP_V3_CARTOGRAPHY_MANIFEST),
  ) as ReturnType<typeof cloneManifest>;
}

describe("PinPop V3 cartography asset contract", () => {
  it("publishes the owner-attested canonical inventory and exact budgets", () => {
    const validation = validatePinpopV3CartographyManifest(
      PINPOP_V3_CARTOGRAPHY_MANIFEST,
    );

    expect(PINPOP_V3_CARTOGRAPHY_MANIFEST).toMatchObject({
      schemaVersion: 1,
      revision: PINPOP_V3_CARTOGRAPHY_REVISION,
      provenance: PINPOP_V3_CARTOGRAPHY_PROVENANCE,
      ownerGenerationAttested: true,
    });
    expect(PINPOP_V3_CARTOGRAPHY_MANIFEST.assets).toHaveLength(10);
    expect(validation).toMatchObject({
      kind: "valid",
      stats: {
        assetCount: 10,
        encodedBytes: 1_109_897,
        decodedPixels: 655_360,
      },
    });
    expect(PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS).toEqual({
      maxCanonicalAssets: 32,
      maxCanonicalEncodedBytes: 8_388_608,
      maxAssetDimension: 512,
      maxActiveAssets: 16,
      maxActiveEncodedBytes: 4_194_304,
      maxActiveDecodedPixels: 2_097_152,
    });
    expect(PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS).toEqual({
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
    });
  });

  it("accepts same-role variants while keeping the active selection explicit", () => {
    const manifest = cloneManifest();
    const variant = {
      ...manifest.assets[0]!,
      logicalId: "pinpop-v3-surface-base-ground-02",
      filename: "pinpop-v3-surface-base-ground-02.png",
      sha256: "a".repeat(64),
    };
    manifest.assets.push(variant);

    const validation = validatePinpopV3CartographyManifest(manifest);

    expect(validation.kind).toBe("valid");
  });

  it("keeps square power-of-two dimensions flexible through the 512px ceiling", () => {
    for (const dimension of [64, 128, 256, 512]) {
      const manifest = cloneManifest();
      manifest.assets[0]!.width = dimension;
      manifest.assets[0]!.height = dimension;

      expect(validatePinpopV3CartographyManifest(manifest).kind).toBe("valid");
    }

    for (const [width, height, issue] of [
      [300, 300, "INVALID_DIMENSIONS"],
      [128, 256, "INVALID_DIMENSIONS"],
      [1024, 1024, "ASSET_DIMENSION_LIMIT_EXCEEDED"],
    ] as const) {
      const manifest = cloneManifest();
      manifest.assets[0]!.width = width;
      manifest.assets[0]!.height = height;

      expect(validatePinpopV3CartographyManifest(manifest)).toMatchObject({
        kind: "rejected",
        issues: expect.arrayContaining([issue]),
      });
    }
  });

  it("rejects malformed headers, names, bindings, dimensions, bytes, and digests", () => {
    const manifest = cloneManifest();
    manifest.schemaVersion = 2;
    Object.assign(manifest.assets[0]!, {
      logicalId: "opaque exec filename",
      filename: "exec-source.png",
      category: "water",
      width: 300,
      height: 256,
      encodedBytes: 0,
      sha256: "NOT-A-DIGEST",
    });

    expect(validatePinpopV3CartographyManifest(manifest)).toEqual({
      kind: "rejected",
      issues: [
        "INVALID_MANIFEST_HEADER",
        "INVALID_LOGICAL_ID",
        "INVALID_FILENAME",
        "INVALID_ROLE_BINDING",
        "INVALID_DIMENSIONS",
        "INVALID_ENCODED_BYTES",
        "INVALID_SHA256",
      ],
    });
  });

  it("rejects duplicate IDs and filenames without trusting array accessors", () => {
    const manifest = cloneManifest();
    manifest.assets[1] = {
      ...manifest.assets[1]!,
      logicalId: manifest.assets[0]!.logicalId,
      filename: manifest.assets[0]!.filename,
    };

    expect(validatePinpopV3CartographyManifest(manifest)).toMatchObject({
      kind: "rejected",
      issues: expect.arrayContaining([
        "DUPLICATE_LOGICAL_ID",
        "DUPLICATE_FILENAME",
      ]),
    });

    let getterCalls = 0;
    const accessorAsset: unknown[] = [];
    Object.defineProperty(accessorAsset, "0", {
      enumerable: true,
      get() {
        getterCalls += 1;
        return manifest.assets[0];
      },
    });

    expect(
      validatePinpopV3CartographyManifest({
        ...PINPOP_V3_CARTOGRAPHY_MANIFEST,
        assets: accessorAsset,
      }),
    ).toMatchObject({ kind: "rejected" });
    expect(getterCalls).toBe(0);
  });

  it("enforces canonical count and encoded-byte ceilings", () => {
    const manifest = cloneManifest();
    const template = manifest.assets[0]!;
    manifest.assets = Array.from({ length: 33 }, (_, index) => ({
      ...template,
      logicalId: `pinpop-v3-surface-variant-${String(index).padStart(2, "0")}`,
      filename: `pinpop-v3-surface-variant-${String(index).padStart(2, "0")}.png`,
      encodedBytes: 300_000,
      sha256: index.toString(16).padStart(64, "0"),
    }));

    expect(validatePinpopV3CartographyManifest(manifest)).toMatchObject({
      kind: "rejected",
      issues: expect.arrayContaining([
        "CANONICAL_ASSET_LIMIT_EXCEEDED",
        "CANONICAL_ENCODED_BYTES_LIMIT_EXCEEDED",
      ]),
    });
  });

  it("calculates only the distinct requested active subset", () => {
    const activeIds = Object.values(PINPOP_V3_CARTOGRAPHY_ROLE_ASSET_IDS);
    const validation = validatePinpopV3CartographyBudget(
      PINPOP_V3_CARTOGRAPHY_MANIFEST,
      [...activeIds, activeIds[0]!],
    );

    expect(validation).toMatchObject({
      kind: "valid",
      stats: {
        activeAssetCount: 10,
        activeEncodedBytes: 1_109_897,
        activeDecodedPixels: 655_360,
      },
    });
  });

  it("rejects unknown active IDs and every active budget ceiling", () => {
    expect(
      validatePinpopV3CartographyBudget(PINPOP_V3_CARTOGRAPHY_MANIFEST, [
        "pinpop-v3-unknown-asset",
      ]),
    ).toEqual({
      kind: "rejected",
      issues: ["UNKNOWN_ACTIVE_ASSET_ID"],
    });

    const manifest = cloneManifest();
    const template = manifest.assets[0]!;
    manifest.assets = Array.from({ length: 17 }, (_, index) => ({
      ...template,
      logicalId: `pinpop-v3-surface-budget-${String(index).padStart(2, "0")}`,
      filename: `pinpop-v3-surface-budget-${String(index).padStart(2, "0")}.png`,
      width: 512,
      height: 512,
      encodedBytes: 250_000,
      sha256: (index + 1).toString(16).padStart(64, "0"),
    }));
    const ids = manifest.assets.map((asset) => asset.logicalId);

    expect(validatePinpopV3CartographyBudget(manifest, ids)).toEqual({
      kind: "rejected",
      issues: [
        "ACTIVE_ASSET_LIMIT_EXCEEDED",
        "ACTIVE_ENCODED_BYTES_LIMIT_EXCEEDED",
        "ACTIVE_DECODED_PIXELS_LIMIT_EXCEEDED",
      ],
    });
  });
});
