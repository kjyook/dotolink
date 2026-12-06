import {
  EXTRACTION_ACCESS_POLICY_VERSION,
  PLACE_RESOLUTION_PROCESSING_POLICY,
  PLACE_RESOLUTION_REGION_POLICY_VERSION,
  PLACE_RESOLUTION_SCHEMA_VERSION,
  PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION,
  PLACE_RESOLUTION_V3_PROCESSING_POLICY,
  PLACE_RESOLUTION_V3_SCHEMA_VERSION,
  PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
  codePointLength,
  lowestOccurrenceStart,
  parsePlaceCandidateResolutionResponse,
  parsePlaceCandidateResolutionResponseV3,
  type PlaceCandidateResolutionResponse,
  type PlaceCandidateResolutionResponseV3,
  type SourcePresentationV3,
} from '@pinpop/shared';

export const NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS = [
  'ready',
  'partial',
  'no-places',
  'failed',
] as const;

export type NativePlaceResolutionDevFixtureId =
  (typeof NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS)[number];

const NORMALIZED_URL = 'https://www.instagram.com/p/PinPopNative123/';
const COLLECTED_AT = '2026-08-16T00:00:00.000Z';
const SOURCE_PREVIEW_URL = 'https://scontent.fbcdn.net/v/pinpop/native.jpg?fixture=1';
const DEV_SAVE_PROOF = 'ppsp1.dev.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA';
const EMPTY_REJECTION_COUNTS = {
  regionAddressConflict: 0,
  regionMismatch: 0,
  regionUnverifiable: 0,
  malformedDocument: 0,
  duplicateProviderId: 0,
  invalidPlaceUrl: 0,
};

function evidence(caption: string, quote: string) {
  const startCodePoint = lowestOccurrenceStart(caption, quote);
  if (startCodePoint === null) {
    throw new Error('Synthetic place fixture evidence must occur in its caption.');
  }
  return {
    channel: 'CAPTION',
    quote,
    startCodePoint,
    endCodePoint: startCodePoint + codePointLength(quote),
  } as const;
}

function presentField(caption: string, value: string) {
  return { value, evidence: evidence(caption, value), warningCodes: [] } as const;
}

function emptyField() {
  return { value: null, evidence: null, warningCodes: [] } as const;
}

function document(
  caption: string,
  previewImageUrl: string | null,
  profileVersion:
    | typeof PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION
    | typeof PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
) {
  return {
    sourceUrl: NORMALIZED_URL,
    shortcode: 'PinPopNative123',
    resolvedContentType: 'POST',
    caption: {
      text: caption,
      status: 'COLLECTED',
      omittedReason: null,
      byteLength: new TextEncoder().encode(caption).byteLength,
    },
    coverage: {
      overall: 'PARTIAL',
      channels: {
        caption: { status: 'COLLECTED', omittedReason: null },
        body: { status: 'OMITTED', omittedReason: 'NOT_REQUESTED_BY_SCOPE' },
        visibleText: { status: 'OMITTED', omittedReason: 'NOT_REQUESTED_BY_SCOPE' },
      },
    },
    provenance: {
      method: 'APIFY_ACTOR',
      actorId: 'apify/instagram-scraper',
      configuredBuild: '3.1.24',
      returnedBuild: '3.1.24',
      profileVersion,
      collectedAt: COLLECTED_AT,
    },
    previewImageUrl,
  } as const;
}

function candidate(placeIndex: number, rank: number, name: string) {
  const providerPlaceId = `${placeIndex}${rank}01`;
  return {
    candidateId: `kc-${placeIndex}-${rank}`,
    provider: 'KAKAO',
    providerPlaceId,
    placeName: name,
    categoryName: '카페',
    categoryGroupCode: 'CE7',
    categoryGroupName: '카페',
    phone: null,
    addressName: `서울특별시 테스트구 ${placeIndex}`,
    roadAddressName: `서울특별시 테스트로 ${placeIndex}`,
    longitude: 126.9 + placeIndex / 100 + rank / 1000,
    latitude: 37.5 + placeIndex / 100 + rank / 1000,
    placeUrl: `https://place.map.kakao.com/${providerPlaceId}`,
    providerRank: rank,
    regionMatch: 'NOT_CONSTRAINED',
  } as const;
}

