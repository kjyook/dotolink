import { isWellFormedUnicode } from "../extraction/code-points";
import { parseCanonicalInstagramUrl } from "../extraction/url";
import { isPlaceResolutionSourcePreviewUrl } from "../place-resolution/source-preview";
import {
  EXTRACTION_JOB_FAILURE_CODES,
  EXTRACTION_JOB_PROBLEM_CODES,
  EXTRACTION_JOB_STATUSES,
  ExtractionJobContractViolation,
  type ExtractionCandidate,
  type ExtractionJob,
  type ExtractionJobList,
  type ExtractionJobProblem,
  type ExtractionJobSelection,
  type ExtractionNotificationItem,
  type ExtractionNotificationList,
  type ExtractionNotificationResolution,
  type ExtractionNotificationSummary,
  type NativeExtractionPushPayload,
  type NativeNotificationDevice,
  type NativeShareIngestionGrant,
} from "./types";

const UUID_V4 =
  /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const ISO_UTC =
  /^\d{4}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\d|3[01])T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,6})?Z$/;
const BASE64URL_32 = /^[A-Za-z0-9_-]{43}$/;
const KAKAO_ID = /^[0-9]{1,32}$/;
// Authenticated cursors are encoded as `keyId.payload.tag`; each component is
// base64url, but the signed wire value also contains the two separators.
const CURSOR = /^[A-Za-z0-9_.-]{1,4096}$/;
const RETRYABLE = new Set([
  "EXTRACTION_UNAVAILABLE",
  "PLACE_PROVIDER_UNAVAILABLE",
  "PROCESSING_OUTCOME_UNKNOWN",
  "PROCESSING_DEADLINE_EXCEEDED",
  "INFRASTRUCTURE_UNAVAILABLE",
  "PROVIDER_BUDGET_EXHAUSTED",
]);

function fail(path: string, message: string): never {
  throw new ExtractionJobContractViolation(path, message);
}

function exact(
  value: unknown,
  path: string,
  keys: readonly string[],
): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    fail(path, "must be an object");
  }
  const record = value as Record<string, unknown>;
  const actual = Object.keys(record);
  if (actual.length !== keys.length)
    fail(path, "has an unknown or missing member");
  for (const key of keys) {
    if (!Object.hasOwn(record, key)) fail(`${path}.${key}`, "must be present");
  }
  for (const key of actual) {
    if (!keys.includes(key))
      fail(`${path}.${key}`, "is not part of the contract");
  }
  return record;
}

function safeInteger(value: unknown, path: string, minimum = 0): number {
  if (!Number.isSafeInteger(value) || (value as number) < minimum) {
    fail(path, `must be a safe integer >= ${minimum}`);
  }
  return value as number;
}

function timestamp(value: unknown, path: string): string {
  if (typeof value !== "string" || !ISO_UTC.test(value)) {
    fail(path, "must be a canonical UTC timestamp");
  }
  const time = Date.parse(value);
  if (
    !Number.isFinite(time) ||
    new Date(time).toISOString().slice(0, 19) !== value.slice(0, 19)
  )
    fail(path, "must be a real UTC timestamp");
  return value;
}

function uuid(value: unknown, path: string): string {
  if (typeof value !== "string" || !UUID_V4.test(value)) {
    fail(path, "must be a canonical lowercase UUID v4");
  }
  return value;
}

function text(value: unknown, path: string, maximumCodePoints: number): string {
  if (typeof value !== "string" || !isWellFormedUnicode(value)) {
    fail(path, "must be well-formed Unicode text");
  }
  const length = [...value].length;
  if (length < 1 || length > maximumCodePoints || value !== value.trim()) {
    fail(path, `must contain 1..${maximumCodePoints} trimmed code points`);
  }
  return value;
}

function nullableText(
  value: unknown,
  path: string,
  maximumCodePoints: number,
): string | null {
  return value === null ? null : text(value, path, maximumCodePoints);
}

const STATUS_KEYS = [
  "schemaVersion",
  "jobId",
  "status",
  "revision",
  "notificationRevision",
  "createdAt",
  "processingDeadlineAt",
  "expiresAt",
  "completedAt",
  "failureCode",
  "retryable",
  "candidateCount",
  "dismissed",
] as const;

