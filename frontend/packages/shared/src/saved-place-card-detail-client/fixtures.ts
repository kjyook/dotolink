import {
  parseSavedPlaceCardDetailV2Response,
  type SavedPlaceCardDetailV2Response,
} from "../saved-place-card-query";
import {
  SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES,
  SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES,
} from "./policy";

export const SAVED_PLACE_CARD_DETAIL_FIXTURE_PROFILE = Object.freeze({
  viewportWidths: Object.freeze([320, 390, 480] as const),
  nativeTextScales: Object.freeze([1, 2] as const),
  webTextZoomPercents: Object.freeze([100, 200] as const),
  successBodyMaximumBytes: SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES,
  problemBodyMaximumBytes: SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES,
  sourceMaximum: 20,
  sourceContextMaximum: 20,
  sourceSummaryMaximumUtf8Bytes: 600,
  sourceKeywordsPerContextMaximum: 5,
  sourceKeywordMaximumUtf8Bytes: 64,
  sourceMentionedItemsMaximum: 8,
  sourceMentionedItemMaximumUtf8Bytes: 128,
  captionHoursMaximum: 4,
  captionHoursMaximumUtf8Bytes: 256,
  sharedPlaceClaimsMaximum: 60,
  sharedPlaceClaimsPerSourceMaximum: 3,
  sharedPlaceClaimMaximumUtf8Bytes: 256,
  heroKeywordMaximum: 5,
  enrichmentFactsMaximum: 20,
  signatureFactMaximum: 8,
  representativeMenuMaximum: 8,
  parkingFactMaximum: 1,
  priceFactMaximum: 3,
  citationsPerFactMaximum: 3,
  normalizedFactTextMaximumUtf8Bytes: 128,
  enrichmentCitationsMaximum: 32,
  citationUrlMaximumUtf8Bytes: 2_048,
  citationTitleMaximumUtf8Bytes: 256,
  summaryItemsMaximum: 15,
  factIdsPerSummaryItemMaximum: 3,
  citationsPerSummaryItemMaximum: 9,
  summaryItemTextMaximumUtf8Bytes: 512,
  enrichmentKeywordsMaximum: 45,
  enrichmentKeywordMaximumUtf8Bytes: 256,
  regularBusinessDays: 7,
  businessHoursExceptionsMaximum: 8,
  intervalsPerScheduleEntryMaximum: 3,
  effectiveKakaoCitationMaximum: 1,
  parserPermittedRawWhitespaceFields: Object.freeze([
    "place.name",
    "place.address.road",
    "place.address.lot",
    "sourceContexts[].summary",
    "sourceContexts[].keywords[]",
    "sourceContexts[].businessHours[].text",
  ] as const),
  normalizedOneLineFields: Object.freeze([
    "placeEnrichment.summaryItems[].text",
    "placeEnrichment.keywords[]",
    "SIGNATURE_FEATURE.value.label",
    "REPRESENTATIVE_MENU.value.name",
  ] as const),
});

export interface SavedPlaceCardDetailR26Fixture {
  readonly bodyJson: string;
  readonly bodyUtf8Bytes: number;
  readonly response: SavedPlaceCardDetailV2Response;
}

export interface SavedPlaceCardDetailR26FixtureSet {
  readonly maximumKakao: SavedPlaceCardDetailR26Fixture;
  readonly maximumCaption: SavedPlaceCardDetailR26Fixture;
}

const CARD_ID = "10000000-0000-4000-8000-000000000149";
const RESEARCHED_AT = "2026-09-01T00:00:00Z";
const PLACE_URL = "https://place.map.kakao.com/123";

const utf8Length = (value: string): number => {
  let length = 0;
  for (const character of value) {
    const codePoint = character.codePointAt(0) ?? 0;
    if (codePoint <= 0x7f) length += 1;
    else if (codePoint <= 0x7ff) length += 2;
    else if (codePoint <= 0xffff) length += 3;
    else length += 4;
  }
  return length;
};

