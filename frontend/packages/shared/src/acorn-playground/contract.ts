import { LEAGUE_TIERS, PLAYGROUND_RULES_VERSION, PLAYGROUND_SCHEMA_VERSION, ACORN_TEN_GENERATOR_VERSION, type LeagueTier } from "./rules";

/** Strict readers for `/api/v1/me/home/playground`. Unknown fields, enums and out-of-range values fail closed. */
export class PlaygroundContractViolation extends Error {}

const fail = (message: string): never => { throw new PlaygroundContractViolation(message); };
const object = (value: unknown, keys: readonly string[]): Record<string, unknown> => {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return fail("Expected an object");
  if (Object.keys(value).length !== keys.length || !keys.every(key => Object.hasOwn(value, key))) return fail("Missing or unknown fields");
  return value as Record<string, unknown>;
};
const int = (value: unknown, min: number, max: number): number => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < min || value > max || Object.is(value, -0))
    return fail("Expected a bounded integer");
  return value;
};
const nullable = <T>(value: unknown, read: (value: unknown) => T): T | null => (value === null ? null : read(value));
const bool = (value: unknown): boolean => (typeof value === "boolean" ? value : fail("Expected a boolean"));
const member = <T extends string>(value: unknown, choices: readonly T[]): T =>
  typeof value === "string" && choices.includes(value as T) ? (value as T) : fail("Unknown enum value");
const uuid = (value: unknown): string =>
  typeof value === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value) ? value : fail("Expected a UUID");
const utc = (value: unknown): string => {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value)) return fail("Expected a UTC timestamp");
  if (!Number.isFinite(new Date(value).getTime())) return fail("Invalid UTC timestamp");
  return value;
};
const day = (value: unknown): string => {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return fail("Expected a KST date");
  if (new Date(`${value}T00:00:00Z`).toISOString().slice(0, 10) !== value) return fail("Invalid KST date");
  return value;
};
const monday = (value: unknown): string => {
  const date = day(value);
  return new Date(`${date}T00:00:00Z`).getUTCDay() === 1 ? date : fail("Expected a Monday week key");
};
const text = (value: unknown, max: number): string =>
  typeof value === "string" && value.length >= 1 && [...value].length <= max ? value : fail("Expected bounded text");

const BALANCE_MAX = 2_147_483_647;
const SCORE_MAX = 100_000;
const asciiId = (value: unknown): string =>
  typeof value === "string" && /^[\x21-\x7e]{1,64}$/.test(value) ? value : fail("Expected an ASCII identifier");

export const SCRATCH_SOURCES = Object.freeze(["DAILY", "SAVE", "VISIT"] as const);
export const SCRATCH_PRIZES = Object.freeze([0, 5, 10, 30, 100] as const);
export const ODD_EVEN_GUESSES = Object.freeze(["ODD", "EVEN"] as const);
export const ODD_EVEN_CLOSED_REASONS = Object.freeze(["LOSS_STREAK", "LOSS_LIMIT"] as const);
export const DOUBLE_UP_BLOCKED_REASONS = Object.freeze([
  "ODD_EVEN_CLOSED", "INSUFFICIENT_BALANCE", "BALANCE_LIMIT", "DAILY_LOSS_LIMIT", "DOUBLE_UP_LIMIT", "CHAIN_EXPIRED",
] as const);
export const LEAGUE_OUTCOMES = Object.freeze(["PROMOTED", "STAYED", "DEMOTED"] as const);
export const LEAGUE_CREDIT_STATUSES = Object.freeze(["PAID", "BALANCE_LIMIT", "INACTIVE"] as const);
export const RANKING_BOARDS = Object.freeze(["LEAGUE", "TEN_WEEK", "TEN_LAST_WEEK", "TEN_ALL_TIME", "RICH_WEEK", "RICH_TOTAL"] as const);

export type ScratchSource = (typeof SCRATCH_SOURCES)[number];
export type ScratchPrize = (typeof SCRATCH_PRIZES)[number];
export type OddEvenGuess = (typeof ODD_EVEN_GUESSES)[number];
export type OddEvenClosedReason = (typeof ODD_EVEN_CLOSED_REASONS)[number];
export type DoubleUpBlockedReason = (typeof DOUBLE_UP_BLOCKED_REASONS)[number];
export type RankingBoard = (typeof RANKING_BOARDS)[number];

