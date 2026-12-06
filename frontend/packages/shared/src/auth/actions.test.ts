import { describe, expect, it } from "vitest";

import {
  ACCOUNT_DELETION_PENDING_CONTEXTS,
  AUTH_ACCOUNT_DISABLED_CONTEXTS,
  AUTH_INTERNAL_RETRYABLE_CONTEXTS,
  projectAccountDeletionAction,
  projectAccountDeletionPendingAction,
  projectAuthAccountDisabledAction,
  projectAuthInternalRetryableAction,
  projectAuthLogoutAction,
  projectNativeTicketExchangeAction,
  projectSignupContinuationClosedAction,
  projectAuthCallbackOutcomeAction,
  projectAuthProblemAction,
  projectAuthTransportFailureAction,
  projectLoginAttemptCsrfAction,
  projectSignupContinuationAction,
  projectSignupContinuationForbiddenAction,
} from "./actions";
import {
  AUTH_CALLBACK_OUTCOMES,
  AUTH_CHANNELS,
  AUTH_PROBLEM_CODES,
  AUTH_PROBLEM_RETRYABLE,
  type SignupContinuationState,
} from "./types";

const PENDING: SignupContinuationState = {
  schemaVersion: "1",
  state: "signup-policy-required",
  policy: {
    termsVersion: "2026-08-01",
    privacyVersion: "2026-08-01",
    termsPath: "/legal/terms/2026-08-01",
    privacyPath: "/legal/privacy/2026-08-01",
  },
  expiresAt: "2026-08-15T07:40:00Z",
};

const REPLAYABLE: SignupContinuationState = {
  schemaVersion: "1",
  state: "signup-completion-replayable",
  replayExpiresAt: "2026-08-15T07:30:30Z",
};

describe("auth client action projection", () => {
  it("maps every problem code on both channels", () => {
    for (const code of AUTH_PROBLEM_CODES) {
      for (const channel of AUTH_CHANNELS) {
        const action = projectAuthProblemAction(code, channel);
        expect(action.code).toBe(code);
        expect(action.channel).toBe(channel);
        expect(typeof action.retryable).toBe("boolean");
        expect(action.cleanup).toBeTypeOf("string");
        expect(action.next).toBeTypeOf("string");
      }
    }
  });

  it("keeps retryable identical across channels", () => {
    for (const code of AUTH_PROBLEM_CODES) {
      expect(projectAuthProblemAction(code, "web").retryable).toBe(
        projectAuthProblemAction(code, "native").retryable,
      );
    }
  });

  // The parser and this projection hold the same fact in two hand-maintained
  // tables. If they ever diverge the parser rejects a body that the projection
  // would have reported with the opposite retryability, so pin them together.
  it("agrees with the parser's retryable table", () => {
    for (const code of AUTH_PROBLEM_CODES) {
      for (const channel of AUTH_CHANNELS) {
        expect(projectAuthProblemAction(code, channel).retryable).toBe(
          AUTH_PROBLEM_RETRYABLE[code],
        );
      }
    }
  });

  it("never clears credentials on a retryable transport failure", () => {
    for (const channel of AUTH_CHANNELS) {
      const action = projectAuthTransportFailureAction(channel);
      expect(action.cleanup).toBe("none");
      expect(action.retryable).toBe(true);
      expect(action.next).toBe("retry-after-backoff");
    }
  });
});

