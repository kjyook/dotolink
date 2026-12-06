import { describe, expect, it } from "vitest";

import {
  AuthContractViolation,
  decodeAuthJson,
  parseAccountDeletionAccepted,
  parseAccountDeletionRequest,
  parseAuthBootstrap,
  parseAuthPolicyAcceptance,
  parseAuthProblem,
  parseLoginAttemptCreated,
  parseLoginAttemptRequest,
  parseNativeRefreshRequest,
  parseNativeTicketExchangeRequest,
  parseSignupCancelRequest,
  parseSignupCompleteRequest,
  parseSignupContinuationState,
} from "./parse";
import {
  AUTH_PROBLEM_CODES,
  AUTH_PROBLEM_RETRYABLE,
  AUTH_PROBLEM_STATUS,
} from "./types";

/** Canonical 43-char base64url: a real encoding of 32 bytes. */
const B64 = "cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAA";
const VERIFIER = "cGlucG9wLWZpeHR1cmUtdmVyaWZpZXIAAAAAAAAAAAA";
/** Same 32 bytes as B64 but with nonzero unused bits in the final character. */
const B64_ALIAS = "cGlucG9wLWZpeHR1cmUtc2lnbnVwAAAAAAAAAAAAAAB";
const REQUEST_ID = "pp_rq_v1.cGlucG9wLXJlcS0wMTIzNA";
const ACCEPTANCE = {
  termsVersion: "2026-08-01",
  privacyVersion: "2026-08-01",
  accepted: true,
} as const;

const rejects = (run: () => unknown): void => {
  expect(run).toThrowError(AuthContractViolation);
};

const utf8 = (text: string): Uint8Array => {
  const bytes: number[] = [];
  for (const scalar of text) {
    const codePoint = scalar.codePointAt(0);
    if (codePoint === undefined) {
      continue;
    }
    if (codePoint <= 0x7f) {
      bytes.push(codePoint);
    } else if (codePoint <= 0x7ff) {
      bytes.push(0xc0 | (codePoint >> 6), 0x80 | (codePoint & 0x3f));
    } else if (codePoint <= 0xffff) {
      bytes.push(
        0xe0 | (codePoint >> 12),
        0x80 | ((codePoint >> 6) & 0x3f),
        0x80 | (codePoint & 0x3f),
      );
    } else {
      bytes.push(
        0xf0 | (codePoint >> 18),
        0x80 | ((codePoint >> 12) & 0x3f),
        0x80 | ((codePoint >> 6) & 0x3f),
        0x80 | (codePoint & 0x3f),
      );
    }
  }
  return new Uint8Array(bytes);
};

describe("login attempt request", () => {
  it("accepts the exact per-channel shapes", () => {
    expect(
      parseLoginAttemptRequest({ channel: "web", returnTarget: "me" }),
    ).toEqual({ channel: "web", returnTarget: "me" });
    expect(
      parseLoginAttemptRequest({
        channel: "native",
        returnTarget: "map",
        nativeTicketChallenge: B64,
      }),
    ).toEqual({
      channel: "native",
      returnTarget: "map",
      nativeTicketChallenge: B64,
    });
  });

  it("rejects cross-channel, unknown and policy fields", () => {
    // Web must not carry a native challenge.
    rejects(() =>
      parseLoginAttemptRequest({
        channel: "web",
        returnTarget: "me",
        nativeTicketChallenge: B64,
      }),
    );
    // Native must carry one.
    rejects(() =>
      parseLoginAttemptRequest({ channel: "native", returnTarget: "me" }),
    );
    // A login attempt never carries policy acceptance.
    rejects(() =>
      parseLoginAttemptRequest({
        channel: "web",
        returnTarget: "me",
        policyAcceptance: ACCEPTANCE,
      }),
    );
    // Return targets are closed; no host, path or arbitrary value.
    rejects(() =>
      parseLoginAttemptRequest({ channel: "web", returnTarget: "/archive" }),
    );
    rejects(() =>
      parseLoginAttemptRequest({ channel: "desktop", returnTarget: "me" }),
    );
  });
});

