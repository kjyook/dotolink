import { expect, it } from "vitest";
import { parseExtractionSource } from "./parse";
import { parseTikTokExtractionSource } from "./tiktok-selection";

const postId = "7694871619164032276";
const source = {
  platform: "TIKTOK",
  postId,
  canonicalUrl: `https://www.tiktok.com/@sample/video/${postId}`,
  contentType: "PHOTO",
  previewUrl: "https://p16-common-sign.tiktokcdn.com/preview?signature=Example%3D",
  observedAt: "2026-11-14T00:00:00Z",
};

it("keeps a photo on the video route and preserves the signed preview URL", () => {
  expect(parseTikTokExtractionSource(source)).toEqual(source);
  expect(parseTikTokExtractionSource({ ...source, previewUrl: null })).toMatchObject({ previewUrl: null });
  expect(() => parseExtractionSource(source)).toThrow();
});

it("rejects invalid identity, preview and result-source fields", () => {
  for (const invalid of [
    { ...source, postId: "1" },
    { ...source, canonicalUrl: `${source.canonicalUrl}?source=copy` },
    { ...source, contentType: "VIDEO", canonicalUrl: source.canonicalUrl.replace("/video/", "/photo/") },
    { ...source, previewUrl: "https://p16-common-sign.tiktokcdn.com.example.test/preview" },
    { ...source, previewUrl: "https://p16-common-sign.tiktokcdn.com/preview#fragment" },
    { ...source, previewUrl: "https://p16-common-sign.tiktokcdn.com/preview%GG" },
    { ...source, caption: "not on the wire" },
  ]) {
    expect(() => parseTikTokExtractionSource(invalid)).toThrow();
  }
});
