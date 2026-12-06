export { consumeSharedPayloads, discardAndroidShareSetupPractice, expoSharingPort, type ExpoSharingPort } from './expo-sharing-port';
export {
  isShareIntentEnabled,
  startShareEntryRuntime,
  type ShareEntryRuntime,
  type ShareLinkSource,
} from './share-entry';
export {
  createSharePreviewController,
  type SharePreviewController,
  type SharePreviewInitialSnapshot,
  type SharePreviewScreenSnapshot,
} from './share-preview-controller';
export type { ShareIntakeFailure, ShareIntakeResult } from './share-intake';
export { advanceAndroidNaverOwner, bindAndroidNaverShare, isNaverShareSource, type AndroidNaverImportEntry } from './naver-import-entry';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
