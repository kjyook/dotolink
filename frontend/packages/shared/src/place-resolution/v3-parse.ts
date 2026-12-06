import parseInheritedPlaceResolutionV3, {
  parsePlaceCandidateResolutionResponse,
  PlaceResolutionContractViolation,
} from "./parse";
import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import { PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION } from "./types";
import {
  CONTEXT_EXTRACTION_V3_STATUSES,
  CONTEXT_ORIGINS,
  PLACE_RESOLUTION_V3_PROCESSING_POLICY,
  PLACE_RESOLUTION_V3_SCHEMA_VERSION,
  PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION,
  type ContextExtractionV3,
  type PlaceCandidateResolutionResponseV3,
  type SourcePresentationTag,
  type SourcePresentationV3,
} from "./v3-types";

const ROOT_KEYS = [
  "schemaVersion",
  "requestId",
  "processingPolicy",
  "input",
  "access",
  "document",
  "acquisition",
  "cleanup",
  "contextExtraction",
  "collectionContext",
  "sourcePresentation",
  "places",
  "saveProof",
  "status",
  "reasonCode",
  "warningCodes",
  "retryable",
] as const;
const CONTEXT_KEYS = [
  "status",
  "reasonCode",
  "retryable",
  "warningCodes",
  "origin",
] as const;
const PRESENTATION_KEYS = ["status", "title", "tags"] as const;
const TAG_KEYS = ["type", "text"] as const;
const STAGE_KEYS = [
  "status",
  "reasonCode",
  "retryable",
  "warningCodes",
] as const;
const DOCUMENT_KEYS = [
  "sourceUrl",
  "shortcode",
  "resolvedContentType",
  "caption",
  "coverage",
  "provenance",
  "previewImageUrl",
] as const;
const CAPTION_KEYS = ["text", "status", "omittedReason", "byteLength"] as const;
const TAG_TYPES = ["CATEGORY", "REGION", "THEME", "USE_CASE"] as const;
const CARRYING = ["SUCCEEDED", "PARTIAL", "NO_CANDIDATE"] as const;
const CACHE = [
  "CACHE_POLICY_BLOCKED",
  "CACHE_UNAVAILABLE",
  "CACHE_INTEGRITY_FAILED",
] as const;
const PROVIDER_TERMINAL = [
  "SAFETY_BLOCKED",
  "INVALID_OUTPUT",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
] as const;
const DIAGNOSTIC = /^[A-Z][A-Z0-9_]{0,63}$/;
const FORBIDDEN = /[\p{Cc}\p{Cf}\p{So}#]/u;

function violation(path: string, message: string): never {
  throw new PlaceResolutionContractViolation(path, message);
}

function exact(
  value: unknown,
  path: string,
  keys: readonly string[],
): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value))
    violation(path, "must be an object");
  const record = value as Record<string, unknown>;
  if (Object.keys(record).length !== keys.length)
    violation(path, "has an unknown or missing member");
  for (const key of keys) {
    if (!Object.hasOwn(record, key))
      violation(`${path}.${key}`, "must be present");
  }
  for (const key of Object.keys(record)) {
    if (!keys.includes(key)) violation(`${path}.${key}`, "is not part of v3");
  }
  return record;
}

function publicText(value: unknown, path: string, max: number): string {
  if (
    typeof value !== "string" ||
    !isWellFormedUnicode(value) ||
    value.length === 0 ||
    value !== value.trim() ||
    utf8ByteLength(value) > max ||
    FORBIDDEN.test(value)
  )
    violation(path, "is not valid public text");
  return value;
}

