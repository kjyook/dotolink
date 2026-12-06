import { describe, expect, it } from "vitest";
import { parseCanonicalYoutubeVideoUrl, parseYoutubeVideoUrl } from "./youtube-url";

const videoId = "DemoPlace5_";
const canonicalUrl = `https://www.youtube.com/watch?v=${videoId}`;

describe("YouTube video URLs", () => {
  it.each([
    canonicalUrl,
    `https://m.youtube.com/watch?t=10&v=${videoId}&si=share`,
    `HTTPS://YOUTUBE.COM:443/shorts/${videoId}?si=share#fragment`,
    `https://youtu.be/${videoId}?t=7`,
  ])("normalizes %s", (url) => {
    expect(parseYoutubeVideoUrl(url)).toEqual({ videoId, canonicalUrl });
  });

  it("keeps case-sensitive IDs and requires the canonical spelling for stored links", () => {
    expect(parseCanonicalYoutubeVideoUrl(canonicalUrl)).toEqual({ videoId, canonicalUrl });
    expect(parseCanonicalYoutubeVideoUrl(`https://youtu.be/${videoId}`)).toBeNull();
    expect(parseYoutubeVideoUrl("https://youtu.be/DemoPlace7X")?.videoId).toBe("DemoPlace7X");
  });

  it.each([
    `${canonicalUrl} https://youtu.be/${videoId}`,
    `${canonicalUrl}&v=${videoId}`,
    `${canonicalUrl}&%76=${videoId}`,
    `${canonicalUrl}&v`,
    `http://youtu.be/${videoId}`,
    `https://www.youtube.com.example.org/watch?v=${videoId}`,
    `https://example.org@www.youtube.com/watch?v=${videoId}`,
    `https://www.youtube.com:444/watch?v=${videoId}`,
    `https://www.youtube.com:0443/watch?v=${videoId}`,
    "https://www.youtube.com/watch?v=DemoPlace5%5F",
    "https://www.youtube.com/watch?v=DemoPlace5",
    "https://www.youtube.com/watch?v=DemoPlace5é",
    `https://youtu.be/${videoId}/extra`,
    `https://www.youtube.com/shorts/${videoId}?v=${videoId}`,
    `https://www.youtube.com/playlist?list=${videoId}`,
    `https://www.youtube.com/live/${videoId}`,
  ])("rejects %s", (url) => {
    expect(parseYoutubeVideoUrl(url)).toBeNull();
  });
});
