import { describe, expect, it } from 'vitest';

import {
  RESOLUTION_STATUSES,
  parsePlaceCandidateResolutionResponseV3,
  type PlaceCandidateResolutionResponseV3,
} from '@pinpop/shared';
import {parseYoutubeExtractionSelection} from '@pinpop/shared/extraction-job';
import {naverFixtureSelection} from '../extraction-jobs/naver-job.test-fixtures';

import {
  createNativePlaceResolutionDevFixture,
  createNativePlaceResolutionDevFixtureV3,
} from './dev-fixtures';
import {
  PLACE_ROW_STATE_COPY,
  RESOLUTION_STATE_COPY,
  createAsyncPlaceCandidateSelectionPresentation,
  createPlaceCandidateSelectionPresentation,
  createNativePlaceResolutionSourceSummary,
  problemCopy,
} from './resolution-model';
import {
  createPlaceCandidateSelectionState,
  togglePlaceCandidateSelection,
} from './selection-state';

describe('Native place candidate selection model', () => {
  it('shows a partial YouTube result even when every retained row has a candidate', () => {
    const videoId = 'DemoPlace3X';
    const canonicalUrl = `https://www.youtube.com/watch?v=${videoId}`;
    const response = parseYoutubeExtractionSelection({...naverFixtureSelection, schemaVersion: 'extraction-job-selection.youtube.v1',
      result: {...naverFixtureSelection.result, schemaVersion: 'extraction-job-result.youtube.v1',
        source: {platform: 'YOUTUBE', videoId, canonicalUrl, contentType: 'VIDEO', title: null, previewUrl: null},
        recovery: {reason: 'SOURCE_INCOMPLETE', nextAction: 'SEARCH'},
      },
    });
    const projected = createAsyncPlaceCandidateSelectionPresentation(response, {'pc-1': 'original-observation'});
    expect(projected).toMatchObject({view: {state: 'PARTIAL'}, counts: {selectable: 1, selected: 1}, canCommit: true,
      source: {platform: 'YOUTUBE', sourceUrl: canonicalUrl}});
  });

  it('preserves pre-selection, toggle, counts and commitment assembly for v3 rows', () => {
    const response = createNativePlaceResolutionDevFixtureV3('ready', true);
    const emptyPresentation = createPlaceCandidateSelectionPresentation(response, {});
    const initial = createPlaceCandidateSelectionState(emptyPresentation.view.rows);
    const initialPresentation = createPlaceCandidateSelectionPresentation(response, initial);
    expect(initial).toEqual({ 'pc-1': 'kc-1-1', 'pc-2': null });
    expect(initialPresentation.counts).toEqual({ selected: 1, selectable: 2 });
    expect(initialPresentation.canCommit).toBe(true);
    expect(initialPresentation.commitment.selections.map((entry) => entry.placeContextId)).toEqual([
      'pc-1',
    ]);

    const withAmbiguousChoice = togglePlaceCandidateSelection(
      initialPresentation.view.rows,
      initial,
      'pc-2',
      'kc-2-2',
    );
    const withoutSingleChoice = togglePlaceCandidateSelection(
      initialPresentation.view.rows,
      withAmbiguousChoice,
      'pc-1',
      'kc-1-1',
    );
    const presentation = createPlaceCandidateSelectionPresentation(response, withoutSingleChoice);

    expect(presentation.counts).toEqual({ selected: 1, selectable: 2 });
    expect(presentation.commitment.selections).toHaveLength(1);
    expect(presentation.commitment.selections[0]).toMatchObject({
      placeContextId: 'pc-2',
      candidateId: 'kc-2-2',
    });
  });

  it('keeps inherited v2 row, count, action, selection and commitment semantics byte-equal', () => {
    const v2 = createNativePlaceResolutionDevFixture('ready', true);
    const v3 = createNativePlaceResolutionDevFixtureV3('ready', true);
    const selections = { 'pc-1': 'kc-1-1', 'pc-2': 'kc-2-2' };
    const v2Presentation = createPlaceCandidateSelectionPresentation(v2, selections);
    const v3Presentation = createPlaceCandidateSelectionPresentation(v3, selections);

    expect(v3Presentation.view).toEqual(v2Presentation.view);
    expect(v3Presentation.counts).toEqual(v2Presentation.counts);
    expect(v3Presentation.actions).toEqual(v2Presentation.actions);
    expect(v3Presentation.canCommit).toBe(v2Presentation.canCommit);
    expect(v3Presentation.commitment).toEqual(v2Presentation.commitment);
    expect(v3Presentation.commitment.selections.map((selection) => selection.candidateId)).toEqual([
      'kc-1-1',
      'kc-2-2',
    ]);
  });

  it('never offers commitment for zero-selectable or failed results', () => {
    for (const id of ['no-places', 'failed'] as const) {
      const response = createNativePlaceResolutionDevFixtureV3(id, true);
      const emptyPresentation = createPlaceCandidateSelectionPresentation(response, {});
      const presentation = createPlaceCandidateSelectionPresentation(
        response,
        createPlaceCandidateSelectionState(emptyPresentation.view.rows),
      );

      expect(presentation.canCommit).toBe(false);
      expect(presentation.actions).not.toContain('COMMIT_SELECTIONS');
      expect(presentation.commitment.selections).toEqual([]);
    }
  });

  it('maps every v3 root status and fails POLICY_BLOCKED closed before rows or commitment', () => {
    const ready = createNativePlaceResolutionDevFixtureV3('ready', true);
    const failed = createNativePlaceResolutionDevFixtureV3('failed', true);
    const expectedState = (status: PlaceCandidateResolutionResponseV3['status']) =>
      status === 'READY'
        ? 'READY'
        : status === 'PARTIAL'
          ? 'PARTIAL'
          : status === 'SOURCE_INCOMPLETE' || status === 'NO_CANDIDATE'
            ? 'NO_PLACES'
            : 'FAILED';

    for (const status of [...RESOLUTION_STATUSES, 'POLICY_BLOCKED'] as const) {
      const base = expectedState(status) === 'FAILED' ? failed : ready;
      const response: PlaceCandidateResolutionResponseV3 = { ...base, status };
      const presentation = createPlaceCandidateSelectionPresentation(response, {
        'pc-1': 'kc-1-1',
      });
      expect(presentation.view.state).toBe(expectedState(status));
      if (status === 'POLICY_BLOCKED') {
        expect(presentation.view.rows).toEqual([]);
        expect(presentation.commitment.selections).toEqual([]);
        expect(presentation.canCommit).toBe(false);
      }
    }
  });

  it('keeps exact source title/tag bytes and keeps derived fallback inputs separate', () => {
    const ready = createNativePlaceResolutionDevFixtureV3('ready', true);
    const partial = createNativePlaceResolutionDevFixtureV3('partial', true);
    const tagsOnly = createNativePlaceResolutionDevFixtureV3('no-places', true);
    const notStated = parsePlaceCandidateResolutionResponseV3({
      ...partial,
      sourcePresentation: { status: 'NOT_STATED', title: null, tags: [] },
    });
    const terminal = createNativePlaceResolutionDevFixtureV3('failed', true);

    const readySummary = createNativePlaceResolutionSourceSummary(ready);
    expect(readySummary.sourcePresentation.title).toBe('성수와 홍대에서 찾은 테스트 장소');
    expect(readySummary.sourcePresentation.tags).toBe(ready.sourcePresentation?.tags);
    expect(readySummary.sourcePresentation.tags.map(({ text }) => text)).toEqual([
      '조용한 공간',
      '성수 · 홍대',
    ]);
    expect(readySummary.category).toBe('카페');
    expect(readySummary.contentType).toBe('POST');

    const titleOnlySummary = createNativePlaceResolutionSourceSummary(partial);
    expect(titleOnlySummary.sourcePresentation).toEqual({
      title: '연남과 마포의 테스트 장소',
      tags: [],
    });
    expect(titleOnlySummary.category).toBe('카페');

    const tagsOnlySummary = createNativePlaceResolutionSourceSummary(tagsOnly);
    expect(tagsOnlySummary.sourcePresentation).toEqual({
      title: null,
      tags: [{ type: 'CATEGORY', text: '테스트 공간' }],
    });
    expect(tagsOnlySummary.category).toBeNull();

    expect(createNativePlaceResolutionSourceSummary(notStated).sourcePresentation).toEqual({
      title: null,
      tags: [],
    });
    expect(createNativePlaceResolutionSourceSummary(terminal).sourcePresentation).toEqual({
      title: null,
      tags: [],
    });
    expect(JSON.stringify(readySummary)).not.toMatch(
      /caption|evidence|locator|saveProof|providerPlaceId|contextHint/i,
    );
  });

  it('owns safe state, row and problem copy without forbidden meanings', () => {
    expect(RESOLUTION_STATE_COPY.READY.message).toContain('아직 저장되거나 확정된 정보가 아니');
    expect(RESOLUTION_STATE_COPY.NO_PLACES.message).toContain('게시물에 장소가 없다는 뜻은 아니');
    expect(PLACE_ROW_STATE_COPY.SINGLE_CANDIDATE.message).toContain('선택을 해제');
    expect(JSON.stringify(PLACE_ROW_STATE_COPY)).not.toContain('자동 선택');
    expect(JSON.stringify(RESOLUTION_STATE_COPY)).not.toContain('저장 완료');
    expect(problemCopy('INVALID_URL')).toContain('HTTPS URL');
    expect(problemCopy('MISSING_CONFIGURATION')).toContain('설정');
    expect(problemCopy('FUTURE_PROBLEM')).toBe(problemCopy('UNKNOWN_DIAGNOSTIC'));
  });
});