describe("signup continuation state transitions", () => {
  // A still-valid continuation survives a policy bump; the user resubmits
  // current consent without another OAuth and the original expiry is untouched.
  it("preserves the continuation on AUTH_POLICY_VERSION_STALE", () => {
    for (const channel of AUTH_CHANNELS) {
      const action = projectAuthProblemAction(
        "AUTH_POLICY_VERSION_STALE",
        channel,
      );
      expect(action.cleanup).toBe("none");
      expect(action.retryable).toBe(true);
      expect(action.next).toBe("resubmit-current-consent");
      expect(action.consentReload).toBe(
        channel === "web" ? "continuation-current" : "public-bootstrap",
      );
    }
  });

  it.each([
    "AUTH_SIGNUP_CONTINUATION_INVALID",
    "AUTH_SIGNUP_CONTINUATION_EXPIRED",
    "AUTH_SIGNUP_CONTINUATION_REPLAYED",
  ] as const)("clears only the selected signup state on %s", (code) => {
    const web = projectAuthProblemAction(code, "web");
    expect(web.cleanup).toBe("web-signup-cookie-only");
    expect(web.next).toBe("restart-login");
    expect(web.retryable).toBe(false);

    const native = projectAuthProblemAction(code, "native");
    expect(native.cleanup).toBe("native-signup-handoff-only");
    expect(native.next).toBe("restart-login");
    expect(native.retryable).toBe(false);
  });

  // A rejected Origin/CSRF/Fetch Metadata check is refused before lookup, so it
  // must not touch any cookie.
  it.each(["AUTH_CSRF_INVALID", "AUTH_FORBIDDEN"] as const)(
    "mutates no cookie for signup-continuation %s",
    (code) => {
      const action = projectSignupContinuationForbiddenAction(code);
      expect(action.cleanup).toBe("none");
      expect(action.channel).toBe("web");
    },
  );

  // The rebind endpoint needs a refresh cookie a first-time signup does not
  // have. Attempting it would surface as a missing refresh, and treating that
  // as terminal would clear the continuation this rejection must preserve.
  it("does not rebind CSRF during a signup continuation", () => {
    expect(
      projectSignupContinuationForbiddenAction("AUTH_CSRF_INVALID").next,
    ).toBe("none");
    // The session-bound flow keeps the rebind, so the step stays reachable.
    expect(projectAuthProblemAction("AUTH_CSRF_INVALID", "web").next).toBe(
      "csrf-rebind-once",
    );
  });
});

describe("signup continuation state projection", () => {
  // The consent was already submitted and only the response was lost, so the
  // client must not reopen the policy UI.
  it("replays instead of reopening the policy UI", () => {
    const action = projectSignupContinuationAction(REPLAYABLE);
    expect(action.next).toBe("replay-signup-completion");
    expect(action.cleanup).toBe("none");
  });

  it("completes the same continuation while policy is still pending", () => {
    const action = projectSignupContinuationAction(PENDING);
    expect(action.next).toBe("complete-signup-continuation");
    expect(action.cleanup).toBe("none");
  });

  // The continuation state is published by a Web-only endpoint; a Native client
  // recovers by retrying its original ticket and verifier instead.
  it("is Web only", () => {
    expect(projectSignupContinuationAction(PENDING).channel).toBe("web");
    expect(projectSignupContinuationAction(REPLAYABLE).channel).toBe("web");
  });
});

describe("callback outcome projection", () => {
  it("covers every closed outcome on both channels", () => {
    for (const outcome of AUTH_CALLBACK_OUTCOMES) {
      for (const channel of AUTH_CHANNELS) {
        expect(projectAuthCallbackOutcomeAction(outcome, channel).outcome).toBe(
          outcome,
        );
      }
    }
  });

  // The Native handoff verifier completes the continuation without a second
  // provider round trip, so it must survive this outcome.
  it("preserves the Native handoff on signup-policy-required", () => {
    expect(
      projectAuthCallbackOutcomeAction("signup-policy-required", "native")
        .cleanup,
    ).toBe("none");
    expect(
      projectAuthCallbackOutcomeAction("signup-policy-required", "web").cleanup,
    ).toBe("web-login-binding-only");
  });

  it("clears the stale signup cookie on a Web deletion-pending callback", () => {
    expect(
      projectAuthCallbackOutcomeAction("deletion-pending", "web").cleanup,
    ).toBe("web-login-binding-and-signup-cookie");
    // The JSON problem has no callback context and therefore cannot infer a
    // cookie mutation. Callback cleanup stays on the out-of-band outcome.
    expect(
      projectAuthProblemAction("AUTH_ACCOUNT_DELETION_PENDING", "web").cleanup,
    ).toBe("none");
  });

  // Only the retryable outcome restarts on its own. A terminal outcome can mean
  // the account itself is unavailable, and the closed wire set cannot tell that
  // apart from a provider failure, so an automatic restart would redirect a
  // non-active account straight back to the provider.
  it("only auto-restarts on the retryable outcome", () => {
    expect(
      projectAuthCallbackOutcomeAction("retryable-error", "web").next,
    ).toBe("restart-login");
    for (const outcome of ["cancelled", "terminal-error"] as const) {
      for (const channel of AUTH_CHANNELS) {
        expect(projectAuthCallbackOutcomeAction(outcome, channel).next).toBe(
          "none",
        );
      }
    }
  });

  // A terminal callback still clears only the selected login handoff, so the
  // ambient session and install state survive.
  it("clears only the selected login handoff on a terminal outcome", () => {
    expect(
      projectAuthCallbackOutcomeAction("terminal-error", "web").cleanup,
    ).toBe("web-login-binding-only");
    expect(
      projectAuthCallbackOutcomeAction("terminal-error", "native").cleanup,
    ).toBe("native-login-handoff-only");
  });
});