describe("signup completion request", () => {
  it("accepts finalize and replay as mutually exclusive Web shapes", () => {
    expect(
      parseSignupCompleteRequest({
        channel: "web",
        policyAcceptance: ACCEPTANCE,
      }),
    ).toEqual({ channel: "web", policyAcceptance: ACCEPTANCE });
    expect(
      parseSignupCompleteRequest({ channel: "web", mode: "replay" }),
    ).toEqual({
      channel: "web",
      mode: "replay",
    });
  });

  it("rejects a mixed finalize and replay body", () => {
    rejects(() =>
      parseSignupCompleteRequest({
        channel: "web",
        mode: "replay",
        policyAcceptance: ACCEPTANCE,
      }),
    );
  });

  it("accepts the Native shape and rejects a Native replay mode", () => {
    expect(
      parseSignupCompleteRequest({
        channel: "native",
        signupTicket: `pp_sc_v1.${B64}`,
        verifier: VERIFIER,
        policyAcceptance: ACCEPTANCE,
      }),
    ).toEqual({
      channel: "native",
      signupTicket: `pp_sc_v1.${B64}`,
      verifier: VERIFIER,
      policyAcceptance: ACCEPTANCE,
    });
    rejects(() =>
      parseSignupCompleteRequest({
        channel: "native",
        signupTicket: `pp_sc_v1.${B64}`,
        verifier: VERIFIER,
        mode: "replay",
      }),
    );
  });

  it("requires accepted to be literal true", () => {
    rejects(() =>
      parseSignupCompleteRequest({
        channel: "web",
        policyAcceptance: { ...ACCEPTANCE, accepted: false },
      }),
    );
    rejects(() =>
      parseAuthPolicyAcceptance({ ...ACCEPTANCE, accepted: "true" }),
    );
  });

  it("rejects a session credential smuggled into a signup body", () => {
    rejects(() =>
      parseSignupCompleteRequest({
        channel: "web",
        policyAcceptance: ACCEPTANCE,
        accessToken: `pp_at_v1.${B64}`,
      }),
    );
  });
});

describe("signup cancel request", () => {
  it("accepts the exact per-channel shapes", () => {
    expect(parseSignupCancelRequest({ channel: "web" })).toEqual({
      channel: "web",
    });
    expect(
      parseSignupCancelRequest({
        channel: "native",
        signupTicket: `pp_sc_v1.${B64}`,
        verifier: VERIFIER,
      }),
    ).toEqual({
      channel: "native",
      signupTicket: `pp_sc_v1.${B64}`,
      verifier: VERIFIER,
    });
  });

  it("rejects a Web cancel carrying ticket material", () => {
    rejects(() =>
      parseSignupCancelRequest({
        channel: "web",
        signupTicket: `pp_sc_v1.${B64}`,
      }),
    );
  });
});

describe("native credential requests", () => {
  it("requires the exact ticket and verifier pair", () => {
    expect(
      parseNativeTicketExchangeRequest({
        ticket: `pp_nt_v1.${B64}`,
        verifier: VERIFIER,
      }),
    ).toEqual({ ticket: `pp_nt_v1.${B64}`, verifier: VERIFIER });
    // A signup ticket cannot be exchanged for a session.
    rejects(() =>
      parseNativeTicketExchangeRequest({
        ticket: `pp_sc_v1.${B64}`,
        verifier: VERIFIER,
      }),
    );
  });

  it("requires both refresh fields with the exact request id grammar", () => {
    expect(
      parseNativeRefreshRequest({
        refreshToken: `pp_rt_v1.${VERIFIER}`,
        requestId: REQUEST_ID,
      }),
    ).toEqual({
      refreshToken: `pp_rt_v1.${VERIFIER}`,
      requestId: REQUEST_ID,
    });
    // Missing or malformed fields are request-shape rejections.
    rejects(() =>
      parseNativeRefreshRequest({ refreshToken: `pp_rt_v1.${VERIFIER}` }),
    );
    rejects(() =>
      parseNativeRefreshRequest({
        refreshToken: `pp_rt_v1.${VERIFIER}`,
        requestId: "not-a-request-id",
      }),
    );
    // An access token is not a refresh credential.
    rejects(() =>
      parseNativeRefreshRequest({
        refreshToken: `pp_at_v1.${VERIFIER}`,
        requestId: REQUEST_ID,
      }),
    );
  });
});

