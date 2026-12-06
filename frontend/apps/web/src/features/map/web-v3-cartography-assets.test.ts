import { createHash } from 'node:crypto';
import { readdirSync, readFileSync } from 'node:fs';

import {
  MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE,
  PINPOP_V3_CARTOGRAPHY_MANIFEST,
} from '@pinpop/shared';
import { describe, expect, it } from 'vitest';

import {
  WEB_USER_APPROVED_CARTOGRAPHY_ASSET_BASE_PATH,
  WEB_USER_APPROVED_OVERLAY_ASSET_BASE_PATH,
  WEB_V3_CARTOGRAPHY_ASSET_REGISTRY,
  findWebV3CartographyAsset,
  selectWebV3CartographyAssets,
} from './web-v3-cartography-assets';

const WEB_CARTOGRAPHY_DIRECTORY = new URL(
  '../../../public/pinpop-cartography/v3/',
  import.meta.url,
);
const WEB_OVERLAY_DIRECTORY = new URL('../../../public/map-theme/', import.meta.url);
const SHARED_ASSET_DIRECTORY = new URL(
  '../../../../../packages/shared/src/map/user-approved-theme-assets/v2/',
  import.meta.url,
);

function sha256(bytes: Buffer): string {
  return createHash('sha256').update(bytes).digest('hex');
}

describe('Web final user-approved asset registry', () => {
  it('derives all seven active entries and same-origin paths from the Shared candidate', () => {
    expect(WEB_V3_CARTOGRAPHY_ASSET_REGISTRY).toHaveLength(7);
    expect(WEB_V3_CARTOGRAPHY_ASSET_REGISTRY.map((entry) => entry.logicalId)).toEqual(
      MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.map((asset) => asset.logicalId),
    );

    for (const entry of WEB_V3_CARTOGRAPHY_ASSET_REGISTRY) {
      const asset = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets.find(
        (candidate) => candidate.logicalId === entry.logicalId,
      );
      expect(asset).toBeDefined();
      expect(entry.url).not.toContain('://');
      expect(entry.url).toBe(
        `${entry.role === 'favorite-marker' ? WEB_USER_APPROVED_OVERLAY_ASSET_BASE_PATH : WEB_USER_APPROVED_CARTOGRAPHY_ASSET_BASE_PATH}${entry.filename}`,
      );
    }
  });

  it('keeps final assets byte-identical while retaining unregistered legacy bytes for Native parity', () => {
    const cartography = WEB_V3_CARTOGRAPHY_ASSET_REGISTRY.filter(
      (entry) => entry.role !== 'favorite-marker',
    );
    const favorite = WEB_V3_CARTOGRAPHY_ASSET_REGISTRY.find(
      (entry) => entry.role === 'favorite-marker',
    )!;

    const finalFilenames = cartography.map((entry) => entry.filename);
    const legacyFilenames = PINPOP_V3_CARTOGRAPHY_MANIFEST.assets.map((entry) => entry.filename);

    expect(readdirSync(WEB_CARTOGRAPHY_DIRECTORY).sort()).toEqual(
      [...finalFilenames, ...legacyFilenames].sort(),
    );
    const legacyFilenameSet = new Set<string>(legacyFilenames);
    expect(finalFilenames.some((filename) => legacyFilenameSet.has(filename))).toBe(false);
    expect(readdirSync(WEB_OVERLAY_DIRECTORY).sort()).toEqual(
      ['default-placeholder.png', favorite.filename].sort(),
    );

    for (const entry of WEB_V3_CARTOGRAPHY_ASSET_REGISTRY) {
      const directory =
        entry.role === 'favorite-marker' ? WEB_OVERLAY_DIRECTORY : WEB_CARTOGRAPHY_DIRECTORY;
      const webBytes = readFileSync(new URL(entry.filename, directory));
      const sharedBytes = readFileSync(new URL(entry.filename, SHARED_ASSET_DIRECTORY));

      expect(webBytes.equals(sharedBytes)).toBe(true);
      expect(webBytes.byteLength).toBe(entry.encodedBytes);
      expect(sha256(webBytes)).toBe(entry.sha256);
      expect(webBytes.subarray(1, 4).toString('ascii')).toBe('PNG');
      expect(webBytes.readUInt32BE(16)).toBe(entry.width);
      expect(webBytes.readUInt32BE(20)).toBe(entry.height);
      expect(entry.encodedBytes).toBeLessThanOrEqual(1_048_576);
    }

    const placeholder = readFileSync(new URL('default-placeholder.png', WEB_OVERLAY_DIRECTORY));
    const favoriteBytes = readFileSync(new URL(favorite.filename, WEB_OVERLAY_DIRECTORY));
    expect(placeholder.equals(favoriteBytes)).toBe(true);
  });

  it('resolves only distinct manifest-identical entries and fails closed on drift', () => {
    const [first, second] = MENTOR_DEMO_USER_APPROVED_THEME_CANDIDATE.assets;
    if (first === undefined || second === undefined) throw new Error('Missing approved assets.');

    expect(selectWebV3CartographyAssets([first, second])).toEqual({
      kind: 'resolved',
      entries: [
        findWebV3CartographyAsset(first.logicalId),
        findWebV3CartographyAsset(second.logicalId),
      ],
    });
    expect(selectWebV3CartographyAssets([first, first])).toEqual({ kind: 'rejected' });
    expect(selectWebV3CartographyAssets([{ ...first, sha256: '0'.repeat(64) }])).toEqual({
      kind: 'rejected',
    });
    expect(selectWebV3CartographyAssets([{ ...first, logicalId: 'unknown-asset' }])).toEqual({
      kind: 'rejected',
    });
  });
});
