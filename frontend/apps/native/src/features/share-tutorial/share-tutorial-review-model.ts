export type ShareTutorialReviewState =
  | { readonly mode: 'PRESENTING'; readonly session: number }
  | { readonly mode: 'READY_TO_RESTART'; readonly session: number };

export type ShareTutorialReviewAction =
  { readonly type: 'EXIT_PRESENTATION' } | { readonly type: 'RESTART_PRESENTATION' };

export const INITIAL_SHARE_TUTORIAL_REVIEW_STATE: ShareTutorialReviewState = {
  mode: 'PRESENTING',
  session: 0,
};

export function reduceShareTutorialReview(
  state: ShareTutorialReviewState,
  action: ShareTutorialReviewAction,
): ShareTutorialReviewState {
  if (state.mode === 'PRESENTING' && action.type === 'EXIT_PRESENTATION') {
    return { mode: 'READY_TO_RESTART', session: state.session };
  }

  if (state.mode === 'READY_TO_RESTART' && action.type === 'RESTART_PRESENTATION') {
    return { mode: 'PRESENTING', session: state.session + 1 };
  }

  return state;
}
