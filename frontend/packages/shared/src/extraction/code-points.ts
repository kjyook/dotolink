/**
 * Pure Unicode helpers fixing the evidence offset semantics: 0-based code point
 * indexes over the bounded caption, half-open `[start, end)`, lowest occurrence
 * for repeated quotes. UTF-16 code units and bytes are never offset units.
 */

export function isWellFormedUnicode(value: string): boolean {
  for (let index = 0; index < value.length; ) {
    const unit = value.charCodeAt(index);
    if (unit >= 0xd800 && unit <= 0xdbff) {
      const next = index + 1 < value.length ? value.charCodeAt(index + 1) : 0;
      if (next < 0xdc00 || next > 0xdfff) {
        return false;
      }
      index += 2;
      continue;
    }
    if (unit >= 0xdc00 && unit <= 0xdfff) {
      return false;
    }
    index += 1;
  }
  return true;
}

export function codePointLength(value: string): number {
  let length = 0;
  for (const _ of value) {
    length += 1;
  }
  return length;
}

export function utf8ByteLength(value: string): number {
  let bytes = 0;
  for (const character of value) {
    const codePoint = character.codePointAt(0);
    if (codePoint === undefined) {
      continue;
    }
    if (codePoint < 0x80) {
      bytes += 1;
    } else if (codePoint < 0x800) {
      bytes += 2;
    } else if (codePoint < 0x10000) {
      bytes += 3;
    } else {
      bytes += 4;
    }
  }
  return bytes;
}

/** Substring covering code points `[startCodePoint, endCodePoint)`; null when out of range. */
export function codePointSlice(
  value: string,
  startCodePoint: number,
  endCodePoint: number,
): string | null {
  if (
    !Number.isInteger(startCodePoint) ||
    !Number.isInteger(endCodePoint) ||
    startCodePoint < 0 ||
    endCodePoint < startCodePoint
  ) {
    return null;
  }
  let sliced = "";
  let position = 0;
  for (const character of value) {
    if (position >= endCodePoint) {
      break;
    }
    if (position >= startCodePoint) {
      sliced += character;
    }
    position += 1;
  }
  return position >= endCodePoint ? sliced : null;
}

/** Lowest code-point index where `quote` occurs in `caption`; null when absent or empty. */
export function lowestOccurrenceStart(caption: string, quote: string): number | null {
  if (quote.length === 0) {
    return null;
  }
  const utf16Index = caption.indexOf(quote);
  if (utf16Index < 0) {
    return null;
  }
  return codePointLength(caption.slice(0, utf16Index));
}
