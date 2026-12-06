import { describe, expect, it } from "vitest";
import {
  AcornTenSession, PlaygroundContractViolation, acornTenGeneratorV1, cellsCoveredBySelection, countValidRectangles,
  hasValidRectangle, readOddEvenRoundResult, readPlaygroundError, readPlaygroundState, readRanking, readTenFinishResult,
  readTenStartResult, replayAcornTen, leagueDemotions, leaguePromotions, SCRATCH_PRIZE_TABLE,
} from "./index";

const layout = { originX: 10, originY: 20, cellWidth: 40, cellHeight: 40 };
const state = () => ({
  schemaVersion: "acorn-playground.v2", serverTime: "2026-11-17T01:02:03.456Z", kstDate: "2026-11-17", rulesVersion: "playground-v2",
  balance: 120, earnedToday: 4,
  tickets: { available: 1, unrevealed: [{ ticketId: "11111111-1111-4111-8111-111111111111", source: "SAVE", prize: 5, openedAt: "2026-11-17T01:00:00Z" }] },
  ten: { playsUsed: 1, limit: 3, bestToday: 42, activePlay: null },
  oddEven: { status: "OPEN", closedReason: null, netToday: -5, lossLimit: 60, lossStreak: 1,
    openChain: { chainId: "22222222-2222-4222-8222-222222222222", round: 1, chainAmount: 10, choiceExpiresAt: "2026-11-17T01:04:00Z",
      doubleUpAllowed: false, blockedReason: "DOUBLE_UP_LIMIT" } },
  league: { tier: "LEAF", weekKey: "2026-11-16", points: 120, rank: 3, groupSize: 18, state: "ACTIVE", celebration: null },
  profile: { displayName: "졸린 다람쥐 #0412", rankingVisible: true },
});

describe("selection coverage", () => {
  it("selects only cells covered at least half and returns their bounding box", () => {
    expect(cellsCoveredBySelection({ x0: 10, y0: 20, x1: 50, y1: 60 }, layout)).toEqual({ c0: 0, r0: 0, c1: 0, r1: 0 });
    // Under half covered, but the drag starts and ends inside cell (0,0): the anchor cells count.
    expect(cellsCoveredBySelection({ x0: 10, y0: 20, x1: 29, y1: 60 }, layout)).toEqual({ c0: 0, r0: 0, c1: 0, r1: 0 });
    // Center to center: (0,0) and (1,1) are each a quarter covered, yet both anchors are selected.
    expect(cellsCoveredBySelection({ x0: 30, y0: 40, x1: 70, y1: 80 }, layout)).toEqual({ c0: 0, r0: 0, c1: 1, r1: 1 });
    // Anchors outside the grid add nothing; a sliver with both ends outside stays empty.
    expect(cellsCoveredBySelection({ x0: 0, y0: 0, x1: 9, y1: 19 }, layout)).toBeNull();
    expect(cellsCoveredBySelection({ x0: 10, y0: 20, x1: 30, y1: 60 }, layout)).toEqual({ c0: 0, r0: 0, c1: 0, r1: 0 });
    expect(cellsCoveredBySelection({ x0: 115, y0: 135, x1: 29, y1: 21 }, layout)).toEqual({ c0: 0, r0: 0, c1: 2, r1: 2 });
    expect(cellsCoveredBySelection({ x0: -500, y0: -500, x1: 900, y1: 900 }, layout)).toEqual({ c0: 0, r0: 0, c1: 5, r1: 8 });
    expect(cellsCoveredBySelection({ x0: 0, y0: 0, x1: 1, y1: Number.NaN }, layout)).toBeNull();
  });
  it("keeps grid-line endpoints on the inner cell with fractional cell sizes", () => {
    const cell = 350 / 6;
    const fractional = { originX: 10, originY: 20, cellWidth: cell, cellHeight: cell };
    // (10 + cell - 10) / cell is 1.0000000000000002 in floating point; the end point still belongs to cell 0.
    expect(cellsCoveredBySelection({ x0: 10 + cell / 2, y0: 20 + cell / 2, x1: 10 + cell, y1: 20 + cell }, fractional))
      .toEqual({ c0: 0, r0: 0, c1: 0, r1: 0 });
    expect(cellsCoveredBySelection({ x0: 10 + cell * 3, y0: 20 + cell * 2, x1: 10 + cell * 1.5, y1: 20 + cell * 0.5 }, fractional))
      .toEqual({ c0: 1, r0: 0, c1: 2, r1: 1 });
  });
});

