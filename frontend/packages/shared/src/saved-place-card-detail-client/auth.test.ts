import { describe, expect, it } from "vitest";

import {
  AUTH_PROBLEM_CODES,
  projectAuthProblemAction,
  type AuthChannel,
} from "../auth";
import {
  SAVED_PLACE_LIBRARY_COPY,
  projectSavedPlaceLibraryAuthAction,
} from "../saved-place-card-library-list-client";
import {
  projectSavedPlaceCardDetailAuthProblem,
} from "./auth";
import {
  activateSavedPlaceCardDetailAuthAction,
  applySavedPlaceCardDetailAuth,
  completeSavedPlaceCardDetailAutomaticAuth,
  completeSavedPlaceCardDetailSessionConfirmation,
  createSavedPlaceCardDetailClientState,
  retrySavedPlaceCardDetail,
  startSavedPlaceCardDetail,
} from "./state";

const CARD_ID = "10000000-0000-4000-8000-000000000149";

const expectedPhase = (
  result: ReturnType<typeof projectSavedPlaceLibraryAuthAction>,
) => {
  switch (result.result) {
    case "auto-auth-once":
      return "AUTH_RECOVERING";
    case "retryable":
      return result.action === "confirm-session"
        ? "AUTH_CONFIRM_SESSION"
        : "AUTH_RETRYABLE";
    case "auth-required":
      return result.action === "show-policy-consent"
        ? "AUTH_POLICY_REQUIRED"
        : "AUTH_LOGIN_REQUIRED";
    case "terminal":
      return "AUTH_TERMINAL";
  }
};

describe("saved place card detail Auth projection", () => {
  it("reuses every canonical private-GET projection without a fallback Auth table", () => {
    for (const code of AUTH_PROBLEM_CODES) {
      for (const channel of ["web", "native"] as const) {
        for (const alreadyRanAutomaticAuth of [false, true]) {
          const retryNotBeforeEpochMs =
            code === "AUTH_RATE_LIMITED" ? 12_345 : null;
          const expected = projectSavedPlaceLibraryAuthAction(
            projectAuthProblemAction(code, channel),
            {
              channel,
              alreadyRanAutomaticAuth,
              retryNotBeforeEpochMs,
            },
          );
          const detail = projectSavedPlaceCardDetailAuthProblem({
            code,
            channel,
            alreadyRanAutomaticAuth,
            retryNotBeforeEpochMs,
          });
          expect(detail.sourceProjection).toEqual(expected);
          expect(detail.cleanup).toBe(expected.cleanup);
          expect(detail.phase).toBe(expectedPhase(expected));
          if (detail.phase === "AUTH_RETRYABLE") {
            expect(detail.copy).toBe(SAVED_PLACE_LIBRARY_COPY.initial.retryable);
          }
          if (detail.phase === "AUTH_LOGIN_REQUIRED") {
            expect(detail.copy).toBe(SAVED_PLACE_LIBRARY_COPY.initial.login);
          }
          if (detail.phase === "AUTH_POLICY_REQUIRED") {
            expect(detail.copy).toBe(SAVED_PLACE_LIBRARY_COPY.initial.policy);
          }
          if (detail.phase === "AUTH_TERMINAL") {
            expect(detail.copy).toBe(SAVED_PLACE_LIBRARY_COPY.initial.terminal);
          }
        }
      }
    }
  });

  it("keeps invalid retry-not-before fail-closed and confirmation Native-only", () => {
    for (const retryNotBeforeEpochMs of [null, Number.NaN, -1]) {
      expect(
        projectSavedPlaceCardDetailAuthProblem({
          code: "AUTH_RATE_LIMITED",
          channel: "web",
          alreadyRanAutomaticAuth: false,
          retryNotBeforeEpochMs,
        }).phase,
      ).toBe("AUTH_TERMINAL");
    }
    expect(
      projectSavedPlaceCardDetailAuthProblem({
        code: "AUTH_SESSION_CONFIRMATION_REQUIRED",
        channel: "native",
        alreadyRanAutomaticAuth: false,
      }).phase,
    ).toBe("AUTH_CONFIRM_SESSION");
    expect(
      projectSavedPlaceCardDetailAuthProblem({
        code: "AUTH_SESSION_CONFIRMATION_REQUIRED",
        channel: "web",
        alreadyRanAutomaticAuth: false,
      }).phase,
    ).toBe("AUTH_TERMINAL");
  });
});

