/**
 * Public v1 contract of the PinPop auth surface.
 *
 * Exact operational authority lives in
 * `docs/specs/features/kakao-oauth-session-lifecycle/spec.md`. This module
 * fixes only the wire shapes and closed sets that Web and Native share.
 *
 * Web responses carry no token field and no server-private account profile:
 * Web credentials move only as Backend-set cookies, which never reach JSON.
 *
 * Raw PinPop credentials therefore live only on the Native side, and in more
 * than the response DTO. The approved redaction rule covers access, refresh,
 * ticket and PKCE material alike, so every one of these must stay out of logs,
 * traces, metrics, analytics and crash reports:
 *
 * - {@link NativeSessionTokens} — access and refresh tokens (response)
 * - {@link NativeRefreshRequest} — refresh token
 * - {@link NativeTicketExchangeRequest} — session ticket and verifier
 * - {@link NativeSignupCompleteRequest} — signup ticket and verifier
 * - {@link NativeSignupCancelRequest} — signup ticket and verifier
 *
 * {@link NativeLoginAttemptRequest} carries a handoff challenge instead: a hash
 * commitment to a verifier the client keeps, distinct from the OAuth PKCE
 * challenge. It is not a credential, but the same redaction rule names PKCE
 * material, so keep it out of the same places.
 */

export const AUTH_SCHEMA_VERSION = "1";

export const AUTH_PROVIDERS = ["kakao", "apple"] as const;
export type AuthProvider = (typeof AUTH_PROVIDERS)[number];

export const AUTH_CHANNELS = ["web", "native"] as const;
export type AuthChannel = (typeof AUTH_CHANNELS)[number];

/** Closed return targets. Callers cannot supply a host, path, query or fragment. */
export const AUTH_RETURN_TARGETS = ["map", "archive", "me"] as const;
export type AuthReturnTarget = (typeof AUTH_RETURN_TARGETS)[number];

export const AUTH_DEFAULT_RETURN_TARGET: AuthReturnTarget = "me";

/** Closed callback UI outcomes. No provider code, state or error text is carried. */
export const AUTH_CALLBACK_OUTCOMES = [
  "signup-policy-required",
  "deletion-pending",
  "cancelled",
  "retryable-error",
  "terminal-error",
] as const;
export type AuthCallbackOutcome = (typeof AUTH_CALLBACK_OUTCOMES)[number];

/** Web-only callback outcomes. Native keeps the strict common allowlist above. */
export const WEB_AUTH_CALLBACK_OUTCOMES = [
  ...AUTH_CALLBACK_OUTCOMES,
  "login-completed",
] as const;
export type WebAuthCallbackOutcome =
  (typeof WEB_AUTH_CALLBACK_OUTCOMES)[number];

/**
 * Closed discriminants of the withdrawal `202` body.
 *
 * The approved contract answers a withdrawal with `204` and no body, or `202`
 * carrying exactly this state when the provider unlink has not completed yet.
 * `204` is not a member here because it has no body to discriminate; the client
 * tells the two apart by the observed status.
 */
export const ACCOUNT_DELETION_STATES = ["deletion-pending"] as const;
export type AccountDeletionStateName = (typeof ACCOUNT_DELETION_STATES)[number];

/** Closed signup continuation discriminants. */
export const AUTH_SIGNUP_CONTINUATION_STATES = [
  "signup-policy-required",
  "signup-completion-replayable",
] as const;
export type AuthSignupContinuationStateName =
  (typeof AUTH_SIGNUP_CONTINUATION_STATES)[number];

/**
 * Closed problem code set. Clients branch on the code and `retryable`, never on
 * the human-readable title.
 */
