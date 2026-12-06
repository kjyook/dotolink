import {
  GENERIC_DIAGNOSTIC_FALLBACK_KEY,
  allowedPreviewActions,
  problemDisplayKey,
  projectPreviewResponse,
  reasonDisplayKey,
  warningDisplayKey,
  type ExtractionPreviewResponse,
  type PreviewAction,
  type PreviewViewState,
  type StageOutcome,
} from '@pinpop/shared';

export const PUBLIC_PROCESSING_NOTICE =
  '공개 caption은 Apify와 Gemini에서 일시 처리되며 외부 사업자의 보존 정책이 적용될 수 있습니다. 처리할 수 있는 공개 URL만 제출해 주세요.';

export const CANDIDATE_LIMIT_NOTICE =
  '최대 표시 개수에 도달해 게시물의 다른 장소가 누락됐을 수 있습니다.';

const STATE_COPY: Record<PreviewViewState, Readonly<{ title: string; message: string }>> = {
  EMPTY: {
    title: '공개 URL에서 장소 후보 살펴보기',
    message: '지원되는 Instagram 게시물 또는 릴스 URL 하나를 입력해 주세요.',
  },
  LOADING: {
    title: '공개 caption을 확인하고 있어요',
    message:
      '획득, 정리, 추출 단계를 순서대로 처리합니다. 이 화면을 닫아도 이전 결과가 복원되지 않습니다.',
  },
  SOURCE_FAILED: {
    title: '공개 콘텐츠를 가져오지 못했어요',
    message: '접근 제한을 우회하지 않았습니다. 상태와 재시도 가능 여부를 확인해 주세요.',
  },
  CLEANUP_FAILED: {
    title: '외부 처리 자료 정리를 확인하지 못했어요',
    message: '장소 추출을 진행하지 않았습니다. 이 결과에서는 재시도할 수 없습니다.',
  },
  EXTRACTION_FAILED: {
    title: '장소 후보를 만들지 못했어요',
    message: '획득된 caption은 확정 정보가 아니며, 실패 상태와 재시도 가능 여부를 확인해 주세요.',
  },
  NO_CANDIDATE: {
    title: '근거 가능한 장소 후보가 없어요',
    message:
      '확인한 caption 범위에서 근거를 가진 후보를 만들지 못했습니다. 게시물 전체에 장소가 없다는 뜻은 아닙니다.',
  },
  READY: {
    title: '검토할 장소 후보가 준비됐어요',
    message: '아래 내용은 caption 근거만 가진 읽기 전용 초안이며 확정된 장소 정보가 아닙니다.',
  },
};

