export type {
  PreviewEntryRejectionReason,
  PreviewEntrySnapshot,
} from './preview-entry-contract';
export {
  createPreviewRequestCoordinator,
  type PreviewRequestCoordinator,
} from './preview-request';
export { UrlPreviewScreen, sharedUrlRejectedMessage } from './url-preview-screen';
export {
  INITIAL_URL_PREVIEW_VALIDATION_MODE,
  URL_PREVIEW_VALIDATION_MODES,
  resetUrlPreviewValidationMode,
  selectUrlPreviewValidationMode,
  type UrlPreviewValidationMode,
} from './validation-mode';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
