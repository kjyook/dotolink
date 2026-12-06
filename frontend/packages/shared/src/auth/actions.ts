/**
 * Channel-discriminated client action projection.
 *
 * Web and Native hold credentials differently, so the same problem code can
 * require different local cleanup. This module is the single place that decides
 * what a client clears and what it does next, so neither app invents its own
 * rule. It is pure: no storage, network, platform or React access.
 */

import {
  AUTH_PROBLEM_CODES,
  type AuthCallbackOutcome,
  type AuthChannel,
  type AuthProblemCode,
  type AuthSignupContinuationStateName,
  type SignupContinuationState,
} from "./types";

/**
 * What local auth state a client removes.
 *
 * Web cookies are HttpOnly, so `web-*` scopes describe what the Backend expires
 * via `Set-Cookie`; the client never assumes a script-side delete succeeded.
 */
export const AUTH_CLEANUP_SCOPES = [
  /** No local mutation at all. */
  "none",
  /** Web terminal: access, refresh, CSRF, login binding and signup cookie. */
  "web-all-five-cookies",
  /** Web signup cookie only; ambient session and login state preserved. */
  "web-signup-cookie-only",
  /** Web login binding only; ambient session preserved. */
  "web-login-binding-only",
  /** Web login binding plus any stale signup cookie; session cookies preserved. */
  "web-login-binding-and-signup-cookie",
  /**
   * Native terminal: memory access, vault refresh, pending request and the
   * selected handoff. Only the install marker survives.
   */
  "native-session",
  /**
   * Native memory access, vault refresh and pending request. The independent
   * login/signup handoff and the install marker are preserved, which is what
   * separates this from a full terminal cleanup.
   */
  "native-refresh-pending-only",
  /** Native selected signup ticket and its verifier only. */
  "native-signup-handoff-only",
  /** Native selected login handoff only. */
  "native-login-handoff-only",
] as const;
export type AuthCleanupScope = (typeof AUTH_CLEANUP_SCOPES)[number];

/** What the client does after applying the cleanup scope. */
export const AUTH_NEXT_STEPS = [
  /** Surface the outcome; take no automatic follow-up. */
  "none",
  /** Start a brand new login, including a fresh provider redirect. */
  "restart-login",
  /** Show active policy links and complete the same continuation, no new OAuth. */
  "complete-signup-continuation",
  /** Reload current consent and resubmit the same continuation, no new OAuth. */
  "resubmit-current-consent",
  /** Send one same-cookie replay POST; do not reopen the policy UI. */
  "replay-signup-completion",
  /** Single-flight refresh once; the refresh result decides further cleanup. */
  "refresh-once",
  /** Wait with jitter, then reload the current session once. */
  "reload-session-once",
  /**
   * Confirm the unconfirmed Native session. Until it activates, the session
   * carries no ordinary private call — only this confirmation, a refresh, and
   * ending the session itself.
   */
  "confirm-session",
  /** Show the current policy consent UI and retain the credential. */
  "show-policy-consent",
  /** Show an unavailable state; do not start a provider attempt. */
  "show-unavailable",
  /** Rebind CSRF once, then retry the original request at most once. */
  "csrf-rebind-once",
  /** Re-read or bootstrap anonymous CSRF, then retry login-attempt once. */
  "prepare-anonymous-csrf-once",
  /** Respect the server backoff and retry later. */
  "retry-after-backoff",
] as const;
export type AuthNextStep = (typeof AUTH_NEXT_STEPS)[number];

/** Where a policy-stale client reloads the current consent descriptor. */
export const AUTH_CONSENT_RELOAD_SOURCES = [
  "continuation-current",
  "public-bootstrap",
] as const;
export type AuthConsentReloadSource =
  (typeof AUTH_CONSENT_RELOAD_SOURCES)[number];

export interface AuthClientAction {
  readonly code: AuthProblemCode;
  readonly channel: AuthChannel;
  readonly retryable: boolean;
  readonly cleanup: AuthCleanupScope;
  readonly next: AuthNextStep;
  readonly consentReload: AuthConsentReloadSource | null;
}

interface ChannelRule {
  readonly retryable: boolean;
  readonly web: {
    readonly cleanup: AuthCleanupScope;
    readonly next: AuthNextStep;
  };
  readonly native: {
    readonly cleanup: AuthCleanupScope;
    readonly next: AuthNextStep;
  };
}

