// `components/ui`의 barrel(`../index.ts`)로는 재수출하지 않는다. 그 barrel을 통째로 mock하는
// 기존 테스트가 번역 함수를 잃지 않도록 이 경로에서 직접 import한다.
export {
  containsHangul,
  displayLanguage,
  displayLocale,
  hasEnglish,
  installDisplayLanguage,
  plural,
  registerEnglishCopy,
  translateText,
  type DisplayLanguage,
  type DisplayLocale,
  type EnglishCopy,
  type EnglishEntry,
} from './runtime';
export { translateChildren } from './translate-children';
export { DISPLAY_LANGUAGE_RESTART_NOTICE_EN } from './display-language-notice';
