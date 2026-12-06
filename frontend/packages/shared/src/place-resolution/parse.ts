import { validateAssignedEvidenceV3 } from "./v3-evidence";
import {
  codePointLength,
  codePointSlice,
  isWellFormedUnicode,
  lowestOccurrenceStart,
  utf8ByteLength,
} from "../extraction/code-points";
import type {
  AccessDecision,
  AcquisitionOutcome,
  AcquisitionStatus,
  CaptionStatus,
  CleanupOutcome,
  CleanupStatus,
  InputRouteKind,
  PreviewAccess,
  PreviewCaption,
  PreviewCoverage,
  PreviewCoverageChannel,
  PreviewInput,
  StageOutcome,
} from "../extraction/types";
import {
  ACCESS_DECISIONS,
  ACQUISITION_STATUSES,
  APIFY_ACQUISITION_METHOD,
  APIFY_ACTOR_ID,
  CAPTION_MAX_BYTES,
  CAPTION_STATUSES,
  CLEANUP_STATUSES,
  EXTRACTION_ACCESS_POLICY_VERSION,
  EXTRACTION_INPUT_PLATFORM,
  INPUT_ROUTE_KINDS,
  RESOLVED_CONTENT_TYPES,
} from "../extraction/types";
import { parseCanonicalInstagramUrl } from "../extraction/url";
import type {
  ContextExtractionOutcome,
  ContextExtractionStatus,
  EffectiveRegionSource,
  PlaceCandidateResolutionRequest,
  PlaceCandidateResolutionResponse,
  PlaceContextResolution,
  PlaceLookupReasonCode,
  PlaceLookupStatus,
  PlaceResolutionCollectionContext,
  PlaceResolutionLookup,
  PlaceResolutionProvenance,
  PlaceResolutionSourceDocument,
  RegionMatch,
  RegionStatus,
  ResolutionBooleanField,
  ResolutionCountField,
  ResolutionEffectiveRegion,
  ResolutionEvidence,
  ResolutionReasonCode,
  ResolutionRejectionReasonCounts,
  ResolutionStatus,
  ResolutionStringField,
  ResolutionWarningCode,
  ResolvedPlaceCandidate,
} from "./types";
import {
  CONTEXT_EXTRACTION_STATUSES,
  EFFECTIVE_REGION_SOURCES,
  MAX_PLACE_CONTEXTS,
  MAX_RESOLVED_CANDIDATES_PER_PLACE,
  PLACE_LOOKUP_REASON_CODES,
  PLACE_LOOKUP_STATUSES,
  PLACE_RESOLUTION_PROCESSING_POLICY,
  PLACE_RESOLUTION_REGION_POLICY_VERSION,
  PLACE_RESOLUTION_SCHEMA_VERSION,
  PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION,
  PLACE_SAVE_PROOF_MAX_BYTES,
  REGION_MATCHES,
  REGION_STATUSES,
  RESOLUTION_REASON_CODES,
  RESOLUTION_STATUSES,
  RESOLUTION_WARNING_CODES,
} from "./types";
import { isPlaceResolutionSourcePreviewUrl } from "./source-preview";

export class PlaceResolutionContractViolation extends Error {
  readonly path: string;

  constructor(path: string, message: string) {
    super(`${path}: ${message}`);
    this.name = "PlaceResolutionContractViolation";
    this.path = path;
  }
}

const REQUEST_ID_PATTERN = /^[\x21-\x7e]{1,64}$/;
const DIAGNOSTIC_CODE_PATTERN = /^[A-Z][A-Z0-9_]{0,63}$/;
const NUMERIC_BUILD_PATTERN = /^\d+\.\d+\.\d+$/;
const COLLECTED_AT_PATTERN = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$/;
const SHORTCODE_PATTERN = /^[A-Za-z0-9_-]{5,64}$/;
const PLACE_CONTEXT_ID_PATTERN = /^pc-(?:10|[1-9])$/;
const CANDIDATE_ID_PATTERN = /^kc-(?:10|[1-9])-[1-5]$/;
const PROVIDER_PLACE_ID_PATTERN = /^\d{1,32}$/;
const SAVE_PROOF_KID_PATTERN = /^[A-Za-z0-9_-]{1,32}$/;
const BASE64_URL_ALPHABET =
  "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
const BASE64_URL_PATTERN = /^[A-Za-z0-9_-]+$/;

const ACQUISITION_DISABLED_REASONS = [
  "FEATURE_DISABLED",
  "PROVIDER_DISABLED",
  "MISSING_CONFIGURATION",
  "PROVIDER_CONFIGURATION_INVALID",
  "APIFY_BUILD_UNAVAILABLE",
  "APIFY_COST_LIMIT_UNAVAILABLE",
] as const;
const ACQUISITION_FAILED_REASONS = [
  "UPSTREAM_UNAVAILABLE",
  "APIFY_RUN_ID_UNKNOWN",
  "APIFY_RESULT_SHAPE_INVALID",
  "APIFY_RUN_FAILED",
  "APIFY_COST_LIMIT_UNAVAILABLE",
  "APIFY_BUILD_UNAVAILABLE",
  "PROVIDER_RESPONSE_TOO_LARGE",
  "INTERNAL_ERROR",
  "APIFY_BUILD_MISMATCH",
  "APIFY_RESULT_EMPTY",
  "APIFY_RESULT_FANOUT",
  "SOURCE_TARGET_MISMATCH",
] as const;
const CONTEXT_PARTIAL_REASONS = [
  "EVIDENCE_MISMATCH",
  "DUPLICATE_PLACE_CONTEXT",
  "DECLARED_COUNT_CONFLICT",
  "DECLARED_COUNT_SHORTFALL",
] as const;
const CONTEXT_INVALID_REASONS = [
  "EVIDENCE_MISMATCH",
  "GEMINI_OUTPUT_LIMIT",
  "GEMINI_INVALID_JSON",
  "GEMINI_SCHEMA_MISMATCH",
  "GEMINI_UNEXPECTED_RESPONSE",
  "PROVIDER_RESPONSE_TOO_LARGE",
] as const;
const CONTEXT_CARRYING: readonly ContextExtractionStatus[] = [
  "SUCCEEDED",
  "PARTIAL",
  "NO_CANDIDATE",
];
const CONTEXT_PROVIDER_CALLED: readonly ContextExtractionStatus[] = [
  ...CONTEXT_CARRYING,
  "SAFETY_BLOCKED",
  "INVALID_OUTPUT",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
];

function violation(path: string, message: string): never {
  throw new PlaceResolutionContractViolation(path, message);
}

function exactObject(
  value: unknown,
  path: string,
  keys: readonly string[],
): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    violation(path, "must be a JSON object");
  }
  const record = value as Record<string, unknown>;
  for (const key of Object.keys(record)) {
    if (!keys.includes(key)) {
      violation(`${path}.${key}`, "is not part of the contract");
    }
  }
  for (const key of keys) {
    if (!Object.hasOwn(record, key)) {
      violation(`${path}.${key}`, "must be present (explicit null when empty)");
    }
  }
  return record;
}

function requireString(value: unknown, path: string): string {
  if (typeof value !== "string") violation(path, "must be a string");
  return value;
}

function requireStringOrNull(value: unknown, path: string): string | null {
  if (value !== null && typeof value !== "string")
    violation(path, "must be a string or null");
  return value as string | null;
}

function requireBoolean(value: unknown, path: string): boolean {
  if (typeof value !== "boolean") violation(path, "must be a boolean");
  return value;
}

function requireBooleanOrNull(value: unknown, path: string): boolean | null {
  if (value !== null && typeof value !== "boolean")
    violation(path, "must be a boolean or null");
  return value as boolean | null;
}

function requireInt(value: unknown, path: string): number {
  if (typeof value !== "number" || !Number.isInteger(value))
    violation(path, "must be an integer");
  return value;
}

function requireNumber(value: unknown, path: string): number {
  if (typeof value !== "number" || !Number.isFinite(value))
    violation(path, "must be a finite number");
  return value;
}

function requireLiteral<Literal extends string>(
  value: unknown,
  path: string,
  literal: Literal,
): Literal {
  if (value !== literal) violation(path, `must be exactly "${literal}"`);
  return literal;
}

function requireEnum<Value extends string>(
  value: unknown,
  path: string,
  allowed: readonly Value[],
): Value {
  if (
    typeof value !== "string" ||
    !(allowed as readonly string[]).includes(value)
  ) {
    violation(path, `must be one of ${allowed.join(", ")}`);
  }
  return value as Value;
}

function requireEnumOrNull<Value extends string>(
  value: unknown,
  path: string,
  allowed: readonly Value[],
): Value | null {
  return value === null ? null : requireEnum(value, path, allowed);
}

function requireArray(value: unknown, path: string): readonly unknown[] {
  if (!Array.isArray(value)) violation(path, "must be an array");
  return value;
}

function requireUniqueEnumArray<Value extends string>(
  value: unknown,
  path: string,
  allowed: readonly Value[],
): readonly Value[] {
  const entries = requireArray(value, path).map((entry, index) =>
    requireEnum(entry, `${path}[${index}]`, allowed),
  );
  if (new Set(entries).size !== entries.length)
    violation(path, "must not contain duplicates");
  return entries;
}

function requireNonblank(value: unknown, path: string): string {
  const parsed = requireString(value, path);
  if (!isWellFormedUnicode(parsed) || parsed.trim().length === 0) {
    violation(path, "must be a non-blank well-formed string");
  }
  return parsed;
}

