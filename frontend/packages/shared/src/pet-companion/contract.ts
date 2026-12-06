/**
 * Pet companion intent/slot contract (`squirrel-pet-companion` R8, owned by Shared per
 * `squirrel-pet-ai-questions` R2). The Backend mirror is `com.pinpop.petcompanion.domain`;
 * the golden fixture `fixtures/pet-question-normalization-v1.json` is byte-identical in both.
 * `pet-ai-recommend-handoff` R1/R2 add the model-only `RECOMMEND_NEW` decision and its golden
 * `fixtures/pet-intent-compatibility-v2.json`; the free rule set {@link PET_INTENTS} and its table stay as they were.
 */

export const PET_INTENTS = Object.freeze([
  "NEARBY_SAVED",
  "PLAN_DAY",
  "RECOMMEND_UNVISITED",
  "SEARCH_LIBRARY",
  "RECALL_VISITS",
  "SHOW_JOBS",
  "HELP",
] as const);
/** Model output enum: `HELP` is never a model answer and `UNKNOWN` is `outcome:"NOT_UNDERSTOOD"` on the wire. */
export const PET_MODEL_INTENTS = Object.freeze([
  "NEARBY_SAVED",
  "PLAN_DAY",
  "RECOMMEND_UNVISITED",
  "SEARCH_LIBRARY",
  "RECALL_VISITS",
  "SHOW_JOBS",
  "RECOMMEND_NEW",
  "UNKNOWN",
] as const);
export const PET_TIMES = Object.freeze(["TODAY", "TONIGHT", "TOMORROW", "THIS_WEEKEND", "NEXT_WEEKEND"] as const);
export const PET_CATEGORIES = Object.freeze(["CAFE", "FOOD", "EXHIBITION", "POPUP"] as const);
export const PET_PERIODS = Object.freeze(["LAST_WEEK", "LAST_MONTH"] as const);
export const PET_VISITS = Object.freeze(["UNVISITED", "VISITED"] as const);
export const PET_REGION_KINDS = Object.freeze(["NEARBY", "SPAN"] as const);

export type PetIntent = (typeof PET_INTENTS)[number];
export type PetModelIntent = (typeof PET_MODEL_INTENTS)[number];
/**
 * Every intent a pet decision can carry: the free rule intents plus the model-only `RECOMMEND_NEW`
 * (`pet-ai-recommend-handoff` R1). The free rule never produces `RECOMMEND_NEW`.
 */
export const PET_DECISION_INTENTS = Object.freeze([...PET_INTENTS, "RECOMMEND_NEW"] as const);
export type PetDecisionIntent = (typeof PET_DECISION_INTENTS)[number];
/** A model intent that the wire may carry with `outcome:"UNDERSTOOD"`. */
export type PetUnderstoodIntent = Exclude<PetModelIntent, "UNKNOWN">;
export type PetTime = (typeof PET_TIMES)[number];
export type PetCategory = (typeof PET_CATEGORIES)[number];
export type PetPeriod = (typeof PET_PERIODS)[number];
export type PetVisit = (typeof PET_VISITS)[number];
export type PetRegionKind = (typeof PET_REGION_KINDS)[number];
/** `SPAN` offsets are UTF-16 code units of the normalized question; `start` inclusive, `end` exclusive. */
export type PetRegion = Readonly<{ kind: "NEARBY" }> | Readonly<{ kind: "SPAN"; start: number; end: number }>;
export type PetSlots = Readonly<{
  time: PetTime | null;
  category: PetCategory | null;
  region: PetRegion | null;
  period: PetPeriod | null;
  visit: PetVisit | null;
}>;

export const PET_SLOT_KEYS = Object.freeze(["time", "category", "region", "period", "visit"] as const);
export type PetSlotKey = (typeof PET_SLOT_KEYS)[number];

export const EMPTY_PET_SLOTS: PetSlots = Object.freeze({ time: null, category: null, region: null, period: null, visit: null });

