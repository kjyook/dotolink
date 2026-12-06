import { describe, expect, it } from 'vitest';

import {
  PLACE_ROW_STATES,
  type PlaceRowState,
  type ResponseResolutionViewState,
} from '@pinpop/shared';

import {
  WEB_PLACE_RESOLUTION_DEV_FIXTURE_IDS,
  createWebPlaceResolutionDevFixture,
  createWebPlaceResolutionDevFixtureV3,
  isWebPlaceResolutionDevFixtureEnabled,
} from './dev-fixtures';
import { createPlaceResolutionSourceSummary } from './place-candidate-selection-v3-presentation';
import { projectV3PlaceCandidateResolutionResponse } from './selection-model';

describe('Web place resolution development fixture boundary', () => {
  it('blocks fixture creation in production', () => {
    expect(isWebPlaceResolutionDevFixtureEnabled('production')).toBe(false);
    expect(() => createWebPlaceResolutionDevFixture('ready', 'production')).toThrow(
      'Place resolution development fixtures are disabled in production.',
    );
    expect(() => createWebPlaceResolutionDevFixtureV3('ready', 'production')).toThrow(
      'Place resolution development fixtures are disabled in production.',
    );
  });

  it('passes every runtime synthetic fixture through the strict v3 parser and covers all response states', () => {
    const states = new Set<ResponseResolutionViewState>();

    for (const id of WEB_PLACE_RESOLUTION_DEV_FIXTURE_IDS) {
      const response = createWebPlaceResolutionDevFixtureV3(id, 'test');
      expect(response.schemaVersion).toBe('instagram-place-candidate-resolution.v3');
      states.add(projectV3PlaceCandidateResolutionResponse(response).state);
    }

    expect([...states].sort()).toEqual(['FAILED', 'NO_PLACES', 'PARTIAL', 'READY']);
  });

  it('covers all four row states across parsed fixtures', () => {
    const states = new Set<PlaceRowState>();

    for (const id of WEB_PLACE_RESOLUTION_DEV_FIXTURE_IDS) {
      const view = projectV3PlaceCandidateResolutionResponse(
        createWebPlaceResolutionDevFixtureV3(id, 'test'),
      );
      view.rows.forEach((row) => states.add(row.state));
    }

    expect([...states].sort()).toEqual([...PLACE_ROW_STATES].sort());
  });

  it('covers preview, placeholder, and proof-exclusion fixture paths', () => {
    const ready = createWebPlaceResolutionDevFixtureV3('ready', 'test');
    const noPlaces = createWebPlaceResolutionDevFixtureV3('no-places', 'test');
    const failed = createWebPlaceResolutionDevFixtureV3('failed', 'test');

    expect(createPlaceResolutionSourceSummary(ready).previewImageUrl).toBeTypeOf('string');
    expect(createPlaceResolutionSourceSummary(noPlaces).previewImageUrl).toBeNull();
    expect(createPlaceResolutionSourceSummary(failed).previewImageUrl).toBeNull();
    expect(projectV3PlaceCandidateResolutionResponse(ready)).not.toHaveProperty('saveProof');
  });

  it('retains only the inert v2 fixture helper needed by the W1 compatibility tests', () => {
    expect(createWebPlaceResolutionDevFixture('ready', 'test').schemaVersion).toBe(
      'instagram-place-candidate-resolution.v2',
    );
  });
});
