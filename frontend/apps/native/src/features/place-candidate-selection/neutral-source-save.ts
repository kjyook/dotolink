import { validateIdentityChoice, type ClientPlaceRow, type PlaceSelectionState,
  type NeutralCandidate, type NeutralIdentityChoice, type NeutralSelectionContext } from '@pinpop/shared';
import { parseNeutralMapProofComposition, parseNeutralSourceProofComposition, parseTikTokSourceProofComposition, parseSocialSourceProofComposition } from '@pinpop/shared/map-place-save';
import { buildNeutralSourceComparisonRequest, buildTikTokSourceComparisonRequest, buildSocialSourceComparisonRequest, type NeutralComposedProof } from '@pinpop/shared/saved-place-card-client';
import { parseNeutralSaveBatchRequest, parseTikTokSaveBatchRequest, parseSocialSaveBatchRequest, type NeutralSaveBatchRequest, type SourceInformationComparisonItem,
  type SourceInformationDecision } from '@pinpop/shared/saved-place-card';
import type {NativeManualPlaceSelection} from './use-manual-place-recovery';

export type NeutralSourceRow = Readonly<{rowKey: string; candidate: NeutralCandidate; origin: 'AUTO' | 'MANUAL';
  sourceEntryId: string; searchProof?: string; sourceContext?: {jobId: string; resultRevision: number; placeContextId: string};
  mapSearch?: {searchId: string; expiresAt: string}}>;
