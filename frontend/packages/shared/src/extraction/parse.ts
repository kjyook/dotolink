import {
  codePointLength,
  codePointSlice,
  isWellFormedUnicode,
  lowestOccurrenceStart,
  utf8ByteLength,
} from "./code-points";
import {
  isCanonicalDiagnosticCode,
  isKnownProblemCode,
  isKnownWarningCode,
  KNOWN_PROBLEM_CODES,
  RESERVED_ACCESS_REASON_CODES,
  WARNING_CANDIDATE_LIMIT_REACHED,
  WARNING_EVIDENCE_MISMATCH,
  WARNING_RESOLVED_TYPE_CONFLICT,
} from "./diagnostics";
import type {
  AccessDecision,
  AcquisitionOutcome,
  AcquisitionStatus,
  CaptionStatus,
  CleanupOutcome,
  CleanupStatus,
  ExtractionOutcome,
  ExtractionPreviewRequest,
  ExtractionPreviewResponse,
  ExtractionProblemResponse,
  SyncExtractionAdmissionProblemResponse,
  ExtractionStatus,
  InputRouteKind,
  PlaceCandidate,
  PlaceCandidateField,
  PlaceEvidence,
  PreviewAccess,
  PreviewCaption,
  PreviewCoverage,
  PreviewCoverageChannel,
  PreviewDocument,
  PreviewInput,
  PreviewProvenance,
  ProblemStatus,
  StageOutcome,
} from "./types";
import {
  ACCESS_DECISIONS,
  ACQUISITION_STATUSES,
  APIFY_ACQUISITION_METHOD,
  APIFY_ACTOR_ID,
  APIFY_CAPTION_PROFILE_VERSION,
  CAPTION_MAX_BYTES,
  CAPTION_STATUSES,
  CLEANUP_STATUSES,
  EXTRACTION_ACCESS_POLICY_VERSION,
  EXTRACTION_INPUT_PLATFORM,
  EXTRACTION_PREVIEW_SCHEMA_VERSION,
  EXTRACTION_PROCESSING_POLICY,
  EXTRACTION_STATUSES,
  INPUT_ROUTE_KINDS,
  MAX_PLACE_CANDIDATES,
  PROBLEM_STATUSES,
  RESOLVED_CONTENT_TYPES,
} from "./types";
import { parseCanonicalInstagramUrl } from "./url";

/**
 * Strict structural parser for the preview contract. It accepts and rejects
 * exactly the same documents as the Java side (`PreviewJson` + record
 * invariants): unknown keys fail, a missing key differs from an explicit null,
 * and every cross-field rule of the approved spec is enforced.
 */
export class ExtractionContractViolation extends Error {
  readonly path: string;

  constructor(path: string, message: string) {
    super(`${path}: ${message}`);
    this.name = "ExtractionContractViolation";
    this.path = path;
  }
}

export function parseExtractionPreviewRequest(value: unknown): ExtractionPreviewRequest {
  const path = "request";
  const record = exactObject(value, path, ["url"]);
  return { url: requireString(record["url"], `${path}.url`) };
}

const REQUEST_ID_PATTERN = /^[\x21-\x7e]{1,64}$/;
const NUMERIC_BUILD_PATTERN = /^\d+\.\d+\.\d+$/;
const COLLECTED_AT_PATTERN = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$/;
const SHORTCODE_PATTERN = /^[A-Za-z0-9_-]{5,64}$/;
const CANDIDATE_ID_PATTERN = /^p-(?:10|[1-9])$/;

function violation(path: string, message: string): never {
  throw new ExtractionContractViolation(path, message);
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
  if (typeof value !== "string") {
    violation(path, "must be a string");
  }
  return value;
}

function requireStringOrNull(value: unknown, path: string): string | null {
  if (value !== null && typeof value !== "string") {
    violation(path, "must be a string or null");
  }
  return value as string | null;
}

function requireBoolean(value: unknown, path: string): boolean {
  if (typeof value !== "boolean") {
    violation(path, "must be a boolean");
  }
  return value;
}

function requireInt(value: unknown, path: string): number {
  if (typeof value !== "number" || !Number.isInteger(value)) {
    violation(path, "must be an integer");
  }
  return value;
}

