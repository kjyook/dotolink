import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { createSavedPlacePreviewStyle } from './saved-place-preview-style';
import { createProviderPlaceLabelLayers } from './provider-place-labels';
import glyphs from './saved-place-preview-glyphs.json';

describe('saved-place zero-provider label preview', () => {
  it('keeps real label recipes and only supplies inline data plus a fixed loopback font endpoint', () => {
    const style = createSavedPlacePreviewStyle();
    expect(style.glyphs).toBe('http://127.0.0.1:8083/glyphs/{fontstack}/{range}.pbf');
    expect(style).not.toHaveProperty('sprite');
    const sources = Object.keys(style.sources);
    expect(sources).toEqual(
      expect.arrayContaining([
        'poi_food',
        'poi_shopping',
        'poi_public',
        'poi_healthcare',
        'poi_education',
        'road_label',
      ]),
    );
    for (const source of Object.values(style.sources)) {
      expect(source.type).toBe('geojson');
      expect(typeof source.data).toBe('object');
      expect(source).not.toHaveProperty('url');
      expect(source).not.toHaveProperty('tiles');
    }
    for (const original of createProviderPlaceLabelLayers('preview', sources)) {
      const { 'source-layer': source, ...recipe } = original;
      expect(style.layers.find((layer) => layer.id === recipe.id)).toEqual({ ...recipe, source });
    }
  });
  it('uses a reproducible subset of the existing local font covering every synthetic label', () => {
    const font = readFileSync(new URL('../../../assets/fonts/KakaoOTFBold.otf', import.meta.url));
    expect(createHash('sha256').update(font).digest('hex')).toBe(glyphs.sha256);
    expect(glyphs.dataUrl).toMatch(/^data:application\/x-protobuf;base64,/);
    const style = createSavedPlacePreviewStyle();
    const labels = Object.values(style.sources).flatMap((source) =>
      (source.data as { features: { properties: { 'name:ko': string } }[] }).features.map(
        (item) => item.properties['name:ko'],
      ),
    );
    for (const character of labels.join('') + '느린오후초록카페동네전시주말팝업0123456789') {
      expect(glyphs.characters).toContain(character);
    }
  });
});
