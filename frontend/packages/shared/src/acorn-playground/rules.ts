/** Server-authoritative `playground-v2` rule constants mirrored for display and replay. There is no daily earning cap. */
export const PLAYGROUND_SCHEMA_VERSION = "acorn-playground.v2";
export const PLAYGROUND_RULES_VERSION = "playground-v2";
export const ACORN_TEN_GENERATOR_VERSION = "acorn-ten-gen-v1";

export const ACORN_TEN_COLUMNS = 6;
export const ACORN_TEN_ROWS = 9;
export const ACORN_TEN_CELLS = ACORN_TEN_COLUMNS * ACORN_TEN_ROWS;
export const ACORN_TEN_TARGET_SUM = 10;
export const ACORN_TEN_ROUND_MS = 120_000;
export const ACORN_TEN_FINISH_GRACE_MS = 600_000;
export const ACORN_TEN_CLOCK_SKEW_MS = 2_000;
export const ACORN_TEN_MIN_MOVE_GAP_MS = 100;
export const ACORN_TEN_MAX_MOVES = 800;
export const ACORN_TEN_CLEAR_BONUS = 10;
export const ACORN_TEN_MIN_VALID_RECTANGLES = 12;
export const ACORN_TEN_MAX_ATTEMPTS = 32;
export const ACORN_TEN_POINTS_PER_ACORN = 15;
export const ACORN_TEN_DAILY_PLAYS = 3;
export const ACORN_TEN_SELECTION_COVERAGE = 0.5;

export const ODD_EVEN_LOSS_LIMIT = 60;
export const ODD_EVEN_LOSS_STREAK = 3;
export const ODD_EVEN_MAX_DOUBLE_UPS = 3;
export const ODD_EVEN_WIN_PER_HUNDRED = 49;
export const ODD_EVEN_STAKES = Object.freeze([5, 10, 20] as const);
export const ODD_EVEN_CHOICE_WINDOW_MS = 120_000;
export const SCRATCH_TICKETS_PER_DAY = 3;

/** Draw `u` in [0,1000): each band maps to a prize. Expected value 5.1. */
export const SCRATCH_PRIZE_TABLE = Object.freeze([
  Object.freeze({ upTo: 450, prize: 0 }),
  Object.freeze({ upTo: 800, prize: 5 }),
  Object.freeze({ upTo: 950, prize: 10 }),
  Object.freeze({ upTo: 995, prize: 30 }),
  Object.freeze({ upTo: 1000, prize: 100 }),
] as const);

export const LEAGUE_TIERS = Object.freeze(["SPROUT", "LEAF", "BRANCH", "ACORN", "GOLDEN_ACORN", "OAK"] as const);
export type LeagueTier = (typeof LEAGUE_TIERS)[number];
export const LEAGUE_GROUP_SIZE = 30;
export const LEAGUE_TIER_REWARD: Readonly<Record<LeagueTier, number>> = Object.freeze({
  SPROUT: 10, LEAF: 20, BRANCH: 35, ACORN: 50, GOLDEN_ACORN: 80, OAK: 120,
});
export const LEAGUE_PROMOTION_BONUS = 10;
export const LEAGUE_SAVE_BONUS = 20;
export const LEAGUE_VISIT_BONUS = 40;
export const leaguePromotions = (scoringMembers: number): number => Math.floor((7 * scoringMembers) / 30);
export const leagueDemotions = (scoringMembers: number): number => Math.floor((5 * scoringMembers) / 30);

/** Uncapped ten reward `floor(score/15)`. */
export const acornTenRawReward = (score: number): number => Math.floor(score / ACORN_TEN_POINTS_PER_ACORN);