function requireNullableNonblank(value: unknown, path: string): string | null {
  return value === null ? null : requireNonblank(value, path);
}

function canonicalBase64UrlDecodedLength(value: string): number | null {
  if (!BASE64_URL_PATTERN.test(value) || value.length % 4 === 1) return null;
  const remainder = value.length % 4;
  const last = BASE64_URL_ALPHABET.indexOf(value.at(-1) ?? "");
  if (last < 0 || (remainder === 2 && (last & 0x0f) !== 0)) return null;
  if (remainder === 3 && (last & 0x03) !== 0) return null;
  return Math.floor((value.length * 6) / 8);
}

function parseSaveProof(value: unknown, path: string): string | null {
  if (value === null) return null;
  const proof = requireString(value, path);
  if (utf8ByteLength(proof) > PLACE_SAVE_PROOF_MAX_BYTES) {
    violation(path, "exceeds the bounded ASCII envelope");
  }
  const segments = proof.split(".");
  if (
    segments.length !== 4 ||
    segments[0] !== "ppsp1" ||
    !SAVE_PROOF_KID_PATTERN.test(segments[1] ?? "")
  ) {
    violation(path, "has an invalid outer grammar");
  }
  const nonce = segments[2] ?? "";
  const ciphertext = segments[3] ?? "";
  const nonceBytes = canonicalBase64UrlDecodedLength(nonce);
  const ciphertextBytes = canonicalBase64UrlDecodedLength(ciphertext);
  if (
    nonce.length !== 16 ||
    nonceBytes !== 12 ||
    ciphertextBytes === null ||
    ciphertextBytes < 17 ||
    ciphertextBytes > 98_320
  ) {
    violation(path, "has an invalid canonical base64url envelope");
  }
  return proof;
}

function sameEvidence(
  left: ResolutionEvidence | null,
  right: ResolutionEvidence | null,
): boolean {
  return JSON.stringify(left) === JSON.stringify(right);
}

export function parsePlaceCandidateResolutionRequest(
  value: unknown,
): PlaceCandidateResolutionRequest {
  const record = exactObject(value, "request", ["url"]);
  return { url: requireString(record["url"], "request.url") };
}

function parseInput(value: unknown, path: string): PreviewInput {
  const record = exactObject(value, path, [
    "platform",
    "normalizedUrl",
    "inputRouteKind",
  ]);
  const normalizedUrl = requireString(
    record["normalizedUrl"],
    `${path}.normalizedUrl`,
  );
  const inputRouteKind = requireEnum<InputRouteKind>(
    record["inputRouteKind"],
    `${path}.inputRouteKind`,
    INPUT_ROUTE_KINDS,
  );
  const parsed = parseCanonicalInstagramUrl(normalizedUrl);
  if (parsed === null)
    violation(`${path}.normalizedUrl`, "must be a canonical Instagram URL");
  if (parsed.inputRouteKind !== inputRouteKind) {
    violation(`${path}.inputRouteKind`, "must match normalizedUrl");
  }
  return {
    platform: requireLiteral(
      record["platform"],
      `${path}.platform`,
      EXTRACTION_INPUT_PLATFORM,
    ),
    normalizedUrl,
    inputRouteKind,
  };
}

function parseAccess(value: unknown, path: string): PreviewAccess {
  const record = exactObject(value, path, ["decision", "policyVersion"]);
  return {
    decision: requireEnum<AccessDecision>(
      record["decision"],
      `${path}.decision`,
      ACCESS_DECISIONS,
    ),
    policyVersion: requireLiteral(
      record["policyVersion"],
      `${path}.policyVersion`,
      EXTRACTION_ACCESS_POLICY_VERSION,
    ),
  };
}

function parseCaption(value: unknown, path: string): PreviewCaption {
  const record = exactObject(value, path, [
    "text",
    "status",
    "omittedReason",
    "byteLength",
  ]);
  const text = requireStringOrNull(record["text"], `${path}.text`);
  const status = requireEnum<CaptionStatus>(
    record["status"],
    `${path}.status`,
    CAPTION_STATUSES,
  );
  const omittedReason = record["omittedReason"];
  const byteLength = requireInt(record["byteLength"], `${path}.byteLength`);
  if (status === "OMITTED") {
    if (
      text !== null ||
      omittedReason !== "CAPTION_NOT_FOUND" ||
      byteLength !== 0
    ) {
      violation(path, "OMITTED caption has an invalid tuple");
    }
    return {
      text: null,
      status,
      omittedReason: "CAPTION_NOT_FOUND",
      byteLength: 0,
    };
  }
  if (
    text === null ||
    !isWellFormedUnicode(text) ||
    text.trim().length === 0 ||
    omittedReason !== null ||
    byteLength < 1 ||
    byteLength !== utf8ByteLength(text) ||
    byteLength > CAPTION_MAX_BYTES
  ) {
    violation(path, `${status} caption has an invalid tuple`);
  }
  return { text, status, omittedReason: null, byteLength };
}

function parseCoverageChannel(
  value: unknown,
  path: string,
): PreviewCoverageChannel {
  const record = exactObject(value, path, ["status", "omittedReason"]);
  const status = requireEnum<CaptionStatus>(
    record["status"],
    `${path}.status`,
    CAPTION_STATUSES,
  );
  const omittedReason = requireEnumOrNull(
    record["omittedReason"],
    `${path}.omittedReason`,
    ["CAPTION_NOT_FOUND", "NOT_REQUESTED_BY_SCOPE"] as const,
  );
  if ((status === "OMITTED") !== (omittedReason !== null)) {
    violation(path, "omittedReason must exist exactly for OMITTED");
  }
  return { status, omittedReason };
}

function parseCoverage(
  value: unknown,
  path: string,
  caption: PreviewCaption,
): PreviewCoverage {
  const record = exactObject(value, path, ["overall", "channels"]);
  const channels = exactObject(record["channels"], `${path}.channels`, [
    "caption",
    "body",
    "visibleText",
  ]);
  const captionChannel = parseCoverageChannel(
    channels["caption"],
    `${path}.channels.caption`,
  );
  const body = parseCoverageChannel(channels["body"], `${path}.channels.body`);
  const visibleText = parseCoverageChannel(
    channels["visibleText"],
    `${path}.channels.visibleText`,
  );
  if (
    captionChannel.status !== caption.status ||
    captionChannel.omittedReason !== caption.omittedReason
  ) {
    violation(`${path}.channels.caption`, "must mirror document.caption");
  }
  for (const [name, channel] of [
    ["body", body],
    ["visibleText", visibleText],
  ] as const) {
    if (
      channel.status !== "OMITTED" ||
      channel.omittedReason !== "NOT_REQUESTED_BY_SCOPE"
    ) {
      violation(
        `${path}.channels.${name}`,
        "must remain NOT_REQUESTED_BY_SCOPE",
      );
    }
  }
  const overall = requireEnum(record["overall"], `${path}.overall`, [
    "PARTIAL",
    "UNKNOWN",
  ] as const);
  const expectedOverall = caption.status === "OMITTED" ? "UNKNOWN" : "PARTIAL";
  if (overall !== expectedOverall)
    violation(`${path}.overall`, `must be ${expectedOverall}`);
  return { overall, channels: { caption: captionChannel, body, visibleText } };
}

function parseProvenance(
  value: unknown,
  path: string,
): PlaceResolutionProvenance {
  const record = exactObject(value, path, [
    "method",
    "actorId",
    "configuredBuild",
    "returnedBuild",
    "profileVersion",
    "collectedAt",
  ]);
  const configuredBuild = requireString(
    record["configuredBuild"],
    `${path}.configuredBuild`,
  );
  const returnedBuild = requireString(
    record["returnedBuild"],
    `${path}.returnedBuild`,
  );
  const collectedAt = requireString(
    record["collectedAt"],
    `${path}.collectedAt`,
  );
  const instant = Date.parse(collectedAt);
  if (
    !NUMERIC_BUILD_PATTERN.test(configuredBuild) ||
    !NUMERIC_BUILD_PATTERN.test(returnedBuild)
  ) {
    violation(path, "builds must use numeric MAJOR.MINOR.BUILD");
  }
  if (
    !COLLECTED_AT_PATTERN.test(collectedAt) ||
    !Number.isFinite(instant) ||
    new Date(instant).toISOString() !== collectedAt
  ) {
    violation(
      `${path}.collectedAt`,
      "must be a canonical UTC millisecond instant",
    );
  }
  return {
    method: requireLiteral(
      record["method"],
      `${path}.method`,
      APIFY_ACQUISITION_METHOD,
    ),
    actorId: requireLiteral(
      record["actorId"],
      `${path}.actorId`,
      APIFY_ACTOR_ID,
    ),
    configuredBuild,
    returnedBuild,
    profileVersion: requireLiteral(
      record["profileVersion"],
      `${path}.profileVersion`,
      PLACE_RESOLUTION_SOURCE_PREVIEW_PROFILE_VERSION,
    ),
    collectedAt,
  };
}

