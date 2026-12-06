/** Map-home replay control for explicit local review builds only; disabled by default. */
export function selectOnboardingReviewSurface(
  flag: string | undefined,
  development: boolean,
  platform: string,
  localDemo: string | undefined,
): boolean {
  return flag === 'true' && platform === 'ios' && (development || localDemo === '1');
}
export function readOnboardingReviewSurface(platform: string): boolean {
  return selectOnboardingReviewSurface(
    process.env.EXPO_PUBLIC_PINPOP_ONBOARDING_REVIEW,
    (globalThis as { __DEV__?: boolean }).__DEV__ === true,
    platform,
    process.env.EXPO_PUBLIC_PINPOP_IOS_LOCAL_DEMO,
  );
}
