import {describe, it, expect} from 'vitest';
import library from '../saved-place-card-library-list-client/neutral-wire.fixture.json';
import {parseNeutralSavedPlaceDetail, admitClientDetailIdentity, parseNeutralDetailProblem, parseTikTokSavedPlaceDetail} from './neutral';
import {parseNaverDirectSavedPlaceDetail, parseNaverReviewSavedPlaceDetail,
  parseTikTokNaverDirectSavedPlaceDetail, parseTikTokNaverReviewSavedPlaceDetail} from './naver-direct';
import {isSavedPlaceCardDetailCellVisible, projectSavedPlaceCardDetailPresentation} from './presentation';
import {createSavedPlaceCardDetailClientState, startSavedPlaceCardDetail, completeSavedPlaceCardDetail, selectSavedPlaceCardDetailNextPollSchedule} from './state';
function detail() {const item = library.items.find(item => item.origin === 'NAVER')!; return {schemaVersion: 'saved-place-detail.neutral.v2', origin: 'NAVER', detail: {
  card: {id: item.cardId, relationship: 'OWNED', storageState: 'ACTIVE', savedAt: item.lastSavedAt, lastSavedAt: item.lastSavedAt, updatedAt: item.lastSavedAt, revision: item.revision},
  place: item.place, sources: {count: 1, hasMore: false, items: [{id: '70000000-0000-4000-8000-000000000001', platform: 'PINPOP_MAP', url: null, comparison: null}]},
  enrichment: {status: 'NOT_AVAILABLE', reason: 'ENRICHMENT_ABSENT'}, placeEnrichment: null, mapFirstEnrichment: null}, sourceInformation: null};}
describe('neutral basic detail without enrichment', () => {
  it.each([
    ['CAFE', '카페', true],
    ['FOOD', '음식점', true],
    ['EXHIBITION', '미술관', false],
    ['POPUP', '팝업스토어', false],
    ['OTHER', '비즈니스호텔', false],
    ['OTHER', '기타', false],
  ] as const)('shows menu and price for %s (%s) only when applicable', (libraryCategory, label, expected) => {
    const raw = detail();
    const providerCategoryRaw = label === '기타' ? null : label;
    const place = {...raw.detail.place, libraryCategory, providerCategoryRaw, displayCategoryLabel: label,
      category: {name: providerCategoryRaw, groupCode: null, groupName: null}};
    const response = parseNeutralSavedPlaceDetail({...raw, detail: {...raw.detail, place}}, raw.detail.card.id);
    const body = projectSavedPlaceCardDetailPresentation(response);
    expect(isSavedPlaceCardDetailCellVisible(body, 'REPRESENTATIVE_MENU')).toBe(expected);
    expect(isSavedPlaceCardDetailCellVisible(body, 'PRICE_RANGE')).toBe(expected);
    expect(isSavedPlaceCardDetailCellVisible(body, 'BUSINESS_HOURS')).toBe(true);
    expect(isSavedPlaceCardDetailCellVisible(body, 'PARKING')).toBe(true);
  });
  it('keeps UUID, Naver category/action and absent enrichment without synthesizing provider IDs', () => {
    const raw = detail(), response = parseNeutralSavedPlaceDetail(raw, raw.detail.card.id);
    const view = projectSavedPlaceCardDetailPresentation(response);
    expect(view.origin).toBe('NAVER'); expect(view.phase).toBe('ENRICHMENT_ABSENT'); expect(view.providerMapAction?.naver).toEqual(response.detail.place.mapAction);
    expect(view.representativeSourceAction.originalUnavailable).toBe(true); expect(view.webInformation.kind).toBe('ABSENT');
    expect(() => parseNeutralSavedPlaceDetail({...raw, detail: {...raw.detail, placeEnrichment: {status: 'PENDING'}}}, raw.detail.card.id)).toThrow();
    expect(() => parseNeutralSavedPlaceDetail(raw, '90000000-0000-4000-8000-000000000001')).toThrow();
  });
  it('uses the existing detail controller state with zero enrichment polling', () => {
    const raw = detail(), response = parseNeutralSavedPlaceDetail(raw, raw.detail.card.id);
    const started = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(3), {cardId: response.detail.card.id, principalEpoch: 3});
    const completed = completeSavedPlaceCardDetail(started.state, {fence: started.state.activeRequest!.fence, result: admitClientDetailIdentity(response, response.detail.card.id), completedAtEpochMs: 1000});
    expect(completed.state.phase).toBe('ENRICHMENT_ABSENT'); expect(selectSavedPlaceCardDetailNextPollSchedule(completed.state)).toBeNull(); expect(completed.dispatch).toBeNull();
  });
  it('recognizes rights and epoch failures only in their exact resource namespace/status', () => {
    const problem = {type: 'https://pinpop.example/problems/saved-place-card-query', title: 'Saved place card query failed', status: 503, code: 'PLACE_CAPABILITY_UNAVAILABLE', retryable: false};
    expect(parseNeutralDetailProblem(problem, 503).code).toBe('PLACE_CAPABILITY_UNAVAILABLE'); expect(() => parseNeutralDetailProblem({...problem, status: 401}, 401)).toThrow();
  });
});

