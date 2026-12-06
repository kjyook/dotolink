import { describe, expect, it } from 'vitest';

import { readSavedPlaceCardDetailBrowserTarget } from './saved-place-card-detail-browser-target';

describe('saved-place card detail browser identity adapter', () => {
  it('extracts one raw segment and decodes it exactly once', () => {
    expect(
      readSavedPlaceCardDetailBrowserTarget({ pathname: '/archive/a%252Fb', search: '' }),
    ).toBe('a%2Fb');
    expect(readSavedPlaceCardDetailBrowserTarget({ pathname: '/archive/a%2Fb', search: '' })).toBe(
      'a/b',
    );
  });

  it.each([
    { pathname: '/archive/', search: '' },
    { pathname: '/archive/a/b', search: '' },
    { pathname: '/archive/%', search: '' },
    { pathname: '/archive/value', search: '?query=1' },
  ])('fails closed for $pathname$search', (location) => {
    expect(readSavedPlaceCardDetailBrowserTarget(location)).not.toEqual(expect.any(String));
  });
});