function parseContext(value: unknown): ContextExtractionV3 {
  const record = exact(value, "$.contextExtraction", CONTEXT_KEYS);
  const status = record.status;
  const origin = record.origin;
  if (
    typeof status !== "string" ||
    !CONTEXT_EXTRACTION_V3_STATUSES.includes(status as never)
  )
    violation("$.contextExtraction.status", "is not a v3 status");
  if (typeof origin !== "string" || !CONTEXT_ORIGINS.includes(origin as never))
    violation("$.contextExtraction.origin", "is not a v3 origin");
  if (typeof record.retryable !== "boolean")
    violation("$.contextExtraction.retryable", "must be boolean");
  if (!Array.isArray(record.warningCodes) || record.warningCodes.length !== 0)
    violation(
      "$.contextExtraction.warningCodes",
      "must be the closed empty array",
    );
  if (
    record.reasonCode !== null &&
    (typeof record.reasonCode !== "string" ||
      !DIAGNOSTIC.test(record.reasonCode))
  )
    violation(
      "$.contextExtraction.reasonCode",
      "must be null or diagnostic code",
    );
  const reasonAbsent = status === "NOT_STARTED" || status === "SUCCEEDED";
  if (reasonAbsent !== (record.reasonCode === null))
    violation("$.contextExtraction.reasonCode", "does not match status");
  if (CARRYING.includes(status as never) && origin === "NONE")
    violation(
      "$.contextExtraction.origin",
      "carrying status requires provenance",
    );
  if (
    ["NOT_STARTED", "DISABLED", "SKIPPED"].includes(status) &&
    origin !== "NONE"
  )
    violation(
      "$.contextExtraction.origin",
      "pre-provider terminal requires NONE",
    );
  if (CACHE.includes(status as never) && origin !== "NONE")
    violation("$.contextExtraction.origin", "cache terminal requires NONE");
  if (
    PROVIDER_TERMINAL.includes(status as never) &&
    !(
      status === "TIMED_OUT" &&
      record.reasonCode === "SOURCE_CONTEXT_CACHE_TIMED_OUT"
    ) &&
    origin !== "GEMINI_CURRENT_REQUEST"
  )
    violation(
      "$.contextExtraction.origin",
      "Gemini terminal requires current-request origin",
    );
  return record as unknown as ContextExtractionV3;
}

function parsePresentation(value: unknown): SourcePresentationV3 {
  const record = exact(value, "$.sourcePresentation", PRESENTATION_KEYS);
  if (record.status !== "AVAILABLE" && record.status !== "NOT_STATED")
    violation("$.sourcePresentation.status", "is not a presentation status");
  const title =
    record.title === null
      ? null
      : publicText(record.title, "$.sourcePresentation.title", 240);
  if (!Array.isArray(record.tags) || record.tags.length > 4)
    violation("$.sourcePresentation.tags", "must contain at most four tags");
  const seen = new Set<string>();
  const tags: SourcePresentationTag[] = record.tags.map((value, index) => {
    const tag = exact(value, `$.sourcePresentation.tags[${index}]`, TAG_KEYS);
    if (typeof tag.type !== "string" || !TAG_TYPES.includes(tag.type as never))
      violation(
        `$.sourcePresentation.tags[${index}].type`,
        "is not a tag type",
      );
    const text = publicText(
      tag.text,
      `$.sourcePresentation.tags[${index}].text`,
      64,
    );
    const normalized = `${tag.type}\u0000${text.trim().toLocaleLowerCase("und")}`;
    if (seen.has(normalized))
      violation("$.sourcePresentation.tags", "contains a duplicate");
    seen.add(normalized);
    return { type: tag.type as SourcePresentationTag["type"], text };
  });
  const available = title !== null || tags.length > 0;
  if (available !== (record.status === "AVAILABLE"))
    violation(
      "$.sourcePresentation.status",
      "must be derived from title and tags",
    );
  return { status: record.status, title, tags } as SourcePresentationV3;
}