function requireLiteral<Literal extends string>(
  value: unknown,
  path: string,
  literal: Literal,
): Literal {
  if (value !== literal) {
    violation(path, `must be exactly "${literal}"`);
  }
  return literal;
}

function requireEnum<Value extends string>(
  value: unknown,
  path: string,
  allowed: readonly Value[],
): Value {
  if (typeof value !== "string" || !(allowed as readonly string[]).includes(value)) {
    violation(path, `must be one of ${allowed.join(", ")}`);
  }
  return value as Value;
}

function requireWarningCodes(
  value: unknown,
  path: string,
  allowedKnownCodes: readonly string[],
): readonly string[] {
  if (!Array.isArray(value)) {
    violation(path, "must be an array of diagnostic codes");
  }
  const codes = value.map((entry, index) => requireString(entry, `${path}[${index}]`));
  for (const code of codes) {
    if (!isCanonicalDiagnosticCode(code)) {
      violation(path, "codes must be ASCII uppercase snake-case of 1..64 chars");
    }
    if (isKnownWarningCode(code) && !allowedKnownCodes.includes(code)) {
      violation(path, `must not carry registered warning ${code} at this level`);
    }
  }
  if (new Set(codes).size !== codes.length) {
    violation(path, "must not contain duplicates");
  }
  return codes;
}

function parseInput(value: unknown, path: string): PreviewInput {
  const record = exactObject(value, path, ["platform", "normalizedUrl", "inputRouteKind"]);
  const platform = requireLiteral(record["platform"], `${path}.platform`, EXTRACTION_INPUT_PLATFORM);
  const normalizedUrl = requireString(record["normalizedUrl"], `${path}.normalizedUrl`);
  const inputRouteKind = requireEnum<InputRouteKind>(
    record["inputRouteKind"],
    `${path}.inputRouteKind`,
    INPUT_ROUTE_KINDS,
  );
  const parts = parseCanonicalInstagramUrl(normalizedUrl);
  if (parts === null) {
    violation(`${path}.normalizedUrl`, "must be a trailing-slash canonical Instagram URL");
  }
  if (parts.inputRouteKind !== inputRouteKind) {
    violation(`${path}.inputRouteKind`, "must match the normalizedUrl route spelling");
  }
  return { platform, normalizedUrl, inputRouteKind };
}

function parseAccess(value: unknown, path: string): PreviewAccess {
  const record = exactObject(value, path, ["decision", "policyVersion"]);
  return {
    decision: requireEnum<AccessDecision>(record["decision"], `${path}.decision`, ACCESS_DECISIONS),
    policyVersion: requireLiteral(
      record["policyVersion"],
      `${path}.policyVersion`,
      EXTRACTION_ACCESS_POLICY_VERSION,
    ),
  };
}

function parseCaption(value: unknown, path: string): PreviewCaption {
  const record = exactObject(value, path, ["text", "status", "omittedReason", "byteLength"]);
  const text = requireStringOrNull(record["text"], `${path}.text`);
  const status = requireEnum<CaptionStatus>(record["status"], `${path}.status`, CAPTION_STATUSES);
  const omittedReason = record["omittedReason"];
  const byteLength = requireInt(record["byteLength"], `${path}.byteLength`);
  if (status === "OMITTED") {
    if (text !== null) {
      violation(`${path}.text`, "OMITTED caption must have null text");
    }
    if (omittedReason !== "CAPTION_NOT_FOUND") {
      violation(`${path}.omittedReason`, "OMITTED caption requires CAPTION_NOT_FOUND");
    }
    if (byteLength !== 0) {
      violation(`${path}.byteLength`, "OMITTED caption requires byteLength 0");
    }
    return { text: null, status, omittedReason: "CAPTION_NOT_FOUND", byteLength: 0 };
  }
  if (text === null || !isWellFormedUnicode(text)) {
    violation(`${path}.text`, `${status} caption requires well-formed text`);
  }
  if (omittedReason !== null) {
    violation(`${path}.omittedReason`, `${status} caption requires null omittedReason`);
  }
  if (byteLength !== utf8ByteLength(text)) {
    violation(`${path}.byteLength`, "must equal the UTF-8 byte count of text");
  }
  if (byteLength > CAPTION_MAX_BYTES) {
    violation(`${path}.byteLength`, `must not exceed ${CAPTION_MAX_BYTES}`);
  }
  if (status === "COLLECTED" && text.trim().length === 0) {
    violation(`${path}.text`, "COLLECTED caption must be non-empty after trim");
  }
  if (status === "TRUNCATED" && byteLength < 1) {
    violation(`${path}.byteLength`, "TRUNCATED caption requires byteLength >= 1");
  }
  return { text, status, omittedReason: null, byteLength };
}

