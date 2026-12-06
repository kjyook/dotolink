export const EXTRACTION_JOB_STATUSES = [
  "QUEUED",
  "PROCESSING",
  "READY",
  "NO_CANDIDATE",
  "FAILED",
  "EXPIRED",
] as const;
export type ExtractionJobStatus = (typeof EXTRACTION_JOB_STATUSES)[number];

export const EXTRACTION_JOB_FAILURE_CODES = [
  "SOURCE_UNAVAILABLE",
  "EXTRACTION_UNAVAILABLE",
  "PLACE_PROVIDER_UNAVAILABLE",
  "RESULT_INVALID",
  "RESULT_TOO_LARGE",
  "PROCESSING_OUTCOME_UNKNOWN",
  "PROCESSING_DEADLINE_EXCEEDED",
  "INFRASTRUCTURE_UNAVAILABLE",
  "PROVIDER_BUDGET_EXHAUSTED",
  "RETENTION_NOT_AUTHORIZED",
] as const;
export type ExtractionJobFailureCode =
  (typeof EXTRACTION_JOB_FAILURE_CODES)[number];

export interface ExtractionJob {
  readonly schemaVersion: "extraction-job.v1";
  readonly jobId: string;
  readonly status: ExtractionJobStatus;
  readonly revision: number;
  readonly notificationRevision: 1 | 2 | 3;
  readonly createdAt: string;
  readonly processingDeadlineAt: string;
  readonly expiresAt: string;
  readonly completedAt: string | null;
  readonly failureCode: ExtractionJobFailureCode | null;
  readonly retryable: boolean;
  readonly candidateCount: number | null;
  readonly dismissed: boolean;
}

export interface ExtractionJobList {
  readonly schemaVersion: "extraction-job-list.v1";
  readonly items: readonly ExtractionJob[];
  readonly nextCursor: string | null;
}

export type ExtractionPlaceStatus =
  "CANDIDATES" | "NO_CANDIDATE" | "UNAVAILABLE";
export type ExtractionRegionMatch = "VERIFIED" | "UNKNOWN";

export interface ExtractionCandidate {
  readonly candidateId: string;
  readonly provider: "KAKAO";
  readonly providerPlaceId: string;
  readonly placeName: string;
  readonly categoryName: string | null;
  readonly categoryGroupCode: string | null;
  readonly categoryGroupName: string | null;
  readonly phone: string | null;
  readonly addressName: string | null;
  readonly roadAddressName: string | null;
  readonly longitude: number;
  readonly latitude: number;
  readonly placeUrl: string;
  readonly providerRank: number;
  readonly regionMatch: ExtractionRegionMatch;
}

export interface ExtractionPlace {
  readonly placeContextId: string;
  readonly captionPlaceName: string;
  readonly status: ExtractionPlaceStatus;
  readonly candidates: readonly ExtractionCandidate[];
}

export interface ExtractionSource {
  readonly platform: "INSTAGRAM";
  readonly normalizedUrl: string;
  readonly resolvedContentType: "POST" | "REEL" | "UNKNOWN";
  readonly previewImageUrl: string | null;
  readonly title: string;
  readonly tags: readonly string[];
}

export interface ExtractionJobSelection {
  readonly schemaVersion: "extraction-job-selection.v1";
  readonly jobId: string;
  readonly resultRevision: number;
  readonly expiresAt: string;
  readonly source: ExtractionSource;
  readonly places: readonly ExtractionPlace[];
  readonly saveProof: string;
  readonly saveProofExpiresAt: string;
}

export type ExtractionNotificationKind =
  "PROCESSING" | "READY" | "FAILED" | "NO_CANDIDATE" | "EXPIRED";

export interface ExtractionNotificationItem {
  readonly jobId: string;
  readonly notificationRevision: 1 | 2 | 3;
  readonly kind: ExtractionNotificationKind;
  readonly createdAt: string;
  readonly occurredAt: string;
  readonly expiresAt: string;
  readonly unread: boolean;
}

export interface ExtractionNotificationList {
  readonly schemaVersion: "native-extraction-notification-list.v1";
  readonly items: readonly ExtractionNotificationItem[];
  readonly nextCursor: string | null;
}

export interface ExtractionNotificationSummary {
  readonly schemaVersion: "native-extraction-notification-summary.v1";
  readonly processingCount: number;
  readonly readyCount: number;
  readonly attentionCount: number;
  readonly unreadCount: number;
  readonly highlight: ExtractionNotificationItem | null;
}

export interface ExtractionNotificationResolution {
  readonly schemaVersion: "native-notification-resolution.v1";
  readonly jobId: string;
}

export interface NativeShareIngestionGrant {
  readonly schemaVersion: "native-share-ingestion-grant.v1";
  readonly grant: string;
  readonly generation: number;
  readonly expiresAt: string;
}

export interface NativeNotificationDevice {
  readonly schemaVersion: "native-notification-device.v1";
  readonly deviceRegistrationId: string;
  readonly clientGeneration: number;
}

export type NativeExtractionPushType =
  "EXTRACTION_PROCESSING" | "EXTRACTION_READY" | "EXTRACTION_FAILED";

export interface NativeExtractionPushPayload {
  readonly aps: {
    readonly alert: { readonly title: "도토링크" | "PinPop"; readonly body: string };
    readonly sound: "default";
  };
  readonly schemaVersion: "native-extraction-notification.v1";
  readonly type: NativeExtractionPushType;
  readonly resumeId: string;
}

export class ExtractionJobContractViolation extends Error {
  constructor(
    readonly path: string,
    message: string,
  ) {
    super(`${path}: ${message}`);
    this.name = "ExtractionJobContractViolation";
  }
}

export const EXTRACTION_JOB_PROBLEM_CODES = [
  "REQUEST_INVALID",
  "INGESTION_GRANT_INVALID",
  "UNSUPPORTED_MEDIA_TYPE",
  "REQUEST_TOO_LARGE",
  "NOT_FOUND",
  "IDEMPOTENCY_CONFLICT",
  "TIKTOK_ADMISSION_DISABLED",
  "GRANT_REISSUE_REQUIRED",
  "GRANT_GENERATION_CONFLICT",
  "DEVICE_GENERATION_CONFLICT",
  "DEVICE_BINDING_CONFLICT",
  "RESULT_NOT_READY",
  "RESULT_FAILED",
  "RESULT_EMPTY",
  "RESULT_PROJECTION_INVALID",
  "RESULT_PROFILE_UNSUPPORTED",
  "RETRY_NOT_ALLOWED",
  "RESULT_EXPIRED",
  "RATE_LIMITED",
  "FEATURE_UNAVAILABLE",
  "INTERNAL_RETRYABLE",
] as const;
export type ExtractionJobProblemCode =
  (typeof EXTRACTION_JOB_PROBLEM_CODES)[number];
export interface ExtractionJobProblem {
  readonly type: "https://pinpop.example/problems/extraction-job";
  readonly title: "Extraction job request failed";
  readonly status: number;
  readonly code: ExtractionJobProblemCode;
  readonly retryable: boolean;
}