export type ActivePlay = Readonly<{ playId: string; startedAt: string; endsAt: string; finishDeadline: string }>;
export type OpenChain = Readonly<{
  chainId: string; round: number; chainAmount: number; choiceExpiresAt: string; doubleUpAllowed: boolean;
  blockedReason: DoubleUpBlockedReason | null;
}>;
export type LeagueCelebration = Readonly<{
  weekKey: string; previousTier: LeagueTier; newTier: LeagueTier; outcome: (typeof LEAGUE_OUTCOMES)[number];
  rank: number; reward: number; creditStatus: (typeof LEAGUE_CREDIT_STATUSES)[number];
}>;
export type PlaygroundLeague = Readonly<{
  tier: LeagueTier; weekKey: string; points: number; rank: number | null; groupSize: number; state: "ACTIVE" | "SETTLING";
  celebration: LeagueCelebration | null;
}>;
export type PlaygroundState = Readonly<{
  schemaVersion: typeof PLAYGROUND_SCHEMA_VERSION; serverTime: string; kstDate: string; rulesVersion: typeof PLAYGROUND_RULES_VERSION;
  /** Informational: today's ten rewards plus positive odd-even net; never an admission limit. */
  balance: number; earnedToday: number;
  tickets: Readonly<{ available: number; unrevealed: readonly Readonly<{ ticketId: string; source: ScratchSource; prize: ScratchPrize; openedAt: string }>[] }>;
  ten: Readonly<{ playsUsed: number; limit: 3; bestToday: number | null; activePlay: ActivePlay | null }>;
  oddEven: Readonly<{
    status: "OPEN" | "CLOSED"; closedReason: OddEvenClosedReason | null; netToday: number; lossLimit: 60; lossStreak: number;
    openChain: OpenChain | null;
  }>;
  league: PlaygroundLeague | null;
  profile: Readonly<{ displayName: string; rankingVisible: boolean }>;
}>;

export const readActivePlay = (value: unknown): ActivePlay => {
  const r = object(value, ["playId", "startedAt", "endsAt", "finishDeadline"]);
  return Object.freeze({ playId: uuid(r["playId"]), startedAt: utc(r["startedAt"]), endsAt: utc(r["endsAt"]), finishDeadline: utc(r["finishDeadline"]) });
};
const readOpenChain = (value: unknown): OpenChain => {
  const r = object(value, ["chainId", "round", "chainAmount", "choiceExpiresAt", "doubleUpAllowed", "blockedReason"]);
  const doubleUpAllowed = bool(r["doubleUpAllowed"]);
  const blockedReason = nullable(r["blockedReason"], v => member(v, DOUBLE_UP_BLOCKED_REASONS));
  if (doubleUpAllowed === (blockedReason !== null)) return fail("doubleUpAllowed and blockedReason disagree");
  return Object.freeze({ chainId: uuid(r["chainId"]), round: int(r["round"], 1, 4), chainAmount: int(r["chainAmount"], 10, 320),
    choiceExpiresAt: utc(r["choiceExpiresAt"]), doubleUpAllowed, blockedReason });
};
const readCelebration = (value: unknown): LeagueCelebration => {
  const r = object(value, ["weekKey", "previousTier", "newTier", "outcome", "rank", "reward", "creditStatus"]);
  return Object.freeze({ weekKey: monday(r["weekKey"]), previousTier: member(r["previousTier"], LEAGUE_TIERS),
    newTier: member(r["newTier"], LEAGUE_TIERS), outcome: member(r["outcome"], LEAGUE_OUTCOMES), rank: int(r["rank"], 1, 30),
    reward: int(r["reward"], 1, 130), creditStatus: member(r["creditStatus"], LEAGUE_CREDIT_STATUSES) });
};
const readLeague = (value: unknown): PlaygroundLeague => {
  const r = object(value, ["tier", "weekKey", "points", "rank", "groupSize", "state", "celebration"]);
  return Object.freeze({ tier: member(r["tier"], LEAGUE_TIERS), weekKey: monday(r["weekKey"]), points: int(r["points"], 0, 7 * (SCORE_MAX + 60)),
    rank: nullable(r["rank"], v => int(v, 1, 30)), groupSize: int(r["groupSize"], 0, 30), state: member(r["state"], ["ACTIVE", "SETTLING"] as const),
    celebration: nullable(r["celebration"], readCelebration) });
};

