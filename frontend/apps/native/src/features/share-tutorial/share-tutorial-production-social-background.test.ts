import { createHash } from 'node:crypto';
import { readFileSync, statSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

import indexSource from './index.ts?raw';
import descriptorSource from './share-tutorial-production-social-background.ts?raw';

const productionAssetUrl = (name: string) =>
  new URL(`./assets/social-background/production/${name}`, import.meta.url);

function ascii(contents: Uint8Array, start: number, length: number) {
  return String.fromCharCode(...contents.subarray(start, start + length));
}

function findAscii(contents: Uint8Array, needle: string) {
  for (let offset = 0; offset <= contents.length - needle.length; offset += 1) {
    if (ascii(contents, offset, needle.length) === needle) return offset;
  }
  return -1;
}

function findLastAscii(contents: Uint8Array, needle: string) {
  for (let offset = contents.length - needle.length; offset >= 0; offset -= 1) {
    if (ascii(contents, offset, needle.length) === needle) return offset;
  }
  return -1;
}

function uint16(contents: Uint8Array, offset: number) {
  return new DataView(contents.buffer, contents.byteOffset, contents.byteLength).getUint16(
    offset,
    false,
  );
}

function uint32(contents: Uint8Array, offset: number) {
  return new DataView(contents.buffer, contents.byteOffset, contents.byteLength).getUint32(
    offset,
    false,
  );
}

function pngDimensions(contents: Uint8Array) {
  expect(ascii(contents, 1, 3)).toBe('PNG');
  return { height: uint32(contents, 20), width: uint32(contents, 16) };
}

function videoMetadata(contents: Uint8Array) {
  const movieHeader = findAscii(contents, 'mvhd');
  const videoSampleEntry = findLastAscii(contents, 'avc1');
  expect(movieHeader).toBeGreaterThan(0);
  expect(videoSampleEntry).toBeGreaterThan(0);
  expect(contents[movieHeader + 4]).toBe(0);

  const timescale = uint32(contents, movieHeader + 16);
  return {
    duration: uint32(contents, movieHeader + 20) / timescale,
    height: uint16(contents, videoSampleEntry + 30),
    width: uint16(contents, videoSampleEntry + 28),
  };
}

function sha256(contents: Uint8Array) {
  return createHash('sha256').update(contents).digest('hex');
}

describe('share tutorial production social background', () => {
  it('keeps the owner-selected video local, static, and opaque outside the feature', () => {
    expect(descriptorSource).toContain(
      "from './assets/social-background/production/tutorial-social-background.mp4'",
    );
    expect(descriptorSource).toContain(
      "from './assets/social-background/production/tutorial-social-background-poster.png'",
    );
    expect(descriptorSource).toContain("kind: 'bundled-video'");
    expect(descriptorSource).toContain(': ShareTutorialSocialBackground');
    expect(descriptorSource).not.toMatch(/https?:\/\/|\{\s*uri\s*:/);
    expect(indexSource).toContain('SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND');
    expect(indexSource).toContain("from './share-tutorial-production-social-background';");
    expect(indexSource).not.toContain('assets/social-background/production/');
  });

  it('keeps the poster inside the approved dimensions, digest, and byte limit', () => {
    const posterUrl = productionAssetUrl('tutorial-social-background-poster.png');
    const poster = readFileSync(posterUrl);

    expect(pngDimensions(poster)).toEqual({ height: 1366, width: 720 });
    expect(statSync(posterUrl).size).toBe(484_994);
    expect(statSync(posterUrl).size).toBeLessThanOrEqual(2 * 1024 * 1024);
    expect(sha256(poster)).toBe('b8710e71fa36cfb1cda34fd96fb1887f06367952a3b2f71a37e42d8bee9cf682');
  });

  it('keeps the production video H.264, portrait, short, small, and audio-free', () => {
    const videoUrl = productionAssetUrl('tutorial-social-background.mp4');
    const video = readFileSync(videoUrl);
    const metadata = videoMetadata(video);

    expect(metadata.width).toBe(720);
    expect(metadata.height).toBe(1366);
    expect(metadata.duration).toBeCloseTo(10.034, 3);
    expect(findAscii(video, 'vide')).toBeGreaterThan(0);
    expect(findAscii(video, 'avc1')).toBeGreaterThan(0);
    expect(findAscii(video, 'soun')).toBe(-1);
    expect(findAscii(video, 'mp4a')).toBe(-1);
    expect(statSync(videoUrl).size).toBe(912_846);
    expect(statSync(videoUrl).size).toBeLessThanOrEqual(12 * 1024 * 1024);
    expect(sha256(video)).toBe('4208dbdb783037a1bfb79a59c3968563f61162eb3d47162b8c2da77e78557403');
  });

  it('records the exact owner authorization, transformation, and audited metadata', () => {
    const provenance = readFileSync(productionAssetUrl('ASSET_PROVENANCE.md'), 'utf8');

    expect(provenance).toContain('Owner-selected production asset');
    expect(provenance).toContain('explicitly instructed that it be');
    expect(provenance).toContain('transformed as needed and used for this work');
    expect(provenance).toContain('AAC audio track was removed');
    expect(provenance).toContain('H.264 (`avc1`)');
    expect(provenance).toContain('one video track and no audio track');
    expect(provenance).toContain('10.034 seconds');
    expect(provenance).toContain('912,846');
  });
});
