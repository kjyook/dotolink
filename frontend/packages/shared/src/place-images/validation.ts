export class PlaceImagesContractViolation extends Error {
  constructor(message: string) { super(message); this.name = "PlaceImagesContractViolation"; }
}
export const fail = (message: string): never => { throw new PlaceImagesContractViolation(message); };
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
export const record = (value: unknown, fields: readonly string[]): Record<string, unknown> => {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return fail("Expected an object");
  const object = value as Record<string, unknown>;
  if (fields.some(key => !Object.hasOwn(object, key)) || Reflect.ownKeys(object).some(key => typeof key !== "string" || !fields.includes(key)))
    return fail("Unexpected object fields");
  return object;
};
export const uuid = (value: unknown): string => {
  const result = text(value);
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(result)) return fail("Expected a canonical UUID");
  return result;
};
export const integer = (value: unknown, min: number, max: number): number => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || Object.is(value, -0) || value < min || value > max)
    return fail("Invalid bounded integer");
  return value;
};
export const list = (value: unknown, min: number, max: number): readonly unknown[] => {
  if (!Array.isArray(value) || value.length < min || value.length > max) return fail("Invalid collection size");
  return Array.from(value);
};
