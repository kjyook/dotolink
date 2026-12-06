import type { AuthChannel, AuthCleanupScope } from "../auth";
import type {
  SavedPlaceCardListItem,
  SavedPlaceCardListResponse,
  SavedPlaceCardQueryProblem,
} from "../saved-place-card-query";

export const SAVED_PLACE_LIBRARY_INITIAL_PHASES = [
  "loading",
  "loaded",
  "empty",
  "retryable-failed",
  "auth-required",
  "terminal-failed",
] as const;
export type SavedPlaceLibraryInitialPhase =
  (typeof SAVED_PLACE_LIBRARY_INITIAL_PHASES)[number];

export const SAVED_PLACE_LIBRARY_APPEND_PHASES = [
  "idle",
  "loading",
  "retryable-failed",
  "refresh-required",
  "terminal-failed",
  "end",
] as const;
export type SavedPlaceLibraryAppendPhase =
  (typeof SAVED_PLACE_LIBRARY_APPEND_PHASES)[number];

export type SavedPlaceLibraryCategoryVariant = "cafe" | "food" | "neutral";

export interface SavedPlaceLibraryCategoryPresentation {
  readonly variant: SavedPlaceLibraryCategoryVariant;
  readonly label: string;
  readonly cardBackgroundToken:
    "categoryCafeSoft" | "categoryFoodSoft" | "surface";
  readonly badgeBackgroundToken:
    "categoryCafeFill" | "categoryFoodFill" | "surface";
  readonly badgeBorderToken: "transparent" | "borderSubtle";
  readonly badgeInkToken:
    "categoryCafeInk" | "categoryFoodInk" | "contentSecondary";
}

export type SavedPlaceLibraryThumbnailPresentation =
  | Readonly<{ kind: "remote"; url: string; decorative: true }>
  | Readonly<{ kind: "fallback"; decorative: true }>;

export interface SavedPlaceLibraryCardPresentation {
  readonly cardId: string;
  readonly title: string;
  readonly address: string;
  readonly category: SavedPlaceLibraryCategoryPresentation;
  readonly thumbnail: SavedPlaceLibraryThumbnailPresentation;
}

export type SavedPlaceLibraryPublicAction =
  | Readonly<{ type: "retry-initial" }>
  | Readonly<{ type: "retry-append" }>
  | Readonly<{ type: "refresh-list" }>
  | Readonly<{ type: "load-next-page" }>
  | Readonly<{ type: "confirm-session" }>
  | Readonly<{ type: "login" }>
  | Readonly<{ type: "show-policy-consent" }>;

export interface SavedPlaceLibraryCopy {
  readonly title: string | null;
  readonly body: string | null;
  readonly actionLabel: string | null;
}

export interface SavedPlaceLibraryInitialState {
  readonly phase: SavedPlaceLibraryInitialPhase;
  readonly copy: SavedPlaceLibraryCopy;
  readonly action: SavedPlaceLibraryPublicAction | null;
  readonly retryNotBeforeEpochMs: number | null;
}

export interface SavedPlaceLibraryAppendState {
  readonly phase: SavedPlaceLibraryAppendPhase;
  readonly copy: SavedPlaceLibraryCopy;
  readonly action: SavedPlaceLibraryPublicAction | null;
  readonly retryNotBeforeEpochMs: number | null;
}

export type SavedPlaceLibraryRequestKind = "initial" | "append" | "refresh";
export type SavedPlaceLibraryRequestCause =
  | "initial-mount"
  | "initial-retry"
  | "sentinel"
  | "adapter-fallback"
  | "append-retry"
  | "refresh";

export interface SavedPlaceLibraryRequestFence {
  readonly principalEpoch: number;
  readonly traversalRevision: number;
  readonly cursor: string | null;
  readonly attempt: number;
}

export type SavedPlaceLibraryListQuery =
  Readonly<Record<string, never>> | Readonly<{ cursor: string }>;

export interface SavedPlaceLibraryDispatch {
  readonly kind: SavedPlaceLibraryRequestKind;
  readonly cause: SavedPlaceLibraryRequestCause;
  readonly fence: SavedPlaceLibraryRequestFence;
  readonly query: SavedPlaceLibraryListQuery;
}