function parseCoverageChannel(
  value: unknown,
  path: string,
  expected: { status: CaptionStatus; omittedReason: string | null } | null,
): PreviewCoverageChannel {
  const record = exactObject(value, path, ["status", "omittedReason"]);
  const status = requireEnum<CaptionStatus>(record["status"], `${path}.status`, CAPTION_STATUSES);
  const omittedReason = record["omittedReason"];
  if (
    omittedReason !== null &&
    omittedReason !== "CAPTION_NOT_FOUND" &&
    omittedReason !== "NOT_REQUESTED_BY_SCOPE"
  ) {
    violation(`${path}.omittedReason`, "must be a channel omission reason or null");
  }
  if (expected !== null && (status !== expected.status || omittedReason !== expected.omittedReason)) {
    violation(path, "must mirror the expected channel state");
  }
  return { status, omittedReason: omittedReason as PreviewCoverageChannel["omittedReason"] };
}

function parseCoverage(value: unknown, path: string, caption: PreviewCaption): PreviewCoverage {
  const record = exactObject(value, path, ["overall", "channels"]);
  const channelsRecord = exactObject(record["channels"], `${path}.channels`, [
    "caption",
    "body",
    "visibleText",
  ]);
  const coverage: PreviewCoverage = {
    overall: requireEnum<PreviewCoverage["overall"]>(record["overall"], `${path}.overall`, [
      "PARTIAL",
      "UNKNOWN",
    ]),
    channels: {
      caption: parseCoverageChannel(channelsRecord["caption"], `${path}.channels.caption`, {
        status: caption.status,
        omittedReason: caption.omittedReason,
      }),
      body: parseCoverageChannel(channelsRecord["body"], `${path}.channels.body`, {
        status: "OMITTED",
        omittedReason: "NOT_REQUESTED_BY_SCOPE",
      }),
      visibleText: parseCoverageChannel(channelsRecord["visibleText"], `${path}.channels.visibleText`, {
        status: "OMITTED",
        omittedReason: "NOT_REQUESTED_BY_SCOPE",
      }),
    },
  };
  const expectedOverall = caption.status === "OMITTED" ? "UNKNOWN" : "PARTIAL";
  if (coverage.overall !== expectedOverall) {
    violation(`${path}.overall`, `must be ${expectedOverall} for the caption channel state`);
  }
  return coverage;
}

function parseProvenance(value: unknown, path: string): PreviewProvenance {
  const record = exactObject(value, path, [
    "method",
    "actorId",
    "configuredBuild",
    "returnedBuild",
    "profileVersion",
    "collectedAt",
  ]);
  const configuredBuild = requireString(record["configuredBuild"], `${path}.configuredBuild`);
  const returnedBuild = requireString(record["returnedBuild"], `${path}.returnedBuild`);
  const collectedAt = requireString(record["collectedAt"], `${path}.collectedAt`);
  if (!NUMERIC_BUILD_PATTERN.test(configuredBuild) || !NUMERIC_BUILD_PATTERN.test(returnedBuild)) {
    violation(path, "builds must be MAJOR.MINOR.BUILD numeric strings");
  }
  const collectedAtMillis = Date.parse(collectedAt);
  if (
    !COLLECTED_AT_PATTERN.test(collectedAt) ||
    !Number.isFinite(collectedAtMillis) ||
    new Date(collectedAtMillis).toISOString() !== collectedAt
  ) {
    violation(`${path}.collectedAt`, "must be a valid UTC RFC 3339 millisecond instant");
  }
  return {
    method: requireLiteral(record["method"], `${path}.method`, APIFY_ACQUISITION_METHOD),
    actorId: requireLiteral(record["actorId"], `${path}.actorId`, APIFY_ACTOR_ID),
    configuredBuild,
    returnedBuild,
    profileVersion: requireLiteral(
      record["profileVersion"],
      `${path}.profileVersion`,
      APIFY_CAPTION_PROFILE_VERSION,
    ),
    collectedAt,
  };
}