const exactUtf8Text = (
  prefix: string,
  suffix: string,
  maximum: number,
): string => {
  const remaining = maximum - utf8Length(prefix) - utf8Length(suffix);
  if (remaining < 0) throw new RangeError("fixture text prefix exceeds its bound");
  return `${prefix}${"x".repeat(remaining)}${suffix}`;
};

const ordinal = (value: number, width = 2): string =>
  String(value).padStart(width, "0");

const uuid = (family: "3" | "4" | "5", value: number): string =>
  `${family}0000000-0000-4000-8000-${String(value).padStart(12, "0")}`;

const representativeSource = () => ({
  id: "20000000-0000-4000-8000-000000000149",
  platform: "INSTAGRAM",
  resolvedContentType: "POST",
  openUrl: "https://www.instagram.com/p/source-one/",
  preview: {
    url: "https://scontent.cdninstagram.com/preview.jpg",
    observedAt: "2026-01-02T02:04:05.123456Z",
    retentionClass: "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1",
  },
  linkedAt: "2026-01-02T03:04:05.123456Z",
  isRepresentative: true,
});

const sources = () => [
  representativeSource(),
  ...Array.from({ length: 19 }, (_, index) => ({
    id: uuid("3", index + 1),
    platform: "INSTAGRAM",
    resolvedContentType: "POST",
    openUrl: `https://www.instagram.com/p/source${ordinal(index + 1, 5)}/`,
    preview: null,
    linkedAt: `2025-12-${ordinal(19 - index)}T03:04:05.123456Z`,
    isRepresentative: false,
  })),
];

const sourceContexts = (items: ReturnType<typeof sources>) =>
  items.map((source, index) =>
    index === 0
      ? {
          sourceId: source.id,
          sourceContextId: "pc-1",
          status: "AVAILABLE",
          summary: exactUtf8Text("요약\r\n둘째\n셋째\r넷째\t  ", "-summary", 600),
          keywords: Array.from({ length: 5 }, (_, keywordIndex) =>
            exactUtf8Text(
              `키워드${keywordIndex + 1}\t  `,
              `-keyword-${keywordIndex + 1}`,
              64,
            ),
          ),
          mentionedItems: Array.from({ length: 8 }, (_, itemIndex) => ({
            type: ["MENU_ITEM", "PRODUCT", "SERVICE", "AMENITY", "OTHER"][
              itemIndex % 5
            ],
            text: exactUtf8Text(
              `mentioned-${itemIndex + 1}-`,
              `-${itemIndex + 1}`,
              128,
            ),
          })),
          businessHours: Array.from({ length: 4 }, (_, hoursIndex) => ({
            text: exactUtf8Text(
              `영업 ${hoursIndex + 1}\r\n\t  `,
              `-caption-${hoursIndex + 1}`,
              256,
            ),
            provenance: "CAPTION_MENTION",
          })),
        }
      : {
          sourceId: source.id,
          sourceContextId: `pc-${(index % 10) + 1}`,
          status: "AVAILABLE",
          summary: `source context ${ordinal(index)}`,
          keywords: [],
          mentionedItems: [],
          businessHours: [],
        },
  );

const sharedPlaceClaims = (
  contexts: ReturnType<typeof sourceContexts>,
) =>
  contexts.flatMap((context, contextIndex) =>
    (["ATMOSPHERE", "USE_CASE", "AMENITY"] as const).map(
      (attributeType, claimIndex) => ({
        sourceId: context.sourceId,
        attributeType,
        text: exactUtf8Text(
          `claim-${contextIndex + 1}-${claimIndex + 1}-`,
          `-${contextIndex + 1}-${claimIndex + 1}`,
          256,
        ),
      }),
    ),
  );

const generalCitationIds = Array.from({ length: 31 }, (_, index) =>
  uuid("5", index + 1),
);

