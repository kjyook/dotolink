import {
  PET_CATEGORIES,
  PET_MODEL_INTENTS,
  PET_PERIODS,
  PET_TIMES,
  PET_VISITS,
  normalizePetQuestion,
  sanitizeSlots,
  type PetRegion,
  type PetSlots,
  type PetUnderstoodIntent,
} from "./contract";

export const PET_QUOTA_SCHEMA_VERSION = "pet-quota.v1";
export const PET_INTERPRETATION_SCHEMA_VERSION = "pet-interpretation.v1";
/** The v1 wire policy: still what the server answers to a request without the v2 header (`pet-ai-recommend-handoff` R3). */
export const PET_INTENT_POLICY_VERSION = "pet-intent-v1";
export const PET_INTENT_POLICY_VERSION_V2 = "pet-intent-v2";
/** Every policy the reader accepts: v1 replies and stored v1 replays, and v2 replies to a request with the header. */
export const PET_INTENT_POLICY_VERSIONS = Object.freeze([PET_INTENT_POLICY_VERSION, PET_INTENT_POLICY_VERSION_V2] as const);
export type PetIntentPolicyVersion = (typeof PET_INTENT_POLICY_VERSIONS)[number];
/**
 * Request header that asks for `pet-intent-v2` (`pet-ai-recommend-handoff` R3). Apps already in the store never send
 * it, so the server keeps answering them with v1; a server that does not know it ignores it and answers v1.
 */
export const PET_INTENT_VERSION_HEADER = "X-PinPop-Pet-Intent-Version";
export const PET_INTENT_VERSION_HEADER_VALUE = PET_INTENT_POLICY_VERSION_V2;
export const PET_ACORN_POLICY_VERSION = "pet-acorn-v1";

export const PET_LIMITS = Object.freeze({
  price: 10,
  dailyLimit: 10,
  requestBytes: 1024,
  responseBytes: 2048,
  questionCodePoints: 200,
  /** UTF-16 units of a 200-code-point question. */
  questionUtf16Units: 400,
  balanceMax: 2147483647,
});

export const PET_QUOTA_PATH = "/api/v1/pet/quota";
export const PET_INTERPRETATIONS_PATH = "/api/v1/pet/interpretations";

export class PetContractViolation extends Error {
  constructor(message: string) {
    super(message);
    this.name = "PetContractViolation";
  }
}

const fail = (message: string): never => { throw new PetContractViolation(message); };
const object = (value: unknown, keys: readonly string[]): Record<string, unknown> => {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return fail("Expected an object");
  if (Object.keys(value).length !== keys.length || !keys.every(key => Object.hasOwn(value, key))) return fail("Missing or unknown fields");
  return value as Record<string, unknown>;
};
const int = (value: unknown, min: number, max: number): number => {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < min || value > max || Object.is(value, -0)) return fail("Expected a bounded integer");
  return value;
};
const exact = <T>(value: unknown, expected: T): T => (value === expected ? expected : fail("Unexpected constant"));
const bool = (value: unknown): boolean => (typeof value === "boolean" ? value : fail("Expected a boolean"));
const member = <T extends string>(value: unknown, choices: readonly T[]): T =>
  typeof value === "string" && choices.includes(value as T) ? (value as T) : fail("Unknown enum value");
const nullableMember = <T extends string>(value: unknown, choices: readonly T[]): T | null => (value === null ? null : member(value, choices));
const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const uuidV4 = (value: unknown): string => (typeof value === "string" && UUID_V4.test(value) ? value : fail("Expected a UUIDv4"));

const kstDate = (value: unknown): string => {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return fail("Expected a KST date");
  const date = new Date(`${value}T00:00:00Z`);
  if (!Number.isFinite(date.getTime()) || date.toISOString().slice(0, 10) !== value) return fail("Invalid KST date");
  return value;
};
/** The KST midnight that ends `date`, as the server writes it (`YYYY-MM-DDT15:00:00Z` of the same UTC day). */
export const petResetsAtFor = (date: string): string => `${kstDate(date)}T15:00:00Z`;