export function parseExtractionJob(value: unknown): ExtractionJob {
  const root = exact(value, "$", STATUS_KEYS);
  if (root.schemaVersion !== "extraction-job.v1")
    fail("$.schemaVersion", "is not v1");
  const jobId = uuid(root.jobId, "$.jobId");
  if (
    typeof root.status !== "string" ||
    !EXTRACTION_JOB_STATUSES.includes(root.status as never)
  ) {
    fail("$.status", "is not an extraction job status");
  }
  const status = root.status as ExtractionJob["status"];
  const revision = safeInteger(root.revision, "$.revision", 1);
  const notificationRevision = safeInteger(
    root.notificationRevision,
    "$.notificationRevision",
    1,
  );
  if (notificationRevision > 3) fail("$.notificationRevision", "must be 1..3");
  const createdAt = timestamp(root.createdAt, "$.createdAt");
  const processingDeadlineAt = timestamp(
    root.processingDeadlineAt,
    "$.processingDeadlineAt",
  );
  const expiresAt = timestamp(root.expiresAt, "$.expiresAt");
  if (
    Date.parse(processingDeadlineAt) !==
    Date.parse(createdAt) + 15 * 60_000
  ) {
    fail("$.processingDeadlineAt", "must be createdAt plus 15 minutes");
  }
  if (Date.parse(expiresAt) !== Date.parse(createdAt) + 24 * 60 * 60_000) {
    fail("$.expiresAt", "must be createdAt plus 24 hours");
  }
  const completedAt =
    root.completedAt === null
      ? null
      : timestamp(root.completedAt, "$.completedAt");
  const terminal =
    status === "READY" || status === "NO_CANDIDATE" || status === "FAILED";
  if (terminal !== (completedAt !== null)) {
    fail("$.completedAt", "does not match the effective status");
  }
  const failureCode = root.failureCode;
  if (
    failureCode !== null &&
    (typeof failureCode !== "string" ||
      !EXTRACTION_JOB_FAILURE_CODES.includes(failureCode as never))
  ) {
    fail("$.failureCode", "is not a failure code");
  }
  if ((status === "FAILED") !== (failureCode !== null)) {
    fail("$.failureCode", "must be present only for FAILED");
  }
  if (typeof root.retryable !== "boolean")
    fail("$.retryable", "must be boolean");
  if (root.retryable !== (failureCode !== null && RETRYABLE.has(failureCode))) {
    fail("$.retryable", "does not match failureCode");
  }
  const candidateCount =
    root.candidateCount === null
      ? null
      : safeInteger(root.candidateCount, "$.candidateCount", 1);
  if (
    (status === "READY") !== (candidateCount !== null) ||
    (candidateCount ?? 0) > 50
  ) {
    fail("$.candidateCount", "must be 1..50 only for READY");
  }
  if (typeof root.dismissed !== "boolean")
    fail("$.dismissed", "must be boolean");
  if (
    status !== "EXPIRED" &&
    notificationRevision === 3 &&
    failureCode !== "RETENTION_NOT_AUTHORIZED"
  ) {
    fail("$.notificationRevision", "revision 3 requires retention withdrawal");
  }
  if (status !== "EXPIRED") {
    const initial = status === "QUEUED" || status === "PROCESSING";
    const allowed =
      notificationRevision === (initial ? 1 : 2) ||
      (status === "FAILED" &&
        failureCode === "RETENTION_NOT_AUTHORIZED" &&
        notificationRevision === 3);
    if (!allowed) {
      fail("$.notificationRevision", "does not match the effective status");
    }
  }
  return {
    schemaVersion: "extraction-job.v1",
    jobId,
    status,
    revision,
    notificationRevision: notificationRevision as 1 | 2 | 3,
    createdAt,
    processingDeadlineAt,
    expiresAt,
    completedAt,
    failureCode: failureCode as ExtractionJob["failureCode"],
    retryable: root.retryable,
    candidateCount,
    dismissed: root.dismissed,
  };
}

