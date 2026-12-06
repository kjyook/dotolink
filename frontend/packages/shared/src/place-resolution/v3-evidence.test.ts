import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { utf8ByteLength } from "../extraction/code-points";
import * as shared from "../index";
import * as placeResolution from "./index";
import { parsePlaceCandidateResolutionResponse, PlaceResolutionContractViolation } from "./parse";
import { parsePlaceCandidateResolutionResponseV3 } from "./v3-parse";
import { PLACE_RESOLUTION_V3_SCHEMA_VERSION, PLACE_RESOLUTION_V3_PROCESSING_POLICY,
  PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION } from "./v3-types";

// Kept byte-identical to Backend PlaceCandidateResolutionResponseV3Test.
const caption = "😀 2곳\n모모\n성수점\n모모\n합정점";
const original = () => JSON.parse(readFileSync(new URL(
  "../../../../../backend/src/test/resources/place-resolution/contract/place-resolution-no-candidate-unresolved-rows.json",
  import.meta.url), { encoding: "utf8" }));
const field = (value: string, start: number) => ({ value, warningCodes: [], evidence: {
  channel: "CAPTION", quote: value, startCodePoint: start, endCodePoint: start + [...value].length,
} });
const assigned = () => {
  const root = original();
  Object.assign(root.document.caption, { text: caption, byteLength: utf8ByteLength(caption) });
  for (const key of ["declaredPlaceCount", "multiPlaceIntent"])
    Object.assign(root.collectionContext[key].evidence, { startCodePoint: 2, endCodePoint: 4 });
  Object.assign(root.places[0], { placeName: field("모모", 5), branchHint: field("성수점", 8) });
  Object.assign(root.places[1], { placeName: field("모모", 12), branchHint: field("합정점", 15) });
  return root;
};
const v3 = () => {
  const root = assigned();
  root.schemaVersion = PLACE_RESOLUTION_V3_SCHEMA_VERSION;
  root.processingPolicy = PLACE_RESOLUTION_V3_PROCESSING_POLICY;
  root.contextExtraction.origin = "GEMINI_CURRENT_REQUEST";
  root.document.provenance.profileVersion = PLACE_RESOLUTION_V3_SOURCE_PROFILE_VERSION;
  root.sourcePresentation = { status: "AVAILABLE", title: "두 지점 안내", tags: [] };
  return root;
};

describe("v3 assigned Caption evidence through the real public parser", () => {
  it("keeps the inherited evidence seam out of every public barrel", () => {
    expect(Object.keys(shared)).not.toContain("parseInheritedPlaceResolutionV3");
    expect(Object.keys(placeResolution)).not.toContain("parseInheritedPlaceResolutionV3");
    expect(Object.keys(shared)).not.toContain("default");
    expect(Object.keys(placeResolution)).not.toContain("default");
  });

  it("accepts repeated assigned names with code-point offsets and preserves genuine v2 behavior", () => {
    const response = parsePlaceCandidateResolutionResponseV3(v3());
    expect(response.places.map(place => place.placeName.value)).toEqual(["모모", "모모"]);
    expect(response.places.map(place => place.placeName.evidence?.startCodePoint)).toEqual([5, 12]);
    expect(response.places.map(place => place.branchHint.value)).toEqual(["성수점", "합정점"]);
    expect(() => parsePlaceCandidateResolutionResponse(assigned())).toThrow(PlaceResolutionContractViolation);
    expect(parsePlaceCandidateResolutionResponse(original()).places).toHaveLength(2);
  });

  const hostile: [string, (root: ReturnType<typeof v3>) => void][] = [
    ["reuse", root => { root.places[1].placeName = root.places[0].placeName; }],
    ["reverse", root => { root.places.reverse(); }],
    ["UTF-16 offset drift", root => { Object.assign(root.places[1].placeName.evidence,
      { startCodePoint: 13, endCodePoint: 15 }); }],
    ["overlap", root => { root.places[1].placeName = field("모", 6); }],
    ["cross-entry branch", root => { root.places[0].branchHint = field("합정점", 15); }],
    ["input host", root => { root.input.normalizedUrl = "https://evil.invalid/p/Abcde12345/"; }],
    ["preview host", root => { root.document.previewImageUrl = "https://evil.invalid/image.jpg"; }],
    ["lookup counts", root => { root.places[0].lookup.retainedCount = 1; }],
    ["proof", root => { root.saveProof = "forged"; }],
  ];
  it.each(hostile)("rejects the same Backend hostile fixture: %s", (_label, mutate) => {
    const root = v3();
    mutate(root);
    expect(() => parsePlaceCandidateResolutionResponseV3(root)).toThrow(PlaceResolutionContractViolation);
  });
});


describe("W6 source-owned values on the same five Backend synthetic shapes", () => {
  for (const id of ["nine-numbered-regions", "single-late-pin-address", "eight-numbered-three-branches",
    "eight-pin-addresses", "single-explicit-header-unicode"]) {
    it(`accepts the actual core wire and rejects cross-entry evidence: ${id}`, () => {
      const fixture = JSON.parse(readFileSync(new URL(
        `../../../../../backend/src/test/resources/place-resolution/source-context-v2/owned-evidence/${id}.json`,
        import.meta.url), { encoding: "utf8" }));
      const parsed = parsePlaceCandidateResolutionResponseV3(fixture.wire);
      expect(parsed.places).toHaveLength(fixture.expectedPlaces);
      if (parsed.places.length > 1 && parsed.places[1]?.addressHint.value !== null) {
        const hostile = JSON.parse(JSON.stringify(fixture.wire));
        hostile.places[0].addressHint = hostile.places[1].addressHint;
        expect(() => parsePlaceCandidateResolutionResponseV3(hostile)).toThrow(PlaceResolutionContractViolation);
      }
      const wrongWidth = JSON.parse(JSON.stringify(fixture.wire));
      wrongWidth.places[0].placeName.evidence.endCodePoint += 1;
      expect(() => parsePlaceCandidateResolutionResponseV3(wrongWidth)).toThrow(PlaceResolutionContractViolation);
    });
  }
});


describe("W6 same-owner names, nested address separators and foreign headers", () => {
  const fixtures = JSON.parse(readFileSync(new URL(
    "../../../../../backend/src/test/resources/place-resolution/source-context-v2/owned-evidence/ownership-boundaries.json",
    import.meta.url), { encoding: "utf8" }));
  for (const fixture of fixtures) {
    it(`matches Backend acceptance and hostile rejection: ${fixture.id}`, () => {
      expect(parsePlaceCandidateResolutionResponseV3(fixture.wire).places).toHaveLength(fixture.wire.places.length);
      const hostile = JSON.parse(JSON.stringify(fixture.wire));
      hostile.places[0][fixture.field] = fixture.hostileField;
      expect(() => parsePlaceCandidateResolutionResponseV3(hostile)).toThrow(PlaceResolutionContractViolation);
    });
  }
});
