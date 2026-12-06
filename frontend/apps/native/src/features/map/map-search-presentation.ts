import {projectNaverCandidate, type ClientMapSearchResponse, type NeutralCandidate} from '@pinpop/shared';
import type {MapPlaceSearchResult, NeutralAddressFocus} from '@pinpop/shared/map-place-search';
export type NativeMapSearchResult = MapPlaceSearchResult
 | Readonly<{kind: 'NAVER_PLACE'; resultId: string; placeName: string; categoryName: string | null; roadAddressName: string | null;
   addressName: string; longitude: number | null; latitude: number | null; savedCardId: string | null; placeUrl: string;
   neutral: NeutralCandidate; warnings: readonly string[]}>
 | (Extract<MapPlaceSearchResult, {kind: 'ADDRESS'}> & Readonly<{neutralAddress: NeutralAddressFocus}>);
export function nativeMapResults(response: ClientMapSearchResponse): readonly NativeMapSearchResult[] {
  if (response.schemaVersion !== 'map-search.v3') return response.results;
  return response.results.map(row => {
    if ('kind' in row) return {kind: 'ADDRESS', resultId: row.resultId, displayName: row.displayName, addressName: row.address,
      longitude: row.coordinate.lng, latitude: row.coordinate.lat, neutralAddress: row};
    const presentation = projectNaverCandidate(row);
    return {kind: 'NAVER_PLACE', resultId: row.candidateId, placeName: row.name, categoryName: row.providerCategoryRaw,
      roadAddressName: row.roadAddress, addressName: row.lotAddress ?? row.roadAddress ?? '', longitude: row.coordinate?.lng ?? null,
      latitude: row.coordinate?.lat ?? null, savedCardId: row.savedCardId, placeUrl: row.mapAction.url, neutral: row,
      warnings: 'safetyWarnings' in presentation ? presentation.safetyWarnings : []};
  });
}
