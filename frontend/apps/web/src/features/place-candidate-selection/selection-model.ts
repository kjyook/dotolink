import {
  GENERIC_DIAGNOSTIC_FALLBACK_KEY,
  projectQualityPlaceResolution,
  type SourceEntryResolutionResponse,
  allowedResolutionActions,
  buildPlaceCommitment,
  projectPlaceLookupStatus,
  projectPlaceCandidateResolutionResponse,
  projectPlaceResolutionRow,
  projectResolutionStatus,
  type PlaceCandidateResolutionResponse,
  type PlaceCandidateResolutionResponseV3,
  type PlaceResolutionAction,
  type PlaceResolutionViewModel,
  type PlaceRowState,
  type PlaceSelectionCommitment,
  type PlaceSelectionCounts,
  type PlaceSelectionState,
  type ResolutionV3Status,
  type ResolutionViewState,
} from '@pinpop/shared';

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

export function problemCopy(displayKey: string): string {
  return PROBLEM_COPY[displayKey] ?? PROBLEM_COPY[GENERIC_DIAGNOSTIC_FALLBACK_KEY]!;
}

export function projectV3ResolutionStatus(
  status: ResolutionV3Status,
): 'READY' | 'PARTIAL' | 'NO_PLACES' | 'FAILED' {
  return status === 'POLICY_BLOCKED' ? 'FAILED' : projectResolutionStatus(status);
}

export function projectV3PlaceCandidateResolutionResponse(
  response: PlaceCandidateResolutionResponseV3,
): PlaceResolutionViewModel {
  const state = projectV3ResolutionStatus(response.status);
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

export function createPlaceCandidateSelectionPresentation(
  response: SourceEntryResolutionResponse,
  selections: PlaceSelectionState,
): PlaceCandidateSelectionPresentation;
export function createPlaceCandidateSelectionPresentation(
  response: PlaceCandidateResolutionResponse,
  selections: PlaceSelectionState,
): PlaceCandidateSelectionPresentation;
export function createPlaceCandidateSelectionPresentation(
  response: PlaceCandidateResolutionResponse | SourceEntryResolutionResponse,
  selections: PlaceSelectionState,
): PlaceCandidateSelectionPresentation {
  const isV3 = 'sourcePresentation' in response;
  const quality = response.schemaVersion === 'instagram-place-candidate-resolution.v4';
  const view = quality
    ? projectQualityPlaceResolution(response)
    : isV3
      ? projectV3PlaceCandidateResolutionResponse(response)
      : projectPlaceCandidateResolutionResponse(response);
  const counts = derivePlaceCandidateSelectionCounts(view.rows, selections);
  return {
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
}
