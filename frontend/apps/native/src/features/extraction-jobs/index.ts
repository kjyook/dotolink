export * from './extraction-job-request';
export * from './extraction-job-model';
export * from './use-extraction-queue';
export * from './extraction-home-status';
export * from './extraction-completion-banner';
export * from './extraction-notification-screen';
export * from './use-native-share-grant-registration';
export * from './native-share-readiness-notice';
export * from './native-notification-registration-model';
export * from './use-native-notification-registration';
export * from './extraction-notification-settings';
export * from './extraction-loading-screen';
export * from './extraction-failure-recovery-screen';
export { extractionNotificationRows, extractionReadyHighlight, type ExtractionNotificationRow } from './extraction-notification-model';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