function lookup(
  status: 'SINGLE_CANDIDATE' | 'AMBIGUOUS' | 'NO_CANDIDATE' | 'FAILED',
  index: number,
) {
  const candidates =
    status === 'SINGLE_CANDIDATE'
      ? [candidate(index, 1, `테스트 단일 후보 ${index}`)]
      : status === 'AMBIGUOUS'
        ? [
            candidate(index, 1, `테스트 복수 후보 ${index}-1`),
            candidate(index, 2, `테스트 복수 후보 ${index}-2`),
          ]
        : [];
  const reasonCode =
    status === 'NO_CANDIDATE'
      ? 'KAKAO_ZERO_RESULTS'
      : status === 'FAILED'
        ? 'KAKAO_UPSTREAM_UNAVAILABLE'
        : null;
  return {
    status,
    reasonCode,
    warningCodes: [],
    retryable: status === 'FAILED',
    observedCount: candidates.length,
    retainedCount: candidates.length,
    rejectedCount: 0,
    regionPolicyVersion: PLACE_RESOLUTION_REGION_POLICY_VERSION,
    rejectionReasonCounts: EMPTY_REJECTION_COUNTS,
    requiresSelection: candidates.length > 0,
    candidates,
  } as const;
}

function place(
  caption: string,
  index: number,
  name: string,
  status: 'SINGLE_CANDIDATE' | 'AMBIGUOUS' | 'NO_CANDIDATE' | 'FAILED',
) {
  return {
    placeContextId: `pc-${index}`,
    placeName: presentField(caption, name),
    branchHint: emptyField(),
    regionHint: emptyField(),
    addressHint: emptyField(),
    contextHint: emptyField(),
    effectiveRegion: null,
    regionStatus: 'MISSING',
    lookup: lookup(status, index),
  } as const;
}

function resolvedFixture(id: 'ready' | 'partial' | 'no-places') {
  const definitions =
    id === 'ready'
      ? [
          ['성수 테스트 카페', 'SINGLE_CANDIDATE'],
          ['홍대 테스트 식당', 'AMBIGUOUS'],
        ]
      : id === 'partial'
        ? [
            ['연남 테스트 카페', 'SINGLE_CANDIDATE'],
            ['마포 테스트 서점', 'FAILED'],
          ]
        : [['잠실 테스트 공간', 'NO_CANDIDATE']];
  const caption = definitions.map(([name]) => name).join('\n');
  const places = definitions.map(([name, status], index) =>
    place(
      caption,
      index + 1,
      name as string,
      status as 'SINGLE_CANDIDATE' | 'AMBIGUOUS' | 'NO_CANDIDATE' | 'FAILED',
    ),
  );
  const hasCandidates = places.some((entry) => entry.lookup.candidates.length > 0);
  const hasFailedLookup = places.some((entry) => entry.lookup.status === 'FAILED');
  const sourcePresentation: SourcePresentationV3 =
    id === 'ready'
      ? {
          status: 'AVAILABLE',
          title: '성수와 홍대에서 찾은 테스트 장소',
          tags: [
            { type: 'THEME', text: '조용한 공간' },
            { type: 'REGION', text: '성수 · 홍대' },
          ],
        }
      : id === 'partial'
        ? {
            status: 'AVAILABLE',
            title: '연남과 마포의 테스트 장소',
            tags: [],
          }
        : {
            status: 'AVAILABLE',
            title: null,
            tags: [{ type: 'CATEGORY', text: '테스트 공간' }],
          };

  return {
    schemaVersion: PLACE_RESOLUTION_V3_SCHEMA_VERSION,
    requestId: `native-dev-${id}`,
    processingPolicy: PLACE_RESOLUTION_V3_PROCESSING_POLICY,
    input: {
      platform: 'INSTAGRAM',
      normalizedUrl: NORMALIZED_URL,
      inputRouteKind: 'POST',
    },
    access: {
      decision: 'PUBLIC_URL_TRANSIENT_PREVIEW',
      policyVersion: EXTRACTION_ACCESS_POLICY_VERSION,
    },
    document: document(
      caption,
      id === 'ready' ? SOURCE_PREVIEW_URL : null,
      PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
    ),
    acquisition: { status: 'SUCCEEDED', reasonCode: null, retryable: false, warningCodes: [] },
    cleanup: { status: 'SUCCEEDED', reasonCode: null, retryable: false, warningCodes: [] },
    contextExtraction: {
      status: 'SUCCEEDED',
      reasonCode: null,
      retryable: false,
      warningCodes: [],
      origin: 'GEMINI_CURRENT_REQUEST',
    },
    collectionContext: {
      regionText: emptyField(),
      declaredPlaceCount: emptyField(),
      multiPlaceIntent: emptyField(),
    },
    sourcePresentation,
    places,
    saveProof: hasCandidates ? DEV_SAVE_PROOF : null,
    status: id === 'ready' ? 'READY' : id === 'partial' ? 'PARTIAL' : 'NO_CANDIDATE',
    reasonCode:
      id === 'ready' ? null : id === 'partial' ? 'MIXED_PLACE_RESULTS' : 'NO_MATCHING_CANDIDATE',
    warningCodes: [
      ...(hasCandidates ? ['SOME_CANDIDATES_UNVERIFIED'] : []),
      ...(hasFailedLookup ? ['SOME_LOOKUPS_FAILED'] : []),
    ],
    retryable: hasFailedLookup,
  };
}