export interface SavedPlaceLibrarySentinelState {
  readonly adapter: "available" | "unavailable";
  readonly inside: boolean | null;
  readonly armed: boolean;
  readonly exitedDuringFlight: boolean;
  readonly rearmOnCompletion: boolean;
}

export type SavedPlaceLibraryFocusTarget =
  | Readonly<{ type: "none" }>
  | Readonly<{ type: "list-heading" }>
  | Readonly<{ type: "first-appended-card"; cardId: string }>;

export interface SavedPlaceLibraryListState {
  readonly principalEpoch: number;
  readonly traversalRevision: number;
  readonly requestSequence: number;
  readonly initial: SavedPlaceLibraryInitialState;
  readonly append: SavedPlaceLibraryAppendState;
  readonly appendRetryOrigin: "observer" | "adapter-fallback" | null;
  readonly items: readonly SavedPlaceLibraryCardPresentation[];
  readonly nextCursor: string | null;
  readonly sentinel: SavedPlaceLibrarySentinelState;
  readonly activeRequest: SavedPlaceLibraryDispatch | null;
  readonly pendingTransportRetirement: SavedPlaceLibraryRequestFence | null;
  readonly announcement: string | null;
  readonly focusTarget: SavedPlaceLibraryFocusTarget;
}

export interface SavedPlaceLibraryTransition {
  readonly state: SavedPlaceLibraryListState;
  readonly dispatch: SavedPlaceLibraryDispatch | null;
  readonly authRuntime: SavedPlaceLibraryAuthRuntimeEffect | null;
  readonly transportRuntime: SavedPlaceLibraryTransportRuntimeEffect | null;
}

export type SavedPlaceLibraryTransportRuntimeEffect = Readonly<{
  type: "abort-request";
  fence: SavedPlaceLibraryRequestFence;
}>;

export interface SavedPlaceLibraryAuthRuntimeEffect {
  readonly projection: Extract<
    SavedPlaceLibraryAuthProjection,
    { readonly result: "auto-auth-once" }
  >;
  readonly replay: SavedPlaceLibraryDispatch;
}

export type SavedPlaceLibraryTransportFailure =
  | "network"
  | "timeout"
  | "body-interrupted"
  | "wrong-media-type"
  | "success-body-oversize"
  | "problem-body-oversize"
  | "response-parse-failed";

export type SavedPlaceLibraryFailure =
  | Readonly<{
      kind: "query-problem";
      problem: SavedPlaceCardQueryProblem;
    }>
  | Readonly<{
      kind: "transport";
      reason: SavedPlaceLibraryTransportFailure;
    }>
  | Readonly<{
      kind: "auth";
      projection: SavedPlaceLibraryAuthProjection;
    }>;

export type SavedPlaceLibraryAuthProjection =
  | Readonly<{
      result: "auto-auth-once";
      cleanup: AuthCleanupScope;
      operation: "refresh" | "reload-session";
      replayExactQueryOnSuccess: true;
      maxAttempts: 1;
    }>
  | Readonly<{
      result: "retryable";
      cleanup: AuthCleanupScope;
      action: "retry" | "confirm-session";
      retryNotBeforeEpochMs: number | null;
    }>
  | Readonly<{
      result: "auth-required";
      cleanup: AuthCleanupScope;
      action: "login" | "show-policy-consent";
    }>
  | Readonly<{
      result: "terminal";
      cleanup: AuthCleanupScope;
    }>;

export interface SavedPlaceLibraryAuthProjectionInput {
  readonly channel: AuthChannel;
  readonly alreadyRanAutomaticAuth: boolean;
  readonly retryNotBeforeEpochMs?: number | null;
}

export interface SavedPlaceLibraryCompletion {
  readonly fence: SavedPlaceLibraryRequestFence;
  readonly response: SavedPlaceCardListResponse;
}

export type SavedPlaceLibraryNavigationIntent = Readonly<{
  type: "open-card-detail";
  cardId: string;
}>;
