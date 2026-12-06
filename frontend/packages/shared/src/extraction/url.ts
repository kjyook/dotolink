import type { InputRouteKind } from "./types";

/**
 * Canonical-form checker for `input.normalizedUrl` / `document.sourceUrl`.
 * Full input validation and problem-code mapping run on the Backend before any
 * external call; the client only needs to recognize the exact trailing-slash
 * canonical shape the Backend emits, so this is a closed regex on purpose —
 * no URL parser divergence between platforms.
 */

export const ALLOWED_INSTAGRAM_HOSTS = [
  "instagram.com",
  "www.instagram.com",
  "m.instagram.com",
] as const;

const CANONICAL_PREVIEW_URL_PATTERN =
  /^https:\/\/(instagram\.com|www\.instagram\.com|m\.instagram\.com)\/(p|reel|reels)\/([A-Za-z0-9_-]{5,64})\/$/;

export interface CanonicalInstagramUrlParts {
  readonly host: (typeof ALLOWED_INSTAGRAM_HOSTS)[number];
  readonly inputRouteKind: InputRouteKind;
  readonly shortcode: string;
}

export function parseCanonicalInstagramUrl(url: string): CanonicalInstagramUrlParts | null {
  const match = CANONICAL_PREVIEW_URL_PATTERN.exec(url);
  if (match === null) {
    return null;
  }
  const [, host, routeSegment, shortcode] = match;
  if (host === undefined || routeSegment === undefined || shortcode === undefined) {
    return null;
  }
  const inputRouteKind: InputRouteKind =
    routeSegment === "p" ? "POST" : routeSegment === "reel" ? "REEL" : "REELS";
  return {
    host: host as (typeof ALLOWED_INSTAGRAM_HOSTS)[number],
    inputRouteKind,
    shortcode,
  };
}

export function isCanonicalInstagramPreviewUrl(url: string): boolean {
  return parseCanonicalInstagramUrl(url) !== null;
}
