import { describe, expect, it } from 'vitest';

import { createWebPlaceResolutionDevFixtureV3 } from './dev-fixtures';
import {
  PLACE_ROW_STATE_COPY as webRowCopy,
  RESOLUTION_STATE_COPY as webStateCopy,
  createPlaceCandidateSelectionPresentation as createWebPresentation,
} from './selection-model';
import { createPlaceCandidateSelectionState } from './selection-state';
import {
  createPlaceResolutionSourceSummary as createWebSourceSummary,
  resolveHeroMediaState as resolveWebHeroMediaState,
} from './place-candidate-selection-screen';

// Keep this a runtime cross-platform comparison without pulling Native's
// compiler target and networking implementation into Web's TypeScript project.
declare global {
  interface ImportMeta {
    glob<T>(pattern: string, options: { eager: true }): Record<string, T>;
  }
}
type NativeParityModule = {
  PLACE_ROW_STATE_COPY: typeof webRowCopy;
  RESOLUTION_STATE_COPY: typeof webStateCopy;
  createPlaceCandidateSelectionPresentation: (
    response: ReturnType<typeof createWebPlaceResolutionDevFixtureV3>,
    selections: Parameters<typeof createWebPresentation>[1],
  ) => ReturnType<typeof createWebPresentation> & {
    source: ReturnType<typeof createWebSourceSummary>;
  };
};
const {
  PLACE_ROW_STATE_COPY: nativeRowCopy,
  RESOLUTION_STATE_COPY: nativeStateCopy,
  createPlaceCandidateSelectionPresentation: createNativePresentation,
} = Object.values(
  import.meta.glob<NativeParityModule>(
    '../../../../native/src/features/place-candidate-selection/resolution-model.ts',
    { eager: true },
  ),
)[0]!;

describe('Web and Native place candidate selection parity', () => {
  it.each(['ready', 'partial', 'no-places', 'failed'] as const)(
    'uses the same projection, actions and selection meaning for %s',
    (fixtureId) => {
      const response = createWebPlaceResolutionDevFixtureV3(fixtureId, 'test');
      const initial = createWebPresentation(response, {});
      const selections = createPlaceCandidateSelectionState(initial.view.rows);
      const native = createNativePresentation(response, selections);

      expect(createWebPresentation(response, selections)).toEqual({
        actions: native.actions,
        canCommit: native.canCommit,
        commitment: native.commitment,
        counts: native.counts,
        view: native.view,
      });
    },
  );

  it('keeps the same state and row meaning copy', () => {
    expect(webStateCopy).toEqual(nativeStateCopy);
    expect(webRowCopy).toEqual(nativeRowCopy);
  });

  it.each(['ready', 'partial', 'no-places', 'failed'] as const)(
    'binds the source hero to the shared cross-platform projection for %s',
    (fixtureId) => {
      const response = createWebPlaceResolutionDevFixtureV3(fixtureId, 'test');
      const native = createNativePresentation(response, {});
      const summary = createWebSourceSummary(response);
      expect(summary).toEqual(native.source);
      if (response.sourcePresentation !== null) {
        expect(summary.sourcePresentation.tags).toBe(response.sourcePresentation.tags);
      }
    },
  );

  it('keeps the shared valid, loading, error, invalid, and changed-URL media semantics', () => {
    const preview = 'https://scontent.cdninstagram.com/v/pinpop/parity.jpg?fixture=1';
    const cases = [
      [preview, { phase: 'LOADED', url: preview }],
      [preview, { phase: 'LOADING', url: preview }],
      [preview, { phase: 'ERROR', url: preview }],
      [preview, { phase: 'LOADED', url: 'https://scontent.cdninstagram.com/previous.jpg' }],
      ['https://evil.invalid/preview.jpg', { phase: 'LOADED', url: preview }],
      [null, { phase: 'LOADED', url: null }],
    ] as const;

    expect(
      cases.map(([previewImageUrl, state]) => resolveWebHeroMediaState(previewImageUrl, state)),
    ).toEqual([
      'VALID_PREVIEW',
      'PLACEHOLDER',
      'PLACEHOLDER',
      'PLACEHOLDER',
      'PLACEHOLDER',
      'PLACEHOLDER',
    ]);
  });
});
