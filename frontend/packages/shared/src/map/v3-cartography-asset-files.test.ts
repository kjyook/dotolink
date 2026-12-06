import { createHash } from "node:crypto";
import { lstatSync, readdirSync, readFileSync } from "node:fs";
import { inflateSync } from "node:zlib";
import { describe, expect, it } from "vitest";

import {
  PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS,
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
} from "./v3-cartography-assets";

const ASSET_DIRECTORY = new URL("./cartography-assets/v3/", import.meta.url);
const PNG_SIGNATURE = [137, 80, 78, 71, 13, 10, 26, 10] as const;

type DecodedPng = {
  readonly width: number;
  readonly height: number;
  readonly colorType: 2 | 6;
  readonly channels: 3 | 4;
  readonly pixels: Uint8Array;
  readonly chunks: readonly string[];
};

function uint32(bytes: Uint8Array, offset: number): number {
  return (
    bytes[offset]! * 16_777_216 +
    bytes[offset + 1]! * 65_536 +
    bytes[offset + 2]! * 256 +
    bytes[offset + 3]!
  );
}

function concatBytes(parts: readonly Uint8Array[]): Uint8Array {
  const output = new Uint8Array(
    parts.reduce((sum, part) => sum + part.length, 0),
  );
  let offset = 0;

  for (const part of parts) {
    output.set(part, offset);
    offset += part.length;
  }

  return output;
}

function paeth(left: number, above: number, upperLeft: number): number {
  const prediction = left + above - upperLeft;
  const leftDistance = Math.abs(prediction - left);
  const aboveDistance = Math.abs(prediction - above);
  const upperLeftDistance = Math.abs(prediction - upperLeft);

  if (leftDistance <= aboveDistance && leftDistance <= upperLeftDistance) {
    return left;
  }

  return aboveDistance <= upperLeftDistance ? above : upperLeft;
}

function decodePng(bytes: Uint8Array): DecodedPng {
  expect([...bytes.slice(0, 8)]).toEqual(PNG_SIGNATURE);

  let offset = 8;
  let width = 0;
  let height = 0;
  let colorType: 2 | 6 | null = null;
  const chunks: string[] = [];
  const compressedParts: Uint8Array[] = [];

  while (offset < bytes.length) {
    const length = uint32(bytes, offset);
    const type = String.fromCharCode(...bytes.slice(offset + 4, offset + 8));
    const dataStart = offset + 8;
    const dataEnd = dataStart + length;

    expect(dataEnd + 4).toBeLessThanOrEqual(bytes.length);
    chunks.push(type);

    if (type === "IHDR") {
      expect(length).toBe(13);
      width = uint32(bytes, dataStart);
      height = uint32(bytes, dataStart + 4);
      expect(bytes[dataStart + 8]).toBe(8);
      const rawColorType = bytes[dataStart + 9];
      expect([2, 6]).toContain(rawColorType);
      colorType = rawColorType as 2 | 6;
      expect(bytes[dataStart + 10]).toBe(0);
      expect(bytes[dataStart + 11]).toBe(0);
      expect(bytes[dataStart + 12]).toBe(0);
    } else if (type === "IDAT") {
      compressedParts.push(bytes.slice(dataStart, dataEnd));
    }

    offset = dataEnd + 4;
  }

  expect(offset).toBe(bytes.length);
  expect(chunks[0]).toBe("IHDR");
  expect(chunks.at(-1)).toBe("IEND");
  expect(new Set(chunks)).toEqual(new Set(["IHDR", "IDAT", "IEND"]));
  expect(colorType).not.toBeNull();

  if (colorType === null) {
    throw new Error("PNG was missing a supported IHDR color type.");
  }

  const channels = colorType === 6 ? 4 : 3;
  const stride = width * channels;
  const inflated = inflateSync(concatBytes(compressedParts));
  expect(inflated.length).toBe((stride + 1) * height);

  const pixels = new Uint8Array(stride * height);

  for (let row = 0; row < height; row += 1) {
    const sourceRow = row * (stride + 1);
    const filter = inflated[sourceRow];
    expect(filter).toBeLessThanOrEqual(4);

    for (let columnByte = 0; columnByte < stride; columnByte += 1) {
      const raw = inflated[sourceRow + columnByte + 1]!;
      const outputIndex = row * stride + columnByte;
      const left = columnByte >= channels ? pixels[outputIndex - channels]! : 0;
      const above = row > 0 ? pixels[outputIndex - stride]! : 0;
      const upperLeft =
        row > 0 && columnByte >= channels
          ? pixels[outputIndex - stride - channels]!
          : 0;
      const predictor =
        filter === 0
          ? 0
          : filter === 1
            ? left
            : filter === 2
              ? above
              : filter === 3
                ? Math.floor((left + above) / 2)
                : paeth(left, above, upperLeft);
      pixels[outputIndex] = (raw + predictor) & 255;
    }
  }

  return { width, height, colorType, channels, pixels, chunks };
}

