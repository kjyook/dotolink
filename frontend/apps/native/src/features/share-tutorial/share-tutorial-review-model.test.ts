import { describe, expect, it } from 'vitest';

import {
  INITIAL_SHARE_TUTORIAL_REVIEW_STATE,
  reduceShareTutorialReview,
} from './share-tutorial-review-model';

describe('share tutorial development review harness', () => {
  it('turns explicit exit into a restartable review state without a product destination', () => {
    const exited = reduceShareTutorialReview(INITIAL_SHARE_TUTORIAL_REVIEW_STATE, {
      type: 'EXIT_PRESENTATION',
    });
    expect(exited.mode).toBe('READY_TO_RESTART');

    const restarted = reduceShareTutorialReview(exited, {
      type: 'RESTART_PRESENTATION',
    });
    expect(restarted.mode).toBe('PRESENTING');
    expect(restarted.session).toBeGreaterThan(exited.session);
  });

  it('ignores review actions that are invalid for the current mode', () => {
    expect(
      reduceShareTutorialReview(INITIAL_SHARE_TUTORIAL_REVIEW_STATE, {
        type: 'RESTART_PRESENTATION',
      }),
    ).toBe(INITIAL_SHARE_TUTORIAL_REVIEW_STATE);
  });
});