function parseDocument(value: unknown, path: string): PreviewDocument {
  const record = exactObject(value, path, [
    "sourceUrl",
    "shortcode",
    "resolvedContentType",
    "caption",
    "coverage",
    "provenance",
  ]);
  const sourceUrl = requireString(record["sourceUrl"], `${path}.sourceUrl`);
  const shortcode = requireString(record["shortcode"], `${path}.shortcode`);
  const parts = parseCanonicalInstagramUrl(sourceUrl);
  if (parts === null) {
    violation(`${path}.sourceUrl`, "must be a trailing-slash canonical Instagram URL");
  }
  if (!SHORTCODE_PATTERN.test(shortcode) || parts.shortcode !== shortcode) {
    violation(`${path}.shortcode`, "must equal the sourceUrl shortcode");
  }
  const caption = parseCaption(record["caption"], `${path}.caption`);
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
  };
}

interface StageRules<Status extends string> {
  readonly statuses: readonly Status[];
  readonly nullReasonStatuses: readonly Status[];
  readonly forcedRetryableTrue: readonly Status[];
  readonly reasonMappedRetryableStatuses: readonly Status[];
  readonly retryableReasonCodes: readonly string[];
  readonly allowedKnownWarnings: readonly string[];
}

function parseStageOutcome<Status extends string>(
  value: unknown,
  path: string,
  rules: StageRules<Status>,
): StageOutcome<Status> {
  const record = exactObject(value, path, ["status", "reasonCode", "retryable", "warningCodes"]);
  const status = requireEnum<Status>(record["status"], `${path}.status`, rules.statuses);
  const reasonCode = requireStringOrNull(record["reasonCode"], `${path}.reasonCode`);
  const retryable = requireBoolean(record["retryable"], `${path}.retryable`);
  const warningCodes = requireWarningCodes(
    record["warningCodes"],
    `${path}.warningCodes`,
    rules.allowedKnownWarnings,
  );
  if (rules.nullReasonStatuses.includes(status)) {
    if (reasonCode !== null) {
      violation(`${path}.reasonCode`, `${status} requires null reasonCode`);
    }
  } else if (reasonCode === null || !isCanonicalDiagnosticCode(reasonCode)) {
    violation(`${path}.reasonCode`, `${status} requires a canonical reasonCode`);
  }
  const expectedRetryable =
    rules.forcedRetryableTrue.includes(status) ||
    (rules.reasonMappedRetryableStatuses.includes(status) &&
      reasonCode !== null &&
      rules.retryableReasonCodes.includes(reasonCode));
  if (retryable !== expectedRetryable) {
    violation(`${path}.retryable`, `${status} requires retryable ${String(expectedRetryable)}`);
  }
  return { status, reasonCode, retryable, warningCodes };
}

function parseAcquisition(value: unknown, path: string): AcquisitionOutcome {
  const outcome = parseStageOutcome<AcquisitionStatus>(value, path, {
    statuses: ACQUISITION_STATUSES,
    nullReasonStatuses: ["NOT_STARTED", "SUCCEEDED"],
    forcedRetryableTrue: ["BUSY", "TIMED_OUT", "RATE_LIMITED"],
    reasonMappedRetryableStatuses: ["FAILED"],
    retryableReasonCodes: ["UPSTREAM_UNAVAILABLE"],
    allowedKnownWarnings: [WARNING_RESOLVED_TYPE_CONFLICT],
  });
  if (
    outcome.reasonCode !== null &&
    (RESERVED_ACCESS_REASON_CODES as readonly string[]).includes(outcome.reasonCode)
  ) {
    violation(
      `${path}.reasonCode`,
      `reserved access reason must not be emitted by ${APIFY_CAPTION_PROFILE_VERSION}`,
    );
  }
  return outcome;
}

