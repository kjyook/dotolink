import { describe, expect, it } from "vitest";

import { decodeExtractionJson } from ".";

const ascii = (value: string) =>
  Uint8Array.from(value, (character) => character.charCodeAt(0));

describe("decodeExtractionJson", () => {
  it("allows a result body above the auth response limit when the endpoint cap allows it", () => {
    const value = JSON.stringify({ value: "x".repeat(40 * 1_024) });
    expect(decodeExtractionJson(ascii(value), 512 * 1_024)).toEqual({
      value: "x".repeat(40 * 1_024),
    });
  });

  it("rejects duplicate members, malformed UTF-8, and bytes beyond the endpoint cap", () => {
    expect(() =>
      decodeExtractionJson(ascii('{"a":1,"\\u0061":2}'), 128),
    ).toThrow();
    expect(() =>
      decodeExtractionJson(Uint8Array.of(0xc3, 0x28), 128),
    ).toThrow();
    expect(() => decodeExtractionJson(ascii('{"a":1}'), 6)).toThrow();
  });
});
