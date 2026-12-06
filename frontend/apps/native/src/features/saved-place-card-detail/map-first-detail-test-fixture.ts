import { createSavedPlaceCardDetailR26Fixtures } from '@pinpop/shared/saved-place-card-detail-client';
import { parseSavedPlaceCardDetailV5Response, parseSavedPlaceCardDetailDescriptionProjection } from '@pinpop/shared/saved-place-card-query';
import { readFileSync } from 'node:fs';

export function descriptionFlowDetailTestFixture(failed: boolean) {
  if (process.env.PINPOP_DESCRIPTION_FLOW_INTEGRATION === '1') {
    const wire = JSON.parse(readFileSync(new URL(`../../../../../../backend/build/description-flow/${failed ? 'optional-failure' : 'success'}.json`, import.meta.url), 'utf8'));
    const response = parseSavedPlaceCardDetailDescriptionProjection(wire, 2);
    if (response.schemaVersion !== 'pinpop-saved-place-card-detail.v2') throw new Error('expected actual V2 owner GET');
    return response;
  }
  const fixture = mapFirstDetailTestFixture();
  return { ...fixture, mapFirstDescriptionProjection: true as const, mapFirstEnrichment: { ...fixture.mapFirstEnrichment,
    description: failed ? null : { text: '혼자 편하게 방문하기 좋은 카페예요.', citationIds: [fixture.mapFirstEnrichment.citations[0]!.id] },
  } };
}

export function mapFirstDetailTestFixture() {
  const citationId = '00000000-0000-0000-0000-000000000001';
  const fields = [
    ['MENU', '합성 메뉴'],
    ['PRICE', '합성 메뉴 19,000원'],
    ['PARKING', '자체 주차장 없음·인근 유료주차장 이용 가능'],
    ['BUSINESS_HOURS', '월요일 11:00~20:30'],
  ] as const;
  return {
    ...createSavedPlaceCardDetailR26Fixtures().maximumKakao.response,
    mapFirstEnrichment: {
      status: 'READY' as const,
      researchedAt: '2026-10-05T01:00:00Z',
      facts: fields.map(([field, value], i) => ({
        id: `00000000-0000-0000-0000-00000000001${i}`,
        field,
        value,
        citationIds: [citationId],
      })),
      citations: [
        {
          id: citationId,
          sourceKind: 'KAKAO_MAP_PLACE_PAGE' as const,
          retrievalMethod: 'TAVILY_EXTRACT' as const,
          sourceUrl: 'https://place.map.kakao.com/123',
          sourceTitle: null,
          publishedAt: null,
          observedAt: '2026-10-05T01:00:00Z',
        },
      ],
      keywords: ['혼밥', '조용한 분위기', '친절한 서비스', '추가 키워드'].map((text) => ({
        text,
        citationIds: [citationId],
      })),
      conflicts: [
        {
          field: 'PARKING' as const,
          alternatives: [
            { value: '주차 불가', citationIds: [citationId] },
            { value: '인근 유료주차 가능', citationIds: [citationId] },
          ],
          selectedValue: null,
          selectionReason: 'UNRESOLVED' as const,
        },
      ],
      warnings: [{ code: 'CONFLICT' as const, field: 'PARKING' as const }],
    },
  };
}

export function mapOnlyDetailTestFixture(mixed = false) {
  const detail = JSON.parse(createSavedPlaceCardDetailR26Fixtures().maximumKakao.bodyJson);
  const sns = detail.representativeSource;
  const source = {
    ...sns,
    platform: 'KAKAO_MAP',
    resolvedContentType: 'PLACE',
    openUrl: 'https://place.map.kakao.com/123',
    preview: null,
  };
  detail.schemaVersion = 'pinpop-saved-place-card-detail-map-aware.v1';
  detail.representativeSource = source;
  detail.sources = {
    items: [
      source,
      ...(mixed
        ? [{ ...sns, id: '70000000-0000-4000-8000-000000000149', isRepresentative: false }]
        : []),
    ],
    truncated: false,
  };
  detail.presentation.sourcePlatform = 'KAKAO_MAP';
  detail.presentation.thumbnail = null;
  detail.sourceContexts = [];
  detail.sharedPlaceClaims = [];
  return parseSavedPlaceCardDetailV5Response({
    schemaVersion: 'pinpop-saved-place-card-detail.v5',
    origin: 'KAKAO_VERIFIED',
    detail,
    sourceInformation: null,
    mapFirstEnrichment: null,
  });
}
