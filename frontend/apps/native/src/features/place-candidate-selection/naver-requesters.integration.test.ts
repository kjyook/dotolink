import {describe, it, expect, vi} from 'vitest';
import {parsePublicNeutralCandidate} from '@pinpop/shared';
import {NativeMapSearchVisitRequester} from '../auth/map-search-visit-request';
import {NativeMapSearchSession} from '../map/map-search-controller';
import {AuthenticatedNativeCourseScheduleRequester} from '../auth/course-schedule-request/request';
import {prepareNativeCourseMutation} from '../auth/course-schedule-request/contract';
import courseWire from '../../../../../packages/shared/src/saved-place-course/fixtures/neutral-course-wire.json';
const epoch = '10000000-0000-4000-8000-000000000001', searchId = '20000000-0000-4000-8000-000000000001', key = '30000000-0000-4000-8000-000000000001', cardId = '40000000-0000-4000-8000-000000000001';
const token = 'pp_at_v1.'+'A'.repeat(43), proof = 'ppsp1.test.AAAAAAAAAAAAAAAA.'+'A'.repeat(24);
function poi() {return parsePublicNeutralCandidate({candidateId: 'observation-1', sourceEntryId: null, name: '헤이트커피', providerCategoryRaw: null,
  libraryCategory: 'OTHER', categoryPolicyVersion: 'saved-place-library-category.v2', roadAddress: '대구 중구 교동 1', lotAddress: null,
  regionMatch: 'UNVERIFIABLE', floorUnitMatch: {floor: 'UNVERIFIABLE', unit: 'NOT_CONSTRAINED'}, coordinate: {lat: 35.87, lng: 128.6, kind: 'NAVER_POI'}, externalAlias: null, websiteUrl: null, observedPlaceUrl: null,
  savedCardId: null, identitySelection: 'NEW', identityOptions: [],
  mapAction: {provider: 'NAVER', mode: 'SEARCH', provenance: 'NAME_ADDRESS', url: 'https://map.naver.com/p/search/'+encodeURIComponent('헤이트커피 대구 중구 교동 1')},
  placeId: '592e3147-99a1-5b88-bf1b-0fd02df7bdfc', identityScheme: 'NAVER_LOCAL_PUBLIC_V1', mapActionEvidenceKind: 'NAVER_LOCAL', evidenceKind: 'NAVER_LOCAL', observationDigest: 'a'.repeat(64), rightsProfileId: 'fixture-1', dataEpoch: epoch});}
