import type { DevValidationSurface } from './dev-validation-surface';

/**
 * The tutorial review surface is a separate, positive development-only seam. Existing MAP and
 * URL_PREVIEW selectors always win, while every non-exact or non-development input fails closed.
 */
export function selectShareTutorialReviewSurface(
  rawFlag: string | undefined,
  isDevelopment: boolean,
  devValidationSurface: DevValidationSurface | null,
): boolean {
  return isDevelopment && devValidationSurface === null && rawFlag === '1';
}

export function readShareTutorialReviewSurface(
  devValidationSurface: DevValidationSurface | null,
): boolean {
  return selectShareTutorialReviewSurface(
    process.env.EXPO_PUBLIC_PINPOP_SHARE_TUTORIAL_REVIEW,
    (globalThis as { __DEV__?: boolean }).__DEV__ === true,
    devValidationSurface,
  );
}
