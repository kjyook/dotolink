import { utf8ByteLength } from "./code-points";

export type TikTokPostUrl =
  | {
      readonly kind: "post";
      readonly normalizedUrl: string;
      readonly handle: string;
      readonly route: "video" | "photo";
      readonly postId: string;
    }
  | { readonly kind: "short"; readonly normalizedUrl: string };

const SUBMITTED =
  /^https:\/\/(www\.tiktok\.com|m\.tiktok\.com|tiktok\.com|vm\.tiktok\.com|vt\.tiktok\.com)(?::443)?(\/[^?#]*)(?:\?[^#]*)?(?:#.*)?$/i;
const POST = /^\/@([A-Za-z0-9_.]{0,23}[A-Za-z0-9_])\/(video|photo)\/([1-9][0-9]{0,19})\/?$/;
const SHORT = /^\/(?:t\/)?([A-Za-z0-9-]{1,64})\/?$/;

export function parseTikTokPostUrl(raw: string): TikTokPostUrl | null {
  if (raw.length > 2048 || /[\p{Z}\p{Cc}\p{Cs}\\]/u.test(raw) || utf8ByteLength(raw) > 2048) return null;

  const match = SUBMITTED.exec(raw);
  if (!match?.[1] || !match[2]) return null;
  const host = match[1].toLowerCase();
  const path = match[2];
  const shortHost = host === "vm.tiktok.com" || host === "vt.tiktok.com";
  if (!shortHost) {
    const post = POST.exec(path);
    if (post?.[1] && (post[2] === "video" || post[2] === "photo") && post[3]) {
      const [, handle, route, postId] = post;
      return {
        kind: "post",
        normalizedUrl: `https://www.tiktok.com/@${handle}/${route}/${postId}`,
        handle,
        route,
        postId,
      };
    }
  }

  if (shortHost === path.startsWith("/t/")) return null;
  const code = SHORT.exec(path)?.[1];
  return code ? { kind: "short", normalizedUrl: `https://${host}${shortHost ? "/" : "/t/"}${code}` } : null;
}

export function parseCanonicalTikTokPostUrl(raw: string): Extract<TikTokPostUrl, { kind: "post" }> | null {
  const parsed = parseTikTokPostUrl(raw);
  return parsed?.kind === "post" && parsed.normalizedUrl === raw ? parsed : null;
}

const PREVIEW = /^https:\/\/(p16-common-sign\.tiktokcdn\.com|p19-common-sign\.tiktokcdn\.com|[a-z0-9-]+(?:\.[a-z0-9-]+)*\.tiktokcdn-(?:eu|us)\.com)(?::443)?(?:[/?][^#]*)?$/;

export function isTikTokPreviewUrl(value: unknown): value is string {
  return typeof value === "string" && value.length <= 4096 && utf8ByteLength(value) <= 4096
    && !/[\p{Cc}\p{Cs}\p{Z}"<>\\^\x60{|}\[\]]/u.test(value)
    && !/%(?![0-9A-Fa-f]{2})/u.test(value) && PREVIEW.test(value);
}
