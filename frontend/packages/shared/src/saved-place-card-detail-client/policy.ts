import {
  validateSavedPlaceCardDetailCardId,
  type SavedPlaceCardDetailV2Input,
  type AnySavedPlaceCardDetailInput,
  type AnySavedPlaceCardDetailResponse,
  type SavedPlaceCardDetailV2RequestFailure,
  type SavedPlaceCardDetailV2Response,
} from "../saved-place-card-query";

export const SAVED_PLACE_CARD_DETAIL_REQUEST_PATH_PREFIX =
  "/api/v2/saved-place-cards/";
export const SAVED_PLACE_CARD_DETAIL_REQUEST_METHOD = "GET";
export const SAVED_PLACE_CARD_DETAIL_REQUEST_ACCEPT =
  "application/json, application/problem+json";
export const SAVED_PLACE_CARD_DETAIL_REQUEST_CACHE = "no-store";
export const SAVED_PLACE_CARD_DETAIL_REQUEST_REDIRECT = "error";
export const SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS = 8_000;
export const SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES = 256 * 1_024;
export const SAVED_PLACE_CARD_DETAIL_V3_SUCCESS_BODY_MAX_BYTES = 1_048_576;
export const SAVED_PLACE_CARD_DETAIL_V4_SUCCESS_BODY_MAX_BYTES = 2_097_152;
export const SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES = 8 * 1_024;
export const SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS = 2_000;
export const SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES = 6;
export const SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS = 12_000;
export const SAVED_PLACE_CARD_DETAIL_SHIMMER_CYCLE_MS = 1_200;

export const SAVED_PLACE_CARD_DETAIL_ACTIVITY_POLICY = Object.freeze({
  shimmerCycleMs: SAVED_PLACE_CARD_DETAIL_SHIMMER_CYCLE_MS,
  shimmerWhiteCircleBacking: false,
  reduceMotionReplacement: "STATIC_HIGHLIGHT" as const,
});

export const SAVED_PLACE_CARD_DETAIL_REQUEST_POLICY = Object.freeze({
  method: SAVED_PLACE_CARD_DETAIL_REQUEST_METHOD,
  body: null,
  cache: SAVED_PLACE_CARD_DETAIL_REQUEST_CACHE,
  redirect: SAVED_PLACE_CARD_DETAIL_REQUEST_REDIRECT,
  accept: SAVED_PLACE_CARD_DETAIL_REQUEST_ACCEPT,
  deadlineMs: SAVED_PLACE_CARD_DETAIL_REQUEST_DEADLINE_MS,
  successBodyMaxBytes: SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES,
  problemBodyMaxBytes: SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES,
  pollIntervalMs: SAVED_PLACE_CARD_DETAIL_POLL_INTERVAL_MS,
  maximumLogicalDispatches:
    SAVED_PLACE_CARD_DETAIL_MAX_LOGICAL_DISPATCHES,
  pollCeilingMs: SAVED_PLACE_CARD_DETAIL_POLL_CEILING_MS,
});

export const SAVED_PLACE_CARD_DETAIL_BUSINESS_HOURS_PANEL_ID =
  "saved-place-detail-business-hours-panel";
export const SAVED_PLACE_CARD_DETAIL_REPRESENTATIVE_MENU_PANEL_ID =
  "saved-place-detail-representative-menu-panel";

export const buildSavedPlaceCardDetailRequestPath = (value: unknown): string =>
  `${SAVED_PLACE_CARD_DETAIL_REQUEST_PATH_PREFIX}${validateSavedPlaceCardDetailCardId(value)}`;

export interface SavedPlaceCardDetailResponseHeadInput {
  readonly version?: 2 | 3;
  readonly projection?: "map-first-v1" | "map-first-v2";
  readonly status: number;
  readonly redirected: boolean;
  readonly responseUrl: string;
  readonly expectedResolvedUrl: string;
  readonly contentType: string | null;
  readonly contentLength: string | null;
}

export type SavedPlaceCardDetailResponseHeadAdmission =
  | Readonly<{
      kind: "SUCCESS";
      bodyLimitBytes: typeof SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES | typeof SAVED_PLACE_CARD_DETAIL_V3_SUCCESS_BODY_MAX_BYTES | typeof SAVED_PLACE_CARD_DETAIL_V4_SUCCESS_BODY_MAX_BYTES;
    }>
  | Readonly<{
      kind: "PROBLEM";
      bodyLimitBytes: typeof SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES;
    }>
  | Readonly<{
      kind: "INVALID_RESPONSE";
      failure: Readonly<{ kind: "INVALID_RESPONSE"; retryable: false }>;
    }>;

const INVALID_RESPONSE = Object.freeze({
  kind: "INVALID_RESPONSE" as const,
  retryable: false as const,
});

const invalidHead = (): SavedPlaceCardDetailResponseHeadAdmission =>
  Object.freeze({ kind: "INVALID_RESPONSE", failure: INVALID_RESPONSE });

const parseMediaType = (value: string | null): string | null => {
  if (value === null || /[\u0000-\u001f\u007f,]/u.test(value)) return null;
  const parts = value.split(";").map((part) => part.trim());
  if (parts.length === 1) return parts[0]?.toLowerCase() || null;
  if (
    parts.length === 2 &&
    /^charset=(?:utf-8|"utf-8")$/i.test(parts[1] ?? "")
  ) {
    return parts[0]?.toLowerCase() || null;
  }
  return null;
};

const admittedContentLength = (
  value: string | null,
  maximum: number,
): boolean => {
  if (value === null) return true;
  if (!/^[0-9]+$/u.test(value)) return false;
  const declared = Number(value);
  return Number.isFinite(declared) && declared <= maximum;
};

