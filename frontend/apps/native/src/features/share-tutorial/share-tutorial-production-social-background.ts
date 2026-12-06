import posterSource from './assets/social-background/production/tutorial-social-background-poster.png';
import videoSource from './assets/social-background/production/tutorial-social-background.mp4';

import type { ShareTutorialSocialBackground } from './share-tutorial-social-background';

/** Opaque production asset selected by the product owner for the SOCIAL_CONTENT stage. */
export const SHARE_TUTORIAL_PRODUCTION_SOCIAL_BACKGROUND: ShareTutorialSocialBackground = {
  kind: 'bundled-video',
  posterSource,
  source: videoSource,
};
