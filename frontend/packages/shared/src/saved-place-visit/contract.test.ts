import { createHash } from "node:crypto";
import { describe, expect, it } from "vitest";

import {
  SavedPlaceVisitContractViolation,
  decodeSavedPlaceVisitJson,
  encodeSavedPlaceVisitPlanResponse,
  encodeSavedPlaceVisitProblem,
  encodeSavedPlaceVisitRecordResponse,
  encodeSavedPlaceVisitStateResponse,
  formatSavedPlaceVisitPlanEtag,
  frameSavedPlaceVisitDigestSlots,
  parseSavedPlaceVisitCardId,
  parseSavedPlaceVisitIdempotencyKey,
  parseSavedPlaceVisitIfMatch,
  parseSavedPlaceVisitJsonContentType,
  parseSavedPlaceVisitPlanEtag,
  parseSavedPlaceVisitPlanRequest,
  parseSavedPlaceVisitPlanResponse,
  parseSavedPlaceVisitProblem,
  parseSavedPlaceVisitRecordRequest,
  parseSavedPlaceVisitRecordResponse,
  parseSavedPlaceVisitStateResponse,
  requireSavedPlaceVisitAbsentHeaders,
  requireSavedPlaceVisitZeroBody,
  savedPlaceVisitIdempotencyKeyDigestSlots,
  savedPlaceVisitMutationRequestDigestSlots,
  SAVED_PLACE_VISIT_MAX_SAFE_INTEGER,
  SAVED_PLACE_VISIT_PLAN_SCHEMA_VERSION,
  SAVED_PLACE_VISIT_PROBLEM_CODES,
  SAVED_PLACE_VISIT_PROBLEM_RETRYABLE,
  SAVED_PLACE_VISIT_PROBLEM_STATUS,
  SAVED_PLACE_VISIT_PROBLEM_TITLE,
  SAVED_PLACE_VISIT_PROBLEM_TYPE,
} from "./index";
import {
  SAVED_PLACE_VISIT_CANONICAL_FIXTURES as canonical,
  SAVED_PLACE_VISIT_HOSTILE_FIXTURES as hostile,
} from "./fixtures";

const ascii = (value: string): Uint8Array =>
  Uint8Array.from([...value].map((character) => character.charCodeAt(0)));
const sha256 = (slots: readonly (string | null)[]): string =>
  createHash("sha256").update(frameSavedPlaceVisitDigestSlots(slots)).digest("hex");

const PLAN_ID = "20000000-0000-4000-8000-000000000190";
const OWNER_ID = "00000000-0000-4000-8000-000000000190";
const CARD_ID = "10000000-0000-4000-8000-000000000190";
const KEY = "01890f2e-b844-4e9f-a4d2-2f9a1a79c03b";
const PLAN_ETAG = '"ppvp1.20000000-0000-4000-8000-000000000190.3"';

