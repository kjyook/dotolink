import {describe, it, expect} from 'vitest';
import {parseNeutralCandidate, projectNaverCandidate, type ClientPlaceRow} from '@pinpop/shared';
import {collectNeutralSourceRows, composeNeutralSource, neutralSourceBatch} from './neutral-source-save';
const epoch = '10000000-0000-4000-8000-000000000001', job = '20000000-0000-4000-8000-000000000001';
const proof = 'ppsp1.test.AAAAAAAAAAAAAAAA.' + 'A'.repeat(24), url = 'https://www.instagram.com/p/ABCDE/';
const option = {placeId: '30000000-0000-4000-8000-000000000001', cardId: '40000000-0000-4000-8000-000000000001', revision: 2, name: '기존 카페', address: '대구 중구 교동 1'};
function candidate(i: number, choose = false) {return parseNeutralCandidate({candidateId: `candidate-${i}`, sourceEntryId: `pc-${i}`, name: '헤이트커피',
  providerCategoryRaw: '음식점>카페', libraryCategory: 'CAFE', categoryPolicyVersion: 'saved-place-library-category.v2', roadAddress: '대구 중구 교동 1', lotAddress: null,
  regionMatch: 'UNVERIFIABLE', floorUnitMatch: {floor: 'CONFLICTED', unit: 'UNVERIFIABLE'}, coordinate: i === 1 ? null : {lat: 35.87, lng: 128.6, kind: 'NAVER_POI'},
  externalAlias: null, websiteUrl: null, observedPlaceUrl: null, savedCardId: null, identitySelection: choose ? 'CHOOSE_EXISTING_OR_NEW' : 'NEW', identityOptions: choose ? [option] : [],
  mapAction: {provider: 'NAVER', mode: 'SEARCH', provenance: 'NAME_ADDRESS', url: 'https://map.naver.com/p/search/' + encodeURIComponent('헤이트커피 대구 중구 교동 1')},
  evidenceKind: 'NAVER_LOCAL', observationDigest: 'a'.repeat(64), rightsProfileId: 'fixture-1', dataEpoch: epoch});}
function row(i: number, choose = false): ClientPlaceRow {return {placeContextId: `pc-${i}`, captionPlaceName: '카페', addressHint: null, state: 'NEEDS_CHOICE', retryable: false, candidates: [projectNaverCandidate(candidate(i, choose))]};}
describe('Native Naver ordered proof and description preparation', () => {
  it.each([1, 10])('keeps all %i selected original candidate/source IDs in displayed order', count => {
    const rows = Array.from({length: count}, (_, i) => row(i + 1));
    const selection = Object.fromEntries(rows.map((r, i) => [r.placeContextId, `candidate-${i+1}`]));
    const ordered = collectNeutralSourceRows(rows, selection, []);
    const composition = composeNeutralSource(url, {kind: 'SOURCE_RESULT', jobId: job, resultRevision: 3}, proof, ordered, {});
    expect(composition.selections.map(s => s.candidateId)).toEqual(Object.values(selection));
    const items = composition.selections.map(s => ({candidateId: s.candidateId, action: 'NEW' as const, expectedCardId: null, expectedRevision: null, existingInformation: null, incomingInformation: null}));
    const batch = neutralSourceBatch(url, ordered, {saveProof: proof, selectedCandidateIds: Object.values(selection), expiresAt: '2026-10-20T00:00:00Z'}, items, {}, {});
    expect(batch.selections.map(s => s.origin)).toEqual(Array(count).fill('NAVER_VERIFIED'));
    expect(() => neutralSourceBatch(url, ordered, {saveProof: proof, selectedCandidateIds: ['tampered'], expiresAt: '2026-10-20T00:00:00Z'}, items, {}, {})).toThrow();
  });
  it('requires identity choice before proof, independently of the later description decision', () => {
    const rows = [row(1, true)]; const ordered = collectNeutralSourceRows(rows, {'pc-1': 'candidate-1'}, []);
    const compose = (choices: Parameters<typeof composeNeutralSource>[4]) => composeNeutralSource(url, {kind: 'SOURCE_RESULT', jobId: job, resultRevision: 3}, proof, ordered, choices);
    expect(() => compose({})).toThrow(); expect(() => compose({'candidate-1': {kind: 'EXISTING', ...option, expectedRevision: 99}})).toThrow();
    const identities = {'candidate-1': {kind: 'EXISTING' as const, placeId: option.placeId, cardId: option.cardId, expectedRevision: option.revision}};
    expect(compose(identities).selections[0]?.identityChoice).toEqual(identities['candidate-1']);
    const items = [{candidateId: 'candidate-1', action: 'CHOOSE' as const, expectedCardId: option.cardId, expectedRevision: 2, existingInformation: null, incomingInformation: null}];
    const issued = {saveProof: proof, selectedCandidateIds: ['candidate-1'], expiresAt: '2026-10-20T00:00:00Z'};
    expect(() => neutralSourceBatch(url, ordered, issued, items, identities, {})).toThrow();
    expect(neutralSourceBatch(url, ordered, issued, items, identities, {'candidate-1': 'KEEP_EXISTING'}).selections[0]).toMatchObject({identityChoice: identities['candidate-1'], sourceInformationChoice: {decision: 'KEEP_EXISTING'}});
  });
  it('retains manual search proof/context and rejects 11 selected rows or duplicate observations', () => {
    const original = candidate(1); const manual = {...candidate(2), sourceEntryId: null};
    const rows = [row(1), {...row(2), candidates: [projectNaverCandidate(manual)]}];
    const ordered = collectNeutralSourceRows(rows, {'pc-1': original.candidateId, 'pc-2': manual.candidateId}, [{rowKey: 'pc-2', candidate: manual, searchProof: proof, expiresAt: '2026-10-20T00:00:00Z', sourceContext: {jobId: job, resultRevision: 3, placeContextId: 'pc-2'}}]);
    const composition = composeNeutralSource(url, {kind: 'SOURCE_RESULT', jobId: job, resultRevision: 3}, proof, ordered, {});
    expect(composition.manualSearchProofs).toEqual([proof]); expect(composition.selections.map(s => s.origin)).toEqual(['AUTO', 'MANUAL']);
    expect(composition.selections[1]?.sourceContext).toEqual({jobId: job, resultRevision: 3, placeContextId: 'pc-2'});
    expect(() => collectNeutralSourceRows(Array.from({length: 11}, (_, i) => row(i+1)), Object.fromEntries(Array.from({length: 11}, (_, i) => [`pc-${i+1}`, `candidate-${i+1}`])), [])).toThrow();
  });
});