function parseCleanup(value: unknown, path: string): CleanupOutcome {
  return parseStageOutcome<CleanupStatus>(value, path, {
    statuses: CLEANUP_STATUSES,
    nullReasonStatuses: ["NOT_APPLICABLE", "SUCCEEDED"],
    forcedRetryableTrue: [],
    reasonMappedRetryableStatuses: [],
    retryableReasonCodes: [],
    allowedKnownWarnings: [],
  });
}

function parseExtraction(value: unknown, path: string): ExtractionOutcome {
  return parseStageOutcome<ExtractionStatus>(value, path, {
    statuses: EXTRACTION_STATUSES,
    nullReasonStatuses: ["NOT_STARTED", "SUCCEEDED", "PARTIAL"],
    forcedRetryableTrue: ["TIMED_OUT", "RATE_LIMITED"],
    reasonMappedRetryableStatuses: ["FAILED"],
    retryableReasonCodes: ["UPSTREAM_UNAVAILABLE"],
    allowedKnownWarnings: [WARNING_CANDIDATE_LIMIT_REACHED],
  });
}

function parseEvidence(value: unknown, path: string): PlaceEvidence {
  const record = exactObject(value, path, ["channel", "quote", "startCodePoint", "endCodePoint"]);
  const quote = requireString(record["quote"], `${path}.quote`);
  const startCodePoint = requireInt(record["startCodePoint"], `${path}.startCodePoint`);
  const endCodePoint = requireInt(record["endCodePoint"], `${path}.endCodePoint`);
  if (!isWellFormedUnicode(quote) || quote.length === 0) {
    violation(`${path}.quote`, "must be a non-empty well-formed string");
  }
  if (startCodePoint < 0 || endCodePoint <= startCodePoint) {
    violation(path, "offsets must satisfy 0 <= start < end");
  }
  if (endCodePoint - startCodePoint !== codePointLength(quote)) {
    violation(path, "offset span must equal the quote code-point length");
  }
  return {
    channel: requireLiteral(record["channel"], `${path}.channel`, "CAPTION"),
    quote,
    startCodePoint,
    endCodePoint,
  };
}

function parseCandidateField(value: unknown, path: string): PlaceCandidateField {
  const record = exactObject(value, path, ["value", "evidence", "warningCodes"]);
  const fieldValue = requireStringOrNull(record["value"], `${path}.value`);
  const warningCodes = requireWarningCodes(record["warningCodes"], `${path}.warningCodes`, [
    WARNING_EVIDENCE_MISMATCH,
  ]);
  const evidence = record["evidence"] === null ? null : parseEvidence(record["evidence"], `${path}.evidence`);
  if ((fieldValue === null) !== (evidence === null)) {
    violation(path, "value and evidence must be null together or present together");
  }
  if (fieldValue !== null) {
    if (!isWellFormedUnicode(fieldValue) || fieldValue.length === 0) {
      violation(`${path}.value`, "must be a non-empty well-formed string");
    }
    if (evidence === null || !evidence.quote.trim().includes(fieldValue)) {
      violation(`${path}.value`, "must be an exact substring of the trimmed quote");
    }
    if (warningCodes.includes(WARNING_EVIDENCE_MISMATCH)) {
      violation(`${path}.warningCodes`, "EVIDENCE_MISMATCH fields must carry null value and evidence");
    }
  }
  return { value: fieldValue, evidence, warningCodes };
}

function parseCandidate(value: unknown, path: string): PlaceCandidate {
  const record = exactObject(value, path, [
    "candidateId",
    "placeName",
    "address",
    "businessHours",
    "description",
  ]);
  const candidateId = requireString(record["candidateId"], `${path}.candidateId`);
  if (!CANDIDATE_ID_PATTERN.test(candidateId)) {
    violation(`${path}.candidateId`, "must match p-1..p-10");
  }
  const candidate: PlaceCandidate = {
    candidateId,
    placeName: parseCandidateField(record["placeName"], `${path}.placeName`),
    address: parseCandidateField(record["address"], `${path}.address`),
    businessHours: parseCandidateField(record["businessHours"], `${path}.businessHours`),
    description: parseCandidateField(record["description"], `${path}.description`),
  };
  const fields = [candidate.placeName, candidate.address, candidate.businessHours, candidate.description];
  if (fields.every((field) => field.value === null)) {
    violation(path, "a candidate must keep at least one non-null field value");
  }
  return candidate;
}