describe("saved-place visit request and header contract", () => {
  it("accepts request whitespace/order and produces identical canonical digest input", () => {
    const compact = parseSavedPlaceVisitPlanRequest(ascii(canonical.planRequest));
    const padded = parseSavedPlaceVisitPlanRequest(
      ascii(' \n{ "plannedForDate" : "2026-09-05" }\t'),
    );
    expect(padded).toEqual(compact);
    const compactSlots = savedPlaceVisitMutationRequestDigestSlots({
      action: "UPSERT_PLAN",
      ownerId: OWNER_ID,
      cardId: CARD_ID,
      plannedForDate: compact.plannedForDate,
      ifMatch: null,
    });
    const paddedSlots = savedPlaceVisitMutationRequestDigestSlots({
      action: "UPSERT_PLAN",
      ownerId: OWNER_ID,
      cardId: CARD_ID,
      plannedForDate: padded.plannedForDate,
      ifMatch: null,
    });
    expect(frameSavedPlaceVisitDigestSlots(paddedSlots)).toEqual(
      frameSavedPlaceVisitDigestSlots(compactSlots),
    );
    expect(parseSavedPlaceVisitRecordRequest(ascii(canonical.recordRequest)))
      .toEqual({ completionMethod: "USER_CONFIRMED" });
  });

  it("enforces exact raw body boundaries and zero-body operations", () => {
    const validAtCap = `${" ".repeat(225)}${canonical.planRequest}`;
    expect(ascii(validAtCap)).toHaveLength(256);
    expect(parseSavedPlaceVisitPlanRequest(ascii(validAtCap))).toEqual({
      plannedForDate: "2026-09-05",
    });
    expect(() => parseSavedPlaceVisitPlanRequest(ascii(` ${validAtCap}`)))
      .toThrowError(SavedPlaceVisitContractViolation);
    const recordAtCap = `${" ".repeat(256 - canonical.recordRequest.length)}${canonical.recordRequest}`;
    expect(ascii(recordAtCap)).toHaveLength(256);
    expect(parseSavedPlaceVisitRecordRequest(ascii(recordAtCap))).toEqual({
      completionMethod: "USER_CONFIRMED",
    });
    expect(() => parseSavedPlaceVisitRecordRequest(ascii(` ${recordAtCap}`)))
      .toThrowError(SavedPlaceVisitContractViolation);
    expect(() => decodeSavedPlaceVisitJson(new Uint8Array([0xff]), "request"))
      .toThrowError(SavedPlaceVisitContractViolation);
    expect(() => decodeSavedPlaceVisitJson(
      new Uint8Array([0xef, 0xbb, 0xbf, ...ascii(canonical.planRequest)]),
      "request",
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitPlanRequest(ascii(hostile.escapedDuplicatePlanRequest)))
      .toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitPlanRequest(ascii(hostile.trailingDocumentPlanRequest)))
      .toThrowError(SavedPlaceVisitContractViolation);
    for (const body of [new Uint8Array(), ascii(" \n\t"), ascii("{\u0000}")]) {
      expect(() => parseSavedPlaceVisitPlanRequest(body))
        .toThrowError(SavedPlaceVisitContractViolation);
    }
    expect(() => decodeSavedPlaceVisitJson(new Uint8Array(4_097), "success"))
      .toThrowError(SavedPlaceVisitContractViolation);
    expect(() => decodeSavedPlaceVisitJson(new Uint8Array(4_097), "problem"))
      .toThrowError(SavedPlaceVisitContractViolation);
    expect(() => requireSavedPlaceVisitZeroBody(ascii(" ")))
      .toThrowError(SavedPlaceVisitContractViolation);
    expect(requireSavedPlaceVisitZeroBody(new Uint8Array())).toBeUndefined();
  });

  it("rejects unknown/missing/wrong-type members and invalid calendar/literal values", () => {
    for (const body of [
      '{}',
      '{"plannedForDate":null}',
      '{"plannedForDate":"2026-02-29"}',
      '{"plannedForDate":"1969-12-31"}',
      '{"plannedForDate":"2026-09-05","userId":"private"}',
    ]) {
      expect(() => parseSavedPlaceVisitPlanRequest(ascii(body)), body)
        .toThrowError(SavedPlaceVisitContractViolation);
    }
    for (const body of [
      '{}',
      '{"completionMethod":true}',
      '{"completionMethod":"LOCATION"}',
    ]) {
      expect(() => parseSavedPlaceVisitRecordRequest(ascii(body)), body)
        .toThrowError(SavedPlaceVisitContractViolation);
    }
  });

  it("closes card, idempotency, ETag and media header grammars", () => {
    expect(parseSavedPlaceVisitCardId(CARD_ID)).toBe(CARD_ID);
    expect(parseSavedPlaceVisitIdempotencyKey([KEY])).toBe(KEY);
    expect(parseSavedPlaceVisitPlanEtag(PLAN_ETAG)).toEqual({ planId: PLAN_ID, revision: 3 });
    expect(formatSavedPlaceVisitPlanEtag(PLAN_ID, 3)).toBe(PLAN_ETAG);
    expect(parseSavedPlaceVisitIfMatch([], "OPTIONAL")).toBeNull();
    expect(parseSavedPlaceVisitIfMatch([PLAN_ETAG], "REQUIRED"))
      .toEqual({ planId: PLAN_ID, revision: 3 });
    expect(parseSavedPlaceVisitIfMatch([], "FORBIDDEN")).toBeNull();
    expect(parseSavedPlaceVisitJsonContentType(["Application/JSON; Charset=UTF-8"]))
      .toBeUndefined();
    expect(requireSavedPlaceVisitAbsentHeaders([], [])).toBeUndefined();

    const invalid = [
      () => parseSavedPlaceVisitCardId("abcdef00-0000-4000-8000-000000000190".toUpperCase()),
      () => parseSavedPlaceVisitIdempotencyKey([]),
      () => parseSavedPlaceVisitIdempotencyKey([KEY, KEY]),
      () => parseSavedPlaceVisitIdempotencyKey([KEY.toUpperCase()]),
      () => parseSavedPlaceVisitIdempotencyKey([` ${KEY}`]),
      () => parseSavedPlaceVisitIfMatch(['W/' + PLAN_ETAG], "OPTIONAL"),
      () => parseSavedPlaceVisitIfMatch(["*"], "OPTIONAL"),
      () => parseSavedPlaceVisitIfMatch([`${PLAN_ETAG}, ${PLAN_ETAG}`], "OPTIONAL"),
      () => parseSavedPlaceVisitIfMatch([
        '"ppvp1.20000000-0000-4000-8000-000000000190.03"',
      ], "OPTIONAL"),
      () => parseSavedPlaceVisitIfMatch([` ${PLAN_ETAG}`], "OPTIONAL"),
      () => parseSavedPlaceVisitIfMatch([
        '"ppvp1.abcdef00-0000-4000-8000-000000000190.3"'.toUpperCase(),
      ], "OPTIONAL"),
      () => parseSavedPlaceVisitIfMatch([], "REQUIRED"),
      () => parseSavedPlaceVisitIfMatch([PLAN_ETAG], "FORBIDDEN"),
      () => parseSavedPlaceVisitJsonContentType([]),
      () => parseSavedPlaceVisitJsonContentType(["application/json", "application/json"]),
      () => parseSavedPlaceVisitJsonContentType(["application/json; charset=\"UTF-8\""]),
      () => parseSavedPlaceVisitJsonContentType(["application/json; profile=visit"]),
      () => requireSavedPlaceVisitAbsentHeaders([], ["gzip"]),
    ];
    for (const reject of invalid) {
      expect(reject).toThrowError(SavedPlaceVisitContractViolation);
    }
  });
});

