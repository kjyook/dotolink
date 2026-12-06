import { projectNaverPlaceRow } from '@pinpop/shared';
import type { ClientSourceResolution as SourceEntryResolutionResponse, ClientPlaceView as PlaceResolutionViewModel } from '@pinpop/shared';
import type { NativeExtractionSelection as AnyExtractionJobSelection } from '../extraction-jobs/extraction-job-request';
import { GENERIC_DIAGNOSTIC_FALLBACK_KEY, projectQualityPlaceResolution, allowedResolutionActions, buildPlaceCommitment, isPlaceResolutionSourcePreviewUrl, projectPlaceCandidateResolutionResponse, projectPlaceLookupStatus, projectPlaceResolutionRow, projectResolutionStatus, projectSourcePresentationV3, projectSourceTitleExcerpt, type PlaceCandidateResolutionResponse, type PlaceCandidateResolutionResponseV3, type PlaceResolutionAction, type PlaceRowState, type PlaceSelectionCommitment, type PlaceSelectionCounts, type PlaceSelectionState, type ResolutionViewState, type SourcePresentationViewModel } from '@pinpop/shared';
import { projectQualityExtractionRow } from '@pinpop/shared/extraction-job';

import { derivePlaceCandidateSelectionCounts } from './selection-state';

export interface ResolutionStateCopy {
  readonly message: string;
  readonly title: string;
}

export const RESOLUTION_STATE_COPY: Readonly<Record<ResolutionViewState, ResolutionStateCopy>> = {
  URL_ENTRY_MODAL: {
    title: '공개 Instagram URL 입력',
    message: '정보를 추출할 공개 Instagram 게시물 또는 릴스 URL 하나를 입력해 주세요.',
  },
  LOADING: {
    title: '잠시만 기다려 주세요',
    message: '장소 후보 결과를 준비하고 있어요. 이 흐름을 나가면 결과는 보존되지 않아요.',
  },
  READY: {
    title: '정보 추출 결과',
    message: '아래 장소 후보는 제안이며 아직 저장되거나 확정된 정보가 아니에요.',
  },
  PARTIAL: {
    title: '일부 정보 추출 결과',
    message: '일부 결과만 확인됐어요. 현재 보이는 후보 중 맞는 장소만 선택할 수 있어요.',
  },
  NO_PLACES: {
    title: '정보 추출 결과',
    message: '이번 처리에서는 장소 후보를 만들지 못했어요. 게시물에 장소가 없다는 뜻은 아니에요.',
  },
  FAILED: {
    title: '정보 추출 결과',
    message: '장소 후보 결과를 만들지 못했어요. 재시도 가능 여부를 확인해 주세요.',
  },
};

export const PLACE_ROW_STATE_COPY: Readonly<Record<PlaceRowState, ResolutionStateCopy>> = {
  SINGLE_CANDIDATE: {
    title: '후보 1곳을 제안했어요',
    message: '맞는 장소가 아니면 선택을 해제할 수 있어요.',
  },
  NEEDS_CHOICE: {
    title: '후보가 여러 곳이에요',
    message: '후보 중 맞는 장소를 직접 골라 주세요.',
  },
  UNRESOLVED: {
    title: '아직 후보를 찾지 못했어요',
    message: '장소가 없다는 뜻은 아니에요.',
  },
  LOOKUP_FAILED: {
    title: '후보 조회를 완료하지 못했어요',
    message: '재시도 가능 여부를 확인해 주세요.',
  },
};

