/**
 * Public contract types of `POST /api/v1/extraction-previews`
 * (`instagram-place-preview.v2`). These mirror the Java records in
 * `com.pinpop.extraction.contract` and are locked to the same canonical JSON
 * fixtures. Every constant here is an approved-spec fact; changing one is a
 * material replan, not a refactor.
 */

export const EXTRACTION_PREVIEW_SCHEMA_VERSION = "instagram-place-preview.v2";
export const EXTRACTION_PROCESSING_POLICY = "PUBLIC_URL_TRANSIENT_PREVIEW_V1";
export const EXTRACTION_ACCESS_POLICY_VERSION = "PUBLIC_URL_TRANSIENT_PREVIEW_V1";
export const APIFY_ACQUISITION_METHOD = "APIFY_ACTOR";
export const APIFY_ACTOR_ID = "apify/instagram-scraper";
export const APIFY_CAPTION_PROFILE_VERSION = "apify-instagram-caption-v1";
export const EXTRACTION_INPUT_PLATFORM = "INSTAGRAM";

export const MAX_PLACE_CANDIDATES = 10;
export const CAPTION_MAX_BYTES = 16384;
export const PREVIEW_URL_MAX_BYTES = 2048;

export const INPUT_ROUTE_KINDS = ["POST", "REEL", "REELS"] as const;
export type InputRouteKind = (typeof INPUT_ROUTE_KINDS)[number];

export const RESOLVED_CONTENT_TYPES = ["POST", "REEL", "UNKNOWN"] as const;
export type ResolvedContentType = (typeof RESOLVED_CONTENT_TYPES)[number];

export const CAPTION_STATUSES = ["COLLECTED", "TRUNCATED", "OMITTED"] as const;
export type CaptionStatus = (typeof CAPTION_STATUSES)[number];

export type ChannelOmittedReason = "CAPTION_NOT_FOUND" | "NOT_REQUESTED_BY_SCOPE";

export const ACCESS_DECISIONS = [
  "NOT_EVALUATED",
  "PUBLIC_URL_TRANSIENT_PREVIEW",
  "BLOCKED",
] as const;
export type AccessDecision = (typeof ACCESS_DECISIONS)[number];

export const ACQUISITION_STATUSES = [
  "NOT_STARTED",
  "SUCCEEDED",
  "UNSUPPORTED",
  "DISABLED",
  "BUSY",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
] as const;
export type AcquisitionStatus = (typeof ACQUISITION_STATUSES)[number];

export const CLEANUP_STATUSES = ["NOT_APPLICABLE", "SUCCEEDED", "FAILED"] as const;
export type CleanupStatus = (typeof CLEANUP_STATUSES)[number];

export const EXTRACTION_STATUSES = [
  "NOT_STARTED",
  "SUCCEEDED",
  "PARTIAL",
  "NO_CANDIDATE",
  "SAFETY_BLOCKED",
  "INVALID_OUTPUT",
  "DISABLED",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
  "SKIPPED",
] as const;
export type ExtractionStatus = (typeof EXTRACTION_STATUSES)[number];

/** `FULL` is intentionally unrepresentable: this preview never collects every channel. */
export type CoverageOverall = "PARTIAL" | "UNKNOWN";

export interface PreviewInput {
  readonly platform: typeof EXTRACTION_INPUT_PLATFORM;
  readonly normalizedUrl: string;
  readonly inputRouteKind: InputRouteKind;
}

export interface PreviewAccess {
  readonly decision: AccessDecision;
  readonly policyVersion: typeof EXTRACTION_ACCESS_POLICY_VERSION;
}

export interface PreviewCaption {
  readonly text: string | null;
  readonly status: CaptionStatus;
  readonly omittedReason: "CAPTION_NOT_FOUND" | null;
  readonly byteLength: number;
}

export interface PreviewCoverageChannel {
  readonly status: CaptionStatus;
  readonly omittedReason: ChannelOmittedReason | null;
}

export interface PreviewCoverageChannels {
  readonly caption: PreviewCoverageChannel;
  readonly body: PreviewCoverageChannel;
  readonly visibleText: PreviewCoverageChannel;
}

export interface PreviewCoverage {
  readonly overall: CoverageOverall;
  readonly channels: PreviewCoverageChannels;
}

export interface PreviewProvenance {
  readonly method: typeof APIFY_ACQUISITION_METHOD;
  readonly actorId: typeof APIFY_ACTOR_ID;
  readonly configuredBuild: string;
  readonly returnedBuild: string;
  readonly profileVersion: typeof APIFY_CAPTION_PROFILE_VERSION;
  readonly collectedAt: string;
}

export interface PreviewDocument {
  readonly sourceUrl: string;
  readonly shortcode: string;
  readonly resolvedContentType: ResolvedContentType;
  readonly caption: PreviewCaption;
  readonly coverage: PreviewCoverage;
  readonly provenance: PreviewProvenance;
}

export interface StageOutcome<Status extends string> {
  readonly status: Status;
  readonly reasonCode: string | null;
  readonly retryable: boolean;
  readonly warningCodes: readonly string[];
}

export type AcquisitionOutcome = StageOutcome<AcquisitionStatus>;
export type CleanupOutcome = StageOutcome<CleanupStatus>;
export type ExtractionOutcome = StageOutcome<ExtractionStatus>;

export interface PlaceEvidence {
  readonly channel: "CAPTION";
  readonly quote: string;
  readonly startCodePoint: number;
  readonly endCodePoint: number;
}

export interface PlaceCandidateField {
  readonly value: string | null;
  readonly evidence: PlaceEvidence | null;
  readonly warningCodes: readonly string[];
}

export interface PlaceCandidate {
  readonly candidateId: string;
  readonly placeName: PlaceCandidateField;
  readonly address: PlaceCandidateField;
  readonly businessHours: PlaceCandidateField;
  readonly description: PlaceCandidateField;
}

export interface ExtractionPreviewResponse {
  readonly schemaVersion: typeof EXTRACTION_PREVIEW_SCHEMA_VERSION;
  readonly requestId: string;
  readonly processingPolicy: typeof EXTRACTION_PROCESSING_POLICY;
  readonly input: PreviewInput;
  readonly access: PreviewAccess;
  readonly document: PreviewDocument | null;
  readonly acquisition: AcquisitionOutcome;
  readonly cleanup: CleanupOutcome;
  readonly extraction: ExtractionOutcome;
  readonly places: readonly PlaceCandidate[];
  readonly warningCodes: readonly string[];
  readonly retryable: boolean;
}

export interface ExtractionPreviewRequest {
  readonly url: string;
}

export const PROBLEM_STATUSES = [400, 413, 415, 429, 500, 503] as const;
export type ProblemStatus = (typeof PROBLEM_STATUSES)[number];

export interface ExtractionProblemResponse {
  readonly type: "about:blank";
  readonly title: string;
  readonly status: ProblemStatus;
  readonly code: string;
  readonly requestId: string;
}

export interface SyncExtractionAdmissionProblemResponse {
  readonly type: "https://pinpop.example/problems/sync-extraction-admission";
  readonly title: "Sync extraction admission failed";
  readonly status: 429 | 503;
  readonly code:
    | "SYNC_EXTRACTION_USER_QUOTA_EXCEEDED"
    | "SYNC_EXTRACTION_CONCURRENCY_LIMITED"
    | "SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED"
    | "SYNC_EXTRACTION_DISABLED"
    | "SYNC_EXTRACTION_CAPACITY_UNAVAILABLE";
  readonly retryable: boolean;
}