const both = (
  retryable: boolean,
  cleanup: AuthCleanupScope,
  next: AuthNextStep,
): ChannelRule => ({
  retryable,
  web: { cleanup, next },
  native: { cleanup, next },
});

/**
 * Exhaustive code to action table.
 *
 * Every entry mirrors the approved problem/status matrix. A missing entry is a
 * compile error because the record is keyed by the closed code union.
 */
const RULES: Readonly<Record<AuthProblemCode, ChannelRule>> = {
  // Login attempt and callback outcomes.
  AUTH_LOGIN_CANCELLED: {
    retryable: false,
    web: { cleanup: "web-login-binding-only", next: "none" },
    native: { cleanup: "native-login-handoff-only", next: "none" },
  },
  AUTH_LOGIN_STATE_INVALID: both(false, "none", "restart-login"),
  /**
   * An untrusted binding is never cleared; the next explicit attempt replaces
   * it. "Explicit" rules out restarting here: a browser that keeps failing the
   * binding check would be redirected to the provider again and again, and the
   * decision to try once more belongs to the user, not to this projection.
   */
  AUTH_LOGIN_BINDING_INVALID: both(false, "none", "none"),
  /**
   * Carries no HTTP status, so it never arrives as a problem body and the
   * callback is its only context. This row therefore has to agree with the
   * callback reading rather than describe a second one: the approved cookie
   * contract clears the Web login binding on this outcome, while Native keeps
   * the handoff its verifier still needs.
   */
  AUTH_SIGNUP_POLICY_REQUIRED: {
    retryable: false,
    web: {
      cleanup: "web-login-binding-only",
      next: "complete-signup-continuation",
    },
    native: { cleanup: "none", next: "complete-signup-continuation" },
  },
  // JSON endpoints need endpoint context before clearing selected state. The
  // callback uses its out-of-band `deletion-pending` outcome instead.
  AUTH_ACCOUNT_DELETION_PENDING: both(true, "none", "none"),

  // Signup continuation lifecycle.
  // Stale policy preserves the still-valid continuation and its original expiry.
  AUTH_POLICY_VERSION_STALE: both(true, "none", "resubmit-current-consent"),
  // Trusted terminal response clears only the requesting client's signup state.
  AUTH_SIGNUP_CONTINUATION_INVALID: {
    retryable: false,
    web: { cleanup: "web-signup-cookie-only", next: "restart-login" },
    native: { cleanup: "native-signup-handoff-only", next: "restart-login" },
  },
  AUTH_SIGNUP_CONTINUATION_EXPIRED: {
    retryable: false,
    web: { cleanup: "web-signup-cookie-only", next: "restart-login" },
    native: { cleanup: "native-signup-handoff-only", next: "restart-login" },
  },
  AUTH_SIGNUP_CONTINUATION_REPLAYED: {
    retryable: false,
    web: { cleanup: "web-signup-cookie-only", next: "restart-login" },
    native: { cleanup: "native-signup-handoff-only", next: "restart-login" },
  },

  // Availability.
  AUTH_DISABLED: both(true, "none", "show-unavailable"),
  AUTH_CHANNEL_DISABLED: both(true, "none", "show-unavailable"),
  /**
   * This table is the non-callback reading: a plain 503 mutates nothing and
   * starts nothing. The approved row asks for a fresh login only when the single
   * callback provider call did not complete, so restarting on every 503 would
   * turn a provider outage into a redirect loop. The callback reading, which
   * does clear the login binding and does restart, belongs to
   * {@link projectAuthCallbackOutcomeAction}; one flat row cannot express both.
   */
  AUTH_APPLE_CREDENTIAL_INVALID: both(false, "none", "none"),
  AUTH_KAKAO_CREDENTIAL_INVALID: both(false, "none", "none"),
  AUTH_PROVIDER_UNAVAILABLE: both(true, "none", "show-unavailable"),

  /**
   * Native handoff ticket lifecycle.
   *
   * The exchange endpoint, the ticket and the verifier it is bound to exist only
   * on Native, and that endpoint refuses cookies, so a Web occurrence of these
   * codes is drift rather than a flow. Restarting there would send a browser
   * that has no ticket to the provider, and again on the next misroute, so the
   * Web branches close instead. Native keeps the restart its own contract asks
   * for and clears the handoff it just spent.
   */
  AUTH_TICKET_INVALID: {
    retryable: false,
    web: { cleanup: "none", next: "none" },
    native: { cleanup: "native-login-handoff-only", next: "restart-login" },
  },
  AUTH_TICKET_EXPIRED: {
    retryable: false,
    web: { cleanup: "none", next: "none" },
    native: { cleanup: "native-login-handoff-only", next: "restart-login" },
  },
  AUTH_TICKET_REPLAYED: {
    retryable: false,
    web: { cleanup: "none", next: "none" },
    native: { cleanup: "native-login-handoff-only", next: "restart-login" },
  },

  // Session refresh and access.
  AUTH_REFRESH_IN_PROGRESS: both(true, "none", "reload-session-once"),
  AUTH_REFRESH_AMBIGUOUS_EXPIRED: {
    retryable: false,
    web: { cleanup: "web-all-five-cookies", next: "restart-login" },
    native: { cleanup: "native-session", next: "restart-login" },
  },
  AUTH_ACCESS_MISSING: both(true, "none", "refresh-once"),
  AUTH_ACCESS_EXPIRED: both(true, "none", "refresh-once"),
  AUTH_ACCESS_INVALID: both(true, "none", "refresh-once"),
  /**
   * Terminal refresh and session outcomes clear and then stop.
   *
   * The approved rows for these codes prescribe cleanup and nothing else; the
   * one row in this family that asks for a login says so in words, and it is
   * {@link AUTH_REFRESH_AMBIGUOUS_EXPIRED} above. Web is explicit that the
   * five-cookie clear ends in an anonymous return, which is what ends a refresh
   * loop: a client that restarts on every terminal refresh reaches the provider
   * again on the next failure. Starting a new login is the user's move.
   */
  // Web-only missing refresh cookie. Native missing JSON field is
  // AUTH_REQUEST_INVALID and preserves everything, so a Native occurrence is
  // drift and must not send an app with a live vault to a new provider trip.
  AUTH_REFRESH_MISSING: {
    retryable: false,
    web: { cleanup: "web-all-five-cookies", next: "none" },
    native: { cleanup: "none", next: "none" },
  },
  // Native keeps its independent signup/login handoff and install marker.
  AUTH_REFRESH_INVALID: {
    retryable: false,
    web: { cleanup: "web-all-five-cookies", next: "none" },
    native: { cleanup: "native-refresh-pending-only", next: "none" },
  },
  AUTH_REFRESH_EXPIRED: {
    retryable: false,
    web: { cleanup: "web-all-five-cookies", next: "none" },
    native: { cleanup: "native-session", next: "none" },
  },
  AUTH_SESSION_REVOKED: {
    retryable: false,
    web: { cleanup: "web-all-five-cookies", next: "none" },
    native: { cleanup: "native-session", next: "none" },
  },
  // Only Native can be in a pending session: a Web session is active the moment
  // it commits, and the confirm endpoint takes a Bearer that Web never holds.
  // A Web occurrence is therefore drift, and sending the browser to confirm
  // would be an impossible recovery, so it surfaces instead.
  AUTH_SESSION_CONFIRMATION_REQUIRED: {
    retryable: true,
    web: { cleanup: "none", next: "none" },
    native: { cleanup: "none", next: "confirm-session" },
  },
  AUTH_REFRESH_REUSED: {
    retryable: false,
    web: { cleanup: "web-all-five-cookies", next: "none" },
    native: { cleanup: "native-session", next: "none" },
  },
  // Authenticated-session context: terminal account cleanup. It closes instead
  // of restarting, because the same identity cannot obtain a replacement
  // session and an automatic retry would spend a provider round trip only to
  // terminate at the callback. The signup-continuation context uses
  // projectAuthAccountDisabledAction, which clears only the selected handoff.
  AUTH_ACCOUNT_DISABLED: {
    retryable: false,
    web: { cleanup: "web-all-five-cookies", next: "none" },
    native: { cleanup: "native-session", next: "none" },
  },

  // Request-shape rejections. No server mutation and no local cleanup.
  AUTH_REQUEST_INVALID: both(false, "none", "none"),
  AUTH_REQUEST_TOO_LARGE: both(false, "none", "none"),
  AUTH_UNSUPPORTED_MEDIA_TYPE: both(false, "none", "none"),
  AUTH_CREDENTIAL_MALFORMED: both(false, "none", "none"),
  AUTH_CREDENTIAL_CONFLICT: both(false, "none", "none"),

  // Authorization and throttling. Credentials are retained.
  AUTH_POLICY_ACCEPTANCE_REQUIRED: both(false, "none", "show-policy-consent"),
  AUTH_FORBIDDEN: both(false, "none", "none"),
  /**
   * The rebind endpoint is approved as Web-only recovery and needs a refresh
   * cookie, Origin, Fetch Metadata and the rebind header. Native holds none of
   * that and never sends a CSRF header, so a drifted code reaching Native has no
   * executable recovery and fails closed instead of entering an impossible call.
   */
  AUTH_CSRF_INVALID: {
    retryable: true,
    web: { cleanup: "none", next: "csrf-rebind-once" },
    native: { cleanup: "none", next: "none" },
  },
  AUTH_RATE_LIMITED: both(true, "none", "retry-after-backoff"),
  AUTH_INTERNAL_RETRYABLE: both(true, "none", "retry-after-backoff"),
};