describe("saved place card detail Auth state fencing", () => {
  const active = () =>
    startSavedPlaceCardDetail(createSavedPlaceCardDetailClientState(10), {
      cardId: CARD_ID,
      principalEpoch: 10,
    });

  const applyCode = (
    code: Parameters<typeof projectSavedPlaceCardDetailAuthProblem>[0]["code"],
    channel: AuthChannel = "native",
    retryNotBeforeEpochMs: number | null = null,
  ) => {
    const start = active();
    return applySavedPlaceCardDetailAuth(start.state, {
      fence: start.dispatch!.fence,
      code,
      channel,
      retryNotBeforeEpochMs,
      principalEpochAfterCleanup: 10,
    });
  };

  it("binds every Auth row to the reducer-owned recovery fence", () => {
    for (const code of AUTH_PROBLEM_CODES) {
      for (const channel of ["web", "native"] as const) {
        for (const alreadyRanAutomaticAuth of [false, true]) {
          let start = active();
          if (alreadyRanAutomaticAuth) {
            const recovering = applySavedPlaceCardDetailAuth(start.state, {
              fence: start.dispatch!.fence,
              code: "AUTH_ACCESS_EXPIRED",
              channel: "native",
              principalEpochAfterCleanup: 10,
            });
            start = completeSavedPlaceCardDetailAutomaticAuth(
              recovering.state,
              recovering.state.authOperationFence!,
              "SUCCEEDED",
            );
          }
          const retryNotBeforeEpochMs =
            code === "AUTH_RATE_LIMITED" ? 12_345 : null;
          const expected = projectSavedPlaceCardDetailAuthProblem({
            code,
            channel,
            alreadyRanAutomaticAuth,
            retryNotBeforeEpochMs,
          });
          const applied = applySavedPlaceCardDetailAuth(start.state, {
            fence: start.dispatch!.fence,
            code,
            channel,
            retryNotBeforeEpochMs,
            principalEpochAfterCleanup: 10,
          });
          expect(applied.state.auth).toEqual(expected);
          expect(applied.state.phase).toBe(expected.phase);
          expect(applied.authRuntime?.type ?? null).toBe(
            expected.phase === "AUTH_RECOVERING"
              ? "RUN_AUTOMATIC_AUTH"
              : null,
          );
        }
      }
    }
  });

  it("runs automatic Auth once and carries the exhausted fence into replay", () => {
    const recovering = applyCode("AUTH_ACCESS_EXPIRED");
    expect(recovering.state.phase).toBe("AUTH_RECOVERING");
    expect(recovering.authRuntime).toMatchObject({
      type: "RUN_AUTOMATIC_AUTH",
      operation: "refresh",
    });
    const replay = completeSavedPlaceCardDetailAutomaticAuth(
      recovering.state,
      recovering.state.authOperationFence!,
      "SUCCEEDED",
    );
    expect(replay.dispatch).toMatchObject({
      cause: "AUTH_RECOVERY",
      alreadyRanAutomaticAuth: true,
    });
    expect(replay.state.alreadyRanAutomaticAuth).toBe(true);

    const second = projectSavedPlaceCardDetailAuthProblem({
      code: "AUTH_ACCESS_EXPIRED",
      channel: "native",
      alreadyRanAutomaticAuth: true,
    });
    expect(second.phase).toBe("AUTH_LOGIN_REQUIRED");
    const exhausted = applySavedPlaceCardDetailAuth(replay.state, {
      fence: replay.dispatch!.fence,
      code: "AUTH_ACCESS_EXPIRED",
      channel: "native",
      principalEpochAfterCleanup: 10,
    });
    expect(exhausted.authRuntime).toBeNull();
    expect(exhausted.state.phase).toBe("AUTH_LOGIN_REQUIRED");

    const duplicatePublicStart = startSavedPlaceCardDetail(replay.state, {
      cardId: CARD_ID,
      principalEpoch: 10,
    });
    expect(duplicatePublicStart.state).toBe(replay.state);
    expect(duplicatePublicStart.dispatch).toBeNull();
    const forgedCause = startSavedPlaceCardDetail(
      createSavedPlaceCardDetailClientState(10),
      {
        cardId: CARD_ID,
        principalEpoch: 10,
        cause: "AUTH_RECOVERY",
      } as unknown as Parameters<typeof startSavedPlaceCardDetail>[1],
    );
    expect(forgedCause.dispatch).toBeNull();
  });

  it("projects current recovery failure to login and ignores stale completion", () => {
    const recovering = applyCode("AUTH_ACCESS_EXPIRED");
    const fence = recovering.state.authOperationFence!;
    const failed = completeSavedPlaceCardDetailAutomaticAuth(
      recovering.state,
      fence,
      "FAILED",
    );
    expect(failed.state.phase).toBe("AUTH_LOGIN_REQUIRED");
    expect(failed.state.auth?.copy).toBe(SAVED_PLACE_LIBRARY_COPY.initial.login);

    const stale = { ...fence, detailGeneration: fence.detailGeneration + 1 };
    expect(
      completeSavedPlaceCardDetailAutomaticAuth(
        recovering.state,
        stale,
        "SUCCEEDED",
      ).state,
    ).toBe(recovering.state);
  });

  it("confirms without a detail GET, then exposes only explicit retry", () => {
    const confirmation = applyCode("AUTH_SESSION_CONFIRMATION_REQUIRED");
    expect(confirmation.state.phase).toBe("AUTH_CONFIRM_SESSION");
    const activation = activateSavedPlaceCardDetailAuthAction(
      confirmation.state,
      "native",
    );
    expect(activation.dispatch).toBeNull();
    expect(activation.authRuntime?.type).toBe("CONFIRM_SESSION");

    const unchanged = completeSavedPlaceCardDetailSessionConfirmation(
      confirmation.state,
      confirmation.state.authOperationFence!,
      "FAILED",
    );
    expect(unchanged.state).toBe(confirmation.state);
    expect(
      completeSavedPlaceCardDetailSessionConfirmation(
        confirmation.state,
        confirmation.state.authOperationFence!,
        "NOT_STARTED",
      ).state,
    ).toBe(confirmation.state);
    const completed = completeSavedPlaceCardDetailSessionConfirmation(
      confirmation.state,
      confirmation.state.authOperationFence!,
      "COMPLETED",
    );
    expect(completed.dispatch).toBeNull();
    expect(completed.state).toMatchObject({ phase: "AUTH_RETRYABLE" });
    expect(completed.state.auth?.copy.actionLabel).toBe("다시 시도");
    const retry = retrySavedPlaceCardDetail(completed.state, 0);
    expect(retry.dispatch?.cause).toBe("MANUAL_RETRY");

    const staleState = createSavedPlaceCardDetailClientState(11);
    expect(
      completeSavedPlaceCardDetailSessionConfirmation(
        staleState,
        confirmation.state.authOperationFence!,
        "COMPLETED",
      ).state,
    ).toBe(staleState);
  });

  it("respects backoff and keeps Web versus Native handoff ownership explicit", () => {
    const retryable = applyCode("AUTH_RATE_LIMITED", "native", 5_000);
    expect(retrySavedPlaceCardDetail(retryable.state, 4_999).dispatch)
      .toBeNull();
    expect(retrySavedPlaceCardDetail(retryable.state, 5_000).dispatch)
      .not.toBeNull();

    const login = applyCode("AUTH_REFRESH_AMBIGUOUS_EXPIRED", "native");
    const native = activateSavedPlaceCardDetailAuthAction(
      login.state,
      "native",
    );
    expect(native.authRuntime).toEqual({
      type: "LOGIN",
      channel: "native",
      returnTarget: "archive",
    });
    expect(native.state.canonicalCardId).toBeNull();

    const webLogin = applyCode("AUTH_REFRESH_AMBIGUOUS_EXPIRED", "web");
    const web = activateSavedPlaceCardDetailAuthAction(webLogin.state, "web");
    expect(web.authRuntime).toEqual({ type: "LOGIN", channel: "web" });
    expect(web.state).toBe(webLogin.state);

    const policy = applyCode("AUTH_POLICY_ACCEPTANCE_REQUIRED", "native");
    const nativePolicy = activateSavedPlaceCardDetailAuthAction(
      policy.state,
      "native",
    );
    expect(nativePolicy.authRuntime).toEqual({
      type: "SHOW_POLICY_CONSENT",
      channel: "native",
      returnTarget: "archive",
    });
    expect(nativePolicy.state.canonicalCardId).toBeNull();
  });
});