export const AUTH_PROBLEM_CODES = [
  "AUTH_LOGIN_CANCELLED",
  "AUTH_LOGIN_STATE_INVALID",
  "AUTH_LOGIN_BINDING_INVALID",
  "AUTH_SIGNUP_POLICY_REQUIRED",
  "AUTH_ACCOUNT_DELETION_PENDING",
  "AUTH_POLICY_VERSION_STALE",
  "AUTH_SIGNUP_CONTINUATION_INVALID",
  "AUTH_SIGNUP_CONTINUATION_EXPIRED",
  "AUTH_SIGNUP_CONTINUATION_REPLAYED",
  "AUTH_DISABLED",
  "AUTH_CHANNEL_DISABLED",
  "AUTH_PROVIDER_UNAVAILABLE",
  "AUTH_APPLE_CREDENTIAL_INVALID",
  "AUTH_KAKAO_CREDENTIAL_INVALID",
  "AUTH_TICKET_INVALID",
  "AUTH_TICKET_EXPIRED",
  "AUTH_TICKET_REPLAYED",
  "AUTH_REFRESH_IN_PROGRESS",
  "AUTH_REFRESH_AMBIGUOUS_EXPIRED",
  "AUTH_ACCESS_MISSING",
  "AUTH_ACCESS_EXPIRED",
  "AUTH_ACCESS_INVALID",
  "AUTH_REFRESH_MISSING",
  "AUTH_REFRESH_INVALID",
  "AUTH_REFRESH_EXPIRED",
  "AUTH_SESSION_REVOKED",
  "AUTH_SESSION_CONFIRMATION_REQUIRED",
  "AUTH_REFRESH_REUSED",
  "AUTH_ACCOUNT_DISABLED",
  "AUTH_REQUEST_INVALID",
  "AUTH_REQUEST_TOO_LARGE",
  "AUTH_UNSUPPORTED_MEDIA_TYPE",
  "AUTH_CREDENTIAL_MALFORMED",
  "AUTH_CREDENTIAL_CONFLICT",
  "AUTH_POLICY_ACCEPTANCE_REQUIRED",
  "AUTH_FORBIDDEN",
  "AUTH_CSRF_INVALID",
  "AUTH_RATE_LIMITED",
  "AUTH_INTERNAL_RETRYABLE",
] as const;
export type AuthProblemCode = (typeof AUTH_PROBLEM_CODES)[number];

/**
 * Canonical `retryable` value per problem code.
 *
 * The wire also carries `retryable`, but a client that trusted a drifting
 * server could retry a terminal credential failure forever. Parsing checks the
 * body against this table so the two can never disagree.
 *
 * HTTP status lives in {@link AUTH_PROBLEM_STATUS} rather than here, because
 * one code is a callback-only outcome that carries no status at all.
 */
export const AUTH_PROBLEM_RETRYABLE: Readonly<
  Record<AuthProblemCode, boolean>
> = {
  AUTH_LOGIN_CANCELLED: false,
  AUTH_LOGIN_STATE_INVALID: false,
  AUTH_LOGIN_BINDING_INVALID: false,
  AUTH_SIGNUP_POLICY_REQUIRED: false,
  AUTH_ACCOUNT_DELETION_PENDING: true,
  AUTH_POLICY_VERSION_STALE: true,
  AUTH_SIGNUP_CONTINUATION_INVALID: false,
  AUTH_SIGNUP_CONTINUATION_EXPIRED: false,
  AUTH_SIGNUP_CONTINUATION_REPLAYED: false,
  AUTH_DISABLED: true,
  AUTH_CHANNEL_DISABLED: true,
  AUTH_PROVIDER_UNAVAILABLE: true,
  AUTH_APPLE_CREDENTIAL_INVALID: false,
  AUTH_KAKAO_CREDENTIAL_INVALID: false,
  AUTH_TICKET_INVALID: false,
  AUTH_TICKET_EXPIRED: false,
  AUTH_TICKET_REPLAYED: false,
  AUTH_REFRESH_IN_PROGRESS: true,
  AUTH_REFRESH_AMBIGUOUS_EXPIRED: false,
  AUTH_ACCESS_MISSING: true,
  AUTH_ACCESS_EXPIRED: true,
  AUTH_ACCESS_INVALID: true,
  AUTH_REFRESH_MISSING: false,
  AUTH_REFRESH_INVALID: false,
  AUTH_REFRESH_EXPIRED: false,
  AUTH_SESSION_REVOKED: false,
  AUTH_SESSION_CONFIRMATION_REQUIRED: true,
  AUTH_REFRESH_REUSED: false,
  AUTH_ACCOUNT_DISABLED: false,
  AUTH_REQUEST_INVALID: false,
  AUTH_REQUEST_TOO_LARGE: false,
  AUTH_UNSUPPORTED_MEDIA_TYPE: false,
  AUTH_CREDENTIAL_MALFORMED: false,
  AUTH_CREDENTIAL_CONFLICT: false,
  AUTH_POLICY_ACCEPTANCE_REQUIRED: false,
  AUTH_FORBIDDEN: false,
  AUTH_CSRF_INVALID: true,
  AUTH_RATE_LIMITED: true,
  AUTH_INTERNAL_RETRYABLE: true,
};

/**
 * Canonical HTTP status per problem code, where the contract defines one.
 *
 * `AUTH_SIGNUP_POLICY_REQUIRED` is a callback UI outcome that never arrives as
 * a problem body and therefore carries no status; it maps to `null` rather
 * than to an invented value. Every other code has exactly one approved status,
 * so a body that pairs a code with a different status is drift even when the
 * body and the response agree with each other.
 */
export const AUTH_PROBLEM_STATUS: Readonly<
  Record<AuthProblemCode, number | null>
