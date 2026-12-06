import {
  ACORN_TEN_CELLS, ACORN_TEN_COLUMNS, ACORN_TEN_MAX_ATTEMPTS, ACORN_TEN_MIN_VALID_RECTANGLES, ACORN_TEN_ROWS,
  ACORN_TEN_TARGET_SUM,
} from "./rules";

/** A board is 54 row-major cells (r=0..8, c=0..5); 0 marks an emptied cell, 1..9 an acorn. */
export type AcornTenBoard = readonly number[];
export type AcornTenRect = Readonly<{ c0: number; r0: number; c1: number; r1: number }>;
export type GeneratedBoard = Readonly<{ cells: AcornTenBoard; validRectangles: number; attempt: number }>;

const SEED_PATTERN = /^[0-9a-f]{32}$/;
const REJECTION_LIMIT = 4_294_967_292; // floor(2^32 / 9) * 9

export class AcornTenSeedError extends Error {}

const seedWords = (seedHex: string): [number, number, number, number] => {
  if (!SEED_PATTERN.test(seedHex)) throw new AcornTenSeedError("seed must be 32 lowercase hex characters");
  const word = (index: number) => Number.parseInt(seedHex.slice(index * 8, index * 8 + 8), 16) >>> 0;
  return [word(0), word(1), word(2), word(3)];
};

/** splitmix32 step: returns the advanced state and one output. */
const splitmix32 = (state: number): [number, number] => {
  const next = (state + 0x9e3779b9) >>> 0;
  let z = next;
  z = Math.imul(z ^ (z >>> 16), 0x21f0aaad) >>> 0;
  z = Math.imul(z ^ (z >>> 15), 0x735a2d97) >>> 0;
  return [next, (z ^ (z >>> 15)) >>> 0];
};

const rotl = (value: number, shift: number) => ((value << shift) | (value >>> (32 - shift))) >>> 0;

class Xoshiro128StarStar {
  private s: [number, number, number, number];
  constructor(seed: number) {
    let state = seed >>> 0;
    const out: number[] = [];
    for (let i = 0; i < 4; i += 1) {
      const [next, value] = splitmix32(state);
      state = next;
      out.push(value);
    }
    this.s = [out[0]!, out[1]!, out[2]!, out[3]!];
    if (this.s.every(value => value === 0)) this.s[0] = 1;
  }
  next(): number {
    const s = this.s;
    const result = Math.imul(rotl(Math.imul(s[1], 5) >>> 0, 7), 9) >>> 0;
    const t = (s[1] << 9) >>> 0;
    s[2] = (s[2] ^ s[0]) >>> 0;
    s[3] = (s[3] ^ s[1]) >>> 0;
    s[1] = (s[1] ^ s[2]) >>> 0;
    s[0] = (s[0] ^ s[3]) >>> 0;
    s[2] = (s[2] ^ t) >>> 0;
    s[3] = rotl(s[3], 11);
    return result;
  }
}

const boardState = (words: readonly number[], boardIndex: number, attempt: number): number =>
  (words[0]! ^ words[1]! ^ words[2]! ^ words[3]! ^ Math.imul(boardIndex >>> 0, 0x9e3779b9) ^ Math.imul(attempt >>> 0, 0x85ebca6b)) >>> 0;

const fill = (words: readonly number[], boardIndex: number, attempt: number): number[] => {
  const random = new Xoshiro128StarStar(boardState(words, boardIndex, attempt));
  const cells: number[] = [];
  while (cells.length < ACORN_TEN_CELLS) {
    const value = random.next();
    if (value >= REJECTION_LIMIT) continue;
    cells.push(1 + (value % 9));
  }
  return cells;
};

