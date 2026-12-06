import type { PlaceResolutionRowViewModel, PlaceResolutionViewModel } from './projection';
import type { NeutralCandidate } from './neutral';
import type { NeutralExtractionPlace } from '../extraction-job';
import type { NaverQualityPlace } from './naver-v5';
import type { ClientExtractionSelection, ClientSourceResolution } from './client-types';
import { extractionCandidateProofIds } from '../extraction-job';
import { sourceCandidateProofIds } from './quality';
export type ClientPlaceCandidate = PlaceResolutionRowViewModel['candidates'][number] | Readonly<{
  candidateId: string; provider: 'NAVER'; providerPlaceName: string; displayAddress: string;
  categoryName: string | null; longitude: number | null; latitude: number | null; placeUrl: string;
  isRegionVerified: boolean; neutral: NeutralCandidate; safetyWarnings: readonly string[];
}>;
export type ClientPlaceRow = Omit<PlaceResolutionRowViewModel, 'candidates'> & { readonly candidates: readonly ClientPlaceCandidate[] };
export type ClientPlaceView = Omit<PlaceResolutionViewModel, 'rows'> & { readonly rows: readonly ClientPlaceRow[] };
export function projectNaverCandidate(candidate: NeutralCandidate): ClientPlaceCandidate {
  const warnings: string[] = [];
  if (candidate.regionMatch === 'UNVERIFIABLE') warnings.push('지역 확인 필요');
  if (candidate.floorUnitMatch.floor === 'UNVERIFIABLE' || candidate.floorUnitMatch.unit === 'UNVERIFIABLE') warnings.push('층/호 확인 필요');
  if (candidate.floorUnitMatch.floor === 'CONFLICTED' || candidate.floorUnitMatch.unit === 'CONFLICTED') warnings.push('원문과 층/호 다름');
  return { candidateId: candidate.candidateId, provider: 'NAVER', providerPlaceName: candidate.name,
    displayAddress: candidate.roadAddress ?? candidate.lotAddress ?? '주소 정보 없음', categoryName: candidate.providerCategoryRaw,
    longitude: candidate.coordinate?.lng ?? null, latitude: candidate.coordinate?.lat ?? null,
    placeUrl: candidate.mapAction.url, isRegionVerified: candidate.regionMatch === 'MATCHED', neutral: candidate, safetyWarnings: warnings };
}
export function projectNaverPlaceRow(place: NaverQualityPlace | NeutralExtractionPlace): ClientPlaceRow {
  const candidates = place.lookup.candidates.map(projectNaverCandidate);
  const confirmedSingle = place.identityKind === 'NAMED' && place.recovery.reason !== 'NEEDS_USER_INPUT'
    && place.lookup.candidates.length === 1 && place.lookup.candidates.every(candidate => ['MATCHED', 'NOT_CONSTRAINED'].includes(candidate.regionMatch)
    && !Object.values(candidate.floorUnitMatch).some(match => match === 'UNVERIFIABLE' || match === 'CONFLICTED') && candidate.identitySelection !== 'CHOOSE_EXISTING_OR_NEW');
  return { placeContextId: place.placeContextId, captionPlaceName: place.placeName.value ?? '장소 직접 찾기', addressHint: place.addressHint.value,
    state: candidates.length > 0 ? confirmedSingle ? 'SINGLE_CANDIDATE' : 'NEEDS_CHOICE'
      : ['FAILED','TIMED_OUT','RATE_LIMITED'].includes(place.lookup.status) ? 'LOOKUP_FAILED' : 'UNRESOLVED',
    retryable: place.lookup.retryable, candidates };
}
/** Local observation bindings only; the original signed proof remains the save authority. */
export function clientCandidateObservationIds(response: ClientSourceResolution | ClientExtractionSelection): Readonly<Record<string, string>> {
  if (response.schemaVersion === 'instagram-place-candidate-resolution.v6' || response.schemaVersion === 'extraction-job-selection.v4') {
    return Object.fromEntries(response.places.flatMap(place => place.lookup.candidates.map(candidate => [candidate.candidateId,
      `${place.placeContextId}:naver:${candidate.candidateId}:${candidate.observationDigest}`])));
  }
  return 'jobId' in response ? extractionCandidateProofIds(response) : sourceCandidateProofIds(response);
}
