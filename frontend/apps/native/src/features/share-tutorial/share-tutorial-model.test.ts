import { describe, expect, it } from 'vitest';

import {
  INITIAL_SHARE_TUTORIAL_STATE,
  isShareTutorialComplete,
  reduceShareTutorial,
  type ShareTutorialAction,
} from './share-tutorial-model';

const REQUIRED_ACTIONS: readonly ShareTutorialAction[] = [
  { type: 'START_PRACTICE' },
  { type: 'PRESS_SOCIAL_SHARE' },
  { type: 'OPEN_SIMULATED_CHOOSER' },
  { type: 'SELECT_PINPOP_TARGET' },
  { type: 'PRESS_TUTORIAL_SHARE' },
];

function completePractice() {
  return REQUIRED_ACTIONS.reduce(reduceShareTutorial, INITIAL_SHARE_TUTORIAL_STATE);
}

describe('share tutorial rehearsal semantics', () => {
  it('advances only through the causal guided-action sequence', () => {
    let state = INITIAL_SHARE_TUTORIAL_STATE;

    for (const [index, requiredAction] of REQUIRED_ACTIONS.entries()) {
      for (const otherAction of REQUIRED_ACTIONS) {
        if (otherAction.type !== requiredAction.type) {
          expect(reduceShareTutorial(state, otherAction)).toBe(state);
        }
      }
      state = reduceShareTutorial(state, requiredAction);
      expect(isShareTutorialComplete(state)).toBe(index === REQUIRED_ACTIONS.length - 1);
    }
  });

  it('opens completion only after the tutorial share action in the result preview', () => {
    const complete = completePractice();

    expect(complete.stage).toBe('PRACTICE_COMPLETE');
    expect(isShareTutorialComplete(complete)).toBe(true);
  });

  it('repeats from the social-content share-ready state instead of replaying framing', () => {
    expect(reduceShareTutorial(completePractice(), { type: 'REPEAT_PRACTICE' })).toEqual({
      stage: 'SOCIAL_CONTENT',
    });
  });
});
