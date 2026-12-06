import { describe, it, expect } from "vitest";
import wire from "./fixtures/neutral-recent-visits-wire.json";
import { parseNeutralRecentVisitsResponse, buildNeutralRecentVisitsRequest } from "./neutral";
import { savedPlaceContractUtf8 } from "../saved-place-visit/contract";
import { parseSavedPlaceRecentVisitsResponse } from "./contract";
const bytes = (value:unknown) => savedPlaceContractUtf8(JSON.stringify(value));
describe("neutral recent visits actual Backend wire", () => {
  it("preserves the retained owner count and ascending recent names in one epoch", () => {
    const value = parseNeutralRecentVisitsResponse(bytes(wire), wire.dataEpoch);
    expect(value.totalVisitCount).toBe(3);
    expect(value.visits.map(v => v.displayName).sort()).toEqual(["가 카페", "나 식당", "다 상점"]);
    expect(buildNeutralRecentVisitsRequest()).toMatchObject({ path: "/api/v2/saved-place-library/recent-visits", method: "GET", headers: { "X-PinPop-Place-Contract": "neutral-v2" } });
    expect(() => parseSavedPlaceRecentVisitsResponse(bytes(wire))).toThrow();
  });
  it("rejects stale epochs, partial rows/counts and malformed duplicated wire", () => {
    expect(() => parseNeutralRecentVisitsResponse(bytes(wire), "00000000-0000-4000-8000-000000000001")).toThrow();
    expect(() => parseNeutralRecentVisitsResponse(bytes({ ...wire, totalVisitCount: 0 }))).toThrow();
    expect(() => parseNeutralRecentVisitsResponse(bytes({ ...wire, visits: [wire.visits[0], wire.visits[0]] }))).toThrow();
    expect(() => parseNeutralRecentVisitsResponse(bytes({ ...wire, visits: [...wire.visits].reverse() }))).toThrow();
    expect(() => parseNeutralRecentVisitsResponse(savedPlaceContractUtf8(JSON.stringify(wire).replace('"schemaVersion":', '"dataEpoch":"00000000-0000-4000-8000-000000000001","schemaVersion":')))).toThrow();
  });
});
