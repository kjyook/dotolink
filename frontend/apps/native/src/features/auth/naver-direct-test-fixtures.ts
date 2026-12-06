// Synthetic contract fixtures. Never imported by product modules.
import fixture from './naver-direct-synthetic.fixture.json';
import {parseNaverDirectSavedPlaceDetail} from '@pinpop/shared/saved-place-card-detail-client';
import {parseNeutralLibraryPage} from '@pinpop/shared/saved-place-card-library-list-client';
export const naverCardId = fixture.detail.detail.card.id;
export const naverEpoch = fixture.detail.detail.place.dataEpoch;
export const naverBase = () => structuredClone(fixture.detail);
export const naverRaw = (status = 'READY') => {
  const enrichment = status === 'READY' ? structuredClone(fixture.graph.ready) : structuredClone(fixture.graph.valid.find(row => row.result.status === status)!.result);
  return {schemaVersion: 'saved-place-detail.neutral.v3', detail: naverBase(), enrichment,
    freshness: status === 'READY' || status === 'PARTIAL' ? {evaluatedAt: '2026-10-17T00:00:00Z', staleCitationIds: [] as string[]} : null};
};
export const naverParsed = (status = 'READY') => parseNaverDirectSavedPlaceDetail(JSON.stringify(naverRaw(status)), naverCardId, `/api/v2/saved-place-card-details/${naverCardId}`, naverEpoch);
export const naverLibrary = () => parseNeutralLibraryPage(structuredClone(fixture.library), 'LIBRARY_UX');
export const naverDetailResult = (status = 'READY') => {const naverDirect = naverParsed(status); return {kind: 'detail', result: {kind: 'DETAIL_RESPONSE', response: naverDirect.detail}, naverDirect} as const;};
export function naverResponse(body: string, url: string, status = 200, headers: Record<string, string> = {}) {
  const response = new Response(body, {status, headers: {'Content-Type': status === 200 ? 'application/json' : 'application/problem+json', ...headers}});
  Object.defineProperty(response, 'url', {value: url}); return response;
}
