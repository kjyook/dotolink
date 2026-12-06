/** Public contract of POST /api/v1/saved-place-cards/batch. */

export const SAVED_PLACE_CARD_SCHEMA_VERSION = "saved-place-card-batch.v1";
export const SAVED_PLACE_CARD_PROOF_MAX_BYTES = 135_168;
export const SAVED_PLACE_CARD_REQUEST_MAX_BYTES = 139_264;
export const SAVED_PLACE_CARD_MAX_ITEMS = 10;
export const SAVED_PLACE_CARD_MAX_REVISION = 9_007_199_254_740_991;

export const SAVED_PLACE_CARD_OUTCOMES = [
  "CREATED",
  "SOURCE_ATTACHED",
  "ALREADY_SAVED",
] as const;
export type SavedPlaceCardBatchOutcome =
  (typeof SAVED_PLACE_CARD_OUTCOMES)[number];

export const SAVED_PLACE_CARD_PROBLEM_CODES = [
  "SAVED_PLACE_CARD_REQUEST_INVALID",
  "SAVED_PLACE_CARD_REQUEST_TOO_LARGE",
  "SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE",
  "SAVED_PLACE_CARD_PROOF_INVALID",
  "SAVED_PLACE_CARD_DUPLICATE_PROVIDER_SELECTION",
  "SAVED_PLACE_CARD_IDEMPOTENCY_CONFLICT",
  "SAVED_PLACE_CARD_DRAFT_CONFLICT",
  "SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE",
  "SAVED_PLACE_CARD_RATE_LIMITED",
  "SAVED_PLACE_CARD_UNAVAILABLE",
  "SAVED_PLACE_CARD_INTERNAL_RETRYABLE",
] as const;
export type SavedPlaceCardProblemCode =
  (typeof SAVED_PLACE_CARD_PROBLEM_CODES)[number];

export const SAVED_PLACE_CARD_PROBLEM_STATUS: Readonly<
  Record<SavedPlaceCardProblemCode, number>
> = {
  SAVED_PLACE_CARD_REQUEST_INVALID: 400,
  SAVED_PLACE_CARD_REQUEST_TOO_LARGE: 413,
  SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE: 415,
  SAVED_PLACE_CARD_PROOF_INVALID: 422,
  SAVED_PLACE_CARD_DUPLICATE_PROVIDER_SELECTION: 422,
  SAVED_PLACE_CARD_IDEMPOTENCY_CONFLICT: 409,
  SAVED_PLACE_CARD_DRAFT_CONFLICT: 409,
  SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE: 409,
  SAVED_PLACE_CARD_RATE_LIMITED: 429,
  SAVED_PLACE_CARD_UNAVAILABLE: 503,
  SAVED_PLACE_CARD_INTERNAL_RETRYABLE: 503,
};

export const SAVED_PLACE_CARD_PROBLEM_RETRYABLE: Readonly<
  Record<SavedPlaceCardProblemCode, boolean>
> = {
  SAVED_PLACE_CARD_REQUEST_INVALID: false,
  SAVED_PLACE_CARD_REQUEST_TOO_LARGE: false,
  SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE: false,
  SAVED_PLACE_CARD_PROOF_INVALID: false,
  SAVED_PLACE_CARD_DUPLICATE_PROVIDER_SELECTION: false,
  SAVED_PLACE_CARD_IDEMPOTENCY_CONFLICT: false,
  SAVED_PLACE_CARD_DRAFT_CONFLICT: false,
  SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE: false,
  SAVED_PLACE_CARD_RATE_LIMITED: true,
  SAVED_PLACE_CARD_UNAVAILABLE: true,
  SAVED_PLACE_CARD_INTERNAL_RETRYABLE: true,
};

export const SAVED_PLACE_CARD_PROBLEM_TYPE =
  "https://pinpop.example/problems/saved-place-card";
export const SAVED_PLACE_CARD_PROBLEM_TITLE =
  "Saved place card request failed";

export interface SavedPlaceCardBatchRequest {
  readonly saveProof: string;
  readonly selectedCandidateIds: readonly string[];
  readonly idempotencyKey: string;
}

export interface SavedPlaceCardBatchItem {
  readonly selectionIndex: number;
  readonly cardId: string;
  readonly outcome: SavedPlaceCardBatchOutcome;
  readonly revision: number;
}

export interface SavedPlaceCardBatchResponse {
  readonly schemaVersion: typeof SAVED_PLACE_CARD_SCHEMA_VERSION;
  readonly items: readonly SavedPlaceCardBatchItem[];
}

export interface SavedPlaceCardProblem {
  readonly type: typeof SAVED_PLACE_CARD_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_CARD_PROBLEM_TITLE | "Saved place information changed";
  readonly status: number;
  readonly code: SavedPlaceCardProblemCode;
  readonly retryable: boolean;
}

export function savedPlaceCardProblemTitle(code: SavedPlaceCardProblemCode): SavedPlaceCardProblem["title"] {
  return code === "SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE" ? "Saved place information changed" : SAVED_PLACE_CARD_PROBLEM_TITLE;
}