const citations = () => [
  ...generalCitationIds.map((id, index) => ({
    id,
    sourceKind: "GENERAL_WEB_PAGE",
    retrievalMethod: "TAVILY_SEARCH",
    sourceUrl:
      index === 0
        ? exactUtf8Text("https://example.com/", "-max-url", 2_048)
        : `https://example.com/evidence-${ordinal(index + 1)}`,
    sourceTitle:
      index === 0
        ? exactUtf8Text("evidence-title-", "-max-title", 256)
        : `Evidence ${ordinal(index + 1)}`,
    publishedAt: null,
    observedAt: RESEARCHED_AT,
  })),
  {
    id: uuid("5", 32),
    sourceKind: "KAKAO_MAP_PLACE_PAGE",
    retrievalMethod: "TAVILY_EXTRACT",
    sourceUrl: PLACE_URL,
    sourceTitle: null,
    publishedAt: null,
    observedAt: RESEARCHED_AT,
  },
];

const facts = () => {
  const signatures = Array.from({ length: 8 }, (_, index) => ({
    id: uuid("4", index + 1),
    type: "SIGNATURE_FEATURE" as const,
    value: {
      label: exactUtf8Text(`signature-${index + 1}-  `, `-${index + 1}`, 128),
      predicate: (["SELLS", "OFFERS", "HAS"] as const)[index % 3],
    },
    citationIds: generalCitationIds.slice(index * 3, index * 3 + 3),
  }));
  const menus = Array.from({ length: 8 }, (_, index) => ({
    id: uuid("4", 101 + index),
    type: "REPRESENTATIVE_MENU" as const,
    value: {
      name: exactUtf8Text(`menu-${index + 1}-  `, `-${index + 1}`, 128),
    },
    citationIds: [generalCitationIds[24 + (index % 7)]],
  }));
  const parking = {
    id: uuid("4", 201),
    type: "PARKING" as const,
    value: { availability: "AVAILABLE" as const },
    citationIds: [generalCitationIds[25]],
  };
  const prices = Array.from({ length: 3 }, (_, index) => ({
    id: uuid("4", 301 + index),
    type: "PRICE_RANGE" as const,
    value: {
      currency: "KRW" as const,
      minimumKrw: (index + 1) * 1_000,
      maximumKrw: (index + 1) * 2_000,
      basis: (["ITEM", "PERSON", "UNKNOWN"] as const)[index],
      subject: exactUtf8Text(`price-${index + 1}-`, `-${index + 1}`, 128),
    },
    citationIds: [generalCitationIds[26 + index]],
  }));
  return [...signatures, ...menus, parking, ...prices];
};

type RawFact = ReturnType<typeof facts>[number];

const citationUnion = (selected: readonly RawFact[]): readonly string[] => {
  const referenced = new Set(selected.flatMap((fact) => fact.citationIds));
  return generalCitationIds.filter((id) => referenced.has(id));
};

const summaryItems = (allFacts: ReturnType<typeof facts>) => {
  const signatures = allFacts.filter(
    (fact) => fact.type === "SIGNATURE_FEATURE",
  );
  const menus = allFacts.filter((fact) => fact.type === "REPRESENTATIVE_MENU");
  const parking = allFacts.filter((fact) => fact.type === "PARKING");
  const prices = allFacts.filter((fact) => fact.type === "PRICE_RANGE");
  const groups = [
    ...[0, 3, 6].map((start) => ({
      topic: "SIGNATURE" as const,
      facts: signatures.slice(start, start + 3),
    })),
    ...menus.map((fact) => ({ topic: "MENU" as const, facts: [fact] })),
    ...parking.map((fact) => ({ topic: "PARKING" as const, facts: [fact] })),
    ...prices.map((fact) => ({ topic: "PRICE" as const, facts: [fact] })),
  ];
  return groups.map((group, index) => ({
    topic: group.topic,
    text: exactUtf8Text(`summary-${index + 1}-  `, `-${index + 1}`, 512),
    factIds: group.facts.map((fact) => fact.id),
    citationIds: citationUnion(group.facts),
  }));
};

