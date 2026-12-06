import { readFileSync, statSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

const assetUrl = (name: string) => new URL(`./assets/social-background/${name}`, import.meta.url);

function ascii(contents: Uint8Array, start: number, length: number) {
  return String.fromCharCode(...contents.subarray(start, start + length));
}

function findAscii(contents: Uint8Array, needle: string) {
  for (let offset = 0; offset <= contents.length - needle.length; offset += 1) {
    if (ascii(contents, offset, needle.length) === needle) {
      return offset;
    }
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
  return {
    height: uint32(contents, 20),
    width: uint32(contents, 16),
  };
}

function videoMetadata(contents: Uint8Array) {
  const movieHeader = findAscii(contents, 'mvhd');
  const videoSampleEntry = findAscii(contents, 'avc1');
  expect(movieHeader).toBeGreaterThan(0);
  expect(videoSampleEntry).toBeGreaterThan(0);
  expect(contents[movieHeader + 4]).toBe(0);

  const timescale = uint32(contents, movieHeader + 16);
  const duration = uint32(contents, movieHeader + 20) / timescale;
  const width = uint16(contents, videoSampleEntry + 28);
  const height = uint16(contents, videoSampleEntry + 30);

  return { duration, height, width };
}

describe('share tutorial social-background fixture assets', () => {
  it('keeps the image and required poster within the approved dimensions and byte limits', () => {
    const image = readFileSync(assetUrl('fixture-image.png'));
    const poster = readFileSync(assetUrl('fixture-video-poster.png'));

    expect(pngDimensions(image)).toEqual({ height: 640, width: 360 });
    expect(pngDimensions(poster)).toEqual({ height: 640, width: 360 });
    expect(statSync(assetUrl('fixture-image.png')).size).toBe(178_922);
    expect(statSync(assetUrl('fixture-image.png')).size).toBeLessThanOrEqual(6 * 1024 * 1024);
    expect(statSync(assetUrl('fixture-video-poster.png')).size).toBe(175_733);
    expect(statSync(assetUrl('fixture-video-poster.png')).size).toBeLessThanOrEqual(
      2 * 1024 * 1024,
    );
  });

  it('keeps the video H.264, portrait, short, small, and free of audio tracks', () => {
    const video = readFileSync(assetUrl('fixture-video.mp4'));

    expect(videoMetadata(video)).toEqual({ duration: 3, height: 640, width: 360 });
    expect(findAscii(video, 'vide')).toBeGreaterThan(0);
    expect(findAscii(video, 'avc1')).toBeGreaterThan(0);
    expect(findAscii(video, 'soun')).toBe(-1);
    expect(findAscii(video, 'mp4a')).toBe(-1);
    expect(statSync(assetUrl('fixture-video.mp4')).size).toBe(127_558);
    expect(statSync(assetUrl('fixture-video.mp4')).size).toBeLessThanOrEqual(12 * 1024 * 1024);
  });

  it('records repository-owned provenance and the audited limits', () => {
    const provenance = readFileSync(assetUrl('ASSET_PROVENANCE.md'), 'utf8');

    expect(provenance).toContain('no third-party visual, audio, font, user content');
    expect(provenance).toContain('H.264 (`avc1`)');
    expect(provenance).toContain('no audio track');
    expect(provenance).toContain('image ≤ 6 MiB');
    expect(provenance).toContain('poster ≤');
    expect(provenance).toContain('video ≤ 15 seconds');
  });
});
