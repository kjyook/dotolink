import type {
  PlaceCandidateResolutionResponse,
  PlaceContextResolution,
  PlaceLookupStatus,
  ResolutionStatus,
  ResolvedPlaceCandidate,
} from "./types";
import { isPlaceResolutionSourcePreviewUrl } from "./source-preview";

export const RESOLUTION_VIEW_STATES = [
  "URL_ENTRY_MODAL",
  "LOADING",
  "READY",
  "PARTIAL",
  "NO_PLACES",
  "FAILED",
] as const;
export type ResolutionViewState = (typeof RESOLUTION_VIEW_STATES)[number];
export type ResponseResolutionViewState = Exclude<
  ResolutionViewState,
  "URL_ENTRY_MODAL" | "LOADING"
>;

export const PLACE_ROW_STATES = [
  "SINGLE_CANDIDATE",
  "NEEDS_CHOICE",
  "UNRESOLVED",
  "LOOKUP_FAILED",
] as const;
export type PlaceRowState = (typeof PLACE_ROW_STATES)[number];

export const PLACE_RESOLUTION_ACTIONS = [
  "SUBMIT_URL",
  "DISMISS_MODAL",
  "CANCEL_REQUEST",
  "OPEN_URL_MODAL",
  "RETURN_TO_PRIMARY",
  "RETRY",
  "SELECT_CANDIDATE",
  "DESELECT_CANDIDATE",
  "COMMIT_SELECTIONS",
  "OPEN_PROVIDER_LINK",
] as const;
export type PlaceResolutionAction = (typeof PLACE_RESOLUTION_ACTIONS)[number];

export interface ResolutionActionContext {
  readonly retryable: boolean;
  readonly selectablePlaceCount: number;
}

interface PlaceCandidateDisplayFields {
  readonly candidateId: string;
  readonly providerPlaceName: string;
  readonly displayAddress: string;
  readonly categoryName: string | null;
  readonly longitude: number;
  readonly latitude: number;
  readonly isRegionVerified: boolean;
}
export type PlaceCandidateViewModel = PlaceCandidateDisplayFields & (
  | { readonly provider: "KAKAO"; readonly placeUrl: string }
  | { readonly provider: "USER_CONFIRMED"; readonly placeUrl: null }
);

export interface PlaceResolutionRowViewModel {
  readonly placeContextId: string;
  readonly captionPlaceName: string;
  readonly addressHint: string | null;
  readonly state: PlaceRowState;
  readonly retryable: boolean;
  readonly candidates: readonly PlaceCandidateViewModel[];
}

export interface DeclaredPlaceCountMismatch {
  readonly declared: number;
  readonly extracted: number;
}

export interface PlaceResolutionViewModel {
  readonly state: ResponseResolutionViewState;
  readonly retryable: boolean;
  readonly countMismatch: DeclaredPlaceCountMismatch | null;
  readonly rows: readonly PlaceResolutionRowViewModel[];
}

export interface PlaceResolutionHeroViewModel {
  readonly sourceUrl: string;
  readonly previewImageUrl: string | null;
}

/** Component-local hero input; opaque saveProof never enters the current UI projection. */
export function projectPlaceResolutionHero(
  response: PlaceCandidateResolutionResponse,
): PlaceResolutionHeroViewModel {
  const previewImageUrl = response.document?.previewImageUrl ?? null;
  return {
    sourceUrl: response.input.normalizedUrl,
    previewImageUrl: isPlaceResolutionSourcePreviewUrl(previewImageUrl)
      ? previewImageUrl
      : null,
  };
}

export function projectResolutionStatus(
  status: ResolutionStatus,
): ResponseResolutionViewState {
  switch (status) {
    case "READY":
      return "READY";
    case "PARTIAL":
      return "PARTIAL";
    case "SOURCE_INCOMPLETE":
    case "NO_CANDIDATE":
      return "NO_PLACES";
    case "DISABLED":
    case "BUSY":
    case "SAFETY_BLOCKED":
    case "INVALID_OUTPUT":
    case "TIMED_OUT":
    case "RATE_LIMITED":
    case "FAILED":
      return "FAILED";
  }
}

