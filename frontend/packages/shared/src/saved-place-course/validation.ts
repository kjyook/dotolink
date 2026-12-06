import type { SavedPlaceCourseProblemCode } from "./types";

export class SavedPlaceCourseContractViolation extends Error {
  constructor(message: string, readonly code: SavedPlaceCourseProblemCode = "COURSE_REQUEST_INVALID") {
    super(message); this.name = "SavedPlaceCourseContractViolation";
  }
}
export const fail = (message: string, code?: SavedPlaceCourseProblemCode): never => {
  throw new SavedPlaceCourseContractViolation(message, code);
};
export const record = (value: unknown, required: readonly string[], optional: readonly string[] = []): Record<string, unknown> => {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return fail("Expected an object");
  const object = value as Record<string, unknown>;
  if (required.some(key => !Object.hasOwn(object, key)) || Reflect.ownKeys(object).some(key => typeof key !== "string" || ![...required, ...optional].includes(key))) return fail("Unexpected object fields");
  return object;
};
export const text = (value: unknown): string => {
  if (typeof value !== "string") return fail("Expected a string");
  for (const character of value) {
    const cp = character.codePointAt(0)!;
    if (cp >= 0xd800 && cp <= 0xdfff) return fail("Invalid Unicode scalar");
  }
  return value;
};
export const utf8 = (value: string): Uint8Array => {
  const bytes: number[] = [];
  for (const character of text(value)) {
    const cp = character.codePointAt(0)!;
    if (cp < 0x80) bytes.push(cp);
    else if (cp < 0x800) bytes.push(0xc0 | cp >> 6, 0x80 | cp & 63);
    else if (cp < 0x10000) bytes.push(0xe0 | cp >> 12, 0x80 | cp >> 6 & 63, 0x80 | cp & 63);
    else bytes.push(0xf0 | cp >> 18, 0x80 | cp >> 12 & 63, 0x80 | cp >> 6 & 63, 0x80 | cp & 63);
  }
  return Uint8Array.from(bytes);
};
export const uuid = (value: unknown): string => {
  const candidate = text(value);
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(candidate)) return fail("Expected a canonical UUID");
  return candidate;
};
export const key = (value: unknown): string => {
  const candidate = uuid(value);
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(candidate)) return fail("Expected a UUIDv4 request key");
  return candidate;
};
export const integer = (value: unknown, minimum = 0, maximum = Number.MAX_SAFE_INTEGER): number => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || Object.is(value, -0) || value < minimum || value > maximum) return fail("Expected an in-range safe integer");
  return value;
};
export const decimal = (value: unknown, minimum = 0, maximum = Number.MAX_SAFE_INTEGER): number => {
  const candidate = text(value);
  if (!/^(0|[1-9][0-9]*)$/.test(candidate)) return fail("Expected a canonical decimal");
  return integer(Number(candidate), minimum, maximum);
};
export const literal = <T extends string | number | boolean | null>(value: unknown, expected: T): T => {
  if (value !== expected) return fail("Unexpected contract literal");
  return expected;
};
export const boolean = (value: unknown): boolean => {
  if (typeof value !== "boolean") return fail("Expected a boolean");
  return value;
};
export const date = (value: unknown): string => {
  const candidate = text(value);
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(candidate);
  if (!match) return fail("Expected YYYY-MM-DD");
  const y = Number(match[1]), m = Number(match[2]), d = Number(match[3]);
  const leap = y % 4 === 0 && (y % 100 !== 0 || y % 400 === 0);
  const days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
  if (y < 1 || m < 1 || m > 12 || d < 1 || d > (days[m - 1] ?? 0)) return fail("Invalid finite calendar date");
  return candidate;
};
export const time = (value: unknown): string | null => {
  if (value === null) return null;
  const candidate = text(value);
  if (!/^([01][0-9]|2[0-3]):[0-5][0-9]$/.test(candidate)) return fail("Expected HH:mm or null");
  return candidate;
};
export const timestamp = (value: unknown): string => {
  const candidate = text(value);
  const match = /^(\d{4}-\d{2}-\d{2})T([01][0-9]|2[0-3]):([0-5][0-9]):([0-5][0-9])\.\d{6}Z$/.exec(candidate);
  if (!match) return fail("Expected a microsecond UTC timestamp");
  date(match[1]);
  return candidate;
};
export const audit = (created: unknown, updated: unknown) => {
  const createdAt = timestamp(created), updatedAt = timestamp(updated);
  if (updatedAt < createdAt) return fail("Audit time moved backwards");
  return { createdAt, updatedAt };
};
export const name = (value: unknown): string => {
  const candidate = text(value).trim();
  if ([...candidate].length < 1 || [...candidate].length > 80 || utf8(candidate).length > 320 || /[\u0000-\u001f\u007f]/.test(candidate)) return fail("Invalid course name");
  return candidate;
};
export const boundedText = (value: unknown, maximum: number): string => {
  const candidate = text(value);
  if (utf8(candidate).length < 1 || utf8(candidate).length > maximum) return fail("Text exceeds its UTF-8 bound");
  return candidate;
};
export const nullableText = (value: unknown, maximum: number): string | null => value === null ? null : boundedText(value, maximum);
export const list = (value: unknown, minimum: number, maximum: number): readonly unknown[] => {
  if (!Array.isArray(value) || value.length < minimum || value.length > maximum) return fail("Invalid collection size");
  return Array.from(value);
};
export const unique = (ids: readonly string[]): void => {
  if (new Set(ids).size !== ids.length) fail("Duplicate resource identity");
};
export const weekDates = (value: unknown): readonly string[] => {
  const weekStart = date(value);
  const start = new Date(weekStart + "T00:00:00.000Z");
  if (start.getUTCDay() !== 1) return fail("Week must start on Monday");
  return Array.from({ length: 7 }, (_, index) => {
    const day = new Date(start.valueOf() + index * 86400000).toISOString().slice(0, 10);
    return date(day);
  });
};
