import { afterEach, describe, expect, it, vi } from 'vitest';

import { createWebPlaceResolutionDevFixtureV3 } from './dev-fixtures';
import {
  developmentPlaceSelectionLoggingSink,
  redactPlaceSelectionCommitment,
} from './logging-sink';
import { createPlaceCandidateSelectionPresentation } from './selection-model';
import { createPlaceCandidateSelectionState } from './selection-state';

function commitment() {
  const response = createWebPlaceResolutionDevFixtureV3('ready', 'test');
  const view = createPlaceCandidateSelectionPresentation(response, {}).view;
  return createPlaceCandidateSelectionPresentation(
    response,
    createPlaceCandidateSelectionState(view.rows),
  ).commitment;
}

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllEnvs();
});

describe('Web place selection logging sink', () => {
  it('keeps only an identifier-free selected count in its development summary', () => {
    const summary = redactPlaceSelectionCommitment(commitment());

    expect(summary).toEqual({ selectedCount: 1 });
    expect(JSON.stringify(summary)).not.toMatch(
      /requestId|candidateId|placeContextId|providerPlaceId|longitude|latitude|captionPlaceName|normalizedUrl|placeUrl/,
    );
  });

  it('logs the redacted summary outside production and is a production no-op', () => {
    const log = vi.spyOn(console, 'info').mockImplementation(() => undefined);
    vi.stubEnv('NODE_ENV', 'test');
    developmentPlaceSelectionLoggingSink(commitment());
    expect(log).toHaveBeenCalledWith('[PinPop place selections]', { selectedCount: 1 });

    log.mockClear();
    vi.stubEnv('NODE_ENV', 'production');
    developmentPlaceSelectionLoggingSink(commitment());
    expect(log).not.toHaveBeenCalled();
  });
});
