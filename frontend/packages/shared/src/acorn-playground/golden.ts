import { acornTenGeneratorV1, rectangleTotals, type AcornTenRect } from "./generator";
import { replayAcornTen, AcornTenSession, type AcornTenMove } from "./replay";
import { ACORN_TEN_COLUMNS, ACORN_TEN_ROWS, ACORN_TEN_TARGET_SUM } from "./rules";

/** Deterministic golden-vector builder shared by the fixture test; Java reads the frozen JSON copy. */
export const GOLDEN_SEEDS = Object.freeze([
  "00000000000000000000000000000001",
  "0123456789abcdef0011223344556677",
  "a1b2c3d4e5f60718293a4b5c6d7e8f90",
  "9e3779b97f4a7c15f39cc0605cedc834",
  "deadbeefcafebabe8899aabbccddeeff",
]);

const firstValid = (cells: readonly number[]): AcornTenRect | null => {
  for (let r0 = 0; r0 < ACORN_TEN_ROWS; r0 += 1)
    for (let c0 = 0; c0 < ACORN_TEN_COLUMNS; c0 += 1)
      for (let r1 = r0; r1 < ACORN_TEN_ROWS; r1 += 1)
        for (let c1 = c0; c1 < ACORN_TEN_COLUMNS; c1 += 1) {
          const totals = rectangleTotals(cells, { c0, r0, c1, r1 });
          if (totals.acorns > 0 && totals.sum === ACORN_TEN_TARGET_SUM) return { c0, r0, c1, r1 };
        }
  return null;
};

/** Greedy deterministic play: always pops the first valid rectangle, 150 ms apart. */
export const greedyMoves = (seed: string, count: number): AcornTenMove[] => {
  const session = new AcornTenSession(seed);
  for (let index = 0; index < count; index += 1) {
    const rect = firstValid(session.cells);
    if (rect === null) break;
    session.apply(rect, index * 150);
  }
  return [...session.moves];
};

/** One JSON document with one board or replay case per line, compact enough to review. */
export const serializeGolden = (golden: ReturnType<typeof buildGolden>): string =>
  `{"generatorVersion":${JSON.stringify(golden.generatorVersion)},\n"boards":[\n${golden.boards.map(b => JSON.stringify(b)).join(",\n")}\n],\n"replays":[\n${golden.replays.map(c => JSON.stringify(c)).join(",\n")}\n]}\n`;

export const buildGolden = () => ({
  generatorVersion: "acorn-ten-gen-v1",
  boards: GOLDEN_SEEDS.flatMap(seed => [0, 1, 2, 4_294_967_295].map(boardIndex => {
    const board = acornTenGeneratorV1(seed, boardIndex);
    return { seed, boardIndex, attempt: board.attempt, validRectangles: board.validRectangles, cells: board.cells.join("") };
  })),
  replays: GOLDEN_SEEDS.flatMap(seed => {
    const moves = greedyMoves(seed, 120);
    const cases: { name: string; seed: string; maxT: number; moves: AcornTenMove[] }[] = [
      { name: "greedy-full", seed, maxT: 120_000, moves },
      { name: "time-bound", seed, maxT: 3_000, moves },
      { name: "wrong-board", seed, maxT: 120_000, moves: [...moves.slice(0, 3), [9, 0, 0, 0, 0, 600], ...moves.slice(3)] },
      { name: "too-fast", seed, maxT: 120_000, moves: moves.slice(0, 5).map((m, i) => [m[0], m[1], m[2], m[3], m[4], i * 50] as AcornTenMove) },
      { name: "not-ten", seed, maxT: 120_000, moves: [[0, 0, 0, 0, 0, 0], ...moves] },
    ];
    return cases.map(item => ({ ...item, result: { ...replayAcornTen(item.seed, item.moves, item.maxT) } }));
  }),
});
