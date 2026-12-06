import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import { parseCanonicalInstagramUrl } from "../extraction/url";
import { parseUserConfirmedPlace, type UserConfirmedPlace } from "../place-resolution/user-confirmed";
import { parseSavedPlaceCardBatchRequest, SavedPlaceCardContractViolation } from "./parse";
import { parseSourceInformationChoice, type SourceInformationChoice } from "./source-information";
import type { SavedPlaceCardBatchRequest } from "./types";

export type MixedSavedPlaceSelection = UserConfirmedPlace | Readonly<{
  origin: "KAKAO_VERIFIED";
  candidateId: string;
  sourceInformationChoice: SourceInformationChoice;
}>;
export interface MixedSavedPlaceCardBatchRequest {
  readonly url: string;
  readonly saveProof: string | null;
  readonly idempotencyKey: string;
  readonly selections: readonly MixedSavedPlaceSelection[];
}
export type SavedPlaceCardSaveRequest = SavedPlaceCardBatchRequest | MixedSavedPlaceCardBatchRequest;
const invalid = (): never => { throw new SavedPlaceCardContractViolation("Invalid mixed saved-place request"); };
function exact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalid();
  const row = value as Record<string, unknown>;
  if (Object.keys(row).length !== keys.length || keys.some(key => !Object.hasOwn(row, key))) return invalid();
  return row;
}
export function parseMixedSavedPlaceCardBatchRequest(value: unknown): MixedSavedPlaceCardBatchRequest {
  const root = exact(value, ["url", "saveProof", "idempotencyKey", "selections"]);
  if (typeof root.url !== "string" || !isWellFormedUnicode(root.url) || utf8ByteLength(root.url) > 2048 || parseCanonicalInstagramUrl(root.url) === null
      || typeof root.idempotencyKey !== "string" || !/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(root.idempotencyKey)
      || !Array.isArray(root.selections) || root.selections.length < 1 || root.selections.length > 10) return invalid();
  const ids: string[] = [], drafts = new Set<string>();
  const selections = root.selections.map((value): MixedSavedPlaceSelection => {
    if (value !== null && typeof value === "object" && value.origin === "USER_CONFIRMED") {
      const place = parseUserConfirmedPlace(value);
      if (drafts.has(place.draftId)) return invalid();
      drafts.add(place.draftId);
      return Object.freeze(place);
    }
    const row = exact(value, ["origin", "candidateId", "sourceInformationChoice"]);
    if (row.origin !== "KAKAO_VERIFIED" || typeof row.candidateId !== "string") return invalid();
    ids.push(row.candidateId);
    return Object.freeze({ origin: "KAKAO_VERIFIED", candidateId: row.candidateId,
      sourceInformationChoice: Object.freeze(parseSourceInformationChoice(row.sourceInformationChoice)) });
  });
  if (ids.length === 0 ? root.saveProof !== null : typeof root.saveProof !== "string") return invalid();
  if (ids.length) parseSavedPlaceCardBatchRequest({ saveProof: root.saveProof, selectedCandidateIds: ids, idempotencyKey: root.idempotencyKey });
  const parsed = { url: root.url, saveProof: root.saveProof as string | null, idempotencyKey: root.idempotencyKey, selections: Object.freeze(selections) };
  if (utf8ByteLength(JSON.stringify(parsed)) > 262144) return invalid();
  return Object.freeze(parsed);
}
export function freezeSavedPlaceCardSaveRequest(request: SavedPlaceCardSaveRequest): SavedPlaceCardSaveRequest {
  if ("selections" in request) return parseMixedSavedPlaceCardBatchRequest(request);
  const parsed = parseSavedPlaceCardBatchRequest(request);
  return Object.freeze({ ...parsed, selectedCandidateIds: Object.freeze([...parsed.selectedCandidateIds]) });
}
export function savedPlaceCardRequestCount(request: SavedPlaceCardSaveRequest): number {
  return "selections" in request ? request.selections.length : request.selectedCandidateIds.length;
}