export function parseExtractionJobList(value: unknown): ExtractionJobList {
  const root = exact(value, "$", ["schemaVersion", "items", "nextCursor"]);
  if (root.schemaVersion !== "extraction-job-list.v1")
    fail("$.schemaVersion", "is not v1");
  if (!Array.isArray(root.items) || root.items.length > 50)
    fail("$.items", "must have at most 50 items");
  const items = root.items.map(parseExtractionJob);
  const seen = new Set<string>();
  for (let index = 0; index < items.length; index += 1) {
    const item = items[index]!;
    if (item.dismissed)
      fail(`$.items[${index}].dismissed`, "listed jobs cannot be dismissed");
    if (seen.has(item.jobId)) fail("$.items", "contains duplicate jobs");
    seen.add(item.jobId);
    if (index > 0) {
      const previous = items[index - 1]!;
      if (
        Date.parse(previous.createdAt) < Date.parse(item.createdAt) ||
        (previous.createdAt === item.createdAt && previous.jobId <= item.jobId)
      ) {
        fail("$.items", "is not ordered by createdAt and jobId descending");
      }
    }
  }
  if (
    root.nextCursor !== null &&
    (typeof root.nextCursor !== "string" || !CURSOR.test(root.nextCursor))
  ) {
    fail("$.nextCursor", "must be a bounded base64url cursor or null");
  }
  return {
    schemaVersion: "extraction-job-list.v1",
    items,
    nextCursor: root.nextCursor as string | null,
  };
}

const CANDIDATE_KEYS = [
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
] as const;

function candidate(
  value: unknown,
  path: string,
  contextId: string,
): ExtractionCandidate {
  const root = exact(value, path, CANDIDATE_KEYS);
  if (root.provider !== "KAKAO") fail(`${path}.provider`, "must be KAKAO");
  if (
    typeof root.providerPlaceId !== "string" ||
    !KAKAO_ID.test(root.providerPlaceId)
  ) {
    fail(`${path}.providerPlaceId`, "must be a Kakao place ID");
  }
  const expectedId = `${contextId}:kakao:${root.providerPlaceId}`;
  if (root.candidateId !== expectedId)
    fail(`${path}.candidateId`, "is not canonical");
  if (
    typeof root.longitude !== "number" ||
    !Number.isFinite(root.longitude) ||
    root.longitude < -180 ||
    root.longitude > 180
  ) {
    fail(`${path}.longitude`, "must be a finite coordinate");
  }
  if (
    typeof root.latitude !== "number" ||
    !Number.isFinite(root.latitude) ||
    root.latitude < -90 ||
    root.latitude > 90
  ) {
    fail(`${path}.latitude`, "must be a finite coordinate");
  }
  const providerRank = safeInteger(
    root.providerRank,
    `${path}.providerRank`,
    1,
  );
  if (providerRank > 5) fail(`${path}.providerRank`, "must be 1..5");
  if (root.regionMatch !== "VERIFIED" && root.regionMatch !== "UNKNOWN") {
    fail(`${path}.regionMatch`, "is not a region match");
  }
  const placeUrl = text(root.placeUrl, `${path}.placeUrl`, 256);
  if (placeUrl !== `https://place.map.kakao.com/${root.providerPlaceId}`) {
    fail(`${path}.placeUrl`, "must be the canonical Kakao place URL");
  }
  return {
    candidateId: expectedId,
    provider: "KAKAO",
    providerPlaceId: root.providerPlaceId,
    placeName: text(root.placeName, `${path}.placeName`, 1024),
    categoryName: nullableText(root.categoryName, `${path}.categoryName`, 1024),
    categoryGroupCode: nullableText(
      root.categoryGroupCode,
      `${path}.categoryGroupCode`,
      64,
    ),
    categoryGroupName: nullableText(
      root.categoryGroupName,
      `${path}.categoryGroupName`,
      256,
    ),
    phone: nullableText(root.phone, `${path}.phone`, 256),
    addressName: nullableText(root.addressName, `${path}.addressName`, 1024),
    roadAddressName: nullableText(
      root.roadAddressName,
      `${path}.roadAddressName`,
      1024,
    ),
    longitude: root.longitude,
    latitude: root.latitude,
    placeUrl,
    providerRank,
    regionMatch: root.regionMatch,
  };
}