export function projectPlaceLookupStatus(
  status: PlaceLookupStatus,
): PlaceRowState {
  switch (status) {
    case "SINGLE_CANDIDATE":
      return "SINGLE_CANDIDATE";
    case "AMBIGUOUS":
      return "NEEDS_CHOICE";
    case "SOURCE_INCOMPLETE":
    case "NO_CANDIDATE":
      return "UNRESOLVED";
    case "NOT_STARTED":
    case "TIMED_OUT":
    case "RATE_LIMITED":
    case "FAILED":
      return "LOOKUP_FAILED";
  }
}

function projectCandidate(
  candidate: ResolvedPlaceCandidate,
): PlaceCandidateViewModel {
  const displayAddress = candidate.roadAddressName ?? candidate.addressName;
  return {
    candidateId: candidate.candidateId,
    provider: candidate.provider,
    providerPlaceName: candidate.placeName,
    displayAddress: displayAddress as string,
    categoryName: candidate.categoryName,
    longitude: candidate.longitude,
    latitude: candidate.latitude,
    placeUrl: candidate.placeUrl,
    isRegionVerified: candidate.regionMatch === "VERIFIED",
  };
}

export function projectPlaceResolutionRow(
  place: PlaceContextResolution,
): PlaceResolutionRowViewModel {
  return {
    placeContextId: place.placeContextId,
    captionPlaceName: place.placeName.value as string,
    addressHint: place.addressHint.value,
    state: projectPlaceLookupStatus(place.lookup.status),
    retryable: place.lookup.retryable,
    candidates: place.lookup.candidates.map(projectCandidate),
  };
}

export function projectDeclaredPlaceCountMismatch(
  response: PlaceCandidateResolutionResponse,
): DeclaredPlaceCountMismatch | null {
  if (response.status !== "PARTIAL") {
    return null;
  }
  const declared = response.collectionContext?.declaredPlaceCount.value ?? null;
  if (declared === null || declared === response.places.length) {
    return null;
  }
  return { declared, extracted: response.places.length };
}

export function projectPlaceCandidateResolutionResponse(
  response: PlaceCandidateResolutionResponse,
): PlaceResolutionViewModel {
  const state = projectResolutionStatus(response.status);
  return {
    state,
    retryable: response.retryable,
    countMismatch: projectDeclaredPlaceCountMismatch(response),
    rows:
      state === "FAILED" ? [] : response.places.map(projectPlaceResolutionRow),
  };
}

export function allowedResolutionActions(
  state: ResolutionViewState,
  context: ResolutionActionContext,
): readonly PlaceResolutionAction[] {
  switch (state) {
    case "URL_ENTRY_MODAL":
      return ["SUBMIT_URL", "DISMISS_MODAL"];
    case "LOADING":
      return ["CANCEL_REQUEST"];
    case "READY":
      return [
        "OPEN_URL_MODAL",
        "RETURN_TO_PRIMARY",
        "SELECT_CANDIDATE",
        "DESELECT_CANDIDATE",
        "COMMIT_SELECTIONS",
        "OPEN_PROVIDER_LINK",
      ];
    case "PARTIAL": {
      const actions: PlaceResolutionAction[] = [
        "OPEN_URL_MODAL",
        "RETURN_TO_PRIMARY",
      ];
      if (context.retryable) actions.push("RETRY");
      if (context.selectablePlaceCount > 0) {
        actions.push(
          "SELECT_CANDIDATE",
          "DESELECT_CANDIDATE",
          "COMMIT_SELECTIONS",
          "OPEN_PROVIDER_LINK",
        );
      }
      return actions;
    }
    case "NO_PLACES":
    case "FAILED": {
      const actions: PlaceResolutionAction[] = [
        "OPEN_URL_MODAL",
        "RETURN_TO_PRIMARY",
      ];
      if (context.retryable) actions.push("RETRY");
      return actions;
    }
  }
}

export function allowedPlaceRowActions(
  state: PlaceRowState,
  retryable: boolean,
): readonly PlaceResolutionAction[] {
  switch (state) {
    case "SINGLE_CANDIDATE":
    case "NEEDS_CHOICE":
      return ["SELECT_CANDIDATE", "DESELECT_CANDIDATE", "OPEN_PROVIDER_LINK"];
    case "UNRESOLVED":
      return [];
    case "LOOKUP_FAILED":
      return retryable ? ["RETRY"] : [];
  }
}