const DIAGNOSTIC_COPY: Readonly<Record<string, string>> = {
  URL_REQUIRED: '공개 Instagram URL을 입력해 주세요.',
  INVALID_URL: '올바른 HTTPS URL을 입력해 주세요.',
  URL_TOO_LONG: 'URL이 허용된 길이를 초과했습니다.',
  UNSUPPORTED_HOST: '지원되는 Instagram host의 URL만 사용할 수 있습니다.',
  UNSUPPORTED_URL_FORMAT: 'Instagram 게시물 또는 릴스의 직접 URL만 지원합니다.',
  INVALID_REQUEST: '요청 형식을 안전하게 확인하지 못했습니다.',
  REQUEST_TOO_LARGE: '요청이 안전한 크기 제한을 초과했습니다.',
  UNSUPPORTED_REQUEST_MEDIA_TYPE: 'JSON 요청만 지원합니다.',
  AUTH_REQUIRED: '로그인 상태를 확인한 뒤 다시 시도해 주세요.',
  FEATURE_DISABLED: 'URL Preview 기능이 현재 비활성화되어 있습니다.',
  PROVIDER_DISABLED: '외부 처리 provider가 현재 비활성화되어 있습니다.',
  MISSING_CONFIGURATION: '안전한 처리를 위한 설정이 준비되지 않았습니다.',
  CONCURRENCY_LIMITED: '다른 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요.',
  SYNC_EXTRACTION_USER_QUOTA_EXCEEDED:
    '이번 시간의 추출 사용량을 모두 사용했습니다. 잠시 후 다시 시도해 주세요.',
  SYNC_EXTRACTION_CONCURRENCY_LIMITED: '다른 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요.',
  SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED:
    '현재 전체 추출 사용량이 가득 찼습니다. 잠시 후 다시 시도해 주세요.',
  SYNC_EXTRACTION_DISABLED: '정보 추출 기능이 잠시 중단되어 있습니다.',
  SYNC_EXTRACTION_CAPACITY_UNAVAILABLE: '정보 추출 요청이 많습니다. 잠시 후 다시 시도해 주세요.',
  LOGIN_REQUIRED: '로그인이 필요한 콘텐츠는 처리하지 않습니다.',
  PRIVATE_CONTENT: '비공개 콘텐츠는 처리하지 않습니다.',
  DELETED_CONTENT: '삭제된 콘텐츠로 확인되었습니다.',
  REGION_RESTRICTED: '지역 제한이 있는 콘텐츠는 처리하지 않습니다.',
  CHALLENGE_REQUIRED: '추가 인증이 필요한 콘텐츠는 우회하지 않습니다.',
  POLICY_BLOCKED: '처리 정책상 지원하지 않는 콘텐츠입니다.',
  APIFY_BUILD_UNAVAILABLE: '승인된 획득 provider 버전을 사용할 수 없습니다.',
  APIFY_BUILD_MISMATCH: '획득 provider 버전을 확인하지 못했습니다.',
  APIFY_COST_LIMIT_UNAVAILABLE: '승인된 비용 상한을 보장할 수 없어 중단했습니다.',
  APIFY_RUN_FAILED: '공개 caption 획득에 실패했습니다.',
  APIFY_RUN_ID_UNKNOWN: '획득 요청 상태를 확인하지 못해 중단했습니다.',
  APIFY_RUN_TIMED_OUT: '공개 caption 획득 시간이 초과되었습니다.',
  APIFY_RATE_LIMITED: '획득 provider 요청 한도에 도달했습니다.',
  APIFY_RESULT_EMPTY: '공개 caption 결과가 비어 있습니다.',
  APIFY_RESULT_FANOUT: '요청한 게시물 하나에 정확히 대응하는 결과를 확인하지 못했습니다.',
  APIFY_RESULT_SHAPE_INVALID: '획득 결과 형식을 안전하게 확인하지 못했습니다.',
  SOURCE_TARGET_MISMATCH: '요청한 URL과 획득 결과가 정확히 일치하지 않습니다.',
  PROVIDER_RESPONSE_TOO_LARGE: '외부 처리 응답이 안전한 크기 제한을 초과했습니다.',
  CAPTION_NOT_FOUND: 'caption이 없어 장소 추출을 진행하지 않았습니다.',
  PROVIDER_CLEANUP_FAILED: '외부 처리 자료 정리에 실패했습니다.',
  PROVIDER_CLEANUP_UNCONFIRMED: '외부 처리 자료가 정리되었는지 확인하지 못했습니다.',
  GEMINI_SAFETY_BLOCKED: '모델 안전 정책에 따라 장소 추출을 중단했습니다.',
  GEMINI_INVALID_JSON: '모델 응답을 안전한 장소 후보 형식으로 읽지 못했습니다.',
  GEMINI_SCHEMA_MISMATCH: '모델 응답이 승인된 장소 후보 형식과 일치하지 않습니다.',
  GEMINI_OUTPUT_LIMIT: '모델 응답이 승인된 출력 상한에 도달했습니다.',
  GEMINI_TIMED_OUT: '장소 후보 추출 시간이 초과되었습니다.',
  GEMINI_RATE_LIMITED: '장소 후보 추출 요청 한도에 도달했습니다.',
  GEMINI_UNEXPECTED_RESPONSE: '모델 응답을 안전하게 확인하지 못했습니다.',
  EVIDENCE_MISMATCH: 'caption에서 정확한 근거를 확인하지 못한 값은 비워 두었습니다.',
  NO_CANDIDATE_FOUND: 'caption에서 근거 가능한 장소 후보를 찾지 못했습니다.',
  UPSTREAM_UNAVAILABLE: '외부 처리 서비스에 일시적으로 연결할 수 없습니다.',
  INTERNAL_ERROR: '요청을 안전하게 완료하지 못했습니다.',
  RESOLVED_TYPE_CONFLICT: '획득된 콘텐츠 유형을 확정하지 못했습니다.',
  CANDIDATE_LIMIT_REACHED: CANDIDATE_LIMIT_NOTICE,
  [GENERIC_DIAGNOSTIC_FALLBACK_KEY]:
    '추가 진단 정보가 있습니다. 현재 상태와 허용된 동작만 따라 주세요.',
};

export interface PreviewPresentation {
  readonly state: PreviewViewState;
  readonly title: string;
  readonly message: string;
  readonly actions: readonly PreviewAction[];
  readonly limitReached: boolean;
}

export interface StagePresentation {
  readonly status: string;
  readonly reason: string | null;
  readonly warnings: readonly string[];
}

export function diagnosticMessage(displayKey: string | null): string | null {
  if (displayKey === null) {
    return null;
  }
  return DIAGNOSTIC_COPY[displayKey] ?? DIAGNOSTIC_COPY[GENERIC_DIAGNOSTIC_FALLBACK_KEY]!;
}

export function problemMessage(code: string): string {
  return diagnosticMessage(problemDisplayKey(code))!;
}

export function createStagePresentation(outcome: StageOutcome<string>): StagePresentation {
  return {
    status: outcome.status,
    reason: diagnosticMessage(reasonDisplayKey(outcome.reasonCode)),
    warnings: outcome.warningCodes.map((code) => diagnosticMessage(warningDisplayKey(code))!),
  };
}

export function createPreviewPresentation(
  localState: 'EMPTY' | 'LOADING' | 'SOURCE_FAILED',
  response: ExtractionPreviewResponse | null,
  transportErrorKey: string | null = null,
  transportRetryable = false,
): PreviewPresentation {
  const state = response === null ? localState : projectPreviewResponse(response);
  const base = STATE_COPY[state];
  const transportFailed =
    response === null && state === 'SOURCE_FAILED' && transportErrorKey !== null;
  const captionMissing =
    state === 'NO_CANDIDATE' &&
    response?.document?.caption.status === 'OMITTED' &&
    response.document.caption.omittedReason === 'CAPTION_NOT_FOUND';
  const limitReached =
    response?.extraction.warningCodes.includes('CANDIDATE_LIMIT_REACHED') ?? false;

  return {
    state,
    title: transportFailed
      ? 'URL Preview 요청을 완료하지 못했어요'
      : captionMissing
        ? 'Caption 없이 추출을 종료했어요'
        : base.title,
    message: transportFailed
      ? '안전한 진단을 확인하고 URL을 바꿔 다시 제출해 주세요.'
      : captionMissing
        ? 'caption이 없어 장소 추출을 진행하지 않았습니다. 게시물 전체에 장소가 없다는 뜻은 아닙니다.'
        : base.message,
    actions:
      transportFailed && transportRetryable
        ? [...allowedPreviewActions(state, response), 'RETRY']
        : allowedPreviewActions(state, response),
    limitReached,
  };
}
