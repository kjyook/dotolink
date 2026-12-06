import { describe, expect, it } from "vitest";
import {
  decodeExtractionHistoryPage,
  decodeSavedExtractionHistorySource,
  EXTRACTION_HISTORY_MAX_BYTES,
  parseExtractionHistoryPage,
  parseSavedExtractionHistorySource,
} from "./index";

const id = (n: number) => `abb00000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const time = "2026-11-21T19:02:03.000001Z";
const cursor = `fixture.YQ.${"A".repeat(43)}`;
const ready = {
  jobId: id(31), sourceId: id(2), platform: "INSTAGRAM", title: "성수 맛집",
  thumbnailUrl: "https://scontent.cdninstagram.com/a.jpg?a=1",
  acceptedAt: time, state: "READY", candidateCount: 1,
};
const saved = {
  sourceId: id(2), platform: "TIKTOK", title: null,
  thumbnailUrl: "https://p16-common-sign.tiktokcdn.com/a.jpg",
  lastLinkedAt: time, savedPlaceCount: 23,
};
const recentPage = { schemaVersion: "extraction-history-page.v1", kind: "recent", items: [ready], nextCursor: null };
const savedPage = { ...recentPage, kind: "saved", items: [saved] };
const source = {
  schemaVersion: "extraction-history-source.v1", sourceId: id(2), platform: "INSTAGRAM",
  title: null, thumbnailUrl: null, savedPlaceCount: 21, nextCursor: cursor,
  places: Array.from({ length: 20 }, (_, i) => ({ cardId: id(40 - i), displayName: "서울숲 카페", address: null })),
};
const utf8 = (text: string) => Uint8Array.from(
  encodeURIComponent(text).matchAll(/%([0-9A-F]{2})|([^%])/g),
  match => match[1] === undefined ? match[0].charCodeAt(0) : Number.parseInt(match[1], 16),
);
const bytes = (value: unknown) => utf8(JSON.stringify(value));

describe("extraction history wire", () => {
  it("decodes both list kinds and paged detail with exactly the public fields", () => {
    expect(decodeExtractionHistoryPage(bytes(recentPage))).toEqual(recentPage);
    expect(decodeExtractionHistoryPage(bytes(savedPage))).toEqual(savedPage);
    expect(decodeSavedExtractionHistorySource(bytes(source))).toEqual(source);
    const fallback = { ...ready, sourceId: null, title: null, thumbnailUrl: null,
      platform: null, candidateCount: null, state: "PROCESSING" };
    expect(parseExtractionHistoryPage({ ...recentPage, items: [fallback] }).items).toEqual([fallback]);
  });

  it("rejects duplicate identities, page overflow, incomplete pages with a cursor, and invalid ordering", () => {
    const second = { ...ready, jobId: id(30) };
    expect(parseExtractionHistoryPage({ ...recentPage, items: [ready, second] }).items).toHaveLength(2);
    expect(parseExtractionHistoryPage({ ...recentPage, items: [second, {
      ...ready, jobId: id(39), acceptedAt: "2026-11-21T19:02:03Z",
    }] }).items).toHaveLength(2);
    for (const value of [
      { ...recentPage, items: [second, ready] },
      { ...recentPage, items: [ready, ready] },
      { ...recentPage, items: Array.from({ length: 21 }, (_, i) => ({ ...ready, jobId: id(30 - i) })) },
      { ...recentPage, nextCursor: cursor },
      { ...recentPage, nextCursor: null, kind: "unknown" },
    ]) expect(() => parseExtractionHistoryPage(value)).toThrow();
    expect(() => parseSavedExtractionHistorySource({ ...source, savedPlaceCount: 20 })).toThrow();
    expect(() => parseSavedExtractionHistorySource({ ...source, places: [source.places[0], source.places[0]] })).toThrow();
  });

  it("rejects private fields, invalid metadata, and mismatched platform and state", () => {
    for (const invalid of [
      { ...ready, saveProof: "private" },
      { ...ready, normalizedUrl: "private" },
      { ...ready, thumbnailUrl: "https://wrong.invalid/preview" },
      { ...ready, thumbnailUrl: saved.thumbnailUrl },
      { ...ready, thumbnailUrl: "https://cdninstagram.com@wrong.invalid/photo.jpg" },
      { ...ready, acceptedAt: "2026-02-30T00:00:00Z" },
      { ...ready, sourceId: id(2).toUpperCase() },
      { ...ready, title: "가".repeat(86) },
      { ...ready, title: "\ud800" },
      { ...ready, state: "FAILED" },
      { ...ready, state: "EXPIRED", candidateCount: null },
      { ...ready, candidateCount: 0 },
      { ...ready, platform: null },
    ]) expect(() => parseExtractionHistoryPage({ ...recentPage, items: [invalid] })).toThrow();
    expect(() => parseExtractionHistoryPage({ ...savedPage,
      items: [{ ...saved, savedPlaceCount: Number.MAX_SAFE_INTEGER + 1 }] })).toThrow();
    expect(() => parseSavedExtractionHistorySource({ ...source, places: [{ ...source.places[0], address: "\n" }],
      nextCursor: null })).toThrow();
  });

  it("rejects duplicate JSON fields, malformed UTF-8, and oversized bodies", () => {
    const raw = '{"kind":"saved",' + JSON.stringify(recentPage).slice(1);
    expect(() => decodeExtractionHistoryPage(utf8(raw))).toThrow();
    expect(() => decodeSavedExtractionHistorySource(Uint8Array.of(0xc0, 0x80))).toThrow();
    expect(() => decodeExtractionHistoryPage(new Uint8Array(EXTRACTION_HISTORY_MAX_BYTES + 1))).toThrow();
  });
});