describe("canonical encodings and timestamps", () => {
  // A noncanonical alias decodes to the same 32 bytes but no encoder emits it,
  // so accepting it would let two strings mean one credential.
  it("rejects a same-byte base64url alias", () => {
    const alphabet =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    // Identical prefix and identical high four bits in the final character means
    // identical 32 bytes; only the two unused bits differ.
    expect(B64_ALIAS.slice(0, 42)).toBe(B64.slice(0, 42));
    expect(alphabet.indexOf(B64_ALIAS.slice(-1)) >> 2).toBe(
      alphabet.indexOf(B64.slice(-1)) >> 2,
    );
    expect(B64_ALIAS).not.toBe(B64);
    rejects(() =>
      parseNativeTicketExchangeRequest({
        ticket: `pp_nt_v1.${B64_ALIAS}`,
        verifier: VERIFIER,
      }),
    );
    rejects(() =>
      parseNativeTicketExchangeRequest({
        ticket: `pp_nt_v1.${B64}`,
        verifier: B64_ALIAS,
      }),
    );
  });

  it("rejects a noncanonical refresh request id", () => {
    rejects(() =>
      parseNativeRefreshRequest({
        refreshToken: `pp_rt_v1.${VERIFIER}`,
        // 16 bytes leave four unused bits, so the final character must be one
        // of A, Q, g or w.
        requestId: "pp_rq_v1.cGlucG9wLXJlcS0wMTIzNB",
      }),
    );
  });

  // Date.parse would silently normalize these to a different instant.
  it.each([
    "2026-02-29T12:00:00Z",
    "2026-04-31T12:00:00Z",
    "2026-01-01T24:00:00Z",
    "2026-06-30T23:59:60Z",
  ])("rejects the nonexistent instant %s", (stamp) => {
    rejects(() =>
      parseSignupContinuationState({
        schemaVersion: "1",
        state: "signup-completion-replayable",
        replayExpiresAt: stamp,
      }),
    );
  });

  it("accepts a real leap day", () => {
    expect(
      parseSignupContinuationState({
        schemaVersion: "1",
        state: "signup-completion-replayable",
        replayExpiresAt: "2028-02-29T12:00:00Z",
      }).schemaVersion,
    ).toBe("1");
  });

  const withPolicyPaths = (
    termsPath: string,
    privacyPath = "/legal/privacy/2026-08-01",
  ): unknown => ({
    schemaVersion: "1",
    provider: "kakao",
    enabled: true,
    policy: {
      termsVersion: "2026-08-01",
      privacyVersion: "2026-08-01",
      termsPath,
      privacyPath,
    },
    channelReady: true,
  });

  it("accepts only the version-bound fixed policy paths", () => {
    expect(
      parseAuthBootstrap(
        withPolicyPaths("/legal/terms/2026-08-01", "/legal/privacy/2026-08-01"),
      ),
    ).toMatchObject({
      policy: {
        termsPath: "/legal/terms/2026-08-01",
        privacyPath: "/legal/privacy/2026-08-01",
      },
    });
  });

  it.each([
    "https://pinpop.example/legal/terms/2026-08-01",
    "/legal/terms",
    "/legal/terms/2026-07-31",
    "/legal/terms/2026-08-01?lang=ko",
    "/legal/terms/../terms/2026-08-01",
    "/legal/privacy/2026-08-01",
  ])("rejects the non-exact terms path %s", (termsPath) => {
    rejects(() => parseAuthBootstrap(withPolicyPaths(termsPath)));
  });

  it.each([
    "https://pinpop.example/legal/privacy/2026-08-01",
    "/legal/privacy",
    "/legal/privacy/2026-07-31",
    "/legal/privacy/2026-08-01#summary",
    "/legal/privacy/../privacy/2026-08-01",
    "/legal/terms/2026-08-01",
  ])("rejects the non-exact privacy path %s", (privacyPath) => {
    rejects(() =>
      parseAuthBootstrap(
        withPolicyPaths("/legal/terms/2026-08-01", privacyPath),
      ),
    );
  });

  it("rejects the removed full-URL field names", () => {
    rejects(() =>
      parseAuthBootstrap({
        schemaVersion: "1",
        provider: "kakao",
        enabled: true,
        policy: {
          termsVersion: "2026-08-01",
          privacyVersion: "2026-08-01",
          termsUrl: "https://pinpop.example/legal/terms/2026-08-01",
          privacyUrl: "https://pinpop.example/legal/privacy/2026-08-01",
        },
        channelReady: true,
      }),
    );
  });
});

