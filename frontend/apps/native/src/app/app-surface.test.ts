import { describe, expect, it } from 'vitest';

import { APP_SURFACES, appSurfaceTopPadding, initialAppSurface } from './app-surface';

describe('Native app surface contract', () => {
  it('includes the standalone AUTH surface without changing cold-start precedence', () => {
    expect(APP_SURFACES).toEqual([
      'PRIMARY',
      'AUTH',
      'DEV_VALIDATION',
      'PLACE_RESOLUTION',
      'SHARE_TUTORIAL',
      'SHARE_TUTORIAL_REVIEW',
    ]);
    expect(initialAppSurface(null)).toBe('PRIMARY');
    expect(initialAppSurface('MAP')).toBe('PRIMARY');
    expect(initialAppSurface('URL_PREVIEW')).toBe('DEV_VALIDATION');
  });

  it('keeps the root safe-area inset on AUTH', () => {
    expect(appSurfaceTopPadding('AUTH', 47)).toBe(47);
    expect(appSurfaceTopPadding('SHARE_TUTORIAL', 47)).toBe(0);
    expect(appSurfaceTopPadding('SHARE_TUTORIAL_REVIEW', 47)).toBe(0);
  });

  it('delegates the top safe area for retained map/account pages, keeping other full-page flows inset', () => {
    expect(appSurfaceTopPadding('PRIMARY', 59, true)).toBe(0);
    expect(appSurfaceTopPadding('PRIMARY', 59, false)).toBe(59);
    expect(appSurfaceTopPadding('AUTH', 59, true)).toBe(0);
    expect(appSurfaceTopPadding('PLACE_RESOLUTION', 59, true)).toBe(59);
    expect(appSurfaceTopPadding('DEV_VALIDATION', 59, true)).toBe(59);
  });
});