import heroSourceTitle from '../../../../web/e2e/place-candidate-selection-v3/fixtures/hero-source-title.json';
import heroCaptionExcerpt from '../../../../web/e2e/place-candidate-selection-v3/fixtures/hero-caption-excerpt.json';
import heroExistingFallback from '../../../../web/e2e/place-candidate-selection-v3/fixtures/hero-existing-fallback.json';

it.each([heroSourceTitle, heroCaptionExcerpt, heroExistingFallback])(
  'projects only a bounded excerpt from strict $requestId without changing selection/proof',
  (fixture) => {
    const response = parsePlaceCandidateResolutionResponseV3(fixture);
    const before = JSON.stringify(response);
    const summary = createNativePlaceResolutionSourceSummary(response);
    expect(summary.titleExcerpt).toBe(
      fixture === heroCaptionExcerpt ? '가👩‍🔬e\u0301'.repeat(39) + '가👩‍🔬…' : null,
    );
    expect(summary.sourcePresentation.tags).toBe(response.sourcePresentation?.tags);
    expect(summary.sourcePresentation.title).toBe(response.sourcePresentation?.title);
    expect(summary).not.toHaveProperty('caption');
    expect(summary).not.toHaveProperty('document');
    const selections = { 'pc-1': 'kc-1-1' };
    const presentation = createPlaceCandidateSelectionPresentation(response, selections);
    expect(presentation.source).toEqual(summary);
    expect(presentation.commitment.selections.length).toBe(
      fixture === heroExistingFallback ? 0 : 1,
    );
    expect(selections).toEqual({ 'pc-1': 'kc-1-1' });
    expect(JSON.stringify(response)).toBe(before);
  },
);
