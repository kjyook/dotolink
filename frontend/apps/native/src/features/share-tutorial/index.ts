export {
  ShareTutorialScreen,
  type ShareTutorialResultPreviewRenderProps,
  type ShareTutorialResultPreviewRenderer,
  type ShareTutorialScreenProps,
} from './share-tutorial-screen';
export type { ShareTutorialSocialBackground } from './share-tutorial-social-background';
export { SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND } from './share-tutorial-production-social-background';
export {
  ShareTutorialReviewHarness,
  type ShareTutorialReviewHarnessProps,
} from './share-tutorial-review-harness';

/** 영어 표시 사전. 표시 언어가 영어일 때만 app root가 불러온다. */
export function loadEnglishCopy() {
  return (require('./copy.en') as typeof import('./copy.en')).englishCopy;
}