export const readPlaygroundState = (value: unknown): PlaygroundState => {
  const r = object(value, ["schemaVersion", "serverTime", "kstDate", "rulesVersion", "balance", "earnedToday", "tickets", "ten", "oddEven", "league", "profile"]);
  if (r["schemaVersion"] !== PLAYGROUND_SCHEMA_VERSION || r["rulesVersion"] !== PLAYGROUND_RULES_VERSION) return fail("Unsupported playground version");
  const tickets = object(r["tickets"], ["available", "unrevealed"]);
  if (!Array.isArray(tickets["unrevealed"]) || tickets["unrevealed"].length > 3) return fail("Expected at most three unrevealed tickets");
  const ten = object(r["ten"], ["playsUsed", "limit", "bestToday", "activePlay"]);
  if (ten["limit"] !== 3) return fail("Unexpected ten limit");
  const oddEven = object(r["oddEven"], ["status", "closedReason", "netToday", "lossLimit", "lossStreak", "openChain"]);
  if (oddEven["lossLimit"] !== 60) return fail("Unexpected loss limit");
  const status = member(oddEven["status"], ["OPEN", "CLOSED"] as const);
  const closedReason = nullable(oddEven["closedReason"], v => member(v, ODD_EVEN_CLOSED_REASONS));
  if ((status === "CLOSED") !== (closedReason !== null)) return fail("Closed status and reason disagree");
  const profile = object(r["profile"], ["displayName", "rankingVisible"]);
  return Object.freeze({
    schemaVersion: PLAYGROUND_SCHEMA_VERSION, serverTime: utc(r["serverTime"]), kstDate: day(r["kstDate"]), rulesVersion: PLAYGROUND_RULES_VERSION,
    balance: int(r["balance"], 0, BALANCE_MAX), earnedToday: int(r["earnedToday"], 0, BALANCE_MAX),
    tickets: Object.freeze({ available: int(tickets["available"], 0, 3), unrevealed: Object.freeze(tickets["unrevealed"].map(item => {
      const t = object(item, ["ticketId", "source", "prize", "openedAt"]);
      return Object.freeze({ ticketId: uuid(t["ticketId"]), source: member(t["source"], SCRATCH_SOURCES),
        prize: int(t["prize"], 0, 100) as ScratchPrize, openedAt: utc(t["openedAt"]) });
    }).map(t => (SCRATCH_PRIZES.includes(t.prize) ? t : fail("Unknown prize")))) }),
    ten: Object.freeze({ playsUsed: int(ten["playsUsed"], 0, 3), limit: 3, bestToday: nullable(ten["bestToday"], v => int(v, 0, SCORE_MAX)),
      activePlay: nullable(ten["activePlay"], readActivePlay) }),
    oddEven: Object.freeze({ status, closedReason, netToday: int(oddEven["netToday"], -60, BALANCE_MAX), lossLimit: 60,
      lossStreak: int(oddEven["lossStreak"], 0, 3), openChain: nullable(oddEven["openChain"], readOpenChain) }),
    league: nullable(r["league"], readLeague),
    profile: Object.freeze({ displayName: text(profile["displayName"], 24), rankingVisible: bool(profile["rankingVisible"]) }),
  });
};

export type ScratchOpenResult = Readonly<{ ticketId: string; source: ScratchSource; prize: ScratchPrize; balance: number }>;
export const readScratchOpenResult = (value: unknown): ScratchOpenResult => {
  const r = object(value, ["ticketId", "source", "prize", "balance"]);
  const prize = int(r["prize"], 0, 100) as ScratchPrize;
  if (!SCRATCH_PRIZES.includes(prize)) return fail("Unknown prize");
  return Object.freeze({ ticketId: uuid(r["ticketId"]), source: member(r["source"], SCRATCH_SOURCES), prize,
    balance: int(r["balance"], 0, BALANCE_MAX) });
};