function validateCacheTerminal(
  root: Record<string, unknown>,
  context: ContextExtractionV3,
): void {
  if (
    !CACHE.includes(context.status as never) &&
    !(
      context.status === "TIMED_OUT" &&
      context.reasonCode === "SOURCE_CONTEXT_CACHE_TIMED_OUT"
    ) &&
    !(
      context.status === "DISABLED" &&
      (context.reasonCode === "SOURCE_CONTEXT_CACHE_DISABLED" ||
        context.reasonCode === "SOURCE_CONTEXT_CACHE_NOT_READY")
    )
  )
    return;
  if (context.origin !== "NONE")
    violation("$.contextExtraction.origin", "cache terminal requires NONE");
  if (context.retryable !== root.retryable)
    violation(
      "$.contextExtraction.retryable",
      "must match the cache root tuple",
    );
  if (
    root.sourcePresentation !== null ||
    root.saveProof !== null ||
    !Array.isArray(root.places) ||
    root.places.length !== 0 ||
    !Array.isArray(root.warningCodes) ||
    root.warningCodes.length !== 0
  )
    violation("$", "cache terminal must not expose derived values");
  const tuple = `${context.status}|${context.reasonCode}|${root.status}|${root.reasonCode}|${root.retryable}`;
  const allowed = new Set([
    "CACHE_POLICY_BLOCKED|SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED|POLICY_BLOCKED|SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED|false",
    "CACHE_POLICY_BLOCKED|SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION|SOURCE_INCOMPLETE|SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION|false",
    "CACHE_UNAVAILABLE|SOURCE_CONTEXT_CACHE_UNAVAILABLE|FAILED|SOURCE_CONTEXT_CACHE_UNAVAILABLE|true",
    "CACHE_INTEGRITY_FAILED|SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE|FAILED|SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE|false",
    "TIMED_OUT|SOURCE_CONTEXT_CACHE_TIMED_OUT|TIMED_OUT|REQUEST_DEADLINE_EXCEEDED|true",
    "DISABLED|SOURCE_CONTEXT_CACHE_DISABLED|DISABLED|FEATURE_DISABLED|false",
    "DISABLED|SOURCE_CONTEXT_CACHE_NOT_READY|DISABLED|PROVIDER_CONFIGURATION_INVALID|false",
  ]);
  if (!allowed.has(tuple)) violation("$", "invalid cache terminal tuple");

  const acquisition = exact(root.acquisition, "$.acquisition", STAGE_KEYS);
  const cleanup = exact(root.cleanup, "$.cleanup", STAGE_KEYS);
  const acquisitionWarnings = acquisition.warningCodes;
  if (
    !Array.isArray(acquisitionWarnings) ||
    acquisitionWarnings.some((warning) => typeof warning !== "string")
  )
    violation("$.acquisition.warningCodes", "must be an array of strings");
  const cleanAcquisition =
    acquisition.reasonCode === null &&
    acquisition.retryable === false &&
    (acquisitionWarnings.length === 0 ||
      (acquisition.status === "SUCCEEDED" &&
        acquisitionWarnings.length === 1 &&
        acquisitionWarnings[0] === "RESOLVED_TYPE_CONFLICT"));
  const publicRejectionAcquisition =
    acquisition.status === "FAILED" &&
    acquisition.reasonCode === "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED" &&
    acquisition.retryable === false &&
    acquisitionWarnings.length === 0;
  const cleanupWarnings = cleanup.warningCodes;
  if (
    !Array.isArray(cleanupWarnings) ||
    cleanupWarnings.some((warning) => typeof warning !== "string")
  )
    violation("$.cleanup.warningCodes", "must be an array of strings");
  const cleanCleanup =
    cleanup.reasonCode === null &&
    cleanup.retryable === false &&
    cleanupWarnings.length === 0;
  const closedCleanupFailure =
    cleanup.status === "FAILED" &&
    (cleanup.reasonCode === "PROVIDER_CLEANUP_FAILED" ||
      cleanup.reasonCode === "PROVIDER_CLEANUP_UNCONFIRMED") &&
    cleanup.retryable === false &&
    cleanupWarnings.length === 0;
  const document =
    root.document === null
      ? null
      : exact(root.document, "$.document", DOCUMENT_KEYS);
  const caption =
    document === null
      ? null
      : exact(document.caption, "$.document.caption", CAPTION_KEYS);
  const successfulAcquisition =
    acquisition.status === "SUCCEEDED" &&
    cleanAcquisition &&
    cleanup.status === "SUCCEEDED" &&
    cleanCleanup;
  const collected = caption?.status === "COLLECTED";
  const publicRejection =
    document === null &&
    publicRejectionAcquisition &&
    ((cleanup.status === "NOT_APPLICABLE" && cleanCleanup) ||
      (cleanup.status === "SUCCEEDED" && cleanCleanup) ||
      closedCleanupFailure);
  let validAcquisitionTuple = false;
  switch (context.reasonCode) {
    case "SOURCE_CONTEXT_CACHE_DISABLED":
    case "SOURCE_CONTEXT_CACHE_NOT_READY":
      validAcquisitionTuple =
        document === null &&
        acquisition.status === "NOT_STARTED" &&
        cleanAcquisition &&
        cleanup.status === "NOT_APPLICABLE" &&
        cleanCleanup;
      break;
    case "SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED":
      validAcquisitionTuple =
        publicRejection || (collected && successfulAcquisition);
      break;
    case "SOURCE_CONTEXT_CACHE_REQUIRES_COMPLETE_CAPTION":
      validAcquisitionTuple =
        caption?.status === "TRUNCATED" && successfulAcquisition;
      break;
    case "SOURCE_CONTEXT_CACHE_UNAVAILABLE":
    case "SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE":
    case "SOURCE_CONTEXT_CACHE_TIMED_OUT":
      validAcquisitionTuple = collected && successfulAcquisition;
      break;
  }
  if (!validAcquisitionTuple)
    violation(
      "$",
      "cache terminal has an invalid acquisition/document/cleanup tuple",
    );
}