const region = (value: unknown): PetRegion => {
  if (value !== null && typeof value === "object" && (value as { kind?: unknown }).kind === "NEARBY") {
    object(value, ["kind"]);
    return Object.freeze({ kind: "NEARBY" as const });
  }
  const r = object(value, ["kind", "start", "end"]);
  exact(r["kind"], "SPAN");
  const start = int(r["start"], 0, PET_LIMITS.questionUtf16Units - 1);
  const end = int(r["end"], 1, PET_LIMITS.questionUtf16Units);
  if (start >= end) fail("Empty region span");
  return Object.freeze({ kind: "SPAN" as const, start, end });
};

/** Strict wire slot reader. It does not apply intent compatibility. */
export const readPetSlots = (value: unknown): PetSlots => {
  const r = object(value, ["time", "category", "region", "period", "visit"]);
  return Object.freeze({
    time: nullableMember(r["time"], PET_TIMES),
    category: nullableMember(r["category"], PET_CATEGORIES),
    region: r["region"] === null ? null : region(r["region"]),
    period: nullableMember(r["period"], PET_PERIODS),
    visit: nullableMember(r["visit"], PET_VISITS),
  });
};

const sameSlots = (a: PetSlots, b: PetSlots): boolean =>
  a.time === b.time && a.category === b.category && a.period === b.period && a.visit === b.visit
  && (a.region === null ? b.region === null
    : b.region !== null && a.region.kind === b.region.kind
      && (a.region.kind === "NEARBY" || (b.region.kind === "SPAN" && a.region.start === b.region.start && a.region.end === b.region.end)));

export type PetQuota = Readonly<{
  schemaVersion: typeof PET_QUOTA_SCHEMA_VERSION;
  kstDate: string;
  price: 10;
  dailyLimit: 10;
  used: number;
  inFlight: boolean;
  balance: number;
  resetsAt: string;
}>;

export const readPetQuota = (value: unknown): PetQuota => {
  const r = object(value, ["schemaVersion", "kstDate", "price", "dailyLimit", "used", "inFlight", "balance", "resetsAt"]);
  exact(r["schemaVersion"], PET_QUOTA_SCHEMA_VERSION);
  const date = kstDate(r["kstDate"]);
  if (r["resetsAt"] !== petResetsAtFor(date)) fail("resetsAt must be the end of the KST day");
  return Object.freeze({
    schemaVersion: PET_QUOTA_SCHEMA_VERSION,
    kstDate: date,
    price: exact(r["price"], 10 as const),
    dailyLimit: exact(r["dailyLimit"], 10 as const),
    used: int(r["used"], 0, PET_LIMITS.dailyLimit),
    inFlight: bool(r["inFlight"]),
    balance: int(r["balance"], 0, PET_LIMITS.balanceMax),
    resetsAt: petResetsAtFor(date),
  });
};

export const PET_REFUND_REASONS = Object.freeze(["NOT_UNDERSTOOD", "MODEL_FAILED", "MODEL_TIMEOUT", "UNAVAILABLE", "EXPIRED"] as const);
export type PetRefundReason = (typeof PET_REFUND_REASONS)[number];
export const PET_FAILED_REFUND_REASONS = Object.freeze(["MODEL_FAILED", "MODEL_TIMEOUT", "UNAVAILABLE", "EXPIRED"] as const);
export const PET_INTERPRETATION_OUTCOMES = Object.freeze(["UNDERSTOOD", "NOT_UNDERSTOOD", "FAILED"] as const);
export type PetInterpretationOutcome = (typeof PET_INTERPRETATION_OUTCOMES)[number];

export type PetCharge =
  | Readonly<{ status: "CHARGED"; amount: 10 }>
  | Readonly<{ status: "REFUNDED"; amount: 0; reason: PetRefundReason; refundBlocked: "BALANCE_LIMIT" | null }>;

type InterpretationBase = Readonly<{
  schemaVersion: typeof PET_INTERPRETATION_SCHEMA_VERSION;
  policyVersion: PetIntentPolicyVersion;
  requestId: string;
  kstDate: string;
  balance: number;
  used: number;
  dailyLimit: 10;
}>;
export type PetInterpretation =
  | (InterpretationBase & Readonly<{ outcome: "UNDERSTOOD"; intent: PetUnderstoodIntent; slots: PetSlots; charge: Readonly<{ status: "CHARGED"; amount: 10 }> }>)
  | (InterpretationBase & Readonly<{
    outcome: "NOT_UNDERSTOOD" | "FAILED";
    intent: null;
    slots: null;
    charge: Readonly<{ status: "REFUNDED"; amount: 0; reason: PetRefundReason; refundBlocked: "BALANCE_LIMIT" | null }>;
  }>);