export type TenStartResult = Readonly<ActivePlay & { seed: string; generatorVersion: typeof ACORN_TEN_GENERATOR_VERSION }>;
export const readTenStartResult = (value: unknown): TenStartResult => {
  const r = object(value, ["playId", "seed", "generatorVersion", "startedAt", "endsAt", "finishDeadline"]);
  if (r["generatorVersion"] !== ACORN_TEN_GENERATOR_VERSION) return fail("Unsupported generator");
  if (typeof r["seed"] !== "string" || !/^[0-9a-f]{32}$/.test(r["seed"])) return fail("Expected a 16-byte hex seed");
  return Object.freeze({ playId: uuid(r["playId"]), seed: r["seed"], generatorVersion: ACORN_TEN_GENERATOR_VERSION,
    startedAt: utc(r["startedAt"]), endsAt: utc(r["endsAt"]), finishDeadline: utc(r["finishDeadline"]) });
};

export type TenFinishResult = Readonly<{
  playId: string; score: number; boardsCleared: number; truncatedAt: number | null; reward: number;
  rewardBlocked: "BALANCE_LIMIT" | null; dailyBest: number; balance: number; earnedToday: number;
}>;
export const readTenFinishResult = (value: unknown): TenFinishResult => {
  const r = object(value, ["playId", "score", "boardsCleared", "truncatedAt", "reward", "rewardBlocked", "dailyBest", "balance", "earnedToday"]);
  return Object.freeze({ playId: uuid(r["playId"]), score: int(r["score"], 0, SCORE_MAX), boardsCleared: int(r["boardsCleared"], 0, 1000),
    truncatedAt: nullable(r["truncatedAt"], v => int(v, 0, 800)), reward: int(r["reward"], 0, Math.floor(SCORE_MAX / 15)),
    rewardBlocked: nullable(r["rewardBlocked"], v => member(v, ["BALANCE_LIMIT"] as const)),
    dailyBest: int(r["dailyBest"], 0, SCORE_MAX), balance: int(r["balance"], 0, BALANCE_MAX),
    earnedToday: int(r["earnedToday"], 0, BALANCE_MAX) });
};

export type OddEvenRoundResult = Readonly<{
  chainId: string; round: number; outcome: "WIN" | "LOSE"; revealedCount: number; credited: number; chainAmount: number;
  choiceExpiresAt: string | null; doubleUpAllowed: boolean; blockedReason: DoubleUpBlockedReason | null; balance: number;
  netToday: number; closedReason: OddEvenClosedReason | null;
}>;
export const readOddEvenRoundResult = (value: unknown): OddEvenRoundResult => {
  const r = object(value, ["chainId", "round", "outcome", "revealedCount", "credited", "chainAmount", "choiceExpiresAt",
    "doubleUpAllowed", "blockedReason", "balance", "netToday", "closedReason"]);
  const outcome = member(r["outcome"], ["WIN", "LOSE"] as const);
  const doubleUpAllowed = bool(r["doubleUpAllowed"]);
  const blockedReason = nullable(r["blockedReason"], v => member(v, DOUBLE_UP_BLOCKED_REASONS));
  const choiceExpiresAt = nullable(r["choiceExpiresAt"], utc);
  if ((outcome === "WIN") !== (choiceExpiresAt !== null)) return fail("Only a win opens a choice window");
  if (doubleUpAllowed && (outcome !== "WIN" || blockedReason !== null)) return fail("Inconsistent double-up state");
  if (outcome === "WIN" && !doubleUpAllowed && blockedReason === null) return fail("Blocked double-up needs a reason");
  return Object.freeze({ chainId: uuid(r["chainId"]), round: int(r["round"], 1, 4), outcome, revealedCount: int(r["revealedCount"], 1, 10),
    credited: int(r["credited"], 0, 320), chainAmount: int(r["chainAmount"], 0, 320), choiceExpiresAt, doubleUpAllowed, blockedReason,
    balance: int(r["balance"], 0, BALANCE_MAX), netToday: int(r["netToday"], -60, BALANCE_MAX),
    closedReason: nullable(r["closedReason"], v => member(v, ODD_EVEN_CLOSED_REASONS)) });
};

