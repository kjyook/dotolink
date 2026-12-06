import type {
  PlaceCandidateResolutionResponse,
  PlaceResolutionCollectionContext,
  PlaceContextResolution,
  ResolutionWarningCode,
} from "./types";

export const PLACE_RESOLUTION_V3_SCHEMA_VERSION =
  "instagram-place-candidate-resolution.v3" as const;
export const PLACE_RESOLUTION_V3_PROCESSING_POLICY =
  "PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SOURCE_PRESENTATION_AND_SAVE_PROOF_V2" as const;
export const PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION =
  "apify-instagram-caption-public-derived-cache-v1" as const;

export const CONTEXT_EXTRACTION_V3_STATUSES = [
  "NOT_STARTED", "SUCCEEDED", "PARTIAL", "NO_CANDIDATE", "SAFETY_BLOCKED",
  "INVALID_OUTPUT", "DISABLED", "TIMED_OUT", "RATE_LIMITED", "FAILED", "SKIPPED",
  "CACHE_POLICY_BLOCKED", "CACHE_UNAVAILABLE", "CACHE_INTEGRITY_FAILED",
] as const;
export type ContextExtractionV3Status =
  (typeof CONTEXT_EXTRACTION_V3_STATUSES)[number];

export const CONTEXT_ORIGINS = [
  "GEMINI_CURRENT_REQUEST", "SHARED_VALIDATED_CACHE", "NONE",
] as const;
export type ContextOrigin = (typeof CONTEXT_ORIGINS)[number];

export type ResolutionV3Status =
  | PlaceCandidateResolutionResponse["status"]
  | "POLICY_BLOCKED";

export type ResolutionV3ReasonCode =
  | PlaceCandidateResolutionResponse["reasonCode"]
  | "SOURCE_CONTEXT_CACHE_DISABLED"
  | "SOURCE_CONTEXT_CACHE_NOT_READY"
  | "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED"
  | "SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION"
  | "SOURCE_CONTEXT_CACHE_UNAVAILABLE"
  | "SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE"
  | "SOURCE_CONTEXT_CACHE_TIMED_OUT";

export type SourcePresentationStatus = "AVAILABLE" | "NOT_STATED";
export type SourcePresentationTagType = "CATEGORY" | "REGION" | "THEME" | "USE_CASE";

export interface SourcePresentationTag {
  readonly type: SourcePresentationTagType;
  readonly text: string;
}

export interface SourcePresentationV3 {
  readonly status: SourcePresentationStatus;
  readonly title: string | null;
  readonly tags: readonly SourcePresentationTag[];
}

export interface ContextExtractionV3 {
  readonly status: ContextExtractionV3Status;
  readonly reasonCode: string | null;
  readonly retryable: boolean;
  readonly warningCodes: readonly string[];
  readonly origin: ContextOrigin;
}

export interface PlaceCandidateResolutionResponseV3 extends Omit<
  PlaceCandidateResolutionResponse,
  | "schemaVersion"
  | "processingPolicy"
  | "document"
  | "contextExtraction"
  | "collectionContext"
  | "status"
  | "reasonCode"
> {
  readonly schemaVersion: typeof PLACE_RESOLUTION_V3_SCHEMA_VERSION;
  readonly processingPolicy: typeof PLACE_RESOLUTION_V3_PROCESSING_POLICY;
  readonly document: (Omit<NonNullable<PlaceCandidateResolutionResponse["document"]>, "provenance"> & {
    readonly provenance: Omit<NonNullable<PlaceCandidateResolutionResponse["document"]>["provenance"], "profileVersion"> & {
      readonly profileVersion: typeof PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION;
    };
  }) | null;
  readonly contextExtraction: ContextExtractionV3;
  readonly collectionContext: PlaceResolutionCollectionContext | null;
  readonly sourcePresentation: SourcePresentationV3 | null;
  readonly places: readonly PlaceContextResolution[];
  readonly status: ResolutionV3Status;
  readonly reasonCode: ResolutionV3ReasonCode;
  readonly warningCodes: readonly ResolutionWarningCode[];
}

export interface SourcePresentationViewModel {
  readonly title: string | null;
  readonly tags: readonly SourcePresentationTag[];
}
