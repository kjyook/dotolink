import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import * as root from "../index";
import * as subpath from "@pinpop/shared/pet-companion";
import {
  EMPTY_PET_SLOTS, PET_DECISION_INTENTS, PET_DECISION_SLOT_COMPATIBILITY, PET_INTENTS, PET_INTENT_SLOT_COMPATIBILITY, PET_MODEL_INTENTS,
  normalizePetQuestion, sanitizeSlots, type PetDecisionIntent, type PetIntent, type PetSlots,
} from "./contract";
import {
  PET_ERROR_POLICY, PET_INTENT_POLICY_VERSIONS, PET_INTENT_VERSION_HEADER, PET_INTENT_VERSION_HEADER_VALUE, PET_LIMITS, PetContractViolation,
  petInterpretationRequestBody, petUtf8Bytes, readPetError, readPetInterpretation, readPetQuota,
} from "./wire";

const sharedFixture = new URL("./fixtures/pet-question-normalization-v1.json", import.meta.url);
const backendFixture = new URL("../../../../../backend/src/test/resources/petcompanion/pet-question-normalization-v1.json", import.meta.url);

type Golden = {
  version: string;
  policyVersion: string;
  normalization: { name: string; input: string; output: string | null }[];
  sanitize: { intent: PetIntent; slots: PetSlots; expected: PetSlots }[];
  compatibility: Record<string, unknown>;
};
const golden = JSON.parse(readFileSync(sharedFixture, { encoding: "utf8" })) as Golden;

type GoldenV2 = {
  version: string;
  policyVersion: string;
  modelIntents: string[];
  compatibility: Record<string, unknown>;
  sanitize: { intent: PetDecisionIntent; slots: PetSlots; expected: PetSlots }[];
};
const goldenV2 = JSON.parse(readFileSync(new URL("./fixtures/pet-intent-compatibility-v2.json", import.meta.url), { encoding: "utf8" })) as GoldenV2;

const ID = "0f8fad5b-d9cb-469f-a165-70867728950e";
const quota = { schemaVersion: "pet-quota.v1", kstDate: "2026-11-20", price: 10, dailyLimit: 10, used: 3, inFlight: false, balance: 128, resetsAt: "2026-11-20T15:00:00Z" };
const base = { schemaVersion: "pet-interpretation.v1", policyVersion: "pet-intent-v1", requestId: ID, kstDate: "2026-11-20", balance: 118, used: 4, dailyLimit: 10 };
const understood = {
  ...base, outcome: "UNDERSTOOD", intent: "PLAN_DAY",
  slots: { time: "THIS_WEEKEND", category: null, region: { kind: "SPAN", start: 6, end: 8 }, period: null, visit: null },
  charge: { status: "CHARGED", amount: 10 },
};
const refunded = (outcome: string, reason: string, refundBlocked: string | null = null) => ({
  ...base, balance: 128, outcome, intent: null, slots: null, charge: { status: "REFUNDED", amount: 0, reason, refundBlocked },
});

describe("pet-question-normalization-v1 golden", () => {
  it("is byte-identical to the Backend copy and pinned to pet-intent-v1", () => {
    expect(readFileSync(backendFixture, { encoding: "utf8" })).toBe(readFileSync(sharedFixture, { encoding: "utf8" }));
    expect(golden.version).toBe("pet-question-normalization-v1");
    expect(golden.policyVersion).toBe("pet-intent-v1");
  });
  it.each(golden.normalization)("normalizes $name", ({ input, output }) => {
    expect(normalizePetQuestion(input)).toBe(output);
  });
  it.each(golden.sanitize)("sanitizes slots for $intent", ({ intent, slots, expected }) => {
    const before = JSON.stringify(slots);
    const actual = sanitizeSlots(intent, slots);
    expect(actual).toEqual(expected);
    expect(Object.keys(actual)).toEqual(["time", "category", "region", "period", "visit"]);
    expect(Object.isFrozen(actual)).toBe(true);
    expect(JSON.stringify(slots)).toBe(before);
  });
  it("matches the compatibility table exactly", () => {
    expect(JSON.parse(JSON.stringify(PET_INTENT_SLOT_COMPATIBILITY))).toEqual(golden.compatibility);
    expect(Object.keys(golden.compatibility)).toEqual([...PET_INTENTS]);
  });
});