export type PetSlotRule = Readonly<{
  time: boolean;
  category: boolean;
  region: readonly PetRegionKind[];
  period: boolean;
  visit: boolean;
}>;

const rule = (time: boolean, category: boolean, region: readonly PetRegionKind[], period: boolean, visit: boolean): PetSlotRule =>
  Object.freeze({ time, category, region: Object.freeze([...region]), period, visit });

/** Allowed slots per intent. Anything else is cleared by {@link sanitizeSlots}. */
export const PET_INTENT_SLOT_COMPATIBILITY: Readonly<Record<PetIntent, PetSlotRule>> = Object.freeze({
  NEARBY_SAVED: rule(false, true, ["NEARBY"], false, false),
  PLAN_DAY: rule(true, true, ["SPAN"], false, false),
  RECOMMEND_UNVISITED: rule(false, true, [], false, false),
  SEARCH_LIBRARY: rule(false, true, ["SPAN"], true, true),
  RECALL_VISITS: rule(false, false, [], true, false),
  SHOW_JOBS: rule(false, false, [], false, false),
  HELP: rule(false, false, [], false, false),
});

/**
 * Decision table: the free rule table plus `RECOMMEND_NEW` (time, category and a question SPAN only; no
 * coordinates are sent, so `NEARBY` is cleared). `pet-ai-recommend-handoff` R2.
 */
export const PET_DECISION_SLOT_COMPATIBILITY: Readonly<Record<PetDecisionIntent, PetSlotRule>> = Object.freeze({
  ...PET_INTENT_SLOT_COMPATIBILITY,
  RECOMMEND_NEW: rule(true, true, ["SPAN"], false, false),
});

/** Returns a new frozen slot object with every value the intent does not allow set to `null`. */
export const sanitizeSlots = (intent: PetDecisionIntent, slots: PetSlots): PetSlots => {
  const allowed = Object.hasOwn(PET_DECISION_SLOT_COMPATIBILITY, intent) ? PET_DECISION_SLOT_COMPATIBILITY[intent] : undefined;
  if (allowed === undefined) throw new TypeError("Unknown pet intent");
  const region = slots.region !== null && allowed.region.includes(slots.region.kind)
    ? (slots.region.kind === "NEARBY"
      ? Object.freeze({ kind: "NEARBY" as const })
      : Object.freeze({ kind: "SPAN" as const, start: slots.region.start, end: slots.region.end }))
    : null;
  return Object.freeze({
    time: allowed.time ? slots.time : null,
    category: allowed.category ? slots.category : null,
    region,
    period: allowed.period ? slots.period : null,
    visit: allowed.visit ? slots.visit : null,
  });
};

export const PET_QUESTION_MAX_CODE_POINTS = 200;

const LONE_SURROGATE = /[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?:^|[^\uD800-\uDBFF])[\uDC00-\uDFFF]/;
const WHITE_SPACE_RUN = /\p{White_Space}+/gu;
const CONTROL_OR_FORMAT = /[\p{Cc}\p{Cf}]/u;

/**
 * NFC, every Unicode White_Space run to one space, trim, reject Cc/Cf, then 1–200 code points.
 * Returns the normalized question or `null` when it is rejected.
 */
export const normalizePetQuestion = (text: unknown): string | null => {
  if (typeof text !== "string" || LONE_SURROGATE.test(text)) return null;
  const collapsed = text.normalize("NFC").replace(WHITE_SPACE_RUN, " ");
  let start = 0;
  let end = collapsed.length;
  while (start < end && collapsed.charCodeAt(start) === 0x20) start += 1;
  while (end > start && collapsed.charCodeAt(end - 1) === 0x20) end -= 1;
  const trimmed = collapsed.slice(start, end);
  if (CONTROL_OR_FORMAT.test(trimmed)) return null;
  const codePoints = Array.from(trimmed).length;
  return codePoints >= 1 && codePoints <= PET_QUESTION_MAX_CODE_POINTS ? trimmed : null;
};
