export const SHARE_TUTORIAL_STAGES = [
  "INTRODUCTION",
  "SOCIAL_CONTENT",
  "SOURCE_SHARE_SURFACE",
  "SIMULATED_CHOOSER",
  "RESULT_PREVIEW",
  "PRACTICE_COMPLETE",
] as const;

export type ShareTutorialStage = (typeof SHARE_TUTORIAL_STAGES)[number];
export interface ShareTutorialState {
  readonly stage: ShareTutorialStage;
}
export type ShareTutorialAction =
  | { readonly type: "START_PRACTICE" }
  | { readonly type: "PRESS_SOCIAL_SHARE" }
  | { readonly type: "OPEN_SIMULATED_CHOOSER" }
  | { readonly type: "SELECT_PINPOP_TARGET" }
  | { readonly type: "PRESS_TUTORIAL_SHARE" }
  | { readonly type: "REPEAT_PRACTICE" };

export const INITIAL_SHARE_TUTORIAL_STATE: ShareTutorialState = {
  stage: "INTRODUCTION",
};

export function reduceShareTutorial(
  state: ShareTutorialState,
  action: ShareTutorialAction,
): ShareTutorialState {
  if (state.stage === "INTRODUCTION" && action.type === "START_PRACTICE")
    return { stage: "SOCIAL_CONTENT" };
  if (state.stage === "SOCIAL_CONTENT" && action.type === "PRESS_SOCIAL_SHARE")
    return { stage: "SOURCE_SHARE_SURFACE" };
  if (
    state.stage === "SOURCE_SHARE_SURFACE" &&
    action.type === "OPEN_SIMULATED_CHOOSER"
  )
    return { stage: "SIMULATED_CHOOSER" };
  if (
    state.stage === "SIMULATED_CHOOSER" &&
    action.type === "SELECT_PINPOP_TARGET"
  )
    return { stage: "RESULT_PREVIEW" };
  if (
    state.stage === "RESULT_PREVIEW" &&
    action.type === "PRESS_TUTORIAL_SHARE"
  )
    return { stage: "PRACTICE_COMPLETE" };
  if (state.stage === "PRACTICE_COMPLETE" && action.type === "REPEAT_PRACTICE")
    return { stage: "SOCIAL_CONTENT" };
  return state;
}

export function isShareTutorialComplete(state: ShareTutorialState): boolean {
  return state.stage === "PRACTICE_COMPLETE";
}