> = {
  AUTH_LOGIN_CANCELLED: 400,
  AUTH_LOGIN_STATE_INVALID: 400,
  AUTH_LOGIN_BINDING_INVALID: 400,
  AUTH_SIGNUP_POLICY_REQUIRED: null,
  AUTH_ACCOUNT_DELETION_PENDING: 409,
  AUTH_POLICY_VERSION_STALE: 409,
  AUTH_SIGNUP_CONTINUATION_INVALID: 401,
  AUTH_SIGNUP_CONTINUATION_EXPIRED: 410,
  AUTH_SIGNUP_CONTINUATION_REPLAYED: 409,
  AUTH_DISABLED: 503,
  AUTH_CHANNEL_DISABLED: 503,
  AUTH_PROVIDER_UNAVAILABLE: 503,
  AUTH_APPLE_CREDENTIAL_INVALID: 401,
  AUTH_KAKAO_CREDENTIAL_INVALID: 400,
  AUTH_TICKET_INVALID: 401,
  AUTH_TICKET_EXPIRED: 410,
  AUTH_TICKET_REPLAYED: 409,
  AUTH_REFRESH_IN_PROGRESS: 409,
  AUTH_REFRESH_AMBIGUOUS_EXPIRED: 401,
  AUTH_ACCESS_MISSING: 401,
  AUTH_ACCESS_EXPIRED: 401,
  AUTH_ACCESS_INVALID: 401,
  AUTH_REFRESH_MISSING: 401,
  AUTH_REFRESH_INVALID: 401,
  AUTH_REFRESH_EXPIRED: 401,
  AUTH_SESSION_REVOKED: 401,
  AUTH_SESSION_CONFIRMATION_REQUIRED: 403,
  AUTH_REFRESH_REUSED: 401,
  AUTH_ACCOUNT_DISABLED: 401,
  AUTH_REQUEST_INVALID: 400,
  AUTH_REQUEST_TOO_LARGE: 413,
  AUTH_UNSUPPORTED_MEDIA_TYPE: 415,
  AUTH_CREDENTIAL_MALFORMED: 400,
  AUTH_CREDENTIAL_CONFLICT: 401,
  AUTH_POLICY_ACCEPTANCE_REQUIRED: 403,
  AUTH_FORBIDDEN: 403,
  AUTH_CSRF_INVALID: 403,
  AUTH_RATE_LIMITED: 429,
  AUTH_INTERNAL_RETRYABLE: 503,
};

/** Exact RFC 9457-compatible problem type and title. */
export const AUTH_PROBLEM_TYPE = "https://pinpop.example/problems/auth";
export const AUTH_PROBLEM_TITLE = "Authentication request failed";

/** Exact five-field problem body. `detail`, `instance` and nulls are absent. */
export interface AuthProblem {
  readonly type: typeof AUTH_PROBLEM_TYPE;
  readonly title: typeof AUTH_PROBLEM_TITLE;
  readonly status: number;
  readonly code: AuthProblemCode;
  readonly retryable: boolean;
}

/** Active legal metadata. Full URLs are composed by a channel adapter. */
export interface AuthPolicyMetadata {
  readonly termsVersion: string;
  readonly privacyVersion: string;
  readonly termsPath: string;
  readonly privacyPath: string;
}

/** Flag-off bootstrap. Sets no cookie and exposes no origin or link detail. */
export interface DisabledAuthBootstrap {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly provider: AuthProvider;
  readonly enabled: false;
  readonly policy: null;
  readonly channelReady: false;
}

export interface EnabledAuthBootstrap {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly provider: AuthProvider;
  readonly enabled: true;
  readonly policy: AuthPolicyMetadata;
  readonly channelReady: boolean;
}

/** Public initialization handshake. Not authentication and not a signup probe. */
export type AuthBootstrap = DisabledAuthBootstrap | EnabledAuthBootstrap;

/**
 * Login attempt creation result. The opaque authorization URL necessarily
 * carries state and the S256 challenge; no standalone state, policy acceptance,
 * PKCE verifier or internal ordering field is exposed.
 */
export interface LoginAttemptCreated {
  readonly authorizationUrl: string;
  readonly expiresAt: string;
}

/** Pending-policy continuation. Carries no credential, subject or account field. */
export interface SignupContinuationPendingPolicy {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly state: "signup-policy-required";
  readonly policy: AuthPolicyMetadata;
  readonly expiresAt: string;
}

/** Completion-replay continuation. Has no policy field. */
export interface SignupContinuationCompletionReplayable {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly state: "signup-completion-replayable";
  readonly replayExpiresAt: string;
}

export type SignupContinuationState =
  SignupContinuationPendingPolicy | SignupContinuationCompletionReplayable;

/**
 * Authenticated account projection. Carries no email, name, provider subject,
 * user ID or session ID; stored Kakao profile stays server-private.
 */
export interface AuthenticatedAccount {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly state: "authenticated";
  readonly provider: AuthProvider;
  readonly policyAcceptanceRequired: boolean;
}

