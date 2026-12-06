import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import {
  createDefaultMyHomeSelection,
  readMyHomeSelection,
  MY_HOME_CATALOG,
} from '@pinpop/shared/my-home-customization';
import {
  getMyHomeAssetLayer,
  getMyHomeAssetCacheKey,
  getMyHomeThumbnail,
  MY_HOME_ASSET_MANIFEST as manifest,
  resolveMyHomeScene,
} from './recipe';
import { MY_HOME_RELEASE } from './delivery-manifest';
import { squirrelGeometry } from '../squirrel-motion/geometry';
import {
  enumerateExpectedAvatars,
  type LaunchFixture,
} from '../../../../../../packages/shared/src/my-home-customization/fixtures/enumerate';
import bundleSource from './bundle-assets.ts?raw';
const json = (path: string) => JSON.parse(readFileSync(new URL(path, import.meta.url), 'utf8'));
const EXISTING_GEOMETRY_SHA256 = 'f90da286909d5bab9da58a71dbe85e913cc6498866d620c9794685785c545536';
const fixture = json(
  '../../../../../../packages/shared/src/my-home-customization/fixtures/launch-v4.json',
) as LaunchFixture;

describe('build-owned MyHome delivery recipes', () => {
  it('matches all independent 156 pairs to exact full textures and thirteen palette-independent geometries', () => {
    const keys = new Set<string>(),
      geometries = new Set<string>();
    for (const pair of enumerateExpectedAvatars(fixture)) {
      const selection = readMyHomeSelection({ ...createDefaultMyHomeSelection(), ...pair });
      const scene = resolveMyHomeScene(selection),
        avatar = scene.avatar[0];
      expect(avatar.asset.bodyId).toBe(selection.bodyId);
      expect(avatar.asset.outfitId).toBe(selection.outfitId);
      expect(avatar.asset.files.map((file) => [file.scale, file.width, file.height])).toEqual([
        [1, 512, 512],
        [2, 1024, 1024],
      ]);
      expect(scene.layerCount).toBe(2);
      expect(scene.room).toHaveLength(1);
      const geometry = squirrelGeometry(selection.outfitId);
      geometries.add(JSON.stringify(geometry));
      expect(geometry.tailCount).toBeLessThanOrEqual(24);
      expect(geometry.tail).toHaveLength(24);
      for (const scale of [1, 2] as const) keys.add(getMyHomeAssetCacheKey(avatar.id, scale));
    }
    expect(Object.keys(manifest.avatars)).toHaveLength(156);
    expect(keys.size).toBe(312);
    expect(geometries.size).toBe(13);
  });
  it('preserves all 48 historical avatar file hashes without importing historical furniture selections', () => {
    const cases = json('../../../../assets/my-home/review/cases.json') as {
      key: string;
      selection: { bodyId: string; outfitId: string | null };
      layers: { id: string; file: string }[];
    }[];
    const provenance = json('../../../../assets/my-home/provenance.json') as {
      files: { path: string; sha256: string }[];
    };
    const hashes = new Map(provenance.files.map((file) => [file.path, file.sha256]));
    expect(cases).toHaveLength(48);
    for (const old of cases) {
      const scene = resolveMyHomeScene(
        readMyHomeSelection({
          ...createDefaultMyHomeSelection(),
          bodyId: old.selection.bodyId,
          outfitId: old.selection.outfitId,
        }),
      );
      expect(scene.avatar[0].id).toBe(old.layers[0]!.id);
      expect(scene.avatar[0].asset.files[0]!.sha256).toBe(hashes.get(old.layers[0]!.file));
    }
  });
  it('ports the six authored v4 geometries exactly and preserves the seven existing ones', () => {
    const provenance = json('../../../../assets/my-home/delivery/my-home-v4-r1/provenance.json') as {
      geometry: { canvas: number; geometries: Record<string, Record<string, unknown>> };
    };
    expect(provenance.geometry.canvas).toBe(512);
    const authored = Object.entries(provenance.geometry.geometries);
    expect(authored.map(([slug]) => `outfit.${slug}`)).toEqual(
      MY_HOME_CATALOG.filter((item) => item.category === 'OUTFIT').slice(6).map((item) => item.id),
    );
    for (const [slug, value] of authored) {
      const actual = squirrelGeometry(`outfit.${slug}` as never);
      for (const key of ['leftEye', 'rightEye', 'cream', 'pivot', 'headBottom', 'tail'])
        expect(actual[key as keyof typeof actual]).toEqual(value[key]);
      expect(actual.tailCount).toBe(24);
      expect(actual.tail).toHaveLength(24);
    }
    // sha256 of the seven pre-v4 geometries exactly as shipped in squirrel-motion-v2.
    const existing = [null, 'outfit.moonlight-pajamas', 'outfit.honey-bear', 'outfit.cloud-bunny',
      'outfit.clover-frog', 'outfit.forest-mushroom', 'outfit.butter-chick'].map((id) => squirrelGeometry(id as never));
    expect(createHash('sha256').update(new TextEncoder().encode(JSON.stringify(existing))).digest('hex')).toBe(EXISTING_GEOMETRY_SHA256);
    expect(MY_HOME_RELEASE.geometryVersion).toBe('squirrel-motion-v3');
  });
  it('contains no library Metro requires, furniture, old theme layers or remote origins', () => {
    expect([...bundleSource.matchAll(/require\(['"]([^'"\n]+)['"]\)/g)]).toHaveLength(0);
    expect(Object.keys(manifest.layers)).toHaveLength(195);
    expect(Object.keys(manifest.layers).some((id) => id.startsWith('furniture.'))).toBe(false);
    expect(Object.keys(manifest.layers).some((id) => /^theme\.[^.]+$/.test(id))).toBe(false);
    for (const id of ['__proto__', 'furniture.bed', 'https://outside.invalid/a.webp', 'theme.cozy'])
      expect(() => getMyHomeAssetLayer(id)).toThrow();
  });
  it('matches 29 active item thumbnails and keeps the metadata immutable', () => {
    expect(Object.keys(manifest.items).sort()).toEqual(
      MY_HOME_CATALOG.map((item) => item.id).sort(),
    );
    for (const item of MY_HOME_CATALOG)
      expect(getMyHomeAssetLayer(getMyHomeThumbnail(item.id)).space).toBe('thumbnail');
    expect(Object.isFrozen(manifest.avatars)).toBe(true);
    expect(Object.isFrozen(manifest.layers)).toBe(true);
    for (const id of fixture.retiredItemIds) {
      expect(() =>
        resolveMyHomeScene({ ...createDefaultMyHomeSelection(), outfitId: id } as never),
      ).toThrow();
      expect(() => getMyHomeAssetLayer(`${id}.thumbnail`)).toThrow();
    }
  });
  it('binds public cache identity to release/hash/density/geometry and fails on unknown density/pairs', () => {
    const selection = createDefaultMyHomeSelection(),
      layer = resolveMyHomeScene(selection).avatar[0];
    for (const scale of [1, 2] as const) {
      const key = getMyHomeAssetCacheKey(layer.id, scale);
      expect(key).toContain(MY_HOME_RELEASE.releaseId);
      expect(key).toContain(MY_HOME_RELEASE.manifestSha256);
      expect(key).toContain(MY_HOME_RELEASE.geometryVersion);
      expect(key).toContain(`${layer.id}@${scale}:`);
      expect(key).not.toMatch(/account|owner|token|https?:/);
    }
    expect(() => getMyHomeAssetCacheKey(getMyHomeThumbnail('body.acorn'), 2)).toThrow();
    expect(() =>
      resolveMyHomeScene({ ...selection, outfitId: 'outfit.future' } as never),
    ).toThrow();
  });
  it('resolves one actual theme hero/preview plus avatar, preserves anchor, and rejects every non-null furniture slot', () => {
    for (const themeId of fixture.themes) {
      const selection = readMyHomeSelection({
        ...createDefaultMyHomeSelection(),
        home: { ...createDefaultMyHomeSelection().home, themeId },
      });
      const preview = resolveMyHomeScene(selection),
        hero = resolveMyHomeScene(selection, true);
      expect(preview.room.map((layer) => layer.id)).toEqual([`${themeId}.preview`]);
      expect([preview.room[0]!.asset.width, preview.room[0]!.asset.height]).toEqual([1448, 1086]);
      expect([hero.room[0]!.asset.width, hero.room[0]!.asset.height]).toEqual([863, 1823]);
      expect(preview.avatarRect).toEqual([468, 425, 245, 245]);
      for (const slot of ['resting', 'lighting', 'greenery', 'shelf', 'floor'])
        expect(() =>
          resolveMyHomeScene({
            ...selection,
            home: {
              ...selection.home,
              slots: { ...selection.home.slots, [slot]: 'furniture.bed' },
            },
          } as never),
        ).toThrow();
    }
  });
});