const GEMINI_CALLED_STATUSES: readonly ExtractionStatus[] = [
  "SUCCEEDED",
  "PARTIAL",
  "NO_CANDIDATE",
  "SAFETY_BLOCKED",
  "INVALID_OUTPUT",
  "TIMED_OUT",
  "RATE_LIMITED",
  "FAILED",
];

const CLEANUP_FREE_ACQUISITION_STATUSES: readonly AcquisitionStatus[] = [
  "NOT_STARTED",
  "DISABLED",
  "BUSY",
];

export function parseExtractionPreviewResponse(value: unknown): ExtractionPreviewResponse {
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
    "extraction",
    "places",
    "warningCodes",
    "retryable",
  ]);
  const requestId = requireString(record["requestId"], `${path}.requestId`);
  if (!REQUEST_ID_PATTERN.test(requestId)) {
    violation(`${path}.requestId`, "must be opaque printable ASCII of 1..64 chars");
  }
  const input = parseInput(record["input"], `${path}.input`);
  const access = parseAccess(record["access"], `${path}.access`);
  const document =
    record["document"] === null ? null : parseDocument(record["document"], `${path}.document`);
  const acquisition = parseAcquisition(record["acquisition"], `${path}.acquisition`);
  const cleanup = parseCleanup(record["cleanup"], `${path}.cleanup`);
  const extraction = parseExtraction(record["extraction"], `${path}.extraction`);
  if (!Array.isArray(record["places"])) {
    violation(`${path}.places`, "must be an array");
  }
  const places = (record["places"] as unknown[]).map((entry, index) =>
    parseCandidate(entry, `${path}.places[${index}]`),
  );
  const warningCodes = requireWarningCodes(record["warningCodes"], `${path}.warningCodes`, []);
  const retryable = requireBoolean(record["retryable"], `${path}.retryable`);

  const response: ExtractionPreviewResponse = {
    schemaVersion: requireLiteral(
      record["schemaVersion"],
      `${path}.schemaVersion`,
      EXTRACTION_PREVIEW_SCHEMA_VERSION,
    ),
    requestId,
    processingPolicy: requireLiteral(
      record["processingPolicy"],
      `${path}.processingPolicy`,
      EXTRACTION_PROCESSING_POLICY,
    ),
    input,
    access,
    document,
    acquisition,
    cleanup,
    extraction,
    places,
    warningCodes,
    retryable,
  };
  validateCrossFieldRules(response, path);
  return response;
}