function isPostAcquisitionModelPreflight(
  root: Record<string, unknown>,
  context: ContextExtractionV3,
): boolean {
  if (
    root.document === null ||
    context.status !== "DISABLED" ||
    (context.reasonCode !== "GEMINI_DISABLED" &&
      context.reasonCode !== "GEMINI_CONFIGURATION_INVALID")
  )
    return false;
  const acquisition = exact(root.acquisition, "$.acquisition", STAGE_KEYS);
  const cleanup = exact(root.cleanup, "$.cleanup", STAGE_KEYS);
  const expectedReason =
    context.reasonCode === "GEMINI_DISABLED"
      ? "PROVIDER_DISABLED"
      : "PROVIDER_CONFIGURATION_INVALID";
  if (
    acquisition.status !== "SUCCEEDED" ||
    cleanup.status !== "SUCCEEDED" ||
    context.origin !== "NONE" ||
    context.retryable ||
    root.collectionContext !== null ||
    root.sourcePresentation !== null ||
    !Array.isArray(root.places) ||
    root.places.length !== 0 ||
    root.saveProof !== null ||
    root.status !== "DISABLED" ||
    root.reasonCode !== expectedReason ||
    !Array.isArray(root.warningCodes) ||
    root.warningCodes.length !== 0 ||
    root.retryable !== false
  )
    violation("$", "invalid post-acquisition Gemini preflight tuple");
  return true;
}

