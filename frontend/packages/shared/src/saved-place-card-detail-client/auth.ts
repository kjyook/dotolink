import {
  projectAuthProblemAction,
  type AuthChannel,
  type AuthProblemCode,
} from "../auth";
import {
  SAVED_PLACE_LIBRARY_COPY,
  projectSavedPlaceLibraryAuthAction,
} from "../saved-place-card-library-list-client";
import type {
  SavedPlaceCardDetailAuthPresentation,
  SavedPlaceCardDetailCopy,
} from "./types";

const recoveringCopy: SavedPlaceCardDetailCopy = Object.freeze({
  title: null,
  body: "카드 정보를 불러오고 있어요",
  actionLabel: null,
});

export interface SavedPlaceCardDetailAuthProjectionInput {
  readonly code: AuthProblemCode;
  readonly channel: AuthChannel;
  readonly alreadyRanAutomaticAuth: boolean;
  readonly retryNotBeforeEpochMs?: number | null;
}

export function projectSavedPlaceCardDetailAuthProblem(
  input: SavedPlaceCardDetailAuthProjectionInput,
): SavedPlaceCardDetailAuthPresentation {
  const sourceProjection = projectSavedPlaceLibraryAuthAction(
    projectAuthProblemAction(input.code, input.channel),
    {
      channel: input.channel,
      alreadyRanAutomaticAuth: input.alreadyRanAutomaticAuth,
      retryNotBeforeEpochMs: input.retryNotBeforeEpochMs,
    },
  );

  switch (sourceProjection.result) {
    case "auto-auth-once":
      return Object.freeze({
        channel: input.channel,
        phase: "AUTH_RECOVERING",
        copy: recoveringCopy,
        action: null,
        cleanup: sourceProjection.cleanup,
        sourceProjection,
      });
    case "retryable":
      if (sourceProjection.action === "confirm-session") {
        return Object.freeze({
          channel: input.channel,
          phase: "AUTH_CONFIRM_SESSION",
          copy: SAVED_PLACE_LIBRARY_COPY.initial.confirmation,
          action: Object.freeze({ type: "CONFIRM_SESSION" }),
          cleanup: sourceProjection.cleanup,
          sourceProjection,
        });
      }
      return Object.freeze({
        channel: input.channel,
        phase: "AUTH_RETRYABLE",
        copy: SAVED_PLACE_LIBRARY_COPY.initial.retryable,
        action: Object.freeze({
          type: "RETRY",
          retryNotBeforeEpochMs: sourceProjection.retryNotBeforeEpochMs,
        }),
        cleanup: sourceProjection.cleanup,
        sourceProjection,
      });
    case "auth-required":
      if (sourceProjection.action === "show-policy-consent") {
        return Object.freeze({
          channel: input.channel,
          phase: "AUTH_POLICY_REQUIRED",
          copy: SAVED_PLACE_LIBRARY_COPY.initial.policy,
          action: Object.freeze({ type: "SHOW_POLICY_CONSENT" }),
          cleanup: sourceProjection.cleanup,
          sourceProjection,
        });
      }
      return Object.freeze({
        channel: input.channel,
        phase: "AUTH_LOGIN_REQUIRED",
        copy: SAVED_PLACE_LIBRARY_COPY.initial.login,
        action: Object.freeze({ type: "LOGIN" }),
        cleanup: sourceProjection.cleanup,
        sourceProjection,
      });
    case "terminal":
      return Object.freeze({
        channel: input.channel,
        phase: "AUTH_TERMINAL",
        copy: SAVED_PLACE_LIBRARY_COPY.initial.terminal,
        action: null,
        cleanup: sourceProjection.cleanup,
        sourceProjection,
      });
  }
}

export function projectSavedPlaceCardDetailRecoveryFailure(
  current: SavedPlaceCardDetailAuthPresentation,
): SavedPlaceCardDetailAuthPresentation {
  return Object.freeze({
    channel: current.channel,
    phase: "AUTH_LOGIN_REQUIRED",
    copy: SAVED_PLACE_LIBRARY_COPY.initial.login,
    action: Object.freeze({ type: "LOGIN" }),
    cleanup: current.cleanup,
    sourceProjection: current.sourceProjection,
  });
}

export function projectSavedPlaceCardDetailConfirmedSession(
  current: SavedPlaceCardDetailAuthPresentation,
): SavedPlaceCardDetailAuthPresentation {
  if (current.phase !== "AUTH_CONFIRM_SESSION") return current;
  return Object.freeze({
    channel: current.channel,
    phase: "AUTH_RETRYABLE",
    copy: Object.freeze({
      title: SAVED_PLACE_LIBRARY_COPY.initial.confirmation.title,
      body: SAVED_PLACE_LIBRARY_COPY.initial.confirmation.body,
      actionLabel: SAVED_PLACE_LIBRARY_COPY.initial.retryable.actionLabel,
    }),
    action: Object.freeze({
      type: "RETRY",
      retryNotBeforeEpochMs: null,
    }),
    cleanup: current.cleanup,
    sourceProjection: current.sourceProjection,
  });
}