function response(value: unknown, status = 200) {const body = JSON.stringify(value); return new Response(body, {status, headers: {'Content-Type': status >= 200 && status < 300 ? 'application/json' : 'application/problem+json', 'Content-Length': String(new TextEncoder().encode(body).length), 'Cache-Control': 'private, no-store, max-age=0', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff'}});}
it('sends original signed MAP observation through explicit identity, proof and from-map with canonical coordinates', async () => {
  const candidate = poi();
  const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(response({schemaVersion: 'map-search.v3', profile: 'NAVER_V1', dataEpoch: epoch, searchId, status: 'FOUND', results: [candidate], selectionProof: proof, expiresAt: '2099-01-01T00:00:00Z'}))
    .mockResolvedValueOnce(response({saveProof: proof, selectedCandidateIds: [candidate.candidateId], expiresAt: '2099-01-01T00:00:00Z'}))
    .mockResolvedValueOnce(response({schemaVersion: 'map-save.v3', dataEpoch: epoch, cardId, outcome: 'CREATED', revision: 3, placeId: candidate.placeId, identityScheme: candidate.identityScheme}));
  const requester = new NativeMapSearchVisitRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
  const authResult = async <T,>(operation: Promise<T | {kind: 'auth'}>): Promise<Exclude<T, {kind: 'auth'}> | {kind: 'auth-required'}> => {const r = await operation; return (r as {kind: string}).kind === 'auth' ? {kind: 'auth-required'} : r as Exclude<T, {kind: 'auth'}>;};
  const changed = vi.fn();
  const session = new NativeMapSearchSession(4, {epoch: () => 4, now: Date.now, key: async () => key, changed,
    search: (query, signal) => authResult(requester.search(token, query, signal)), selectionProof: (body, signal) => authResult(requester.selectionProof(token, body, signal)),
    save: (body, retryKey, signal) => authResult(requester.save(token, body, retryKey, signal, epoch))});
  session.activate(true); session.input('헤이트커피'); await session.search(); session.select(candidate.candidateId);
  expect(session.snapshot().selected).toMatchObject({kind: 'NAVER_PLACE', longitude: 128.6, latitude: 35.87});
  await session.save(); expect(session.snapshot().identityCandidate).toBeNull();
  await vi.waitFor(() => expect(session.snapshot().savePhase).toBe('success')); expect(changed).toHaveBeenCalledOnce();
  expect(fetcher.mock.calls.map(([url]) => new URL(String(url)).pathname)).toEqual(['/api/v3/map-place-searches', '/api/v3/place-selection-proofs', '/api/v3/saved-place-cards/from-map']);
  const composition = JSON.parse(String(fetcher.mock.calls[1]?.[1]?.body)); expect(composition).toMatchObject({selectionContext: {kind: 'MAP_SEARCH', requestId: searchId}, mapSearchSelectionProof: proof, selections: [{candidateId: candidate.candidateId}]});
  expect(JSON.parse(String(fetcher.mock.calls[2]?.[1]?.body))).toMatchObject({saveProof: proof, selectedCandidateIds: [candidate.candidateId], identityChoices: []});
  for (const [, init] of fetcher.mock.calls) {const headers = new Headers(init?.headers); expect(headers.get('Authorization')).toBe('Bearer '+token); expect(headers.get('X-PinPop-Place-Contract')).toBe('neutral-v2');}
  expect(new Headers(fetcher.mock.calls[2]?.[1]?.headers).get('Idempotency-Key')).toBe(key); session.dispose();
});
it('keeps an address-only focus out of proof and storage and preserves the coordinate pair', async () => {
  const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(response({schemaVersion: 'map-search.v3', profile: 'NAVER_V1', dataEpoch: epoch, searchId, status: 'FOUND', selectionProof: null, expiresAt: null,
    results: [{kind: 'ADDRESS', resultId: 'address-1', displayName: '주소 위치', address: '대구 중구 교동 1', coordinate: {lat: 35.87, lng: 128.6, kind: 'ADDRESS_GEOCODE'}, mapAction: {provider: 'NAVER', mode: 'COORDINATE', provenance: 'ADDRESS_GEOCODE', url: 'https://map.naver.com/p?c=128.6,35.87'}, dataEpoch: epoch}]}));
  const requester = new NativeMapSearchVisitRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
  const session = new NativeMapSearchSession(4, {epoch: () => 4, now: Date.now, key: vi.fn(), changed: vi.fn(),
    search: async (query, signal) => {const r = await requester.search(token, query, signal); return r.kind === 'auth' ? {kind: 'auth-required'} : r;}, save: vi.fn()});
  session.activate(true); session.input('대구 중구 교동 1'); await session.search(); session.select('address-1'); await session.save();
  expect(session.snapshot().selected).toMatchObject({kind: 'ADDRESS', longitude: 128.6, latitude: 35.87}); expect(fetcher).toHaveBeenCalledOnce(); session.dispose();
});
it('returns typed upstream authentication diagnosis without treating it as PinPop authentication or retrying', async () => {
  const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(response({type: 'https://pinpop.example/problems/place-resolution', title: 'Place request failed', status: 503,
    code: 'PLACE_PROVIDER_UNAVAILABLE', retryable: false, diagnostic: {schemaVersion: 'place-provider-diagnostic.v1', stage: 'NAVER_LOCAL', code: 'AUTHENTICATION_FAILED', retryable: false}}, 503));
  const requester = new NativeMapSearchVisitRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
  expect(await requester.search(token, '헤이트커피', new AbortController().signal)).toMatchObject({kind: 'problem', problem: {code: 'PLACE_PROVIDER_UNAVAILABLE', diagnostic: {code: 'AUTHENTICATION_FAILED'}, retryable: false}}); expect(fetcher).toHaveBeenCalledOnce();
});
it('uses neutral legacy-URI course reads and mutation receipts with OTHER present, without category group codes', async () => {
  const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(response(courseWire.detail)).mockResolvedValueOnce(response(courseWire.receipts[0], 201));
  const requester = new AuthenticatedNativeCourseScheduleRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
  const result = await requester.read(token, {kind: 'course', courseId: courseWire.detail.courseId}, new AbortController().signal);
  expect(result).toMatchObject({kind: 'success', value: {schemaVersion: 'saved-place-course.neutral.v2'}});
  if (result.kind !== 'success') throw new Error('Expected course');
  expect(result.value.stops.some(stop => stop.availability === 'ACTIVE' && 'libraryCategory' in stop.place && stop.place.libraryCategory === 'OTHER')).toBe(true);
  const snapshot = prepareNativeCourseMutation({action: 'CREATE_COURSE', body: {name: '내 코스', cardIds: courseWire.detail.stops.map(stop => stop.cardId)}}, key, 'neutral-v2');
  expect(await requester.mutate(token, snapshot, new AbortController().signal)).toMatchObject({kind: 'success', value: {schemaVersion: 'saved-place-course.neutral.v2', action: 'CREATE_COURSE'}});
  for (const [, init] of fetcher.mock.calls) expect(new Headers(init?.headers).get('X-PinPop-Place-Contract')).toBe('neutral-v2');
});

it.each(['ADDRESS_ONLY', 'NAMED'] as const)('keeps an explicit user decision for a single %s recovered candidate', async identityKind => {
  const {parseNeutralExtractionSelection} = await import('@pinpop/shared/extraction-job');
  const {projectNaverPlaceRow, createInitialCandidateChoices} = await import('@pinpop/shared');
  const {naverFixtureSelection} = await import('../extraction-jobs/naver-job.test-fixtures');
  const original = parseNeutralExtractionSelection(naverFixtureSelection).places[0]!;
  const place = {...original, identityKind,
    placeName: identityKind === 'ADDRESS_ONLY' ? {value: null, warningCodes: []} : original.placeName,
    recovery: {reason: 'NEEDS_USER_INPUT' as const, nextAction: 'SELECT' as const}, lookup: {...original.lookup, candidates: original.lookup.candidates.map(candidate => ({...candidate,regionMatch:'UNVERIFIABLE' as const, floorUnitMatch:{floor:'NOT_CONSTRAINED' as const,unit:'NOT_CONSTRAINED' as const}}))}};
  const row = projectNaverPlaceRow(place);
  const {createPlaceCandidateSelectionState} = await import('./selection-state');
  expect(createPlaceCandidateSelectionState([row], [place])).toEqual({'pc-1':null});
  expect(row.state).toBe('NEEDS_CHOICE');
  expect(createInitialCandidateChoices([row])).toEqual({'pc-1': null});
  expect(row.candidates).toHaveLength(1);
});

it('rejects a legacy ambiguous candidate in a current search before proof or storage', async () => {
  const original=poi();const invalid={...original,identitySelection:'CHOOSE_EXISTING_OR_NEW',identityOptions:[{placeId:key,cardId,revision:2,name:original.name,address:original.roadAddress}]};
  const fetcher=vi.fn<typeof fetch>().mockResolvedValue(response({schemaVersion:'map-search.v3',profile:'NAVER_V1',dataEpoch:epoch,searchId,status:'FOUND',results:[invalid],selectionProof:proof,expiresAt:'2099-01-01T00:00:00Z'}));
  const requester=new NativeMapSearchVisitRequester({apiOrigin:'https://api.pinpop.example',fetch:fetcher as typeof fetch,placeProfile:'NAVER_V1'});
  expect(await requester.search(token,'헤이트커피',new AbortController().signal)).toEqual({kind:'transport'});expect(fetcher).toHaveBeenCalledOnce();
});
