import {describe, it, expect, vi} from 'vitest';
import {NativeSavedPlaceSaveController} from './saved-place-save-controller';
import {NativeMapSearchVisitRequester} from '../auth/map-search-visit-request';
vi.mock('../auth', () => ({AuthenticatedNativeSavedPlaceCardRequestAborted: class extends Error {}}));
const epoch = '10000000-0000-4000-8000-000000000001', key = '20000000-0000-4000-8000-000000000001', cardId = '30000000-0000-4000-8000-000000000001';
const proof = 'ppsp1.test.AAAAAAAAAAAAAAAA.' + 'A'.repeat(24);
const request = () => ({url: 'https://www.instagram.com/p/ABCDE/', saveProof: proof, selections: [{origin: 'NAVER_VERIFIED' as const, candidateId: 'candidate-1', sourceInformationChoice: {expectedCardId: null, expectedRevision: null, decision: 'AUTO' as const}}]});
function receipt() {const value = {schemaVersion: 'saved-place-card-batch.v4', dataEpoch: epoch, items: [{selectionIndex: 0, cardId, outcome: 'CREATED', revision: 1, placeId: '592e3147-99a1-5b88-bf1b-0fd02df7bdfc', identityScheme: 'NAVER_LOCAL_PUBLIC_V1'}]}; const body = JSON.stringify(value);
  return new Response(body, {status: 200, headers: {'Content-Type': 'application/json', 'Content-Length': String(body.length), 'Cache-Control': 'private, no-store', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff'}});}
it('reuses the exact authenticated batch bytes/key after unknown transport and never replaces them with edited selections', async () => {
  const fetcher = vi.fn<typeof fetch>().mockRejectedValueOnce(new Error('lost')).mockResolvedValueOnce(receipt());
  const requester = new NativeMapSearchVisitRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
  const newKey = vi.fn(() => key), body = request();
  const onCardCreated = vi.fn();
  const controller = new NativeSavedPlaceSaveController({createIdempotencyKey: newKey, currentPrincipalEpoch: () => 3, now: Date.now,
    onCardCreated,
    request: vi.fn(), neutralContext: () => ({apiBaseUrl: null, accessToken: null, placeProfile: 'NAVER_V1', dataEpoch: epoch, principalEpoch: 3}),
    requestNeutral: async (input, signal) => {const result = await requester.batchSave('pp_at_v1.'+'A'.repeat(43), input, signal, epoch); return result.kind === 'auth' ? {kind: 'auth-required'} : result;}});
  controller.startNeutral(body); body.selections[0]!.candidateId = 'edited';
  await vi.waitFor(() => expect(controller.snapshot().phase).toBe('retryable-failed'));
  expect(onCardCreated).not.toHaveBeenCalled();
  expect(controller.snapshot().selectionFrozen).toBe(true); controller.startNeutral(request()); controller.retry();
  await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));
  controller.retry();
  expect(onCardCreated).toHaveBeenCalledExactlyOnceWith();
  expect(newKey).toHaveBeenCalledOnce(); expect(fetcher).toHaveBeenCalledTimes(2);
  expect(fetcher.mock.calls[0]?.[1]?.body).toBe(fetcher.mock.calls[1]?.[1]?.body);
  expect(JSON.parse(String(fetcher.mock.calls[1]?.[1]?.body))).toMatchObject({idempotencyKey: key, selections: [{candidateId: 'candidate-1'}]});
  expect(fetcher.mock.calls.every(([url]) => String(url).endsWith('/api/v3/saved-place-cards/batch'))).toBe(true);
});

it('keeps a transactional identity conflict terminal and explains existing-card cleanup without retrying', async () => {
  const send = vi.fn().mockResolvedValue({kind: 'problem', problem: {code: 'IDENTITY_CONFLICT', status: 409, retryable: false}});
  const controller = new NativeSavedPlaceSaveController({createIdempotencyKey: () => key, currentPrincipalEpoch: () => 3, now: Date.now,
    request: vi.fn(), neutralContext: () => ({apiBaseUrl: null, accessToken: null, placeProfile: 'NAVER_V1', dataEpoch: epoch, principalEpoch: 3}), requestNeutral: send});
  controller.startNeutral(request());
  await vi.waitFor(() => expect(controller.snapshot().phase).toBe('terminal-failed'));
  expect(controller.snapshot()).toMatchObject({action: 'recheck', selectionFrozen: false, message: '같은 장소로 보이는 기존 카드가 여러 개 있어요. 보관함에서 기존 카드를 정리해 주세요.'});
  controller.retry();expect(send).toHaveBeenCalledOnce();
});

it('saves a YouTube candidate and a map-only candidate with separate proof purposes and replays just the lost map receipt', async () => {
  const youtube = 'https://www.youtube.com/watch?v=DemoPlace3X';
  const sourceBody = {...request(), url: youtube};
  const mapId = 'map-candidate-1';
  const mapKey = '20000000-0000-4000-8000-000000000002';
  const identity = {placeId: '592e3147-99a1-5b88-bf1b-0fd02df7bdfc', identityScheme: 'NAVER_LOCAL_PUBLIC_V1'};
  const sourceReceipt = {...await receipt().json(), schemaVersion: 'saved-place-card-batch.youtube.v1'};
  const directCard = '30000000-0000-4000-8000-000000000002';
  const source = vi.fn().mockResolvedValue({kind: 'success', value: sourceReceipt});
  const issueMap = vi.fn().mockResolvedValue({kind: 'success', value: {
    saveProof: proof, selectedCandidateIds: [mapId], expiresAt: '2026-11-26T15:00:00Z',
  }});
  const saveMap = vi.fn().mockResolvedValueOnce({kind: 'transport'}).mockResolvedValueOnce({kind: 'success', value: {
    ...identity, schemaVersion: 'map-save.v3', dataEpoch: epoch, cardId: directCard, outcome: 'ALREADY_SAVED', revision: 1,
  }});
  const keys = vi.fn().mockReturnValueOnce(key).mockReturnValueOnce(mapKey);
  const controller = new NativeSavedPlaceSaveController({
    now: () => 1, createIdempotencyKey: keys, currentPrincipalEpoch: () => 3,
    neutralContext: () => ({apiBaseUrl: null, accessToken: null, placeProfile: 'NAVER_V1', dataEpoch: epoch, principalEpoch: 3, youtubeResult: true}),
    request: vi.fn(), requestNeutral: source, requestMapProof: issueMap, requestMapSave: saveMap,
  });
  controller.startNeutral(sourceBody, [{
    expiresAt: '2026-11-26T15:00:00Z',
    composition: {selectionContext: {kind: 'MAP_SEARCH', requestId: epoch}, selections: [{candidateId: mapId}], mapSearchSelectionProof: proof},
  }]);
  await vi.waitFor(() => expect(controller.snapshot()).toMatchObject({phase: 'retryable-failed', outcomeCounts: {total: 1}, selectionFrozen: true}));
  controller.retry();
  await vi.waitFor(() => expect(controller.snapshot()).toMatchObject({phase: 'succeeded', outcomeCounts: {total: 2, created: 1, alreadySaved: 1}}));
  expect(source).toHaveBeenCalledOnce();
  expect(source.mock.calls[0]?.[0]).toMatchObject({url: youtube, idempotencyKey: key});
  expect(source.mock.calls[0]?.[2]).toMatchObject({sourceContract: 'social-v2'});
  expect(issueMap).toHaveBeenCalledOnce();
  expect(issueMap.mock.calls[0]?.[0]).toEqual({
    selectionContext: {kind: 'MAP_SEARCH', requestId: epoch}, selections: [{candidateId: mapId}], mapSearchSelectionProof: proof,
  });
  expect(saveMap.mock.calls.map(([body, idempotencyKey]) => ({body, idempotencyKey}))).toEqual(Array(2).fill({
    body: {saveProof: proof, selectedCandidateIds: [mapId], identityChoices: []}, idempotencyKey: mapKey,
  }));
});