export function parseExtractionJobSelection(
  value: unknown,
): ExtractionJobSelection {
  const root = exact(value, "$", [
    "schemaVersion",
    "jobId",
    "resultRevision",
    "expiresAt",
    "source",
    "places",
    "saveProof",
    "saveProofExpiresAt",
  ]);
  if (root.schemaVersion !== "extraction-job-selection.v1")
    fail("$.schemaVersion", "is not v1");
  const jobId = uuid(root.jobId, "$.jobId");
  const resultRevision = safeInteger(
    root.resultRevision,
    "$.resultRevision",
    1,
  );
  const expiresAt = timestamp(root.expiresAt, "$.expiresAt");
  const proofExpiry = timestamp(
    root.saveProofExpiresAt,
    "$.saveProofExpiresAt",
  );
  if (Date.parse(proofExpiry) > Date.parse(expiresAt))
    fail("$.saveProofExpiresAt", "must not exceed result expiry");
  if (
    typeof root.saveProof !== "string" ||
    !root.saveProof.startsWith("ppsp1.") ||
    root.saveProof.length > 135_168
  ) {
    fail("$.saveProof", "must be a bounded ppsp1 envelope");
  }
  const source = parseExtractionSource(root.source);
  const { normalizedUrl, previewImageUrl, title, tags } = source;
  if (
    !Array.isArray(root.places) ||
    root.places.length < 1 ||
    root.places.length > 10
  ) {
    fail("$.places", "must contain 1..10 places");
  }
  let candidateCount = 0;
  const candidateIds = new Set<string>();
  const places = root.places.map((value, index) => {
    const path = `$.places[${index}]`;
    const place = exact(value, path, [
      "placeContextId",
      "captionPlaceName",
      "status",
      "candidates",
    ]);
    const contextId = `pc-${index + 1}`;
    if (place.placeContextId !== contextId)
      fail(`${path}.placeContextId`, "is not in source order");
    if (
      !["CANDIDATES", "NO_CANDIDATE", "UNAVAILABLE"].includes(
        place.status as string,
      )
    )
      fail(`${path}.status`, "is invalid");
    if (!Array.isArray(place.candidates) || place.candidates.length > 5)
      fail(`${path}.candidates`, "must contain at most five candidates");
    if ((place.status === "CANDIDATES") !== place.candidates.length > 0)
      fail(`${path}.candidates`, "does not match status");
    const candidates = place.candidates.map((item, candidateIndex) => {
      const parsed = candidate(
        item,
        `${path}.candidates[${candidateIndex}]`,
        contextId,
      );
      if (parsed.providerRank !== candidateIndex + 1)
        fail(
          `${path}.candidates[${candidateIndex}].providerRank`,
          "is not ordered",
        );
      if (candidateIds.has(parsed.candidateId))
        fail("$.places", "contains duplicate candidate IDs");
      candidateIds.add(parsed.candidateId);
      candidateCount += 1;
      return parsed;
    });
    return {
      placeContextId: contextId,
      captionPlaceName: text(
        place.captionPlaceName,
        `${path}.captionPlaceName`,
        512,
      ),
      status: place.status as "CANDIDATES" | "NO_CANDIDATE" | "UNAVAILABLE",
      candidates,
    };
  });
  if (candidateCount < 1 || candidateCount > 50)
    fail("$.places", "must expose 1..50 candidates");
  return {
    schemaVersion: "extraction-job-selection.v1",
    jobId,
    resultRevision,
    expiresAt,
    source: {
      platform: "INSTAGRAM",
      normalizedUrl,
      resolvedContentType: source.resolvedContentType as
        "POST" | "REEL" | "UNKNOWN",
      previewImageUrl,
      title,
      tags,
    },
    places,
    saveProof: root.saveProof,
    saveProofExpiresAt: proofExpiry,
  };
}

const NOTIFICATION_KEYS = [
  "jobId",
  "notificationRevision",
  "kind",
  "createdAt",
  "occurredAt",
  "expiresAt",
  "unread",
] as const;

