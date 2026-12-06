import { afterEach, describe, expect, it, vi } from 'vitest';

import { projectPlaceCandidateResolutionResponse } from '@pinpop/shared';

import { createNativePlaceResolutionDevFixture } from './dev-fixtures';
import {
  developmentPlaceSelectionLoggingSink,
  redactPlaceSelectionCommitment,
} from './logging-sink';
import { createPlaceCandidateSelectionPresentation } from './resolution-model';
import { createPlaceCandidateSelectionState } from './selection-state';

function commitment() {
  const response = createNativePlaceResolutionDevFixture('ready', true);
  const view = projectPlaceCandidateResolutionResponse(response);
  return createPlaceCandidateSelectionPresentation(
    response,
    createPlaceCandidateSelectionState(view.rows),
  ).commitment;
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('Native place selection logging sink', () => {
  it('keeps only request ID, count and selection IDs in its development summary', () => {
    const summary = redactPlaceSelectionCommitment(commitment());

    expect(Object.keys(summary).sort()).toEqual(['requestId', 'selectedCount', 'selections']);
    expect(summary.selections).toEqual([{ placeContextId: 'pc-1', candidateId: 'kc-1-1' }]);
    expect(JSON.stringify(summary)).not.toMatch(
      /providerPlaceId|longitude|latitude|captionPlaceName|normalizedUrl|placeUrl/,
    );
  });

  it('logs the redacted summary only when the Native development gate is true', () => {
    const log = vi.spyOn(console, 'info').mockImplementation(() => undefined);
    vi.stubGlobal('__DEV__', true);
    developmentPlaceSelectionLoggingSink(commitment());
    expect(log).toHaveBeenCalledWith(
      '[PinPop place selections]',
      expect.objectContaining({ requestId: 'native-dev-ready', selectedCount: 1 }),
    );

    log.mockClear();
    vi.stubGlobal('__DEV__', false);
    developmentPlaceSelectionLoggingSink(commitment());
    expect(log).not.toHaveBeenCalled();
  });
});