const PROBLEM_COPY: Readonly<Record<string, string>> = {
  URL_REQUIRED: '공개 Instagram URL을 입력해 주세요.',
  INVALID_URL: '올바른 HTTPS URL을 입력해 주세요.',
  URL_TOO_LONG: 'URL이 허용된 길이를 초과했어요.',
  UNSUPPORTED_HOST: '지원되는 Instagram host의 URL만 사용할 수 있어요.',
  UNSUPPORTED_URL_FORMAT: 'Instagram 게시물 또는 릴스의 직접 URL을 입력해 주세요.',
  INVALID_REQUEST: '요청 형식을 안전하게 확인하지 못했어요.',
  REQUEST_TOO_LARGE: '요청이 안전한 크기 제한을 초과했어요.',
  UNSUPPORTED_REQUEST_MEDIA_TYPE: 'JSON 요청만 지원해요.',
  AUTH_REQUIRED: '로그인 상태를 확인한 뒤 다시 시도해 주세요.',
  MISSING_CONFIGURATION: '정보 추출 기능 설정이 준비되지 않았어요.',
  INTERNAL_ERROR: '요청을 안전하게 완료하지 못했어요.',
  SYNC_EXTRACTION_USER_QUOTA_EXCEEDED:
    '이번 시간의 추출 사용량을 모두 사용했어요. 잠시 후 다시 시도해 주세요.',
  SYNC_EXTRACTION_CONCURRENCY_LIMITED: '다른 추출 요청을 처리 중이에요.',
  SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED: '현재 전체 추출 사용량이 가득 찼어요.',
  SYNC_EXTRACTION_DISABLED: '정보 추출 기능이 잠시 중단되어 있어요.',
  SYNC_EXTRACTION_CAPACITY_UNAVAILABLE: '정보 추출 요청이 많아요. 잠시 후 다시 시도해 주세요.',
  [GENERIC_DIAGNOSTIC_FALLBACK_KEY]: '요청을 완료하지 못했어요. 입력과 현재 상태만 확인해 주세요.',
};

export interface PlaceCandidateSelectionPresentation {
  readonly actions: readonly PlaceResolutionAction[];
  readonly canCommit: boolean;
  readonly commitment: PlaceSelectionCommitment;
  readonly counts: PlaceSelectionCounts;
  readonly view: PlaceResolutionViewModel;
}

export interface NativePlaceCandidateSelectionPresentation extends PlaceCandidateSelectionPresentation {
  readonly source: NativePlaceResolutionSourceSummary;
}

export interface NativePlaceResolutionSourceSummary {
  readonly category: string | null;
  readonly contentType: string | null;
  readonly platform?: 'TIKTOK' | 'YOUTUBE';
  readonly placeCount: number;
  readonly previewImageUrl: string | null;
  readonly region: string | null;
  readonly sourcePresentation: SourcePresentationViewModel;
  readonly titleExcerpt?: string | null;
  readonly sourceUrl: string;
}

export function problemCopy(displayKey: string): string {
  return PROBLEM_COPY[displayKey] ?? PROBLEM_COPY[GENERIC_DIAGNOSTIC_FALLBACK_KEY]!;
}

function mostFrequentCategory(response: SourceEntryResolutionResponse): string | null {
  const counts = new Map<string, number>();
  for (const place of response.places) {
    for (const candidate of place.lookup.candidates) {
      const category = 'providerCategoryRaw' in candidate ? candidate.providerCategoryRaw : candidate.categoryName;
      if (category !== null) counts.set(category, (counts.get(category) ?? 0) + 1);
    }
  }
  return [...counts.entries()].sort((left, right) => right[1] - left[1])[0]?.[0] ?? null;
}

export function createNativePlaceResolutionSourceSummary(
  response: SourceEntryResolutionResponse,
): NativePlaceResolutionSourceSummary {
  const previewImageUrl = response.document?.previewImageUrl ?? null;
  return {
    category: mostFrequentCategory(response),
    contentType: response.document?.resolvedContentType ?? null,
    placeCount: response.places.length,
    previewImageUrl: isPlaceResolutionSourcePreviewUrl(previewImageUrl) ? previewImageUrl : null,
    region: response.collectionContext?.regionText.value ?? null,
    sourcePresentation: projectSourcePresentationV3(response),
    titleExcerpt: projectSourceTitleExcerpt(response),
    sourceUrl: response.input.normalizedUrl,
  };
}

