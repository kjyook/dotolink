import type { SavedPlaceCardListItem } from "../saved-place-card-query";

export const SAVED_PLACE_LIBRARY_ENDPOINT = "/api/v2/saved-place-library";
export const SAVED_PLACE_LIBRARY_SCHEMA = "pinpop-saved-place-library.v1";
export const SAVED_PLACE_LIBRARY_KEYWORDS_SCHEMA =
  "pinpop-saved-place-library-keywords.v1";
export const SAVED_PLACE_LIBRARY_FAVORITE_SCHEMA =
  "pinpop-saved-place-library-favorite.v1";
export const SAVED_PLACE_LIBRARY_REMOVAL_SCHEMA =
  "pinpop-saved-place-library-removal.v1";
export const SAVED_PLACE_LIBRARY_PROBLEM_TYPE =
  "https://pinpop.example/problems/saved-place-library";
export const SAVED_PLACE_LIBRARY_PROBLEM_TITLE =
  "Saved place library request failed";
export const SAVED_PLACE_LIBRARY_LIST_CAP = 4_194_304;
export const SAVED_PLACE_LIBRARY_KEYWORDS_CAP = 32_768;
export const SAVED_PLACE_LIBRARY_SMALL_CAP = 4_096;

export const SAVED_PLACE_LIBRARY_QUERY_CATEGORIES = [
  "ALL",
  "CAFE",
  "FOOD",
  "EXHIBITION",
  "POPUP",
] as const;
export type SavedPlaceLibraryQueryCategory =
  (typeof SAVED_PLACE_LIBRARY_QUERY_CATEGORIES)[number];
export type SavedPlaceLibraryCategory =
  Exclude<SavedPlaceLibraryQueryCategory, "ALL"> | "OTHER";
export const SAVED_PLACE_LIBRARY_EXECUTIONS = [
  "ALL",
  "PENDING",
  "THIS_WEEK",
  "VISITED",
] as const;
export type SavedPlaceLibraryExecution =
  (typeof SAVED_PLACE_LIBRARY_EXECUTIONS)[number];
export type SavedPlaceLibraryExecutionStatus = Exclude<
  SavedPlaceLibraryExecution,
  "ALL"
>;
export type SavedPlaceLibrarySort = "RECENT" | "NAME";

export const SAVED_PLACE_LIBRARY_FILTERS_HEADER = "X-PinPop-Library-Filters";
export const SAVED_PLACE_LIBRARY_VENUE_VERSION = "venue-v1";
export type SavedPlaceLibraryVenueFilter = "HOTEL" | "LEISURE";
export function isSavedPlaceLibraryVenueFilter(value: unknown): value is SavedPlaceLibraryVenueFilter {
  return value === "HOTEL" || value === "LEISURE";
}
export type SavedPlaceLibraryArchiveQueryInput = Omit<SavedPlaceLibraryQueryInput, "category"> & Readonly<{
  category?: SavedPlaceLibraryQueryCategory | SavedPlaceLibraryVenueFilter | null;
}>;

export interface SavedPlaceLibraryQueryInput {
  readonly includeUserConfirmed?: true;
  readonly includeMapSaved?: true;
  readonly q?: string | null;
  readonly category?: SavedPlaceLibraryQueryCategory | null;
  readonly favoriteOnly?: boolean | null;
  readonly execution?: SavedPlaceLibraryExecution | null;
  readonly sort?: SavedPlaceLibrarySort | null;
  readonly cursor?: string | null;
  readonly limit?: number | null;
}

export interface SavedPlaceLibraryItem extends SavedPlaceCardListItem {
  readonly libraryCategory: SavedPlaceLibraryCategory;
  readonly displayCategoryLabel: string;
  readonly displayKeywords: readonly string[];
  readonly executionStatus: SavedPlaceLibraryExecutionStatus;
  readonly visitCount: number;
  readonly lastVisitedAt: string | null;
  readonly nextPlannedForDate: string | null;
  readonly favorite: boolean;
  readonly keywordCount: number;
  readonly hasAdditionalKeywords: boolean;
  readonly revision: number;
}

