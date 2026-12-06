import { describe, expect, it } from 'vitest';

import { createWebDevFixture, isWebDevFixtureEnabled } from './dev-fixtures';

describe('Web development fixture boundary', () => {
  it('is unreachable in a production build', () => {
    expect(isWebDevFixtureEnabled('production')).toBe(false);
    expect(() => createWebDevFixture('ready-one', 'production')).toThrow(
      'Development fixtures are disabled in production.',
    );
  });

  it.each([
    ['ready-one', 1, false],
    ['ready-five', 5, false],
    ['ready-ten', 10, true],
    ['no-candidate', 0, false],
  ] as const)('creates the %s offline fixture outside production', (id, count, limitReached) => {
    const response = createWebDevFixture(id, 'test');

    expect(response.places).toHaveLength(count);
    expect(response.extraction.warningCodes.includes('CANDIDATE_LIMIT_REACHED')).toBe(limitReached);
  });
});
