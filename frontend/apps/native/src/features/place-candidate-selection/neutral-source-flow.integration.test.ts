import {beforeEach, afterEach, describe, it, expect, vi} from 'vitest';
import {parsePublicNeutralCandidate, projectNaverCandidate, type ClientPlaceRow} from '@pinpop/shared';
import {hooks} from '../map/native-sheet-test-support';
vi.mock('react', async original => ({...await original<typeof import('react')>(),
  useState: (value: unknown) => hooks.useState(value), useRef: (value: unknown) => hooks.useRef(value),
  useEffect: (effect: () => void, deps: unknown[]) => hooks.useEffect(effect, deps),
  useLayoutEffect: (effect: () => void, deps: unknown[]) => hooks.useEffect(effect, deps),
  useCallback: (value: unknown, deps: unknown[]) => hooks.useMemo(() => value, deps)}));
vi.mock('expo/fetch', () => ({fetch: vi.fn()}));
vi.mock('../auth', () => ({AuthenticatedNativeSavedPlaceCardRequestAborted: class extends Error {}}));
import {useNeutralSourceSave} from './use-neutral-source-save';
import {NativeSavedPlaceSaveController} from './saved-place-save-controller';
import {NativeMapSearchVisitRequester} from '../auth/map-search-visit-request';
const epoch = '10000000-0000-4000-8000-000000000001', job = '20000000-0000-4000-8000-000000000001';
const placeId = '592e3147-99a1-5b88-bf1b-0fd02df7bdfc', cardId = '40000000-0000-4000-8000-000000000001', key = '50000000-0000-4000-8000-000000000001';
const proof = 'ppsp1.test.AAAAAAAAAAAAAAAA.'+'A'.repeat(24), url = 'https://www.instagram.com/p/ABCDE/', token = 'pp_at_v1.'+'A'.repeat(43);
function candidate(i: number, manual: boolean) {return parsePublicNeutralCandidate({candidateId: `candidate-${i}`, sourceEntryId: manual ? null : `pc-${i}`, name: '헤이트커피', providerCategoryRaw: '음식점>카페', libraryCategory: 'CAFE', categoryPolicyVersion: 'saved-place-library-category.v2', roadAddress: '대구 중구 교동 1', lotAddress: null, regionMatch: 'UNVERIFIABLE', floorUnitMatch: {floor: 'CONFLICTED', unit: 'UNVERIFIABLE'}, coordinate: null, externalAlias: null, websiteUrl: null, observedPlaceUrl: null, savedCardId: cardId, identitySelection: 'EXACT', identityOptions: [], mapAction: {provider: 'NAVER', mode: 'SEARCH', provenance: 'NAME_ADDRESS', url: 'https://map.naver.com/p/search/'+encodeURIComponent('헤이트커피 대구 중구 교동 1')}, placeId, identityScheme: 'NAVER_LOCAL_PUBLIC_V1', mapActionEvidenceKind: 'NAVER_LOCAL', evidenceKind: 'NAVER_LOCAL', observationDigest: 'a'.repeat(64), rightsProfileId: 'fixture-1', dataEpoch: epoch});}
function response(value: unknown) {const body = JSON.stringify(value); return new Response(body, {headers: {'Content-Type': 'application/json', 'Content-Length': String(new TextEncoder().encode(body).byteLength), 'Cache-Control': 'private, no-store', Pragma: 'no-cache', 'X-Content-Type-Options': 'nosniff'}});}
beforeEach(() => hooks.reset()); afterEach(() => hooks.reset());
describe('actual Native source identity -> proof -> description -> authenticated batch flow', () => {
  it.each([1, 10])('keeps %i AUTO/MANUAL observations and independent choices in one ordered save', async count => {
    const candidates = Array.from({length: count}, (_, i) => candidate(i+1, count > 1 && i === count-1));
    const ids = candidates.map(c => c.candidateId);
    const items = ids.map(candidateId => ({candidateId, placeId, identityScheme: 'NAVER_LOCAL_PUBLIC_V1', action: 'CHOOSE', expectedCardId: cardId, expectedRevision: 2,
      existingInformation: {sourceUrl: 'https://www.instagram.com/p/OLDER/', summary: '기존 설명', displayTexts: []},
      incomingInformation: {sourceUrl: url, summary: '새 설명', displayTexts: []}}));
    const fetcher = vi.fn<typeof fetch>().mockResolvedValueOnce(response({saveProof: proof, selectedCandidateIds: ids, expiresAt: '2099-01-01T00:00:00Z'}))
      .mockResolvedValueOnce(response({schemaVersion: 'saved-place-source-information-comparison.v3', dataEpoch: epoch, items}))
      .mockResolvedValueOnce(response({schemaVersion: 'saved-place-card-batch.v4', dataEpoch: epoch, items: ids.map((_, selectionIndex) => ({selectionIndex, cardId, outcome: 'SOURCE_ATTACHED', revision: 3, placeId, identityScheme: 'NAVER_LOCAL_PUBLIC_V1'}))}));
    const requester = new NativeMapSearchVisitRequester({apiOrigin: 'https://api.pinpop.example', fetch: fetcher as typeof fetch, placeProfile: 'NAVER_V1'});
    const context = () => ({apiBaseUrl: 'https://api.pinpop.example', accessToken: token, placeProfile: 'NAVER_V1' as const, principalEpoch: 3, dataEpoch: epoch, request: fetcher as typeof fetch});
    const controller = new NativeSavedPlaceSaveController({createIdempotencyKey: () => key, currentPrincipalEpoch: () => 3, now: Date.now, request: vi.fn(), neutralContext: context,
      requestNeutral: async (body, signal, frozen) => {const r = await requester.batchSave(token, body, signal, epoch, frozen); return r.kind === 'auth' ? {kind: 'auth-required'} : r;}});
    const rows: ClientPlaceRow[] = candidates.map((c, i) => ({placeContextId: `pc-${i+1}`, captionPlaceName: c.name, addressHint: null, state: 'NEEDS_CHOICE', retryable: false, candidates: [projectNaverCandidate(c)]}));
    const input: Parameters<typeof useNeutralSourceSave>[0] = {enabled: true, generation: 'owner-3', sourceUrl: url,
      selectionContext: {kind: 'SOURCE_RESULT', jobId: job, resultRevision: 3}, baseSaveProof: proof, rows,
      selections: Object.fromEntries(rows.map((r, i) => [r.placeContextId, ids[i]!])),
      manualSelections: count > 1 ? [{rowKey: `pc-${count}`, candidate: candidates[count-1]!, searchProof: proof, expiresAt: '2099-01-01T00:00:00Z', sourceContext: {jobId: job, resultRevision: 3, placeContextId: `pc-${count}`}}] : [],
      requestContext: context, onSave: body => controller.startNeutral(body)};
    let flow!: ReturnType<typeof useNeutralSourceSave>;
    const render = () => hooks.render(() => {flow = useNeutralSourceSave(input); return null;}); render();
    await flow.begin(); render(); expect(flow.identity).toBeNull();
    await vi.waitFor(() => {render(); expect(flow.comparison?.position).toBe(1);});
    expect(fetcher).toHaveBeenCalledTimes(2); flow.apply(); expect(fetcher).toHaveBeenCalledTimes(2);
    for (let i = 0; i < count; i++) {expect(flow.comparison?.selected).toBeNull(); flow.select(i % 2 === 0 ? 'KEEP_EXISTING' : 'USE_INCOMING'); render(); flow.apply(); render();}
    await vi.waitFor(() => expect(controller.snapshot().phase).toBe('succeeded'));
    expect(fetcher.mock.calls.map(([target]) => new URL(String(target)).pathname)).toEqual(['/api/v3/place-selection-proofs', '/api/v3/saved-place-cards/source-information-comparisons', '/api/v3/saved-place-cards/batch']);
    const composition = JSON.parse(String(fetcher.mock.calls[0]?.[1]?.body)); expect(composition.selections.map((s: {candidateId: string}) => s.candidateId)).toEqual(ids);
    if (count === 10) {expect(composition.selections[9]).toMatchObject({origin: 'MANUAL', sourceContext: {jobId: job, resultRevision: 3, placeContextId: 'pc-10'}}); expect(composition.manualSearchProofs).toEqual([proof]);}
    const saved = JSON.parse(String(fetcher.mock.calls[2]?.[1]?.body)); expect(saved.selections.map((s: {candidateId: string}) => s.candidateId)).toEqual(ids);
    expect(saved.selections.map((s: {identityChoice: unknown}) => s.identityChoice)).toEqual(ids.map(() => undefined));
    expect(saved.selections.map((s: {sourceInformationChoice: {decision: string}}) => s.sourceInformationChoice.decision)).toEqual(ids.map((_, i) => i % 2 === 0 ? 'KEEP_EXISTING' : 'USE_INCOMING'));
    expect(saved.idempotencyKey).toBe(key); controller.cancel();
  });
});