const openIntervals = Object.freeze([
  Object.freeze({ start: "00:00", end: "04:00", endsNextDay: false }),
  Object.freeze({ start: "08:00", end: "12:00", endsNextDay: false }),
  Object.freeze({ start: "20:00", end: "02:00", endsNextDay: true }),
]);
const breakIntervals = Object.freeze([
  Object.freeze({ start: "01:00", end: "02:00", endsNextDay: false }),
  Object.freeze({ start: "09:00", end: "10:00", endsNextDay: false }),
  Object.freeze({ start: "23:00", end: "01:00", endsNextDay: true }),
]);

const businessHours = () => ({
  status: "AVAILABLE",
  value: {
    timeZone: "Asia/Seoul",
    days: [
      { day: "MON", status: "OPEN", openIntervals, breakIntervals },
      { day: "TUE", status: "CLOSED", openIntervals: [], breakIntervals: [] },
      { day: "WED", status: "OPEN_24_HOURS", openIntervals: [], breakIntervals: [] },
      { day: "THU", status: "NOT_STATED", openIntervals: [], breakIntervals: [] },
      { day: "FRI", status: "OPEN", openIntervals: [{ start: "23:00", end: "24:00", endsNextDay: false }], breakIntervals: [] },
      { day: "SAT", status: "OPEN_24_HOURS", openIntervals: [], breakIntervals: [] },
      { day: "SUN", status: "CLOSED", openIntervals: [], breakIntervals: [] },
    ],
    exceptions: [
      { kind: "PUBLIC_HOLIDAY", label: "공휴일", status: "CLOSED", openIntervals: [], breakIntervals: [] },
      { kind: "PUBLIC_HOLIDAY", label: "공휴일 2026-01-01", status: "OPEN_24_HOURS", openIntervals: [], breakIntervals: [] },
      { kind: "LUNAR_NEW_YEAR", label: "설날", status: "CLOSED", openIntervals: [], breakIntervals: [] },
      { kind: "LUNAR_NEW_YEAR", label: "설날 2026-02-16~2026-02-18", status: "OPEN", openIntervals: [{ start: "10:00", end: "18:00", endsNextDay: false }], breakIntervals: [] },
      { kind: "CHUSEOK", label: "추석", status: "CLOSED", openIntervals: [], breakIntervals: [] },
      { kind: "CHUSEOK", label: "추석 9월 1일~9월 3일", status: "OPEN_24_HOURS", openIntervals: [], breakIntervals: [] },
      { kind: "NTH_WEEKDAY", label: "매월 첫째 월요일", status: "CLOSED", openIntervals: [], breakIntervals: [] },
      { kind: "NTH_WEEKDAY", label: "매월 마지막 수요일 9999-12-31~9999-12-31", status: "CLOSED", openIntervals: [], breakIntervals: [] },
    ],
  },
  provenance: "KAKAO_MAP_PLACE_PAGE",
  observedAt: RESEARCHED_AT,
  citationIds: [uuid("5", 32)],
});

const enrichment = () => {
  const allFacts = facts();
  return {
    status: "READY",
    researchedAt: RESEARCHED_AT,
    facts: allFacts,
    citations: citations(),
    summaryItems: summaryItems(allFacts),
    keywords: Array.from({ length: 45 }, (_, index) =>
      exactUtf8Text(`enrichment-${index + 1}-  `, `-${index + 1}`, 256),
    ),
    businessHours: businessHours(),
  };
};

