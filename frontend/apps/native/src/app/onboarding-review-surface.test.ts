import { describe, expect, it } from 'vitest';
import { selectOnboardingReviewSurface as select } from './onboarding-review-surface';
describe('opt-in onboarding replay entry', () => {
  it('requires exact true and either development or the explicit iOS local demo build', () => {
    expect(select('true', true, 'ios', undefined)).toBe(true);
    expect(select('true', false, 'ios', '1')).toBe(true);
    expect(select('true', false, 'ios', undefined)).toBe(false);
    expect(select('true', false, 'ios', 'true')).toBe(false);
    expect(select('true', true, 'android', '1')).toBe(false);
    expect(select('true', true, 'web', '1')).toBe(false);
  });
  it.each([undefined, '', 'false', '1', '0', 'TRUE', ' true', 'true '])(
    'keeps the default and invalid value %s disabled even in a local demo',
    (flag) => expect(select(flag, true, 'ios', '1')).toBe(false),
  );
});