function parseDocument(
  value: unknown,
  path: string,
): PlaceResolutionSourceDocument {
  const record = exactObject(value, path, [
    "sourceUrl",
    "shortcode",
    "resolvedContentType",
    "caption",
    "coverage",
    "provenance",
    "previewImageUrl",
  ]);
  const sourceUrl = requireString(record["sourceUrl"], `${path}.sourceUrl`);
  const shortcode = requireString(record["shortcode"], `${path}.shortcode`);
  const parsed = parseCanonicalInstagramUrl(sourceUrl);
  if (parsed === null)
    violation(`${path}.sourceUrl`, "must be a canonical Instagram URL");
  if (!SHORTCODE_PATTERN.test(shortcode) || parsed.shortcode !== shortcode) {
    violation(`${path}.shortcode`, "must equal the sourceUrl shortcode");
  }
  const caption = parseCaption(record["caption"], `${path}.caption`);
  const previewImageUrl = requireStringOrNull(
    record["previewImageUrl"],
    `${path}.previewImageUrl`,
  );
  if (
    previewImageUrl !== null &&
    !isPlaceResolutionSourcePreviewUrl(previewImageUrl)
  ) {
    violation(
      `${path}.previewImageUrl`,
      "must be a validated Meta CDN HTTPS URL",
    );
  }
  return {
    sourceUrl,
    shortcode,
    resolvedContentType: requireEnum(
      record["resolvedContentType"],
      `${path}.resolvedContentType`,
      RESOLVED_CONTENT_TYPES,
    ),
    caption,
    coverage: parseCoverage(record["coverage"], `${path}.coverage`, caption),
    provenance: parseProvenance(record["provenance"], `${path}.provenance`),
    previewImageUrl,
  };
}

interface ParsedStage<Status extends string> {
  readonly outcome: StageOutcome<Status>;
  readonly warningCodes: readonly string[];
}

function parseStage<Status extends string>(
  value: unknown,
  path: string,
  statuses: readonly Status[],
): ParsedStage<Status> {
  const record = exactObject(value, path, [
    "status",
    "reasonCode",
    "retryable",
    "warningCodes",
  ]);
  const reasonCode = requireStringOrNull(
    record["reasonCode"],
    `${path}.reasonCode`,
  );
  if (reasonCode !== null && !DIAGNOSTIC_CODE_PATTERN.test(reasonCode)) {
    violation(`${path}.reasonCode`, "must be a canonical diagnostic code");
  }
  const rawWarnings = requireArray(
    record["warningCodes"],
    `${path}.warningCodes`,
  ).map((entry, index) =>
    requireString(entry, `${path}.warningCodes[${index}]`),
  );
  if (rawWarnings.some((code) => !DIAGNOSTIC_CODE_PATTERN.test(code))) {
    violation(
      `${path}.warningCodes`,
      "must contain canonical diagnostic codes",
    );
  }
  if (new Set(rawWarnings).size !== rawWarnings.length) {
    violation(`${path}.warningCodes`, "must not contain duplicates");
  }
  return {
    outcome: {
      status: requireEnum(record["status"], `${path}.status`, statuses),
      reasonCode,
      retryable: requireBoolean(record["retryable"], `${path}.retryable`),
      warningCodes: rawWarnings,
    },
    warningCodes: rawWarnings,
  };
}

function requireStageReason(
  outcome: StageOutcome<string>,
  path: string,
  reasons: readonly string[],
  retryable: boolean,
): void {
  if (
    outcome.reasonCode === null ||
    !reasons.includes(outcome.reasonCode) ||
    outcome.retryable !== retryable
  ) {
    violation(
      path,
      `${outcome.status} carries an invalid reason/retryable tuple`,
    );
  }
}

function requireNullStage(outcome: StageOutcome<string>, path: string): void {
  if (outcome.reasonCode !== null || outcome.retryable) {
    violation(
      path,
      `${outcome.status} requires null reason and retryable false`,
    );
  }
}

function parseAcquisition(value: unknown, path: string): AcquisitionOutcome {
  const parsed = parseStage<AcquisitionStatus>(
    value,
    path,
    ACQUISITION_STATUSES,
  );
  const outcome = parsed.outcome;
  if (
    parsed.warningCodes.length > 0 &&
    (outcome.status !== "SUCCEEDED" ||
      parsed.warningCodes.join() !== "RESOLVED_TYPE_CONFLICT")
  ) {
    violation(
      `${path}.warningCodes`,
      "is closed to RESOLVED_TYPE_CONFLICT on success",
    );
  }
  switch (outcome.status) {
    case "NOT_STARTED":
    case "SUCCEEDED":
      requireNullStage(outcome, path);
      break;
    case "DISABLED":
      requireStageReason(outcome, path, ACQUISITION_DISABLED_REASONS, false);
      break;
    case "BUSY":
      requireStageReason(outcome, path, ["CONCURRENCY_LIMITED"], true);
      break;
    case "TIMED_OUT":
      requireStageReason(outcome, path, ["APIFY_RUN_TIMED_OUT"], true);
      break;
    case "RATE_LIMITED":
      requireStageReason(outcome, path, ["APIFY_RATE_LIMITED"], true);
      break;
    case "FAILED":
      requireStageReason(
        outcome,
        path,
        ACQUISITION_FAILED_REASONS,
        outcome.reasonCode === "UPSTREAM_UNAVAILABLE",
      );
      break;
    case "UNSUPPORTED":
      violation(`${path}.status`, "UNSUPPORTED is reserved");
  }
  return outcome;
}

function parseCleanup(value: unknown, path: string): CleanupOutcome {
  const parsed = parseStage<CleanupStatus>(value, path, CLEANUP_STATUSES);
  if (parsed.warningCodes.length !== 0)
    violation(`${path}.warningCodes`, "must be empty");
  if (parsed.outcome.status === "FAILED") {
    requireStageReason(
      parsed.outcome,
      path,
      ["PROVIDER_CLEANUP_FAILED", "PROVIDER_CLEANUP_UNCONFIRMED"],
      false,
    );
  } else {
    requireNullStage(parsed.outcome, path);
  }
  return parsed.outcome;
}

function parseContextExtraction(
  value: unknown,
  path: string,
): ContextExtractionOutcome {
  const parsed = parseStage<ContextExtractionStatus>(
    value,
    path,
    CONTEXT_EXTRACTION_STATUSES,
  );
  const outcome = parsed.outcome;
  if (parsed.warningCodes.length !== 0)
    violation(`${path}.warningCodes`, "must be empty");
  switch (outcome.status) {
    case "NOT_STARTED":
    case "SUCCEEDED":
      requireNullStage(outcome, path);
      break;
    case "PARTIAL":
      requireStageReason(outcome, path, CONTEXT_PARTIAL_REASONS, false);
      break;
    case "NO_CANDIDATE":
      requireStageReason(outcome, path, ["NO_SUPPORTED_PLACE"], false);
      break;
    case "SAFETY_BLOCKED":
      requireStageReason(outcome, path, ["GEMINI_SAFETY_BLOCKED"], false);
      break;
    case "INVALID_OUTPUT":
      requireStageReason(outcome, path, CONTEXT_INVALID_REASONS, false);
      break;
    case "DISABLED":
      requireStageReason(
        outcome,
        path,
        ["GEMINI_DISABLED", "GEMINI_CONFIGURATION_INVALID"],
        false,
      );
      break;
    case "TIMED_OUT":
      requireStageReason(outcome, path, ["GEMINI_TIMED_OUT"], true);
      break;
    case "RATE_LIMITED":
      requireStageReason(outcome, path, ["GEMINI_RATE_LIMITED"], true);
      break;
    case "FAILED":
      requireStageReason(
        outcome,
        path,
        ["UPSTREAM_UNAVAILABLE", "GEMINI_UNEXPECTED_RESPONSE"],
        outcome.reasonCode === "UPSTREAM_UNAVAILABLE",
      );
      break;
    case "SKIPPED":
      requireStageReason(
        outcome,
        path,
        [
          "CAPTION_NOT_FOUND",
          "PROVIDER_CLEANUP_FAILED",
          "PROVIDER_CLEANUP_UNCONFIRMED",
        ],
        false,
      );
      break;
  }
  return outcome;
}

function parseEvidence(value: unknown, path: string): ResolutionEvidence {
  const record = exactObject(value, path, [
    "channel",
    "quote",
    "startCodePoint",
    "endCodePoint",
  ]);
  const quote = requireNonblank(record["quote"], `${path}.quote`);
  const startCodePoint = requireInt(
    record["startCodePoint"],
    `${path}.startCodePoint`,
  );
  const endCodePoint = requireInt(
    record["endCodePoint"],
    `${path}.endCodePoint`,
  );
  if (
    startCodePoint < 0 ||
    endCodePoint <= startCodePoint ||
    endCodePoint - startCodePoint !== codePointLength(quote)
  ) {
    violation(path, "offsets must bind the quote code-point length");
  }
  return {
    channel: requireLiteral(record["channel"], `${path}.channel`, "CAPTION"),
    quote,
    startCodePoint,
    endCodePoint,
  };
}

function parseFieldWarnings(
  value: unknown,
  path: string,
): readonly "EVIDENCE_MISMATCH"[] {
  return requireUniqueEnumArray(value, path, ["EVIDENCE_MISMATCH"] as const);
}

function parseStringField(value: unknown, path: string): ResolutionStringField {
  const record = exactObject(value, path, [
    "value",
    "evidence",
    "warningCodes",
  ]);
  const fieldValue = requireStringOrNull(record["value"], `${path}.value`);
  const evidence =
    record["evidence"] === null
      ? null
      : parseEvidence(record["evidence"], `${path}.evidence`);
  const warningCodes = parseFieldWarnings(
    record["warningCodes"],
    `${path}.warningCodes`,
  );
  if ((fieldValue === null) !== (evidence === null))
    violation(path, "value and evidence must be null together");
  if (fieldValue !== null) {
    if (
      !isWellFormedUnicode(fieldValue) ||
      fieldValue.trim().length === 0 ||
      !evidence?.quote.includes(fieldValue)
    ) {
      violation(
        `${path}.value`,
        "must be nonblank and contained in evidence.quote",
      );
    }
    if (warningCodes.length !== 0)
      violation(`${path}.warningCodes`, "present fields are warning-free");
  } else if (
    warningCodes.length > 0 &&
    warningCodes[0] !== "EVIDENCE_MISMATCH"
  ) {
    violation(
      `${path}.warningCodes`,
      "null fields only allow EVIDENCE_MISMATCH",
    );
  }
  return { value: fieldValue, evidence, warningCodes };
}