/** The only response DTO carrying raw PinPop credentials. Native transport only. */
export interface NativeSessionTokens {
  readonly kind: "session-issued";
  readonly accessToken: string;
  readonly accessExpiresAt: string;
  readonly refreshToken: string;
  readonly refreshIdleExpiresAt: string;
  readonly sessionAbsoluteExpiresAt: string;
}

/** Exact policy acceptance payload. `accepted` is always literal `true`. */
export interface AuthPolicyAcceptance {
  readonly termsVersion: string;
  readonly privacyVersion: string;
  readonly accepted: true;
}

export interface WebLoginAttemptRequest {
  readonly channel: "web";
  readonly returnTarget: AuthReturnTarget;
}

export interface NativeLoginAttemptRequest {
  readonly channel: "native";
  readonly returnTarget: AuthReturnTarget;
  readonly nativeTicketChallenge: string;
}

export type LoginAttemptRequest =
  WebLoginAttemptRequest | NativeLoginAttemptRequest;

export interface WebSignupCompleteRequest {
  readonly channel: "web";
  readonly policyAcceptance: AuthPolicyAcceptance;
}

/** Mutually exclusive with {@link WebSignupCompleteRequest}; carries no acceptance. */
export interface WebSignupReplayRequest {
  readonly channel: "web";
  readonly mode: "replay";
}

export interface NativeSignupCompleteRequest {
  readonly channel: "native";
  readonly signupTicket: string;
  readonly verifier: string;
  readonly policyAcceptance: AuthPolicyAcceptance;
}

export type SignupCompleteRequest =
  | WebSignupCompleteRequest
  | WebSignupReplayRequest
  | NativeSignupCompleteRequest;

export interface WebSignupCancelRequest {
  readonly channel: "web";
}

export interface NativeSignupCancelRequest {
  readonly channel: "native";
  readonly signupTicket: string;
  readonly verifier: string;
}

export type SignupCancelRequest =
  WebSignupCancelRequest | NativeSignupCancelRequest;

export interface NativeTicketExchangeRequest {
  readonly ticket: string;
  readonly verifier: string;
}

export interface NativeRefreshRequest {
  readonly refreshToken: string;
  readonly requestId: string;
}

export interface AccountDeletionRequest {
  readonly confirmed: true;
}

/**
 * Withdrawal `202` body. The local account and every session are already
 * hard-deleted at this point; the pending part is the provider unlink, which the
 * Backend retries on its own schedule. The client has nothing left to poll, so
 * this state carries no identifier, deadline or retry hint.
 */
export interface AccountDeletionAccepted {
  readonly state: AccountDeletionStateName;
}

/** Credential wire prefixes. Values are opaque and never parsed for claims. */
export const AUTH_ACCESS_TOKEN_PREFIX = "pp_at_v1.";
export const AUTH_REFRESH_TOKEN_PREFIX = "pp_rt_v1.";
export const AUTH_NATIVE_TICKET_PREFIX = "pp_nt_v1.";
export const AUTH_SIGNUP_TICKET_PREFIX = "pp_sc_v1.";
export const AUTH_REFRESH_REQUEST_ID_PREFIX = "pp_rq_v1.";

/** Native Apple provider material is transient and must never be logged or persisted by clients. */
export interface AppleLoginAttemptCreated {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly provider: "apple";
  readonly state: string;
  readonly nonce: string;
  readonly expiresAt: string;
}

export interface AppleLoginCompleteRequest {
  readonly state: string;
  readonly verifier: string;
  readonly authorizationCode: string;
  readonly identityToken: string;
}

export type AppleLoginCompleted = {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly expiresAt: string;
  readonly returnTarget: AuthReturnTarget;
} & (
  | { readonly kind: "membership-ticket"; readonly ticket: string }
  | { readonly kind: "signup-policy-required"; readonly signupTicket: string }
);

/** Withdrawal 200: local deletion is final; Apple connection needs user action. */
export interface AccountDeletionProviderActionRequired {
  readonly state: "deleted-provider-action-required";
}


export interface KakaoNativeCapabilities {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly provider: "kakao";
  readonly enabled: boolean;
}
export interface KakaoNativeLoginAttemptCreated {
  readonly schemaVersion: typeof AUTH_SCHEMA_VERSION;
  readonly provider: "kakao";
  readonly state: string;
  readonly authorizationUrl: string;
  readonly expiresAt: string;
}
/** Transient proof only. Never persist, log, retry automatically or place in a URL. */
export interface KakaoNativeLoginCompleteRequest {
  readonly state: string;
  readonly verifier: string;
  readonly accessToken: string;
}
/** Identical ticket shape; Kakao never returns provider tokens or profile. */
export type KakaoNativeLoginCompleted = AppleLoginCompleted;
