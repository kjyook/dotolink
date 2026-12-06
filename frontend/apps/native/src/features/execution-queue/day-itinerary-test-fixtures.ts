import { vi } from 'vitest';
import legacy from '../../../../../packages/shared/src/saved-place-course/fixtures/neutral-course-wire.json';
import { parseDayItineraryDetail, type DayRecommendationResponse, type DayRecommendationItem, type DayItineraryDetail } from '@pinpop/shared/day-itinerary';
import type { PublicNeutralCandidate } from '@pinpop/shared';
import type { NativeDayController, NativeDayPort } from './day-itinerary-controller';

export const DAY_NOW = Date.parse('2026-11-14T01:00:00Z'), DAY_TODAY = '2026-11-14', DAY_EPOCH = legacy.schedule.dataEpoch;
export const DAY_PROOF = 'ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA';
export const DAY_CONTEXT = {searchId: '10000000-0000-4000-8000-000000000001', selectionProof: DAY_PROOF, expiresAt: '2026-11-15T10:00:00Z', dataEpoch: DAY_EPOCH};
export const dayCandidate = (index = 1): PublicNeutralCandidate => ({candidateId: 'naver-' + index, sourceEntryId: null, name: '성수 책방 ' + index,
  providerCategoryRaw: '서점', libraryCategory: 'OTHER', categoryPolicyVersion: 'saved-place-library-category.v2', roadAddress: '서울 성동구 성수동', lotAddress: null,
  regionMatch: 'MATCHED', floorUnitMatch: {floor: 'NOT_CONSTRAINED', unit: 'NOT_CONSTRAINED'}, coordinate: null,
  externalAlias: null, websiteUrl: null, observedPlaceUrl: null, savedCardId: null, identitySelection: 'NEW', identityOptions: [],
  mapAction: {provider: 'NAVER', mode: 'SEARCH', provenance: 'NAME_ADDRESS', url: 'https://map.naver.com/p/search/' + encodeURIComponent('성수 책방 ' + index + ' 서울 성동구 성수동')},
  evidenceKind: 'NAVER_LOCAL', observationDigest: 'a'.repeat(64), rightsProfileId: 'naver-place-v1', dataEpoch: DAY_EPOCH,
  placeId: '00000000-0000-5000-8000-' + String(index).padStart(12, '0'), identityScheme: 'NAVER_LOCAL_PUBLIC_V1', mapActionEvidenceKind: 'NAVER_LOCAL'});
export const ownedDayItem = (index = 0): DayRecommendationItem => ({candidateId: 'owned-' + index, source: 'OWNED', cardId: legacy.schedule.course.stops[index]!.cardId,
  publicPlaceId: null, name: '저장 장소 ' + index, address: '서울 성동구', category: 'OTHER', coordinate: null, reason: '쉬어가기 좋아요.', businessHoursStatus: 'UNCONFIRMED', naverCandidate: null, searchContextId: null});
export const externalDayItem = (index = 1): DayRecommendationItem => ({...ownedDayItem(), candidateId: 'naver-' + index, source: 'NAVER', cardId: null,
  publicPlaceId: dayCandidate(index).placeId, name: dayCandidate(index).name, naverCandidate: dayCandidate(index), searchContextId: DAY_CONTEXT.searchId});
export const dayResponse = (items: readonly DayRecommendationItem[] = [ownedDayItem(), ownedDayItem(1)]): DayRecommendationResponse => ({
  schemaVersion: 'pinpop-day-recommendation.v1', dataEpoch: DAY_EPOCH, status: 'READY', kind: 'DAY_ITINERARY', scope: 'ALL_PLACES', items,
  timetable: {startTime: '10:00', endTime: '18:00', stops: items.map((item, i) => ({candidateId: item.candidateId, arrivalTime: `${10 + i}:00`, stayMinutes: 30, travelMinutesToNext: i === items.length - 1 ? 0 : 15}))},
  issues: [], searchContexts: items.some(item => item.source === 'NAVER') ? [DAY_CONTEXT] : []});
export function dayDetail(): DayItineraryDetail {
  const schedule = {...legacy.schedule, plannedForDate: DAY_TODAY, startTime: '10:00', course: {...legacy.schedule.course, stops: legacy.schedule.course.stops.slice(0, 2)}};
  return parseDayItineraryDetail({schemaVersion: 'pinpop-day-itinerary-detail.v1', kind: 'DAY_ITINERARY', schedule,
    timetable: {version: 1, stops: schedule.course.stops.map((stop, i) => ({cardId: stop.cardId, arrivalTime: `${10 + i}:00`, stayMinutes: 30, travelMinutesToNext: i ? 0 : 15}))}});
}
export function nativeDayFixture(Controller: typeof NativeDayController) {
  const store = {owner: 'owner:1', now: DAY_NOW, detail: dayDetail(), next: dayResponse(), key: 0};
  const recommend = vi.fn<NativeDayPort['recommend']>(async () => ({kind: 'success', value: store.next}));
  const read = vi.fn<NativeDayPort['read']>(async () => ({kind: 'success', value: store.detail}));
  const save = vi.fn<NativeDayPort['save']>(async body => ({kind: 'success', value: {schemaVersion: 'map-save.v3', dataEpoch: DAY_EPOCH,
    cardId: '30000000-0000-4000-8000-' + body.selectedCandidateIds[0]!.replace(/\D/g, '').padStart(12, '0'), outcome: 'CREATED', revision: 1,
    placeId: dayCandidate(Number(body.selectedCandidateIds[0]!.replace(/\D/g, ''))).placeId, identityScheme: 'NAVER_LOCAL_PUBLIC_V1'}}));
  const mutate = vi.fn<NativeDayPort['mutate']>(async (snapshot, _signal, dispatched) => {dispatched(); return {kind: 'success', value: {
    schemaVersion: 'pinpop-day-itinerary-mutation.v1', dataEpoch: DAY_EPOCH, action: snapshot.action,
    result: {courseId: store.detail.schedule.course.courseId, scheduleId: store.detail.schedule.scheduleId, revision: snapshot.expectedRevision === null ? 1 : snapshot.expectedRevision + 1}}};});
  const proof = vi.fn<NativeDayPort['proof']>(async body => ({kind: 'success', value: {saveProof: DAY_PROOF, selectedCandidateIds: (body as {selections: {candidateId: string}[]}).selections.map(p => p.candidateId), expiresAt: DAY_CONTEXT.expiresAt}}));
  const search = vi.fn<NativeDayPort['search']>(async () => ({kind: 'success', value: {schemaVersion: 'map-search.v3', profile: 'NAVER_V1', dataEpoch: DAY_EPOCH,
    searchId: DAY_CONTEXT.searchId, status: 'FOUND', results: [dayCandidate()], selectionProof: DAY_PROOF, expiresAt: DAY_CONTEXT.expiresAt}}));
  const port: NativeDayPort = {owner: () => store.owner, epoch: () => DAY_EPOCH, available: () => true, now: () => store.now, today: () => DAY_TODAY,
    recommend, read, save, mutate, proof, search, key: async () => '20000000-0000-4000-8000-' + String(++store.key).padStart(12, '0')};
  const saved = vi.fn(), controller = new Controller(port, () => undefined, saved); controller.setContext(true);
  controller.input({scope: 'ALL_PLACES'});
  return {store, port, saved, controller, recommend, read, save, mutate, proof, search};
}