function buildV3PlaceCommitment(
  response: PlaceCandidateResolutionResponseV3,
  selections: PlaceSelectionState,
): PlaceSelectionCommitment {
  const entries: PlaceSelectionCommitment['selections'][number][] = [];
  if (response.status !== 'POLICY_BLOCKED') {
    for (const place of response.places) {
      const rowState = projectPlaceLookupStatus(place.lookup.status);
      if (rowState !== 'SINGLE_CANDIDATE' && rowState !== 'NEEDS_CHOICE') continue;
      const selectedCandidateId = selections[place.placeContextId];
      if (selectedCandidateId === null || selectedCandidateId === undefined) continue;
      const candidate = place.lookup.candidates.find(
        (entry) => entry.candidateId === selectedCandidateId,
      );
      if (candidate === undefined) continue;
      entries.push({
        placeContextId: place.placeContextId,
        captionPlaceName: place.placeName.value!,
        candidateId: candidate.candidateId,
        provider: candidate.provider,
        providerPlaceId: candidate.providerPlaceId,
        providerPlaceName: candidate.placeName,
        addressName: candidate.addressName,
        roadAddressName: candidate.roadAddressName,
        longitude: candidate.longitude,
        latitude: candidate.latitude,
        placeUrl: candidate.placeUrl,
        regionMatch: candidate.regionMatch,
      });
    }
  }
  return {
    requestId: response.requestId,
    normalizedUrl: response.input.normalizedUrl,
    selections: entries,
  };
}

function projectV3PlaceResolution(
  response: PlaceCandidateResolutionResponseV3,
): PlaceResolutionViewModel {
  const state =
    response.status === 'POLICY_BLOCKED' ? 'FAILED' : projectResolutionStatus(response.status);
  const declared = response.collectionContext?.declaredPlaceCount.value ?? null;
  return {
    state,
    retryable: response.retryable,
    countMismatch:
      response.status === 'PARTIAL' && declared !== null && declared !== response.places.length
        ? { declared, extracted: response.places.length }
        : null,
    rows: state === 'FAILED' ? [] : response.places.map(projectPlaceResolutionRow),
  };
}

export function createPlaceCandidateSelectionPresentation(
  response: SourceEntryResolutionResponse,
  selections: PlaceSelectionState,
): NativePlaceCandidateSelectionPresentation;
export function createPlaceCandidateSelectionPresentation(
  response: PlaceCandidateResolutionResponse,
  selections: PlaceSelectionState,
): PlaceCandidateSelectionPresentation;
export function createPlaceCandidateSelectionPresentation(
  response: PlaceCandidateResolutionResponse | SourceEntryResolutionResponse,
  selections: PlaceSelectionState,
): PlaceCandidateSelectionPresentation {
  const isV3 = 'sourcePresentation' in response;
  if (response.schemaVersion === 'instagram-place-candidate-resolution.v6') {
    const rows = response.places.map(projectNaverPlaceRow);
    const counts = derivePlaceCandidateSelectionCounts(rows, selections);
    const state = response.status === 'POLICY_BLOCKED' ? 'FAILED' : projectResolutionStatus(response.status);
    const native: NativePlaceCandidateSelectionPresentation = { view: { state, rows: state === 'FAILED' ? [] : rows, retryable: response.retryable, countMismatch: null }, counts,
      actions: allowedResolutionActions(state, { retryable: response.retryable, selectablePlaceCount: counts.selectable }),
      canCommit: (state === 'READY' || state === 'PARTIAL') && counts.selected > 0,
      commitment: { requestId: response.requestId, normalizedUrl: response.input.normalizedUrl, selections: [] },
      source: createNativePlaceResolutionSourceSummary(response) };
    return native;
  }
  const quality = response.schemaVersion === 'instagram-place-candidate-resolution.v4';
  const view = quality
    ? projectQualityPlaceResolution(response)
    : isV3
      ? projectV3PlaceResolution(response)
      : projectPlaceCandidateResolutionResponse(response);
  const counts = derivePlaceCandidateSelectionCounts(view.rows, selections);
  const presentation: PlaceCandidateSelectionPresentation = {
    view,
    counts,
    actions: allowedResolutionActions(view.state, {
      retryable: view.retryable,
      selectablePlaceCount: counts.selectable,
    }),
    canCommit:
      (view.state === 'READY' || view.state === 'PARTIAL') &&
      counts.selectable > 0 &&
      counts.selected > 0,
    commitment: quality
      ? {
          requestId: response.requestId,
          normalizedUrl: response.input.normalizedUrl,
          selections: [],
        }
      : isV3
        ? buildV3PlaceCommitment(response, selections)
        : buildPlaceCommitment(response, selections),
  };
  if (isV3) {
    const v3Presentation: NativePlaceCandidateSelectionPresentation = {
      ...presentation,
      source: createNativePlaceResolutionSourceSummary(response),
    };
    return v3Presentation;
  }
  return presentation;
}

