import { ExtractionJobContractViolation } from "./types";

const fail = (message: string): never => {
  throw new ExtractionJobContractViolation("$", message);
};

function decodeUtf8Fatal(bytes: Uint8Array, label: string): string {
  let text = "";
  let index = 0;
  const continuation = (offset: number): number => {
    const byte = bytes[index + offset];
    if (byte === undefined || byte < 0x80 || byte > 0xbf) {
      return fail(`${label} is not valid UTF-8`);
    }
    return byte;
  };
  while (index < bytes.length) {
    const first = bytes[index];
    if (first === undefined) return fail(`${label} is not valid UTF-8`);
    if (first <= 0x7f) {
      text += String.fromCharCode(first);
      index += 1;
    } else if (first >= 0xc2 && first <= 0xdf) {
      const second = continuation(1);
      text += String.fromCodePoint(((first & 0x1f) << 6) | (second & 0x3f));
      index += 2;
    } else if (first >= 0xe0 && first <= 0xef) {
      const second = continuation(1);
      const third = continuation(2);
      if (
        (first === 0xe0 && second < 0xa0) ||
        (first === 0xed && second > 0x9f)
      ) {
        return fail(`${label} is not valid UTF-8`);
      }
      text += String.fromCodePoint(
        ((first & 0x0f) << 12) | ((second & 0x3f) << 6) | (third & 0x3f),
      );
      index += 3;
    } else if (first >= 0xf0 && first <= 0xf4) {
      const second = continuation(1);
      const third = continuation(2);
      const fourth = continuation(3);
      if (
        (first === 0xf0 && second < 0x90) ||
        (first === 0xf4 && second > 0x8f)
      ) {
        return fail(`${label} is not valid UTF-8`);
      }
      text += String.fromCodePoint(
        ((first & 0x07) << 18) |
          ((second & 0x3f) << 12) |
          ((third & 0x3f) << 6) |
          (fourth & 0x3f),
      );
      index += 4;
    } else {
      return fail(`${label} is not valid UTF-8`);
    }
  }
  return text;
}

function readJsonString(
  text: string,
  open: number,
): { readonly value: string; readonly next: number } {
  let value = "";
  let index = open + 1;
  while (index < text.length) {
    const char = text[index];
    if (char === '"') return { value, next: index + 1 };
    if (char !== "\\") {
      value += char;
      index += 1;
      continue;
    }
    const escape = text[index + 1];
    if (escape === "u") {
      value += String.fromCharCode(
        Number.parseInt(text.slice(index + 2, index + 6), 16),
      );
      index += 6;
      continue;
    }
    const simple: Record<string, string> = {
      '"': '"',
      "\\": "\\",
      "/": "/",
      b: "\b",
      f: "\f",
      n: "\n",
      r: "\r",
      t: "\t",
    };
    value += simple[escape ?? ""] ?? escape ?? "";
    index += 2;
  }
  return { value, next: index };
}

export function requireUniqueJsonMembers(text: string, label: string): void {
  interface Frame {
    readonly isObject: boolean;
    readonly members: Set<string>;
    expectMember: boolean;
  }
  const stack: Frame[] = [];
  let index = 0;
  while (index < text.length) {
    const char = text[index];
    if (char === '"') {
      const parsed = readJsonString(text, index);
      const frame = stack[stack.length - 1];
      if (frame?.isObject === true && frame.expectMember) {
        if (frame.members.has(parsed.value))
          fail(`${label} contains a duplicate member name`);
        frame.members.add(parsed.value);
      }
      index = parsed.next;
      continue;
    }
    if (char === "{" || char === "[") {
      stack.push({
        isObject: char === "{",
        members: new Set(),
        expectMember: char === "{",
      });
    } else if (char === "}" || char === "]") {
      stack.pop();
    } else if (char === ":") {
      const frame = stack[stack.length - 1];
      if (frame !== undefined) frame.expectMember = false;
    } else if (char === ",") {
      const frame = stack[stack.length - 1];
      if (frame !== undefined) frame.expectMember = frame.isObject;
    }
    index += 1;
  }
}

/** Decode a bounded extraction response without lossy UTF-8 or duplicate JSON members. */
export function decodeExtractionJson(
  bytes: Uint8Array,
  maximumBytes: number,
  label = "Extraction JSON body",
): unknown {
  if (
    !Number.isSafeInteger(maximumBytes) ||
    maximumBytes < 1 ||
    bytes.length > maximumBytes
  ) {
    return fail(`${label} exceeds its byte limit`);
  }
  const text = decodeUtf8Fatal(bytes, label);
  let decoded: unknown;
  try {
    decoded = JSON.parse(text);
  } catch {
    return fail(`${label} is not well-formed JSON`);
  }
  requireUniqueJsonMembers(text, label);
  return decoded;
}
