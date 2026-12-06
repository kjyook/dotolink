import { describe, expect, it } from "vitest";

import {
  codePointLength,
  codePointSlice,
  isWellFormedUnicode,
  lowestOccurrenceStart,
  utf8ByteLength,
} from "./code-points";

describe("code point helpers", () => {
  it("counts astral characters once", () => {
    expect(codePointLength("🍰🍰abc")).toBe(5);
    expect("🍰🍰abc".length).toBe(7);
  });

  it("slices by code points, not UTF-16 units", () => {
    expect(codePointSlice("🍰🍰abc", 2, 5)).toBe("abc");
    expect(codePointSlice("🍰🍰abc", 0, 1)).toBe("🍰");
    expect(codePointSlice("한글과 emoji 💛 끝", 0, 3)).toBe("한글과");
    expect(codePointSlice("abc", 1, 1)).toBe("");
  });

  it("returns null for out-of-range spans", () => {
    expect(codePointSlice("abc", -1, 2)).toBeNull();
    expect(codePointSlice("abc", 2, 1)).toBeNull();
    expect(codePointSlice("abc", 0, 4)).toBeNull();
    expect(codePointSlice("abc", 4, 4)).toBeNull();
    expect(codePointSlice("abc", 0.5, 2)).toBeNull();
  });

  it("binds repeated quotes to the lowest occurrence", () => {
    const caption = "🍰 카페 무브먼트 좋아요. 다시 가고 싶은 카페 무브먼트!";
    expect(lowestOccurrenceStart(caption, "카페 무브먼트")).toBe(2);
    expect(lowestOccurrenceStart(caption, "없는 문장")).toBeNull();
    expect(lowestOccurrenceStart(caption, "")).toBeNull();
  });

  it("computes UTF-8 byte lengths per code point width", () => {
    expect(utf8ByteLength("a")).toBe(1);
    expect(utf8ByteLength("ü")).toBe(2);
    expect(utf8ByteLength("가")).toBe(3);
    expect(utf8ByteLength("🍕")).toBe(4);
    expect(utf8ByteLength("가".repeat(5461) + "a")).toBe(16384);
  });

  it("detects lone surrogates as malformed", () => {
    expect(isWellFormedUnicode("정상 텍스트 💛")).toBe(true);
    expect(isWellFormedUnicode("\ud83c")).toBe(false);
    expect(isWellFormedUnicode("\udc00abc")).toBe(false);
  });
});
