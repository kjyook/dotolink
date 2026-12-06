export const SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION =
  "pinpop-saved-place-map-preview.v1";
export const SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION =
  "pinpop-saved-place-map-preview.v2";
export const SAVED_PLACE_MAP_PREVIEW_ENDPOINT =
  "/api/v2/saved-place-map-pins";
export const SAVED_PLACE_MAP_PREVIEW_METHOD = "GET";
export const SAVED_PLACE_MAP_PREVIEW_ACCEPT =
  "application/json, application/problem+json";
export const SAVED_PLACE_MAP_PREVIEW_REQUEST_CACHE = "no-store";
export const SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS = 8_000;
export const SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT = 100;
export const SAVED_PLACE_MAP_PREVIEW_CURSOR_MAX_BYTES = 512;
export const SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE =
  "https://pinpop.example/problems/saved-place-map-preview";
export const SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE =
  "Saved place map preview failed";

export const SAVED_PLACE_MAP_PREVIEW_LIBRARY_CATEGORIES = [
  "POPUP",
  "EXHIBITION",
  "CAFE",
  "FOOD",
  "OTHER",
] as const;
export type SavedPlaceMapPreviewLibraryCategory =
  (typeof SAVED_PLACE_MAP_PREVIEW_LIBRARY_CATEGORIES)[number];

export type SavedPlaceMapPreviewDisplayKeywords =
  | readonly []
  | readonly [string]
  | readonly [string, string]
  | readonly [string, string, string];

export interface SavedPlaceMapPreviewItem {
  readonly cardId: string;
  readonly displayName: string;
  readonly longitude: string;
  readonly latitude: string;
  readonly libraryCategory: SavedPlaceMapPreviewLibraryCategory;
  readonly displayCategoryLabel: string;
  readonly displayKeywords: SavedPlaceMapPreviewDisplayKeywords;
}

export interface SavedPlaceMapPreviewResponse {
  readonly schemaVersion: typeof SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION;
  readonly items: readonly SavedPlaceMapPreviewItem[];
  readonly page: Readonly<{
    limit: typeof SAVED_PLACE_MAP_PREVIEW_PAGE_LIMIT;
    nextCursor: string | null;
  }>;
}

export interface SavedPlaceMapPreviewV2Item extends SavedPlaceMapPreviewItem {
  readonly displayAddress: string | null;
}

export interface SavedPlaceMapPreviewV2Response {
  readonly schemaVersion: typeof SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION;
  readonly items: readonly SavedPlaceMapPreviewV2Item[];
  readonly page: SavedPlaceMapPreviewResponse["page"];
}

export const SAVED_PLACE_MAP_PREVIEW_PROBLEM_CODES = [
  "PLACE_CARD_MAP_PREVIEW_QUERY_INVALID",
  "PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID",
  "PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE",
  "PLACE_CARD_MAP_PREVIEW_INTERNAL_ERROR",
] as const;
export type SavedPlaceMapPreviewProblemCode =
  (typeof SAVED_PLACE_MAP_PREVIEW_PROBLEM_CODES)[number];

export const SAVED_PLACE_MAP_PREVIEW_PROBLEM_STATUS: Readonly<
  Record<SavedPlaceMapPreviewProblemCode, 400 | 500 | 503>
> = Object.freeze({
  PLACE_CARD_MAP_PREVIEW_QUERY_INVALID: 400,
  PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID: 400,
  PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE: 503,
  PLACE_CARD_MAP_PREVIEW_INTERNAL_ERROR: 500,
});

export const SAVED_PLACE_MAP_PREVIEW_PROBLEM_RETRYABLE: Readonly<
  Record<SavedPlaceMapPreviewProblemCode, boolean>
> = Object.freeze({
  PLACE_CARD_MAP_PREVIEW_QUERY_INVALID: false,
  PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID: false,
  PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE: true,
  PLACE_CARD_MAP_PREVIEW_INTERNAL_ERROR: false,
});

export interface SavedPlaceMapPreviewProblem {
  readonly type: typeof SAVED_PLACE_MAP_PREVIEW_PROBLEM_TYPE;
  readonly title: typeof SAVED_PLACE_MAP_PREVIEW_PROBLEM_TITLE;
  readonly status: 400 | 500 | 503;
  readonly code: SavedPlaceMapPreviewProblemCode;
  readonly retryable: boolean;
}

