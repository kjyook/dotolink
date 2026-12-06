import { MAPTILER_BASEMAP_DEFINITION } from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import logoDataUrl from '../../../assets/map-provider/maptiler-logo.png?inline';
import attributionSource from './provider-attribution.tsx?raw';

const { logo } = MAPTILER_BASEMAP_DEFINITION.attribution;

function decodeDataUrl(dataUrl: string): Uint8Array<ArrayBuffer> {
  const binary = atob(dataUrl.slice(dataUrl.indexOf(',') + 1));
  const bytes = new Uint8Array(new ArrayBuffer(binary.length));

  for (let index = 0; index < binary.length; index += 1) {
    bytes[index] = binary.charCodeAt(index);
  }

  return bytes;
}

async function sha256Hex(bytes: Uint8Array<ArrayBuffer>): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', bytes);

  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, '0')).join('');
}

/** PNG IHDR stores width and height as big-endian uint32 at offsets 16 and 20. */
function readPngDimensions(bytes: Uint8Array<ArrayBuffer>): {
  readonly width: number;
  readonly height: number;
} {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

  return {
    width: view.getUint32(16, false),
    height: view.getUint32(20, false),
  };
}

const logoBytes = decodeDataUrl(logoDataUrl);

describe('MapTiler official logo asset (R15 / AC7)', () => {
  it('is byte-identical to the pinned Press room source', async () => {
    expect(await sha256Hex(logoBytes)).toBe(logo.assetSha256);
    expect(logo.assetSource).toBe('https://media.maptiler.com/old/mediakit/logo/maptiler-logo.png');
  });

  it('is an unmodified PNG at the declared 812x212 aspect ratio', () => {
    expect([...logoBytes.subarray(0, 8)]).toEqual([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    expect(readPngDimensions(logoBytes)).toEqual({
      width: logo.pixelWidth,
      height: logo.pixelHeight,
    });
    expect(logo.pixelWidth / logo.pixelHeight).toBeCloseTo(812 / 212, 10);
  });

  it('is bundled locally so the renderer never fetches the logo at runtime', () => {
    expect(attributionSource).toContain("from '../../../assets/map-provider/maptiler-logo.png'");
    expect(attributionSource).not.toContain('media.maptiler.com');
    expect(attributionSource).not.toMatch(/\bfetch\s*\(/);
  });

  it('renders the logo at the pinned aspect ratio', () => {
    // The rendered box is derived from the pinned pixel dimensions rather than
    // hard-coded, so the official logo can never be squashed.
    expect(attributionSource).toContain(
      '(LOGO_HEIGHT * attribution.logo.pixelWidth) / attribution.logo.pixelHeight',
    );
    expect(attributionSource).toContain('resizeMode="contain"');
  });
});