describe("pet-intent-compatibility-v2 golden", () => {
  it("is pinned to pet-intent-v2 and matches the model and decision constants", () => {
    expect(goldenV2.version).toBe("pet-intent-compatibility-v2");
    expect(goldenV2.policyVersion).toBe("pet-intent-v2");
    expect(goldenV2.modelIntents).toEqual([...PET_MODEL_INTENTS]);
    expect(JSON.parse(JSON.stringify(PET_DECISION_SLOT_COMPATIBILITY))).toEqual(goldenV2.compatibility);
    expect(Object.keys(goldenV2.compatibility)).toEqual([...PET_DECISION_INTENTS]);
  });
  it.each(goldenV2.sanitize)("sanitizes slots for $intent", ({ intent, slots, expected }) => {
    const actual = sanitizeSlots(intent, slots);
    expect(actual).toEqual(expected);
    expect(Object.isFrozen(actual)).toBe(true);
  });
  it("keeps the free rule set and its table without RECOMMEND_NEW", () => {
    expect([...PET_DECISION_INTENTS]).toEqual([...PET_INTENTS, "RECOMMEND_NEW"]);
    expect(PET_INTENTS).not.toContain("RECOMMEND_NEW");
    expect(Object.hasOwn(PET_INTENT_SLOT_COMPATIBILITY, "RECOMMEND_NEW")).toBe(false);
    expect(Object.keys(golden.compatibility)).toEqual([...PET_INTENTS]);
  });
});

describe("pet companion contract", () => {
  it("is reachable only through its subpath", () => {
    expect(subpath.readPetInterpretation).toBe(readPetInterpretation);
    expect(subpath.sanitizeSlots).toBe(sanitizeSlots);
    expect("readPetInterpretation" in root).toBe(false);
    expect("normalizePetQuestion" in root).toBe(false);
  });
  it("keeps the R8 intent set and swaps HELP for UNKNOWN in model output", () => {
    expect([...PET_INTENTS]).toEqual(["NEARBY_SAVED", "PLAN_DAY", "RECOMMEND_UNVISITED", "SEARCH_LIBRARY", "RECALL_VISITS", "SHOW_JOBS", "HELP"]);
    expect([...PET_MODEL_INTENTS]).toEqual(["NEARBY_SAVED", "PLAN_DAY", "RECOMMEND_UNVISITED", "SEARCH_LIBRARY", "RECALL_VISITS", "SHOW_JOBS", "RECOMMEND_NEW", "UNKNOWN"]);
    expect(sanitizeSlots("RECOMMEND_UNVISITED", EMPTY_PET_SLOTS)).toEqual(EMPTY_PET_SLOTS);
    expect(() => sanitizeSlots("UNKNOWN" as PetIntent, EMPTY_PET_SLOTS)).toThrow(TypeError);
    expect(normalizePetQuestion(42)).toBeNull();
  });
});

