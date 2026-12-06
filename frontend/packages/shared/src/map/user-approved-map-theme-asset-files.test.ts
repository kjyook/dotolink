import { createHash } from "node:crypto";
import { lstatSync, readdirSync, readFileSync } from "node:fs";
import { inflateSync } from "node:zlib";
import { describe, expect, it } from "vitest";

import { MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE } from "./user-approved-map-theme";

const ASSET_DIRECTORY = new URL("./user-approved-theme-assets/v2/", import.meta.url);
const PNG_SIGNATURE = [137, 80, 78, 71, 13, 10, 26, 10] as const;
const ALLOWED_CHUNKS = new Set([
  "IHDR",
  "PLTE",
  "IDAT",
  "IEND",
  "tRNS",
  "sRGB",
  "gAMA",
  "cHRM",
]);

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
  expect(chunks).toContain("IDAT");
  expect(chunks.every((chunk) => ALLOWED_CHUNKS.has(chunk))).toBe(true);
  expect(colorType).not.toBeNull();

  if (colorType === null) {
    throw new Error("PNG did not contain a supported IHDR.");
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

function expectBoundedRepeatEdges(image: DecodedPng): void {
  const { width, height, channels, pixels } = image;
  let totalDifference = 0;
  let maximumDifference = 0;
  let sampleCount = 0;

  for (let row = 0; row < height; row += 1) {
    for (let channel = 0; channel < channels; channel += 1) {
      const difference = Math.abs(
        pixels[row * width * channels + channel]! -
          pixels[(row * width + width - 1) * channels + channel]!,
      );
      totalDifference += difference;
      maximumDifference = Math.max(maximumDifference, difference);
      sampleCount += 1;
    }
  }

  for (let column = 0; column < width; column += 1) {
    for (let channel = 0; channel < channels; channel += 1) {
      const difference = Math.abs(
        pixels[column * channels + channel]! -
          pixels[((height - 1) * width + column) * channels + channel]!,
      );
      totalDifference += difference;
      maximumDifference = Math.max(maximumDifference, difference);
      sampleCount += 1;
    }
  }

  expect(totalDifference / sampleCount).toBeLessThanOrEqual(32);
  expect(maximumDifference).toBeLessThanOrEqual(96);
}

function expectExactThreeByThreeRepeatSeams(image: DecodedPng): void {
  const { width, height, channels, pixels } = image;
  let squaredDifference = 0;
  let maximumDifference = 0;
  let sampleCount = 0;

  for (let tileBand = 0; tileBand < 3; tileBand += 1) {
    for (let seam = 1; seam < 3; seam += 1) {
      for (let row = 0; row < height; row += 1) {
        for (let channel = 0; channel < channels; channel += 1) {
          const left = pixels[(row * width + width - 1) * channels + channel]!;
          const right = pixels[row * width * channels + channel]!;
          const difference = Math.abs(left - right);
          squaredDifference += difference * difference;
          maximumDifference = Math.max(maximumDifference, difference);
          sampleCount += 1;
        }
      }

      for (let column = 0; column < width; column += 1) {
        for (let channel = 0; channel < channels; channel += 1) {
          const top = pixels[((height - 1) * width + column) * channels + channel]!;
          const bottom = pixels[column * channels + channel]!;
          const difference = Math.abs(top - bottom);
          squaredDifference += difference * difference;
          maximumDifference = Math.max(maximumDifference, difference);
          sampleCount += 1;
        }
      }
    }
  }

  expect(Math.sqrt(squaredDifference / sampleCount)).toBe(0);
  expect(maximumDifference).toBe(0);
}

function expectFiveSleeperTrack(image: DecodedPng): void {
  expect(image.colorType).toBe(6);
  const row = 18;
  const runs: number[] = [];
  let runLength = 0;

  for (let column = 0; column < image.width; column += 1) {
    const alpha =
      image.pixels[(row * image.width + column) * image.channels + 3]!;

    if (alpha > 128) {
      runLength += 1;
    } else if (runLength > 0) {
      runs.push(runLength);
      runLength = 0;
    }
  }

  if (runLength > 0) runs.push(runLength);
  expect(runs).toHaveLength(5);
  expect(runs.every((length) => length >= 20)).toBe(true);
}

function expectHorizontalTrackRepeatSeam(image: DecodedPng): void {
  let totalDifference = 0;
  let maximumDifference = 0;
  let sampleCount = 0;

  for (let row = 0; row < image.height; row += 1) {
    const leftPixel = row * image.width * image.channels;
    const rightPixel =
      (row * image.width + image.width - 1) * image.channels;
    const leftAlpha = image.pixels[leftPixel + 3]!;
    const rightAlpha = image.pixels[rightPixel + 3]!;

    for (let channel = 0; channel < image.channels; channel += 1) {
      const left =
        channel === 3
          ? leftAlpha
          : (image.pixels[leftPixel + channel]! * leftAlpha) / 255;
      const right =
        channel === 3
          ? rightAlpha
          : (image.pixels[rightPixel + channel]! * rightAlpha) / 255;
      const difference = Math.abs(
        left - right,
      );
      totalDifference += difference;
      maximumDifference = Math.max(maximumDifference, difference);
      sampleCount += 1;
    }
  }

  expect(totalDifference / sampleCount).toBeLessThanOrEqual(16);
  expect(maximumDifference).toBeLessThanOrEqual(96);
}

function expectBoundedTransparentSymbol(image: DecodedPng): void {
  expect(image.colorType).toBe(6);
  let minimumAlpha = 255;
  let maximumAlpha = 0;
  let minimumX = image.width;
  let minimumY = image.height;
  let maximumX = -1;
  let maximumY = -1;

  for (let row = 0; row < image.height; row += 1) {
    for (let column = 0; column < image.width; column += 1) {
      const alpha =
        image.pixels[(row * image.width + column) * image.channels + 3]!;
      minimumAlpha = Math.min(minimumAlpha, alpha);
      maximumAlpha = Math.max(maximumAlpha, alpha);

      if (alpha > 0) {
        minimumX = Math.min(minimumX, column);
        minimumY = Math.min(minimumY, row);
        maximumX = Math.max(maximumX, column);
        maximumY = Math.max(maximumY, row);
      }
    }
  }

  expect(minimumAlpha).toBe(0);
  expect(maximumAlpha).toBeGreaterThan(0);
  expect(minimumX).toBeGreaterThan(0);
  expect(minimumY).toBeGreaterThan(0);
  expect(maximumX).toBeLessThan(image.width - 1);
  expect(maximumY).toBeLessThan(image.height - 1);
}

describe("user-approved map theme canonical PNG witnesses", () => {
  it("matches the manifest, metadata profile, dimensions, digests and seams", () => {
    const candidate = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE;
    const filenames = candidate.assets
      .map((asset) => asset.repositoryPath.split("/").at(-1)!)
      .sort();

    expect(readdirSync(ASSET_DIRECTORY).sort()).toEqual(filenames);
    expect(
      createHash("sha256")
        .update(JSON.stringify(candidate.assets))
        .digest("hex"),
    ).toBe(candidate.manifestDigest);

    for (const asset of candidate.assets) {
      const filename = asset.repositoryPath.split("/").at(-1);
      expect(filename).toBeDefined();

      if (filename === undefined) {
        throw new Error("Candidate asset path did not contain a filename.");
      }

      const url = new URL(filename, ASSET_DIRECTORY);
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
        candidate.limits.maxAssetDimension,
      );

      if (asset.role === "favorite-marker" || asset.role === "subway-station") {
        expectBoundedTransparentSymbol(png);
      } else if (asset.role === "subway-track") {
        expectFiveSleeperTrack(png);
        expectHorizontalTrackRepeatSeam(png);
      } else {
        expect(png.colorType).toBe(2);
        expectBoundedRepeatEdges(png);

        if (asset.role === "road-walkway" || asset.role === "road-carriageway") {
          expectExactThreeByThreeRepeatSeams(png);
        }
      }
    }
  });
});
