import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { projectSavedPlaceCardDetailPresentation } from '../saved-place-card-detail-client/presentation';
import { parseSavedPlaceCardDetailDescriptionProjection } from './v6';
import { parseSavedPlaceCardDetailProjection } from './v4';

const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const id = (n: number) => `00000000-0000-0000-0000-${String(n).padStart(12, '0')}`;
const legacy = (): any => JSON.parse(readFileSync(new URL('./fixtures/detail-v2-ready.json', import.meta.url), { encoding: 'utf8' }));
const base = (): any => ({ status: 'READY', researchedAt: '2026-10-05T01:00:00Z',
  facts: ['MENU', 'PRICE', 'PARKING', 'BUSINESS_HOURS'].map((field, i) => ({ id: id(10 + i), field,
    value: ['합성 메뉴', '합성 메뉴 19,000원', '주차 불가', '월요일 11:00~20:30'][i], citationIds: [id(1)] })),
  citations: [{ id: id(1), sourceKind: 'KAKAO_MAP_PLACE_PAGE', retrievalMethod: 'TAVILY_EXTRACT',
    sourceUrl: 'https://place.map.kakao.com/123', sourceTitle: null, publishedAt: null, observedAt: '2026-10-05T01:00:00Z' }],
  keywords: [{ text: '혼밥', citationIds: [id(1)] }], conflicts: [], warnings: [] });
const wire = (): any => ({ schemaVersion: 'pinpop-saved-place-card-detail.v6', detail: legacy(),
  mapFirstEnrichment: { ...base(), description: { text: '혼자 편하게 식사하기 좋은 곳이에요.', citationIds: [id(1)] } } });
const options = { currentEpochMs: Date.parse('2026-10-05T02:00:00Z') };

describe('natural description v6 projection', () => {
  it('uses only the new nullable paragraph and preserves grid, source and keywords', () => {
    const value = wire();
    const parsed = parseSavedPlaceCardDetailDescriptionProjection(value, 2);
    const view = projectSavedPlaceCardDetailPresentation(parsed, options);
    expect(view.naturalDescription).toBe(value.mapFirstEnrichment.description.text);
    expect(view.webInformation).toMatchObject({ kind: 'ABSENT', units: [], body: null });
    expect(view.hero.keywords).toEqual(['혼밥']);
    expect(view.infoGrid.find(c => c.id === 'PARKING')?.value).toBe('주차 불가');
    expect(view.sourceInformation).toHaveLength(projectSavedPlaceCardDetailPresentation(legacy(), options).sourceInformation.length);
    value.mapFirstEnrichment.description = null;
    const absent = projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailDescriptionProjection(value, 2), options);
    expect(absent.naturalDescription).toBeNull();
    expect(absent.webInformation).toMatchObject({ kind: 'ABSENT', units: [], body: null });
    value.mapFirstEnrichment = null;
    expect(projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailDescriptionProjection(value, 2), options).naturalDescription).toBeNull();
  });

  it('isolates malformed description only, including malformed unicode and unknown citations', () => {
    for (const description of [{ text: '', citationIds: [id(1)] }, { text: '\ud800', citationIds: [id(1)] },
      { text: 'a'.repeat(201), citationIds: [id(1)] }, { text: '가', citationIds: [id(1)] },
      { text: '설명', citationIds: [] }, { text: '설명', citationIds: [id(99)] },
      { text: '설명', citationIds: [id(1), id(1)] }, { text: '설명', citationIds: [id(1)], extra: true }]) {
      const value = wire(); value.mapFirstEnrichment.description = description;
      const parsed = parseSavedPlaceCardDetailDescriptionProjection(value, 2);
      expect(parsed.mapFirstEnrichment).toEqual({ ...base(), description: null });
    }
    const value = wire(); value.mapFirstEnrichment.facts[0].citationIds = [id(99)];
    expect(() => parseSavedPlaceCardDetailDescriptionProjection(value, 2)).toThrow();
  });

  it('validates the duplicated v5 base before optional description, including order and null agreement', () => {
    const value = wire();
    value.detail = { schemaVersion: 'pinpop-saved-place-card-detail.v5', origin: 'KAKAO_VERIFIED',
      detail: legacy(), sourceInformation: null, mapFirstEnrichment: base() };
    value.detail.detail.schemaVersion = 'pinpop-saved-place-card-detail-map-aware.v1';
    expect(parseSavedPlaceCardDetailDescriptionProjection(value, 5).mapFirstEnrichment?.description?.text).toContain('식사');
    for (const mutate of [(v: any) => v.detail.mapFirstEnrichment.facts.reverse(),
      (v: any) => v.detail.mapFirstEnrichment.facts[0].value = '다른 메뉴',
      (v: any) => v.detail.mapFirstEnrichment.keywords = [],
      (v: any) => v.detail.mapFirstEnrichment = null, (v: any) => v.mapFirstEnrichment = null]) {
      const mismatch = clone(value); mutate(mismatch);
      if (mismatch.mapFirstEnrichment) mismatch.mapFirstEnrichment.description = { text: '', citationIds: [] };
      expect(() => parseSavedPlaceCardDetailDescriptionProjection(mismatch, 5)).toThrow();
    }
    value.detail.mapFirstEnrichment = null; value.mapFirstEnrichment = null;
    expect(parseSavedPlaceCardDetailDescriptionProjection(value, 5).mapFirstEnrichment).toBeNull();
  });

  it('accepts each same legacy response only at its expected path', () => {
    const old = legacy();
    expect(parseSavedPlaceCardDetailDescriptionProjection(old, 2)).toEqual(old);
    const v4 = { schemaVersion: 'pinpop-saved-place-card-detail.v4', detail: old, mapFirstEnrichment: base() };
    expect(parseSavedPlaceCardDetailDescriptionProjection(v4, 2)).toEqual(parseSavedPlaceCardDetailProjection(v4, 2));
    expect(() => parseSavedPlaceCardDetailDescriptionProjection(wire(), 3)).toThrow();
    const v3 = { schemaVersion: 'pinpop-saved-place-card-detail.v3', origin: 'KAKAO_VERIFIED', detail: old, sourceInformation: null };
    expect(parseSavedPlaceCardDetailDescriptionProjection(v3, 3).schemaVersion).toBe(v3.schemaVersion);
    const v6 = wire(); v6.detail = v3;
    expect(parseSavedPlaceCardDetailDescriptionProjection(v6, 3).mapFirstDescriptionProjection).toBe(true);
  });

  it('keeps wrapper/nested caps and leaves markup-shaped model output as a literal string', () => {
    const value = wire(); value.mapFirstEnrichment.description.text = '<b>혼밥</b> **특징** https://example.org';
    expect(projectSavedPlaceCardDetailPresentation(parseSavedPlaceCardDetailDescriptionProjection(value, 2), options).naturalDescription)
      .toBe(value.mapFirstEnrichment.description.text);
    expect(() => parseSavedPlaceCardDetailDescriptionProjection(value, 2, 2097153)).toThrow();
    const preview = 'https://scontent.cdninstagram.com/' + 'x'.repeat(130000);
    value.detail.sources.items[0].preview.url = preview; value.detail.representativeSource.preview.url = preview;
    value.detail.presentation.thumbnail.url = preview;
    expect(() => parseSavedPlaceCardDetailDescriptionProjection(value, 2)).toThrow();
  });
});