const UNDERSTOOD_INTENTS = PET_MODEL_INTENTS.filter((intent): intent is PetUnderstoodIntent => intent !== "UNKNOWN");

const charge = (value: unknown): PetCharge => {
  if (value !== null && typeof value === "object" && (value as { status?: unknown }).status === "CHARGED") {
    const r = object(value, ["status", "amount"]);
    exact(r["amount"], 10);
    return Object.freeze({ status: "CHARGED" as const, amount: 10 as const });
  }
  const r = object(value, ["status", "amount", "reason", "refundBlocked"]);
  exact(r["status"], "REFUNDED");
  exact(r["amount"], 0);
  return Object.freeze({
    status: "REFUNDED" as const,
    amount: 0 as const,
    reason: member(r["reason"], PET_REFUND_REASONS),
    refundBlocked: r["refundBlocked"] === null ? null : exact(r["refundBlocked"], "BALANCE_LIMIT" as const),
  });
};

/**
 * Strict 200 reader. It accepts `pet-intent-v1` (never `RECOMMEND_NEW`) and `pet-intent-v2`. `intent`/`slots` exist only for UNDERSTOOD, which is the only charged outcome, and the
 * slots must already be sanitized for the intent. NOT_UNDERSTOOD refunds with NOT_UNDERSTOOD; FAILED with a failure reason.
 */
export const readPetInterpretation = (value: unknown): PetInterpretation => {
  const r = object(value, ["schemaVersion", "policyVersion", "requestId", "kstDate", "outcome", "intent", "slots", "charge", "balance", "used", "dailyLimit"]);
  exact(r["schemaVersion"], PET_INTERPRETATION_SCHEMA_VERSION);
  const policyVersion = member(r["policyVersion"], PET_INTENT_POLICY_VERSIONS);
  const base = {
    schemaVersion: PET_INTERPRETATION_SCHEMA_VERSION,
    policyVersion,
    requestId: uuidV4(r["requestId"]),
    kstDate: kstDate(r["kstDate"]),
    balance: int(r["balance"], 0, PET_LIMITS.balanceMax),
    used: int(r["used"], 0, PET_LIMITS.dailyLimit),
    dailyLimit: exact(r["dailyLimit"], 10 as const),
  } as const;
  const outcome = member(r["outcome"], PET_INTERPRETATION_OUTCOMES);
  const paid = charge(r["charge"]);
  if (outcome === "UNDERSTOOD") {
    if (paid.status !== "CHARGED") return fail("UNDERSTOOD must be charged");
    const intent = member(r["intent"], UNDERSTOOD_INTENTS);
    if (intent === "RECOMMEND_NEW" && policyVersion !== PET_INTENT_POLICY_VERSION_V2) return fail("RECOMMEND_NEW needs pet-intent-v2");
    const slots = readPetSlots(r["slots"]);
    const sanitized = sanitizeSlots(intent, slots);
    if (!sameSlots(slots, sanitized)) return fail("Slots are not sanitized for the intent");
    return Object.freeze({ ...base, outcome, intent, slots: sanitized, charge: paid });
  }
  if (r["intent"] !== null || r["slots"] !== null) return fail("Only UNDERSTOOD carries intent and slots");
  if (paid.status !== "REFUNDED") return fail("A refused interpretation must be refunded");
  if (outcome === "NOT_UNDERSTOOD" ? paid.reason !== "NOT_UNDERSTOOD" : paid.reason === "NOT_UNDERSTOOD") return fail("Refund reason does not match the outcome");
  return Object.freeze({ ...base, outcome, intent: null, slots: null, charge: paid });
};

/** UTF-8 byte length without platform encoders (Shared targets plain ES2022). */
export const petUtf8Bytes = (value: string): number => {
  let bytes = 0;
  for (const char of value) {
    const code = char.codePointAt(0) ?? 0;
    bytes += code < 0x80 ? 1 : code < 0x800 ? 2 : code < 0x10000 ? 3 : 4;
  }
  return bytes;
};