function failedFixture() {
  return {
    schemaVersion: PLACE_RESOLUTION_V3_SCHEMA_VERSION,
    requestId: 'native-dev-failed',
    processingPolicy: PLACE_RESOLUTION_V3_PROCESSING_POLICY,
    input: {
      platform: 'INSTAGRAM',
      normalizedUrl: NORMALIZED_URL,
      inputRouteKind: 'POST',
    },
    access: {
      decision: 'NOT_EVALUATED',
      policyVersion: EXTRACTION_ACCESS_POLICY_VERSION,
    },
    document: null,
    acquisition: {
      status: 'NOT_STARTED',
      reasonCode: null,
      retryable: false,
      warningCodes: [],
    },
    cleanup: {
      status: 'NOT_APPLICABLE',
      reasonCode: null,
      retryable: false,
      warningCodes: [],
    },
    contextExtraction: {
      status: 'DISABLED',
      reasonCode: 'SOURCE_CONTEXT_CACHE_DISABLED',
      retryable: false,
      warningCodes: [],
      origin: 'NONE',
    },
    collectionContext: null,
    sourcePresentation: null,
    places: [],
    saveProof: null,
    status: 'DISABLED',
    reasonCode: 'FEATURE_DISABLED',
    warningCodes: [],
    retryable: false,
  };
}

