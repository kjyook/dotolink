import { afterEach, describe, expect, it, vi } from "vitest";
import { extractSourceTitleExcerpt, projectSourceTitleExcerpt } from "./source-title-excerpt";
import { PLACE_RESOLUTION_V3_SCHEMA_VERSION, type PlaceCandidateResolutionResponseV3 } from "./v3-types";

afterEach(() => vi.restoreAllMocks());
describe("display-only source title excerpt", () => {
  it.each([
    [" [광고] ✨ 맛있는  오후예요! 다음 문장", "맛있는 오후예요!"],
    ["[#광고]\n👩‍🔬\n첫 문장\n다음 문장", "첫 문장"],
    ["평점 3.5의 카페예요. 다음", "평점 3.5의 카페예요."],
    ["@pin.pop 계정의 https://example.test/a.b 카페! 다음", "@pin.pop 계정의 https://example.test/a.b 카페!"],
    ["https://example.test/a!첫 내용? 다음", "첫 내용?"],
    ["https://example.test/a?query=카페!첫 내용? 다음", "첫 내용?"],
    ["https://example.test/a.b\n@pin.pop\n010-1234-5678\n02.1234.5678\nmail@example.test\n첫 내용? 다음", "첫 내용?"],
    ["<b>카페</b> **문자**예요.", "<b>카페</b> **문자**예요."],
    ["e\u0301 👩‍🔬 가족 👨‍👩‍👧‍👦예요.", "e\u0301 👩‍🔬 가족 👨‍👩‍👧‍👦예요."],
    ["1️⃣\n첫 내용이에요.", "첫 내용이에요."],
    ["[광고] #️⃣ *️⃣ 2⃣\n첫 내용", "첫 내용"],
    ["1️⃣", null], ["1", "1"], ["1위 카페", "1위 카페"],
    [null, null], ["", null], ["  \n ", null], ["[광고]", null],
    ["[#광고] ✨👩‍🔬", null], ["https://example.test/", null],
    ["@pin.pop", null], ["010-1234-5678", null],
  ])("extracts %j as plain text", (caption, expected) => {
    expect(extractSourceTitleExcerpt(caption)).toBe(expected);
  });
  it.each([119, 120, 121])("bounds %i graphemes without splitting NFD/ZWJ", (count) => {
    for (const cluster of ["가", "e\u0301", "가\u0301", "👩‍🔬"]) {
      const caption = "내용 " + cluster.repeat(count - 3);
      const result = extractSourceTitleExcerpt(caption);
      const segments = [...new Intl.Segmenter("ko", { granularity: "grapheme" }).segment(caption)].map(x => x.segment);
      expect(result).toBe(count <= 120 ? caption : segments.slice(0, 119).join("") + "…");
    }
  });
  it("falls back when the runtime cannot segment graphemes", () => {
    const descriptor = Object.getOwnPropertyDescriptor(Intl, "Segmenter")!;
    try {
      Object.defineProperty(Intl, "Segmenter", { value: undefined, configurable: true });
      expect(extractSourceTitleExcerpt("내용이 있어요.")).toBeNull();
    } finally { Object.defineProperty(Intl, "Segmenter", descriptor); }
  });
  it("gates parsed v3, presentation, current context and complete caption", () => {
    // Intentionally partial inputs isolate the gate; integration tests use the strict parser.
    const base = { schemaVersion: PLACE_RESOLUTION_V3_SCHEMA_VERSION,
      sourcePresentation: { title: null, tags: [], status: "NOT_STATED" },
      contextExtraction: { status: "SUCCEEDED" },
      document: { caption: { status: "COLLECTED", text: "첫 내용. 다음" } },
    } as unknown as PlaceCandidateResolutionResponseV3;
    const before = JSON.stringify(base);
    for (const status of ["SUCCEEDED", "PARTIAL", "NO_CANDIDATE"] as const)
      expect(projectSourceTitleExcerpt({ ...base, contextExtraction: { ...base.contextExtraction, status } })).toBe("첫 내용.");
    for (const status of ["FAILED", "NOT_STARTED", "INVALID_OUTPUT", "CACHE_POLICY_BLOCKED"] as const)
      expect(projectSourceTitleExcerpt({ ...base, contextExtraction: { ...base.contextExtraction, status } })).toBeNull();
    expect(projectSourceTitleExcerpt({ ...base, sourcePresentation: null })).toBeNull();
    expect(projectSourceTitleExcerpt({ ...base, document: null })).toBeNull();
    expect(projectSourceTitleExcerpt({ ...base, schemaVersion: "instagram-place-candidate-resolution.v2" } as unknown as PlaceCandidateResolutionResponseV3)).toBeNull();
    expect(projectSourceTitleExcerpt({ ...base, sourcePresentation: { ...base.sourcePresentation!, title: "원본  제목" } })).toBeNull();
    expect(projectSourceTitleExcerpt({ ...base, document: { ...base.document!, caption: { ...base.document!.caption, status: "TRUNCATED" } } })).toBeNull();
    expect(JSON.stringify(base)).toBe(before);
  });
});