function parseCountField(value: unknown, path: string): ResolutionCountField {
  const record = exactObject(value, path, [
    "value",
    "evidence",
    "warningCodes",
  ]);
  const fieldValue =
    record["value"] === null
      ? null
      : requireInt(record["value"], `${path}.value`);
  const evidence =
    record["evidence"] === null
      ? null
      : parseEvidence(record["evidence"], `${path}.evidence`);
  const warningCodes = parseFieldWarnings(
    record["warningCodes"],
    `${path}.warningCodes`,
  );
  if ((fieldValue === null) !== (evidence === null))
    violation(path, "value and evidence must be null together");
  if (
    fieldValue !== null &&
    (fieldValue < 1 || fieldValue > 999 || warningCodes.length !== 0)
  ) {
    violation(path, "present counts must be 1..999 and warning-free");
  }
  return { value: fieldValue, evidence, warningCodes };
}

function parseBooleanField(
  value: unknown,
  path: string,
): ResolutionBooleanField {
  const record = exactObject(value, path, [
    "value",
    "evidence",
    "warningCodes",
  ]);
  const fieldValue = requireBooleanOrNull(record["value"], `${path}.value`);
  const evidence =
    record["evidence"] === null
      ? null
      : parseEvidence(record["evidence"], `${path}.evidence`);
  const warningCodes = parseFieldWarnings(
    record["warningCodes"],
    `${path}.warningCodes`,
  );
  if (
    (fieldValue === null) !== (evidence === null) ||
    warningCodes.length !== 0
  ) {
    violation(
      path,
      "derived boolean nullability must match evidence and be warning-free",
    );
  }
  return { value: fieldValue, evidence, warningCodes };
}

function parseCollectionContext(
  value: unknown,
  path: string,
): PlaceResolutionCollectionContext {
  const record = exactObject(value, path, [
    "regionText",
    "declaredPlaceCount",
    "multiPlaceIntent",
  ]);
  const declaredPlaceCount = parseCountField(
    record["declaredPlaceCount"],
    `${path}.declaredPlaceCount`,
  );
  const multiPlaceIntent = parseBooleanField(
    record["multiPlaceIntent"],
    `${path}.multiPlaceIntent`,
  );
  const expected =
    declaredPlaceCount.value === null ? null : declaredPlaceCount.value >= 2;
  if (
    multiPlaceIntent.value !== expected ||
    !sameEvidence(multiPlaceIntent.evidence, declaredPlaceCount.evidence)
  ) {
    violation(
      `${path}.multiPlaceIntent`,
      "must derive from declaredPlaceCount",
    );
  }
  return {
    regionText: parseStringField(record["regionText"], `${path}.regionText`),
    declaredPlaceCount,
    multiPlaceIntent,
  };
}

function parseEffectiveRegion(
  value: unknown,
  path: string,
): ResolutionEffectiveRegion {
  const record = exactObject(value, path, [
    "source",
    "displayText",
    "canonicalFirstLevel",
    "lowerLevelTokens",
    "canonicalProvenance",
    "policyVersion",
  ]);
  const source = requireEnum<EffectiveRegionSource>(
    record["source"],
    `${path}.source`,
    EFFECTIVE_REGION_SOURCES,
  );
  const canonicalFirstLevel = requireStringOrNull(
    record["canonicalFirstLevel"],
    `${path}.canonicalFirstLevel`,
  );
  const lowerLevelTokens = requireArray(
    record["lowerLevelTokens"],
    `${path}.lowerLevelTokens`,
  ).map((entry, index) =>
    requireNonblank(entry, `${path}.lowerLevelTokens[${index}]`),
  );
  const canonicalProvenance = requireEnumOrNull(
    record["canonicalProvenance"],
    `${path}.canonicalProvenance`,
    ["ALIAS_TABLE", "MODEL_INFERENCE"] as const,
  );
  const canonical = canonicalFirstLevel !== null;
  if (
    canonical !== (canonicalProvenance === "ALIAS_TABLE") ||
    (!canonical && lowerLevelTokens.length !== 0) ||
    (canonical && source === "COLLECTION_AND_PLACE")
  ) {
    violation(path, "effective region derivation tuple is invalid");
  }
  return {
    source,
    displayText: requireNonblank(record["displayText"], `${path}.displayText`),
    canonicalFirstLevel,
    lowerLevelTokens,
    canonicalProvenance,
    policyVersion: requireLiteral(
      record["policyVersion"],
      `${path}.policyVersion`,
      PLACE_RESOLUTION_REGION_POLICY_VERSION,
    ),
  };
}

function parseRejectionCounts(
  value: unknown,
  path: string,
): ResolutionRejectionReasonCounts {
  const record = exactObject(value, path, [
    "regionAddressConflict",
    "regionMismatch",
    "regionUnverifiable",
    "malformedDocument",
    "duplicateProviderId",
    "invalidPlaceUrl",
  ]);
  const counts: ResolutionRejectionReasonCounts = {
    regionAddressConflict: requireInt(
      record["regionAddressConflict"],
      `${path}.regionAddressConflict`,
    ),
    regionMismatch: requireInt(
      record["regionMismatch"],
      `${path}.regionMismatch`,
    ),
    regionUnverifiable: requireInt(
      record["regionUnverifiable"],
      `${path}.regionUnverifiable`,
    ),
    malformedDocument: requireInt(
      record["malformedDocument"],
      `${path}.malformedDocument`,
    ),
    duplicateProviderId: requireInt(
      record["duplicateProviderId"],
      `${path}.duplicateProviderId`,
    ),
    invalidPlaceUrl: requireInt(
      record["invalidPlaceUrl"],
      `${path}.invalidPlaceUrl`,
    ),
  };
  const values = Object.values(counts);
  if (
    values.some((count) => count < 0 || count > 5) ||
    values.reduce((a, b) => a + b, 0) > 5
  ) {
    violation(path, "counts must each be 0..5 and total at most five");
  }
  return counts;
}

function parseCandidate(value: unknown, path: string): ResolvedPlaceCandidate {
  const record = exactObject(value, path, [
    "candidateId",
    "provider",
    "providerPlaceId",
    "placeName",
    "categoryName",
    "categoryGroupCode",
    "categoryGroupName",
    "phone",
    "addressName",
    "roadAddressName",
    "longitude",
    "latitude",
    "placeUrl",
    "providerRank",
    "regionMatch",
  ]);
  const candidateId = requireString(
    record["candidateId"],
    `${path}.candidateId`,
  );
  const providerPlaceId = requireString(
    record["providerPlaceId"],
    `${path}.providerPlaceId`,
  );
  const addressName = requireNullableNonblank(
    record["addressName"],
    `${path}.addressName`,
  );
  const roadAddressName = requireNullableNonblank(
    record["roadAddressName"],
    `${path}.roadAddressName`,
  );
  const longitude = requireNumber(record["longitude"], `${path}.longitude`);
  const latitude = requireNumber(record["latitude"], `${path}.latitude`);
  const placeUrl = requireString(record["placeUrl"], `${path}.placeUrl`);
  const providerRank = requireInt(
    record["providerRank"],
    `${path}.providerRank`,
  );
  if (!CANDIDATE_ID_PATTERN.test(candidateId))
    violation(`${path}.candidateId`, "has invalid form");
  if (!PROVIDER_PLACE_ID_PATTERN.test(providerPlaceId)) {
    violation(`${path}.providerPlaceId`, "must contain 1..32 ASCII digits");
  }
  if (addressName === null && roadAddressName === null)
    violation(path, "requires at least one address");
  if (longitude < -180 || longitude > 180 || latitude < -90 || latitude > 90) {
    violation(path, "coordinates are out of range");
  }
  if (providerRank < 1 || providerRank > 5)
    violation(`${path}.providerRank`, "must be 1..5");
  if (placeUrl !== `https://place.map.kakao.com/${providerPlaceId}`) {
    violation(
      `${path}.placeUrl`,
      "must be the canonical Kakao URL for providerPlaceId",
    );
  }
  return {
    candidateId,
    provider: requireLiteral(record["provider"], `${path}.provider`, "KAKAO"),
    providerPlaceId,
    placeName: requireNonblank(record["placeName"], `${path}.placeName`),
    categoryName: requireNullableNonblank(
      record["categoryName"],
      `${path}.categoryName`,
    ),
    categoryGroupCode: requireNullableNonblank(
      record["categoryGroupCode"],
      `${path}.categoryGroupCode`,
    ),
    categoryGroupName: requireNullableNonblank(
      record["categoryGroupName"],
      `${path}.categoryGroupName`,
    ),
    phone: requireNullableNonblank(record["phone"], `${path}.phone`),
    addressName,
    roadAddressName,
    longitude,
    latitude,
    placeUrl,
    providerRank,
    regionMatch: requireEnum<RegionMatch>(
      record["regionMatch"],
      `${path}.regionMatch`,
      REGION_MATCHES,
    ),
  };
}

