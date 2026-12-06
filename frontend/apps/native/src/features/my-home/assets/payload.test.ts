import { readFileSync, readdirSync, statSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import manifest from '../../../../assets/my-home/delivery/my-home-v3-r1/manifest.json';
import release from '../../../../assets/my-home/delivery/my-home-v3-r1/release.json';
import v4 from '../../../../assets/my-home/delivery/my-home-v4-r1/manifest.json';
import v4Provenance from '../../../../assets/my-home/delivery/my-home-v4-r1/provenance.json';
import { MY_HOME_DELIVERY_COUNT, MY_HOME_RELEASE, readDeliveryManifest } from './delivery-manifest';
import artSource from '../home-art.ts?raw';
import bundleSource from './bundle-assets.ts?raw';
const root = new URL('../../../../../../../', import.meta.url);
const rooms = new URL('../../../../assets/my-page-ui/', import.meta.url);
const themeFiles = new Set([
  'cottage.webp',
  'cottage-preview.webp',
  'greenhouse.webp',
  'greenhouse-preview.webp',
  'moonroom.webp',
  'moonroom-preview.webp',
  'cozy-attic.webp',
  'cozy-attic-preview.webp',
  'rainy-bookroom.webp',
  'rainy-bookroom-preview.webp',
]);
const sha = (bytes: Uint8Array) => createHash('sha256').update(bytes).digest('hex');

const delivery = new URL('../../../../assets/my-home/delivery/', import.meta.url);
const NEW_OUTFITS = ['peach-mochi', 'baby-dinosaur', 'honey-bee', 'strawberry-mochi', 'baby-penguin', 'lavender-lamb'];

describe('MyHome v4-r1 runtime manifest, pin and provenance', () => {
  it('pins the canonical manifest bytes and links all 351 records to exact source bytes within every limit', () => {
    const bytes = readFileSync(new URL('my-home-v4-r1/manifest.json', delivery));
    expect(sha(bytes)).toBe(MY_HOME_RELEASE.manifestSha256);
    expect(v4Provenance.manifestSha256).toBe(MY_HOME_RELEASE.manifestSha256);
    expect(bytes.length).toBeLessThanOrEqual(256 * 1024);
    expect(readDeliveryManifest(new Uint8Array(bytes)).assets).toHaveLength(351);
    expect(MY_HOME_DELIVERY_COUNT).toBe(351);
    expect(v4).toMatchObject({ schemaVersion: 'pinpop-my-home-assets.v1', catalogVersion: 'my-home-v4',
      releaseId: 'my-home-v4-r1', geometryVersion: 'squirrel-motion-v3' });
    const sources = [...v4Provenance.images, ...v4Provenance.reused];
    expect(v4Provenance.images).toHaveLength(150);
    expect(v4Provenance.reused).toHaveLength(201);
    expect(new Set(sources.map((source) => `${source.id}@${source.scale}`)).size).toBe(351);
    let total = 0, added = 0;
    for (const record of v4.assets) {
      const source = sources.find((item) => item.id === record.id && item.scale === record.scale)!;
      const file = readFileSync(new URL(source.file, root));
      expect(file.length).toBe(record.bytes);
      expect(sha(file)).toBe(record.sha256);
      expect(record.key).toBe(`objects/${record.sha256}/${record.id}${record.scale === 2 ? '@2x' : ''}.webp`);
      expect(record.mime).toBe('image/webp');
      expect(String.fromCharCode(...file.subarray(0, 4), ...file.subarray(8, 12))).toBe('RIFFWEBP');
      expect(record.bytes).toBeLessThanOrEqual(8 * 1024 * 1024);
      total += record.bytes;
      if (v4Provenance.images.includes(source as never)) {
        added += record.bytes;
        expect(source.file).toMatch(/^frontend\/apps\/native\/assets\/my-home\/delivery\/my-home-v4-r1\/images\/(runtime|thumbnails)\//);
      } else {
        // Every reused record is byte-identical to the existing v3-r1 record.
        expect(manifest.assets.find((old) => old.id === record.id && old.scale === record.scale)).toEqual(record);
      }
    }
    expect(total).toBe(41_818_914);
    expect(added).toBe(11_194_014);
    expect(40 * 1024 * 1024 - total).toBe(124_126);
    expect(v4.assets.filter((record) => record.id.startsWith('avatar.'))).toHaveLength(312);
    expect(v4.assets.filter((record) => record.id.endsWith('.thumbnail'))).toHaveLength(29);
    expect(v4.assets.filter((record) => /^theme\.[^.]+\.(hero|preview)$/.test(record.id))).toHaveLength(10);
  });
  it('adds exactly the 150 recovered Q92 inputs with their recorded identities and preserves v2/v3 bytes', () => {
    expect(v4Provenance.source.sha256).toBe('f1fe56ee02fce79ce7a2243588f7d1e3fa3e67f54ab6988c658f3f73416776b9');
    expect(v4Provenance.originalDelivery.sha256).toBe('de9a37f29c392ac9bdcbee32df85c7bbe4f428c25829191ff243cc8658d7a436');
    expect(v4Provenance.reports).toEqual({
      'asset-bindings.json': 'd47ca504247daf5a1bc9d91fb6fb07a53fd9b572090cbbf888f0ac7e721e504d',
      'geometry.json': '86f3f17fd96620232e6d92a2e13a1acb28a97c6ba4b01ee4862baedb0125223c',
    });
    const expected = new Set<string>();
    for (const outfit of NEW_OUTFITS) {
      expected.add(`outfit.${outfit}.thumbnail@1`);
      for (const body of ['acorn', 'chestnut', 'milk-cream', 'black-sesame', 'cookie-patches', 'honey-butter',
        'strawberry-milk', 'mint-choco', 'blueberry', 'matcha-forest', 'autumn-maple', 'starry-night'])
        for (const scale of [1, 2]) expected.add(`avatar.${body}.${outfit}@${scale}`);
    }
    expect(new Set(v4Provenance.images.map((image) => `${image.id}@${image.scale}`))).toEqual(expected);
    for (const image of v4Provenance.images) {
      const name = image.file.split('/').at(-1)!;
      expect(name).toBe(image.id.endsWith('.thumbnail') ? `${image.id.replace(/\.thumbnail$/, '')}.webp`
        : `${image.id}${image.scale === 2 ? '@2x' : ''}.webp`);
      expect(name).not.toMatch(/\.d[12]\./);
      expect([image.width, image.height]).toEqual(image.id.endsWith('.thumbnail') ? [128, 128] : [512 * image.scale, 512 * image.scale]);
    }
    expect(v4Provenance.reusedRelease).toEqual({ releaseId: 'my-home-v3-r1', manifestSha256:
      '76eb18b843d9752b7aa5a4162e0f000339a043e2b43daaeb91ac3ec90493afc6', imageBytes: 30_624_900, imageCount: 201 });
    expect(sha(readFileSync(new URL('my-home-v3-r1/manifest.json', delivery)))).toBe(v4Provenance.reusedRelease.manifestSha256);
    expect(sha(readFileSync(new URL('my-home-v2-r1/manifest.json', delivery)))).toBe(
      '49f24180a51b6bf6df8b70abcb2790e22cf4667baa4b631146b34881e4cc4d7b');
    for (const source of v4Provenance.reused) expect(release.sources).toContainEqual(source);
  });
});

describe('MyHome delivered and bundled payload budgets', () => {
  it('checks all 201 actual release bytes and limits delivery to 40MiB with no excluded input', () => {
    expect(release.sources).toHaveLength(201);
    expect(manifest.assets).toHaveLength(201);
    let total = 0;
    for (const source of release.sources) {
      const record = manifest.assets.find(
        (record) => record.id === source.id && record.scale === source.scale,
      )!;
      const bytes = readFileSync(new URL(source.file, root));
      total += bytes.length;
      expect(bytes.length).toBe(record.bytes);
      expect(sha(bytes)).toBe(record.sha256);
      expect(bytes.length).toBeLessThanOrEqual(8 * 1024 * 1024);
      expect(Math.max(record.width, record.height)).toBeLessThanOrEqual(2048);
      expect(source.file).not.toContain('/authoring/');
      expect(source.id).not.toMatch(/furniture/);
    }
    expect(total).toBeLessThanOrEqual(40 * 1024 * 1024);
  });
  it('keeps fixed UI and branded avatar density variants under 3MiB without a library bundle', () => {
    let bytes = 0;
    for (const file of readdirSync(rooms).filter(
      (file) => /\.(webp|png|svg)$/.test(file) && !themeFiles.has(file),
    ))
      bytes += statSync(new URL(file, rooms)).size;
    for (const file of readdirSync(new URL('.', import.meta.url)).filter((file) =>
      /\.(png|svg)$/.test(file),
    ))
      bytes += statSync(new URL(file, import.meta.url)).size;
    // Existing fixed course/entry branding uses the original acorn drawing, independently of wardrobe selection.
    for (const file of ['avatar.acorn.none.webp', 'avatar.acorn.none@2x.webp'])
      bytes += statSync(
        new URL(`../../../../assets/my-home/runtime/${file}`, import.meta.url),
      ).size;
    expect(bytes).toBeLessThanOrEqual(3 * 1024 * 1024);
    expect(bundleSource).not.toContain('require(');
    expect(artSource).not.toContain('require(');
  });
  it('preserves original theme bytes and validates the five replacement image pairs', () => {
    const provenance = JSON.parse(
      readFileSync(new URL('raster-provenance.json', rooms), 'utf8'),
    ) as { files: { file: string; bytes: number; sha256: string; size: number[] }[] };
    for (const file of provenance.files) {
      const bytes = readFileSync(new URL(file.file, rooms));
      expect(bytes.length).toBe(file.bytes);
      expect(sha(bytes)).toBe(file.sha256);
    }
    for (const file of themeFiles) {
      const source = release.sources.find((source) => source.file.endsWith(`/images/themes/${file}`))!;
      const record = manifest.assets.find((record) => record.id === source.id)!;
      expect([record.width, record.height]).toEqual(
        file.endsWith('-preview.webp') ? [1448, 1086] : [863, 1823],
      );
    }
  });
});
