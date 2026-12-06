import { decodeSavedPlaceContractJson } from "../saved-place-visit/contract";
import { integer, text, time, utf8 } from "../saved-place-course/validation";

export class DayItineraryContractViolation extends Error {
  constructor(message: string) { super(message); this.name = "DayItineraryContractViolation"; }
}
export const fail = (message: string): never => { throw new DayItineraryContractViolation(message); };
export const oneOf = <T extends string>(value: unknown, values: readonly T[]): T => {
  if (typeof value !== "string" || !values.includes(value as T)) return fail("Unexpected itinerary enum");
  return value as T;
};
export const bounded = (value: unknown, maxCharacters: number, maxBytes = maxCharacters * 4, allowEmpty = false): string => {
  const result = text(value);
  if ((!allowEmpty && !result.trim()) || [...result].length > maxCharacters || utf8(result).length > maxBytes || /[\u0000-\u001f\u007f-\u009f]/u.test(result)) return fail("Invalid itinerary text");
  return result;
};
export const clockTime = (value: unknown): string => time(value) ?? fail("Time is required");
export const nullableMinutes = (value: unknown, minimum: number): number | null => value === null ? null : integer(value, minimum, 1440);
export const minuteOfDay = (value: string): number => {
  const parsed = clockTime(value);
  return Number(parsed.slice(0, 2)) * 60 + Number(parsed.slice(3));
};
export const formatMinute = (value: number): string | null => value >= 0 && value < 1440
  ? String(Math.floor(value / 60)).padStart(2, "0") + ":" + String(value % 60).padStart(2, "0") : null;
export const boundJson = (value: unknown, maximum: number): Uint8Array => {
  const json = JSON.stringify(value);
  if (json === undefined) return fail("Expected JSON");
  const bytes = utf8(json);
  if (bytes.length > maximum) return fail("Itinerary body exceeds its byte bound");
  return bytes;
};
export const decodeJson = (input: Uint8Array | string, maximum: number): unknown =>
  decodeSavedPlaceContractJson(typeof input === "string" ? utf8(input) : input, maximum);