function rejectionTotal(counts: ResolutionRejectionReasonCounts): number {
  return Object.values(counts).reduce((total, count) => total + count, 0);
}

function parseLookup(value: unknown, path: string): PlaceResolutionLookup {
  const record = exactObject(value, path, [
    "status",
    "reasonCode",
    "warningCodes",
    "retryable",
    "observedCount",
    "retainedCount",
    "rejectedCount",
    "regionPolicyVersion",
    "rejectionReasonCounts",
    "requiresSelection",
    "candidates",
  ]);
  const status = requireEnum<PlaceLookupStatus>(
    record["status"],
    `${path}.status`,
    PLACE_LOOKUP_STATUSES,
  );
  const reasonCode = requireEnumOrNull<PlaceLookupReasonCode>(
    record["reasonCode"],
    `${path}.reasonCode`,
    PLACE_LOOKUP_REASON_CODES,
  );
  const warningCodes = requireUniqueEnumArray(
    record["warningCodes"],
    `${path}.warningCodes`,
    ["CANDIDATE_LIMIT_REACHED"] as const,
  );
  const retryable = requireBoolean(record["retryable"], `${path}.retryable`);
  const observedCount = requireInt(
    record["observedCount"],
    `${path}.observedCount`,
  );
  const retainedCount = requireInt(
    record["retainedCount"],
    `${path}.retainedCount`,
  );
  const rejectedCount = requireInt(
    record["rejectedCount"],
    `${path}.rejectedCount`,
  );
  const rejectionReasonCounts = parseRejectionCounts(
    record["rejectionReasonCounts"],
    `${path}.rejectionReasonCounts`,
  );
  const requiresSelection = requireBoolean(
    record["requiresSelection"],
    `${path}.requiresSelection`,
  );
  const candidates = requireArray(
    record["candidates"],
    `${path}.candidates`,
  ).map((entry, index) =>
    parseCandidate(entry, `${path}.candidates[${index}]`),
  );
  if (
    observedCount < 0 ||
    observedCount > MAX_RESOLVED_CANDIDATES_PER_PLACE ||
    retainedCount !== candidates.length ||
    rejectedCount !== rejectionTotal(rejectionReasonCounts) ||
    observedCount !== retainedCount + rejectedCount
  ) {
    violation(path, "lookup counts must form a complete 0..5 partition");
  }
  if (requiresSelection !== candidates.length > 0) {
    violation(
      `${path}.requiresSelection`,
      "must be true exactly for non-empty candidates",
    );
  }
  validateLookupOutcome(status, reasonCode, retryable, candidates.length, path);
  validateLookupCounts(
    status,
    reasonCode,
    observedCount,
    rejectionReasonCounts,
    path,
  );
  let previousRank = 0;
  let grade: RegionMatch | null = null;
  for (const candidate of candidates) {
    if (candidate.providerRank <= previousRank)
      violation(`${path}.candidates`, "must preserve provider rank order");
    previousRank = candidate.providerRank;
    grade ??= candidate.regionMatch;
    if (candidate.regionMatch !== grade)
      violation(`${path}.candidates`, "must use one uniform region grade");
  }
  return {
    status,
    reasonCode,
    warningCodes,
    retryable,
    observedCount,
    retainedCount,
    rejectedCount,
    regionPolicyVersion: requireLiteral(
      record["regionPolicyVersion"],
      `${path}.regionPolicyVersion`,
      PLACE_RESOLUTION_REGION_POLICY_VERSION,
    ),
    rejectionReasonCounts,
    requiresSelection,
    candidates,
  };
}

function validateLookupOutcome(
  status: PlaceLookupStatus,
  reason: PlaceLookupReasonCode | null,
  retryable: boolean,
  candidateCount: number,
  path: string,
): void {
  const exact = (
    expectedReason: PlaceLookupReasonCode | null,
    expectedRetryable: boolean,
    count: number,
  ) => {
    if (
      reason !== expectedReason ||
      retryable !== expectedRetryable ||
      candidateCount !== count
    ) {
      violation(path, `${status} carries an invalid outcome tuple`);
    }
  };
  switch (status) {
    case "NOT_STARTED":
      exact(null, false, 0);
      break;
    case "SOURCE_INCOMPLETE":
      exact("QUERY_TOO_LONG", false, 0);
      break;
    case "SINGLE_CANDIDATE":
      exact(null, false, 1);
      break;
    case "AMBIGUOUS":
      if (
        reason !== null ||
        retryable ||
        candidateCount < 2 ||
        candidateCount > 5
      ) {
        violation(path, "AMBIGUOUS requires 2..5 candidates");
      }
      break;
    case "NO_CANDIDATE":
      if (
        retryable ||
        candidateCount !== 0 ||
        !(
          [
            "KAKAO_ZERO_RESULTS",
            "NO_REGION_MATCH",
            "ALL_DOCUMENTS_INVALID",
          ] as const
        ).includes(reason as "KAKAO_ZERO_RESULTS")
      ) {
        violation(path, "NO_CANDIDATE carries an invalid tuple");
      }
      break;
    case "TIMED_OUT":
      exact("KAKAO_TIMED_OUT", true, 0);
      break;
    case "RATE_LIMITED":
      exact("KAKAO_RATE_LIMITED", true, 0);
      break;
    case "FAILED":
      if (
        candidateCount !== 0 ||
        (reason !== "KAKAO_UPSTREAM_UNAVAILABLE" &&
          reason !== "KAKAO_PROTOCOL_ERROR") ||
        retryable !== (reason === "KAKAO_UPSTREAM_UNAVAILABLE")
      ) {
        violation(path, "FAILED carries an invalid tuple");
      }
      break;
  }
}

function validateLookupCounts(
  status: PlaceLookupStatus,
  reason: PlaceLookupReasonCode | null,
  observedCount: number,
  rejections: ResolutionRejectionReasonCounts,
  path: string,
): void {
  if (
    [
      "NOT_STARTED",
      "SOURCE_INCOMPLETE",
      "TIMED_OUT",
      "RATE_LIMITED",
      "FAILED",
    ].includes(status)
  ) {
    if (observedCount !== 0)
      violation(path, `${status} must carry zero observedCount`);
    return;
  }
  if (status === "SINGLE_CANDIDATE" || status === "AMBIGUOUS") {
    if (observedCount === 0) violation(path, `${status} requires observations`);
    return;
  }
  const regionRejected =
    rejections.regionAddressConflict +
    rejections.regionMismatch +
    rejections.regionUnverifiable;
  const documentRejected =
    rejections.malformedDocument +
    rejections.duplicateProviderId +
    rejections.invalidPlaceUrl;
  if (reason === "KAKAO_ZERO_RESULTS" && observedCount !== 0) {
    violation(path, "KAKAO_ZERO_RESULTS requires zero observations");
  }
  if (
    reason === "NO_REGION_MATCH" &&
    (observedCount === 0 || regionRejected === 0)
  ) {
    violation(path, "NO_REGION_MATCH requires a region rejection");
  }
  if (
    reason === "ALL_DOCUMENTS_INVALID" &&
    (observedCount === 0 || regionRejected !== 0 || documentRejected === 0)
  ) {
    violation(path, "ALL_DOCUMENTS_INVALID requires only document rejection");
  }
}

function parsePlace(value: unknown, path: string): PlaceContextResolution {
  const record = exactObject(value, path, [
    "placeContextId",
    "placeName",
    "branchHint",
    "regionHint",
    "addressHint",
    "contextHint",
    "effectiveRegion",
    "regionStatus",
    "lookup",
  ]);
  const placeContextId = requireString(
    record["placeContextId"],
    `${path}.placeContextId`,
  );
  if (!PLACE_CONTEXT_ID_PATTERN.test(placeContextId))
    violation(`${path}.placeContextId`, "must be pc-1..pc-10");
  const placeName = parseStringField(record["placeName"], `${path}.placeName`);
  const effectiveRegion =
    record["effectiveRegion"] === null
      ? null
      : parseEffectiveRegion(
          record["effectiveRegion"],
          `${path}.effectiveRegion`,
        );
  const regionStatus = requireEnum<RegionStatus>(
    record["regionStatus"],
    `${path}.regionStatus`,
    REGION_STATUSES,
  );
  const lookup = parseLookup(record["lookup"], `${path}.lookup`);
  if (
    placeName.value === null ||
    placeName.evidence === null ||
    placeName.warningCodes.length !== 0
  ) {
    violation(
      `${path}.placeName`,
      "published places require an evidence-backed name",
    );
  }
  if ((regionStatus === "MISSING") !== (effectiveRegion === null)) {
    violation(`${path}.effectiveRegion`, "must be absent exactly for MISSING");
  }
  if (
    effectiveRegion !== null &&
    (regionStatus === "CANONICAL") !==
      (effectiveRegion.canonicalFirstLevel !== null)
  ) {
    violation(
      `${path}.regionStatus`,
      "must mirror canonical region derivation",
    );
  }
  const expectedGrade: RegionMatch =
    regionStatus === "CANONICAL"
      ? "VERIFIED"
      : regionStatus === "RAW"
        ? "UNVERIFIED"
        : "NOT_CONSTRAINED";
  if (
    lookup.candidates.some(
      (candidate) => candidate.regionMatch !== expectedGrade,
    )
  ) {
    violation(
      `${path}.lookup.candidates`,
      "regionMatch must follow regionStatus",
    );
  }
  if (
    regionStatus !== "CANONICAL" &&
    (lookup.rejectionReasonCounts.regionAddressConflict !== 0 ||
      lookup.rejectionReasonCounts.regionMismatch !== 0 ||
      lookup.rejectionReasonCounts.regionUnverifiable !== 0 ||
      lookup.reasonCode === "NO_REGION_MATCH")
  ) {
    violation(
      `${path}.lookup`,
      "RAW/MISSING regions cannot carry region rejection",
    );
  }
  return {
    placeContextId,
    placeName,
    branchHint: parseStringField(record["branchHint"], `${path}.branchHint`),
    regionHint: parseStringField(record["regionHint"], `${path}.regionHint`),
    addressHint: parseStringField(record["addressHint"], `${path}.addressHint`),
    contextHint: parseStringField(record["contextHint"], `${path}.contextHint`),
    effectiveRegion,
    regionStatus,
    lookup,
  };
}