describe("refresh outcome projection", () => {
  // Web has five cookies to expire; Native distinguishes a malformed request
  // from an actually invalid credential.
  it("clears all five Web cookies on refresh missing or invalid", () => {
    for (const code of [
      "AUTH_REFRESH_MISSING",
      "AUTH_REFRESH_INVALID",
    ] as const) {
      const action = projectAuthProblemAction(code, "web");
      expect(action.cleanup).toBe("web-all-five-cookies");
      expect(action.retryable).toBe(false);
    }
  });

  // The approved rows for these prescribe cleanup and nothing else, and Web is
  // explicit that the five-cookie clear ends in an anonymous return. Restarting
  // would reach the provider again on the next failure, which is the loop the
  // terminal cleanup exists to end. Only the ambiguous-expiry row says "require
  // login" in words, so it is the one that keeps the restart.
  it.each([
    "AUTH_REFRESH_MISSING",
    "AUTH_REFRESH_INVALID",
    "AUTH_REFRESH_EXPIRED",
    "AUTH_SESSION_REVOKED",
    "AUTH_REFRESH_REUSED",
  ] as const)("clears and stops rather than restarting on %s", (code) => {
    for (const channel of AUTH_CHANNELS) {
      expect(projectAuthProblemAction(code, channel).next).toBe("none");
    }
  });

  it("still requires a login where the contract says so", () => {
    for (const channel of AUTH_CHANNELS) {
      expect(
        projectAuthProblemAction("AUTH_REFRESH_AMBIGUOUS_EXPIRED", channel)
          .next,
      ).toBe("restart-login");
    }
  });

  it("preserves Native state for a malformed refresh request", () => {
    const action = projectAuthProblemAction("AUTH_REQUEST_INVALID", "native");
    expect(action.cleanup).toBe("none");
    expect(action.next).toBe("none");
    expect(action.retryable).toBe(false);
  });

  it("clears only refresh and pending request for Native invalid refresh", () => {
    const action = projectAuthProblemAction("AUTH_REFRESH_INVALID", "native");
    expect(action.cleanup).toBe("native-refresh-pending-only");
    expect(action.cleanup).not.toBe("native-session");
  });

  // Only Native has pending sessions and the Bearer the confirm endpoint takes.
  it("confirms a pending session on Native only", () => {
    expect(
      projectAuthProblemAction("AUTH_SESSION_CONFIRMATION_REQUIRED", "native")
        .next,
    ).toBe("confirm-session");
    const web = projectAuthProblemAction(
      "AUTH_SESSION_CONFIRMATION_REQUIRED",
      "web",
    );
    expect(web.next).toBe("none");
    expect(web.cleanup).toBe("none");
  });

  it("keeps access errors non-destructive until one refresh result", () => {
    for (const code of [
      "AUTH_ACCESS_MISSING",
      "AUTH_ACCESS_EXPIRED",
      "AUTH_ACCESS_INVALID",
    ] as const) {
      for (const channel of AUTH_CHANNELS) {
        const action = projectAuthProblemAction(code, channel);
        expect(action.cleanup).toBe("none");
        expect(action.next).toBe("refresh-once");
        expect(action.retryable).toBe(true);
      }
    }
  });
});

