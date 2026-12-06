import { isWellFormedUnicode, utf8ByteLength } from "../extraction/code-points";
import { decodeSavedPlaceContractJson } from "../saved-place-visit/contract";

export const COMMUNICATION_REQUEST_MAX_BYTES = 128 * 1024;
export const COMMUNICATION_RESPONSE_MAX_BYTES = 256 * 1024;
export const COMMUNICATION_PROBLEM_MAX_BYTES = 4096;
export const COMMUNICATION_CLIENT_DEADLINE_MS = 8000;
export const SUPPORT_RETENTION_MS = 90 * 24 * 60 * 60 * 1000;
export const SUPPORT_RECEIPT_RETENTION_MS = 24 * 60 * 60 * 1000;
export const COMMUNICATION_FIELDS = ["category", "title", "body", "diagnostics", "cursor", "pageSize", "expectedRevision", "idempotencyKey"] as const;
export type CommunicationField = typeof COMMUNICATION_FIELDS[number];

export class CommunicationContractViolation extends Error {
  constructor(readonly field: CommunicationField | null = null) {
    super("Invalid announcement or support contract");
    this.name = "CommunicationContractViolation";
  }
}
export function invalidCommunication(field: CommunicationField | null = null): never {
  throw new CommunicationContractViolation(field);
}
export function exact(value: unknown, keys: readonly string[]): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return invalidCommunication();
  const row = value as Record<string, unknown>;
  if (Object.keys(row).length !== keys.length || keys.some(key => !Object.hasOwn(row, key))) return invalidCommunication();
  return row;
}
export function enumeration<const T extends readonly string[]>(value: unknown, values: T): T[number] {
  return typeof value === "string" && values.includes(value) ? value : invalidCommunication();
}
export function integer(value: unknown, min = 1, max = Number.MAX_SAFE_INTEGER): number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= min && value <= max ? value : invalidCommunication();
}
export function uuid(value: unknown): string {
  return typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/u.test(value)
    ? value : invalidCommunication();
}
export function timestamp(value: unknown): string {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$/u.test(value)) return invalidCommunication();
  const time = Date.parse(value);
  return Number.isFinite(time) && new Date(time).toISOString() === value ? value : invalidCommunication();
}
export function bool(value: unknown): boolean { return typeof value === "boolean" ? value : invalidCommunication(); }
export function nullable<T>(value: unknown, parser: (input: unknown) => T): T | null { return value === null ? null : parser(value); }
export function version(value: unknown): 1 { return value === 1 ? 1 : invalidCommunication(); }
const EDGE_SPACE = /^[\u0009-\u000d\u0020\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff]+|[\u0009-\u000d\u0020\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff]+$/gu;
export function normalizeCommunicationText(value: unknown, field: "title" | "body", max: number): string {
  if (typeof value !== "string" || !isWellFormedUnicode(value)) return invalidCommunication(field);
  const normalized = value.replace(/\r\n?/gu, "\n").replace(EDGE_SPACE, "");
  const controls = field === "title" ? /[\u0000-\u001f\u007f-\u009f\u2028\u2029]/u : /[\u0000-\u0008\u000b-\u001f\u007f-\u009f]/u;
  const length = [...normalized].length;
  return length >= 1 && length <= max && !controls.test(normalized) ? normalized : invalidCommunication(field);
}
export function canonicalText(value: unknown, field: "title" | "body", max: number): string {
  const normalized = normalizeCommunicationText(value, field, max);
  return value === normalized ? normalized : invalidCommunication(field);
}
function scalarTree(value: unknown): void {
  const pending: unknown[] = [value];
  let count = 0;
  while (pending.length) {
    const item = pending.pop();
    if (++count > 100_000) return invalidCommunication();
    if (typeof item === "string" && !isWellFormedUnicode(item)) return invalidCommunication();
    if (typeof item === "number" && !Number.isFinite(item)) return invalidCommunication();
    if (Array.isArray(item)) { for (const member of item) pending.push(member); }
    else if (item !== null && typeof item === "object") {
      for (const [key, member] of Object.entries(item)) {
        if (!isWellFormedUnicode(key)) return invalidCommunication();
        pending.push(member);
      }
    }
  }
}
export function boundedJson(value: unknown, cap: number): void {
  scalarTree(value);
  try { if (utf8ByteLength(JSON.stringify(value)) <= cap) return; } catch { /* No private values in errors. */ }
  return invalidCommunication();
}
export function decodeCommunicationJson(bytes: Uint8Array, cap = COMMUNICATION_RESPONSE_MAX_BYTES): unknown {
  try {
    const value = decodeSavedPlaceContractJson(bytes, cap);
    scalarTree(value);
    return value;
  } catch { return invalidCommunication(); }
}
/** Pure UTF-8 framing; callers choose their platform's digest implementation. */
export function communicationUtf8(value: string): Uint8Array {
  if (!isWellFormedUnicode(value)) return invalidCommunication();
  const bytes: number[] = [];
  for (const char of value) {
    const n = char.codePointAt(0)!;
    if (n <= 0x7f) bytes.push(n);
    else if (n <= 0x7ff) bytes.push(0xc0 | n >> 6, 0x80 | n & 63);
    else if (n <= 0xffff) bytes.push(0xe0 | n >> 12, 0x80 | n >> 6 & 63, 0x80 | n & 63);
    else bytes.push(0xf0 | n >> 18, 0x80 | n >> 12 & 63, 0x80 | n >> 6 & 63, 0x80 | n & 63);
  }
  return Uint8Array.from(bytes);
}
export function responseRecord(value: unknown, fields: readonly string[]): Record<string, unknown> {
  boundedJson(value, COMMUNICATION_RESPONSE_MAX_BYTES);
  const row = exact(value, ["schemaVersion", ...fields]);
  version(row.schemaVersion);
  return row;
}
export type CommunicationList<T> = Readonly<{ schemaVersion: 1; items: readonly T[]; nextCursor: string | null }>;
export function parseCommunicationList<T>(value: unknown, parser: (input: unknown) => T): CommunicationList<T> {
  const row = responseRecord(value, ["items", "nextCursor"]);
  if (!Array.isArray(row.items) || row.items.length > 50) return invalidCommunication();
  const cursor = row.nextCursor === null ? null : typeof row.nextCursor === "string" && /^[A-Za-z0-9_-]{1,1024}$/u.test(row.nextCursor)
    ? row.nextCursor : invalidCommunication("cursor");
  if (row.items.length === 0 && cursor !== null) return invalidCommunication("cursor");
  return { schemaVersion: 1, items: row.items.map(parser), nextCursor: cursor };
}

export function assertCommunicationOrder<T>(items: readonly T[], id: (item: T) => string, compare: (a: T, b: T) => number): void {
  const seen = new Set<string>();
  items.forEach((item, index) => {
    if (seen.has(id(item)) || (index > 0 && compare(items[index - 1]!, item) > 0)) return invalidCommunication();
    seen.add(id(item));
  });
}
export const descendingText = (a: string, b: string): number => a > b ? -1 : a < b ? 1 : 0;
