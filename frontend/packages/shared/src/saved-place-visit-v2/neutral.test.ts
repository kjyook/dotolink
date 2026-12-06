import { describe, it, expect } from "vitest";
import wire from "./fixtures/neutral-visit-wire.json";
import { parseNeutralVisitStateResponse, parseNeutralLocationVisitResponse, parseNeutralVisitPlanResponse,
  buildNeutralLocationVisitTransportRequest, buildNeutralVisitStateTransportRequest, parseNeutralVisitProblem,
  parseSavedPlaceLocationVisitResponse } from "./index";

describe("actual neutral visit Backend wire", () => {
  it("preserves plan revisions, geofence state, KST claim and original receipt wrapper", () => {
    const epoch = wire.before.dataEpoch;
    expect(parseNeutralVisitStateResponse(wire.before, epoch).canRequestLocationVisit).toBe(true);
    const visit = parseNeutralLocationVisitResponse(wire.recorded, epoch);
    expect(visit.visit.completedPlanRevision).toBe(2);
    expect(parseNeutralVisitStateResponse(wire.after, epoch).todayRecorded).toBe(true);
    expect(parseNeutralVisitStateResponse(wire.after, epoch).canRequestLocationVisit).toBe(false);
    const plan = wire.plan.plan;
    expect(parseNeutralVisitPlanResponse(wire.plan, "PUT", [`"ppvp1.${plan.planId}.${plan.revision}"`], epoch).plan.status).toBe("SCHEDULED");
    expect(() => parseSavedPlaceLocationVisitResponse(wire.recorded)).toThrow();
    expect(() => parseNeutralLocationVisitResponse(wire.recorded, "00000000-0000-4000-8000-000000000001")).toThrow();
    expect(() => parseNeutralVisitStateResponse({ ...wire.after, canRequestLocationVisit: true }, epoch)).toThrow();
    expect(() => parseNeutralVisitStateResponse({ ...wire.after, place: {} }, epoch)).toThrow();
    expect(() => parseNeutralVisitPlanResponse(wire.plan, "PUT", [], epoch)).toThrow();
  });
  it("carries the negotiated header and original fix only in the request", () => {
    const card = "00000000-0000-4000-8000-000000000001";
    const request = buildNeutralLocationVisitTransportRequest(card, card, { completionMethod: "LOCATION", location: { latitude: 37.5666103, longitude: 126.9873882, accuracyMeters: 1, capturedAt: "2026-10-15T00:00:00.000Z" } });
    expect(request.headers).toMatchObject({ "X-PinPop-Place-Contract": "neutral-v2", "Idempotency-Key": card });
    expect(request.method).toBe("POST"); expect(buildNeutralVisitStateTransportRequest(card).headers).toEqual({ "X-PinPop-Place-Contract": "neutral-v2" });
    expect(JSON.stringify(wire)).not.toContain("capturedAt");
    for (const [code, status] of [["PLACE_CONTRACT_REQUIRED", 409], ["PLACE_DATA_EPOCH_EXPIRED", 410], ["PLACE_CAPABILITY_UNAVAILABLE", 503]] as const) {
      expect(parseNeutralVisitProblem({ type: "https://pinpop.example/problems/saved-place-visit", title: "Saved place visit request failed", status, code, retryable: false }).code).toBe(code);
    }
  });
});