describe("terminal outcomes that must not restart login", () => {
  // The approved row asks for a fresh login only when the single callback
  // provider call did not complete. Restarting on every 503 would turn a
  // provider outage into a redirect loop.
  it("surfaces unavailability instead of restarting on a plain 503", () => {
    for (const channel of AUTH_CHANNELS) {
      const action = projectAuthProblemAction(
        "AUTH_PROVIDER_UNAVAILABLE",
        channel,
      );
      expect(action.next).toBe("show-unavailable");
      expect(action.cleanup).toBe("none");
      expect(action.retryable).toBe(true);
    }
    // The callback reading still restarts, so the two contexts stay distinct.
    expect(
      projectAuthCallbackOutcomeAction("retryable-error", "web").next,
    ).toBe("restart-login");
  });

  // "The next explicit attempt replaces it" is the user's attempt. Restarting
  // here would redirect a browser that keeps failing the check, over and over.
  it("waits for an explicit retry after a binding rejection", () => {
    for (const channel of AUTH_CHANNELS) {
      const action = projectAuthProblemAction(
        "AUTH_LOGIN_BINDING_INVALID",
        channel,
      );
      expect(action.next).toBe("none");
      expect(action.cleanup).toBe("none");
    }
    // A generic bad state is a different row and does restart.
    expect(
      projectAuthProblemAction("AUTH_LOGIN_STATE_INVALID", "web").next,
    ).toBe("restart-login");
  });
});

describe("deletion-pending context discrimination", () => {
  // A tombstone closes a login at the callback, a continuation already in
  // flight, or a Native membership ticket. Each clears only selected state.
  it("clears the login handoff at the callback", () => {
    expect(projectAccountDeletionPendingAction("callback", "web").cleanup).toBe(
      "web-login-binding-and-signup-cookie",
    );
    expect(
      projectAccountDeletionPendingAction("callback", "native").cleanup,
    ).toBe("native-login-handoff-only");
  });

  // The continuation terminal leaves the login binding alone.
  it("clears only the signup state during a continuation", () => {
    expect(
      projectAccountDeletionPendingAction("signup-continuation", "web").cleanup,
    ).toBe("web-signup-cookie-only");
    expect(
      projectAccountDeletionPendingAction("signup-continuation", "native")
        .cleanup,
    ).toBe("native-signup-handoff-only");
  });

  it("clears only the selected Native login handoff during ticket exchange", () => {
    expect(
      projectAccountDeletionPendingAction("native-ticket", "native").cleanup,
    ).toBe("native-login-handoff-only");
    expect(
      projectAccountDeletionPendingAction("native-ticket", "web").cleanup,
    ).toBe("none");
  });

  // Another provider round trip would end at the same tombstone.
  it("never restarts login in either context", () => {
    for (const context of ACCOUNT_DELETION_PENDING_CONTEXTS) {
      for (const channel of AUTH_CHANNELS) {
        expect(projectAccountDeletionPendingAction(context, channel).next).toBe(
          "none",
        );
      }
    }
  });

  // The flat table has no endpoint discriminator, so it must never guess which
  // selected handoff to clear.
  it("keeps the generic problem projection mutation-free", () => {
    for (const channel of AUTH_CHANNELS) {
      expect(
        projectAuthProblemAction("AUTH_ACCOUNT_DELETION_PENDING", channel)
          .cleanup,
      ).toBe("none");
    }
  });
});

describe("pre-fence retryable context discrimination", () => {
  it("preserves generic authenticated state", () => {
    for (const channel of AUTH_CHANNELS) {
      const action = projectAuthInternalRetryableAction(
        "authenticated-session",
        channel,
      );
      expect(action.cleanup).toBe("none");
      expect(action.next).toBe("retry-after-backoff");
    }
  });

  it("clears only the selected signup state before a fresh login", () => {
    expect(
      projectAuthInternalRetryableAction("signup-continuation", "web").cleanup,
    ).toBe("web-signup-cookie-only");
    expect(
      projectAuthInternalRetryableAction("signup-continuation", "native")
        .cleanup,
    ).toBe("native-signup-handoff-only");
    for (const channel of AUTH_CHANNELS) {
      expect(
        projectAuthInternalRetryableAction("signup-continuation", channel).next,
      ).toBe("restart-login");
    }
  });

  it("clears only a valid Native ticket handoff", () => {
    expect(
      projectAuthInternalRetryableAction("native-ticket", "native").cleanup,
    ).toBe("native-login-handoff-only");
    expect(
      projectAuthInternalRetryableAction("native-ticket", "native").next,
    ).toBe("restart-login");
    expect(
      projectAuthInternalRetryableAction("native-ticket", "web").cleanup,
    ).toBe("none");
  });

  it("covers every declared endpoint context", () => {
    expect(AUTH_INTERNAL_RETRYABLE_CONTEXTS).toEqual([
      "authenticated-session",
      "signup-continuation",
      "native-ticket",
    ]);
  });
});

