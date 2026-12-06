import fixtureImageSource from './assets/social-background/fixture-image.png';
import fixtureVideoSource from './assets/social-background/fixture-video.mp4';
import fixtureVideoPosterSource from './assets/social-background/fixture-video-poster.png';

import type { ShareTutorialSocialBackground } from './share-tutorial-social-background';

/** Test-only repository fixtures. Production composition must never import this module. */
export const SHARE_TUTORIAL_SOCIAL_BACKGROUND_TEST_FIXTURES = {
  image: {
    kind: 'bundled-image',
    source: fixtureImageSource,
  },
  synthetic: {
    kind: 'synthetic',
  },
  video: {
    kind: 'bundled-video',
    posterSource: fixtureVideoPosterSource,
    source: fixtureVideoSource,
  },
} as const satisfies Readonly<Record<string, ShareTutorialSocialBackground>>;