function legacyResolvedFixture(id: 'ready' | 'partial' | 'no-places') {
  const definitions =
    id === 'ready'
      ? [
          ['성수 테스트 카페', 'SINGLE_CANDIDATE'],
          ['홍대 테스트 식당', 'AMBIGUOUS'],
        ]
      : id === 'partial'
        ? [
            ['연남 테스트 카페', 'SINGLE_CANDIDATE'],
            ['마포 테스트 서점', 'FAILED'],
          ]
        : [['잠실 테스트 공간', 'NO_CANDIDATE']];
  const caption = definitions.map(([name]) => name).join('\n');
  const places = definitions.map(([name, status], index) =>
    place(
      caption,
      index + 1,
      name as string,
      status as 'SINGLE_CANDIDATE' | 'AMBIGUOUS' | 'NO_CANDIDATE' | 'FAILED',
    ),
  );
  const hasCandidates = places.some((entry) => entry.lookup.candidates.length > 0);
  const hasFailedLookup = places.some((entry) => entry.lookup.status === 'FAILED');

  return {
    schemaVersion: PLACE_RESOLUTION_SCHEMA_VERSION,
    requestId: `native-dev-${id}`,
    processingPolicy: PLACE_RESOLUTION_PROCESSING_POLICY,
    input: {
      platform: 'INSTAGRAM',
      normalizedUrl: NORMALIZED_URL,
      inputRouteKind: 'POST',
    },
    access: {
      decision: 'PUBLIC_URL_TRANSIENT_PREVIEW',
      policyVersion: EXTRACTION_ACCESS_POLICY_VERSION,
    },
    document: document(
      caption,
      id === 'ready' ? SOURCE_PREVIEW_URL : null,
      PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION,
    ),
    acquisition: { status: 'SUCCEEDED', reasonCode: null, retryable: false, warningCodes: [] },
    cleanup: { status: 'SUCCEEDED', reasonCode: null, retryable: false, warningCodes: [] },
    contextExtraction: {
      status: 'SUCCEEDED',
      reasonCode: null,
      retryable: false,
      warningCodes: [],
    },
    collectionContext: {
      regionText: emptyField(),
      declaredPlaceCount: emptyField(),
      multiPlaceIntent: emptyField(),
    },
    places,
    saveProof: hasCandidates ? DEV_SAVE_PROOF : null,
    status: id === 'ready' ? 'READY' : id === 'partial' ? 'PARTIAL' : 'NO_CANDIDATE',
    reasonCode:
      id === 'ready' ? null : id === 'partial' ? 'MIXED_PLACE_RESULTS' : 'NO_MATCHING_CANDIDATE',
    warningCodes: [
      ...(hasCandidates ? ['SOME_CANDIDATES_UNVERIFIED'] : []),
      ...(hasFailedLookup ? ['SOME_LOOKUPS_FAILED'] : []),
    ],
    retryable: hasFailedLookup,
  };
}

function legacyFailedFixture() {
  return {
    schemaVersion: PLACE_RESOLUTION_SCHEMA_VERSION,
    requestId: 'native-dev-failed',
    processingPolicy: PLACE_RESOLUTION_PROCESSING_POLICY,
    input: {
      platform: 'INSTAGRAM',
      normalizedUrl: NORMALIZED_URL,
      inputRouteKind: 'POST',
    },
    access: {
      decision: 'NOT_EVALUATED',
      policyVersion: EXTRACTION_ACCESS_POLICY_VERSION,
    },
    document: null,
    acquisition: {
      status: 'NOT_STARTED',
      reasonCode: null,
      retryable: false,
      warningCodes: [],
    },
    cleanup: {
      status: 'NOT_APPLICABLE',
      reasonCode: null,
      retryable: false,
      warningCodes: [],
    },
    contextExtraction: {
      status: 'NOT_STARTED',
      reasonCode: null,
      retryable: false,
      warningCodes: [],
    },
    collectionContext: null,
    places: [],
    saveProof: null,
    status: 'DISABLED',
    reasonCode: 'FEATURE_DISABLED',
    warningCodes: [],
    retryable: false,
  };
}

export function isNativePlaceResolutionDevFixtureEnabled(
  isDevelopment = typeof __DEV__ !== 'undefined' && __DEV__,
): boolean {
  return isDevelopment;
}

export function createNativePlaceResolutionDevFixture(
  id: NativePlaceResolutionDevFixtureId,
  isDevelopment = typeof __DEV__ !== 'undefined' && __DEV__,
): PlaceCandidateResolutionResponse {
  if (!isNativePlaceResolutionDevFixtureEnabled(isDevelopment)) {
    throw new Error('Place resolution development fixtures are disabled in production.');
  }
  return parsePlaceCandidateResolutionResponse(
    id === 'failed' ? legacyFailedFixture() : legacyResolvedFixture(id),
  );
}

export function createNativePlaceResolutionDevFixtureV3(
  id: NativePlaceResolutionDevFixtureId,
  isDevelopment = typeof __DEV__ !== 'undefined' && __DEV__,
): PlaceCandidateResolutionResponseV3 {
  if (!isNativePlaceResolutionDevFixtureEnabled(isDevelopment)) {
    throw new Error('Place resolution development fixtures are disabled in production.');
  }
  return parsePlaceCandidateResolutionResponseV3(
    id === 'failed' ? failedFixture() : resolvedFixture(id),
  );
}
