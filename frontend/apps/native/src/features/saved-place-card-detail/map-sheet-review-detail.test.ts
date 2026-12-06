import { describe, expect, it } from 'vitest';
import { parseSavedPlaceCardDetailV2Response } from '@pinpop/shared/saved-place-card-query';
import fixture from './map-sheet-review-detail.json';

describe('zero-provider sheet review data', () => {
  it('is a canonical detail response without a remote image consumer', () => {
    const response = parseSavedPlaceCardDetailV2Response(fixture);
    expect(response.presentation.thumbnail).toBeNull();
    expect(response.sources.items.every((source) => source.preview === null)).toBe(true);
    expect(response.placeEnrichment?.status).toBe('READY');
  });
});