/** Projects the async minimal DTO directly into the existing candidate renderer. */
export function createAsyncPlaceCandidateSelectionPresentation(
  response: AnyExtractionJobSelection,
  selections: PlaceSelectionState,
): NativePlaceCandidateSelectionPresentation {
  if (response.schemaVersion === 'extraction-job-selection.tiktok.v1' || response.schemaVersion === 'extraction-job-selection.youtube.v1') {
    const rows = response.places.map(projectNaverPlaceRow);
    const counts = derivePlaceCandidateSelectionCounts(rows, selections);
    const incomplete = response.schemaVersion === 'extraction-job-selection.youtube.v1' && response.recovery.reason === 'SOURCE_INCOMPLETE';
    const state = counts.selectable === 0 ? 'NO_PLACES'
      : incomplete || counts.selectable < rows.length ? 'PARTIAL' : 'READY';
    return {
      view: { state, retryable: false, countMismatch: null, rows }, counts,
      actions: allowedResolutionActions(state, { retryable: false, selectablePlaceCount: counts.selectable }),
      canCommit: counts.selected > 0,
      commitment: { requestId: response.jobId, normalizedUrl: response.source.canonicalUrl, selections: [] },
      source: { category: null, contentType: response.source.contentType, placeCount: rows.length,
        previewImageUrl: response.source.previewUrl, region: null, sourceUrl: response.source.canonicalUrl,
        sourcePresentation: { title: 'title' in response.source ? response.source.title : null, tags: [] }, platform: response.source.platform },
    };
  }
  if (response.schemaVersion === 'extraction-job-selection.v3' || response.schemaVersion === 'extraction-job-selection.v4' || response.schemaVersion === 'extraction-job-selection.v5') {
    const rows = response.schemaVersion === 'extraction-job-selection.v3' ? response.places.map(place =>
      projectNaverPlaceRow({...place, placeName: {...place.placeName, evidence: null}, addressHint: {...place.addressHint, evidence: null},
        branchHint: {...place.branchHint, evidence: null}, regionHint: {...place.regionHint, evidence: null}, contextHint: {...place.contextHint, evidence: null}}))
      : response.places.map(projectNaverPlaceRow);
    const counts = derivePlaceCandidateSelectionCounts(rows, selections);
    const state = rows.some(row => row.candidates.length > 0) ? rows.every(row => row.candidates.length > 0) ? 'READY' : 'PARTIAL' : 'NO_PLACES';
    return { view: { state, retryable: false, countMismatch: null, rows }, counts,
      actions: allowedResolutionActions(state, { retryable: false, selectablePlaceCount: counts.selectable }),
      canCommit: counts.selected > 0,
      commitment: { requestId: response.jobId, normalizedUrl: response.source.normalizedUrl, selections: [] },
      source: { category: null, contentType: response.source.resolvedContentType, placeCount: rows.length,
        previewImageUrl: response.source.previewImageUrl, region: null, sourceUrl: response.source.normalizedUrl,
        sourcePresentation: { title: response.source.title, tags: response.source.tags.map(text => ({ type: 'THEME', text })) },
        titleExcerpt: response.source.title } };
  }
  if (response.schemaVersion === 'extraction-job-selection.v2') {
    const rows = response.places.map(projectQualityExtractionRow),
      counts = derivePlaceCandidateSelectionCounts(rows, selections);
    const state = rows.some((r) => r.candidates.length > 0)
      ? ('PARTIAL' as const)
      : ('NO_PLACES' as const);
    return {
      view: { state, retryable: false, countMismatch: null, rows },
      counts,
      actions: allowedResolutionActions(state, {
        retryable: false,
        selectablePlaceCount: counts.selectable,
      }),
      canCommit: counts.selected > 0,
      commitment: {
        requestId: response.jobId,
        normalizedUrl: response.source.normalizedUrl,
        selections: [],
      },
      source: {
        category: null,
        contentType: response.source.resolvedContentType,
        placeCount: rows.length,
        previewImageUrl: response.source.previewImageUrl,
        region: null,
        sourcePresentation: {
          title: response.source.title,
          tags: response.source.tags.map((text) => ({ type: 'THEME' as const, text })),
        },
        titleExcerpt: response.source.title,
        sourceUrl: response.source.normalizedUrl,
      },
    };
  }
  const rows = response.places.map((place) => ({
    placeContextId: place.placeContextId,
    captionPlaceName: place.captionPlaceName,
    addressHint: null,
    state:
      place.status === 'UNAVAILABLE'
        ? ('LOOKUP_FAILED' as const)
        : place.status === 'NO_CANDIDATE'
          ? ('UNRESOLVED' as const)
          : place.candidates.length === 1
            ? ('SINGLE_CANDIDATE' as const)
            : ('NEEDS_CHOICE' as const),
    retryable: false,
    candidates: place.candidates.map((candidate) => ({
      candidateId: candidate.candidateId,
      provider: candidate.provider,
      providerPlaceName: candidate.placeName,
      displayAddress: candidate.roadAddressName ?? candidate.addressName ?? '주소 정보 없음',
      categoryName: candidate.categoryName,
      longitude: candidate.longitude,
      latitude: candidate.latitude,
      placeUrl: candidate.placeUrl,
      isRegionVerified: candidate.regionMatch === 'VERIFIED',
    })),
  }));
  const counts = derivePlaceCandidateSelectionCounts(rows, selections);
  const partial = response.places.some((place) => place.status !== 'CANDIDATES');
  const view: PlaceResolutionViewModel = {
    state: partial ? 'PARTIAL' : 'READY',
    retryable: false,
    countMismatch: null,
    rows,
  };
  const entries: PlaceSelectionCommitment['selections'][number][] = [];
  for (const place of response.places) {
    const selectedId = selections[place.placeContextId];
    if (selectedId === null || selectedId === undefined) continue;
    const candidate = place.candidates.find((item) => item.candidateId === selectedId);
    if (candidate === undefined) continue;
    entries.push({
      placeContextId: place.placeContextId,
      captionPlaceName: place.captionPlaceName,
      candidateId: candidate.candidateId,
      provider: candidate.provider,
      providerPlaceId: candidate.providerPlaceId,
      providerPlaceName: candidate.placeName,
      addressName: candidate.addressName,
      roadAddressName: candidate.roadAddressName,
      longitude: candidate.longitude,
      latitude: candidate.latitude,
      placeUrl: candidate.placeUrl,
      regionMatch: candidate.regionMatch === 'VERIFIED' ? 'VERIFIED' : 'NOT_CONSTRAINED',
    });
  }
  const actions = allowedResolutionActions(view.state, {
    retryable: false,
    selectablePlaceCount: counts.selectable,
  });
  const categories = response.places.flatMap((place) =>
    place.candidates.flatMap((candidate) =>
      candidate.categoryName === null ? [] : [candidate.categoryName],
    ),
  );
  return {
    view,
    counts,
    actions,
    canCommit: counts.selectable > 0 && counts.selected > 0,
    commitment: {
      requestId: response.jobId,
      normalizedUrl: response.source.normalizedUrl,
      selections: entries,
    },
    source: {
      category: categories[0] ?? null,
      contentType: response.source.resolvedContentType,
      placeCount: response.places.length,
      previewImageUrl: response.source.previewImageUrl,
      region: null,
      sourcePresentation: {
        title: response.source.title,
        tags: response.source.tags.map((text) => ({ type: 'THEME' as const, text })),
      },
      titleExcerpt: response.source.title,
      sourceUrl: response.source.normalizedUrl,
    },
  };
}