export function parsePlaceCandidateResolutionResponse(
  value: unknown,
): PlaceCandidateResolutionResponse {
  return parseResponse(value, false);
}

/** Internal v3 seam; the public v2 parser always retains legacy evidence rules. */
export default function parseInheritedPlaceResolutionV3(
  value: unknown,
): PlaceCandidateResolutionResponse {
  return parseResponse(value, true);
}

function parseResponse(
  value: unknown,
  assignedEvidence: boolean,
): PlaceCandidateResolutionResponse {
  const path = "response";
  const record = exactObject(value, path, [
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
    "places",
    "saveProof",
    "status",
    "reasonCode",
    "warningCodes",
    "retryable",
  ]);
  const requestId = requireString(record["requestId"], `${path}.requestId`);
  if (!REQUEST_ID_PATTERN.test(requestId))
    violation(`${path}.requestId`, "must be 1..64 printable ASCII");
  const response: PlaceCandidateResolutionResponse = {
    schemaVersion: requireLiteral(
      record["schemaVersion"],
      `${path}.schemaVersion`,
      PLACE_RESOLUTION_SCHEMA_VERSION,
    ),
    requestId,
    processingPolicy: requireLiteral(
      record["processingPolicy"],
      `${path}.processingPolicy`,
      PLACE_RESOLUTION_PROCESSING_POLICY,
    ),
    input: parseInput(record["input"], `${path}.input`),
    access: parseAccess(record["access"], `${path}.access`),
    document:
      record["document"] === null
        ? null
        : parseDocument(record["document"], `${path}.document`),
    acquisition: parseAcquisition(record["acquisition"], `${path}.acquisition`),
    cleanup: parseCleanup(record["cleanup"], `${path}.cleanup`),
    contextExtraction: parseContextExtraction(
      record["contextExtraction"],
      `${path}.contextExtraction`,
    ),
    collectionContext:
      record["collectionContext"] === null
        ? null
        : parseCollectionContext(
            record["collectionContext"],
            `${path}.collectionContext`,
          ),
    places: requireArray(record["places"], `${path}.places`).map(
      (entry, index) => parsePlace(entry, `${path}.places[${index}]`),
    ),
    saveProof: parseSaveProof(record["saveProof"], `${path}.saveProof`),
    status: requireEnum<ResolutionStatus>(
      record["status"],
      `${path}.status`,
      RESOLUTION_STATUSES,
    ),
    reasonCode: requireEnumOrNull<ResolutionReasonCode>(
      record["reasonCode"],
      `${path}.reasonCode`,
      RESOLUTION_REASON_CODES,
    ),
    warningCodes: requireUniqueEnumArray<ResolutionWarningCode>(
      record["warningCodes"],
      `${path}.warningCodes`,
      RESOLUTION_WARNING_CODES,
    ),
    retryable: requireBoolean(record["retryable"], `${path}.retryable`),
  };
  validateResponse(response, path, assignedEvidence);
  return response;
}

function validateResponse(
  response: PlaceCandidateResolutionResponse,
  path: string,
  assignedEvidence: boolean,
): void {
  validateWarningOrder(response.warningCodes, `${path}.warningCodes`);
  validateRootOutcome(response, path);
  validateStageAndDocumentTuples(response, path);
  validateContextAndPlaces(response, path, assignedEvidence);
  validateRootStageProjection(response, path);
  validateAggregateRoot(response, path);
  validateRootPlaceProjection(response, path);
  validateWarnings(response, path);
  validateSaveProofTuple(response, path);
}

function validateSaveProofTuple(
  response: PlaceCandidateResolutionResponse,
  path: string,
): void {
  const eligible =
    (response.status === "READY" || response.status === "PARTIAL") &&
    response.places.some(
      (place) =>
        (place.lookup.status === "SINGLE_CANDIDATE" ||
          place.lookup.status === "AMBIGUOUS") &&
        place.lookup.candidates.length > 0,
    );
  const unavailable = response.warningCodes.includes("SAVE_PROOF_UNAVAILABLE");
  if (!eligible) {
    if (response.saveProof !== null || unavailable) {
      violation(
        `${path}.saveProof`,
        "ineligible responses require null proof without an unavailable warning",
      );
    }
    return;
  }
  if (response.saveProof === null) {
    if (
      !unavailable ||
      response.warningCodes.at(-1) !== "SAVE_PROOF_UNAVAILABLE"
    ) {
      violation(
        `${path}.warningCodes`,
        "eligible unavailable proof requires the exact-last warning",
      );
    }
    return;
  }
  if (unavailable) {
    violation(
      `${path}.warningCodes`,
      "issued proof cannot carry SAVE_PROOF_UNAVAILABLE",
    );
  }
}

function validateWarningOrder(
  warnings: readonly ResolutionWarningCode[],
  path: string,
): void {
  let previous = -1;
  for (const warning of warnings) {
    const current = RESOLUTION_WARNING_CODES.indexOf(warning);
    if (current <= previous)
      violation(path, "must follow the declared closed-set order");
    previous = current;
  }
}

function requireRoot(
  response: PlaceCandidateResolutionResponse,
  path: string,
  reason: ResolutionReasonCode | null,
  retryable: boolean,
): void {
  if (response.reasonCode !== reason || response.retryable !== retryable) {
    violation(
      path,
      `${response.status} carries an invalid reason/retryable tuple`,
    );
  }
}

function validateRootOutcome(
  response: PlaceCandidateResolutionResponse,
  path: string,
): void {
  const allowed = (
    reasons: readonly ResolutionReasonCode[],
    retryable: boolean,
  ) => {
    if (
      response.reasonCode === null ||
      !reasons.includes(response.reasonCode) ||
      response.retryable !== retryable
    ) {
      violation(
        path,
        `${response.status} carries an invalid reason/retryable tuple`,
      );
    }
  };
  switch (response.status) {
    case "READY":
      requireRoot(response, path, null, false);
      break;
    case "PARTIAL":
      allowed(
        [
          "DECLARED_COUNT_CONFLICT",
          "DECLARED_COUNT_SHORTFALL",
          "MIXED_PLACE_RESULTS",
        ],
        response.retryable,
      );
      break;
    case "SOURCE_INCOMPLETE":
      allowed(
        ["CAPTION_NOT_FOUND", "PLACE_NAMES_MISSING", "QUERY_TOO_LONG"],
        false,
      );
      break;
    case "NO_CANDIDATE":
      allowed(["NO_PLACE_EVIDENCE", "NO_MATCHING_CANDIDATE"], false);
      break;
    case "DISABLED":
      allowed(
        [
          "FEATURE_DISABLED",
          "PROVIDER_DISABLED",
          "PROVIDER_CONFIGURATION_INVALID",
        ],
        false,
      );
      break;
    case "BUSY":
      requireRoot(response, path, "CONCURRENCY_LIMITED", true);
      break;
    case "SAFETY_BLOCKED":
      requireRoot(response, path, "GEMINI_SAFETY_BLOCKED", false);
      break;
    case "INVALID_OUTPUT":
      allowed(
        [
          "EVIDENCE_MISMATCH",
          "GEMINI_OUTPUT_LIMIT",
          "GEMINI_INVALID_JSON",
          "GEMINI_SCHEMA_MISMATCH",
          "GEMINI_UNEXPECTED_RESPONSE",
          "PROVIDER_RESPONSE_TOO_LARGE",
        ],
        false,
      );
      break;
    case "TIMED_OUT":
      allowed(
        [
          "REQUEST_DEADLINE_EXCEEDED",
          "APIFY_RUN_TIMED_OUT",
          "GEMINI_TIMED_OUT",
          "KAKAO_TIMED_OUT",
        ],
        true,
      );
      break;
    case "RATE_LIMITED":
      allowed(
        ["APIFY_RATE_LIMITED", "GEMINI_RATE_LIMITED", "KAKAO_RATE_LIMITED"],
        true,
      );
      break;
    case "FAILED":
      if (
        response.reasonCode === null ||
        !(
          [
            "ACQUISITION_FAILED",
            "UPSTREAM_UNAVAILABLE",
            "GEMINI_UNEXPECTED_RESPONSE",
            "KAKAO_FAILED",
            "PROVIDER_CLEANUP_FAILED",
            "PROVIDER_CLEANUP_UNCONFIRMED",
          ] as const
        ).includes(response.reasonCode as "ACQUISITION_FAILED") ||
        (response.reasonCode === "UPSTREAM_UNAVAILABLE" &&
          !response.retryable) ||
        (response.reasonCode === "GEMINI_UNEXPECTED_RESPONSE" &&
          response.retryable) ||
        ((
          ["PROVIDER_CLEANUP_FAILED", "PROVIDER_CLEANUP_UNCONFIRMED"] as const
        ).includes(response.reasonCode as "PROVIDER_CLEANUP_FAILED") &&
          response.retryable)
      ) {
        violation(path, "FAILED carries an invalid reason/retryable tuple");
      }
      break;
  }
}