describe("acorn-ten-gen-v1", () => {
  it("is deterministic, 1..9 valued and rejects malformed seeds", () => {
    const board = acornTenGeneratorV1("9e3779b97f4a7c15f39cc0605cedc834", 3);
    expect(board).toEqual(acornTenGeneratorV1("9e3779b97f4a7c15f39cc0605cedc834", 3));
    expect(board.cells).toHaveLength(54);
    expect(board.cells.every(value => value >= 1 && value <= 9)).toBe(true);
    expect(board.validRectangles).toBe(countValidRectangles(board.cells));
    expect(() => acornTenGeneratorV1("ABCDEF00000000000000000000000000", 0)).toThrow();
    expect(() => acornTenGeneratorV1("00", 0)).toThrow();
    expect(hasValidRectangle(new Array(54).fill(0))).toBe(false);
  });
  it("replays a live session exactly and truncates at the first invalid move", () => {
    const seed = "deadbeefcafebabe8899aabbccddeeff";
    const session = new AcornTenSession(seed);
    let t = 0;
    for (let guard = 0; guard < 60; guard += 1) {
      let applied = false;
      for (let r0 = 0; r0 < 9 && !applied; r0 += 1) for (let c0 = 0; c0 < 6 && !applied; c0 += 1)
        for (let r1 = r0; r1 < 9 && !applied; r1 += 1) for (let c1 = c0; c1 < 6 && !applied; c1 += 1)
          applied = session.apply({ c0, r0, c1, r1 }, t).kind === "POPPED";
      t += 120;
    }
    const full = replayAcornTen(seed, session.moves);
    expect(full).toMatchObject({ score: session.score, boardIndex: session.boardIndex, truncatedAt: null });
    const late = replayAcornTen(seed, session.moves, session.moves[4]![5] - 1);
    expect(late.truncatedAt).toBe(4);
    expect(session.apply({ c0: 0, r0: 0, c1: 0, r1: 0 }, t + 1000).kind).toBe("IGNORED");
  });
});

describe("rules", () => {
  it("moves promotions and demotions in proportion to scoring members", () => {
    expect([30, 29, 10, 4, 0].map(leaguePromotions)).toEqual([7, 6, 2, 0, 0]);
    expect([30, 29, 10, 6, 0].map(leagueDemotions)).toEqual([5, 4, 1, 1, 0]);
    const expectation = SCRATCH_PRIZE_TABLE.reduce((sum, band, index) =>
      sum + (band.upTo - (index === 0 ? 0 : SCRATCH_PRIZE_TABLE[index - 1]!.upTo)) * band.prize, 0) / 1000;
    expect(expectation).toBe(5.1);
  });
});