/**
 * Contexts in which an `AUTH_ACCOUNT_DISABLED` problem body can arrive.
 *
 * The callback is deliberately absent. A callback that meets a non-active
 * account returns a redirect carrying a closed outcome, not a problem body, so
 * that path is owned by {@link projectAuthCallbackOutcomeAction} and there is no
 * discriminator the client could use to reach a callback branch here.
 */
export const AUTH_ACCOUNT_DISABLED_CONTEXTS = [
  "authenticated-session",
  "signup-continuation",
] as const;
export type AuthAccountDisabledContext =
  (typeof AUTH_ACCOUNT_DISABLED_CONTEXTS)[number];

/**
 * Where a deletion-pending outcome was observed.
 *
 * An active withdrawal tombstone closes a login at the callback and also closes
 * a signup continuation that was already in flight, and the approved cookie
 * contract clears different things in the two places: the callback drops the
 * login binding along with any stale signup cookie, while the continuation
 * terminal drops the signup cookie and leaves the login binding alone.
 */
export const ACCOUNT_DELETION_PENDING_CONTEXTS = [
  "callback",
  "signup-continuation",
  "native-ticket",
] as const;
export type AccountDeletionPendingContext =
  (typeof ACCOUNT_DELETION_PENDING_CONTEXTS)[number];

