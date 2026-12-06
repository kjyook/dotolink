import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  buildSavedPlaceMapPreviewCollection,
  type SavedPlaceMapPreviewItem,
  type SavedPlaceMapPreviewLibraryCategory,
} from '@pinpop/shared/saved-place-map-preview';
import {
  createSavedPlaceOverlayData,
  createSavedPlaceLabelExpression,
  resolveSavedPlaceMapCategoryIcon,
} from './local-map-canvas';
import {
  SAVED_PLACE_CATEGORY_MARKERS,
  SAVED_PLACE_MARKER_ASSET,
  SAVED_PLACE_MARKER_ASSETS,
  resolveSavedPlaceCategoryMarker,
} from './saved-place-marker-asset';

const requireFromTest = createRequire(import.meta.url);
const maplibrePackagePath = requireFromTest.resolve('maplibre-gl/package.json');
const styleSpec = requireFromTest(
  requireFromTest.resolve('@maplibre/maplibre-gl-style-spec', {
    paths: [dirname(maplibrePackagePath)],
  }),
) as {
  latest: { layout_symbol: { 'text-field': unknown } };
  createExpression: (
    expression: unknown,
    specification: unknown,
  ) => {
    result: string;
    value: {
      evaluateWithoutErrorHandling: (
        globals: object,
        feature: object,
        featureState: object,
        canonical: undefined,
        availableImages: string[],
      ) => unknown;
    };
  };
};

const expected = [
  ['CAFE', 'sage-forest', 627, 1171],
  ['FOOD', 'sage-forest', 627, 1171],
  ['EXHIBITION', 'sage-forest', 627, 1171],
  ['POPUP', 'sage-forest', 627, 1171],
  ['OTHER', 'sage-forest', 627, 1171],
] as const;

function item(
  category: SavedPlaceMapPreviewLibraryCategory,
  index: number,
  latitude = '37.543000000000000',
): SavedPlaceMapPreviewItem {
  return {
    cardId: `00000000-0000-4000-8000-${index.toString().padStart(12, '0')}`,
    libraryCategory: category,
    displayName: category === 'CAFE' ? '동네 베이커리' : `저장 장소 ${index}`,
    displayCategoryLabel: category === 'CAFE' ? '베이커리' : category,
    displayKeywords: [],
    longitude: '127.047500000000000',
    latitude,
  };
}

describe('uniform Sage Forest marker artwork', () => {
  it.each(expected)(
    '%s uses the selected PNG and anchors its painted tip',
    (category, name, tipX, tipY) => {
      const { asset, offset } = SAVED_PLACE_CATEGORY_MARKERS[category];
      expect(asset.logicalId).toBe(`pinpop-saved-place-${name}`);
      expect(asset.url).toBe(`/map-markers/${name}.png`);
      const bytes = readFileSync(new URL(`../../../public${asset.url}`, import.meta.url));
      expect(createHash('sha256').update(bytes).digest('hex')).toBe(asset.sha256);
      expect(bytes.length).toBe(asset.encodedBytes);
      expect([bytes.readUInt32BE(16), bytes.readUInt32BE(20)]).toEqual([asset.width, asset.height]);
      for (const scale of [0.48, 0.62]) {
        expect(((tipX - asset.width / 2) / asset.pixelRatio + offset[0]) * scale).toBeCloseTo(0);
        expect(((tipY - asset.height) / asset.pixelRatio + offset[1]) * scale).toBeCloseTo(0);
      }
    },
  );

  it('loads one marker for every category and preserves category metadata and shared geometry', () => {
    expect(SAVED_PLACE_MARKER_ASSETS).toEqual([SAVED_PLACE_MARKER_ASSET]);
    const collection = buildSavedPlaceMapPreviewCollection([
      ...expected.map(([category], index) => item(category, index + 1)),
      item('CAFE', 6, '86.000000000000000'),
    ]);
    const before = JSON.stringify(collection.geoJson);
    const overlay = createSavedPlaceOverlayData(collection);
    expect(overlay).toEqual(collection.geoJson);
    expect(overlay.features.map(({ properties }) => Object.keys(properties))).toEqual(
      expected.map(() => ['cardId']),
    );
    expect(overlay.features.map(({ geometry }) => geometry)).toEqual(
      collection.geoJson.features.map(({ geometry }) => geometry),
    );
    expect(overlay.features.map(({ properties }) => properties.cardId)).toEqual(
      collection.mapPinCardIds,
    );
    expect(collection.accessibleListOnlyCardIds).toEqual([item('CAFE', 6).cardId]);
    expect(JSON.stringify(collection.geoJson)).toBe(before);
    expect(resolveSavedPlaceMapCategoryIcon(item('CAFE', 1))).toBe('CAFE');
    const labels = createSavedPlaceLabelExpression(collection);
    const serialized = JSON.stringify(labels);
    expect(serialized).toContain('동네 베이커리');
    expect(serialized).not.toContain(item('CAFE', 6).cardId);
    for (const [category] of expected)
      expect(serialized).toContain(`pinpop-saved-place-category-${category.toLowerCase()}`);
    expect(JSON.stringify(overlay)).not.toContain('동네 베이커리');
    expect(createSavedPlaceLabelExpression(null)).not.toEqual(labels);
  });

  it('uses the existing 27 marker for missing or unknown category metadata', () => {
    expect(resolveSavedPlaceCategoryMarker(undefined)).toBe(SAVED_PLACE_CATEGORY_MARKERS.OTHER);
    expect(resolveSavedPlaceCategoryMarker('__proto__')).toBe(SAVED_PLACE_CATEGORY_MARKERS.OTHER);
    const collection = buildSavedPlaceMapPreviewCollection([item('FOOD', 1)]);
    const missingPreview = { ...collection, previewByCardId: new Map() };
    expect(createSavedPlaceOverlayData(missingPreview)).toEqual(collection.geoJson);
    expect(JSON.stringify(createSavedPlaceLabelExpression(missingPreview))).not.toContain(
      '저장 장소 1',
    );
    expect(createSavedPlaceOverlayData(null).features).toEqual([]);
  });

  it.each(['cleared collection', 'missing preview'])(
    'evaluates a safe label for an old feature with a %s',
    (scenario) => {
      const preview = item('FOOD', 1);
      const collection = buildSavedPlaceMapPreviewCollection([preview]);
      const expression = styleSpec.createExpression(
        createSavedPlaceLabelExpression(
          scenario === 'cleared collection' ? null : { ...collection, previewByCardId: new Map() },
        ),
        styleSpec.latest.layout_symbol['text-field'],
      );
      expect(expression.result).toBe('success');
      expect(
        expression.value.evaluateWithoutErrorHandling(
          { zoom: 18 },
          { type: 1, properties: { cardId: preview.cardId } },
          {},
          undefined,
          ['pinpop-saved-place-category-other'],
        ),
      ).toMatchObject({
        sections: [
          { image: { name: 'pinpop-saved-place-category-other' } },
          { text: ' ' },
          { text: '' },
        ],
      });
    },
  );
});