/** Builds the exact POST body. Throws when the request id is not a UUIDv4 or the question is rejected. */
export const petInterpretationRequestBody = (requestId: string, text: string): string => {
  const id = uuidV4(requestId);
  const normalized = normalizePetQuestion(text);
  if (normalized === null) return fail("Question is not acceptable");
  const body = JSON.stringify({ requestId: id, text: normalized });
  if (petUtf8Bytes(body) > PET_LIMITS.requestBytes) return fail("Request body is too large");
  return body;
};

export const PET_ERROR_POLICY = Object.freeze({
  INVALID_REQUEST: { status: 400, retryable: false },
  INSUFFICIENT_ACORNS: { status: 402, retryable: false },
  IDEMPOTENCY_KEY_REUSED: { status: 409, retryable: false },
  QUESTION_IN_PROGRESS: { status: 409, retryable: true },
  ACTIVITY_SYNC_PENDING: { status: 409, retryable: true },
  BALANCE_LIMIT: { status: 409, retryable: false },
  REQUEST_TOO_LARGE: { status: 413, retryable: false },
  PET_DAILY_LIMIT: { status: 429, retryable: false },
  PET_UNAVAILABLE: { status: 503, retryable: true },
} as const);
Object.values(PET_ERROR_POLICY).forEach(Object.freeze);
export type PetErrorCode = keyof typeof PET_ERROR_POLICY;

export type PetError =
  | Readonly<{ kind: "pet"; code: "INSUFFICIENT_ACORNS"; retryable: false; balance: number; price: 10 }>
  | Readonly<{ kind: "pet"; code: "PET_DAILY_LIMIT"; retryable: false; resetsAt: string }>
  | Readonly<{ kind: "pet"; code: Exclude<PetErrorCode, "INSUFFICIENT_ACORNS" | "PET_DAILY_LIMIT">; retryable: boolean }>
  /** Inherited auth problems answered before the pet gate. */
  | Readonly<{ kind: "auth"; code: string; status: number; retryable: boolean }>;

const PET_ERROR_CODES = Object.keys(PET_ERROR_POLICY) as PetErrorCode[];

export const readPetError = (status: number, value: unknown): PetError => {
  if (value !== null && typeof value === "object" && (value as { type?: unknown }).type === "https://pinpop.example/problems/auth") {
    const r = object(value, ["type", "title", "status", "code", "retryable"]);
    if (r["status"] !== status || typeof r["code"] !== "string" || !/^AUTH_[A-Z_]{1,60}$/.test(r["code"])) return fail("Malformed auth problem");
    return Object.freeze({ kind: "auth" as const, code: r["code"], status, retryable: bool(r["retryable"]) });
  }
  const code = value !== null && typeof value === "object" ? member((value as { code?: unknown }).code, PET_ERROR_CODES) : fail("Expected an object");
  const policy = PET_ERROR_POLICY[code];
  if (status !== policy.status) return fail("Mismatched error status");
  if (code === "INSUFFICIENT_ACORNS") {
    const r = object(value, ["code", "retryable", "balance", "price"]);
    exact(r["retryable"], false);
    const balance = int(r["balance"], 0, PET_LIMITS.price - 1);
    exact(r["price"], 10);
    return Object.freeze({ kind: "pet" as const, code, retryable: false as const, balance, price: 10 as const });
  }
  if (code === "PET_DAILY_LIMIT") {
    const r = object(value, ["code", "retryable", "resetsAt"]);
    exact(r["retryable"], false);
    const resetsAt = typeof r["resetsAt"] === "string" && /^\d{4}-\d{2}-\d{2}T15:00:00Z$/.test(r["resetsAt"])
      ? petResetsAtFor(r["resetsAt"].slice(0, 10)) : fail("Expected a KST day end");
    return Object.freeze({ kind: "pet" as const, code, retryable: false as const, resetsAt });
  }
  const r = object(value, ["code", "retryable"]);
  if (r["retryable"] !== policy.retryable) return fail("Mismatched retry policy");
  return Object.freeze({ kind: "pet" as const, code, retryable: policy.retryable });
};
