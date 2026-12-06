import { describe, expect, it } from 'vitest';

import {
  PLACE_ROW_STATES,
  parsePlaceCandidateResolutionResponseV3,
  type PlaceRowState,
  type ResponseResolutionViewState,
} from '@pinpop/shared';

import { NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_OPTIONS } from './dev-fixture-options';
import {
  NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS,
  createNativePlaceResolutionDevFixtureV3,
  isNativePlaceResolutionDevFixtureEnabled,
} from './dev-fixtures';
import {
  createNativePlaceResolutionSourceSummary,
  createPlaceCandidateSelectionPresentation,
} from './resolution-model';

describe('Native place resolution development fixture boundary', () => {
  it('blocks fixture creation when the development flag is false', () => {
    expect(isNativePlaceResolutionDevFixtureEnabled(false)).toBe(false);
    expect(() => createNativePlaceResolutionDevFixtureV3('ready', false)).toThrow(
      'Place resolution development fixtures are disabled in production.',
    );
  });

  it('keeps selector options aligned with every parsed synthetic fixture', () => {
    expect(NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_OPTIONS.map(({ id }) => id)).toEqual(
      NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS,
    );

    const states = new Set<ResponseResolutionViewState>();
    for (const id of NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS) {
      const response = createNativePlaceResolutionDevFixtureV3(id, true);
      expect(response.schemaVersion).toBe('instagram-place-candidate-resolution.v3');
      states.add(createPlaceCandidateSelectionPresentation(response, {}).view.state);
    }
    expect([...states].sort()).toEqual(['FAILED', 'NO_PLACES', 'PARTIAL', 'READY']);
  });

  it('covers all four row states across parsed fixtures', () => {
    const states = new Set<PlaceRowState>();

    for (const id of NATIVE_PLACE_RESOLUTION_DEV_FIXTURE_IDS) {
      const view = createPlaceCandidateSelectionPresentation(
        createNativePlaceResolutionDevFixtureV3(id, true),
        {},
      ).view;
      view.rows.forEach((row) => states.add(row.state));
    }

    expect([...states].sort()).toEqual([...PLACE_ROW_STATES].sort());
  });

  it('covers preview, placeholder, and proof-exclusion fixture paths', () => {
    const ready = createNativePlaceResolutionDevFixtureV3('ready', true);
    const noPlaces = createNativePlaceResolutionDevFixtureV3('no-places', true);
    const failed = createNativePlaceResolutionDevFixtureV3('failed', true);

    expect(createNativePlaceResolutionSourceSummary(ready).previewImageUrl).toBeTypeOf('string');
    expect(createNativePlaceResolutionSourceSummary(noPlaces).previewImageUrl).toBeNull();
    expect(createNativePlaceResolutionSourceSummary(failed).previewImageUrl).toBeNull();
    expect(createPlaceCandidateSelectionPresentation(ready, {})).not.toHaveProperty('saveProof');
  });

  it('parses POLICY_BLOCKED strictly and closes it before legacy rows or save', () => {
    const terminal = createNativePlaceResolutionDevFixtureV3('failed', true);
    const policyBlocked = parsePlaceCandidateResolutionResponseV3({
      ...terminal,
      acquisition: {
        status: 'FAILED',
        reasonCode: 'SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED',
        retryable: false,
        warningCodes: [],
      },
      contextExtraction: {
        status: 'CACHE_POLICY_BLOCKED',
        reasonCode: 'SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED',
        retryable: false,
        warningCodes: [],
        origin: 'NONE',
      },
      status: 'POLICY_BLOCKED',
      reasonCode: 'SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED',
    });
    const presentation = createPlaceCandidateSelectionPresentation(policyBlocked, {
      'pc-forged': 'candidate-forged',
    });

    expect(presentation.view.state).toBe('FAILED');
    expect(presentation.view.rows).toEqual([]);
    expect(presentation.commitment.selections).toEqual([]);
    expect(presentation.canCommit).toBe(false);
  });
});