/**
 * Project a deletion-pending outcome for the context that produced it.
 *
 * Neither context restarts. The identity is being withdrawn, so another provider
 * round trip would end at the same tombstone.
 */
export const projectAccountDeletionPendingAction = (
  context: AccountDeletionPendingContext,
  channel: AuthChannel,
): Omit<AuthClientAction, "code"> & {
  readonly context: AccountDeletionPendingContext;
} => ({
  context,
  channel,
  retryable: RULES.AUTH_ACCOUNT_DELETION_PENDING.retryable,
  cleanup:
    context === "callback"
      ? channel === "web"
        ? "web-login-binding-and-signup-cookie"
        : "native-login-handoff-only"
      : context === "signup-continuation"
        ? channel === "web"
          ? "web-signup-cookie-only"
          : "native-signup-handoff-only"
        : channel === "native"
          ? "native-login-handoff-only"
          : "none",
  next: "none",
  consentReload: null,
});

/** Endpoint contexts that can surface an `AUTH_INTERNAL_RETRYABLE` problem. */
export const AUTH_INTERNAL_RETRYABLE_CONTEXTS = [
  "authenticated-session",
  "signup-continuation",
  "native-ticket",
] as const;
export type AuthInternalRetryableContext =
  (typeof AUTH_INTERNAL_RETRYABLE_CONTEXTS)[number];

/**
 * Project a generic 503 or a pre-fence terminal for its calling endpoint.
 *
 * Generic authenticated operations preserve everything and use ordinary
 * backoff. A trusted signup or ticket pre-fence response has terminalized that
 * selected handoff, so only that handoff is cleared before a fresh login. The
 * ambient session and Native install marker are never part of these scopes.
 */