function notification(
  value: unknown,
  path: string,
): ExtractionNotificationItem {
  const root = exact(value, path, NOTIFICATION_KEYS);
  const revision = safeInteger(
    root.notificationRevision,
    `${path}.notificationRevision`,
    1,
  );
  if (revision > 3) fail(`${path}.notificationRevision`, "must be 1..3");
  if (
    !["PROCESSING", "READY", "FAILED", "NO_CANDIDATE", "EXPIRED"].includes(
      root.kind as string,
    )
  )
    fail(`${path}.kind`, "is invalid");
  if (
    root.kind !== "EXPIRED" &&
    ((revision === 1 && root.kind !== "PROCESSING") ||
      (revision === 2 &&
        !["READY", "FAILED", "NO_CANDIDATE"].includes(root.kind as string)) ||
      (revision === 3 && root.kind !== "FAILED"))
  ) {
    fail(`${path}.kind`, "does not match notificationRevision");
  }
  const createdAt = timestamp(root.createdAt, `${path}.createdAt`);
  const occurredAt = timestamp(root.occurredAt, `${path}.occurredAt`);
  const expiresAt = timestamp(root.expiresAt, `${path}.expiresAt`);
  if (Date.parse(occurredAt) < Date.parse(createdAt))
    fail(`${path}.occurredAt`, "must not precede creation");
  if (root.kind === "EXPIRED" && root.unread !== false)
    fail(`${path}.unread`, "expired projection is read");
  if (typeof root.unread !== "boolean")
    fail(`${path}.unread`, "must be boolean");
  return {
    jobId: uuid(root.jobId, `${path}.jobId`),
    notificationRevision: revision as 1 | 2 | 3,
    kind: root.kind as ExtractionNotificationItem["kind"],
    createdAt,
    occurredAt,
    expiresAt,
    unread: root.unread,
  };
}

export function parseExtractionNotificationList(
  value: unknown,
): ExtractionNotificationList {
  const root = exact(value, "$", ["schemaVersion", "items", "nextCursor"]);
  if (root.schemaVersion !== "native-extraction-notification-list.v1")
    fail("$.schemaVersion", "is not v1");
  if (!Array.isArray(root.items) || root.items.length > 50)
    fail("$.items", "must have at most 50 items");
  const items = root.items.map((item, index) =>
    notification(item, `$.items[${index}]`),
  );
  const seen = new Set<string>();
  for (const item of items) {
    if (seen.has(item.jobId)) fail("$.items", "contains duplicate jobs");
    seen.add(item.jobId);
  }
  if (
    root.nextCursor !== null &&
    (typeof root.nextCursor !== "string" || !CURSOR.test(root.nextCursor))
  )
    fail("$.nextCursor", "is invalid");
  return {
    schemaVersion: "native-extraction-notification-list.v1",
    items,
    nextCursor: root.nextCursor as string | null,
  };
}

export function parseExtractionNotificationSummary(
  value: unknown,
): ExtractionNotificationSummary {
  const root = exact(value, "$", [
    "schemaVersion",
    "processingCount",
    "readyCount",
    "attentionCount",
    "unreadCount",
    "highlight",
  ]);
  if (root.schemaVersion !== "native-extraction-notification-summary.v1")
    fail("$.schemaVersion", "is not v1");
  const processingCount = safeInteger(
    root.processingCount,
    "$.processingCount",
  );
  const readyCount = safeInteger(root.readyCount, "$.readyCount");
  const attentionCount = safeInteger(root.attentionCount, "$.attentionCount");
  const unreadCount = safeInteger(root.unreadCount, "$.unreadCount");
  const highlight =
    root.highlight === null
      ? null
      : notification(root.highlight, "$.highlight");
  if (highlight === null && processingCount + readyCount + attentionCount !== 0)
    fail("$.highlight", "is required when work is visible");
  return {
    schemaVersion: "native-extraction-notification-summary.v1",
    processingCount,
    readyCount,
    attentionCount,
    unreadCount,
    highlight,
  };
}

