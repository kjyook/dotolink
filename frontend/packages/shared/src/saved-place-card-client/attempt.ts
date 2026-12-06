import type {
  PlaceCandidateResolutionResponse,
  PlaceCandidateResolutionResponseV3,
  PlaceSelectionCommitment,
} from "../place-resolution";
import { PLACE_RESOLUTION_V3_SCHEMA_VERSION } from "../place-resolution";
import { parseSavedPlaceCardBatchRequest } from "../saved-place-card";
import type { SavedPlaceCardBatchRequest } from "../saved-place-card";

export class SavedPlaceCardClientContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SavedPlaceCardClientContractViolation";
  }
}

export type SavedPlaceResolutionResponse =
  PlaceCandidateResolutionResponse | PlaceCandidateResolutionResponseV3;

const assertNonNegativeSafeInteger = (value: number, name: string): void => {
  if (!Number.isSafeInteger(value) || value < 0) {
    throw new SavedPlaceCardClientContractViolation(
      `${name} must be a non-negative safe integer`,
    );
  }
};

export const assertSavedPlaceCardPrincipalEpoch = (
  principalEpoch: number,
): void => assertNonNegativeSafeInteger(principalEpoch, "principalEpoch");

export const assertSavedPlaceCardTimestamp = (
  epochMs: number,
  name = "epochMs",
): void => assertNonNegativeSafeInteger(epochMs, name);

export function buildSavedPlaceCardRequest(
  response: SavedPlaceResolutionResponse,
  commitment: PlaceSelectionCommitment,
  idempotencyKey: string,
): SavedPlaceCardBatchRequest {
  if (response.saveProof === null) {
    throw new SavedPlaceCardClientContractViolation(
      "The current resolution has no save proof",
    );
  }
  if (
    commitment.requestId !== response.requestId ||
    commitment.normalizedUrl !== response.input.normalizedUrl
  ) {
    throw new SavedPlaceCardClientContractViolation(
      "The selection does not belong to the current resolution",
    );
  }

  const seenPlaceContexts = new Set<string>();
  const seenSelectedCandidateIds = new Set<string>();
  const candidateIds: string[] = [];
  for (const selection of commitment.selections) {
    if (seenPlaceContexts.has(selection.placeContextId)) {
      throw new SavedPlaceCardClientContractViolation(
        "A place context can be selected only once",
      );
    }
    seenPlaceContexts.add(selection.placeContextId);
    const place = response.places.find(
      (entry) => entry.placeContextId === selection.placeContextId,
    );
    if (place === undefined) {
      throw new SavedPlaceCardClientContractViolation(
        "The selection is not present in the current resolution",
      );
    }
    const candidate = place.lookup.candidates.find(
      (entry) => entry.candidateId === selection.candidateId,
    );
    if (candidate === undefined) {
      throw new SavedPlaceCardClientContractViolation(
        "The selection is not present in the current resolution",
      );
    }

    let selectedCandidateId = candidate.candidateId;
    if (response.schemaVersion === PLACE_RESOLUTION_V3_SCHEMA_VERSION) {
      if (
        selection.provider !== candidate.provider ||
        selection.providerPlaceId !== candidate.providerPlaceId
      ) {
        throw new SavedPlaceCardClientContractViolation(
          "The selection provider identity does not match the current resolution",
        );
      }
      selectedCandidateId = `${place.placeContextId}:kakao:${candidate.providerPlaceId}`;
    }
    if (seenSelectedCandidateIds.has(selectedCandidateId)) {
      throw new SavedPlaceCardClientContractViolation(
        "A selected candidate identifier can be used only once",
      );
    }
    seenSelectedCandidateIds.add(selectedCandidateId);
    candidateIds.push(selectedCandidateId);
  }

  const parsed = parseSavedPlaceCardBatchRequest({
    saveProof: response.saveProof,
    selectedCandidateIds: candidateIds,
    idempotencyKey,
  });
  const selectedCandidateIds = Object.freeze([...parsed.selectedCandidateIds]);
  return Object.freeze({
    saveProof: parsed.saveProof,
    selectedCandidateIds,
    idempotencyKey: parsed.idempotencyKey,
  });
}
