export const URL_PREVIEW_VALIDATION_MODES = ['MAP', 'URL_PREVIEW'] as const;
export type UrlPreviewValidationMode = (typeof URL_PREVIEW_VALIDATION_MODES)[number];
export const INITIAL_URL_PREVIEW_VALIDATION_MODE: UrlPreviewValidationMode = 'MAP';

export function selectUrlPreviewValidationMode(
  mode: UrlPreviewValidationMode,
): UrlPreviewValidationMode {
  return mode;
}

export function resetUrlPreviewValidationMode(): UrlPreviewValidationMode {
  return INITIAL_URL_PREVIEW_VALIDATION_MODE;
}