function validateCrossFieldRules(response: ExtractionPreviewResponse, path: string): void {
  const { input, access, document, acquisition, cleanup, extraction, places } = response;

  const bound = document !== null;
  if (bound !== (acquisition.status === "SUCCEEDED")) {
    violation(`${path}.document`, "must be present exactly when acquisition SUCCEEDED");
  }
  const expectedAccess = bound ? "PUBLIC_URL_TRANSIENT_PREVIEW" : "NOT_EVALUATED";
  if (access.decision !== expectedAccess) {
    violation(`${path}.access.decision`, `must be ${expectedAccess} for this document binding`);
  }
  if (acquisition.status === "UNSUPPORTED") {
    violation(
      `${path}.acquisition.status`,
      "UNSUPPORTED is reserved and not emitted by apify-instagram-caption-v1",
    );
  }
  if (document !== null && document.sourceUrl !== input.normalizedUrl) {
    violation(`${path}.document.sourceUrl`, "must equal input.normalizedUrl");
  }
  if (
    acquisition.warningCodes.includes(WARNING_RESOLVED_TYPE_CONFLICT) &&
    (document === null || document.resolvedContentType !== "UNKNOWN")
  ) {
    violation(`${path}.acquisition.warningCodes`, "RESOLVED_TYPE_CONFLICT requires a bound document with UNKNOWN type");
  }

  if (CLEANUP_FREE_ACQUISITION_STATUSES.includes(acquisition.status) && cleanup.status !== "NOT_APPLICABLE") {
    violation(`${path}.cleanup.status`, "must be NOT_APPLICABLE before any provider run exists");
  }
  if (cleanup.status === "FAILED" && extraction.status !== "SKIPPED") {
    violation(`${path}.extraction.status`, "cleanup FAILED requires extraction SKIPPED");
  }
  if (GEMINI_CALLED_STATUSES.includes(extraction.status)) {
    if (
      acquisition.status !== "SUCCEEDED" ||
      cleanup.status !== "SUCCEEDED" ||
      document === null ||
      document.caption.status === "OMITTED"
    ) {
      violation(
        `${path}.extraction.status`,
        `${extraction.status} requires successful acquisition, cleanup and a caption`,
      );
    }
  }
  if (extraction.status === "DISABLED") {
    if (acquisition.status !== "NOT_STARTED" || cleanup.status !== "NOT_APPLICABLE") {
      violation(`${path}.extraction.status`, "DISABLED is a preflight tuple: acquisition NOT_STARTED, cleanup NOT_APPLICABLE");
    }
  }
  if (extraction.status === "NOT_STARTED") {
    if (acquisition.status === "NOT_STARTED" || acquisition.status === "SUCCEEDED") {
      violation(`${path}.extraction.status`, "NOT_STARTED requires a non-successful acquisition outcome");
    }
  }
  if (extraction.status === "SKIPPED") {
    const cleanupFailed = cleanup.status === "FAILED";
    const captionMissing =
      acquisition.status === "SUCCEEDED" &&
      cleanup.status === "SUCCEEDED" &&
      document !== null &&
      document.caption.status === "OMITTED";
    if (cleanupFailed && extraction.reasonCode !== cleanup.reasonCode) {
      violation(`${path}.extraction.reasonCode`, "must repeat the cleanup failure reasonCode");
    }
    if (captionMissing && extraction.reasonCode !== "CAPTION_NOT_FOUND") {
      violation(`${path}.extraction.reasonCode`, "caption-missing extraction requires CAPTION_NOT_FOUND");
    }
    if (!cleanupFailed && !captionMissing) {
      violation(`${path}.extraction.status`, "SKIPPED requires a failed cleanup or a caption-missing success");
    }
  }

  if (places.length > MAX_PLACE_CANDIDATES) {
    violation(`${path}.places`, `must contain at most ${MAX_PLACE_CANDIDATES}`);
  }
  const extracted = extraction.status === "SUCCEEDED" || extraction.status === "PARTIAL";
  if (extracted === (places.length === 0)) {
    violation(`${path}.places`, "must be non-empty exactly for SUCCEEDED or PARTIAL extraction");
  }
  if (
    places.length === MAX_PLACE_CANDIDATES &&
    !extraction.warningCodes.includes(WARNING_CANDIDATE_LIMIT_REACHED)
  ) {
    violation(`${path}.extraction.warningCodes`, "ten candidates require the CANDIDATE_LIMIT_REACHED warning");
  }
  if (extraction.warningCodes.includes(WARNING_CANDIDATE_LIMIT_REACHED)) {
    const canCarryLimitWarning =
      extraction.status === "SUCCEEDED" ||
      extraction.status === "PARTIAL" ||
      extraction.status === "NO_CANDIDATE" ||
      (extraction.status === "INVALID_OUTPUT" && extraction.reasonCode === "EVIDENCE_MISMATCH");
    if (!canCarryLimitWarning) {
      violation(
        `${path}.extraction.warningCodes`,
        "CANDIDATE_LIMIT_REACHED requires a schema-valid ten-candidate model result",
      );
    }
  }
  places.forEach((place, index) => {
    if (place.candidateId !== `p-${index + 1}`) {
      violation(`${path}.places[${index}].candidateId`, "must follow post-validation array order");
    }
    const fields = [place.placeName, place.address, place.businessHours, place.description];
    for (const field of fields) {
      if (extraction.status === "SUCCEEDED" && field.warningCodes.includes(WARNING_EVIDENCE_MISMATCH)) {
        violation(`${path}.places[${index}]`, "SUCCEEDED extraction must not carry EVIDENCE_MISMATCH fields");
      }
      if (field.evidence === null) {
        continue;
      }
      const caption = document?.caption.text ?? null;
      if (caption === null) {
        violation(`${path}.places[${index}]`, "evidence requires a caption text to bind to");
      }
      const lowestStart = lowestOccurrenceStart(caption, field.evidence.quote);
      if (lowestStart === null) {
        violation(`${path}.places[${index}]`, "evidence quote must be an exact contiguous caption substring");
      }
      if (field.evidence.startCodePoint !== lowestStart) {
        violation(`${path}.places[${index}]`, "evidence must bind the lowest code-point occurrence of its quote");
      }
      const slice = codePointSlice(caption, field.evidence.startCodePoint, field.evidence.endCodePoint);
      if (slice !== field.evidence.quote) {
        violation(`${path}.places[${index}]`, "evidence offsets must slice the caption to the exact quote");
      }
    }
  });

  const expectedRetryable =
    cleanup.status === "FAILED"
      ? false
      : acquisition.retryable || cleanup.retryable || extraction.retryable;
  if (response.retryable !== expectedRetryable) {
    violation(`${path}.retryable`, `must be ${String(expectedRetryable)} for these stage outcomes`);
  }
}