function expectSeamlessEdges(image: DecodedPng): void {
  const { width, height, channels, pixels } = image;

  for (let row = 0; row < height; row += 1) {
    for (let channel = 0; channel < channels; channel += 1) {
      expect(pixels[row * width * channels + channel]).toBe(
        pixels[(row * width + width - 1) * channels + channel],
      );
    }
  }

  for (let column = 0; column < width; column += 1) {
    for (let channel = 0; channel < channels; channel += 1) {
      expect(pixels[column * channels + channel]).toBe(
        pixels[((height - 1) * width + column) * channels + channel],
      );
    }
  }
}

function expectBoundedTransparentSymbol(image: DecodedPng): void {
  expect(image.colorType).toBe(6);
  const alphaValues: number[] = [];
  let minX = image.width;
  let minY = image.height;
  let maxX = -1;
  let maxY = -1;

  for (let row = 0; row < image.height; row += 1) {
    for (let column = 0; column < image.width; column += 1) {
      const alpha =
        image.pixels[(row * image.width + column) * image.channels + 3]!;
      alphaValues.push(alpha);

      if (alpha > 0) {
        minX = Math.min(minX, column);
        minY = Math.min(minY, row);
        maxX = Math.max(maxX, column);
        maxY = Math.max(maxY, row);
      }
    }
  }

  expect(Math.min(...alphaValues)).toBe(0);
  expect(Math.max(...alphaValues)).toBeGreaterThan(0);
  expect(minX).toBeGreaterThan(0);
  expect(minY).toBeGreaterThan(0);
  expect(maxX).toBeLessThan(image.width - 1);
  expect(maxY).toBeLessThan(image.height - 1);
}

describe("PinPop V3 canonical PNG witnesses", () => {
  it("matches the manifest bijectively with exact bytes, dimensions, and digests", () => {
    const directoryEntries = readdirSync(ASSET_DIRECTORY).sort();
    const manifestEntries = [...PINPOP_V3_CARTOGRAPHY_MANIFEST.assets].sort(
      (left, right) => left.filename.localeCompare(right.filename),
    );

    expect(directoryEntries).toEqual(
      manifestEntries.map((asset) => asset.filename),
    );
    expect(
      manifestEntries.reduce((sum, asset) => sum + asset.encodedBytes, 0),
    ).toBeLessThanOrEqual(
      PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxCanonicalEncodedBytes,
    );

    for (const asset of manifestEntries) {
      const url = new URL(asset.filename, ASSET_DIRECTORY);
      const stats = lstatSync(url);
      const bytes = readFileSync(url);
      const png = decodePng(bytes);

      expect(stats.isFile()).toBe(true);
      expect(stats.isSymbolicLink()).toBe(false);
      expect(bytes.length).toBe(asset.encodedBytes);
      expect(createHash("sha256").update(bytes).digest("hex")).toBe(
        asset.sha256,
      );
      expect(png.width).toBe(asset.width);
      expect(png.height).toBe(asset.height);
      expect(asset.width).toBe(asset.height);
      expect((asset.width & (asset.width - 1)) === 0).toBe(true);
      expect(asset.width).toBeLessThanOrEqual(
        PINPOP_V3_CARTOGRAPHY_ASSET_LIMITS.maxAssetDimension,
      );

      if (asset.renderKind === "symbol-icon") {
        expectBoundedTransparentSymbol(png);
      } else {
        expect(png.colorType).toBe(2);
        expectSeamlessEdges(png);
      }
    }
  });
});
