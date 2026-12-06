export { NaverImportController, type NaverImportPort } from './import-controller';
export { NaverImportSheet } from './import-sheet';
export { NaverImportSharedEntry } from './shared-entry';
export { NaverImportSession } from './session';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
