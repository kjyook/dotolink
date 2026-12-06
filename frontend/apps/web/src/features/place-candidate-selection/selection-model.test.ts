import { describe, expect, it } from 'vitest';

import type { ResolutionV3Status } from '@pinpop/shared';

import { createWebPlaceResolutionDevFixtureV3 } from './dev-fixtures';
import {
  PLACE_ROW_STATE_COPY,
  RESOLUTION_STATE_COPY,
  createPlaceCandidateSelectionPresentation,
  problemCopy,
  projectV3PlaceCandidateResolutionResponse,
  projectV3ResolutionStatus,
} from './selection-model';
import {
  createPlaceCandidateSelectionState,
  togglePlaceCandidateSelection,
} from './selection-state';

describe('Web place candidate selection model', () => {
  it('delegates pre-selection, toggle, counts and commitment assembly to shared operations', () => {
    const response = createWebPlaceResolutionDevFixtureV3('ready', 'test');
    const view = projectV3PlaceCandidateResolutionResponse(response);
    const initial = createPlaceCandidateSelectionState(view.rows);

    const initialPresentation = createPlaceCandidateSelectionPresentation(response, initial);
    expect(initial).toEqual({ 'pc-1': 'kc-1-1', 'pc-2': null });
    expect(initialPresentation.counts).toEqual({ selected: 1, selectable: 2 });
    expect(initialPresentation.canCommit).toBe(true);
    expect(initialPresentation.commitment.selections.map((entry) => entry.placeContextId)).toEqual([
      'pc-1',
    ]);

    const withAmbiguousChoice = togglePlaceCandidateSelection(view.rows, initial, 'pc-2', 'kc-2-2');
    const withoutSingleChoice = togglePlaceCandidateSelection(
      view.rows,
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

  it('never offers commitment for zero-selectable or failed results', () => {
    for (const id of ['no-places', 'failed'] as const) {
      const response = createWebPlaceResolutionDevFixtureV3(id, 'test');
      const view = projectV3PlaceCandidateResolutionResponse(response);
      const presentation = createPlaceCandidateSelectionPresentation(
        response,
        createPlaceCandidateSelectionState(view.rows),
      );

      expect(presentation.canCommit).toBe(false);
      expect(presentation.actions).not.toContain('COMMIT_SELECTIONS');
      expect(presentation.commitment.selections).toEqual([]);
    }
  });

  it('maps every strict v3 root status and fails POLICY_BLOCKED closed', () => {
    const expected = {
      READY: 'READY',
      PARTIAL: 'PARTIAL',
      SOURCE_INCOMPLETE: 'NO_PLACES',
      NO_CANDIDATE: 'NO_PLACES',
      DISABLED: 'FAILED',
      BUSY: 'FAILED',
      SAFETY_BLOCKED: 'FAILED',
      INVALID_OUTPUT: 'FAILED',
      TIMED_OUT: 'FAILED',
      RATE_LIMITED: 'FAILED',
      FAILED: 'FAILED',
      POLICY_BLOCKED: 'FAILED',
    } as const satisfies Readonly<Record<ResolutionV3Status, string>>;

    for (const [status, state] of Object.entries(expected)) {
      expect(projectV3ResolutionStatus(status as ResolutionV3Status)).toBe(state);
    }

    const ready = createWebPlaceResolutionDevFixtureV3('ready', 'test');
    const blocked = { ...ready, status: 'POLICY_BLOCKED' as const };
    const presentation = createPlaceCandidateSelectionPresentation(blocked, {
      'pc-1': 'kc-1-1',
    });
    expect(presentation.view).toMatchObject({ state: 'FAILED', rows: [], retryable: false });
    expect(presentation.actions).not.toContain('COMMIT_SELECTIONS');
    expect(presentation.canCommit).toBe(false);
    expect(presentation.commitment.selections).toEqual([]);
  });

  it('owns safe state, row and problem copy without forbidden meanings', () => {
    expect(RESOLUTION_STATE_COPY.READY.message).toContain('아직 저장되거나 확정된 정보가 아니');
    expect(RESOLUTION_STATE_COPY.NO_PLACES.message).toContain('게시물에 장소가 없다는 뜻은 아니');
    expect(PLACE_ROW_STATE_COPY.SINGLE_CANDIDATE.message).toContain('선택을 해제');
    expect(JSON.stringify(PLACE_ROW_STATE_COPY)).not.toContain('자동 선택');
    expect(JSON.stringify(RESOLUTION_STATE_COPY)).not.toContain('저장 완료');
    expect(problemCopy('INVALID_URL')).toContain('HTTPS URL');
    expect(problemCopy('FUTURE_PROBLEM')).toBe(problemCopy('UNKNOWN_DIAGNOSTIC'));
  });
});