it.each([['EXACT_PLACE', '네이버 지도에서 보기'], ['SEARCH', '네이버 지도에서 검색'], ['COORDINATE', '네이버 지도에서 위치 보기']] as const)('labels neutral %s from the admitted action mode', async (mode, label) => {
 const {neutralDetailFixture} = await import('./neutral-detail.test-fixtures');
 const body = projectSavedPlaceCardDetailPresentation(neutralDetailFixture(mode));
 expect(body.providerMapAction?.label).toBe(label); expect(body.providerMapAction?.naver?.mode).toBe(mode);
});
it('admits exactly one personal Naver search action with its original typed payload', async () => {
 const {personalDetailFixture} = await import('./neutral-detail.test-fixtures');
 const {activateSavedPlaceCardDetailExternal} = await import('./state');
 const response = personalDetailFixture();
 const start = startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(3), {cardId: response.detail.card.id, principalEpoch: 3});
 const state = completeSavedPlaceCardDetail(start.state, {fence: start.state.activeRequest!.fence, result: admitClientDetailIdentity(response, response.detail.card.id), completedAtEpochMs: 1000, presentation: {placeProfile: 'NAVER_V1'}}).state;
 const body = state.presentation!; expect(body.providerMapAction).toBeUndefined();
 expect(body.directionsAction).toMatchObject({id: 'OPEN_NAVER_MAP', label: '네이버 지도에서 검색', naver: {mode: 'SEARCH'}});
 if (body.directionsAction.id !== 'OPEN_NAVER_MAP') throw new Error('Expected Naver');
 expect(activateSavedPlaceCardDetailExternal(state, body.directionsAction).effect).toMatchObject({type: 'OPEN_VERIFIED_EXTERNAL_URL', url: body.directionsAction.url});
 expect(activateSavedPlaceCardDetailExternal(state, {...body.directionsAction, url: 'https://map.naver.com/p/search/other'}).effect).toBeNull();
});

it('keeps TikTok detail exact and requires explicit opt-in decoding', () => {
  const legacy = detail();
  const place = legacy.detail;
  const url = 'https://www.tiktok.com/@pinpop/photo/12345';
  const photo = {id: '70000000-0000-4000-8000-000000000002', platform: 'TIKTOK', url,
    comparison: null, contentType: 'PHOTO', previewUrl: 'https://p16-common-sign.tiktokcdn.com/preview?signature=1'};
  const raw = {...legacy, schemaVersion: 'saved-place-detail.tiktok.v1',
    sourceInformation: {sourceUrl: url, summary: '카페', displayTexts: []},
    detail: {...place, sources: {count: 2, hasMore: false, items: [...place.sources.items, photo]}}};
  expect(parseTikTokSavedPlaceDetail(raw, place.card.id)).toEqual(raw);
  const path = '/api/v2/saved-place-card-details/' + place.card.id;
  const direct = {schemaVersion: 'saved-place-detail-enriched.tiktok.v1', detail: raw, enrichment: null, freshness: null};
  const review = {...direct, schemaVersion: 'saved-place-detail-enriched.tiktok.v2'};
  const tuple = [place.card.id, path, place.place.dataEpoch] as const;
  expect(parseTikTokNaverDirectSavedPlaceDetail(JSON.stringify(direct), ...tuple).detail).toEqual(raw);
  expect(parseTikTokNaverReviewSavedPlaceDetail(JSON.stringify(review), ...tuple).detail).toEqual(raw);
  expect(() => parseNaverDirectSavedPlaceDetail(JSON.stringify(direct), ...tuple)).toThrow();
  expect(() => parseNaverReviewSavedPlaceDetail(JSON.stringify(review), ...tuple)).toThrow();
  expect(() => parseNeutralSavedPlaceDetail(raw, place.card.id)).toThrow();
  expect(() => parseTikTokSavedPlaceDetail(legacy, place.card.id)).toThrow();
  for (const invalid of [
    {...photo, url: 'https://vt.tiktok.com/code'},
    {...photo, contentType: 'VIDEO'},
    {...photo, previewUrl: 'https://p16-common-sign.tiktokcdn.com.example.net/preview'},
    {...photo, rawCaption: 'extra'},
    {...place.sources.items[0], previewUrl: null},
  ]) {
    expect(() => parseTikTokSavedPlaceDetail({...raw, detail: {...place,
      sources: {count: 1, hasMore: false, items: [invalid]}}}, place.card.id)).toThrow();
  }
});