export interface SavedPlaceMapPreviewRequest {
  readonly method: typeof SAVED_PLACE_MAP_PREVIEW_METHOD;
  readonly path: string;
  readonly accept: typeof SAVED_PLACE_MAP_PREVIEW_ACCEPT;
  readonly cache: typeof SAVED_PLACE_MAP_PREVIEW_REQUEST_CACHE;
  readonly deadlineMs: typeof SAVED_PLACE_MAP_PREVIEW_REQUEST_DEADLINE_MS;
}

export type SavedPlaceMapPreviewCoordinateDisposition =
  | "MAP_PIN"
  | "ACCESSIBLE_LIST_ONLY";

export interface SavedPlaceMapPreviewText {
  readonly displayName: string;
  readonly libraryCategory: SavedPlaceMapPreviewLibraryCategory;
  readonly displayCategoryLabel: string;
  readonly displayKeywords: SavedPlaceMapPreviewDisplayKeywords;
}

export interface SavedPlaceMapPreviewPointFeature {
  readonly type: "Feature";
  readonly geometry: Readonly<{
    type: "Point";
    coordinates: readonly [number, number];
  }>;
  readonly properties: Readonly<{ cardId: string }>;
}

export interface SavedPlaceMapPreviewFeatureCollection {
  readonly type: "FeatureCollection";
  readonly features: readonly SavedPlaceMapPreviewPointFeature[];
}

export interface SavedPlaceMapPreviewCollection {
  readonly orderedCardIds: readonly string[];
  readonly mapPinCardIds: readonly string[];
  readonly accessibleListOnlyCardIds: readonly string[];
  readonly dispositionByCardId: ReadonlyMap<
    string,
    SavedPlaceMapPreviewCoordinateDisposition
  >;
  readonly previewByCardId: ReadonlyMap<string, SavedPlaceMapPreviewText>;
  readonly geoJson: SavedPlaceMapPreviewFeatureCollection;
}

export interface SavedPlaceMapPreviewV2Text extends SavedPlaceMapPreviewText {
  readonly displayAddress: string | null;
}

export interface SavedPlaceMapPreviewV2Collection extends SavedPlaceMapPreviewCollection {
  readonly previewByCardId: ReadonlyMap<string, SavedPlaceMapPreviewV2Text>;
}

export const SAVED_PLACE_MAP_PREVIEW_PRESENTATION_SLOTS = [
  "NAME",
  "CATEGORY",
  "KEYWORDS",
] as const;
export type SavedPlaceMapPreviewPresentationSlot =
  (typeof SAVED_PLACE_MAP_PREVIEW_PRESENTATION_SLOTS)[number];

export const SAVED_PLACE_MAP_PREVIEW_CATEGORY_MODES = [
  "TEXT",
  "ICON",
  "ICON_AND_TEXT",
] as const;
export type SavedPlaceMapPreviewCategoryMode =
  (typeof SAVED_PLACE_MAP_PREVIEW_CATEGORY_MODES)[number];

export interface SavedPlaceMapPreviewPresentationPolicy {
  readonly slots: readonly SavedPlaceMapPreviewPresentationSlot[];
  readonly categoryMode: SavedPlaceMapPreviewCategoryMode;
}

export interface SavedPlaceMapPreviewCategoryPresentation {
  readonly mode: SavedPlaceMapPreviewCategoryMode;
  readonly showIcon: boolean;
  readonly showText: boolean;
}

export type SavedPlaceMapPreviewKeywordPresentation =
  | Readonly<{
      kind: "VALUES";
      values: SavedPlaceMapPreviewDisplayKeywords;
    }>
  | Readonly<{ kind: "EMPTY" }>;

export const SAVED_PLACE_MAP_PREVIEW_PHASES = [
  "NO_SESSION",
  "LOADING",
  "READY",
  "EMPTY",
  "ERROR",
] as const;
export type SavedPlaceMapPreviewPhase =
  (typeof SAVED_PLACE_MAP_PREVIEW_PHASES)[number];

export type SavedPlaceMapPreviewTraversalCause =
  | "initial-mount"
  | "explicit-refresh"
  | "native-foreground"
  | "error-retry";

export interface SavedPlaceMapPreviewRequestFence {
  readonly principalEpoch: number;
  readonly traversalGeneration: number;
  readonly pageIndex: number;
  readonly cursor: string | null;
}

