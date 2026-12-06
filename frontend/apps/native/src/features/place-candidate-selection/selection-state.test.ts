import {describe, it, expect} from 'vitest';
import {parsePublicNeutralCandidate, projectNaverCandidate, type ClientPlaceRow} from '@pinpop/shared';
import {createPlaceCandidateSelectionState, derivePlaceCandidateSelectionCounts, togglePlaceCandidateSelection} from './selection-state';
const epoch='10000000-0000-4000-8000-000000000001', cardId='40000000-0000-4000-8000-000000000001', placeId='592e3147-99a1-5b88-bf1b-0fd02df7bdfc';
function candidate(i: number, manual: boolean) {return parsePublicNeutralCandidate({candidateId: `candidate-${i}`, sourceEntryId: manual ? null : `pc-${i}`, name: '헤이트커피', providerCategoryRaw: '음식점>카페', libraryCategory: 'CAFE', categoryPolicyVersion: 'saved-place-library-category.v2', roadAddress: '대구 중구 교동 1', lotAddress: null, regionMatch: 'UNVERIFIABLE', floorUnitMatch: {floor: 'CONFLICTED', unit: 'UNVERIFIABLE'}, coordinate: null, externalAlias: null, websiteUrl: null, observedPlaceUrl: null, savedCardId: cardId, identitySelection: 'EXACT', identityOptions: [], mapAction: {provider: 'NAVER', mode: 'SEARCH', provenance: 'NAME_ADDRESS', url: 'https://map.naver.com/p/search/'+encodeURIComponent('헤이트커피 대구 중구 교동 1')}, placeId, identityScheme: 'NAVER_LOCAL_PUBLIC_V1', mapActionEvidenceKind: 'NAVER_LOCAL', evidenceKind: 'NAVER_LOCAL', observationDigest: 'a'.repeat(64), rightsProfileId: 'fixture-1', dataEpoch: epoch});}
const sourcePlaces = [{placeContextId:'pc-1',identityKind:'NAMED',recovery:{reason:'NONE'}}];
const value = () => ({...candidate(1, false), floorUnitMatch: {floor: 'NOT_CONSTRAINED' as const, unit: 'NOT_CONSTRAINED' as const}});
const row = (candidates = [projectNaverCandidate(value())]): ClientPlaceRow => ({placeContextId:'pc-1', captionPlaceName:'헤이트커피', addressHint:null, state:'NEEDS_CHOICE', retryable:false, candidates});
describe('Native candidate defaults and toggles', () => {
  it('checks one region-unverified candidate without changing warning, row, or proof observation', () => {
    const rows = [row()]; const before = structuredClone(rows);
    const choices = createPlaceCandidateSelectionState(rows, sourcePlaces);
    expect(choices).toEqual({'pc-1':'candidate-1'});
    expect(rows).toEqual(before); expect(rows[0]!.state).toBe('NEEDS_CHOICE');
    expect(rows[0]!.candidates[0]).toMatchObject({safetyWarnings:['지역 확인 필요'], neutral:{observationDigest:'a'.repeat(64)}});
    expect(derivePlaceCandidateSelectionCounts(rows, choices).selected).toBe(1);
    const none = togglePlaceCandidateSelection(rows, choices, 'pc-1','candidate-1');
    expect(none['pc-1']).toBeNull();
    expect(togglePlaceCandidateSelection(rows, none, 'pc-1','candidate-1')['pc-1']).toBe('candidate-1');
  });
  it('keeps multiple candidates and independent floor/unit or identity choices unselected', () => {
    for (const candidates of [
      [projectNaverCandidate(value()), projectNaverCandidate({...value(),candidateId:'candidate-2'})],
      [projectNaverCandidate(candidate(1,false))],
      [projectNaverCandidate({...value(),identitySelection:'CHOOSE_EXISTING_OR_NEW'})],
      [projectNaverCandidate({...value(),regionMatch:'CONFLICTED'})],
    ]) expect(createPlaceCandidateSelectionState([row(candidates)], sourcePlaces)['pc-1']).toBeNull();
  });
});

it('retains independent ADDRESS_ONLY/recovery decisions from the validated source response', () => {
  const rows = [row()];
  for (const source of [
    [],
    [{...sourcePlaces[0]!,identityKind:'ADDRESS_ONLY'}],
    [{...sourcePlaces[0]!,recovery:{reason:'NEEDS_USER_INPUT'}}],
    [{...sourcePlaces[0]!,placeContextId:'other-source'}],
  ]) expect(createPlaceCandidateSelectionState(rows, source)['pc-1']).toBeNull();
});

it('preselects server confirmation fallback and supports direct deselect/reselect without changing its warning', () => {
  const fallback = projectNaverCandidate({...value(),candidateId:'pc-1:naver:confirmation:1'});
  const rows = [row([fallback])];
  const choices = createPlaceCandidateSelectionState(rows,[{...sourcePlaces[0]!,recovery:{reason:'NEEDS_USER_INPUT'}}]);
  expect(choices).toEqual({'pc-1':'pc-1:naver:confirmation:1'});
  expect(derivePlaceCandidateSelectionCounts(rows,choices).selected).toBe(1);
  const none=togglePlaceCandidateSelection(rows,choices,'pc-1',fallback.candidateId);
  expect(none['pc-1']).toBeNull();
  expect(togglePlaceCandidateSelection(rows,none,'pc-1',fallback.candidateId)).toEqual(choices);
});