export type MapRecoveryChoice = Readonly<{composition: ReturnType<typeof parseNeutralMapProofComposition>; expiresAt: string}>;
/** Preserve displayed order, original candidate/proofs and real job context. Local row UUIDs are never wire source IDs. */
export function collectNeutralSourceRows(rows: readonly ClientPlaceRow[], selected: PlaceSelectionState,
  manual: readonly NativeManualPlaceSelection[]): readonly NeutralSourceRow[] {
  const chosen = rows.flatMap(row => {
    const id = selected[row.placeContextId];
    const candidate = row.candidates.find(value => value.candidateId === id);
    return candidate ? [{row, candidate}] : [];
  });
  if (chosen.length < 1 || chosen.length > 10) throw new Error('Invalid selection count');
  const reserved = new Set(chosen.flatMap(({row}) => /^pc-(?:[1-9]|10)$/u.test(row.placeContextId) ? [row.placeContextId] : []));
  const ids = new Set<string>();
  return chosen.map(({row, candidate}): NeutralSourceRow => {
    if (!('neutral' in candidate) || ids.has(candidate.candidateId)) throw new Error('Invalid selected observation');
    ids.add(candidate.candidateId);
    const replacement = manual.find(value => value.rowKey === row.placeContextId && value.candidate.candidateId === candidate.candidateId);
    if (replacement && 'provider' in replacement.candidate) throw new Error('Invalid manual profile');
    const sourceEntryId = /^pc-(?:[1-9]|10)$/u.test(row.placeContextId) ? row.placeContextId
      : Array.from({length: 10}, (_, index) => `pc-${index + 1}`).find(id => !reserved.has(id));
    if (!sourceEntryId) throw new Error('No source slot');
    reserved.add(sourceEntryId);
    if (!replacement && candidate.neutral.sourceEntryId !== sourceEntryId) throw new Error('Source observation mismatch');
    return {rowKey: row.placeContextId, candidate: candidate.neutral, sourceEntryId, origin: replacement ? 'MANUAL' : 'AUTO',
      ...(replacement?.mapSearchId ? {mapSearch: {searchId: replacement.mapSearchId, expiresAt: replacement.expiresAt}} : {}),
      ...(replacement ? {searchProof: replacement.searchProof, ...(replacement.sourceContext ? {sourceContext: replacement.sourceContext} : {})} : {})};
  });
}
export function composeNeutralSource(url: string, context: NeutralSelectionContext, baseSaveProof: string | null,
  rows: readonly NeutralSourceRow[], identities: Readonly<Record<string, NeutralIdentityChoice>>, tiktok = false, youtube = false) {
  const named = rows.filter((row): row is Extract<NeutralSourceRow, {candidate: NeutralCandidate}> => 'candidate' in row);
  named.forEach(row => validateIdentityChoice(row.candidate, identities[row.candidate.candidateId]));
  return (youtube ? parseSocialSourceProofComposition : tiktok ? parseTikTokSourceProofComposition : parseNeutralSourceProofComposition)({selectionContext: context, url,
    baseSaveProof: named.some(row => row.origin === 'AUTO' || row.sourceContext) ? baseSaveProof : null,
    manualSearchProofs: [...new Set(named.flatMap(row => row.searchProof ? [row.searchProof] : []))],
    selections: named.map(row => ({candidateId: row.candidate.candidateId, sourceEntryId: row.sourceEntryId, origin: row.origin,
      ...(row.sourceContext ? {sourceContext: row.sourceContext} : {}),
      ...(identities[row.candidate.candidateId] ? {identityChoice: identities[row.candidate.candidateId]} : {})}))});
}
export function neutralSourceBatch(url: string, rows: readonly NeutralSourceRow[], proof: NeutralComposedProof | null,
  items: readonly SourceInformationComparisonItem[], identities: Readonly<Record<string, NeutralIdentityChoice>>,
  decisions: Readonly<Record<string, SourceInformationDecision>>, tiktok = false, youtube = false): Omit<NeutralSaveBatchRequest, 'idempotencyKey'> {
  let index = 0;
  const selections = rows.map(row => {
    if (!('candidate' in row)) throw new Error('Invalid selected observation');
    const item = items[index++];
    if (!item || item.candidateId !== row.candidate.candidateId) throw new Error('Comparison order mismatch');
    const decision = item.action === 'CHOOSE' ? decisions[item.candidateId] : 'AUTO';
    if (!decision || item.action === 'CHOOSE' && decision === 'AUTO') throw new Error('Incomplete information choice');
    validateIdentityChoice(row.candidate, identities[item.candidateId]);
    return {origin: 'NAVER_VERIFIED' as const, candidateId: item.candidateId,
      ...(identities[item.candidateId] ? {identityChoice: identities[item.candidateId]} : {}),
      sourceInformationChoice: {expectedCardId: item.expectedCardId, expectedRevision: item.expectedRevision, decision}};
  });
  if (index !== items.length || (proof && (proof.selectedCandidateIds.length !== index || proof.selectedCandidateIds.some((id, i) => id !== items[i]?.candidateId)))) throw new Error('Incomplete comparison');
  const parsed = (youtube ? parseSocialSaveBatchRequest : tiktok ? parseTikTokSaveBatchRequest : parseNeutralSaveBatchRequest)({url, selections, saveProof: proof?.saveProof ?? null, idempotencyKey: '00000000-0000-4000-8000-000000000210'});
  return {url: parsed.url, saveProof: parsed.saveProof, selections: parsed.selections};
}
export function mapRecoveryChoice(row: NeutralSourceRow, choice: NeutralIdentityChoice | undefined): MapRecoveryChoice {
  if (row.origin !== 'MANUAL' || !row.mapSearch || !row.searchProof || row.sourceContext) throw new Error('Missing map search proof');
  validateIdentityChoice(row.candidate, choice);
  return {expiresAt: row.mapSearch.expiresAt, composition: parseNeutralMapProofComposition({
    selectionContext: {kind: 'MAP_SEARCH', requestId: row.mapSearch.searchId},
    mapSearchSelectionProof: row.searchProof,
    selections: [{candidateId: row.candidate.candidateId, ...(choice ? {identityChoice: choice} : {})}],
  })};
}
export {buildNeutralSourceComparisonRequest, buildTikTokSourceComparisonRequest, buildSocialSourceComparisonRequest};
