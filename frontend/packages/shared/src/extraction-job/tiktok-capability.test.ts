import { expect, it } from "vitest";
import { utf8Bytes } from "../saved-place-card-query-v2";
import { decodeTikTokAdmissionCapability, readTikTokAdmissionCapability } from "./tiktok-capability";

it("accepts only the exact enabled capability", () => {
  const enabled = { schemaVersion: "extraction-source-capabilities.v1", tiktokAdmission: "ENABLED" };
  expect(readTikTokAdmissionCapability(enabled)).toBe("ENABLED");
  for (const malformed of [
    null, [], {}, { ...enabled, future: true }, { ...enabled, schemaVersion: "v2" },
    { ...enabled, tiktokAdmission: true }, { ...enabled, tiktokAdmission: "DISABLED" },
  ]) {
    expect(readTikTokAdmissionCapability(malformed)).toBe("DISABLED");
  }
});

it("rejects oversized, non-UTF-8, or duplicate-member responses", () => {
  const encode = (value: string) => Uint8Array.from(utf8Bytes(value, "capability fixture"));
  const body = '{"schemaVersion":"extraction-source-capabilities.v1","tiktokAdmission":"ENABLED"}';
  expect(decodeTikTokAdmissionCapability(encode(body))).toBe("ENABLED");
  expect(decodeTikTokAdmissionCapability(encode(body + " ".repeat(1024)))).toBe("DISABLED");
  expect(decodeTikTokAdmissionCapability(Uint8Array.of(0xff))).toBe("DISABLED");
  expect(decodeTikTokAdmissionCapability(encode(body.replace("}", ',"tiktokAdmission":"ENABLED"}'))))
    .toBe("DISABLED");
});
