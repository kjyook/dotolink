import library from '../saved-place-card-library-list-client/neutral-wire.fixture.json';
import legacy from '../saved-place-card-query/fixtures/detail-v2-ready.json';
import {parseSavedPlaceCardDetailV3Response} from '../saved-place-card-query';
import {parseNeutralSavedPlaceDetail} from './neutral';
export function neutralDetailFixture(mode: 'EXACT_PLACE' | 'SEARCH' | 'COORDINATE' = 'SEARCH') {
 const item = library.items.find(item => item.origin === 'NAVER')!, place = item.place!;
 const mapAction = mode === 'SEARCH' ? place.mapAction : mode === 'EXACT_PLACE'
  ? {provider: 'NAVER', mode, url: 'https://map.naver.com/p/entry/place/123456', provenance: 'NAVER_LOCAL'}
  : {provider: 'NAVER', mode, url: `https://map.naver.com/p?c=${Number(place.location!.longitude)},${Number(place.location!.latitude)}`, provenance: 'NAVER_POI'};
 return parseNeutralSavedPlaceDetail({schemaVersion: 'saved-place-detail.neutral.v2', origin: 'NAVER', sourceInformation: null, detail: {
  card: {id: item.cardId, relationship: 'OWNED', storageState: 'ACTIVE', savedAt: item.lastSavedAt, lastSavedAt: item.lastSavedAt, updatedAt: item.lastSavedAt, revision: item.revision},
  place: {...place, mapAction}, sources: {count: 1, hasMore: false, items: [{id: '70000000-0000-4000-8000-000000000001', platform: 'PINPOP_MAP', url: null, comparison: null}]},
  enrichment: {status: 'NOT_AVAILABLE', reason: 'ENRICHMENT_ABSENT'}, placeEnrichment: null, mapFirstEnrichment: null}}, item.cardId);
}
export function personalDetailFixture() {
 return parseSavedPlaceCardDetailV3Response({schemaVersion: 'pinpop-saved-place-card-detail.v3', origin: 'USER_CONFIRMED', sourceInformation: null, detail: {
  card: legacy.card, source: {url: 'https://www.instagram.com/p/DemoPlace2X/', platform: 'INSTAGRAM'},
  place: {kind: 'USER_CONFIRMED', name: '느린꿈', address: '대구 남구', longitude: '128.000000000000000', latitude: '35.000000000000000', confirmedAt: legacy.card.savedAt}, privateNote: null}});
}
