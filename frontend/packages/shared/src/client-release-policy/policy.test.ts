import { describe, expect, it } from "vitest";
import {
  IOS_APP_STORE_URL,
  compareReleaseVersions,
  decideClientRelease,
  parseClientReleasePolicy,
  parseReleaseVersion,
} from "./index";
export const policy = {
  schemaVersion: 1,
  platform: "IOS",
  enabled: true,
  revision: 1,
  minimumSupportedVersion: "1.0.4",
  recommendedVersion: "1.0.10",
  storeUrl: IOS_APP_STORE_URL,
};
describe("public release policy", () => {
  it("compares numeric triples and decision boundaries", () => {
    expect(compareReleaseVersions("1.0.9", "1.0.10")).toBe(-1);
    const p = parseClientReleasePolicy(policy)!;
    expect(
      ["1.0.3", "1.0.4", "1.0.9", "1.0.10", "2.0.0", null].map((v) =>
        decideClientRelease(p, v),
      ),
    ).toEqual([
      "required",
      "recommended",
      "recommended",
      "allowed",
      "allowed",
      "allowed",
    ]);
    expect(decideClientRelease({ ...p, enabled: false }, "1.0.0")).toBe(
      "allowed",
    );
  });
  it.each([
    "01.0.0",
    "1.0",
    "1.0.0-beta",
    "1.0.0+13",
    " 1.0.0",
    "1.0.0\n",
    "1.0.-1",
    "2147483648.0.0",
    null,
    13,
  ])("rejects version %s", (v) => {
    expect(parseReleaseVersion(v)).toBeNull();
  });
  it.each([
    { schemaVersion: 2 },
    { platform: "ANDROID" },
    { enabled: "true" },
    { revision: 0 },
    { revision: 1.5 },
    { revision: 2147483648 },
    { minimumSupportedVersion: "1.1.0" },
    { storeUrl: "https://evil.invalid" },
    { recommendedVersion: null },
  ])("rejects unsupported/invalid fields %j", (patch) => {
    expect(parseClientReleasePolicy({ ...policy, ...patch })).toBeNull();
  });
  it("projects extra fields and rejects missing required fields", () => {
    expect(parseClientReleasePolicy({ ...policy, extra: "ignored" })).toEqual(
      policy,
    );
    for (const key of Object.keys(policy)) {
      const p = { ...policy } as Record<string, unknown>;
      delete p[key];
      expect(parseClientReleasePolicy(p)).toBeNull();
    }
    expect(
      parseReleaseVersion("2147483647.2147483647.2147483647"),
    ).not.toBeNull();
  });
});
