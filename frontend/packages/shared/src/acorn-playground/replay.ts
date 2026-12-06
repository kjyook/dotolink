import { acornTenGeneratorV1, hasValidRectangle, rectangleTotals, type AcornTenRect } from "./generator";
import {
  ACORN_TEN_CLEAR_BONUS, ACORN_TEN_COLUMNS, ACORN_TEN_MAX_MOVES, ACORN_TEN_MIN_MOVE_GAP_MS, ACORN_TEN_ROUND_MS,
  ACORN_TEN_ROWS, ACORN_TEN_TARGET_SUM,
} from "./rules";

/** `[board, c0, r0, c1, r1, t]`: 0-based inclusive cells and ms since the round start. */
export type AcornTenMove = readonly [number, number, number, number, number, number];
export type AcornTenReplay = Readonly<{
  score: number;
  boardsCleared: number;
  boardIndex: number;
  acceptedMoves: number;
  truncatedAt: number | null;
}>;

const isUint = (value: unknown, max: number): value is number =>
  typeof value === "number" && Number.isSafeInteger(value) && value >= 0 && value <= max && !Object.is(value, -0);

/**
 * Server-equivalent scoring. The first invalid move (wrong board, range/order/time violation, empty or
 * non-10 selection) truncates the log; only the valid prefix scores. `maxT` is the server's
 * `min(120000, elapsed + 2000)` bound, defaulting to the full round.
 */
export const replayAcornTen = (seedHex: string, moves: readonly AcornTenMove[], maxT = ACORN_TEN_ROUND_MS): AcornTenReplay => {
  let boardIndex = 0;
  let cells = [...acornTenGeneratorV1(seedHex, 0).cells];
  let score = 0;
  let boardsCleared = 0;
  let previousT = -1;
  const limit = Math.min(moves.length, ACORN_TEN_MAX_MOVES);
  for (let index = 0; index < limit; index += 1) {
    const move = moves[index]!;
    if (!Array.isArray(move) || move.length !== 6) return result(index);
    const [b, c0, r0, c1, r1, t] = move;
    if (!isUint(b, 0xffff_ffff) || b !== boardIndex
        || !isUint(c0, ACORN_TEN_COLUMNS - 1) || !isUint(c1, ACORN_TEN_COLUMNS - 1) || c0 > c1
        || !isUint(r0, ACORN_TEN_ROWS - 1) || !isUint(r1, ACORN_TEN_ROWS - 1) || r0 > r1
        || !isUint(t, ACORN_TEN_ROUND_MS) || t > maxT
        || (previousT >= 0 && t - previousT < ACORN_TEN_MIN_MOVE_GAP_MS))
      return result(index);
    const rect: AcornTenRect = { c0, r0, c1, r1 };
    const totals = rectangleTotals(cells, rect);
    if (totals.acorns === 0 || totals.sum !== ACORN_TEN_TARGET_SUM) return result(index);
    for (let r = r0; r <= r1; r += 1) for (let c = c0; c <= c1; c += 1) cells[r * ACORN_TEN_COLUMNS + c] = 0;
    score += totals.acorns;
    previousT = t;
    if (cells.every(value => value === 0)) {
      score += ACORN_TEN_CLEAR_BONUS;
      boardsCleared += 1;
      boardIndex += 1;
      cells = [...acornTenGeneratorV1(seedHex, boardIndex).cells];
    } else if (!hasValidRectangle(cells)) {
      boardIndex += 1;
      cells = [...acornTenGeneratorV1(seedHex, boardIndex).cells];
    }
  }
  return result(moves.length > ACORN_TEN_MAX_MOVES ? ACORN_TEN_MAX_MOVES : null);

  function result(truncatedAt: number | null): AcornTenReplay {
    return Object.freeze({ score, boardsCleared, boardIndex, acceptedMoves: truncatedAt ?? moves.length, truncatedAt });
  }
};

/** Client-side session that mirrors replay one move at a time for the live board. */
export class AcornTenSession {
  private boardIndexValue = 0;
  private cellsValue: number[];
  private scoreValue = 0;
  private boardsClearedValue = 0;
  private previousT = -1;
  private readonly movesValue: AcornTenMove[] = [];
  constructor(private readonly seedHex: string) {
    this.cellsValue = [...acornTenGeneratorV1(seedHex, 0).cells];
  }
  get boardIndex() { return this.boardIndexValue; }
  get cells(): readonly number[] { return this.cellsValue; }
  get score() { return this.scoreValue; }
  get boardsCleared() { return this.boardsClearedValue; }
  get moves(): readonly AcornTenMove[] { return this.movesValue; }
  /** Returns the outcome of a selection; non-10 selections change nothing and are not recorded. */
  apply(rect: AcornTenRect, t: number): { kind: "IGNORED" } | { kind: "POPPED"; acorns: number; boardChanged: "CLEARED" | "STUCK" | null } {
    if (this.movesValue.length >= ACORN_TEN_MAX_MOVES || !isUint(t, ACORN_TEN_ROUND_MS)
        || (this.previousT >= 0 && t - this.previousT < ACORN_TEN_MIN_MOVE_GAP_MS)) return { kind: "IGNORED" };
    const totals = rectangleTotals(this.cellsValue, rect);
    if (totals.acorns === 0 || totals.sum !== ACORN_TEN_TARGET_SUM) return { kind: "IGNORED" };
    this.movesValue.push([this.boardIndexValue, rect.c0, rect.r0, rect.c1, rect.r1, t]);
    for (let r = rect.r0; r <= rect.r1; r += 1)
      for (let c = rect.c0; c <= rect.c1; c += 1) this.cellsValue[r * ACORN_TEN_COLUMNS + c] = 0;
    this.scoreValue += totals.acorns;
    this.previousT = t;
    let boardChanged: "CLEARED" | "STUCK" | null = null;
    if (this.cellsValue.every(value => value === 0)) {
      this.scoreValue += ACORN_TEN_CLEAR_BONUS;
      this.boardsClearedValue += 1;
      boardChanged = "CLEARED";
    } else if (!hasValidRectangle(this.cellsValue)) boardChanged = "STUCK";
    if (boardChanged !== null) {
      this.boardIndexValue += 1;
      this.cellsValue = [...acornTenGeneratorV1(this.seedHex, this.boardIndexValue).cells];
    }
    return { kind: "POPPED", acorns: totals.acorns, boardChanged };
  }
}
