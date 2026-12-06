import type { UrlPreviewValidationMode } from '../features/url-preview';

export const APP_SURFACES = [
  'PRIMARY',
  'AUTH',
  'DEV_VALIDATION',
  'PLACE_RESOLUTION',
  'SHARE_TUTORIAL',
  'SHARE_TUTORIAL_REVIEW',
] as const;

export type AppSurface = (typeof APP_SURFACES)[number];

export function appSurfaceTopPadding(
  surface: AppSurface,
  topInset: number,
  edgeToEdgePrimary = false,
): number {
  return surface === 'SHARE_TUTORIAL' ||
    surface === 'SHARE_TUTORIAL_REVIEW' ||
    ((surface === 'PRIMARY' || surface === 'AUTH') && edgeToEdgePrimary)
    ? 0
    : topInset;
}

export function initialAppSurface(
  validationSurface: UrlPreviewValidationMode | null,
  shareTutorialReviewEnabled = false,
): AppSurface {
  if (validationSurface !== null) {
    return validationSurface === 'URL_PREVIEW' ? 'DEV_VALIDATION' : 'PRIMARY';
  }

  return shareTutorialReviewEnabled ? 'SHARE_TUTORIAL_REVIEW' : 'PRIMARY';
}
