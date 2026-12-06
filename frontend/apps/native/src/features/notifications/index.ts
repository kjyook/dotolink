export * from './extraction-notification-bridge';
export * from './use-extraction-notification-presentation';
export * from './use-extraction-notification-responses';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