describe("strict readers", () => {
  it("reads the hub state and rejects unknown or inconsistent fields", () => {
    expect(readPlaygroundState(state()).league?.tier).toBe("LEAF");
    expect(readPlaygroundState({ ...state(), league: null }).league).toBeNull();
    expect(() => readPlaygroundState({ ...state(), extra: true })).toThrow(PlaygroundContractViolation);
    const blocked = state();
    blocked.oddEven.openChain.doubleUpAllowed = true;
    expect(() => readPlaygroundState(blocked)).toThrow(PlaygroundContractViolation);
    const closed = state();
    (closed.oddEven as { status: string }).status = "CLOSED";
    expect(() => readPlaygroundState(closed)).toThrow(PlaygroundContractViolation);
    expect(() => readPlaygroundState({ ...state(), profile: { displayName: "x".repeat(25), rankingVisible: true } })).toThrow();
  });
  it("reads game results", () => {
    expect(readTenStartResult({ playId: "33333333-3333-4333-8333-333333333333", seed: "0".repeat(32), generatorVersion: "acorn-ten-gen-v1",
      startedAt: "2026-11-17T01:00:00Z", endsAt: "2026-11-17T01:02:00Z", finishDeadline: "2026-11-17T01:12:00Z" }).seed).toBe("0".repeat(32));
    const finish = { playId: "33333333-3333-4333-8333-333333333333", score: 600, boardsCleared: 3, truncatedAt: null, reward: 40,
      rewardBlocked: null, dailyBest: 600, balance: 170, earnedToday: 44 };
    expect(readTenFinishResult(finish)).toMatchObject({ reward: 40, earnedToday: 44 });
    // v1 fields are unknown in v2 and fail closed.
    expect(() => readTenFinishResult({ ...finish, cappedFrom: null })).toThrow(PlaygroundContractViolation);
    expect(() => readTenFinishResult({ ...finish, cap: { used: 30, limit: 30 } })).toThrow(PlaygroundContractViolation);
    const round = { chainId: "22222222-2222-4222-8222-222222222222", round: 1, outcome: "WIN", revealedCount: 3, credited: 10, chainAmount: 10,
      choiceExpiresAt: "2026-11-17T01:04:00Z", doubleUpAllowed: true, blockedReason: null, balance: 125, netToday: 5, closedReason: null };
    expect(readOddEvenRoundResult(round).doubleUpAllowed).toBe(true);
    // No profit cap: a day far above the old 30 is valid, and a spent chain reports DOUBLE_UP_LIMIT.
    expect(readOddEvenRoundResult({ ...round, round: 4, credited: 80, chainAmount: 80, netToday: 300, doubleUpAllowed: false,
      blockedReason: "DOUBLE_UP_LIMIT" }).blockedReason).toBe("DOUBLE_UP_LIMIT");
    expect(() => readOddEvenRoundResult({ ...round, doubleUpAllowed: false, blockedReason: "DAILY_CAP_REACHED" })).toThrow(PlaygroundContractViolation);
    expect(() => readOddEvenRoundResult({ ...round, outcome: "LOSE" })).toThrow(PlaygroundContractViolation);
  });
  it("reads rankings with one own row and board-specific periods", () => {
    const ranking = { board: "TEN_WEEK", periodKey: "2026-11-16", rows: [{ rank: 1, displayName: "익명 다람쥐", avatar: null, value: 300, anonymous: true, isMe: false }],
      me: { rank: null, value: null, hidden: false } };
    expect(readRanking(ranking).rows).toHaveLength(1);
    expect(() => readRanking({ ...ranking, periodKey: null })).toThrow(PlaygroundContractViolation);
    expect(() => readRanking({ ...ranking, periodKey: "2026-11-17" })).toThrow(PlaygroundContractViolation);
  });
  it("reads the closed error union and inherited auth problems", () => {
    expect(readPlaygroundError(409, { code: "DOUBLE_UP_UNAVAILABLE", retryable: false, blockedReason: "ODD_EVEN_CLOSED" }))
      .toEqual({ kind: "playground", code: "DOUBLE_UP_UNAVAILABLE", retryable: false, blockedReason: "ODD_EVEN_CLOSED" });
    expect(readPlaygroundError(409, { code: "ACTIVITY_SYNC_PENDING", retryable: true }).retryable).toBe(true);
    expect(readPlaygroundError(503, { code: "PLAYGROUND_UNAVAILABLE", retryable: true }).code).toBe("PLAYGROUND_UNAVAILABLE");
    expect(readPlaygroundError(401, { type: "https://pinpop.example/problems/auth", title: "Authentication request failed", status: 401,
      code: "AUTH_ACCESS_EXPIRED", retryable: true })).toMatchObject({ kind: "auth", code: "AUTH_ACCESS_EXPIRED" });
    expect(() => readPlaygroundError(409, { code: "DOUBLE_UP_UNAVAILABLE", retryable: false })).toThrow(PlaygroundContractViolation);
    expect(() => readPlaygroundError(400, { code: "NO_TICKET", retryable: false })).toThrow(PlaygroundContractViolation);
    expect(() => readPlaygroundError(409, { code: "UNKNOWN", retryable: false })).toThrow(PlaygroundContractViolation);
    expect(() => readPlaygroundError(409, { code: "DAILY_CAP_REACHED", retryable: false })).toThrow(PlaygroundContractViolation);
    expect(readPlaygroundError(409, { code: "DOUBLE_UP_UNAVAILABLE", retryable: false, blockedReason: "DOUBLE_UP_LIMIT" }))
      .toMatchObject({ code: "DOUBLE_UP_UNAVAILABLE", blockedReason: "DOUBLE_UP_LIMIT" });
  });
});