describe("problem body against the observed HTTP status", () => {
  const body = {
    type: "https://pinpop.example/problems/auth",
    title: "Authentication request failed",
    status: 401,
    code: "AUTH_REFRESH_INVALID",
    retryable: false,
  } as const;

  it("accepts a body that repeats the observed status", () => {
    expect(parseAuthProblem(body, 401).code).toBe("AUTH_REFRESH_INVALID");
  });

  // A drifting server could otherwise trigger terminal credential cleanup from
  // a response that was not actually a 401.
  it("rejects a body whose status disagrees with the response", () => {
    rejects(() => parseAuthProblem(body, 200));
    rejects(() => parseAuthProblem({ ...body, status: 500 }, 401));
  });

  // Agreeing with the response is not enough. A 403 that carries a refresh
  // failure would otherwise clear all five Web cookies for what the contract
  // only ever emits at 401.
  it("rejects a self-consistent pair the code never uses", () => {
    rejects(() => parseAuthProblem({ ...body, status: 403 }, 403));
  });

  it("pins every code that the contract gives a status", () => {
    for (const code of AUTH_PROBLEM_CODES) {
      const status = AUTH_PROBLEM_STATUS[code];
      if (status === null) continue;
      const parsed = parseAuthProblem(
        { ...body, code, status, retryable: AUTH_PROBLEM_RETRYABLE[code] },
        status,
      );
      expect(parsed.status).toBe(status);
      rejects(() =>
        parseAuthProblem(
          {
            ...body,
            code,
            status: 418,
            retryable: AUTH_PROBLEM_RETRYABLE[code],
          },
          418,
        ),
      );
    }
  });

  // The callback-only policy-required outcome never has a problem body.
  it("rejects callback-only codes as problem bodies", () => {
    for (const code of AUTH_PROBLEM_CODES) {
      if (AUTH_PROBLEM_STATUS[code] !== null) continue;
      rejects(() =>
        parseAuthProblem(
          {
            ...body,
            code,
            status: 400,
            retryable: AUTH_PROBLEM_RETRYABLE[code],
          },
          400,
        ),
      );
    }
  });
});

describe("opaque authorization navigation target", () => {
  const AUTHORIZE =
    "https://kauth.kakao.com/oauth/authorize?client_id=1234567890&redirect_uri=https%3A%2F%2Fpinpop.example%2Fapi%2Fv1%2Fauth%2Fkakao%2Fcallback&response_type=code&scope=account_email%2Cname&state=cGlucG9wLWZpeHR1cmUtc3RhdGUAAAAAAAAAAAAAAAA&code_challenge=cGlucG9wLWZpeHR1cmUtY2hhbGxlbmdlAAAAAAAAAAA&code_challenge_method=S256";

  it("preserves the Backend-owned target byte-for-byte", () => {
    expect(
      parseLoginAttemptCreated({
        authorizationUrl: AUTHORIZE,
        expiresAt: "2026-08-15T07:40:00Z",
      }).authorizationUrl,
    ).toBe(AUTHORIZE);
  });

  // Shared intentionally does not become a second authority for the Kakao URL
  // wire. Each channel checks the trusted HTTPS envelope with its standard URL
  // parser immediately before navigation.
  it.each([
    "https://kauth.kakao.com.evil.example/oauth/authorize?client_id=1",
    "https://kauth.kakao.com/oauth/authorize?scope=x&client_id=1",
    "opaque-navigation-target",
  ])("does not canonicalize or reinterpret %s", (authorizationUrl) => {
    expect(
      parseLoginAttemptCreated({
        authorizationUrl,
        expiresAt: "2026-08-15T07:40:00Z",
      }).authorizationUrl,
    ).toBe(authorizationUrl);
  });

  it("keeps only the minimal nonblank and byte-cap boundary", () => {
    for (const authorizationUrl of ["", "   ", null, 42]) {
      rejects(() =>
        parseLoginAttemptCreated({
          authorizationUrl,
          expiresAt: "2026-08-15T07:40:00Z",
        }),
      );
    }

    const atCap = "x".repeat(2048);
    expect(
      parseLoginAttemptCreated({
        authorizationUrl: atCap,
        expiresAt: "2026-08-15T07:40:00Z",
      }).authorizationUrl,
    ).toBe(atCap);
    rejects(() =>
      parseLoginAttemptCreated({
        authorizationUrl: `${atCap}x`,
        expiresAt: "2026-08-15T07:40:00Z",
      }),
    );
  });
});

