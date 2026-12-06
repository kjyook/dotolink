import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";

export const PLACE_RESOLUTION_SOURCE_PREVIEW_MAX_BYTES = 4_096;

const ALLOWED_SOURCE_PREVIEW_HOSTS = ["cdninstagram.com", "fbcdn.net"] as const;

const hostMatches = (candidate: string, allowed: string): boolean =>
  candidate === allowed || candidate.endsWith(`.${allowed}`);

const isIpLiteral = (host: string): boolean =>
  host.includes(":") || /^[0-9.]+$/.test(host);

const isDnsHost = (host: string): boolean =>
  host.split(".").every(
    (label) =>
      label.length >= 1 &&
      /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/i.test(label),
  );

type ParsedSourcePreviewUrl = {
  readonly protocol: string;
  readonly username: string;
  readonly password: string;
  readonly hostname: string;
  readonly port: string;
  readonly pathname: string;
  readonly hash: string;
};

/** Exact defense-in-depth parser for the Backend-approved Meta CDN perimeter. */
export function isPlaceResolutionSourcePreviewUrl(
  value: unknown,
): value is string {
  if (
    typeof value !== "string" ||
    !isWellFormedUnicode(value) ||
    value.trim().length === 0 ||
    /[\u0000-\u0020\u007f"<>\\^`{|}]/.test(value) ||
    /%(?![0-9a-f]{2})/i.test(value) ||
    utf8ByteLength(value) > PLACE_RESOLUTION_SOURCE_PREVIEW_MAX_BYTES
  ) {
    return false;
  }

  const schemeEnd = value.indexOf("://");
  if (schemeEnd <= 0 || value.slice(0, schemeEnd).toLowerCase() !== "https") {
    return false;
  }
  const authorityStart = schemeEnd + 3;
  const slash = value.indexOf("/", authorityStart);
  const query = value.indexOf("?", authorityStart);
  const fragment = value.indexOf("#", authorityStart);
  const authorityEnd = [slash, query, fragment]
    .filter((index) => index >= 0)
    .reduce((lowest, index) => Math.min(lowest, index), value.length);
  const rawAuthority = value.slice(authorityStart, authorityEnd);
  const rawPath = value.slice(
    slash,
    query >= 0 ? query : fragment >= 0 ? fragment : value.length,
  );
  if (
    slash !== authorityEnd ||
    rawAuthority.length === 0 ||
    rawAuthority.includes("%") ||
    /[\[\]]/.test(rawPath) ||
    [...rawAuthority].some((character) => character.codePointAt(0)! > 0x7f)
  ) {
    return false;
  }

  try {
    // The shared package intentionally omits the DOM lib; both Web and Native provide URL at runtime.
    const parsed = new URL(value) as unknown as ParsedSourcePreviewUrl;
    const host = parsed.hostname.toLowerCase();
    return (
      parsed.protocol.toLowerCase() === "https:" &&
      parsed.username.length === 0 &&
      parsed.password.length === 0 &&
      parsed.hash.length === 0 &&
      (parsed.port.length === 0 || parsed.port === "443") &&
      (rawAuthority.toLowerCase() === host ||
        rawAuthority.toLowerCase() === `${host}:443`) &&
      parsed.pathname.startsWith("/") &&
      !host.endsWith(".") &&
      host !== "localhost" &&
      !isIpLiteral(host) &&
      isDnsHost(host) &&
      ALLOWED_SOURCE_PREVIEW_HOSTS.some((allowed) => hostMatches(host, allowed))
    );
  } catch {
    return false;
  }
}
