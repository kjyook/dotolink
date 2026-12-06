import { describe, expect, it } from "vitest";
import {
  AuthContractViolation, decodeAuthJson, parseAccountDeletionAccepted,
  parseAccountDeletionProviderActionRequired, parseAppleAuthBootstrap,
  parseAppleLoginAttemptCreated, parseAppleLoginAttemptRequest,
  parseAppleLoginCompleted, parseAppleLoginCompleteRequest,
  parseAuthBootstrap, parseAuthenticatedAccount,
} from "./parse";

const opaque = "A".repeat(43);
const expiresAt = "2026-10-08T00:00:00Z";
const bootstrap = { schemaVersion: "1", provider: "apple", enabled: false, policy: null, channelReady: false };

describe("Apple Native auth contract", () => {
  it("binds bootstrap to the selected provider while /me accepts either", () => {
    expect(parseAppleAuthBootstrap(bootstrap)).toEqual(bootstrap);
    expect(() => parseAuthBootstrap(bootstrap)).toThrow(AuthContractViolation);
    expect(() => parseAppleAuthBootstrap({ ...bootstrap, provider: "kakao" })).toThrow(AuthContractViolation);
    expect(parseAuthenticatedAccount({ schemaVersion: "1", state: "authenticated", provider: "apple", policyAcceptanceRequired: false }).provider).toBe("apple");
  });

  it("accepts only Native attempts with canonical nonce/state/challenge", () => {
    const request = { channel: "native", returnTarget: "map", nativeTicketChallenge: opaque };
    expect(parseAppleLoginAttemptRequest(request)).toEqual(request);
    expect(() => parseAppleLoginAttemptRequest({ channel: "web", returnTarget: "map" })).toThrow();
    const response = { schemaVersion: "1", provider: "apple", state: opaque, nonce: opaque, expiresAt };
    expect(parseAppleLoginAttemptCreated(response)).toEqual(response);
    for (const patch of [{ nonce: "_".repeat(43) }, { state: null }, { provider: "kakao" }, { user: "injected" }]) {
      expect(() => parseAppleLoginAttemptCreated({ ...response, ...patch })).toThrow();
    }
  });

  it("rejects provider material outside the exact bounded request", () => {
    const request = { state: opaque, verifier: opaque, authorizationCode: "code", identityToken: "e30.e30.c2ln" };
    expect(parseAppleLoginCompleteRequest(request)).toEqual(request);
    for (const patch of [{ authorizationCode: "code\n" }, { authorizationCode: "c".repeat(2049) }, { identityToken: "a.b." }, { identityToken: `a.b.${"c".repeat(16384)}` }, { email: "untrusted@example.test" }, { user: "untrusted" }]) {
      expect(() => parseAppleLoginCompleteRequest({ ...request, ...patch })).toThrow();
    }
    const raw = Uint8Array.from('{"state":"a","state":"b"}', (char) => char.charCodeAt(0));
    expect(() => decodeAuthJson(raw, "success")).toThrow();
  });

  it("keeps signup and membership handoffs mutually exclusive", () => {
    for (const [kind, field, prefix] of [["membership-ticket", "ticket", "pp_nt_v1."], ["signup-policy-required", "signupTicket", "pp_sc_v1."]] as const) {
      const response = { schemaVersion: "1", kind, [field]: prefix + opaque, expiresAt, returnTarget: "me" };
      expect(parseAppleLoginCompleted(response)).toEqual(response);
      expect(() => parseAppleLoginCompleted({ ...response, authorizationCode: "private" })).toThrow();
      expect(() => parseAppleLoginCompleted({ ...response, [field]: "pp_at_v1." + opaque })).toThrow();
    }
  });

  it("does not confuse terminal user action with pending server retry", () => {
    const terminal = { state: "deleted-provider-action-required" };
    expect(parseAccountDeletionProviderActionRequired(terminal)).toEqual(terminal);
    expect(() => parseAccountDeletionAccepted(terminal)).toThrow();
    expect(() => parseAccountDeletionProviderActionRequired({ state: "deletion-pending" })).toThrow();
    expect(() => parseAccountDeletionProviderActionRequired({ ...terminal, token: "private" })).toThrow();
  });
});