function validateStageAndDocumentTuples(
  response: PlaceCandidateResolutionResponse,
  path: string,
): void {
  const { input, access, document, acquisition, cleanup, contextExtraction } =
    response;
  const acquired = acquisition.status === "SUCCEEDED";
  if (acquired !== (document !== null))
    violation(`${path}.document`, "must exist exactly on acquisition success");
  if (acquired) {
    if (
      access.decision !== "PUBLIC_URL_TRANSIENT_PREVIEW" ||
      document?.sourceUrl !== input.normalizedUrl
    ) {
      violation(
        path,
        "acquired document must preserve input and public access",
      );
    }
  } else if (access.decision !== "NOT_EVALUATED") {
    violation(
      `${path}.access.decision`,
      "absent document requires NOT_EVALUATED",
    );
  }
  if (
    ["NOT_STARTED", "DISABLED", "BUSY"].includes(acquisition.status) &&
    cleanup.status !== "NOT_APPLICABLE"
  ) {
    violation(
      `${path}.cleanup.status`,
      "must be NOT_APPLICABLE before a provider run",
    );
  }
  if (
    acquisition.status === "SUCCEEDED" &&
    cleanup.status === "NOT_APPLICABLE"
  ) {
    violation(
      `${path}.cleanup.status`,
      "successful acquisition requires attempted cleanup",
    );
  }
  if (
    acquisition.warningCodes.includes("RESOLVED_TYPE_CONFLICT") &&
    (document === null || document.resolvedContentType !== "UNKNOWN")
  ) {
    violation(
      `${path}.acquisition.warningCodes`,
      "RESOLVED_TYPE_CONFLICT requires UNKNOWN document",
    );
  }
  if (
    acquisition.status === "SUCCEEDED" &&
    cleanup.status === "FAILED" &&
    (contextExtraction.status !== "SKIPPED" ||
      contextExtraction.reasonCode !== cleanup.reasonCode)
  ) {
    violation(
      `${path}.contextExtraction`,
      "must mirror cleanup failure as SKIPPED",
    );
  }
  if (
    CONTEXT_PROVIDER_CALLED.includes(contextExtraction.status) &&
    (acquisition.status !== "SUCCEEDED" ||
      cleanup.status !== "SUCCEEDED" ||
      document === null ||
      document.caption.status === "OMITTED")
  ) {
    violation(
      `${path}.contextExtraction`,
      "provider-called context requires caption and successful acquisition/cleanup",
    );
  }
  if (
    contextExtraction.status === "DISABLED" &&
    (acquisition.status !== "NOT_STARTED" ||
      cleanup.status !== "NOT_APPLICABLE" ||
      document !== null)
  ) {
    violation(
      `${path}.contextExtraction`,
      "DISABLED must be a preflight tuple",
    );
  }
  if (contextExtraction.status === "SKIPPED") {
    const cleanupFailed =
      acquisition.status === "SUCCEEDED" &&
      cleanup.status === "FAILED" &&
      cleanup.reasonCode === contextExtraction.reasonCode;
    const captionMissing =
      acquisition.status === "SUCCEEDED" &&
      cleanup.status === "SUCCEEDED" &&
      document?.caption.status === "OMITTED" &&
      contextExtraction.reasonCode === "CAPTION_NOT_FOUND";
    if (!cleanupFailed && !captionMissing)
      violation(`${path}.contextExtraction`, "SKIPPED tuple is invalid");
  }
}

function validateContextAndPlaces(
  response: PlaceCandidateResolutionResponse,
  path: string,
  assignedEvidence: boolean,
): void {
  const carriesContext = CONTEXT_CARRYING.includes(
    response.contextExtraction.status,
  );
  if (carriesContext !== (response.collectionContext !== null)) {
    violation(
      `${path}.collectionContext`,
      "must exist exactly for a context-carrying stage",
    );
  }
  const carriesPlaces =
    response.contextExtraction.status === "SUCCEEDED" ||
    response.contextExtraction.status === "PARTIAL";
  if (carriesPlaces === (response.places.length === 0)) {
    violation(
      `${path}.places`,
      "must be non-empty exactly for SUCCEEDED/PARTIAL context",
    );
  }
  if (response.places.length > MAX_PLACE_CONTEXTS)
    violation(`${path}.places`, "must contain at most ten places");
  response.places.forEach((place, index) => {
    if (place.placeContextId !== `pc-${index + 1}`) {
      violation(
        `${path}.places[${index}].placeContextId`,
        "must preserve source order",
      );
    }
    place.lookup.candidates.forEach((candidate) => {
      if (
        candidate.candidateId !== `kc-${index + 1}-${candidate.providerRank}`
      ) {
        violation(
          `${path}.places[${index}].lookup.candidates`,
          "candidateId must bind place and rank",
        );
      }
    });
  });
  if (!carriesContext) return;
  const caption = response.document?.caption.text;
  if (caption == null || response.collectionContext === null) {
    violation(path, "context evidence requires an acquired caption");
  }
  if (assignedEvidence) {
    validateAssignedEvidenceV3(
      caption,
      response.collectionContext,
      response.places,
      path,
      violation,
    );
    return;
  }
  validateGlobalEvidence(
    caption,
    response.collectionContext.regionText.evidence,
    path,
  );
  validateGlobalEvidence(
    caption,
    response.collectionContext.declaredPlaceCount.evidence,
    path,
  );
  validateGlobalEvidence(
    caption,
    response.collectionContext.multiPlaceIntent.evidence,
    path,
  );
  response.places.forEach((place, index) => {
    validateGlobalEvidence(
      caption,
      place.placeName.evidence,
      `${path}.places[${index}].placeName`,
    );
    const ownStart = place.placeName.evidence?.startCodePoint ?? 0;
    const ownEnd = place.placeName.evidence?.endCodePoint ?? 0;
    const beforeStart =
      index === 0
        ? 0
        : (response.places[index - 1]?.placeName.evidence?.endCodePoint ?? 0);
    const afterEnd =
      index + 1 === response.places.length
        ? codePointLength(caption)
        : (response.places[index + 1]?.placeName.evidence?.startCodePoint ??
          codePointLength(caption));
    validateLocalEvidence(
      caption,
      place.regionHint.evidence,
      beforeStart,
      ownStart,
      path,
    );
    validateLocalEvidence(
      caption,
      place.branchHint.evidence,
      ownEnd,
      afterEnd,
      path,
    );
    validateLocalEvidence(
      caption,
      place.addressHint.evidence,
      ownEnd,
      afterEnd,
      path,
    );
    validateLocalEvidence(
      caption,
      place.contextHint.evidence,
      ownEnd,
      afterEnd,
      path,
    );
  });
}

function validateGlobalEvidence(
  caption: string,
  evidence: ResolutionEvidence | null,
  path: string,
): void {
  if (evidence === null) return;
  if (
    lowestOccurrenceStart(caption, evidence.quote) !==
      evidence.startCodePoint ||
    codePointSlice(caption, evidence.startCodePoint, evidence.endCodePoint) !==
      evidence.quote
  ) {
    violation(path, "evidence must bind its first exact caption occurrence");
  }
}

function validateLocalEvidence(
  caption: string,
  evidence: ResolutionEvidence | null,
  allowedStart: number,
  allowedEnd: number,
  path: string,
): void {
  if (evidence === null) return;
  const span = codePointSlice(caption, allowedStart, allowedEnd);
  const relative =
    span === null ? null : lowestOccurrenceStart(span, evidence.quote);
  if (
    evidence.startCodePoint < allowedStart ||
    evidence.endCodePoint > allowedEnd ||
    relative === null ||
    allowedStart + relative !== evidence.startCodePoint ||
    codePointSlice(caption, evidence.startCodePoint, evidence.endCodePoint) !==
      evidence.quote
  ) {
    violation(
      path,
      "local evidence must bind the first exact directional occurrence",
    );
  }
}

function validateRootStageProjection(
  response: PlaceCandidateResolutionResponse,
  path: string,
): void {
  const { acquisition, cleanup, contextExtraction, document } = response;
  if (acquisition.status !== "SUCCEEDED") {
    switch (acquisition.status) {
      case "NOT_STARTED":
        if (contextExtraction.status === "DISABLED") {
          requireRoot(
            response,
            path,
            contextExtraction.reasonCode === "GEMINI_DISABLED"
              ? "PROVIDER_DISABLED"
              : "PROVIDER_CONFIGURATION_INVALID",
            false,
          );
        } else if (
          response.status !== "DISABLED" &&
          !(
            response.status === "TIMED_OUT" &&
            response.reasonCode === "REQUEST_DEADLINE_EXCEEDED" &&
            response.retryable
          )
        ) {
          violation(path, "unstarted acquisition has invalid root projection");
        }
        break;
      case "DISABLED":
        if (
          !(
            ["PROVIDER_DISABLED", "PROVIDER_CONFIGURATION_INVALID"] as const
          ).includes(response.reasonCode as "PROVIDER_DISABLED") ||
          response.retryable
        )
          violation(path, "DISABLED acquisition has invalid root projection");
        break;
      case "BUSY":
        requireRoot(response, path, "CONCURRENCY_LIMITED", true);
        break;
      case "TIMED_OUT":
        requireRoot(response, path, "APIFY_RUN_TIMED_OUT", true);
        break;
      case "RATE_LIMITED":
        requireRoot(response, path, "APIFY_RATE_LIMITED", true);
        break;
      case "FAILED":
        requireRoot(
          response,
          path,
          "ACQUISITION_FAILED",
          acquisition.retryable,
        );
        break;
      case "UNSUPPORTED":
        violation(path, "UNSUPPORTED acquisition is reserved");
    }
    return;
  }
  if (cleanup.status === "FAILED") {
    requireRoot(
      response,
      path,
      cleanup.reasonCode as ResolutionReasonCode,
      false,
    );
    return;
  }
  if (document?.caption.status === "OMITTED") {
    requireRoot(response, path, "CAPTION_NOT_FOUND", false);
    return;
  }
  if (contextExtraction.status === "NOT_STARTED") {
    requireRoot(response, path, "REQUEST_DEADLINE_EXCEEDED", true);
    return;
  }
  if (!CONTEXT_CARRYING.includes(contextExtraction.status)) {
    if (
      response.status !== contextExtraction.status ||
      response.reasonCode !== contextExtraction.reasonCode ||
      response.retryable !== contextExtraction.retryable
    ) {
      violation(path, "root must mirror terminal context stage");
    }
  }
}

