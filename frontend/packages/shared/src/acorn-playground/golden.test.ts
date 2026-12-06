import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { buildGolden, serializeGolden } from "./golden";
import { replayAcornTen, type AcornTenMove } from "./replay";

const sharedFixture = new URL("./fixtures/acorn-ten-golden-v1.json", import.meta.url);
const backendFixture = new URL("../../../../../backend/src/test/resources/myhome/playground/acorn-ten-golden-v1.json", import.meta.url);
const clearFixture = new URL("./fixtures/acorn-ten-clear-v1.json", import.meta.url);
const backendClear = new URL("../../../../../backend/src/test/resources/myhome/playground/acorn-ten-clear-v1.json", import.meta.url);

describe("acorn-ten-gen-v1 golden vectors", () => {
  it("matches the frozen Shared fixture byte for byte", () => {
    const actual = serializeGolden(buildGolden());
    expect(JSON.parse(actual)).toEqual(JSON.parse(JSON.stringify(buildGolden())));
    // Regenerating the fixture is a deliberate generator-version change: write `actual` by hand.
    expect(readFileSync(sharedFixture, { encoding: "utf8" })).toBe(actual);
  });
  it("is byte-identical to the Backend copy", () => {
    expect(readFileSync(backendFixture, { encoding: "utf8" })).toBe(readFileSync(sharedFixture, { encoding: "utf8" }));
  });
  it("replays a full board clear (+10) and stuck-board transitions identically to the Backend", () => {
    const clear = JSON.parse(readFileSync(clearFixture, { encoding: "utf8" })) as {
      seed: string; maxT: number; moves: AcornTenMove[]; result: { score: number; boardsCleared: number; boardIndex: number; truncatedAt: number | null };
    };
    const result = replayAcornTen(clear.seed, clear.moves, clear.maxT);
    expect({ score: result.score, boardsCleared: result.boardsCleared, boardIndex: result.boardIndex, truncatedAt: result.truncatedAt }).toEqual(clear.result);
    expect(result.boardsCleared).toBe(1);
    expect(readFileSync(backendClear, { encoding: "utf8" })).toBe(readFileSync(clearFixture, { encoding: "utf8" }));
  });
});