export const projectAuthInternalRetryableAction = (
  context: AuthInternalRetryableContext,
  channel: AuthChannel,
): AuthClientAction => {
  const base = projectAuthProblemAction("AUTH_INTERNAL_RETRYABLE", channel);
  if (context === "authenticated-session") {
    return base;
  }
  if (context === "native-ticket") {
    return {
      ...base,
      cleanup: channel === "native" ? "native-login-handoff-only" : "none",
      next: channel === "native" ? "restart-login" : "none",
    };
  }
  return {
    ...base,
    cleanup:
      channel === "web"
        ? "web-signup-cookie-only"
        : "native-signup-handoff-only",
    next: "restart-login",
  };
};

/**
 * Project a problem code onto the local effect for one channel.
 *
 * `AUTH_ACCOUNT_DISABLED` here means the authenticated-session context. Use
 * {@link projectAuthAccountDisabledAction} for a signup continuation, which
 * preserves ambient session state. Callback cleanup belongs to its out-of-band
 * terminal outcome.
 *
 * `AUTH_ACCOUNT_DELETION_PENDING` and pre-fence
 * `AUTH_INTERNAL_RETRYABLE` need endpoint context before selected state may be
 * cleared. Their safe generic readings mutate nothing; use
 * {@link projectAccountDeletionPendingAction} or
 * {@link projectAuthInternalRetryableAction} for a trusted endpoint response.
 */
export const projectAuthProblemAction = (
  code: AuthProblemCode,
  channel: AuthChannel,
): AuthClientAction => {
  const rule = RULES[code];
  const branch = channel === "web" ? rule.web : rule.native;
  return {
    code,
    channel,
    retryable: rule.retryable,
    cleanup: branch.cleanup,
    next: branch.next,
    consentReload:
      code === "AUTH_POLICY_VERSION_STALE"
        ? channel === "web"
          ? "continuation-current"
          : "public-bootstrap"
        : null,
  };
};

/*
 * There is deliberately no `projectAuthProblem(problem, channel)` convenience
 * wrapper here.
 *
 * Several codes answer differently depending on which endpoint returned them,
 * and each of those readings has its own projection in this file. A wrapper that took
 * only a parsed body would have no way to pass the context along, so it would
 * silently route a signup-continuation `AUTH_ACCOUNT_DISABLED` to the
 * authenticated-session cleanup and clear credentials the approved contract
 * requires that context to preserve. Callers read `problem.code` and pick the
 * projection that matches the call they made.
 */

/**
 * `AUTH_ACCOUNT_DISABLED` never creates a replacement member or session.
 *
 * In a signup continuation it clears only the selected signup state and
 * preserves ambient session, refresh and install state, then closes rather than
 * starting a new login: the identity is non-active, so an automatic retry would
 * loop straight back to the provider.
 */
export const projectAuthAccountDisabledAction = (
  context: AuthAccountDisabledContext,
  channel: AuthChannel,
): AuthClientAction => {
  const base = projectAuthProblemAction("AUTH_ACCOUNT_DISABLED", channel);
  if (context === "authenticated-session") {
    return base;
  }
  return {
    ...base,
    cleanup:
      channel === "web"
        ? "web-signup-cookie-only"
        : "native-signup-handoff-only",
    next: "none",
  };
};

/**
 * Project a closed callback outcome onto the local effect.
 *
 * The callback is its own context: several problem codes mutate cookies here
 * that mutate nothing on a plain API response, so this projection owns the
 * callback reading and {@link projectAuthProblemAction} owns the API reading.
 *
 * `signup-policy-required` deliberately preserves the Native handoff, because
 * the same pre-OAuth verifier completes the continuation without a second
 * provider round trip.
 */
