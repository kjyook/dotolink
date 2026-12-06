import { utf8ByteLength } from "../extraction/code-points";
import { ANNOUNCEMENT_STATUSES } from "../announcements/types";
import { SUPPORT_CATEGORIES, SUPPORT_REVIEW_STATES, SUPPORT_REPLY_STATES } from "./types";
import { exact, enumeration, uuid, timestamp, bool, integer, nullable, communicationUtf8,
  decodeCommunicationJson, boundedJson, invalidCommunication } from "./wire";

export const COMMUNICATION_CURSOR_KINDS = ["announcements", "owner-tickets", "operator-tickets", "operator-announcements"] as const;
export type CommunicationCursorKind = typeof COMMUNICATION_CURSOR_KINDS[number];
export type CommunicationCursor = Readonly<{v: 1; kind: CommunicationCursorKind;
  filters: Readonly<Record<string, string | null>>; anchor: Readonly<Record<string, string | boolean>>}>;
const ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
function base64url(bytes: Uint8Array): string {
  let value = "";
  for (let i = 0; i < bytes.length; i += 3) {
    const n = bytes[i]! << 16 | (bytes[i + 1] ?? 0) << 8 | (bytes[i + 2] ?? 0);
    value += ALPHABET[n >>> 18 & 63]! + ALPHABET[n >>> 12 & 63]!;
    if (i + 1 < bytes.length) value += ALPHABET[n >>> 6 & 63]!;
    if (i + 2 < bytes.length) value += ALPHABET[n & 63]!;
  }
  return value;
}
function unbase64url(value: unknown): Uint8Array {
  if (typeof value !== "string" || !/^[A-Za-z0-9_-]{1,1024}$/u.test(value) || value.length % 4 === 1) return invalidCommunication("cursor");
  let buffer = 0, bits = 0;
  const bytes: number[] = [];
  for (const char of value) {
    buffer = buffer << 6 | ALPHABET.indexOf(char);
    bits += 6;
    if (bits >= 8) { bits -= 8; bytes.push(buffer >>> bits & 255); }
  }
  const result = Uint8Array.from(bytes);
  if (base64url(result) !== value) return invalidCommunication("cursor");
  return result;
}
function filters(kind: CommunicationCursorKind, input: unknown): Readonly<Record<string, string | null>> {
  if (kind === "operator-tickets") {
    const row = exact(input, ["category", "reviewState", "replyState"]);
    return {category: nullable(row.category, v => enumeration(v, SUPPORT_CATEGORIES)),
      reviewState: nullable(row.reviewState, v => enumeration(v, SUPPORT_REVIEW_STATES)),
      replyState: nullable(row.replyState, v => enumeration(v, SUPPORT_REPLY_STATES))};
  }
  if (kind === "operator-announcements") {
    const row = exact(input, ["status"]);
    return {status: nullable(row.status, v => enumeration(v, ANNOUNCEMENT_STATUSES))};
  }
  exact(input, []);
  return {};
}
export function parseCommunicationCursor(value: unknown, expectedKind: CommunicationCursorKind,
  expectedFilters: Readonly<Record<string, string | null>>): CommunicationCursor {
  const row = exact(value, ["v", "kind", "filters", "anchor"]);
  const kind = enumeration(row.kind, COMMUNICATION_CURSOR_KINDS);
  if (row.v !== 1 || kind !== expectedKind) return invalidCommunication("cursor");
  const selectedFilters = filters(kind, row.filters), wanted = filters(kind, expectedFilters);
  if (JSON.stringify(selectedFilters) !== JSON.stringify(wanted)) return invalidCommunication("cursor");
  let anchor: Record<string, string | boolean>;
  if (kind === "announcements") {
    const a = exact(row.anchor, ["pinned", "publishedAt", "id"]);
    anchor = {pinned: bool(a.pinned), publishedAt: timestamp(a.publishedAt), id: uuid(a.id)};
  } else if (kind === "operator-announcements") {
    const a = exact(row.anchor, ["updatedAt", "id"]);
    anchor = {updatedAt: timestamp(a.updatedAt), id: uuid(a.id)};
  } else {
    const a = exact(row.anchor, ["receivedAt", "id"]);
    anchor = {receivedAt: timestamp(a.receivedAt), id: uuid(a.id)};
  }
  return {v: 1, kind, filters: selectedFilters, anchor};
}
export function encodeCommunicationCursor(value: CommunicationCursor): string {
  const parsed = parseCommunicationCursor(value, value.kind, value.filters);
  const result = base64url(communicationUtf8(JSON.stringify(parsed)));
  if (result.length > 1024) return invalidCommunication("cursor");
  return result;
}
export function decodeCommunicationCursor(value: unknown, kind: CommunicationCursorKind,
  expectedFilters: Readonly<Record<string, string | null>>): CommunicationCursor {
  return parseCommunicationCursor(decodeCommunicationJson(unbase64url(value), 1024), kind, expectedFilters);
}
/** A decoded pair list retains duplicate query parameters, unlike a map. */
export function parseCommunicationQuery(pairs: readonly (readonly [string, string])[], kind: CommunicationCursorKind) {
  enumeration(kind, COMMUNICATION_CURSOR_KINDS);
  boundedJson(pairs, 8192);
  if (utf8ByteLength(pairs.map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(value)}`).join("&")) > 2048) return invalidCommunication();
  const allowed = ["pageSize", "cursor", ...(kind === "operator-tickets" ? ["category", "reviewState", "replyState", "ticketNumber"]
    : kind === "operator-announcements" ? ["status"] : [])];
  const query: Record<string, string> = {};
  for (const [key, value] of pairs) {
    if (!allowed.includes(key) || Object.hasOwn(query, key) || typeof value !== "string") return invalidCommunication();
    query[key] = value;
  }
  const pageSize = query.pageSize === undefined ? 20 : /^[1-9][0-9]*$/u.test(query.pageSize) ? integer(Number(query.pageSize), 1, 50) : invalidCommunication("pageSize");
  const selectedFilters = filters(kind, kind === "operator-tickets"
    ? {category: query.category ?? null, reviewState: query.reviewState ?? null, replyState: query.replyState ?? null}
    : kind === "operator-announcements" ? {status: query.status ?? null} : {});
  const ticketNumber = query.ticketNumber ?? null;
  if (ticketNumber !== null && (!/^SUP-[A-Z2-7]{12}$/u.test(ticketNumber) || query.cursor !== undefined)) return invalidCommunication();
  const cursor = query.cursor === undefined ? null : decodeCommunicationCursor(query.cursor, kind, selectedFilters);
  return {pageSize, cursor, filters: selectedFilters, ticketNumber};
}
