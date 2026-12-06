import { readdirSync, readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

import * as shared from "../index";
import {
  AuthContractViolation,
  parseKakaoNativeCapabilities, parseKakaoNativeLoginAttemptRequest, parseKakaoNativeLoginAttemptCreated,
  parseKakaoNativeLoginCompleteRequest, parseKakaoNativeLoginCompleted,
  parseAppleAuthBootstrap, parseAppleLoginAttemptRequest, parseAppleLoginAttemptCreated,
  parseAppleLoginCompleteRequest, parseAppleLoginCompleted, parseAccountDeletionProviderActionRequired,
  decodeAuthJson,
  parseAccountDeletionAccepted,
  parseAuthBootstrap,
  parseAuthProblem,
  parseAuthenticatedAccount,
  parseLoginAttemptCreated,
  parseNativeSessionTokens,
  parseSignupCancelRequest,
  parseSignupCompleteRequest,
  parseSignupContinuationState,
} from "./parse";
import {
  ACCOUNT_DELETION_STATES,
  AUTH_CALLBACK_OUTCOMES,
  AUTH_CHANNELS,
  AUTH_PROBLEM_CODES,
  AUTH_PROVIDERS,
  AUTH_RETURN_TARGETS,
  AUTH_SIGNUP_CONTINUATION_STATES,
} from "./types";
import {
  ACCOUNT_DELETION_PENDING_CONTEXTS,
  AUTH_ACCOUNT_DISABLED_CONTEXTS,
  AUTH_CLEANUP_SCOPES,
  AUTH_CONSENT_RELOAD_SOURCES,
  AUTH_INTERNAL_RETRYABLE_CONTEXTS,
  AUTH_NEXT_STEPS,
  projectAccountDeletionPendingAction,
  projectAuthAccountDisabledAction,
  projectAuthCallbackOutcomeAction,
  projectAuthInternalRetryableAction,
  projectAuthProblemAction,
  projectLoginAttemptCsrfAction,
  projectSignupContinuationAction,
} from "./actions";

const FIXTURE_DIR = new URL(
  "../../../../../contracts/auth/v1/",
  import.meta.url,
);
const INVALID_DIR = new URL("invalid/", FIXTURE_DIR);
/**
 * Raw-byte violations. These decode into conforming objects, so they belong to
 * the byte-level boundary rather than the object-level corpus above.
 */
const INVALID_RAW_DIR = new URL("invalid-raw/", FIXTURE_DIR);

const listJson = (directory: URL): string[] =>
  readdirSync(directory)
    .filter((name) => name.endsWith(".json"))
    .sort();

const readRaw = (directory: URL, name: string): string =>
  readFileSync(new URL(name, directory), { encoding: "utf8" });

const readBytes = (directory: URL, name: string): Uint8Array =>
  readFileSync(new URL(name, directory));

/**
 * A problem body repeats the HTTP status, so its parser needs the observed one.
 * Fixtures represent conforming responses, so the fixture's own status is the
 * status it arrived with.
 */
const problemParser = (value: unknown): unknown => {
  const status =
    typeof value === "object" && value !== null && "status" in value
      ? (value as { status: unknown }).status
      : undefined;
  return parseAuthProblem(value, typeof status === "number" ? status : 0);
};

/**
 * Route each fixture to the parser that owns its DTO.
 *
 * Request prefixes are checked before response prefixes because
 * `signup-complete-request-*` also starts with `signup-c`.
 */
/** Each fixture is held to its own body class's approved maximum. */
const bodyClassFor = (name: string): "success" | "problem" =>
  name.startsWith("problem-") ? "problem" : "success";

const parserFor = (name: string): ((value: unknown) => unknown) => {
  if (name === "kakao-native-capabilities.json") return parseKakaoNativeCapabilities;
  if (name === "kakao-native-attempt-request.json") return parseKakaoNativeLoginAttemptRequest;
  if (name === "kakao-native-attempt-created.json") return parseKakaoNativeLoginAttemptCreated;
  if (name === "kakao-native-complete-request.json") return parseKakaoNativeLoginCompleteRequest;
  if (name.startsWith("kakao-native-completed-")) return parseKakaoNativeLoginCompleted;
  if (name.startsWith("apple-bootstrap-")) return parseAppleAuthBootstrap;
  if (name === "apple-login-attempt-request.json") return parseAppleLoginAttemptRequest;
  if (name === "apple-login-attempt-created.json") return parseAppleLoginAttemptCreated;
  if (name === "apple-login-complete-request.json") return parseAppleLoginCompleteRequest;
  if (name.startsWith("apple-login-completed-")) return parseAppleLoginCompleted;
  if (name === "account-deletion-provider-action-required.json") return parseAccountDeletionProviderActionRequired;
  if (name.startsWith("account-deletion-")) return parseAccountDeletionAccepted;
  if (name.startsWith("signup-complete-request-"))
    return parseSignupCompleteRequest;
  if (name.startsWith("signup-cancel-request-"))
    return parseSignupCancelRequest;
  if (name.startsWith("bootstrap-")) return parseAuthBootstrap;
  if (name.startsWith("login-attempt-")) return parseLoginAttemptCreated;
  if (name.startsWith("signup-continuation-"))
    return parseSignupContinuationState;
  if (name.startsWith("authenticated-account"))
    return parseAuthenticatedAccount;
  if (name.startsWith("native-session-tokens")) return parseNativeSessionTokens;
  if (name.startsWith("problem-")) return problemParser;
  throw new Error(`no parser is mapped to fixture ${name}`);
};

/**
 * Invalid fixtures are routed by the DTO they attack. `account-deletion-` comes
 * before `account-` because the latter belongs to the authenticated account.
 */
const invalidParserFor = (name: string): ((value: unknown) => unknown) => {
  if (name.startsWith("account-deletion-")) return parseAccountDeletionAccepted;
  if (name.startsWith("signup-complete-request-"))
    return parseSignupCompleteRequest;
  if (name.startsWith("signup-cancel-request-"))
    return parseSignupCancelRequest;
  if (name.startsWith("bootstrap-")) return parseAuthBootstrap;
  if (name.startsWith("login-attempt-")) return parseLoginAttemptCreated;
  if (name.startsWith("signup-continuation-"))
    return parseSignupContinuationState;
  if (name.startsWith("account-")) return parseAuthenticatedAccount;
  if (name.startsWith("native-session-tokens")) return parseNativeSessionTokens;
  if (name.startsWith("problem-")) return problemParser;
  throw new Error(`no parser is mapped to invalid fixture ${name}`);
};

const validNames = listJson(FIXTURE_DIR);
const invalidNames = listJson(INVALID_DIR);
const invalidRawNames = listJson(INVALID_RAW_DIR);

describe("auth v1 canonical contract fixtures", () => {
  // Exact counts, so silently deleting a fixture fails the suite.
  it("finds the shared fixture corpus", () => {
    expect(validNames).toHaveLength(36);
    expect(invalidNames).toHaveLength(21);
    expect(invalidRawNames).toHaveLength(3);
  });

  it.each(validNames)("accepts and byte-round-trips %s", (name) => {
    const raw = readRaw(FIXTURE_DIR, name);
    const fixture: unknown = JSON.parse(raw);
    const parsed = parserFor(name)(fixture);

    expect(JSON.stringify(parsed)).toBe(raw.trimEnd());
    expect(JSON.parse(JSON.stringify(parsed))).toEqual(fixture);
  });

  it.each(invalidNames)("rejects invalid/%s fail-closed", (name) => {
    const fixture: unknown = JSON.parse(readRaw(INVALID_DIR, name));
    expect(() => invalidParserFor(name)(fixture)).toThrowError(
      AuthContractViolation,
    );
  });

  it.each(invalidRawNames)(
    "rejects invalid-raw/%s at the byte boundary",
    (name) => {
      const bytes = readBytes(INVALID_RAW_DIR, name);
      expect(() => decodeAuthJson(bytes, bodyClassFor(name))).toThrowError(
        AuthContractViolation,
      );
    },
  );

  // The point of the raw corpus, and the reason a consumer must feed it bytes:
  // each of these collapses into a payload the object-level parser accepts, so
  // handing it an already-decoded value proves parity that does not hold.
  it.each(invalidRawNames)(
    "shows why invalid-raw/%s needs raw bytes",
    (name) => {
      const collapsed: unknown = JSON.parse(readRaw(INVALID_RAW_DIR, name));
      expect(() => parserFor(name)(collapsed)).not.toThrow();
    },
  );

  // A duplicate check that also rejects conforming documents would be worse
  // than none, so every valid fixture must survive the byte boundary too.
  it.each(validNames)("decodes %s through the byte boundary", (name) => {
    const raw = readRaw(FIXTURE_DIR, name);
    expect(
      decodeAuthJson(readBytes(FIXTURE_DIR, name), bodyClassFor(name)),
    ).toEqual(JSON.parse(raw));
  });
});

describe("auth closed sets and public exports", () => {
  it("exports every approved closed set without aliases", () => {
    expect(AUTH_PROVIDERS).toEqual(["kakao", "apple"]);
    expect(AUTH_CHANNELS).toEqual(["web", "native"]);
    expect(AUTH_RETURN_TARGETS).toEqual(["map", "archive", "me"]);
    expect(AUTH_SIGNUP_CONTINUATION_STATES).toHaveLength(2);
    expect(ACCOUNT_DELETION_STATES).toEqual(["deletion-pending"]);
    expect(AUTH_CALLBACK_OUTCOMES).toHaveLength(5);
    expect(AUTH_PROBLEM_CODES).toHaveLength(39);
    expect(AUTH_CLEANUP_SCOPES).toHaveLength(9);
    expect(AUTH_NEXT_STEPS).toHaveLength(13);
    expect(AUTH_CONSENT_RELOAD_SOURCES).toEqual([
      "continuation-current",
      "public-bootstrap",
    ]);
    expect(ACCOUNT_DELETION_PENDING_CONTEXTS).toHaveLength(3);
    expect(AUTH_INTERNAL_RETRYABLE_CONTEXTS).toHaveLength(3);
  });

  // 43 characters carry 258 bits for 32 bytes, so a canonical encoder always
  // leaves the final character's low two bits zero. An alias with a nonzero
  // remainder decodes to the same bytes but no encoder emits it, so a Java
  // consumer that re-encodes would disagree with the fixture.
  it("uses canonical base64url in every credential fixture", () => {
    const alphabet =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    const tokens = validNames.flatMap((name) =>
      [...readRaw(FIXTURE_DIR, name).matchAll(/[A-Za-z0-9_-]{43}/gu)].map(
        (match) => match[0],
      ),
    );
    expect(tokens.length).toBeGreaterThanOrEqual(6);
    for (const token of tokens) {
      expect(alphabet.indexOf(token.slice(-1)) % 4).toBe(0);
    }
  });

  // A declared value that no projection can produce is dead contract surface.
  it("produces every declared cleanup scope and next step", () => {
    const produced = new Set<string>();
    const reloadSources = new Set<string>();
    for (const channel of AUTH_CHANNELS) {
      for (const code of AUTH_PROBLEM_CODES) {
        const action = projectAuthProblemAction(code, channel);
        produced.add(action.cleanup);
        produced.add(action.next);
        if (action.consentReload !== null) {
          reloadSources.add(action.consentReload);
        }
      }
      for (const outcome of AUTH_CALLBACK_OUTCOMES) {
        const action = projectAuthCallbackOutcomeAction(outcome, channel);
        produced.add(action.cleanup);
        produced.add(action.next);
      }
      for (const context of AUTH_ACCOUNT_DISABLED_CONTEXTS) {
        produced.add(
          projectAuthAccountDisabledAction(context, channel).cleanup,
        );
      }
      for (const context of ACCOUNT_DELETION_PENDING_CONTEXTS) {
        produced.add(
          projectAccountDeletionPendingAction(context, channel).cleanup,
        );
      }
      for (const context of AUTH_INTERNAL_RETRYABLE_CONTEXTS) {
        const action = projectAuthInternalRetryableAction(context, channel);
        produced.add(action.cleanup);
        produced.add(action.next);
      }
    }
    produced.add(
      projectSignupContinuationAction({
        schemaVersion: "1",
        state: "signup-completion-replayable",
        replayExpiresAt: "2026-08-15T07:30:30Z",
      }).next,
    );
    produced.add(projectLoginAttemptCsrfAction().next);
    for (const scope of AUTH_CLEANUP_SCOPES) {
      expect(produced).toContain(scope);
    }
    for (const step of AUTH_NEXT_STEPS) {
      expect(produced).toContain(step);
    }
    for (const source of AUTH_CONSENT_RELOAD_SOURCES) {
      expect(reloadSources).toContain(source);
    }
  });

  it("has no reauthentication or second-OAuth vocabulary", () => {
    const vocabulary = [
      ...AUTH_PROBLEM_CODES,
      ...AUTH_CALLBACK_OUTCOMES,
      ...AUTH_SIGNUP_CONTINUATION_STATES,
      ...AUTH_NEXT_STEPS,
    ].join(" ");
    expect(vocabulary).not.toMatch(/reauth/iu);
    expect(vocabulary).not.toMatch(/step-?up/iu);
    expect(vocabulary).not.toMatch(/prompt-?login/iu);
  });

  it("re-exports auth parsers from the shared root barrel", () => {
    expect(shared.parseAuthBootstrap).toBe(parseAuthBootstrap);
    expect(shared.parseAuthenticatedAccount).toBe(parseAuthenticatedAccount);
    expect(shared.parseNativeSessionTokens).toBe(parseNativeSessionTokens);
    expect(shared.projectAuthProblemAction).toBeTypeOf("function");
    expect(shared.projectAccountDeletionPendingAction).toBeTypeOf("function");
    expect(shared.projectAuthInternalRetryableAction).toBeTypeOf("function");
    expect(shared.projectLoginAttemptCsrfAction).toBeTypeOf("function");
  });

  it("keeps existing shared contracts reachable", () => {
    expect(shared.parsePlaceCandidateResolutionResponse).toBeTypeOf("function");
    expect(shared.parseExtractionPreviewResponse).toBeTypeOf("function");
  });
});