describe("saved-place visit canonical response contract", () => {
  it("accepts canonical plan/record/state variants with operation-specific ETags", () => {
    const plan = parseSavedPlaceVisitPlanResponse(
      ascii(canonical.putPlanResponse), "PUT", [PLAN_ETAG],
    );
    expect(plan.plan.status).toBe("SCHEDULED");
    expect(encodeSavedPlaceVisitPlanResponse(plan)).toEqual(ascii(canonical.putPlanResponse));
    expect(parseSavedPlaceVisitPlanResponse(
      ascii(canonical.deletePlanResponse), "DELETE",
      ['"ppvp1.20000000-0000-4000-8000-000000000190.4"'],
    ).plan.status).toBe("CANCELLED");
    const record = parseSavedPlaceVisitRecordResponse(ascii(canonical.recordResponse), []);
    expect(record).toMatchObject({ visit: { visitCount: 2, completedPlanRevision: 4 } });
    expect(encodeSavedPlaceVisitRecordResponse(record)).toEqual(ascii(canonical.recordResponse));
    expect(parseSavedPlaceVisitRecordResponse(
      ascii(canonical.recordResponseWithoutPlan), [],
    ).visit.completedPlanRevision).toBeNull();
    const state = parseSavedPlaceVisitStateResponse(ascii(canonical.pendingState), []);
    expect(state).toMatchObject({ executionStatus: "PENDING", visitCount: 0 });
    expect(encodeSavedPlaceVisitStateResponse(state)).toEqual(ascii(canonical.pendingState));
    expect(parseSavedPlaceVisitStateResponse(
      ascii(canonical.visitedStateWithFuturePlan), [],
    ).executionStatus).toBe("VISITED");
    expect(parseSavedPlaceVisitStateResponse(ascii(canonical.thisWeekState), []))
      .toMatchObject({ executionStatus: "THIS_WEEK", activePlan: { status: "SCHEDULED" } });
  });

  it("rejects alternate JSON bytes, member drift and operation mismatches", () => {
    for (const body of [
      hostile.reorderedPlanResponse,
      hostile.whitespacePlanResponse,
      hostile.escapedPlanResponse,
      `${canonical.putPlanResponse}\n`,
    ]) {
      expect(() => parseSavedPlaceVisitPlanResponse(ascii(body), "PUT", [PLAN_ETAG]), body)
        .toThrowError(SavedPlaceVisitContractViolation);
    }
    expect(() => parseSavedPlaceVisitPlanResponse(
      ascii(canonical.putPlanResponse), "DELETE", [PLAN_ETAG],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitPlanResponse(
      ascii(canonical.putPlanResponse), "PUT", [],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitPlanResponse(
      ascii(canonical.putPlanResponse), "PUT",
      ['"ppvp1.20000000-0000-4000-8000-000000000190.4"'],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitRecordResponse(
      ascii(hostile.exponentRecordResponse), [],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitStateResponse(ascii(hostile.negativeZeroState), []))
      .toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitRecordResponse(
      ascii(canonical.recordResponse), [PLAN_ETAG],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitStateResponse(
      ascii(canonical.pendingState), [PLAN_ETAG],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => encodeSavedPlaceVisitPlanResponse({
      schemaVersion: SAVED_PLACE_VISIT_PLAN_SCHEMA_VERSION,
      plan: {
        planId: PLAN_ID,
        // @ts-expect-error COMPLETED is a lifecycle state, not a v1 plan response state.
        status: "COMPLETED",
        plannedForDate: "2026-09-05",
        revision: 4,
      },
    })).toThrowError(SavedPlaceVisitContractViolation);
  });

  it("rejects unsafe values, wrong timestamps and impossible state implications", () => {
    const mutate = (source: string, from: string, to: string): Uint8Array =>
      ascii(source.replace(from, to));
    const recordCases = [
      mutate(canonical.recordResponse, '"visitCount":2', '"visitCount":0'),
      mutate(canonical.recordResponse, '"visitCount":2', `"visitCount":${String(SAVED_PLACE_VISIT_MAX_SAFE_INTEGER + 1)}`),
      mutate(canonical.recordResponse, ".123456Z", ".123Z"),
      mutate(canonical.recordResponse, "2026-09-05T06:30:43.123456Z", "1969-12-31T23:59:59.999999Z"),
      mutate(canonical.recordResponse, '"executionStatus":"VISITED"', '"executionStatus":"PENDING"'),
      mutate(canonical.recordResponse, '"completedPlanRevision":4', '"completedPlanRevision":1'),
    ];
    for (const body of recordCases) {
      expect(() => parseSavedPlaceVisitRecordResponse(body, []))
        .toThrowError(SavedPlaceVisitContractViolation);
    }

    const stateCases = [
      mutate(canonical.pendingState, '"visitCount":0', '"visitCount":1'),
      mutate(canonical.pendingState, '"executionStatus":"PENDING"', '"executionStatus":"VISITED"'),
      mutate(canonical.pendingState, '"executionStatus":"PENDING"', '"executionStatus":"THIS_WEEK"'),
      mutate(
        canonical.thisWeekState,
        '"nextPlannedForDate":"2026-09-05"',
        '"nextPlannedForDate":"2026-09-06"',
      ),
    ];
    for (const body of stateCases) {
      expect(() => parseSavedPlaceVisitStateResponse(body, []))
        .toThrowError(SavedPlaceVisitContractViolation);
    }
  });

  it("closes every problem status/code/retryable tuple and canonical encoding", () => {
    for (const code of SAVED_PLACE_VISIT_PROBLEM_CODES) {
      const value = {
        type: SAVED_PLACE_VISIT_PROBLEM_TYPE,
        title: SAVED_PLACE_VISIT_PROBLEM_TITLE,
        status: SAVED_PLACE_VISIT_PROBLEM_STATUS[code],
        code,
        retryable: SAVED_PLACE_VISIT_PROBLEM_RETRYABLE[code],
      };
      const body = ascii(JSON.stringify(value));
      const parsed = parseSavedPlaceVisitProblem(body, value.status, []);
      expect(parsed).toEqual(value);
      expect(encodeSavedPlaceVisitProblem(parsed)).toEqual(body);
      expect(() => parseSavedPlaceVisitProblem(body, value.status + 1, []))
        .toThrowError(SavedPlaceVisitContractViolation);
      expect(() => parseSavedPlaceVisitProblem(body, value.status, [PLAN_ETAG]))
        .toThrowError(SavedPlaceVisitContractViolation);
    }
    expect(parseSavedPlaceVisitProblem(ascii(canonical.invalidRequestProblem), 400, []))
      .toMatchObject({ code: "VISIT_REQUEST_INVALID", retryable: false });
    expect(parseSavedPlaceVisitProblem(ascii(canonical.unavailableProblem), 503, []))
      .toMatchObject({ code: "VISIT_TEMPORARILY_UNAVAILABLE", retryable: true });
    expect(() => parseSavedPlaceVisitProblem(
      ascii(canonical.invalidRequestProblem.replace('{"type":', '{ "type":')),
      400,
      [],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitProblem(
      ascii(canonical.invalidRequestProblem.replace('"retryable":false', '"retryable":true')),
      400,
      [],
    )).toThrowError(SavedPlaceVisitContractViolation);
    expect(() => parseSavedPlaceVisitProblem(
      ascii(canonical.invalidRequestProblem.replace(
        '{"type":"https://pinpop.example/problems/saved-place-visit","title":',
        '{"title":',
      )),
      400,
      [],
    )).toThrowError(SavedPlaceVisitContractViolation);
  });
});

describe("saved-place visit digest framing", () => {
  it("retains the static CANCEL_PLAN absence tuple for pre-428 replay precedence", () => {
    expect(savedPlaceVisitMutationRequestDigestSlots({
      action: "CANCEL_PLAN",
      ownerId: OWNER_ID,
      cardId: CARD_ID,
      ifMatch: null,
    })).toEqual([
      "pinpop.saved-place-visit.mutation-request.v1",
      "CANCEL_PLAN",
      OWNER_ID,
      CARD_ID,
      "NO_BODY",
      null,
      "ABSENT",
      null,
      null,
    ]);
  });

  it("matches every approved SHA-256 literal", () => {
    expect(sha256(savedPlaceVisitIdempotencyKeyDigestSlots(KEY))).toBe(
      "bc8865dadcd77d2f76c14ee5a40d3cdd26d6bfc625b230aa5ad7e677b996d4c0",
    );
    expect(sha256(savedPlaceVisitMutationRequestDigestSlots({
      action: "UPSERT_PLAN", ownerId: OWNER_ID, cardId: CARD_ID,
      plannedForDate: "2026-09-05", ifMatch: null,
    }))).toBe("52afcf30344eafff1756633da18103559d964d1b9e2052306410e65b16e74932");
    expect(sha256(savedPlaceVisitMutationRequestDigestSlots({
      action: "UPSERT_PLAN", ownerId: OWNER_ID, cardId: CARD_ID,
      plannedForDate: "2026-09-06", ifMatch: { planId: PLAN_ID, revision: 3 },
    }))).toBe("c74f94d79d1f396b5b1b3d51719365fc576bd088070972e4a365bff40c47e1c2");
    expect(sha256(savedPlaceVisitMutationRequestDigestSlots({
      action: "CANCEL_PLAN", ownerId: OWNER_ID, cardId: CARD_ID,
      ifMatch: { planId: PLAN_ID, revision: 3 },
    }))).toBe("dcb0c17bd3c3c92e4e964f0eaba582c3e587c2a3edee8c694f94205c55345ddd");
    expect(sha256(savedPlaceVisitMutationRequestDigestSlots({
      action: "MARK_VISITED", ownerId: OWNER_ID, cardId: CARD_ID,
      completionMethod: "USER_CONFIRMED",
    }))).toBe("e91bc2ce161375865acb33dc1950b562e5dc3efd8fd9426a45194195884e9ae4");
  });
});