export function parseExtractionNotificationResolution(
  value: unknown,
): ExtractionNotificationResolution {
  const root = exact(value, "$", ["schemaVersion", "jobId"]);
  if (root.schemaVersion !== "native-notification-resolution.v1") {
    fail("$.schemaVersion", "is not v1");
  }
  return {
    schemaVersion: "native-notification-resolution.v1",
    jobId: uuid(root.jobId, "$.jobId"),
  };
}

export function parseNativeShareIngestionGrant(
  value: unknown,
): NativeShareIngestionGrant {
  const root = exact(value, "$", [
    "schemaVersion",
    "grant",
    "generation",
    "expiresAt",
  ]);
  if (root.schemaVersion !== "native-share-ingestion-grant.v1") {
    fail("$.schemaVersion", "is not v1");
  }
  if (
    typeof root.grant !== "string" ||
    !/^ppig1_[A-Za-z0-9_-]{43}$/.test(root.grant)
  ) {
    fail("$.grant", "must be a canonical ingestion grant");
  }
  return {
    schemaVersion: "native-share-ingestion-grant.v1",
    grant: root.grant,
    generation: safeInteger(root.generation, "$.generation", 1),
    expiresAt: timestamp(root.expiresAt, "$.expiresAt"),
  };
}

export function parseNativeNotificationDevice(
  value: unknown,
): NativeNotificationDevice {
  const root = exact(value, "$", [
    "schemaVersion",
    "deviceRegistrationId",
    "clientGeneration",
  ]);
  if (root.schemaVersion !== "native-notification-device.v1") {
    fail("$.schemaVersion", "is not v1");
  }
  return {
    schemaVersion: "native-notification-device.v1",
    deviceRegistrationId: uuid(
      root.deviceRegistrationId,
      "$.deviceRegistrationId",
    ),
    clientGeneration: safeInteger(
      root.clientGeneration,
      "$.clientGeneration",
      1,
    ),
  };
}

export function parseNativeExtractionPushPayload(
  value: unknown,
): NativeExtractionPushPayload {
  const root = exact(value, "$", ["aps", "schemaVersion", "type", "resumeId"]);
  if (root.schemaVersion !== "native-extraction-notification.v1")
    fail("$.schemaVersion", "is not v1");
  if (root.type !== "EXTRACTION_PROCESSING" && root.type !== "EXTRACTION_READY" && root.type !== "EXTRACTION_FAILED")
    fail("$.type", "is invalid");
  if (typeof root.resumeId !== "string" || !BASE64URL_32.test(root.resumeId))
    fail("$.resumeId", "must be canonical 32-byte base64url");
  const aps = exact(root.aps, "$.aps", ["alert", "sound"]);
  if (aps.sound !== "default") fail("$.aps.sound", "must be default");
  const alert = exact(aps.alert, "$.aps.alert", ["title", "body"]);
  if (alert.title !== "도토링크" && alert.title !== "PinPop")
    fail("$.aps.alert.title", "must be 도토링크 or PinPop");
  const body =
    root.type === "EXTRACTION_PROCESSING"
      ? "추출 진행 중이에요. 완료되면 알려드릴게요."
      : root.type === "EXTRACTION_FAILED"
        ? "정확한 장소를 찾지 못했어요. 직접 찾기로 장소를 찾아 저장해주세요."
        : "추출이 완료되었어요. 장소를 선택해 주세요!";
  if (alert.body !== body) fail("$.aps.alert.body", "does not match type");
  return {
    aps: { alert: { title: alert.title, body }, sound: "default" },
    schemaVersion: "native-extraction-notification.v1",
    type: root.type,
    resumeId: root.resumeId,
  };
}

export function parsePinPopServerTime(value: string | null): number {
  if (value === null || !ISO_UTC.test(value))
    fail("PinPop-Server-Time", "is missing or malformed");
  const parsed = Date.parse(value);
  if (!Number.isFinite(parsed))
    fail("PinPop-Server-Time", "is not a real timestamp");
  return parsed;
}

