import { SAVED_PLACE_COURSE_MAX_BYTES } from "./types";
import { fail, text, utf8 } from "./validation";

const fatalUtf8 = (bytes: Uint8Array): string => {
  let output = "";
  for (let i = 0; i < bytes.length;) {
    const first = bytes[i++]!;
    let cp: number, following: number, minimum: number;
    if (first < 0x80) { cp = first; following = 0; minimum = 0; }
    else if (first >= 0xc2 && first <= 0xdf) { cp = first & 31; following = 1; minimum = 0x80; }
    else if (first >= 0xe0 && first <= 0xef) { cp = first & 15; following = 2; minimum = 0x800; }
    else if (first >= 0xf0 && first <= 0xf4) { cp = first & 7; following = 3; minimum = 0x10000; }
    else return fail("Invalid UTF-8");
    for (let n = 0; n < following; n++) {
      const continuation = bytes[i++];
      if (continuation === undefined || continuation < 0x80 || continuation > 0xbf) return fail("Invalid UTF-8");
      cp = cp << 6 | continuation & 63;
    }
    if (cp < minimum || cp > 0x10ffff || cp >= 0xd800 && cp <= 0xdfff) return fail("Invalid UTF-8 scalar");
    output += String.fromCodePoint(cp);
  }
  if (output.startsWith("\ufeff")) return fail("JSON BOM is forbidden");
  return output;
};
// JSON.parse validates syntax; this bounded scan also preserves member/number spelling.
const inspectJson = (input: string): void => {
  const frames: { object: boolean; member: boolean; keys: Set<string> }[] = [];
  for (let i = 0; i < input.length; i++) {
    const character = input[i];
    if (character === '"') {
      const start = i++;
      while (i < input.length) {
        if (input[i] === "\\") i += 2;
        else if (input[i] === '"') break;
        else i++;
      }
      let decoded: unknown;
      try { decoded = JSON.parse(input.slice(start, i + 1)); } catch { return fail("Invalid JSON string"); }
      text(decoded);
      const frame = frames.at(-1);
      if (frame?.object && frame.member) {
        const member = decoded as string;
        if (frame.keys.has(member)) return fail("Duplicate JSON member");
        frame.keys.add(member);
      }
    } else if (character === "{" || character === "[") {
      frames.push({ object: character === "{", member: character === "{", keys: new Set() });
      if (frames.length > 16) return fail("JSON exceeds contract nesting");
    } else if (character === "}" || character === "]") frames.pop();
    else if (character === ":") { const frame = frames.at(-1); if (frame) frame.member = false; }
    else if (character === ",") { const frame = frames.at(-1); if (frame) frame.member = frame.object; }
    else if (character === "-" || character !== undefined && character >= "0" && character <= "9") {
      const start = i;
      while (i + 1 < input.length && /[-+.0-9eE]/.test(input[i + 1]!)) i++;
      const number = input.slice(start, i + 1);
      if (!/^(0|[1-9][0-9]*)$/.test(number) || !Number.isSafeInteger(Number(number))) return fail("JSON number must be a safe unsigned integer");
    }
  }
};
export const decodeSavedPlaceCourseJson = (
  input: Uint8Array | string,
  kind: keyof typeof SAVED_PLACE_COURSE_MAX_BYTES,
): unknown => {
  const cap = SAVED_PLACE_COURSE_MAX_BYTES[kind];
  if (cap === undefined) return fail("Unknown body kind");
  const bytes = typeof input === "string" ? utf8(input) : input;
  if (!(bytes instanceof Uint8Array)) return fail("Expected JSON bytes");
  if (bytes.length > cap) return fail("Body exceeds its byte bound", kind === "request" ? "COURSE_REQUEST_TOO_LARGE" : "COURSE_INTERNAL_ERROR");
  const value = fatalUtf8(bytes);
  inspectJson(value);
  try { return JSON.parse(value) as unknown; } catch { return fail("Invalid JSON document"); }
};
export const encodeSavedPlaceCourseJson = (value: unknown, kind: keyof typeof SAVED_PLACE_COURSE_MAX_BYTES): Uint8Array => {
  const json = JSON.stringify(value);
  if (json === undefined) return fail("Expected a JSON document");
  const bytes = utf8(json);
  decodeSavedPlaceCourseJson(bytes, kind);
  return bytes;
};