export const projectAuthCallbackOutcomeAction = (
  outcome: AuthCallbackOutcome,
  channel: AuthChannel,
): Omit<AuthClientAction, "code"> & {
  readonly outcome: AuthCallbackOutcome;
} => {
  const web = channel === "web";
  if (outcome === "signup-policy-required") {
    return {
      outcome,
      channel,
      retryable: false,
      cleanup: web ? "web-login-binding-only" : "none",
      next: "complete-signup-continuation",
      consentReload: null,
    };
  }
  if (outcome === "deletion-pending") {
    return {
      outcome,
      channel,
      retryable: true,
      cleanup: web
        ? "web-login-binding-and-signup-cookie"
        : "native-login-handoff-only",
      next: "none",
      consentReload: null,
    };
  }
  return {
    outcome,
    channel,
    retryable: outcome === "retryable-error",
    cleanup: web ? "web-login-binding-only" : "native-login-handoff-only",
    // Only the retryable outcome restarts on its own: the approved contract
    // requires an external-fence stale callback to begin again from a fresh
    // login. A cancel is the user's own choice, and a terminal outcome can also
    // mean the account itself is unavailable — the closed wire set cannot tell
    // the two apart, so restarting automatically would redirect a non-active
    // account straight back to the provider. Both surface the outcome and leave
    // the next login to an explicit user action.
    next: outcome === "retryable-error" ? "restart-login" : "none",
    consentReload: null,
  };
};

/**
 * Project a fetched signup continuation onto the local effect. Web only.
 *
 * A replayable continuation must not reopen the policy UI: the consent was
 * already submitted and only the response was lost, so the client sends one
 * same-cookie replay request instead.
 *
 * There is no Native form. The continuation state is published by a Web-only
 * endpoint, and a Native client recovers from a lost response by retrying its
 * original ticket and verifier rather than by sending a replay request.
 */
export const projectSignupContinuationAction = (
  state: SignupContinuationState,
): Omit<AuthClientAction, "code" | "retryable"> & {
  readonly state: AuthSignupContinuationStateName;
} => ({
  state: state.state,
  channel: "web",
  cleanup: "none",
  next:
    state.state === "signup-policy-required"
      ? "complete-signup-continuation"
      : "replay-signup-completion",
  consentReload: null,
});

/**
 * A signup-continuation request rejected by the Web same-origin, Origin or CSRF
 * checks is refused before credential lookup, so it mutates no cookie at all.
 *
 * Neither code rebinds CSRF here. The rebind endpoint requires a valid refresh
 * cookie, and a first-time signup holds only the signup cookie, so the attempt
 * would fail as a missing refresh — and treating that as a terminal refresh
 * outcome would clear the still-valid continuation, the exact mutation this
 * rejection forbids. Recovery is not a rebind: the CSRF cookie is readable, so a
 * header mismatch is resent, and bootstrap reissues an anonymous CSRF when the
 * cookie is absent and no refresh session exists, leaving the continuation
 * cookie untouched. Both paths are the caller's, so this step stays "none".
 */
export const projectSignupContinuationForbiddenAction = (
  code: Extract<AuthProblemCode, "AUTH_CSRF_INVALID" | "AUTH_FORBIDDEN">,
): AuthClientAction => ({
  code,
  channel: "web",
  retryable: RULES[code].retryable,
  cleanup: "none",
  next: "none",
  consentReload: null,
});

/**
 * Recover an anonymous Web login attempt rejected for a missing or mismatched
 * CSRF cookie/header without calling the session-only rebind endpoint.
 *
 * The login UI can re-read the JavaScript-readable anonymous cookie, or call
 * public bootstrap once when it is absent, and then retry attempt creation at
 * most once. It has no refresh cookie yet, so `/api/v1/auth/csrf` would only
 * produce `AUTH_REFRESH_MISSING` and incorrectly enter terminal cleanup.
 */
export const projectLoginAttemptCsrfAction = (): AuthClientAction => ({
  code: "AUTH_CSRF_INVALID",
  channel: "web",
  retryable: RULES.AUTH_CSRF_INVALID.retryable,
  cleanup: "none",
  next: "prepare-anonymous-csrf-once",
  consentReload: null,
});

/**
 * Transport-level failures preserve every credential and never look terminal.
 * Network errors, timeouts, 429 and 5xx are the same class for the client.
 */
export const projectAuthTransportFailureAction = (
  channel: AuthChannel,
): Pick<AuthClientAction, "channel" | "retryable" | "cleanup" | "next"> => ({
  channel,
  retryable: true,
  cleanup: "none",
  next: "retry-after-backoff",
});

