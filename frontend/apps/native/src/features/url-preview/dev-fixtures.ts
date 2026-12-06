import {
  EXTRACTION_ACCESS_POLICY_VERSION,
  EXTRACTION_PREVIEW_SCHEMA_VERSION,
  EXTRACTION_PROCESSING_POLICY,
  codePointLength,
  lowestOccurrenceStart,
  parseExtractionPreviewResponse,
  type ExtractionPreviewResponse,
  type PlaceCandidate,
  type PlaceCandidateField,
  type PreviewCaption,
  type PreviewDocument,
  type StageOutcome,
} from '@pinpop/shared';

export const NATIVE_DEV_FIXTURE_IDS = [
  'ready-one',
  'ready-five',
  'ready-ten',
  'source-disabled',
  'cleanup-failed',
  'extraction-timeout',
  'no-candidate',
  'caption-missing',
] as const;

export type NativeDevFixtureId = (typeof NATIVE_DEV_FIXTURE_IDS)[number];

const NORMALIZED_URL = 'https://www.instagram.com/reel/PinPop123/';
const COLLECTED_AT = '2026-07-27T00:00:00.000Z';

function outcome<Status extends string>(
  status: Status,
  reasonCode: string | null = null,
  retryable = false,
  warningCodes: readonly string[] = [],
): StageOutcome<Status> {
  return { status, reasonCode, retryable, warningCodes };
}

function candidateField(caption: string, value: string | null): PlaceCandidateField {
  if (value === null) {
    return { value: null, evidence: null, warningCodes: [] };
  }

  const startCodePoint = lowestOccurrenceStart(caption, value);
  if (startCodePoint === null) {
    throw new Error('Synthetic fixture value must occur in its caption.');
  }

  return {
    value,
    evidence: {
      channel: 'CAPTION',
      quote: value,
      startCodePoint,
      endCodePoint: startCodePoint + codePointLength(value),
    },
    warningCodes: [],
  };
}

function collectedCaption(text: string): PreviewCaption {
  return {
    text,
    status: 'COLLECTED',
    omittedReason: null,
    byteLength: new TextEncoder().encode(text).byteLength,
  };
}

function document(caption: PreviewCaption): PreviewDocument {
  return {
    sourceUrl: NORMALIZED_URL,
    shortcode: 'PinPop123',
    resolvedContentType: 'REEL',
    caption,
    coverage: {
      overall: caption.status === 'OMITTED' ? 'UNKNOWN' : 'PARTIAL',
      channels: {
        caption: {
          status: caption.status,
          omittedReason: caption.omittedReason,
        },
        body: {
          status: 'OMITTED',
          omittedReason: 'NOT_REQUESTED_BY_SCOPE',
        },
        visibleText: {
          status: 'OMITTED',
          omittedReason: 'NOT_REQUESTED_BY_SCOPE',
        },
      },
    },
    provenance: {
      method: 'APIFY_ACTOR',
      actorId: 'apify/instagram-scraper',
      configuredBuild: '1.2.345',
      returnedBuild: '1.2.345',
      profileVersion: 'apify-instagram-caption-v1',
      collectedAt: COLLECTED_AT,
    },
  };
}

function baseResponse(overrides: Partial<ExtractionPreviewResponse>): ExtractionPreviewResponse {
  return parseExtractionPreviewResponse({
    schemaVersion: EXTRACTION_PREVIEW_SCHEMA_VERSION,
    requestId: 'fixture-request',
    processingPolicy: EXTRACTION_PROCESSING_POLICY,
    input: {
      platform: 'INSTAGRAM',
      normalizedUrl: NORMALIZED_URL,
      inputRouteKind: 'REEL',
    },
    access: {
      decision: 'NOT_EVALUATED',
      policyVersion: EXTRACTION_ACCESS_POLICY_VERSION,
    },
    document: null,
    acquisition: outcome('DISABLED', 'PROVIDER_DISABLED'),
    cleanup: outcome('NOT_APPLICABLE'),
    extraction: outcome('NOT_STARTED'),
    places: [],
    warningCodes: [],
    retryable: false,
    ...overrides,
  });
}