describe("account deletion request", () => {
  it("requires explicit confirmation", () => {
    expect(parseAccountDeletionRequest({ confirmed: true })).toEqual({
      confirmed: true,
    });
    rejects(() => parseAccountDeletionRequest({ confirmed: false }));
    rejects(() => parseAccountDeletionRequest({}));
    // No reauthentication proof is part of this contract.
    rejects(() =>
      parseAccountDeletionRequest({ confirmed: true, reauthenticated: true }),
    );
  });
});

describe("account deletion response", () => {
  it("accepts the only approved state", () => {
    expect(parseAccountDeletionAccepted({ state: "deletion-pending" })).toEqual(
      {
        state: "deletion-pending",
      },
    );
  });

  // 204 carries no body, so "deleted" is not a wire value and must not become
  // one by way of a lenient parser.
  it("rejects a state the wire never carries", () => {
    rejects(() => parseAccountDeletionAccepted({ state: "deleted" }));
    rejects(() => parseAccountDeletionAccepted({ state: "" }));
  });

  // The local delete already committed, so nothing is left to poll or retry.
  it("rejects a progress or retry hint", () => {
    rejects(() =>
      parseAccountDeletionAccepted({
        state: "deletion-pending",
        retryAfter: 900,
      }),
    );
    rejects(() =>
      parseAccountDeletionAccepted({
        state: "deletion-pending",
        unlinkStatus: "PENDING",
      }),
    );
    rejects(() => parseAccountDeletionAccepted({}));
  });
});

