import type {
  AcquisitionOutcome,
  CleanupOutcome,
  PreviewAccess,
  PreviewDocument,
  PreviewInput,
  PreviewProvenance,
  StageOutcome,
} from "../extraction/types";

/** Public contract of `POST /api/v1/place-candidate-resolutions`. */
export const PLACE_RESOLUTION_SCHEMA_VERSION =
  "instagram-place-candidate-resolution.v2";
export const PLACE_RESOLUTION_PROCESSING_POLICY =
  "PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SAVE_PROOF_V1";
export const PLACE_RESOLUTION_REGION_POLICY_VERSION = "korean-admin-region-v1";
export const PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION =
  "apify-instagram-caption-source-preview-v2";
export const PLACE_SAVE_PROOF_MAX_BYTES = 135_168;

export const MAX_PLACE_CONTEXTS = 10;
export const MAX_RESOLVED_CANDIDATES_PER_PLACE = 5;

export const RESOLUTION_STATUSES = [
  "READY",
  "PARTIAL",
  "SOURCE_INCOMPLETE",
  "NO_CANDIDATE",
  "DISABLED",
  "BUSY",
  "SAFETY_BLOCKED",
  "INVALID_OUTPUT",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
] as const;
export type ResolutionStatus = (typeof RESOLUTION_STATUSES)[number];