export function parseExtractionProblemResponse(
  value: unknown,
): ExtractionProblemResponse | SyncExtractionAdmissionProblemResponse {
  const path = "problem";
  if (typeof value === "object" && value !== null && !Array.isArray(value)
      && (value as Record<string, unknown>)["type"] ===
        "https://pinpop.example/problems/sync-extraction-admission") {
    const record = exactObject(value, path, ["type", "title", "status", "code", "retryable"]);
    const status = requireInt(record["status"], `${path}.status`);
    const code = requireString(record["code"], `${path}.code`);
    const expected = KNOWN_PROBLEM_CODES[code as keyof typeof KNOWN_PROBLEM_CODES];
    if (!([429, 503] as readonly number[]).includes(status) || expected !== status) {
      violation(`${path}.status`, "must match a canonical sync admission code");
    }
    const retryable = record["retryable"];
    if (typeof retryable !== "boolean") violation(`${path}.retryable`, "must be boolean");
    const expectedRetryable = code !== "SYNC_EXTRACTION_DISABLED";
    if (retryable !== expectedRetryable) {
      violation(`${path}.retryable`, `must be ${String(expectedRetryable)} for ${code}`);
    }
    return {
      type: requireLiteral(record["type"], `${path}.type`,
        "https://pinpop.example/problems/sync-extraction-admission"),
      title: requireLiteral(record["title"], `${path}.title`,
        "Sync extraction admission failed"),
      status: status as 429 | 503,
      code: code as SyncExtractionAdmissionProblemResponse["code"],
      retryable,
    };
  }
  const record = exactObject(value, path, ["type", "title", "status", "code", "requestId"]);
  const title = requireString(record["title"], `${path}.title`);
  if (title.trim().length === 0) {
    violation(`${path}.title`, "must be a non-blank string");
  }
  const status = requireInt(record["status"], `${path}.status`);
  if (!([400, 413, 415, 500] as readonly number[]).includes(status)) {
    violation(`${path}.status`, "must be one of 400, 413, 415, 500");
  }
  const code = requireString(record["code"], `${path}.code`);
  if (!isCanonicalDiagnosticCode(code)) {
    violation(`${path}.code`, "must be an ASCII uppercase snake-case code of 1..64 chars");
  }
  if (isKnownProblemCode(code) && KNOWN_PROBLEM_CODES[code] !== status) {
    violation(`${path}.status`, `known code ${code} requires status ${KNOWN_PROBLEM_CODES[code]}`);
  }
  const requestId = requireString(record["requestId"], `${path}.requestId`);
  if (!REQUEST_ID_PATTERN.test(requestId)) {
    violation(`${path}.requestId`, "must be opaque printable ASCII of 1..64 chars");
  }
  return {
    type: requireLiteral(record["type"], `${path}.type`, "about:blank"),
    title,
    status: status as ProblemStatus,
    code,
    requestId,
  };
}