describe("signup continuation closed projection", () => {
  // Completion and cancel retire the same selected signup state.
  it.each(["completed", "cancelled"] as const)(
    "clears only the selected signup state on %s",
    (outcome) => {
      expect(
        projectSignupContinuationClosedAction(outcome, "web").cleanup,
      ).toBe("web-signup-cookie-only");
      expect(
        projectSignupContinuationClosedAction(outcome, "native").cleanup,
      ).toBe("native-signup-handoff-only");
    },
  );

  it("never starts a login", () => {
    for (const outcome of ["completed", "cancelled"] as const) {
      for (const channel of AUTH_CHANNELS) {
        expect(
          projectSignupContinuationClosedAction(outcome, channel).next,
        ).not.toBe("restart-login");
      }
    }
  });

  // A Native completion receives the same unconfirmed session a ticket exchange
  // does, so it carries the same confirmation step.
  it("confirms only the Native completion", () => {
    expect(
      projectSignupContinuationClosedAction("completed", "native").next,
    ).toBe("confirm-session");
    expect(
      projectSignupContinuationClosedAction("completed", "native").next,
    ).toBe(projectNativeTicketExchangeAction().next);
  });

  // A cancel issues no session, and a Web session is active when it commits.
  it.each([
    ["completed", "web"],
    ["cancelled", "web"],
    ["cancelled", "native"],
  ] as const)("has nothing to confirm for %s on %s", (outcome, channel) => {
    expect(projectSignupContinuationClosedAction(outcome, channel).next).toBe(
      "none",
    );
  });
});

describe("Native ticket lifecycle channel discrimination", () => {
  // The exchange endpoint and the ticket bound to its verifier are Native only,
  // and that endpoint refuses cookies, so a Web occurrence is drift. Restarting
  // would send a browser with no ticket to the provider, repeatedly.
  it.each([
    "AUTH_TICKET_INVALID",
    "AUTH_TICKET_EXPIRED",
    "AUTH_TICKET_REPLAYED",
  ] as const)("closes on Web and restarts on Native for %s", (code) => {
    const web = projectAuthProblemAction(code, "web");
    expect(web.next).toBe("none");
    expect(web.cleanup).toBe("none");

    const native = projectAuthProblemAction(code, "native");
    expect(native.next).toBe("restart-login");
    expect(native.cleanup).toBe("native-login-handoff-only");
  });
});

describe("Native ticket exchange success projection", () => {
  // The approved vault rule clears the handoff on exchange completion, next to
  // the cancel and terminal outcomes that already had projections.
  it("clears the spent login handoff and nothing else", () => {
    const action = projectNativeTicketExchangeAction();
    expect(action.channel).toBe("native");
    expect(action.cleanup).toBe("native-login-handoff-only");
  });

  it("matches the terminal ticket outcomes' cleanup", () => {
    expect(projectNativeTicketExchangeAction().cleanup).toBe(
      projectAuthProblemAction("AUTH_TICKET_EXPIRED", "native").cleanup,
    );
  });

  // The session arrives unconfirmed and is revoked if the window passes, so the
  // step has to name the confirmation rather than leave the caller to find it.
  it("schedules the confirmation the session still needs", () => {
    expect(projectNativeTicketExchangeAction().next).toBe("confirm-session");
  });
});

describe("logout success projection", () => {
  // The approved cookie table puts logout success and withdrawal in one row.
  it("clears the same terminal state as a withdrawal", () => {
    for (const channel of AUTH_CHANNELS) {
      expect(projectAuthLogoutAction(channel).cleanup).toBe(
        projectAccountDeletionAction(204, channel).cleanup,
      );
    }
  });

  it("uses the channel's terminal cleanup scope", () => {
    expect(projectAuthLogoutAction("web").cleanup).toBe("web-all-five-cookies");
    expect(projectAuthLogoutAction("native").cleanup).toBe("native-session");
  });

  // The user asked to leave; sending them back to the provider would undo it.
  it("does not restart login", () => {
    for (const channel of AUTH_CHANNELS) {
      expect(projectAuthLogoutAction(channel).next).toBe("none");
    }
  });
});