const PROBLEM_STATUS: Readonly<Record<ExtractionJobProblem["code"], number>> = {
  REQUEST_INVALID: 400,
  INGESTION_GRANT_INVALID: 401,
  UNSUPPORTED_MEDIA_TYPE: 415,
  REQUEST_TOO_LARGE: 413,
  NOT_FOUND: 404,
  IDEMPOTENCY_CONFLICT: 409,
  TIKTOK_ADMISSION_DISABLED: 409,
  GRANT_REISSUE_REQUIRED: 409,
  GRANT_GENERATION_CONFLICT: 409,
  DEVICE_GENERATION_CONFLICT: 409,
  DEVICE_BINDING_CONFLICT: 409,
  RESULT_NOT_READY: 409,
  RESULT_FAILED: 409,
  RESULT_EMPTY: 409,
  RESULT_PROJECTION_INVALID: 409,
  RESULT_PROFILE_UNSUPPORTED: 409,
  RETRY_NOT_ALLOWED: 409,
  RESULT_EXPIRED: 410,
  RATE_LIMITED: 429,
  FEATURE_UNAVAILABLE: 503,
  INTERNAL_RETRYABLE: 503,
};

export function parseExtractionJobProblem(
  value: unknown,
  responseStatus: number,
): ExtractionJobProblem {
  const root = exact(value, "$", [
    "type",
    "title",
    "status",
    "code",
    "retryable",
  ]);
  if (root.type !== "https://pinpop.example/problems/extraction-job")
    fail("$.type", "is invalid");
  if (root.title !== "Extraction job request failed")
    fail("$.title", "is invalid");
  if (
    typeof root.code !== "string" ||
    !EXTRACTION_JOB_PROBLEM_CODES.includes(root.code as never)
  )
    fail("$.code", "is invalid");
  const code = root.code as ExtractionJobProblem["code"];
  if (root.status !== responseStatus || root.status !== PROBLEM_STATUS[code])
    fail("$.status", "does not match code");
  const retryable =
    code === "RATE_LIMITED" ||
    code === "FEATURE_UNAVAILABLE" ||
    code === "INTERNAL_RETRYABLE";
  if (root.retryable !== retryable) fail("$.retryable", "does not match code");
  return {
    type: "https://pinpop.example/problems/extraction-job",
    title: "Extraction job request failed",
    status: responseStatus,
    code,
    retryable,
  };
}

export function parseExtractionSource(
  value: unknown,
): import("./types").ExtractionSource {
  const source = exact(value, "$.source", [
    "platform",
    "normalizedUrl",
    "resolvedContentType",
    "previewImageUrl",
    "title",
    "tags",
  ]);
  if (source.platform !== "INSTAGRAM")
    fail("$.source.platform", "must be INSTAGRAM");
  if (
    !["POST", "REEL", "UNKNOWN"].includes(source.resolvedContentType as string)
  )
    fail("$.source.resolvedContentType", "is invalid");
  const normalizedUrl = text(
    source.normalizedUrl,
    "$.source.normalizedUrl",
    256,
  );
  if (parseCanonicalInstagramUrl(normalizedUrl) === null) {
    fail("$.source.normalizedUrl", "must be a canonical public Instagram URL");
  }
  const previewImageUrl =
    source.previewImageUrl === null
      ? null
      : text(source.previewImageUrl, "$.source.previewImageUrl", 4096);
  if (
    previewImageUrl !== null &&
    !isPlaceResolutionSourcePreviewUrl(previewImageUrl)
  ) {
    fail("$.source.previewImageUrl", "must match the source preview allowlist");
  }
  const title = text(source.title, "$.source.title", 200);
  if (!Array.isArray(source.tags) || source.tags.length > 3)
    fail("$.source.tags", "must contain at most three tags");
  const tags = source.tags.map((tag, index) =>
    text(tag, `$.source.tags[${index}]`, 30),
  );
  if (new Set(tags).size !== tags.length)
    fail("$.source.tags", "contains a duplicate");
  return {
    platform: "INSTAGRAM",
    normalizedUrl,
    resolvedContentType: source.resolvedContentType as
      "POST" | "REEL" | "UNKNOWN",
    previewImageUrl,
    title,
    tags,
  };
}
export const extractionFieldReaders = {
  exact,
  uuid,
  timestamp,
  safeInteger,
  text,
};
