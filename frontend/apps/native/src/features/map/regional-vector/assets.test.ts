import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import {
  REGIONAL_IMAGE_MANIFEST as manifest,
  createRegionalImages,
  validateImageManifest,
} from './assets';
import { REGIONAL_BUDGET } from './model';
describe('regional material bundle', () => {
  it('contains four small bounded real PNGs with pinned digests and alpha tree', () => {
    expect(validateImageManifest(manifest)).toBe(true);
    let bitmap = 0,
      encoded = 0;
    for (const e of manifest.entries) {
      const raw = readFileSync(
        new URL(`../../../../assets/regional-vector/${e.file}`, import.meta.url),
      );
      expect(new DataView(raw.buffer, raw.byteOffset, raw.byteLength).getUint32(16)).toBe(e.width);
      expect(new DataView(raw.buffer, raw.byteOffset, raw.byteLength).getUint32(20)).toBe(e.height);
      expect(createHash('sha256').update(raw).digest('hex')).toBe(e.sha256);
      expect(raw.length).toBe(e.encodedBytes);
      if (e.role === 'tree') expect(raw[25]).toBe(6);
      bitmap += e.width * e.height * 4;
      encoded += raw.length;
    }
    expect(bitmap).toBeLessThanOrEqual(REGIONAL_BUDGET.bitmapBytes);
    expect(encoded).toBeLessThanOrEqual(REGIONAL_BUDGET.imageBytes);
  });
  it('rejects missing/duplicated/oversized metadata and collision or resolve failures', () => {
    for (const entries of [
      [],
      [...manifest.entries, manifest.entries[0]],
      manifest.entries.map((e) => ({ ...e, width: 513 })),
      manifest.entries.map((e) => ({ ...e, pixelRatio: 0 })),
    ])
      expect(validateImageManifest({ ...manifest, entries })).toBe(false);
    const resolve = () => ({ uri: 'file:///bundled-only.png', width: 256, height: 256 });
    expect(Object.keys(createRegionalImages(resolve, [])!)).toHaveLength(4);
    expect(createRegionalImages(resolve, [manifest.entries[0]!.id])).toBeNull();
    expect(
      createRegionalImages(() => {
        throw Error('decode');
      }, []),
    ).toBeNull();
    expect(createRegionalImages(() => ({ uri: '', width: 256, height: 256 }), [])).toBeNull();
  });
});
