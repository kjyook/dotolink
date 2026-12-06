// Frozen v3 monetary contract; never project its home into live state.
import { MyHomeContractViolation } from "../../my-home-customization/historical-v3";
import { MY_HOME_BALANCE_MAX, MY_HOME_ECONOMY_VERSION } from "./policy";

export const fail = (message: string): never => { throw new MyHomeContractViolation(message); };
export const exact = (value: unknown, keys: readonly string[]): Record<string, unknown> => {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return fail("Expected an object");
  if (Object.keys(value).length !== keys.length || !keys.every(key => Object.hasOwn(value, key)))
    return fail("Missing or unknown fields");
  return value as Record<string, unknown>;
};
export const integer = (value: unknown, max = MY_HOME_BALANCE_MAX): number => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < 0 || value > max || Object.is(value, -0))
    return fail("Expected a bounded nonnegative integer");
  return value;
};
export const member = <T extends string>(value: unknown, choices: readonly T[]): T => {
  if (typeof value !== "string" || !choices.includes(value as T)) return fail("Unknown enum value");
  return value as T;
};
export const asciiId = (value: unknown): string => {
  if (typeof value !== "string" || !/^[\x21-\x7e]{1,64}$/.test(value)) return fail("Expected a bounded ASCII identifier");
  return value;
};
export const economyVersion = (value: unknown): typeof MY_HOME_ECONOMY_VERSION => {
  if (value !== MY_HOME_ECONOMY_VERSION) return fail("Unsupported my-home economy version");
  return value;
};
export const utc = (value: unknown): string => {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value))
    return fail("Expected a UTC timestamp");
  const date = new Date(value);
  if (!Number.isFinite(date.getTime()) || date.toISOString().slice(0,19) !== value.slice(0,19))
    return fail("Invalid UTC timestamp");
  return value;
};
export const dayStart = (value: unknown): string => {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return fail("Expected a Monday period key");
  const date = new Date(`${value}T00:00:00Z`);
  if (!Number.isFinite(date.getTime()) || date.toISOString().slice(0,10) !== value)
    return fail("Invalid Monday period key");
  return value;
};

export const weekStart = (value: unknown): string => {
  const period = dayStart(value);
  if (new Date(`${period}T00:00:00Z`).getUTCDay() !== 1) return fail("Invalid Monday period key");
  return period;
};