describe("raw JSON member uniqueness", () => {
  const PROBLEM =
    '{"type":"https://pinpop.example/problems/auth","title":"Authentication request failed","status":401,"code":"AUTH_REFRESH_INVALID","retryable":false}';

  it("passes conforming documents through unchanged", () => {
    expect(decodeAuthJson(utf8(PROBLEM), "problem")).toEqual(
      JSON.parse(PROBLEM),
    );
    expect(
      decodeAuthJson(utf8('{"state":"deletion-pending"}'), "problem"),
    ).toEqual({
      state: "deletion-pending",
    });
  });

  // The dangerous shape: the last occurrence is canonical, so JSON.parse yields
  // a payload the object-level parser would accept.
  it("rejects a duplicate whose final occurrence is canonical", () => {
    const raw = '{"state":"deleted","state":"deletion-pending"}';
    expect(JSON.parse(raw)).toEqual({ state: "deletion-pending" });
    rejects(() => decodeAuthJson(utf8(raw), "problem"));
  });

  // The approved maxima are per body class, and padding is out of contract
  // however canonical the body looks once parsed.
  it("holds each body class to its approved maximum", () => {
    // `{"a":1` plus `}` is seven bytes; the rest is padding.
    const padded = (bytes: number): Uint8Array =>
      utf8(`{"a":1${" ".repeat(bytes - 7)}}`);

    expect(decodeAuthJson(padded(8 * 1024), "problem")).toEqual({ a: 1 });
    rejects(() => decodeAuthJson(padded(8 * 1024 + 1), "problem"));

    // The same body is still within the success maximum.
    expect(decodeAuthJson(padded(8 * 1024 + 1), "success")).toEqual({ a: 1 });
    expect(decodeAuthJson(padded(32 * 1024), "success")).toEqual({ a: 1 });
    rejects(() => decodeAuthJson(padded(32 * 1024 + 1), "success"));
  });

  // Refused on length alone, before anything decodes or scans the bytes.
  it("refuses an oversized body without decoding it", () => {
    const oversized = new Uint8Array(32 * 1024 + 1).fill(0xff);
    rejects(() => decodeAuthJson(oversized, "success"));
  });

  it("rejects a duplicate nested in an object or an array", () => {
    rejects(() =>
      decodeAuthJson(
        utf8('{"policy":{"termsVersion":"a","termsVersion":"b"}}'),
        "problem",
      ),
    );
    rejects(() =>
      decodeAuthJson(utf8('{"items":[{"a":1},{"b":1,"b":2}]}'), "problem"),
    );
  });

  // A member name can appear inside a string value, a nested object may reuse a
  // name its parent already used, and escapes may hide either. Rejecting these
  // would break conforming responses, which is worse than the bug being fixed.
  it("does not reject a name that only looks repeated", () => {
    expect(
      decodeAuthJson(utf8('{"title":"\\"title\\": duplicated"}'), "problem"),
    ).toEqual({ title: '"title": duplicated' });
    expect(
      decodeAuthJson(utf8('{"a":{"a":1},"b":{"a":2}}'), "problem"),
    ).toEqual({
      a: { a: 1 },
      b: { a: 2 },
    });
    expect(decodeAuthJson(utf8('{"a":"x,\\"a\\":y"}'), "problem")).toEqual({
      a: 'x,"a":y',
    });
    expect(decodeAuthJson(utf8('{"a":"}{[]"}'), "problem")).toEqual({
      a: "}{[]",
    });
  });

  // An escaped name and its literal spelling are the same member to JSON.parse,
  // so comparing raw spellings would miss the collision.
  it("compares decoded names, not raw spellings", () => {
    expect(JSON.parse('{"a":1,"\\u0061":2}')).toEqual({ a: 2 });
    rejects(() => decodeAuthJson(utf8('{"a":1,"\\u0061":2}'), "problem"));
  });

  it("rejects malformed JSON before looking for duplicates", () => {
    rejects(() => decodeAuthJson(utf8("{"), "problem"));
    rejects(() => decodeAuthJson(utf8(""), "problem"));
  });

  it("does not copy hostile member names into violation messages", () => {
    const hostileName = "member-value-that-must-not-be-logged";
    const messages: string[] = [];
    for (const run of [
      () =>
        decodeAuthJson(
          utf8(`{"${hostileName}":1,"${hostileName}":2}`),
          "problem",
        ),
      () =>
        parseAccountDeletionAccepted({
          [hostileName]: "deletion-pending",
        }),
    ]) {
      try {
        run();
      } catch (error) {
        expect(error).toBeInstanceOf(AuthContractViolation);
        messages.push((error as AuthContractViolation).message);
      }
    }
    expect(messages).toHaveLength(2);
    expect(messages.every((message) => !message.includes(hostileName))).toBe(
      true,
    );
  });
});

describe("raw JSON UTF-8 boundary", () => {
  it("decodes canonical multi-byte UTF-8 before parsing JSON", () => {
    expect(decodeAuthJson(utf8('{"이름":"핀팝 🗺️"}'), "problem")).toEqual({
      이름: "핀팝 🗺️",
    });
  });

  it.each([
    { malformed: [0x80] },
    { malformed: [0xc0, 0xaf] },
    { malformed: [0xe2, 0x82] },
    { malformed: [0xed, 0xa0, 0x80] },
    { malformed: [0xf0, 0x80, 0x80, 0xaf] },
    { malformed: [0xf4, 0x90, 0x80, 0x80] },
    { malformed: [0xf5, 0x80, 0x80, 0x80] },
  ])("rejects malformed UTF-8 bytes $malformed", ({ malformed }) => {
    const prefix = [...utf8('{"url":"https://pinpop.example/')];
    const suffix = [...utf8('"}')];
    rejects(() =>
      decodeAuthJson(
        new Uint8Array([...prefix, ...malformed, ...suffix]),
        "problem",
      ),
    );
  });
});
