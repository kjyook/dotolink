import { describe, expect, it } from 'vitest';

import { selectShareTutorialReviewSurface } from '../../app/share-tutorial-review-surface';

describe('share tutorial review selector', () => {
  it('opens only for exact opt-in with positive development proof', () => {
    expect(selectShareTutorialReviewSurface('1', true, null)).toBe(true);
    expect(selectShareTutorialReviewSurface('1', false, null)).toBe(false);
  });

  it.each([undefined, '', '0', 'true', '01', 'SHARE_TUTORIAL'])(
    'fails closed for a non-exact value: %s',
    (value) => {
      expect(selectShareTutorialReviewSurface(value, true, null)).toBe(false);
    },
  );

  it('yields to every selected existing validation surface', () => {
    expect(selectShareTutorialReviewSurface('1', true, 'MAP')).toBe(false);
    expect(selectShareTutorialReviewSurface('1', true, 'URL_PREVIEW')).toBe(false);
  });
});