describe("account deletion success projection", () => {
  // Both approved statuses mean the local delete already committed, so the
  // client cannot distinguish them by how much it clears.
  it("clears the same terminal state for 202 and 204", () => {
    for (const channel of AUTH_CHANNELS) {
      const accepted = projectAccountDeletionAction(202, channel);
      const deleted = projectAccountDeletionAction(204, channel);
      expect(accepted.cleanup).toBe(deleted.cleanup);
      expect(accepted.next).toBe("none");
      expect(deleted.next).toBe("none");
    }
  });

  it("uses the channel's terminal cleanup scope", () => {
    expect(projectAccountDeletionAction(202, "web").cleanup).toBe(
      "web-all-five-cookies",
    );
    expect(projectAccountDeletionAction(204, "native").cleanup).toBe(
      "native-session",
    );
  });

  // The callback projector preserves ambient credentials, so it must not be
  // mistaken for the withdrawal outcome even though both say deletion-pending.
  it("differs from the deletion-pending callback outcome", () => {
    expect(
      projectAuthCallbackOutcomeAction("deletion-pending", "native").cleanup,
    ).not.toBe(projectAccountDeletionAction(202, "native").cleanup);
  });
});

describe("CSRF rebind channel discrimination", () => {
  // The rebind endpoint is approved as Web-only recovery and needs a refresh
  // cookie Native never holds, so Native must not be told to call it.
  it("rebinds on Web and fails closed on Native", () => {
    expect(projectAuthProblemAction("AUTH_CSRF_INVALID", "web").next).toBe(
      "csrf-rebind-once",
    );
    const native = projectAuthProblemAction("AUTH_CSRF_INVALID", "native");
    expect(native.next).toBe("none");
    expect(native.cleanup).toBe("none");
  });

  it("prepares anonymous CSRF instead of calling session rebind for login", () => {
    const loginAttempt = projectLoginAttemptCsrfAction();
    expect(loginAttempt.code).toBe("AUTH_CSRF_INVALID");
    expect(loginAttempt.channel).toBe("web");
    expect(loginAttempt.retryable).toBe(true);
    expect(loginAttempt.cleanup).toBe("none");
    expect(loginAttempt.next).toBe("prepare-anonymous-csrf-once");
    expect(loginAttempt.next).not.toBe(
      projectAuthProblemAction("AUTH_CSRF_INVALID", "web").next,
    );
  });
});

describe("account disabled context discrimination", () => {
  // The callback is absent by design: it returns a redirect carrying a closed
  // outcome, not a problem body, so no client could reach a callback branch.
  it("covers every declared context", () => {
    expect(AUTH_ACCOUNT_DISABLED_CONTEXTS).toEqual([
      "authenticated-session",
      "signup-continuation",
    ]);
  });

  it("uses terminal cleanup only in an authenticated session", () => {
    expect(
      projectAuthAccountDisabledAction("authenticated-session", "web").cleanup,
    ).toBe("web-all-five-cookies");
    expect(
      projectAuthAccountDisabledAction("authenticated-session", "native")
        .cleanup,
    ).toBe("native-session");
  });

  // The same identity cannot obtain a replacement session, so no context may
  // spend a provider round trip that is guaranteed to terminate at the callback.
  it("never restarts login in any context", () => {
    for (const context of AUTH_ACCOUNT_DISABLED_CONTEXTS) {
      for (const channel of AUTH_CHANNELS) {
        expect(projectAuthAccountDisabledAction(context, channel).next).toBe(
          "none",
        );
      }
      expect(
        projectAuthProblemAction("AUTH_ACCOUNT_DISABLED", "web").next,
      ).toBe("none");
    }
  });

  // A non-active identity must close, not bounce back to the provider. An
  // automatic restart would loop straight into another Kakao redirect.
  it("closes rather than restarting login outside an authenticated session", () => {
    for (const channel of AUTH_CHANNELS) {
      expect(
        projectAuthAccountDisabledAction("signup-continuation", channel).next,
      ).toBe("none");
    }
  });

  // Callback and signup contexts preserve ambient session and install state.
  it("clears only the selected signup state outside an authenticated session", () => {
    expect(
      projectAuthAccountDisabledAction("signup-continuation", "web").cleanup,
    ).toBe("web-signup-cookie-only");
    expect(
      projectAuthAccountDisabledAction("signup-continuation", "native").cleanup,
    ).toBe("native-signup-handoff-only");
  });
});
