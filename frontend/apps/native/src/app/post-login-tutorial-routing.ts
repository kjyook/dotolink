import type { AuthReturnTarget } from '@pinpop/shared';

import type { NativeAuthPresentationGeneration, NativeAuthReturnEvent } from '../features/auth';

export type AuthPresentationOrigin = 'NONE' | 'MY_PAGE' | 'ARCHIVE' | 'PLACE_RESOLUTION';

export type ShareTutorialOrigin = 'MANUAL_MY_PAGE' | 'MANUAL_ARCHIVE' | 'POST_LOGIN';

export interface AuthPresentation {
  readonly generation: NativeAuthPresentationGeneration;
  readonly origin: Exclude<AuthPresentationOrigin, 'NONE'>;
  readonly status: 'active' | 'closed' | 'consumed';
}

export interface PostLoginTutorialRoutingState {
  readonly lastPresentationGeneration: NativeAuthPresentationGeneration;
  readonly authPresentation: AuthPresentation | null;
  readonly tutorialOrigin: ShareTutorialOrigin | null;
}

export const INITIAL_POST_LOGIN_TUTORIAL_ROUTING_STATE: PostLoginTutorialRoutingState =
  Object.freeze({
    lastPresentationGeneration: 0,
    authPresentation: null,
    tutorialOrigin: null,
  });

export interface OpenAuthPresentationResult {
  readonly generation: NativeAuthPresentationGeneration;
  readonly state: PostLoginTutorialRoutingState;
}

export type NativeAuthReturnRoutingDecision =
  | Readonly<{
      kind: 'ignored';
      state: PostLoginTutorialRoutingState;
    }>
  | Readonly<{
      kind: 'open-post-login-tutorial';
      state: PostLoginTutorialRoutingState;
    }>
  | Readonly<{
      kind: 'return-from-auth';
      origin: 'NONE' | 'ARCHIVE' | 'PLACE_RESOLUTION';
      state: PostLoginTutorialRoutingState;
      target: AuthReturnTarget;
    }>;

export type ShareTutorialExitDecision =
  | Readonly<{
      kind: 'ignored';
      state: PostLoginTutorialRoutingState;
    }>
  | Readonly<{
      kind: 'exit';
      restoreManualEntryFocus: boolean;
      route: 'map' | 'me' | 'archive';
      state: PostLoginTutorialRoutingState;
    }>;

export function openAuthPresentation(
  state: PostLoginTutorialRoutingState,
  origin: Exclude<AuthPresentationOrigin, 'NONE'>,
): OpenAuthPresentationResult {
  const generation = state.lastPresentationGeneration + 1;
  return {
    generation,
    state: {
      ...state,
      lastPresentationGeneration: generation,
      authPresentation: { generation, origin, status: 'active' },
    },
  };
}

export function closeAuthPresentation(
  state: PostLoginTutorialRoutingState,
): PostLoginTutorialRoutingState {
  const presentation = state.authPresentation;
  if (presentation?.status !== 'active') return state;
  return {
    ...state,
    authPresentation: { ...presentation, status: 'closed' },
  };
}

export function openManualShareTutorial(
  state: PostLoginTutorialRoutingState,
  origin: Extract<ShareTutorialOrigin, 'MANUAL_MY_PAGE' | 'MANUAL_ARCHIVE'> = 'MANUAL_MY_PAGE',
): PostLoginTutorialRoutingState {
  return { ...state, tutorialOrigin: origin };
}

export function createManualShareTutorialEntry(
  open: (origin: Extract<ShareTutorialOrigin, 'MANUAL_MY_PAGE' | 'MANUAL_ARCHIVE'>) => void,
  origin: Extract<ShareTutorialOrigin, 'MANUAL_MY_PAGE' | 'MANUAL_ARCHIVE'>,
): () => void {
  return () => open(origin);
}

export function discardShareTutorial(
  state: PostLoginTutorialRoutingState,
): PostLoginTutorialRoutingState {
  return state.tutorialOrigin === null ? state : { ...state, tutorialOrigin: null };
}

function consumePresentation(
  state: PostLoginTutorialRoutingState,
  presentation: AuthPresentation,
): PostLoginTutorialRoutingState {
  return {
    ...state,
    authPresentation: { ...presentation, status: 'consumed' },
  };
}

export function routeNativeAuthReturn(
  state: PostLoginTutorialRoutingState,
  event: NativeAuthReturnEvent,
): NativeAuthReturnRoutingDecision {
  const presentation = state.authPresentation;

  if (event.presentationGeneration !== null) {
    if (
      presentation?.status !== 'active' ||
      presentation.generation !== event.presentationGeneration
    ) {
      return { kind: 'ignored', state };
    }
  } else if (presentation !== null && presentation.status !== 'active') {
    return { kind: 'ignored', state };
  }

  if (presentation === null) {
    if (event.presentationGeneration !== null) return { kind: 'ignored', state };
    return { kind: 'return-from-auth', origin: 'NONE', state, target: event.target };
  }

  if (presentation.status !== 'active') return { kind: 'ignored', state };

  if (presentation.origin === 'MY_PAGE') {
    if (event.presentationGeneration === null || event.target !== 'me') {
      return { kind: 'ignored', state };
    }
    const consumed = consumePresentation(state, presentation);
    return {
      kind: 'open-post-login-tutorial',
      state: { ...consumed, tutorialOrigin: 'POST_LOGIN' },
    };
  }

  return {
    kind: 'return-from-auth',
    origin: presentation.origin,
    state: consumePresentation(state, presentation),
    target: event.target,
  };
}

export function exitShareTutorial(state: PostLoginTutorialRoutingState): ShareTutorialExitDecision {
  if (state.tutorialOrigin === null) return { kind: 'ignored', state };
  const postLogin = state.tutorialOrigin === 'POST_LOGIN';
  const archive = state.tutorialOrigin === 'MANUAL_ARCHIVE';
  return {
    kind: 'exit',
    restoreManualEntryFocus: !postLogin,
    route: postLogin ? 'map' : archive ? 'archive' : 'me',
    state: discardShareTutorial(state),
  };
}
