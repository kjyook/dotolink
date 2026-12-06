export {
  ArchiveScreen,
  type ArchiveScreenProps,
  type NativeArchiveAuthMode,
} from './archive-screen';
export { NativeArchiveListController } from './archive-controller';
export type { NativeArchiveListRuntimePort, NativeArchiveState } from './archive-controller';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
