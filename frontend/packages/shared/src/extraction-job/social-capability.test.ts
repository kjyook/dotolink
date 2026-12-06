import { describe, expect, it } from "vitest";
import { decodeSocialSourceCapabilities } from "./social-capability";

const bytes = (value: object) => Uint8Array.from(JSON.stringify(value), (character) => character.charCodeAt(0));

describe("social source capabilities", () => {
  it("keeps social-v2 reads available while YouTube submissions are disabled", () => {
    expect(decodeSocialSourceCapabilities(bytes({
      schemaVersion: "extraction-source-capabilities.v2",
      tiktokAdmission: "ENABLED",
      youtubeAdmission: "DISABLED",
    }), "social-v2")).toEqual({
      selector: "social-v2",
      tiktokAdmission: "ENABLED",
      youtubeAdmission: "DISABLED",
    });
  });

  it("falls back to the exact v1 reply from an older server", () => {
    expect(decodeSocialSourceCapabilities(bytes({
      schemaVersion: "extraction-source-capabilities.v1",
      tiktokAdmission: "ENABLED",
    }), null)).toEqual({
      selector: "tiktok-v1",
      tiktokAdmission: "ENABLED",
      youtubeAdmission: "DISABLED",
    });
  });

  it.each([null, "tiktok-v1", "social-v2,social-v2"])("requires the matching v2 selector for %s", (selector) => {
    expect(decodeSocialSourceCapabilities(bytes({
      schemaVersion: "extraction-source-capabilities.v2",
      tiktokAdmission: "ENABLED",
      youtubeAdmission: "ENABLED",
    }), selector).youtubeAdmission).toBe("DISABLED");
  });
});
