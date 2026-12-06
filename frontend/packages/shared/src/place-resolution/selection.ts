import {
  projectPlaceLookupStatus,
  type PlaceResolutionRowViewModel,
} from "./projection";
import type {
  PlaceCandidateResolutionResponse,
  RegionMatch,
} from "./types";

export interface PlaceSelectionEntry {
  readonly placeContextId: string;
  readonly captionPlaceName: string;
  readonly candidateId: string;
  readonly provider: "KAKAO";
  readonly providerPlaceId: string;
  readonly providerPlaceName: string;
  readonly addressName: string | null;
  readonly roadAddressName: string | null;
  readonly longitude: number;
  readonly latitude: number;
  readonly placeUrl: string;
  readonly regionMatch: RegionMatch;
}

export interface PlaceSelectionCommitment {
  readonly requestId: string;
  readonly normalizedUrl: string;
  readonly selections: readonly PlaceSelectionEntry[];
}

export type CommitPlaceSelections = (
  commitment: PlaceSelectionCommitment,
) => void;

export type PlaceSelectionState = Readonly<Record<string, string | null>>;

export interface PlaceSelectionCounts {
  readonly selected: number;
  readonly selectable: number;
}

export type CandidateChoiceRow = Readonly<{
  placeContextId: string; state: PlaceResolutionRowViewModel['state']; candidates: readonly Readonly<{ candidateId: string }>[];
}>;
function isSelectableRow(row: CandidateChoiceRow): boolean {
  return row.state === "SINGLE_CANDIDATE" || row.state === "NEEDS_CHOICE";
}

export function createInitialCandidateChoices(
  rows: readonly CandidateChoiceRow[],
): PlaceSelectionState {
  return Object.fromEntries(
    rows.map((row) => [
      row.placeContextId,
      row.state === "SINGLE_CANDIDATE"
        ? (row.candidates[0]?.candidateId ?? null)
        : null,
    ]),
  );
}

export function toggleCandidateChoice(
  rows: readonly CandidateChoiceRow[],
  selections: PlaceSelectionState,
  placeContextId: string,
  candidateId: string,
): PlaceSelectionState {
  const row = rows.find((entry) => entry.placeContextId === placeContextId);
  if (
    row === undefined ||
    !isSelectableRow(row) ||
    !row.candidates.some((candidate) => candidate.candidateId === candidateId)
  ) {
    return selections;
  }
  return {
    ...selections,
    [placeContextId]:
      selections[placeContextId] === candidateId ? null : candidateId,
  };
}

export function deriveCandidateChoiceCounts(
  rows: readonly CandidateChoiceRow[],
  selections: PlaceSelectionState,
): PlaceSelectionCounts {
  let selected = 0;
  let selectable = 0;
  for (const row of rows) {
    if (!isSelectableRow(row)) continue;
    selectable += 1;
    const selectedCandidateId = selections[row.placeContextId];
    if (
      selectedCandidateId !== null &&
      selectedCandidateId !== undefined &&
      row.candidates.some(
        (candidate) => candidate.candidateId === selectedCandidateId,
      )
    ) {
      selected += 1;
    }
  }
  return { selected, selectable };
}

export function buildPlaceCommitment(
  response: PlaceCandidateResolutionResponse,
  selections: PlaceSelectionState,
): PlaceSelectionCommitment {
  const entries: PlaceSelectionEntry[] = [];
  for (const place of response.places) {
    const rowState = projectPlaceLookupStatus(place.lookup.status);
    if (rowState !== "SINGLE_CANDIDATE" && rowState !== "NEEDS_CHOICE") {
      continue;
    }
    const selectedCandidateId = selections[place.placeContextId];
    if (selectedCandidateId === null || selectedCandidateId === undefined) {
      continue;
    }
    const candidate = place.lookup.candidates.find(
      (entry) => entry.candidateId === selectedCandidateId,
    );
    if (candidate === undefined) continue;
    entries.push({
      placeContextId: place.placeContextId,
      captionPlaceName: place.placeName.value as string,
      candidateId: candidate.candidateId,
      provider: candidate.provider,
      providerPlaceId: candidate.providerPlaceId,
      providerPlaceName: candidate.placeName,
      addressName: candidate.addressName,
      roadAddressName: candidate.roadAddressName,
      longitude: candidate.longitude,
      latitude: candidate.latitude,
      placeUrl: candidate.placeUrl,
      regionMatch: candidate.regionMatch,
    });
  }
  return {
    requestId: response.requestId,
    normalizedUrl: response.input.normalizedUrl,
    selections: entries,
  };
}
