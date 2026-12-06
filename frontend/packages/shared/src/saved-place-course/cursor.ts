import type { SavedPlaceCourseCursor, SavedPlaceScheduleCursor } from "./types";
import { decodeSavedPlaceCourseJson } from "./json";
import { opaqueSavedPlaceCourseCursor } from "./requests";
import { date, fail, integer, literal, record, time, timestamp, utf8, uuid } from "./validation";

const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
const binding = (value: unknown): string => {
  if (typeof value !== "string" || !/^[0-9a-f]{64}$/.test(value)) return fail("Invalid owner binding", "COURSE_CURSOR_INVALID");
  return value;
};
const base64 = (bytes: Uint8Array): string => {
  let buffer = 0, bits = 0, output = "";
  for (const byte of bytes) {
    buffer = buffer << 8 | byte; bits += 8;
    while (bits >= 6) { bits -= 6; output += alphabet[buffer >> bits & 63]; }
  }
  if (bits) output += alphabet[buffer << (6 - bits) & 63];
  return opaqueSavedPlaceCourseCursor(output);
};
const decode = (value: string): Uint8Array => {
  const input = opaqueSavedPlaceCourseCursor(value);
  let buffer = 0, bits = 0;
  const output: number[] = [];
  for (const character of input) {
    buffer = buffer << 6 | alphabet.indexOf(character); bits += 6;
    if (bits >= 8) { bits -= 8; output.push(buffer >> bits & 255); }
  }
  return Uint8Array.from(output);
};
const payload = (value: unknown): SavedPlaceCourseCursor | SavedPlaceScheduleCursor => {
  const kind = record(value, ["v", "kind", "ownerBinding", "limit"], ["updatedAt", "courseId", "plannedForDate", "startTime", "scheduleId"]).kind;
  if (kind === "COURSES") {
    const input = record(value, ["v", "kind", "ownerBinding", "limit", "updatedAt", "courseId"]);
    return { v: literal(input.v, 1), kind, ownerBinding: binding(input.ownerBinding), limit: integer(input.limit, 1, 50), updatedAt: timestamp(input.updatedAt), courseId: uuid(input.courseId) };
  }
  literal(kind, "SCHEDULES");
  const input = record(value, ["v", "kind", "ownerBinding", "limit", "plannedForDate", "startTime", "scheduleId"]);
  return { v: literal(input.v, 1), kind: "SCHEDULES", ownerBinding: binding(input.ownerBinding), limit: integer(input.limit, 1, 50), plannedForDate: date(input.plannedForDate), startTime: time(input.startTime), scheduleId: uuid(input.scheduleId) };
};
export const encodeSavedPlaceCourseCursor = (value: SavedPlaceCourseCursor | SavedPlaceScheduleCursor): string => base64(utf8(JSON.stringify(payload(value))));
export type SavedPlaceCourseCursorContext =
  | { readonly kind: "COURSES"; readonly ownerBinding: string; readonly limit: number }
  | { readonly kind: "SCHEDULES"; readonly ownerBinding: string; readonly limit: number; readonly plannedForDate: string };
export const parseSavedPlaceCourseCursor = (encoded: string, context: SavedPlaceCourseCursorContext): SavedPlaceCourseCursor | SavedPlaceScheduleCursor => {
  try {
    const cursor = payload(decodeSavedPlaceCourseJson(decode(encoded), "request"));
    if (encodeSavedPlaceCourseCursor(cursor) !== encoded || cursor.kind !== context.kind || cursor.ownerBinding !== binding(context.ownerBinding) || cursor.limit !== integer(context.limit, 1, 50)) return fail("Cursor context mismatch");
    if (cursor.kind === "SCHEDULES" && context.kind === "SCHEDULES" && cursor.plannedForDate !== date(context.plannedForDate)) return fail("Cursor date mismatch");
    return cursor;
  } catch { return fail("Invalid course cursor", "COURSE_CURSOR_INVALID"); }
};
