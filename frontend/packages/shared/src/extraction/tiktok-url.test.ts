import { describe, expect, it } from "vitest";
import { parseCanonicalTikTokPostUrl, parseTikTokPostUrl } from "./tiktok-url";

describe("TikTok submitted URL", () => {
  it("normalizes a post and preserves a short code without resolving it", () => {
    expect(parseTikTokPostUrl("HTTPS://M.TIKTOK.COM:443/@sample.Name/video/7694871619164032276/?source=share#copy"))
      .toEqual({
        kind: "post",
        normalizedUrl: "https://www.tiktok.com/@sample.Name/video/7694871619164032276",
        handle: "sample.Name",
        route: "video",
        postId: "7694871619164032276",
      });
    expect(parseCanonicalTikTokPostUrl("https://www.tiktok.com/@renamed/photo/7694871619164032276"))
      .toMatchObject({ route: "photo", postId: "7694871619164032276" });
    expect(parseTikTokPostUrl("https://VT.TIKTOK.COM/SuB-1/?share=yes"))
      .toEqual({ kind: "short", normalizedUrl: "https://vt.tiktok.com/SuB-1" });
    expect(parseTikTokPostUrl("https://tiktok.com/t/aBc/"))
      .toEqual({ kind: "short", normalizedUrl: "https://tiktok.com/t/aBc" });
    expect(parseCanonicalTikTokPostUrl("https://tiktok.com/t/aBc")).toBeNull();
  });

  it.each([
    "https://www.tiktok.com.example.test/@sample/video/1",
    "http://www.tiktok.com/@sample/video/1",
    "https://www.tiktok.com:80/@sample/video/1",
    "https://www.tiktok.com@example.test/@sample/video/1",
    "https://www.tiktok.com/@sample%2e/video/1",
    "https://www.tiktok.com/@sample./video/1",
    "https://www.tiktok.com/@sample/video/01",
    "https://www.tiktok.com/@sample/video/1/../2",
    "https://www.tiktok.com/@sample//video/1",
    "https://www.tiktok.com/short",
    "https://vt.tiktok.com/t/short",
    "https://vm.tiktok.com/@sample/video/1",
    "https://www.tiktok.com/@sample/video/1\nhttps://other.test",
    "https://www.tiktok.com/@sample/video/1?x=" + "가".repeat(700),
  ])("rejects %s", (url) => {
    expect(parseTikTokPostUrl(url)).toBeNull();
  });
});