export interface SavedPlaceMapPreviewDispatch {
  readonly cause: SavedPlaceMapPreviewTraversalCause;
  readonly fence: SavedPlaceMapPreviewRequestFence;
  readonly request: SavedPlaceMapPreviewRequest;
}

export const SAVED_PLACE_MAP_PREVIEW_FAILURE_REASONS = [
  "AUTH",
  "DEADLINE",
  "NETWORK",
  "HTTP",
  "INVALID_RESPONSE",
  "INVARIANT",
] as const;
export type SavedPlaceMapPreviewFailureReason =
  (typeof SAVED_PLACE_MAP_PREVIEW_FAILURE_REASONS)[number];

export interface SavedPlaceMapPreviewSnapshot {
  readonly phase: SavedPlaceMapPreviewPhase;
  readonly principalEpoch: number | null;
  readonly traversalGeneration: number;
  readonly activeRequest: SavedPlaceMapPreviewRequestFence | null;
  readonly collection: SavedPlaceMapPreviewCollection | null;
  readonly failureReason: SavedPlaceMapPreviewFailureReason | null;
  readonly canRetry: boolean;
}

export interface SavedPlaceMapPreviewTransition {
  readonly snapshot: SavedPlaceMapPreviewSnapshot;
  readonly dispatch: SavedPlaceMapPreviewDispatch | null;
  readonly abort: SavedPlaceMapPreviewRequestFence | null;
}

export type SavedPlaceMapPreviewCleanupReason =
  | "logout"
  | "principal-change"
  | "unmount"
  | "native-background";

export interface SavedPlaceMapPreviewController {
  readonly snapshot: () => SavedPlaceMapPreviewSnapshot;
  readonly start: (
    principalEpoch: number,
    cause?: Exclude<SavedPlaceMapPreviewTraversalCause, "error-retry">,
  ) => SavedPlaceMapPreviewTransition;
  readonly retry: (
    principalEpoch: number,
  ) => SavedPlaceMapPreviewTransition;
  readonly completePage: (
    fence: SavedPlaceMapPreviewRequestFence,
    response: SavedPlaceMapPreviewResponse,
    currentPrincipalEpoch: number | null,
  ) => SavedPlaceMapPreviewTransition;
  readonly failPage: (
    fence: SavedPlaceMapPreviewRequestFence,
    reason: SavedPlaceMapPreviewFailureReason,
    currentPrincipalEpoch: number | null,
  ) => SavedPlaceMapPreviewTransition;
  readonly clear: (
    reason: SavedPlaceMapPreviewCleanupReason,
  ) => SavedPlaceMapPreviewTransition;
}

export interface SavedPlaceMapPreviewV2Snapshot extends SavedPlaceMapPreviewSnapshot {
  readonly collection: SavedPlaceMapPreviewV2Collection | null;
}

export interface SavedPlaceMapPreviewV2Transition extends SavedPlaceMapPreviewTransition {
  readonly snapshot: SavedPlaceMapPreviewV2Snapshot;
}

export interface SavedPlaceMapPreviewV2Controller {
  readonly snapshot: () => SavedPlaceMapPreviewV2Snapshot;
  readonly start: (
    ...args: Parameters<SavedPlaceMapPreviewController["start"]>
  ) => SavedPlaceMapPreviewV2Transition;
  readonly retry: (
    ...args: Parameters<SavedPlaceMapPreviewController["retry"]>
  ) => SavedPlaceMapPreviewV2Transition;
  readonly completePage: (
    fence: SavedPlaceMapPreviewRequestFence,
    response: SavedPlaceMapPreviewV2Response,
    currentPrincipalEpoch: number | null,
  ) => SavedPlaceMapPreviewV2Transition;
  readonly failPage: (
    ...args: Parameters<SavedPlaceMapPreviewController["failPage"]>
  ) => SavedPlaceMapPreviewV2Transition;
  readonly clear: (
    ...args: Parameters<SavedPlaceMapPreviewController["clear"]>
  ) => SavedPlaceMapPreviewV2Transition;
}

export interface SavedPlaceMapPreviewDeadlineScheduler {
  readonly now: () => number;
  readonly schedule: (callback: () => void, delayMs: number) => unknown;
  readonly cancel: (handle: unknown) => void;
}

export type SavedPlaceMapPreviewDeadlineResult<T> =
  | Readonly<{ kind: "SUCCESS"; value: T }>
  | Readonly<{ kind: "FAILED" }>
  | Readonly<{ kind: "DEADLINE" }>;