/** 2D prefix sums of value and non-empty count, (rows+1) x (columns+1). */
const prefix = (cells: AcornTenBoard) => {
  const width = ACORN_TEN_COLUMNS + 1;
  const sum = new Array<number>((ACORN_TEN_ROWS + 1) * width).fill(0);
  const filled = new Array<number>((ACORN_TEN_ROWS + 1) * width).fill(0);
  for (let r = 0; r < ACORN_TEN_ROWS; r += 1) {
    for (let c = 0; c < ACORN_TEN_COLUMNS; c += 1) {
      const value = cells[r * ACORN_TEN_COLUMNS + c]!;
      const at = (r + 1) * width + c + 1;
      sum[at] = value + sum[r * width + c + 1]! + sum[(r + 1) * width + c]! - sum[r * width + c]!;
      filled[at] = (value > 0 ? 1 : 0) + filled[r * width + c + 1]! + filled[(r + 1) * width + c]! - filled[r * width + c]!;
    }
  }
  const query = (table: number[], rect: AcornTenRect) =>
    table[(rect.r1 + 1) * width + rect.c1 + 1]! - table[rect.r0 * width + rect.c1 + 1]!
    - table[(rect.r1 + 1) * width + rect.c0]! + table[rect.r0 * width + rect.c0]!;
  return { sum: (rect: AcornTenRect) => query(sum, rect), filled: (rect: AcornTenRect) => query(filled, rect) };
};

const forEachRectangle = (visit: (rect: AcornTenRect) => boolean | void): void => {
  for (let r0 = 0; r0 < ACORN_TEN_ROWS; r0 += 1)
    for (let r1 = r0; r1 < ACORN_TEN_ROWS; r1 += 1)
      for (let c0 = 0; c0 < ACORN_TEN_COLUMNS; c0 += 1)
        for (let c1 = c0; c1 < ACORN_TEN_COLUMNS; c1 += 1)
          if (visit({ c0, r0, c1, r1}) === true) return;
};

/** Distinct axis-aligned rectangles with at least one acorn whose acorns sum to exactly 10. */
export const countValidRectangles = (cells: AcornTenBoard): number => {
  const sums = prefix(cells);
  let count = 0;
  forEachRectangle(rect => {
    if (sums.filled(rect) > 0 && sums.sum(rect) === ACORN_TEN_TARGET_SUM) count += 1;
  });
  return count;
};

export const hasValidRectangle = (cells: AcornTenBoard): boolean => {
  const sums = prefix(cells);
  let found = false;
  forEachRectangle(rect => {
    found = sums.filled(rect) > 0 && sums.sum(rect) === ACORN_TEN_TARGET_SUM;
    return found;
  });
  return found;
};

/** Sum and acorn count inside a rectangle. */
export const rectangleTotals = (cells: AcornTenBoard, rect: AcornTenRect): { sum: number; acorns: number } => {
  let sum = 0;
  let acorns = 0;
  for (let r = rect.r0; r <= rect.r1; r += 1)
    for (let c = rect.c0; c <= rect.c1; c += 1) {
      const value = cells[r * ACORN_TEN_COLUMNS + c]!;
      sum += value;
      if (value > 0) acorns += 1;
    }
  return { sum, acorns };
};

/** Deterministic `acorn-ten-gen-v1` board for a server-issued seed. */
export const acornTenGeneratorV1 = (seedHex: string, boardIndex: number): GeneratedBoard => {
  if (!Number.isSafeInteger(boardIndex) || boardIndex < 0 || boardIndex > 0xffff_ffff)
    throw new AcornTenSeedError("boardIndex must be a uint32");
  const words = seedWords(seedHex);
  let best: GeneratedBoard | null = null;
  for (let attempt = 0; attempt < ACORN_TEN_MAX_ATTEMPTS; attempt += 1) {
    const cells = fill(words, boardIndex, attempt);
    const validRectangles = countValidRectangles(cells);
    const candidate: GeneratedBoard = Object.freeze({ cells: Object.freeze(cells), validRectangles, attempt });
    if (validRectangles >= ACORN_TEN_MIN_VALID_RECTANGLES) return candidate;
    if (best === null || validRectangles > best.validRectangles) best = candidate;
  }
  return best!;
};