export const CONTEXT_EXTRACTION_STATUSES = [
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
export type ContextExtractionStatus =
  (typeof CONTEXT_EXTRACTION_STATUSES)[number];

export const PLACE_LOOKUP_STATUSES = [
  "NOT_STARTED",
  "SOURCE_INCOMPLETE",
  "SINGLE_CANDIDATE",
  "AMBIGUOUS",
  "NO_CANDIDATE",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
] as const;
export type PlaceLookupStatus = (typeof PLACE_LOOKUP_STATUSES)[number];

export const REGION_MATCHES = [
  "VERIFIED",
  "UNVERIFIED",
  "NOT_CONSTRAINED",
] as const;
export type RegionMatch = (typeof REGION_MATCHES)[number];

export const REGION_STATUSES = ["CANONICAL", "RAW", "MISSING"] as const;
export type RegionStatus = (typeof REGION_STATUSES)[number];

export const EFFECTIVE_REGION_SOURCES = [
  "COLLECTION",
  "PLACE",
  "COLLECTION_AND_PLACE",
] as const;
export type EffectiveRegionSource = (typeof EFFECTIVE_REGION_SOURCES)[number];

export const RESOLUTION_WARNING_CODES = [
  "CAPTION_TRUNCATED",
  "PLACE_CONTEXT_LIMIT_REACHED",
  "SOME_PLACE_NAMES_MISSING",
  "SOME_CANDIDATES_UNVERIFIED",
  "SOME_LOOKUPS_FAILED",
  "CANDIDATE_LIMIT_REACHED",
  "SAVE_PROOF_UNAVAILABLE",
] as const;
export type ResolutionWarningCode = (typeof RESOLUTION_WARNING_CODES)[number];

export const RESOLUTION_REASON_CODES = [
  "DECLARED_COUNT_SHORTFALL",
  "DECLARED_COUNT_CONFLICT",
  "MIXED_PLACE_RESULTS",
  "CAPTION_NOT_FOUND",
  "PLACE_NAMES_MISSING",
  "QUERY_TOO_LONG",
  "NO_PLACE_EVIDENCE",
  "NO_MATCHING_CANDIDATE",
  "FEATURE_DISABLED",
  "PROVIDER_DISABLED",
  "PROVIDER_CONFIGURATION_INVALID",
  "CONCURRENCY_LIMITED",
  "GEMINI_SAFETY_BLOCKED",
  "EVIDENCE_MISMATCH",
  "GEMINI_OUTPUT_LIMIT",
  "GEMINI_INVALID_JSON",
  "GEMINI_SCHEMA_MISMATCH",
  "GEMINI_UNEXPECTED_RESPONSE",
  "PROVIDER_RESPONSE_TOO_LARGE",
  "REQUEST_DEADLINE_EXCEEDED",
  "APIFY_RUN_TIMED_OUT",
  "GEMINI_TIMED_OUT",
  "KAKAO_TIMED_OUT",
  "APIFY_RATE_LIMITED",
  "GEMINI_RATE_LIMITED",
  "KAKAO_RATE_LIMITED",
  "ACQUISITION_FAILED",
  "UPSTREAM_UNAVAILABLE",
  "KAKAO_FAILED",
  "PROVIDER_CLEANUP_FAILED",
  "PROVIDER_CLEANUP_UNCONFIRMED",
] as const;
export type ResolutionReasonCode = (typeof RESOLUTION_REASON_CODES)[number];

export const PLACE_LOOKUP_REASON_CODES = [
  "QUERY_TOO_LONG",
  "KAKAO_ZERO_RESULTS",
  "NO_REGION_MATCH",
  "ALL_DOCUMENTS_INVALID",
  "KAKAO_TIMED_OUT",
  "KAKAO_RATE_LIMITED",
  "KAKAO_UPSTREAM_UNAVAILABLE",
  "KAKAO_PROTOCOL_ERROR",
] as const;
export type PlaceLookupReasonCode = (typeof PLACE_LOOKUP_REASON_CODES)[number];

export type ResolutionFieldWarningCode = "EVIDENCE_MISMATCH";
export type PlaceLookupWarningCode = "CANDIDATE_LIMIT_REACHED";
export type ResolutionCanonicalProvenance = "ALIAS_TABLE" | "MODEL_INFERENCE";

export interface PlaceCandidateResolutionRequest {
  readonly url: string;
}

export interface ResolutionEvidence {
  readonly channel: "CAPTION";
  readonly quote: string;
  readonly startCodePoint: number;
  readonly endCodePoint: number;
}

export interface ResolutionStringField {
  readonly value: string | null;
  readonly evidence: ResolutionEvidence | null;
  readonly warningCodes: readonly ResolutionFieldWarningCode[];
}

export interface ResolutionCountField {
  readonly value: number | null;
  readonly evidence: ResolutionEvidence | null;
  readonly warningCodes: readonly ResolutionFieldWarningCode[];
}

export interface ResolutionBooleanField {
  readonly value: boolean | null;
  readonly evidence: ResolutionEvidence | null;
  readonly warningCodes: readonly ResolutionFieldWarningCode[];
}

export interface PlaceResolutionCollectionContext {
  readonly regionText: ResolutionStringField;
  readonly declaredPlaceCount: ResolutionCountField;
  readonly multiPlaceIntent: ResolutionBooleanField;
}

export interface ResolutionEffectiveRegion {
  readonly source: EffectiveRegionSource;
  readonly displayText: string;
  readonly canonicalFirstLevel: string | null;
  readonly lowerLevelTokens: readonly string[];
  readonly canonicalProvenance: ResolutionCanonicalProvenance | null;
  readonly policyVersion: typeof PLACE_RESOLUTION_REGION_POLICY_VERSION;
}

export interface ResolutionRejectionReasonCounts {
  readonly regionAddressConflict: number;
  readonly regionMismatch: number;
  readonly regionUnverifiable: number;
  readonly malformedDocument: number;
  readonly duplicateProviderId: number;
  readonly invalidPlaceUrl: number;
}

export interface ResolvedPlaceCandidate {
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
  readonly regionMatch: RegionMatch;
}

export interface PlaceResolutionLookup {
  readonly status: PlaceLookupStatus;
  readonly reasonCode: PlaceLookupReasonCode | null;
  readonly warningCodes: readonly PlaceLookupWarningCode[];
  readonly retryable: boolean;
  readonly observedCount: number;
  readonly retainedCount: number;
  readonly rejectedCount: number;
  readonly regionPolicyVersion: typeof PLACE_RESOLUTION_REGION_POLICY_VERSION;
  readonly rejectionReasonCounts: ResolutionRejectionReasonCounts;
  readonly requiresSelection: boolean;
  readonly candidates: readonly ResolvedPlaceCandidate[];
}

export interface PlaceContextResolution {
  readonly placeContextId: string;
  readonly placeName: ResolutionStringField;
  readonly branchHint: ResolutionStringField;
  readonly regionHint: ResolutionStringField;
  readonly addressHint: ResolutionStringField;
  readonly contextHint: ResolutionStringField;
  readonly effectiveRegion: ResolutionEffectiveRegion | null;
  readonly regionStatus: RegionStatus;
  readonly lookup: PlaceResolutionLookup;
}

export type ContextExtractionOutcome = StageOutcome<ContextExtractionStatus>;

export interface PlaceResolutionProvenance extends Omit<
  PreviewProvenance,
  "profileVersion"
> {
  readonly profileVersion: typeof PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION;
}

export interface PlaceResolutionSourceDocument extends Omit<
  PreviewDocument,
  "provenance"
> {
  readonly provenance: PlaceResolutionProvenance;
  readonly previewImageUrl: string | null;
}

export interface PlaceCandidateResolutionResponse {
  readonly schemaVersion: typeof PLACE_RESOLUTION_SCHEMA_VERSION;
  readonly requestId: string;
  readonly processingPolicy: typeof PLACE_RESOLUTION_PROCESSING_POLICY;
  readonly input: PreviewInput;
  readonly access: PreviewAccess;
  readonly document: PlaceResolutionSourceDocument | null;
  readonly acquisition: AcquisitionOutcome;
  readonly cleanup: CleanupOutcome;
  readonly contextExtraction: ContextExtractionOutcome;
  readonly collectionContext: PlaceResolutionCollectionContext | null;
  readonly places: readonly PlaceContextResolution[];
  readonly saveProof: string | null;
  readonly status: ResolutionStatus;
  readonly reasonCode: ResolutionReasonCode | null;
  readonly warningCodes: readonly ResolutionWarningCode[];
  readonly retryable: boolean;
}