export function admitSavedPlaceCardDetailResponseHead(
  input: SavedPlaceCardDetailResponseHeadInput,
): SavedPlaceCardDetailResponseHeadAdmission {
  if (
    input.redirected ||
    (input.responseUrl !== "" &&
      input.responseUrl !== input.expectedResolvedUrl)
  ) {
    return invalidHead();
  }

  const successCap = input.projection === "map-first-v1" || input.projection === "map-first-v2" ? SAVED_PLACE_CARD_DETAIL_V4_SUCCESS_BODY_MAX_BYTES
    : input.version === 3 ? SAVED_PLACE_CARD_DETAIL_V3_SUCCESS_BODY_MAX_BYTES : SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES;
  const mediaType = parseMediaType(input.contentType);
  if (input.status === 200) {
    if (
      mediaType !== "application/json" ||
      !admittedContentLength(
        input.contentLength,
        successCap,
      )
    ) {
      return invalidHead();
    }
    return Object.freeze({
      kind: "SUCCESS",
      bodyLimitBytes: successCap,
    });
  }

  if (
    !Number.isInteger(input.status) ||
    input.status < 400 ||
    input.status > 599 ||
    mediaType !== "application/problem+json" ||
    !admittedContentLength(
      input.contentLength,
      SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES,
    )
  ) {
    return invalidHead();
  }
  return Object.freeze({
    kind: "PROBLEM",
    bodyLimitBytes: SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES,
  });
}

export type SavedPlaceCardDetailBodyReadOutcome =
  | "NETWORK"
  | "DEADLINE"
  | "BODY_INTERRUPTED"
  | "DECLARED_OR_STREAMED_OVERSIZE"
  | "MALFORMED_JSON_OR_CONTRACT"
  | "LIFECYCLE_ABORT";

export type SavedPlaceCardDetailStreamAdmission =
  | Readonly<{ kind: "ACCEPTED"; receivedBytes: number }>
  | Readonly<{
      kind: "INVALID_RESPONSE";
      failure: Readonly<{ kind: "INVALID_RESPONSE"; retryable: false }>;
    }>;

export function admitSavedPlaceCardDetailStreamChunk(input: {
  readonly receivedBytesBefore: number;
  readonly nextChunkBytes: number;
  readonly bodyLimitBytes:
    | typeof SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES
    | typeof SAVED_PLACE_CARD_DETAIL_V3_SUCCESS_BODY_MAX_BYTES
    | typeof SAVED_PLACE_CARD_DETAIL_V4_SUCCESS_BODY_MAX_BYTES
    | typeof SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES;
}): SavedPlaceCardDetailStreamAdmission {
  if (
    !Number.isSafeInteger(input.receivedBytesBefore) ||
    input.receivedBytesBefore < 0 ||
    !Number.isSafeInteger(input.nextChunkBytes) ||
    input.nextChunkBytes < 0 ||
    (input.bodyLimitBytes !== SAVED_PLACE_CARD_DETAIL_SUCCESS_BODY_MAX_BYTES &&
      input.bodyLimitBytes !== SAVED_PLACE_CARD_DETAIL_V3_SUCCESS_BODY_MAX_BYTES &&
      input.bodyLimitBytes !== SAVED_PLACE_CARD_DETAIL_V4_SUCCESS_BODY_MAX_BYTES &&
      input.bodyLimitBytes !== SAVED_PLACE_CARD_DETAIL_PROBLEM_BODY_MAX_BYTES)
  ) {
    return Object.freeze({ kind: "INVALID_RESPONSE", failure: INVALID_RESPONSE });
  }
  const receivedBytes = input.receivedBytesBefore + input.nextChunkBytes;
  if (
    !Number.isSafeInteger(receivedBytes) ||
    receivedBytes > input.bodyLimitBytes
  ) {
    return Object.freeze({ kind: "INVALID_RESPONSE", failure: INVALID_RESPONSE });
  }
  return Object.freeze({ kind: "ACCEPTED", receivedBytes });
}

export function classifySavedPlaceCardDetailBodyReadFailure(
  outcome: SavedPlaceCardDetailBodyReadOutcome,
): SavedPlaceCardDetailV2RequestFailure | null {
  if (outcome === "LIFECYCLE_ABORT") return null;
  if (
    outcome === "NETWORK" ||
    outcome === "DEADLINE" ||
    outcome === "BODY_INTERRUPTED"
  ) {
    return Object.freeze({ kind: "TRANSPORT", retryable: true });
  }
  return INVALID_RESPONSE;
}

export function admitSavedPlaceCardDetailResponseIdentity(response: SavedPlaceCardDetailV2Response, requestedCanonicalCardId: string): SavedPlaceCardDetailV2Input;
export function admitSavedPlaceCardDetailResponseIdentity(response: AnySavedPlaceCardDetailResponse, requestedCanonicalCardId: string): AnySavedPlaceCardDetailInput;
export function admitSavedPlaceCardDetailResponseIdentity(
  response: AnySavedPlaceCardDetailResponse,
  requestedCanonicalCardId: string,
): AnySavedPlaceCardDetailInput {
  const canonicalCardId = validateSavedPlaceCardDetailCardId(
    requestedCanonicalCardId,
  );
  if ((response.schemaVersion === "pinpop-saved-place-card-detail.v3" ? response.detail.card.id : response.card.id) !== canonicalCardId) {
    return Object.freeze({
      kind: "DETAIL_REQUEST_FAILURE",
      failure: INVALID_RESPONSE,
    });
  }
  return Object.freeze({ kind: "DETAIL_RESPONSE", response });
}

export const isSavedPlaceCardDetailRetryableFailure = (
  failure: SavedPlaceCardDetailV2RequestFailure,
): boolean => failure.retryable;