describe("pet wire readers", () => {
  it("reads the quota and pins resetsAt to the end of the KST day", () => {
    expect(readPetQuota(quota)).toEqual(quota);
    for (const bad of [
      { ...quota, extra: 1 }, { ...quota, price: 11 }, { ...quota, dailyLimit: 9 }, { ...quota, used: 11 }, { ...quota, used: -1 },
      { ...quota, balance: 1.5 }, { ...quota, inFlight: "no" }, { ...quota, resetsAt: "2026-11-21T00:00:00Z" },
      { ...quota, kstDate: "2026-02-30", resetsAt: "2026-02-30T15:00:00Z" }, { ...quota, schemaVersion: "pet-quota.v2" },
    ]) expect(() => readPetQuota(bad)).toThrow(PetContractViolation);
  });
  it("reads every 200 shape", () => {
    expect(readPetInterpretation(understood)).toEqual(understood);
    expect(readPetInterpretation(refunded("NOT_UNDERSTOOD", "NOT_UNDERSTOOD")).charge).toEqual({ status: "REFUNDED", amount: 0, reason: "NOT_UNDERSTOOD", refundBlocked: null });
    for (const reason of ["MODEL_FAILED", "MODEL_TIMEOUT", "UNAVAILABLE", "EXPIRED"]) expect(readPetInterpretation(refunded("FAILED", reason)).outcome).toBe("FAILED");
    expect(readPetInterpretation(refunded("FAILED", "MODEL_FAILED", "BALANCE_LIMIT")).charge).toMatchObject({ refundBlocked: "BALANCE_LIMIT" });
    const recommend = { ...understood, intent: "RECOMMEND_UNVISITED", slots: { ...EMPTY_PET_SLOTS, category: "CAFE" } };
    expect(readPetInterpretation(recommend).intent).toBe("RECOMMEND_UNVISITED");
  });
  it("rejects inconsistent or unsanitized 200 bodies", () => {
    for (const bad of [
      { ...understood, intent: "UNKNOWN" }, { ...understood, intent: "HELP" }, { ...understood, charge: { status: "REFUNDED", amount: 0, reason: "NOT_UNDERSTOOD", refundBlocked: null } },
      { ...understood, slots: { ...understood.slots, period: "LAST_WEEK" } }, { ...understood, slots: { ...understood.slots, region: { kind: "NEARBY" } } },
      { ...understood, slots: { ...understood.slots, region: { kind: "SPAN", start: 4, end: 4 } } }, { ...understood, slots: null },
      { ...understood, charge: { status: "CHARGED", amount: 9 } }, { ...understood, extra: true }, { ...understood, requestId: ID.toUpperCase() },
      { ...understood, requestId: "0f8fad5b-d9cb-169f-a165-70867728950e" }, { ...understood, dailyLimit: 11 }, { ...understood, policyVersion: "pet-intent-v3" },
      refunded("NOT_UNDERSTOOD", "MODEL_FAILED"), refunded("FAILED", "NOT_UNDERSTOOD"), refunded("FAILED", "MODEL_FAILED", "OTHER"),
      { ...refunded("NOT_UNDERSTOOD", "NOT_UNDERSTOOD"), intent: "PLAN_DAY" }, { ...refunded("FAILED", "EXPIRED"), charge: { status: "CHARGED", amount: 10 } },
    ]) expect(() => readPetInterpretation(bad)).toThrow(PetContractViolation);
  });
  it("accepts pet-intent-v1 and pet-intent-v2, and RECOMMEND_NEW only in v2", () => {
    expect([...PET_INTENT_POLICY_VERSIONS]).toEqual(["pet-intent-v1", "pet-intent-v2"]);
    expect([PET_INTENT_VERSION_HEADER, PET_INTENT_VERSION_HEADER_VALUE]).toEqual(["X-PinPop-Pet-Intent-Version", "pet-intent-v2"]);
    const v2 = { ...understood, policyVersion: "pet-intent-v2" };
    expect(readPetInterpretation(v2)).toEqual(v2);
    const recommendNew = { ...v2, intent: "RECOMMEND_NEW", slots: { time: "TONIGHT", category: "FOOD", region: { kind: "SPAN", start: 0, end: 3 }, period: null, visit: null } };
    expect(readPetInterpretation(recommendNew)).toEqual(recommendNew);
    expect(readPetInterpretation({ ...refunded("NOT_UNDERSTOOD", "NOT_UNDERSTOOD"), policyVersion: "pet-intent-v2" }).policyVersion).toBe("pet-intent-v2");
    for (const bad of [
      { ...recommendNew, policyVersion: "pet-intent-v1" }, { ...recommendNew, slots: { ...recommendNew.slots, region: { kind: "NEARBY" } } },
      { ...recommendNew, slots: { ...recommendNew.slots, period: "LAST_WEEK" } }, { ...recommendNew, slots: { ...recommendNew.slots, visit: "UNVISITED" } },
      { ...recommendNew, policyVersion: "pet-intent-v3" }, { ...v2, intent: "UNKNOWN" },
    ]) expect(() => readPetInterpretation(bad)).toThrow(PetContractViolation);
  });
  it("counts UTF-8 bytes like the server", () => {
    expect([petUtf8Bytes("a"), petUtf8Bytes("\u00e9"), petUtf8Bytes("가"), petUtf8Bytes("\u{1F600}")]).toEqual([1, 2, 3, 4]);
  });
  it("builds only bounded, normalized request bodies", () => {
    expect(petInterpretationRequestBody(ID, "  근처   카페  ")).toBe(`{"requestId":"${ID}","text":"근처 카페"}`);
    expect(() => petInterpretationRequestBody(ID.toUpperCase(), "카페")).toThrow(PetContractViolation);
    expect(() => petInterpretationRequestBody(ID, "​")).toThrow(PetContractViolation);
    expect(() => petInterpretationRequestBody(ID, "가".repeat(201))).toThrow(PetContractViolation);
    expect(petUtf8Bytes(petInterpretationRequestBody(ID, "가".repeat(200)))).toBeLessThanOrEqual(PET_LIMITS.requestBytes);
    expect(petUtf8Bytes(petInterpretationRequestBody(ID, "\u{1F600}".repeat(200)))).toBeLessThanOrEqual(PET_LIMITS.requestBytes);
  });
  it("reads the closed error union and inherited auth problems", () => {
    expect(readPetError(402, { code: "INSUFFICIENT_ACORNS", retryable: false, balance: 7, price: 10 })).toEqual({ kind: "pet", code: "INSUFFICIENT_ACORNS", retryable: false, balance: 7, price: 10 });
    expect(readPetError(429, { code: "PET_DAILY_LIMIT", retryable: false, resetsAt: "2026-11-20T15:00:00Z" })).toEqual({ kind: "pet", code: "PET_DAILY_LIMIT", retryable: false, resetsAt: "2026-11-20T15:00:00Z" });
    for (const [code, policy] of Object.entries(PET_ERROR_POLICY)) {
      if (code === "INSUFFICIENT_ACORNS" || code === "PET_DAILY_LIMIT") continue;
      expect(readPetError(policy.status, { code, retryable: policy.retryable })).toEqual({ kind: "pet", code, retryable: policy.retryable });
      expect(() => readPetError(policy.status, { code, retryable: !policy.retryable })).toThrow(PetContractViolation);
    }
    expect(readPetError(401, { type: "https://pinpop.example/problems/auth", title: "Authentication request failed", status: 401, code: "AUTH_ACCESS_EXPIRED", retryable: true }))
      .toEqual({ kind: "auth", code: "AUTH_ACCESS_EXPIRED", status: 401, retryable: true });
    for (const [status, bad] of [
      [409, { code: "QUESTION_IN_PROGRESS", retryable: true, extra: 1 }], [503, { code: "QUESTION_IN_PROGRESS", retryable: true }],
      [402, { code: "INSUFFICIENT_ACORNS", retryable: false, balance: 10, price: 10 }], [402, { code: "INSUFFICIENT_ACORNS", retryable: false }],
      [429, { code: "PET_DAILY_LIMIT", retryable: false, resetsAt: "2026-11-20T00:00:00Z" }], [418, { code: "TEAPOT", retryable: false }],
      [401, { type: "https://pinpop.example/problems/auth", title: "x", status: 403, code: "AUTH_FORBIDDEN", retryable: false }], [400, null],
    ] as const) expect(() => readPetError(status, bad)).toThrow(PetContractViolation);
  });
});
