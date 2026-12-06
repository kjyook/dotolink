import { describe, expect, it } from 'vitest';

import { NATIVE_DEV_FIXTURE_OPTIONS } from './dev-fixture-options';
import {
  NATIVE_DEV_FIXTURE_IDS,
  createNativeDevFixture,
  isNativeDevFixtureEnabled,
} from './dev-fixtures';

describe('Native development fixture boundary', () => {
  it('is unreachable when the production flag is false', () => {
    expect(isNativeDevFixtureEnabled(false)).toBe(false);
    expect(() => createNativeDevFixture('ready-one', false)).toThrow(
      'Development fixtures are disabled in production.',
    );
  });

  it('keeps development-only selector options aligned with every fixture ID', () => {
    expect(NATIVE_DEV_FIXTURE_OPTIONS.map(({ id }) => id)).toEqual(NATIVE_DEV_FIXTURE_IDS);
  });

  it.each([
    ['ready-one', 1, false],
    ['ready-five', 5, false],
    ['ready-ten', 10, true],
    ['no-candidate', 0, false],
  ] as const)('creates the %s offline fixture', (id, count, limitReached) => {
    const response = createNativeDevFixture(id, true);

    expect(response.places).toHaveLength(count);
    expect(response.extraction.warningCodes.includes('CANDIDATE_LIMIT_REACHED')).toBe(limitReached);
  });
});
