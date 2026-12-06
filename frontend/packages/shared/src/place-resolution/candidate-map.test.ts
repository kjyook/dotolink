import { describe, expect, it } from "vitest";
import { candidateMapRender, parseCandidateMapEvent, projectCandidateMapMarkers } from "./candidate-map";

describe("isolated candidate map projection", () => {
  it("projects 0/1/5 results without names, identity, source or proof", () => {
    for (const count of [0, 1, 5]) {
      const candidates = Array.from({ length: count }, () => ({ latitude: 35.8, longitude: 128.6, candidateId: "private", placeName: "private", searchProof: "private", url: "private" }));
      const markers = projectCandidateMapMarkers(candidates);
      expect(markers).toHaveLength(count);
      expect(candidateMapRender("session", 2, markers, count ? "m0" : null)).not.toContain("private");
      expect(markers.every(m => Object.keys(m).join() === "id,latitude,longitude")).toBe(true);
    }
    expect(projectCandidateMapMarkers(Array.from({length: 6}, () => ({latitude: 1, longitude: 2})))).toEqual([]);
  });
  it("rejects forged, stale, unknown, oversized and extended bridge messages", () => {
    const value = {version: 1, type: "select", session: "current", revision: 2, markerId: "m0"};
    const parse = (v: unknown) => parseCandidateMapEvent(JSON.stringify(v), "current", 2, ["m0"]);
    expect(parse(value)?.markerId).toBe("m0");
    for (const patch of [{session: "old"}, {revision: 1}, {markerId: "m1"}, {extra: 1}, {type: "save"}, {version: 2}]) expect(parse({...value, ...patch})).toBeNull();
    expect(parseCandidateMapEvent(value, "current", 2, ["m0"])).toBeNull();
    expect(parseCandidateMapEvent("가".repeat(1500), "current", 2, ["m0"])).toBeNull();
    expect(parseCandidateMapEvent("x".repeat(4097), "current", 2, ["m0"])).toBeNull();
    expect(parseCandidateMapEvent("null", "current", 2, [])).toBeNull();
    expect(parseCandidateMapEvent(JSON.stringify({version: 1, type: "ready", session: "current", revision: 0}), "current", 2, [])?.type).toBe("ready");
  });
});
