import { MyHomeContractViolation } from "./error";

export const MY_HOME_JSON_MAX_BYTES = 8192;
const fail = (): never => {
  throw new MyHomeContractViolation(
    "Expected one bounded UTF-8 JSON document with unique fields",
  );
};

// No browser/Node globals: the same decoder runs in Native, Web and parity tests.
const utf8 = (bytes: Uint8Array): string => {
  let result = "";
  for (let i = 0; i < bytes.length;) {
    const first = bytes[i]!;
    if (first <= 0x7f) {
      result += String.fromCharCode(first);
      i++;
      continue;
    }
    const length =
      first >= 0xc2 && first <= 0xdf
        ? 2
        : first >= 0xe0 && first <= 0xef
          ? 3
          : first >= 0xf0 && first <= 0xf4
            ? 4
            : fail();
    let code = first & (length === 2 ? 0x1f : length === 3 ? 0x0f : 0x07);
    for (let j = 1; j < length; j++) {
      const next = bytes[i + j];
      if (next === undefined || next < 0x80 || next > 0xbf) return fail();
      code = (code << 6) | (next & 0x3f);
    }
    if (
      code < (length === 2 ? 0x80 : length === 3 ? 0x800 : 0x10000) ||
      code > 0x10ffff ||
      (code >= 0xd800 && code <= 0xdfff)
    )
      return fail();
    result += String.fromCodePoint(code);
    i += length;
  }
  if (result.startsWith("\ufeff")) return fail();
  return result;
};

export const decodeMyHomeJson = (bytes: Uint8Array): unknown => {
  if (bytes.length > MY_HOME_JSON_MAX_BYTES) return fail();
  const text = utf8(bytes);
  let value: unknown;
  try {
    value = JSON.parse(text) as unknown;
  } catch {
    return fail();
  }
  // Scan only after syntax validation. JSON.parse alone would silently keep the last duplicate.
  const frames: { members: Set<string> | null; expectKey: boolean }[] = [];
  for (let i = 0; i < text.length; i++) {
    const character = text[i];
    if (character === '"') {
      const start = i++;
      while (text[i] !== '"') {
        if (text[i] === "\\") i++;
        i++;
      }
      const frame = frames.at(-1);
      if (frame?.expectKey && frame.members !== null) {
        const key = JSON.parse(text.slice(start, i + 1)) as string;
        if (frame.members.has(key)) return fail();
        frame.members.add(key);
      }
    } else if (character === "{" || character === "[") {
      frames.push({
        members: character === "{" ? new Set() : null,
        expectKey: character === "{",
      });
    } else if (character === "}" || character === "]") frames.pop();
    else if (character === ":" || character === ",") {
      const frame = frames.at(-1);
      if (frame !== undefined)
        frame.expectKey = character === "," && frame.members !== null;
    }
  }
  return value;
};
