export const SAVED_PLACE_CARD_DETAIL_SCHEMA_VERSION =
  "pinpop-saved-place-card-detail.v1";
export const SAVED_PLACE_CARD_LIST_SCHEMA_VERSION =
  "pinpop-saved-place-card-list.v1";
export const SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE =
  "https://pinpop.example/problems/saved-place-card-query";
export const SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE =
  "Saved place card query failed";
export const SAVED_PLACE_CARD_QUERY_DEFAULT_LIMIT = 20;
export const SAVED_PLACE_CARD_QUERY_MAX_LIMIT = 50;
export const SAVED_PLACE_CARD_QUERY_CURSOR_MAX_BYTES = 512;
export const SAVED_PLACE_CARD_QUERY_MAX_REVISION = 9_007_199_254_740_991;

export const SAVED_PLACE_CARD_REGION_CODES = [
  "SEOUL", "BUSAN", "DAEGU", "INCHEON", "GWANGJU", "DAEJEON", "ULSAN",
  "SEJONG", "GYEONGGI", "GANGWON", "CHUNGBUK", "CHUNGNAM", "JEONBUK",
  "JEONNAM", "GYEONGBUK", "GYEONGNAM", "JEJU",
] as const;
export type SavedPlaceCardRegionCode =
  (typeof SAVED_PLACE_CARD_REGION_CODES)[number];

export type SavedPlaceCardRegion =
  | Readonly<{ status: "AVAILABLE"; code: SavedPlaceCardRegionCode; label: string; reason: null }>
  | Readonly<{ status: "NOT_AVAILABLE"; code: null; label: null; reason: "ADDRESS_REGION_CONFLICT" | "ADDRESS_REGION_UNRECOGNIZED" }>;

export interface SavedPlaceCardQueryPreview {
  readonly url: string;
  readonly observedAt: string;
  readonly retentionClass: "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1";
}

export interface SavedPlaceCardQuerySource {
  readonly id: string;
  readonly platform: "INSTAGRAM" | "KAKAO_MAP";
  readonly resolvedContentType: "POST" | "REEL" | "UNKNOWN" | "PLACE";
  readonly openUrl: string;
  readonly preview: SavedPlaceCardQueryPreview | null;
  readonly linkedAt: string;
  readonly isRepresentative: boolean;
}

export interface SavedPlaceCardDetailResponse {
  readonly schemaVersion: typeof SAVED_PLACE_CARD_DETAIL_SCHEMA_VERSION;
  readonly card: Readonly<{
    id: string;
    relationship: "OWNED";
    storageState: "ACTIVE";
    savedAt: string;
    lastSavedAt: string;
    updatedAt: string;
    revision: number;
  }>;
  readonly presentation: Readonly<{
    displayTitle: string;
    shortDescription: null;
    sourcePlatform: "INSTAGRAM" | "KAKAO_MAP";
    categoryLabel: string | null;
    region: SavedPlaceCardRegion;
    thumbnail: Readonly<{ kind: "SOURCE_PREVIEW"; url: string; clickUrl: string }> | null;
  }>;
  readonly representativeSource: SavedPlaceCardQuerySource;
  readonly sources: Readonly<{ items: readonly SavedPlaceCardQuerySource[]; truncated: boolean }>;
  readonly place: Readonly<{
    provider: "KAKAO";
    name: string;
    category: Readonly<{ name: string | null; groupCode: string | null; groupName: string | null }>;
    phone: string | null;
    address: Readonly<{ lot: string | null; road: string | null }>;
    location: Readonly<{ longitude: string; latitude: string }>;
    externalUrl: string;
    provenance: Readonly<{
      observedAt: string;
      snapshotRevision: 1;
      freshness: Readonly<{ status: "NOT_AVAILABLE"; reason: "NOT_STORED" }>;
    }>;
  }>;
  readonly contentAvailability: Readonly<{
    originalDescription: "NOT_RETAINED";
    caption: "NOT_RETAINED";
    businessHours: "NOT_RETAINED";
    priceRange: "NOT_COLLECTED";
    eventDeadline: "NOT_COLLECTED";
  }>;
  readonly facts: SavedPlaceCardUnavailable;
  readonly summary: SavedPlaceCardUnavailable;
  readonly capabilities: SavedPlaceCardUnavailable;
}

export interface SavedPlaceCardUnavailable {
  readonly status: "NOT_AVAILABLE";
  readonly reason: "NOT_STORED";
}

export interface SavedPlaceCardListItem {
  readonly cardId: string;
  readonly displayName: string;
  readonly region: SavedPlaceCardRegion;
  readonly address: Readonly<{ kind?: "KAKAO"; displayLabel: string | null; road: string | null; lot: string | null }> | Readonly<{ kind: "USER_CONFIRMED"; displayLabel: string; road?: never; lot?: never }>;
  readonly category: Readonly<{ displayLabel: string | null; name: string | null; groupCode: string | null; groupName: string | null }>;
  readonly lastSavedAt: string;
  readonly thumbnail: Readonly<{ kind: "SOURCE_PREVIEW"; url: string }> | null;
}

export interface SavedPlaceCardListResponse {
  readonly schemaVersion: typeof SAVED_PLACE_CARD_LIST_SCHEMA_VERSION;
  readonly items: readonly SavedPlaceCardListItem[];
  readonly page: Readonly<{ limit: number; nextCursor: string | null }>;
}

export const SAVED_PLACE_CARD_QUERY_PROBLEM_CODES = [
  "PLACE_CARD_QUERY_INVALID",
  "PLACE_CARD_CURSOR_INVALID",
  "PLACE_CARD_NOT_FOUND",
  "PLACE_CARD_TEMPORARILY_UNAVAILABLE",
  "PLACE_CARD_INTERNAL_ERROR",
] as const;
export type SavedPlaceCardQueryProblemCode =
  (typeof SAVED_PLACE_CARD_QUERY_PROBLEM_CODES)[number];

export const SAVED_PLACE_CARD_QUERY_PROBLEM_STATUS: Readonly<Record<SavedPlaceCardQueryProblemCode, number>> = {
  PLACE_CARD_QUERY_INVALID: 400,
  PLACE_CARD_CURSOR_INVALID: 400,
  PLACE_CARD_NOT_FOUND: 404,
  PLACE_CARD_TEMPORARILY_UNAVAILABLE: 503,
  PLACE_CARD_INTERNAL_ERROR: 500,
};

export const SAVED_PLACE_CARD_QUERY_PROBLEM_RETRYABLE: Readonly<Record<SavedPlaceCardQueryProblemCode, boolean>> = {
  PLACE_CARD_QUERY_INVALID: false,
  PLACE_CARD_CURSOR_INVALID: false,
  PLACE_CARD_NOT_FOUND: false,
  PLACE_CARD_TEMPORARILY_UNAVAILABLE: true,
  PLACE_CARD_INTERNAL_ERROR: false,
};

export interface SavedPlaceCardQueryProblem {
  readonly type: typeof SAVED_PLACE_CARD_QUERY_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_CARD_QUERY_PROBLEM_TITLE;
  readonly status: number;
  readonly code: SavedPlaceCardQueryProblemCode;
  readonly retryable: boolean;
}

export interface SavedPlaceCardListQueryInput {
  readonly categoryGroupCode?: string;
  readonly regionCode?: SavedPlaceCardRegionCode;
  readonly cursor?: string;
  readonly limit?: number;
}

export interface ValidatedSavedPlaceCardListQuery {
  readonly categoryGroupCode: string | null;
  readonly regionCode: SavedPlaceCardRegionCode | null;
  readonly cursor: string | null;
  readonly limit: number;
}