const rawFixture = (input: {
  readonly road: string | null;
  readonly lot: string | null;
  readonly placeEnrichment: ReturnType<typeof enrichment> | null;
}) => {
  const sourceItems = sources();
  const contexts = sourceContexts(sourceItems);
  return {
    schemaVersion: "pinpop-saved-place-card-detail.v2",
    card: {
      id: CARD_ID,
      relationship: "OWNED",
      storageState: "ACTIVE",
      savedAt: "2026-01-02T03:04:05.123456Z",
      lastSavedAt: "2026-01-03T03:04:05.123456Z",
      updatedAt: "2026-01-04T03:04:05.123456Z",
      revision: 2,
    },
    presentation: {
      displayTitle: "핀팝\r\n\t  최대 카페",
      shortDescription: null,
      sourcePlatform: "INSTAGRAM",
      categoryLabel: "카페",
      region: { status: "AVAILABLE", code: "SEOUL", label: "서울", reason: null },
      thumbnail: {
        kind: "SOURCE_PREVIEW",
        url: "https://scontent.cdninstagram.com/preview.jpg",
        clickUrl: "https://www.instagram.com/p/source-one/",
      },
    },
    representativeSource: sourceItems[0],
    sources: { items: sourceItems, truncated: false },
    place: {
      provider: "KAKAO",
      name: "핀팝\r\n\t  최대 카페",
      category: { name: "음식점 > 카페", groupCode: "CE7", groupName: "카페" },
      phone: "02-123-4567",
      address: { lot: input.lot, road: input.road },
      location: { longitude: "126.900000000000000", latitude: "37.500000000000000" },
      externalUrl: PLACE_URL,
      provenance: {
        observedAt: "2026-01-01T03:04:05.123456Z",
        snapshotRevision: 1,
        freshness: { status: "NOT_AVAILABLE", reason: "NOT_STORED" },
      },
    },
    contentAvailability: {
      originalDescription: "NOT_RETAINED",
      caption: "NOT_RETAINED",
      businessHours: "NOT_RETAINED",
      priceRange: "NOT_COLLECTED",
      eventDeadline: "NOT_COLLECTED",
    },
    facts: { status: "NOT_AVAILABLE", reason: "NOT_STORED" },
    summary: { status: "NOT_AVAILABLE", reason: "NOT_STORED" },
    capabilities: { status: "NOT_AVAILABLE", reason: "NOT_STORED" },
    sourceContexts: contexts,
    sharedPlaceClaims: sharedPlaceClaims(contexts),
    placeEnrichment: input.placeEnrichment,
  };
};

const strictFixture = (raw: unknown): SavedPlaceCardDetailR26Fixture => {
  const bodyJson = JSON.stringify(raw);
  const bodyUtf8Bytes = utf8Length(bodyJson);
  const response = parseSavedPlaceCardDetailV2Response(
    JSON.parse(bodyJson) as unknown,
  );
  return Object.freeze({ bodyJson, bodyUtf8Bytes, response });
};

export function createSavedPlaceCardDetailR26Fixtures(): SavedPlaceCardDetailR26FixtureSet {
  const unpadded = JSON.stringify(
    rawFixture({ road: null, lot: "", placeEnrichment: enrichment() }),
  );
  const padding =
    SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES - utf8Length(unpadded);
  if (padding < 0) {
    throw new RangeError("maximum fixture exceeds the detail success-body cap");
  }
  const maximumKakao = strictFixture(
    rawFixture({
      road: null,
      lot: "R".repeat(padding),
      placeEnrichment: enrichment(),
    }),
  );
  if (
    maximumKakao.bodyUtf8Bytes !==
    SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES
  ) {
    throw new RangeError("maximum fixture must exactly fill the success-body cap");
  }
  const maximumCaption = strictFixture(
    rawFixture({
      road: "도로\r\n둘째\n셋째\r넷째\t  끝",
      lot: "선택되면 안 되는 지번 주소",
      placeEnrichment: null,
    }),
  );
  return Object.freeze({ maximumKakao, maximumCaption });
}