/**
 * A Native session ticket that was exchanged for a session.
 *
 * The approved vault rule clears the handoff on exchange completion, alongside
 * the cancel and terminal outcomes that already have projections. The handoff
 * has done its job once the refresh credential is stored, and leaving the
 * verifier behind would keep a spent binding in the vault.
 *
 * Native only: the exchange endpoint takes a ticket and a verifier that no
 * browser holds.
 *
 * The session arrives unconfirmed, so the exchange is not the end of the flow.
 * The approved rule has Native write the refresh credential and then confirm the
 * session; until that happens the session cannot carry ordinary private calls,
 * and it is revoked if the window passes. Saying nothing follows would leave the
 * caller to rediscover that rule, which is the opposite of what this module is
 * for, so the step names it.
 *
 * One ordering is fixed by the approved text — store the credential, then
 * confirm — and this projection cannot express it, so the caller owns it. The
 * handoff clear is not ordered against the write, but running it first is the
 * unsafe choice, for two different failures. If the write fails while the app is
 * still running, the verifier that was just cleared is what the short replay
 * window needs to hand back the same response. If the app dies instead, the
 * ticket is gone either way because it never leaves memory, and what survives is
 * a durable credential: the approved rule activates the session on the first
 * valid refresh, so storing first is what makes the session recoverable.
 */
export const projectNativeTicketExchangeAction = (): Pick<
  AuthClientAction,
  "channel" | "cleanup" | "next"
> => ({
  channel: "native",
  cleanup: "native-login-handoff-only",
  next: "confirm-session",
});

/**
 * A signup continuation that ended on its own terms: the completion committed,
 * or the user cancelled it.
 *
 * Both outcomes retire the same selected signup state and nothing else. The
 * approved cookie contract puts them in rows that leave the ambient session
 * untouched, and the Native vault rule clears the signup ticket together with
 * the handoff verifier it was bound to. A completion additionally receives the
 * new session, but that arrives as cookies or a token response the caller
 * already parses, so it is not part of what the client clears here.
 *
 * Neither outcome starts a login. A completion is already signed in and a
 * cancel is a decision to stop.
 *
 * A Native completion is the one branch with something left to do. It receives
 * the same unconfirmed session a ticket exchange does, under the same approved
 * activation rule, so it carries the same confirmation step. A cancel issues no
 * session, and a Web session is active the moment it commits.
 */
export const projectSignupContinuationClosedAction = (
  outcome: "completed" | "cancelled",
  channel: AuthChannel,
): Pick<AuthClientAction, "channel" | "cleanup" | "next"> & {
  readonly outcome: "completed" | "cancelled";
} => ({
  outcome,
  channel,
  cleanup:
    channel === "web" ? "web-signup-cookie-only" : "native-signup-handoff-only",
  next:
    outcome === "completed" && channel === "native"
      ? "confirm-session"
      : "none",
});

/**
 * A successful logout, for either the current session or every session.
 *
 * The approved cookie contract puts both logout endpoints in the same row as a
 * successful withdrawal, so the client clears the same terminal state for each
 * and the two differ only in what the server ended. Both answer `204`, so there
 * is no body to parse and no scope value to discriminate on.
 *
 * The next step is "none" rather than a restart: the user asked to leave, and
 * sending them back to the provider would undo the thing they just requested.
 */
export const projectAuthLogoutAction = (
  channel: AuthChannel,
): Pick<AuthClientAction, "channel" | "cleanup" | "next"> => ({
  channel,
  cleanup: channel === "web" ? "web-all-five-cookies" : "native-session",
  next: "none",
});

/**
 * A successful withdrawal. Both approved statuses mean the local account and
 * every session are already hard-deleted, so the client performs the same
 * terminal cleanup for each and only the provider unlink may still be pending.
 *
 * This is not a problem projection: there is no code and nothing failed, so it
 * is not retryable and has no follow-up call. The app decides where to send the
 * user afterwards, which is why the next step is "none" rather than a restart.
 */
export const projectAccountDeletionAction = (
  status: 200 | 202 | 204,
  channel: AuthChannel,
): Pick<AuthClientAction, "channel" | "cleanup" | "next"> & {
  readonly status: 200 | 202 | 204;
} => ({
  status,
  channel,
  cleanup: channel === "web" ? "web-all-five-cookies" : "native-session",
  next: "none",
});

/** Every code has exactly one rule; used by parity tests. */
export const authProblemCodesWithRules = (): readonly AuthProblemCode[] =>
  AUTH_PROBLEM_CODES.filter((code) => RULES[code] !== undefined);
