import type { ManualSearchResponse, ManualSearchDraft, ManualSearchDraftEvent, ManualPlaceSelection } from './manual-search';
import { projectManualPlaceRows, confirmManualSearchDraft } from './manual-search';
import { parseNeutralManualSearchResponse } from '../saved-place-card-client';
import type { NeutralCandidate, NeutralIdentityChoice } from './neutral';
import type { ClientPlaceRow } from './client-presentation';
import { projectNaverCandidate } from './client-presentation';
export type ClientManualSearchResponse = ManualSearchResponse | ReturnType<typeof parseNeutralManualSearchResponse>;
export type ClientManualSearchDraft = ManualSearchDraft<ClientManualSearchResponse>;
export type ClientManualSearchEvent = ManualSearchDraftEvent<ClientManualSearchResponse>;
export type NeutralManualSelection = Omit<ManualPlaceSelection, 'candidate'> & { readonly candidate: NeutralCandidate };
export type ClientManualSelection = ManualPlaceSelection | NeutralManualSelection;
export function isLegacyManualSelection(value: ClientManualSelection): value is ManualPlaceSelection { return 'provider' in value.candidate; }
export function projectClientManualRows(rows: readonly ClientPlaceRow[], selections: readonly ClientManualSelection[]): readonly ClientPlaceRow[] {
  const legacy = projectManualPlaceRows(rows, selections.filter(isLegacyManualSelection));
  const replacements = new Map(selections.filter(value => !isLegacyManualSelection(value)).map(value => [value.rowKey, value]));
  const row = (value: ClientManualSelection): ClientPlaceRow => {
    if ('provider' in value.candidate) throw new Error('Invalid neutral manual projection');
    return { placeContextId: value.rowKey, captionPlaceName: value.candidate.name, addressHint: null,
      state: 'SINGLE_CANDIDATE', retryable: false, candidates: [projectNaverCandidate(value.candidate)] };
  };
  const result = legacy.map(original => { const replacement = replacements.get(original.placeContextId); if (!replacement) return original;
    replacements.delete(original.placeContextId); return row(replacement); });
  for (const value of replacements.values()) result.push(row(value));
  return result;
}
export function confirmClientManualDraft(state: ClientManualSearchDraft, now: number, otherIds: readonly string[]): ClientManualSelection | null {
  if (state.result?.schemaVersion !== 'manual-place-search.v2') {
    // An explicit old discriminator is required before the old confirmation contract is used.
    if (state.result === null) return null;
    return confirmManualSearchDraft({ ...state, error: null, result: state.result }, now, otherIds);
  }
  const result = state.result, candidate = result.candidates.find(value => value.candidateId === state.selectedCandidateId);
  if (state.status !== 'CONFIRMING' || !candidate || !result.searchProof || !result.expiresAt || !Number.isFinite(now)
    || now >= Date.parse(result.expiresAt) || otherIds.length >= 10 || otherIds.includes(candidate.candidateId)) return null;
  return { rowKey: state.rowKey, candidate, searchProof: result.searchProof, expiresAt: result.expiresAt };
}

export function validateIdentityChoice(candidate: NeutralCandidate, choice: NeutralIdentityChoice | undefined): void {
  if (candidate.identitySelection !== 'CHOOSE_EXISTING_OR_NEW') {
    if (choice !== undefined) throw new Error('Unexpected identity choice');
    return;
  }
  if (!choice || choice.kind !== 'NEW' && !candidate.identityOptions.some(option => option.placeId === choice.placeId
    && option.cardId === choice.cardId && option.revision === choice.expectedRevision)) throw new Error('Invalid identity choice');
}
