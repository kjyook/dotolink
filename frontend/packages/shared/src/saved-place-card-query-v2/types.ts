import type { SavedPlaceCardListItem } from "../saved-place-card-query";

export const SAVED_PLACE_CARD_LIBRARY_LIST_V2_SCHEMA_VERSION =
  "pinpop-saved-place-card-list.v2";
export const SAVED_PLACE_CARD_LIBRARY_TIME_ZONE = "Asia/Seoul";
export const SAVED_PLACE_CARD_LIBRARY_SEARCH_NORMALIZATION_POLICY =
  "saved-place-library-search-normalization.v1";
export const SAVED_PLACE_CARD_LIBRARY_CATEGORY_POLICY =
  "saved-place-library-category.v1";
export const SAVED_PLACE_CARD_LIBRARY_EXECUTION_POLICY =
  "saved-place-visit-execution-state.v1";
export const SAVED_PLACE_CARD_LIBRARY_QUERY_DEFAULT_LIMIT = 20;
export const SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_LIMIT = 50;
export const SAVED_PLACE_CARD_LIBRARY_QUERY_MAX_BYTES = 2_048;
export const SAVED_PLACE_CARD_LIBRARY_CURSOR_MAX_BYTES = 512;
export const SAVED_PLACE_CARD_LIBRARY_SUCCESS_MAX_BYTES = 4_194_304;
export const SAVED_PLACE_CARD_LIBRARY_PROBLEM_MAX_BYTES = 4_096;
export const SAVED_PLACE_CARD_LIBRARY_PROBLEM_TYPE =
  "https://pinpop.example/problems/saved-place-card-query";
export const SAVED_PLACE_CARD_LIBRARY_PROBLEM_TITLE =
  "Saved place card query failed";

export const SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES = [
  "ALL",
  "CAFE",
  "FOOD",
  "EXHIBITION",
  "POPUP",
] as const;
export type SavedPlaceCardLibraryQueryCategory =
  (typeof SAVED_PLACE_CARD_LIBRARY_QUERY_CATEGORIES)[number];

export const SAVED_PLACE_CARD_LIBRARY_CATEGORIES = [
  "CAFE",
  "FOOD",
  "EXHIBITION",
  "POPUP",
  "OTHER",
] as const;
export type SavedPlaceCardLibraryCategory =
  (typeof SAVED_PLACE_CARD_LIBRARY_CATEGORIES)[number];

export const SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS = [
  "ALL",
  "PENDING",
  "THIS_WEEK",
  "VISITED",
] as const;
export type SavedPlaceCardLibraryExecutionFilter =
  (typeof SAVED_PLACE_CARD_LIBRARY_EXECUTION_FILTERS)[number];

export const SAVED_PLACE_CARD_LIBRARY_EXECUTION_STATUSES = [
  "PENDING",
  "THIS_WEEK",
  "VISITED",
] as const;
export type SavedPlaceCardLibraryExecutionStatus =
  (typeof SAVED_PLACE_CARD_LIBRARY_EXECUTION_STATUSES)[number];

export type SavedPlaceCardLibraryDisplayKeywords =
  | readonly []
  | readonly [string]
  | readonly [string, string]
  | readonly [string, string, string];

export interface SavedPlaceCardLibraryQueryV2Input {
  readonly includeUserConfirmed?: true;
  readonly includeMapSaved?: true;
  readonly q?: string | null;
  readonly category?: SavedPlaceCardLibraryQueryCategory | null;
  readonly execution?: SavedPlaceCardLibraryExecutionFilter | null;
  readonly cursor?: string | null;
  readonly limit?: number | null;
}

export interface SavedPlaceCardLibraryListV2Item
  extends SavedPlaceCardListItem {
  readonly libraryCategory: SavedPlaceCardLibraryCategory;
  readonly displayCategoryLabel: string;
  readonly displayKeywords: SavedPlaceCardLibraryDisplayKeywords;
  readonly executionStatus: SavedPlaceCardLibraryExecutionStatus;
  readonly visitCount: number;
  readonly lastVisitedAt: string | null;
  readonly nextPlannedForDate: string | null;
}

export interface SavedPlaceCardLibraryListV2Response {
  readonly schemaVersion: typeof SAVED_PLACE_CARD_LIBRARY_LIST_V2_SCHEMA_VERSION | "pinpop-saved-place-card-list.v3" | "pinpop-saved-place-card-list.v4";
  readonly query: Readonly<{
    category: SavedPlaceCardLibraryQueryCategory;
    execution: SavedPlaceCardLibraryExecutionFilter;
    timeZone: typeof SAVED_PLACE_CARD_LIBRARY_TIME_ZONE;
    weekStart: string;
    weekEndExclusive: string;
  }>;
  readonly counts: Readonly<{
    total: number;
    pending: number;
    thisWeek: number;
    visited: number;
  }>;
  readonly items: readonly SavedPlaceCardLibraryListV2Item[];
  readonly page: Readonly<{
    limit: number;
    nextCursor: string | null;
  }>;
}

export const SAVED_PLACE_CARD_LIBRARY_PROBLEM_CODES = [
  "PLACE_CARD_QUERY_INVALID",
  "PLACE_CARD_CURSOR_INVALID",
  "PLACE_CARD_TEMPORARILY_UNAVAILABLE",
  "PLACE_CARD_INTERNAL_ERROR",
] as const;
export type SavedPlaceCardLibraryProblemCode =
  (typeof SAVED_PLACE_CARD_LIBRARY_PROBLEM_CODES)[number];

export const SAVED_PLACE_CARD_LIBRARY_PROBLEM_STATUS: Readonly<
  Record<SavedPlaceCardLibraryProblemCode, 400 | 500 | 503>
> = {
  PLACE_CARD_QUERY_INVALID: 400,
  PLACE_CARD_CURSOR_INVALID: 400,
  PLACE_CARD_TEMPORARILY_UNAVAILABLE: 503,
  PLACE_CARD_INTERNAL_ERROR: 500,
};

export const SAVED_PLACE_CARD_LIBRARY_PROBLEM_RETRYABLE: Readonly<
  Record<SavedPlaceCardLibraryProblemCode, boolean>
> = {
  PLACE_CARD_QUERY_INVALID: false,
  PLACE_CARD_CURSOR_INVALID: false,
  PLACE_CARD_TEMPORARILY_UNAVAILABLE: true,
  PLACE_CARD_INTERNAL_ERROR: false,
};

export interface SavedPlaceCardLibraryProblem {
  readonly type: typeof SAVED_PLACE_CARD_LIBRARY_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_CARD_LIBRARY_PROBLEM_TITLE;
  readonly status: 400 | 500 | 503;
  readonly code: SavedPlaceCardLibraryProblemCode;
  readonly retryable: boolean;
}