function readyResponse(count: number): ExtractionPreviewResponse {
  const caption = Array.from(
    { length: count },
    (_, index) =>
      `장소 ${index + 1} · 서울 테스트로 ${index + 1} · ${index + 1}번째 장소 설명입니다.`,
  ).join('\n');
  const places: PlaceCandidate[] = Array.from({ length: count }, (_, index) => ({
    candidateId: `p-${index + 1}`,
    placeName: candidateField(caption, `장소 ${index + 1}`),
    address: candidateField(caption, `서울 테스트로 ${index + 1}`),
    businessHours: candidateField(caption, null),
    description: candidateField(caption, `${index + 1}번째 장소 설명입니다.`),
  }));
  const limitReached = count === 10;

  return baseResponse({
    access: {
      decision: 'PUBLIC_URL_TRANSIENT_PREVIEW',
      policyVersion: EXTRACTION_ACCESS_POLICY_VERSION,
    },
    document: document(collectedCaption(caption)),
    acquisition: outcome('SUCCEEDED'),
    cleanup: outcome('SUCCEEDED'),
    extraction: outcome('SUCCEEDED', null, false, limitReached ? ['CANDIDATE_LIMIT_REACHED'] : []),
    places,
  });
}

export function isNativeDevFixtureEnabled(
  isDevelopment = typeof __DEV__ !== 'undefined' && __DEV__,
): boolean {
  return isDevelopment;
}

export function createNativeDevFixture(
  id: NativeDevFixtureId,
  isDevelopment = typeof __DEV__ !== 'undefined' && __DEV__,
): ExtractionPreviewResponse {
  if (!isNativeDevFixtureEnabled(isDevelopment)) {
    throw new Error('Development fixtures are disabled in production.');
  }

  const caption = collectedCaption('성수 테스트 카페 · 서울 성동구 테스트로 1');
  const boundDocument = document(caption);
  const bound: Pick<ExtractionPreviewResponse, 'access' | 'document' | 'acquisition'> = {
    access: {
      decision: 'PUBLIC_URL_TRANSIENT_PREVIEW' as const,
      policyVersion: EXTRACTION_ACCESS_POLICY_VERSION,
    },
    document: boundDocument,
    acquisition: outcome('SUCCEEDED'),
  };

  switch (id) {
    case 'ready-one':
      return readyResponse(1);
    case 'ready-five':
      return readyResponse(5);
    case 'ready-ten':
      return readyResponse(10);
    case 'source-disabled':
      return baseResponse({});
    case 'cleanup-failed':
      return baseResponse({
        ...bound,
        cleanup: outcome('FAILED', 'PROVIDER_CLEANUP_FAILED'),
        extraction: outcome('SKIPPED', 'PROVIDER_CLEANUP_FAILED'),
      });
    case 'extraction-timeout':
      return baseResponse({
        ...bound,
        cleanup: outcome('SUCCEEDED'),
        extraction: outcome('TIMED_OUT', 'GEMINI_TIMED_OUT', true),
        retryable: true,
      });
    case 'no-candidate':
      return baseResponse({
        ...bound,
        cleanup: outcome('SUCCEEDED'),
        extraction: outcome('NO_CANDIDATE', 'NO_CANDIDATE_FOUND'),
      });
    case 'caption-missing': {
      const missingCaption: PreviewCaption = {
        text: null,
        status: 'OMITTED',
        omittedReason: 'CAPTION_NOT_FOUND',
        byteLength: 0,
      };
      return baseResponse({
        ...bound,
        document: document(missingCaption),
        cleanup: outcome('SUCCEEDED'),
        extraction: outcome('SKIPPED', 'CAPTION_NOT_FOUND'),
      });
    }
  }
}

function abortError(): Error {
  const error = new Error('Fixture request aborted.');
  error.name = 'AbortError';
  return error;
}

export async function loadNativeDevFixture(
  id: NativeDevFixtureId,
  signal: AbortSignal,
): Promise<ExtractionPreviewResponse> {
  if (signal.aborted) {
    throw abortError();
  }
  await Promise.resolve();
  if (signal.aborted) {
    throw abortError();
  }
  return createNativeDevFixture(id);
}