/** Strict v3 parser with shared envelope validation and assigned evidence policy. */
export function parsePlaceCandidateResolutionResponseV3(
  value: unknown,
): PlaceCandidateResolutionResponseV3 {
  const root = exact(value, "$", ROOT_KEYS);
  if (root.schemaVersion !== PLACE_RESOLUTION_V3_SCHEMA_VERSION)
    violation("$.schemaVersion", "is not v3");
  if (root.processingPolicy !== PLACE_RESOLUTION_V3_PROCESSING_POLICY)
    violation("$.processingPolicy", "is not the v3 policy");
  const context = parseContext(root.contextExtraction);
  const carries = CARRYING.includes(context.status as never);
  const presentation =
    root.sourcePresentation === null
      ? null
      : parsePresentation(root.sourcePresentation);
  if (
    carries !== (presentation !== null) ||
    carries !== (root.collectionContext !== null)
  )
    violation(
      "$",
      "context, collection and source presentation nullability disagree",
    );
  validateCacheTerminal(root, context);

  const postAcquisitionModelPreflight = isPostAcquisitionModelPreflight(
    root,
    context,
  );

  if (root.document !== null) {
    const document = exact(root.document, "$.document", DOCUMENT_KEYS);
    const provenance = exact(document.provenance, "$.document.provenance", [
      "method",
      "actorId",
      "configuredBuild",
      "returnedBuild",
      "profileVersion",
      "collectedAt",
    ]);
    if (
      provenance.profileVersion !== PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION
    )
      violation(
        "$.document.provenance.profileVersion",
        "is not the cache-only profile",
      );
  }

  const cacheTerminal =
    CACHE.includes(context.status as never) ||
    (context.status === "TIMED_OUT" &&
      context.reasonCode === "SOURCE_CONTEXT_CACHE_TIMED_OUT") ||
    (context.status === "DISABLED" &&
      (context.reasonCode === "SOURCE_CONTEXT_CACHE_DISABLED" ||
        context.reasonCode === "SOURCE_CONTEXT_CACHE_NOT_READY"));
  const shadow = JSON.parse(JSON.stringify(root)) as Record<string, unknown>;
  shadow.schemaVersion = "instagram-place-candidate-resolution.v2";
  shadow.processingPolicy =
    "PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SAVE_PROOF_V1";
  delete shadow.sourcePresentation;
  if (shadow.document !== null) {
    const document = shadow.document as Record<string, unknown>;
    const provenance = document.provenance as Record<string, unknown>;
    provenance.profileVersion = PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION;
  }
  if (!cacheTerminal && !postAcquisitionModelPreflight) {
    const shadowContext = {
      ...(shadow.contextExtraction as Record<string, unknown>),
    };
    delete shadowContext.origin;
    shadow.contextExtraction = shadowContext;
    parseInheritedPlaceResolutionV3(shadow);
  } else {
    const acquired =
      (root.acquisition as Record<string, unknown>)?.status === "SUCCEEDED";
    if (!acquired) {
      shadow.acquisition = {
        status: "NOT_STARTED",
        reasonCode: null,
        retryable: false,
        warningCodes: [],
      };
      shadow.cleanup = {
        status: "NOT_APPLICABLE",
        reasonCode: null,
        retryable: false,
        warningCodes: [],
      };
    }
    shadow.contextExtraction = acquired
      ? {
          status: "INVALID_OUTPUT",
          reasonCode: "GEMINI_INVALID_JSON",
          retryable: false,
          warningCodes: [],
        }
      : {
          status: "DISABLED",
          reasonCode: "GEMINI_DISABLED",
          retryable: false,
          warningCodes: [],
        };
    shadow.collectionContext = null;
    shadow.places = [];
    shadow.saveProof = null;
    const shadowCaptionStatus = (
      (shadow.document as Record<string, unknown> | null)?.caption as
        Record<string, unknown> | undefined
    )?.status;
    shadow.warningCodes =
      shadowCaptionStatus === "TRUNCATED" ? ["CAPTION_TRUNCATED"] : [];
    shadow.status = acquired ? "INVALID_OUTPUT" : "DISABLED";
    shadow.reasonCode = acquired ? "GEMINI_INVALID_JSON" : "PROVIDER_DISABLED";
    shadow.retryable = false;
    parsePlaceCandidateResolutionResponse(shadow);
  }
  const result: unknown = {
    ...root,
    contextExtraction: context,
    sourcePresentation: presentation,
  };
  return result as PlaceCandidateResolutionResponseV3;
}

export const sourcePresentationFieldReaders = {
  context: parseContext,
  presentation: parsePresentation,
  cacheTerminal: validateCacheTerminal,
};
