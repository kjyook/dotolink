import {
  AUTH_PROBLEM_CODES,
  projectAuthProblemAction,
  type AuthClientAction,
  type AuthChannel,
  type AuthProblemCode,
} from "../auth";
import type {
  SavedPlaceLibraryAuthProjection,
  SavedPlaceLibraryAuthProjectionInput,
} from "./types";

const IMPOSSIBLE_PRIVATE_GET_STEPS = new Set([
  "complete-signup-continuation",
  "resubmit-current-consent",
  "replay-signup-completion",
  "csrf-rebind-once",
  "prepare-anonymous-csrf-once",
]);

const canonicalAuthAction = (
  value: unknown,
  channel: AuthChannel,
): AuthClientAction | null => {
  if (typeof value !== "object" || value === null) return null;
  const candidate = value as Partial<AuthClientAction>;
  if (
    candidate.channel !== channel ||
    typeof candidate.code !== "string" ||
    !AUTH_PROBLEM_CODES.includes(candidate.code as AuthProblemCode)
  )
    return null;
  const canonical = projectAuthProblemAction(
    candidate.code as AuthProblemCode,
    channel,
  );
  return candidate.retryable === canonical.retryable &&
    candidate.cleanup === canonical.cleanup &&
    candidate.next === canonical.next &&
    candidate.consentReload === canonical.consentReload
    ? canonical
    : null;
};

export function projectSavedPlaceLibraryAuthAction(
  action: AuthClientAction,
  input: SavedPlaceLibraryAuthProjectionInput,
): SavedPlaceLibraryAuthProjection {
  const canonical = canonicalAuthAction(action, input.channel);
  if (canonical === null)
    return Object.freeze({ result: "terminal", cleanup: "none" });

  if (
    canonical.next === "refresh-once" ||
    canonical.next === "reload-session-once"
  ) {
    if (input.alreadyRanAutomaticAuth) {
      return Object.freeze({
        result: "auth-required",
        cleanup: canonical.cleanup,
        action: "login",
      });
    }
    return Object.freeze({
      result: "auto-auth-once",
      cleanup: canonical.cleanup,
      operation:
        canonical.next === "refresh-once" ? "refresh" : "reload-session",
      replayExactQueryOnSuccess: true,
      maxAttempts: 1,
    });
  }

  if (canonical.next === "confirm-session") {
    if (input.channel !== "native") {
      return Object.freeze({ result: "terminal", cleanup: canonical.cleanup });
    }
    return Object.freeze({
      result: "retryable",
      cleanup: canonical.cleanup,
      action: "confirm-session",
      retryNotBeforeEpochMs: null,
    });
  }

  if (canonical.next === "retry-after-backoff") {
    const notBefore = input.retryNotBeforeEpochMs;
    if (
      notBefore === null ||
      notBefore === undefined ||
      !Number.isFinite(notBefore) ||
      notBefore < 0
    ) {
      return Object.freeze({ result: "terminal", cleanup: canonical.cleanup });
    }
    return Object.freeze({
      result: "retryable",
      cleanup: canonical.cleanup,
      action: "retry",
      retryNotBeforeEpochMs: notBefore,
    });
  }

  if (canonical.next === "show-unavailable") {
    return Object.freeze({
      result: "retryable",
      cleanup: canonical.cleanup,
      action: "retry",
      retryNotBeforeEpochMs: null,
    });
  }

  if (canonical.next === "show-policy-consent") {
    return Object.freeze({
      result: "auth-required",
      cleanup: canonical.cleanup,
      action: "show-policy-consent",
    });
  }

  if (canonical.next === "restart-login") {
    return Object.freeze({
      result: "auth-required",
      cleanup: canonical.cleanup,
      action: "login",
    });
  }

  if (
    canonical.next === "none" ||
    IMPOSSIBLE_PRIVATE_GET_STEPS.has(canonical.next)
  ) {
    return Object.freeze({ result: "terminal", cleanup: canonical.cleanup });
  }

  // Runtime callers can still supply structurally malformed values from an
  // untyped boundary; fail closed instead of inventing another recovery path.
  return Object.freeze({ result: "terminal", cleanup: canonical.cleanup });
}
