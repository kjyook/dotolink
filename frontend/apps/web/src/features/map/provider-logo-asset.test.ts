import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';

import { MAPTILER_BASEMAP_DEFINITION } from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

const { logo } = MAPTILER_BASEMAP_DEFINITION.attribution;

const logoBytes = readFileSync(
  new URL('../../../public/map-provider/maptiler-logo.png', import.meta.url),
);

/** PNG IHDR stores width and height as big-endian uint32 at offsets 16 and 20. */
function readPngDimensions(bytes: Buffer): { readonly width: number; readonly height: number } {
  return {
    width: bytes.readUInt32BE(16),
    height: bytes.readUInt32BE(20),
  };
}

describe('MapTiler official logo asset', () => {
  it('is byte-identical to the pinned Press room source', () => {
    expect(createHash('sha256').update(logoBytes).digest('hex')).toBe(logo.assetSha256);
    expect(logo.assetSource).toBe(
      'https://media.maptiler.com/old/mediakit/logo/maptiler-logo.png',
    );
  });

  it('is an unmodified PNG at the declared 812x212 aspect ratio', () => {
    expect(logoBytes.subarray(0, 8)).toEqual(
      Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    );
    expect(readPngDimensions(logoBytes)).toEqual({
      width: logo.pixelWidth,
      height: logo.pixelHeight,
    });
    expect(logo.pixelWidth / logo.pixelHeight).toBeCloseTo(812 / 212, 10);
  });

  it('is tracked locally so the renderer never fetches the logo at runtime', () => {
    const attributionSource = readFileSync(
      new URL('./provider-attribution.tsx', import.meta.url),
      'utf8',
    );

    expect(attributionSource).toContain("'/map-provider/maptiler-logo.png'");
    expect(attributionSource).not.toContain('media.maptiler.com');
    expect(attributionSource).not.toMatch(/\bfetch\s*\(/);
  });
});
