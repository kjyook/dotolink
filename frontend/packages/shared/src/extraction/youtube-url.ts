import { utf8ByteLength } from "./code-points";

export interface YoutubeVideoUrl {
  readonly videoId: string;
  readonly canonicalUrl: string;
}

const SUBMITTED = /^https:\/\/(youtube\.com|www\.youtube\.com|m\.youtube\.com|youtu\.be)(?::443)?(\/[^?#]*)(?:\?([^#]*))?(?:#[^#]*)?$/i;
const ID = /^[A-Za-z0-9_-]{11}$/;
const PREVIEW = /^https:\/\/i\.ytimg\.com\/vi\/([A-Za-z0-9_-]{11})\/[A-Za-z0-9_]+\.jpg$/;

export function parseYoutubeVideoUrl(raw: string): YoutubeVideoUrl | null {
  if (raw.length > 2048 || utf8ByteLength(raw) > 2048 ||
      /[\p{Z}\p{Cc}\p{Cs}"<>\\^`{|}]/u.test(raw) || /%(?![0-9A-Fa-f]{2})/.test(raw)) return null;

  const match = SUBMITTED.exec(raw);
  if (!match?.[1] || !match[2]) return null;
  const [, host, path, query] = match;
  const shortHost = host.toLowerCase() === "youtu.be";
  const watch = !shortHost && path === "/watch";
  let videoId: string | undefined;
  for (const part of query?.split("&") ?? []) {
    const separator = part.indexOf("=");
    const key = separator < 0 ? part : part.slice(0, separator);
    if (key === "%76") return null;
    if (key !== "v") continue;
    if (!watch || videoId !== undefined || separator < 0) return null;
    videoId = part.slice(separator + 1);
  }

  if (shortHost) {
    videoId = path.slice(1);
  } else if (path.startsWith("/shorts/")) {
    videoId = path.slice("/shorts/".length);
  }
  return videoId && ID.test(videoId)
    ? { videoId, canonicalUrl: `https://www.youtube.com/watch?v=${videoId}` }
    : null;
}

export function parseCanonicalYoutubeVideoUrl(raw: string): YoutubeVideoUrl | null {
  const parsed = parseYoutubeVideoUrl(raw);
  return parsed?.canonicalUrl === raw ? parsed : null;
}

export function isYoutubePreviewUrl(value: unknown, videoId: string): value is string {
  if (typeof value !== "string" || value.length > 4096) return false;
  const match = PREVIEW.exec(value);
  return match?.[0] === value && match[1] === videoId;
}