export interface SavedPlaceLibraryResponse {
  readonly schemaVersion: typeof SAVED_PLACE_LIBRARY_SCHEMA | "pinpop-saved-place-library.v2" | "pinpop-saved-place-library.v3";
  readonly query: Readonly<{
    category: SavedPlaceLibraryQueryCategory;
    favoriteOnly: boolean;
    execution: SavedPlaceLibraryExecution;
    sort: SavedPlaceLibrarySort;
    timeZone: "Asia/Seoul";
    weekStart: string;
    weekEndExclusive: string;
  }>;
  readonly library: Readonly<{ activeTotal: number }>;
  readonly counts: Readonly<{
    total: number;
    pending: number;
    thisWeek: number;
    visited: number;
  }>;
  readonly items: readonly SavedPlaceLibraryItem[];
  readonly page: Readonly<{ limit: number; nextCursor: string | null }>;
}

export interface SavedPlaceLibraryKeywordsResponse {
  readonly schemaVersion: typeof SAVED_PLACE_LIBRARY_KEYWORDS_SCHEMA;
  readonly cardId: string;
  readonly totalCount: number;
  readonly keywords: readonly string[];
}

export interface SavedPlaceLibraryFavoriteResponse {
  readonly schemaVersion: typeof SAVED_PLACE_LIBRARY_FAVORITE_SCHEMA;
  readonly cardId: string;
  readonly favorite: boolean;
  readonly revision: number;
}

export interface SavedPlaceLibraryRemovalResponse {
  readonly schemaVersion: typeof SAVED_PLACE_LIBRARY_REMOVAL_SCHEMA;
  readonly cardId: string;
  readonly storageState: "REMOVED";
  readonly revision: number;
}

export const SAVED_PLACE_LIBRARY_PROBLEM_CODES = [
  "SAVED_PLACE_LIBRARY_REQUEST_INVALID",
  "SAVED_PLACE_LIBRARY_REQUEST_TOO_LARGE",
  "SAVED_PLACE_LIBRARY_UNSUPPORTED_MEDIA_TYPE",
  "SAVED_PLACE_LIBRARY_CURSOR_INVALID",
  "SAVED_PLACE_LIBRARY_NOT_FOUND",
  "SAVED_PLACE_LIBRARY_PRECONDITION_REQUIRED",
  "SAVED_PLACE_LIBRARY_REVISION_CONFLICT",
  "SAVED_PLACE_LIBRARY_IDEMPOTENCY_CONFLICT",
  "SAVED_PLACE_LIBRARY_LIMIT_EXHAUSTED",
  "SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE",
  "SAVED_PLACE_LIBRARY_INTERNAL_ERROR",
] as const;
export type SavedPlaceLibraryProblemCode =
  (typeof SAVED_PLACE_LIBRARY_PROBLEM_CODES)[number];

export interface SavedPlaceLibraryProblem {
  readonly type: typeof SAVED_PLACE_LIBRARY_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_LIBRARY_PROBLEM_TITLE;
  readonly status: number;
  readonly code: SavedPlaceLibraryProblemCode;
  readonly retryable: boolean;
}

/** Owner-retained visit total plus the current ACTIVE-card recent history. */
export const SAVED_PLACE_RECENT_VISITS_ENDPOINT =
  `${SAVED_PLACE_LIBRARY_ENDPOINT}/recent-visits`;
export const SAVED_PLACE_RECENT_VISITS_SCHEMA = "pinpop-saved-place-recent-visits.v1";
export const SAVED_PLACE_RECENT_VISITS_CAP = 65_536;
export const SAVED_PLACE_RECENT_VISITS_LIMIT = 10;

export interface SavedPlaceRecentVisit {
  readonly visitId: string;
  readonly cardId: string;
  readonly displayName: string;
  readonly visitedAt: string;
}

export interface SavedPlaceRecentVisitsResponse {
  readonly schemaVersion: typeof SAVED_PLACE_RECENT_VISITS_SCHEMA;
  readonly totalVisitCount: number;
  readonly visits: readonly SavedPlaceRecentVisit[];
}