export type OddEvenCollectResult = Readonly<{ chainId: string; status: "COLLECTED" | "EXPIRED"; balance: number }>;
export const readOddEvenCollectResult = (value: unknown): OddEvenCollectResult => {
  const r = object(value, ["chainId", "status", "balance"]);
  return Object.freeze({ chainId: uuid(r["chainId"]), status: member(r["status"], ["COLLECTED", "EXPIRED"] as const), balance: int(r["balance"], 0, BALANCE_MAX) });
};

export type RankingRow = Readonly<{
  rank: number; displayName: string; avatar: Readonly<{ bodyId: string; outfitId: string | null }> | null; value: number;
  anonymous: boolean; isMe: boolean;
}>;
export type Ranking = Readonly<{
  board: RankingBoard; periodKey: string | null; rows: readonly RankingRow[];
  me: Readonly<{ rank: number | null; value: number | null; hidden: boolean }>;
}>;
export const readRanking = (value: unknown): Ranking => {
  const r = object(value, ["board", "periodKey", "rows", "me"]);
  const board = member(r["board"], RANKING_BOARDS);
  const periodKey = nullable(r["periodKey"], monday);
  if ((board === "TEN_ALL_TIME" || board === "RICH_TOTAL") !== (periodKey === null)) return fail("Period key does not match board");
  if (!Array.isArray(r["rows"]) || r["rows"].length > (board === "LEAGUE" ? 30 : 50)) return fail("Too many ranking rows");
  const rows = r["rows"].map(item => {
    const row = object(item, ["rank", "displayName", "avatar", "value", "anonymous", "isMe"]);
    const avatar = nullable(row["avatar"], v => {
      const a = object(v, ["bodyId", "outfitId"]);
      return Object.freeze({ bodyId: asciiId(a["bodyId"]), outfitId: nullable(a["outfitId"], asciiId) });
    });
    return Object.freeze({ rank: int(row["rank"], 1, BALANCE_MAX), displayName: text(row["displayName"], 24), avatar,
      value: int(row["value"], 0, Number.MAX_SAFE_INTEGER), anonymous: bool(row["anonymous"]), isMe: bool(row["isMe"]) });
  });
  if (rows.filter(row => row.isMe).length > 1) return fail("More than one own row");
  const me = object(r["me"], ["rank", "value", "hidden"]);
  return Object.freeze({ board, periodKey, rows: Object.freeze(rows), me: Object.freeze({
    rank: nullable(me["rank"], v => int(v, 1, BALANCE_MAX)), value: nullable(me["value"], v => int(v, 0, Number.MAX_SAFE_INTEGER)),
    hidden: bool(me["hidden"]) }) });
};

export const readPlaygroundSettings = (value: unknown): Readonly<{ rankingVisible: boolean }> =>
  Object.freeze({ rankingVisible: bool(object(value, ["rankingVisible"])["rankingVisible"]) });