function validateAggregateRoot(
  response: PlaceCandidateResolutionResponse,
  path: string,
): void {
  if (!CONTEXT_CARRYING.includes(response.contextExtraction.status)) return;
  if (
    response.status === "TIMED_OUT" &&
    response.reasonCode === "REQUEST_DEADLINE_EXCEEDED" &&
    response.retryable
  )
    return;
  const collection = response.collectionContext;
  if (collection === null)
    violation(`${path}.collectionContext`, "is required");
  const declared = collection.declaredPlaceCount.value;
  const actual = response.places.length;
  if (actual > 0) {
    const declaredReason =
      declared === null || declared === actual
        ? null
        : declared < actual
          ? "DECLARED_COUNT_CONFLICT"
          : "DECLARED_COUNT_SHORTFALL";
    if (
      declaredReason !== null &&
      response.contextExtraction.status !== "PARTIAL"
    ) {
      violation(
        `${path}.contextExtraction`,
        "declared mismatch requires PARTIAL",
      );
    }
    if (
      ["DECLARED_COUNT_CONFLICT", "DECLARED_COUNT_SHORTFALL"].includes(
        response.contextExtraction.reasonCode ?? "",
      ) &&
      response.contextExtraction.reasonCode !== declaredReason
    ) {
      violation(
        `${path}.contextExtraction.reasonCode`,
        "must match declared count",
      );
    }
  }
  let expected: readonly [
    ResolutionStatus,
    ResolutionReasonCode | null,
    boolean,
  ];
  if (actual === 0) {
    expected =
      declared !== null && declared >= 2
        ? ["SOURCE_INCOMPLETE", "PLACE_NAMES_MISSING", false]
        : ["NO_CANDIDATE", "NO_PLACE_EVIDENCE", false];
  } else if (
    response.places.every(
      (place) => place.lookup.status === "SOURCE_INCOMPLETE",
    )
  ) {
    expected = ["SOURCE_INCOMPLETE", "QUERY_TOO_LONG", false];
  } else if (declared !== null && declared < actual) {
    expected = [
      "PARTIAL",
      "DECLARED_COUNT_CONFLICT",
      anyRetryable(response.places),
    ];
  } else if (declared !== null && declared > actual) {
    expected = [
      "PARTIAL",
      "DECLARED_COUNT_SHORTFALL",
      anyRetryable(response.places),
    ];
  } else if (
    response.contextExtraction.status === "PARTIAL" ||
    response.places.some((place) => place.lookup.status === "SOURCE_INCOMPLETE")
  ) {
    expected = [
      "PARTIAL",
      "MIXED_PLACE_RESULTS",
      anyRetryable(response.places),
    ];
  } else {
    const retained = response.places.reduce(
      (sum, place) => sum + place.lookup.retainedCount,
      0,
    );
    if (retained > 0) {
      expected = response.places.every(
        (place) => place.lookup.retainedCount > 0,
      )
        ? ["READY", null, false]
        : ["PARTIAL", "MIXED_PLACE_RESULTS", anyRetryable(response.places)];
    } else {
      const eligible = response.places.filter(
        (place) => place.lookup.status !== "SOURCE_INCOMPLETE",
      );
      if (allLookupStatus(eligible, "TIMED_OUT"))
        expected = ["TIMED_OUT", "KAKAO_TIMED_OUT", true];
      else if (allLookupStatus(eligible, "RATE_LIMITED"))
        expected = ["RATE_LIMITED", "KAKAO_RATE_LIMITED", true];
      else if (allLookupStatus(eligible, "FAILED")) {
        expected = [
          "FAILED",
          "KAKAO_FAILED",
          eligible.every((place) => place.lookup.retryable),
        ];
      } else if (allLookupStatus(eligible, "NO_CANDIDATE")) {
        expected = ["NO_CANDIDATE", "NO_MATCHING_CANDIDATE", false];
      } else
        expected = [
          "PARTIAL",
          "MIXED_PLACE_RESULTS",
          anyRetryable(response.places),
        ];
    }
  }
  if (
    response.status !== expected[0] ||
    response.reasonCode !== expected[1] ||
    response.retryable !== expected[2]
  ) {
    violation(path, "root aggregate does not match context/lookup precedence");
  }
}

function allLookupStatus(
  places: readonly PlaceContextResolution[],
  status: PlaceLookupStatus,
): boolean {
  return (
    places.length > 0 && places.every((place) => place.lookup.status === status)
  );
}

function anyRetryable(places: readonly PlaceContextResolution[]): boolean {
  return places.some((place) => place.lookup.retryable);
}

function validateRootPlaceProjection(
  response: PlaceCandidateResolutionResponse,
  path: string,
): void {
  const retained = response.places.reduce(
    (sum, place) => sum + place.lookup.retainedCount,
    0,
  );
  if (
    response.status === "READY" &&
    (response.places.length === 0 ||
      response.places.some((place) => place.lookup.retainedCount === 0))
  )
    violation(path, "READY requires candidates for every place");
  if (
    ["NO_CANDIDATE", "SOURCE_INCOMPLETE"].includes(response.status) &&
    retained !== 0
  ) {
    violation(path, `${response.status} cannot retain candidates`);
  }
  if (
    response.status === "PARTIAL" &&
    response.retryable !== anyRetryable(response.places)
  ) {
    violation(`${path}.retryable`, "PARTIAL must mirror any retryable lookup");
  }
  if (response.status === "FAILED" && response.reasonCode === "KAKAO_FAILED") {
    const eligible = response.places.filter(
      (place) => place.lookup.status !== "SOURCE_INCOMPLETE",
    );
    if (
      eligible.length === 0 ||
      eligible.some((place) => place.lookup.status !== "FAILED") ||
      response.retryable !== eligible.every((place) => place.lookup.retryable)
    )
      violation(path, "KAKAO_FAILED has invalid lookup projection");
  }
  const mixed =
    retained > 0 &&
    response.places.some((place) => place.lookup.retainedCount === 0);
  const deadline =
    response.status === "TIMED_OUT" &&
    response.reasonCode === "REQUEST_DEADLINE_EXCEEDED";
  if (mixed && response.status !== "PARTIAL" && !deadline)
    violation(path, "mixed lookup results require PARTIAL");
}

function validateWarnings(
  response: PlaceCandidateResolutionResponse,
  path: string,
): void {
  const has = (warning: ResolutionWarningCode) =>
    response.warningCodes.includes(warning);
  const truncated = response.document?.caption.status === "TRUNCATED";
  if (has("CAPTION_TRUNCATED") !== truncated)
    violation(`${path}.warningCodes`, "CAPTION_TRUNCATED mismatch");
  const unverified = response.places.some((place) =>
    place.lookup.candidates.some(
      (candidate) => candidate.regionMatch !== "VERIFIED",
    ),
  );
  if (has("SOME_CANDIDATES_UNVERIFIED") !== unverified) {
    violation(`${path}.warningCodes`, "SOME_CANDIDATES_UNVERIFIED mismatch");
  }
  const failedLookup = response.places.some((place) =>
    ["TIMED_OUT", "RATE_LIMITED", "FAILED"].includes(place.lookup.status),
  );
  if (has("SOME_LOOKUPS_FAILED") !== failedLookup) {
    violation(`${path}.warningCodes`, "SOME_LOOKUPS_FAILED mismatch");
  }
  const limited = response.places.some((place) =>
    place.lookup.warningCodes.includes("CANDIDATE_LIMIT_REACHED"),
  );
  if (has("CANDIDATE_LIMIT_REACHED") !== limited) {
    violation(`${path}.warningCodes`, "CANDIDATE_LIMIT_REACHED mismatch");
  }
  if (
    response.contextExtraction.status !== "PARTIAL" &&
    has("SOME_PLACE_NAMES_MISSING")
  ) {
    violation(
      `${path}.warningCodes`,
      "SOME_PLACE_NAMES_MISSING requires PARTIAL context",
    );
  }
}

/** Internal common-field readers; successor parsers retain their own root and ownership contracts. */
export const placeResolutionFieldReaders = {
  exact: exactObject,
  input: parseInput,
  access: parseAccess,
  document: parseDocument,
  acquisition: parseAcquisition,
  cleanup: parseCleanup,
  field: parseStringField,
  collection: parseCollectionContext,
  lookup: parseLookup,
  proof: parseSaveProof,
  candidate: parseCandidate,
};
