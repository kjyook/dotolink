import type {
  ExtractionJob,
  AnyExtractionJobSelection,
  ExtractionNotificationItem,
} from '@pinpop/shared/extraction-job';

export function notificationJob(overrides: Partial<ExtractionJob> = {}): ExtractionJob {
  return {
    schemaVersion: 'extraction-job.v1',
    jobId: 'notification-fixture',
    status: 'READY',
    revision: 2,
    notificationRevision: 2,
    createdAt: '2026-09-16T12:00:00Z',
    completedAt: '2026-09-16T12:01:00Z',
    processingDeadlineAt: '2026-09-16T12:15:00Z',
    expiresAt: '2099-09-17T12:00:00Z',
    failureCode: null,
    retryable: false,
    candidateCount: 3,
    dismissed: false,
    ...overrides,
  };
}

export function notificationItem(
  overrides: Partial<ExtractionNotificationItem> = {},
): ExtractionNotificationItem {
  return {
    jobId: 'notification-fixture',
    notificationRevision: 2,
    kind: 'READY',
    createdAt: '2026-09-16T12:00:00Z',
    occurredAt: '2026-09-16T12:01:00Z',
    expiresAt: '2099-09-17T12:00:00Z',
    unread: true,
    ...overrides,
  };
}

export const readyExtractionSelection: AnyExtractionJobSelection = {
  schemaVersion: 'extraction-job-selection.v1',
  jobId: '8d959f5c-e07b-45ca-a549-0818e653639a',
  resultRevision: 2,
  expiresAt: '2099-09-16T00:00:00Z',
  source: {
    platform: 'INSTAGRAM',
    normalizedUrl: 'https://www.instagram.com/p/Abcde/',
    resolvedContentType: 'POST',
    previewImageUrl: null,
    title: '서울 카페 모음',
    tags: ['서울', '카페'],
  },
  places: [
    {
      placeContextId: 'pc-1',
      captionPlaceName: '핀팝 카페',
      status: 'CANDIDATES',
      candidates: [
        {
          candidateId: 'pc-1:kakao:123',
          provider: 'KAKAO',
          providerPlaceId: '123',
          placeName: '핀팝 카페',
          categoryName: '카페',
          categoryGroupCode: 'CE7',
          categoryGroupName: '카페',
          phone: null,
          addressName: '서울시 중구',
          roadAddressName: null,
          longitude: 126.98,
          latitude: 37.56,
          placeUrl: 'https://place.map.kakao.com/123',
          providerRank: 1,
          regionMatch: 'VERIFIED',
        },
      ],
    },
    {
      placeContextId: 'pc-2',
      captionPlaceName: '부분 실패',
      status: 'UNAVAILABLE',
      candidates: [],
    },
  ],
  saveProof: 'ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA',
  saveProofExpiresAt: '2099-09-15T00:11:00Z',
};