export const PLAYGROUND_ERROR_POLICY = Object.freeze({
  INVALID_REQUEST: { status: 400, retryable: false },
  TICKET_NOT_FOUND: { status: 404, retryable: false },
  PLAY_NOT_FOUND: { status: 404, retryable: false },
  CHAIN_NOT_FOUND: { status: 404, retryable: false },
  CELEBRATION_NOT_FOUND: { status: 404, retryable: false },
  NO_TICKET: { status: 409, retryable: false },
  DAILY_PLAY_LIMIT: { status: 409, retryable: false },
  PLAY_IN_PROGRESS: { status: 409, retryable: false },
  PLAY_ALREADY_FINALIZED: { status: 409, retryable: false },
  PLAY_EXPIRED: { status: 409, retryable: false },
  INSUFFICIENT_BALANCE: { status: 409, retryable: false },
  DAILY_LOSS_LIMIT: { status: 409, retryable: false },
  ODD_EVEN_CLOSED: { status: 409, retryable: false },
  DOUBLE_UP_UNAVAILABLE: { status: 409, retryable: false },
  CHAIN_EXPIRED: { status: 409, retryable: false },
  BALANCE_LIMIT: { status: 409, retryable: false },
  IDEMPOTENCY_KEY_REUSED: { status: 409, retryable: false },
  ACTIVITY_SYNC_PENDING: { status: 409, retryable: true },
  REQUEST_TOO_LARGE: { status: 413, retryable: false },
  PLAYGROUND_UNAVAILABLE: { status: 503, retryable: true },
} as const);
Object.values(PLAYGROUND_ERROR_POLICY).forEach(Object.freeze);
export type PlaygroundErrorCode = keyof typeof PLAYGROUND_ERROR_POLICY;
export type PlaygroundError =
  | Readonly<{ kind: "playground"; code: "DOUBLE_UP_UNAVAILABLE"; retryable: false; blockedReason: DoubleUpBlockedReason }>
  | Readonly<{ kind: "playground"; code: "PLAY_IN_PROGRESS"; retryable: false; activePlay: ActivePlay }>
  | Readonly<{ kind: "playground"; code: "PLAY_ALREADY_FINALIZED"; retryable: false;
      play: Readonly<{ playId: string; status: "FINISHED" | "EXPIRED"; score: number; reward: number; dailyBest: number }> }>
  | Readonly<{ kind: "playground"; code: Exclude<PlaygroundErrorCode, "DOUBLE_UP_UNAVAILABLE" | "PLAY_IN_PROGRESS" | "PLAY_ALREADY_FINALIZED">; retryable: boolean }>
  /** Inherited `/api/v1/me/home/` auth problems (401/403/409/503) and retryable 5xx. */
  | Readonly<{ kind: "auth"; code: string; status: number; retryable: boolean }>;

export const readPlaygroundError = (status: number, value: unknown): PlaygroundError => {
  if (value !== null && typeof value === "object" && (value as { type?: unknown }).type === "https://pinpop.example/problems/auth") {
    const r = object(value, ["type", "title", "status", "code", "retryable"]);
    if (r["status"] !== status || typeof r["code"] !== "string" || !/^AUTH_[A-Z_]{1,60}$/.test(r["code"])) return fail("Malformed auth problem");
    return Object.freeze({ kind: "auth", code: r["code"], status, retryable: bool(r["retryable"]) });
  }
  if (value === null || typeof value !== "object" || !Object.hasOwn(value, "code")) return fail("Expected a playground error");
  const code = member((value as { code: unknown }).code, Object.keys(PLAYGROUND_ERROR_POLICY) as PlaygroundErrorCode[]);
  const policy = PLAYGROUND_ERROR_POLICY[code];
  const extra = code === "DOUBLE_UP_UNAVAILABLE" ? ["blockedReason"] : code === "PLAY_IN_PROGRESS" ? ["activePlay"] : code === "PLAY_ALREADY_FINALIZED" ? ["play"] : [];
  const r = object(value, ["code", "retryable", ...extra]);
  if (status !== policy.status || r["retryable"] !== policy.retryable) return fail("Mismatched error status/retry policy");
  if (code === "DOUBLE_UP_UNAVAILABLE")
    return Object.freeze({ kind: "playground", code, retryable: false, blockedReason: member(r["blockedReason"], DOUBLE_UP_BLOCKED_REASONS) });
  if (code === "PLAY_IN_PROGRESS") return Object.freeze({ kind: "playground", code, retryable: false, activePlay: readActivePlay(r["activePlay"]) });
  if (code === "PLAY_ALREADY_FINALIZED") {
    const p = object(r["play"], ["playId", "status", "score", "reward", "dailyBest"]);
    return Object.freeze({ kind: "playground", code, retryable: false, play: Object.freeze({ playId: uuid(p["playId"]),
      status: member(p["status"], ["FINISHED", "EXPIRED"] as const), score: int(p["score"], 0, SCORE_MAX), reward: int(p["reward"], 0, Math.floor(SCORE_MAX / 15)),
      dailyBest: int(p["dailyBest"], 0, SCORE_MAX) }) });
  }
  return Object.freeze({ kind: "playground", code, retryable: policy.retryable });
};

