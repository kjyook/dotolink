import { readFileSync } from "node:fs";
import { describe, it, expect } from "vitest";
import {
  parsePlaceCandidateResolutionResponseV4,
  parseQualityLookup,
  projectQualityPlaceResolution,
  sourceCandidateProofIds,
} from "./quality";
import {
  createPlaceSelectionProofRequest,
  createManualSearchDraft,
  reduceManualSearchDraft,
  confirmManualSearchDraft,
  parseManualSearchResponse,
  collectRecoverySelections,
  parseManualSearchProblem,
  validateManualSearchQuery,
} from "./manual-search";
import { parseExtractionJobSelectionV2 } from "../extraction-job/quality";
import { createInitialCandidateChoices } from "./selection";
function quality() {
  const v = JSON.parse(
    readFileSync(
      new URL(
        "../../../../../backend/src/test/resources/place-resolution/contract/place-resolution-ready-address-hint.json",
        import.meta.url,
      ),
      { encoding: "utf8" },
    ),
  );
  v.schemaVersion = "instagram-place-candidate-resolution.v4";
  v.processingPolicy = "PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1";
  v.contextExtraction.origin = "GEMINI_CURRENT_REQUEST";
  v.document.provenance.profileVersion =
    "apify-instagram-caption-public-derived-cache-v1";
  v.sourcePresentation = { status: "NOT_STATED", title: null, tags: [] };
  v.recovery = { reason: "NONE", nextAction: "NONE" };
  for (const p of v.places) {
    p.identityKind = "NAMED";
    p.sourceInformation = null;
    p.recovery = { reason: "NONE", nextAction: "NONE" };
    p.lookup.regionPolicyVersion = "korean-admin-region-v2";
    if (p.effectiveRegion)
      p.effectiveRegion.policyVersion = "korean-admin-region-v2";
  }
  return v;
}
const searchId = "00000000-0000-4000-8000-000000000210";
const token = `ppsp1.test.${"A".repeat(16)}.${"B".repeat(40)}`;
function search() {
  return parseManualSearchResponse({
    schemaVersion: "place-manual-search.v1",
    searchId,
    status: "FOUND",
    candidates: [
      {
        candidateId: `ms:${searchId}:kakao:123`,
        provider: "KAKAO",
        providerPlaceId: "123",
        placeName: "언덕집",
        categoryName: null,
        categoryGroupCode: null,
        categoryGroupName: null,
        phone: null,
        addressName: "대구 중구 동성로12길 82",
        roadAddressName: null,
        longitude: 128.6,
        latitude: 35.8,
        placeUrl: "https://place.map.kakao.com/123",
        providerRank: 1,
        regionMatch: "NOT_CONSTRAINED",
      },
    ],
    searchProof: token,
    expiresAt: "2026-09-21T12:05:00Z",
  });
}
describe("quality source entries and explicit recovery", () => {
  it("preserves server-authoritative optional manual context without adding source facts", () => {
    const result = search();
    const selection = { rowKey: "pc-1", candidate: result.candidates[0]!, searchProof: token, expiresAt: result.expiresAt!,
      sourceContext: { jobId: searchId, resultRevision: 1, placeContextId: "pc-1" } };
    const request = createPlaceSelectionProofRequest("https://www.instagram.com/p/Test123/", null, [{ origin: "MANUAL", selection }]);
    expect(request.selections).toEqual([{ origin: "MANUAL", candidateId: selection.candidate.candidateId, sourceContext: selection.sourceContext }]);
    for (const bad of [{ jobId: "wrong", resultRevision: 1, placeContextId: "pc-1" },
      { jobId: searchId, resultRevision: Number.MAX_SAFE_INTEGER + 1, placeContextId: "pc-1" },
      { jobId: searchId, resultRevision: 1, placeContextId: "manual-1" }])
      expect(() => createPlaceSelectionProofRequest("https://www.instagram.com/p/Test123/", null, [{ origin: "MANUAL", selection: { ...selection, sourceContext: bad } }])).toThrow();
  });

  it("preserves mixed candidate grades only for the new policy and still validates every candidate", () => {
    const lookup = quality().places[0].lookup;
    const first = { ...lookup.candidates[0], regionMatch: "VERIFIED" };
    const second = { ...first, candidateId: "kc-1-2", providerPlaceId: "987", providerRank: 2,
      placeUrl: "https://place.map.kakao.com/987", regionMatch: "UNVERIFIED" };
    Object.assign(lookup, { regionPolicyVersion: "korean-first-level-region-v1", status: "AMBIGUOUS",
      observedCount: 2, retainedCount: 2, candidates: [first, second] });
    expect(parseQualityLookup(lookup, "$lookup").candidates.map((c) => c.regionMatch)).toEqual(["VERIFIED", "UNVERIFIED"]);
    expect(() => parseQualityLookup({ ...lookup, regionPolicyVersion: "korean-admin-region-v2" }, "$lookup")).toThrow();
    for (const malformed of [
      { ...second, regionMatch: "GUESS" }, { ...second, providerRank: 1 },
      { ...second, latitude: 999 }, { ...second, placeUrl: "https://evil.example/987" },
    ]) expect(() => parseQualityLookup({ ...lookup, candidates: [first, malformed] }, "$lookup")).toThrow();
    expect(() => parseQualityLookup({ ...lookup, observedCount: 3 }, "$lookup")).toThrow();
  });

  it.each(["korean-admin-region-v2", "korean-first-level-region-v1"])("reads %s sync and immutable async results without rewriting their marker", (marker) => {
    const wire = quality();
    const row = wire.places[0];
    row.effectiveRegion = { source: "ADDRESS", displayText: "대구 중구", canonicalFirstLevel: "대구광역시",
      lowerLevelTokens: ["중구"], canonicalProvenance: "ALIAS_TABLE", policyVersion: marker };
    row.regionStatus = "CANONICAL";
    row.lookup.regionPolicyVersion = marker;
    if (row.effectiveRegion) {
      row.effectiveRegion.policyVersion = marker;
      if (marker === "korean-first-level-region-v1") {
        row.effectiveRegion.lowerLevelTokens = [];
        row.effectiveRegion.displayText = row.effectiveRegion.canonicalFirstLevel;
      }
    }
    const before = JSON.stringify(wire);
    const sync = parsePlaceCandidateResolutionResponseV4(wire);
    expect(sync.places[0]!.lookup.regionPolicyVersion).toBe(marker);
    expect(JSON.stringify(wire)).toBe(before);
    const asyncRow = { ...row, ...Object.fromEntries(["placeName", "branchHint", "regionHint", "addressHint", "contextHint"].map((key) =>
      [key, { value: row[key].value, warningCodes: row[key].warningCodes }])) };
    const wrapper = {
      schemaVersion: "extraction-job-selection.v2", profile: "QUALITY_V2",
      result: {
        schemaVersion: "extraction-job-selection.v2", jobId: searchId, resultRevision: 1, expiresAt: "2026-10-07T12:00:00Z",
        source: { platform: "INSTAGRAM", normalizedUrl: "https://www.instagram.com/p/Daegu123/", resolvedContentType: "POST", previewImageUrl: null, title: "게시글", tags: [] },
        places: [asyncRow], saveProof: wire.saveProof, saveProofExpiresAt: wire.saveProof ? "2026-10-07T12:00:00Z" : null, recovery: wire.recovery,
      },
    };
    const frozen = JSON.stringify(wrapper);
    const asyncParsed = parseExtractionJobSelectionV2(wrapper);
    if (asyncParsed.schemaVersion !== "extraction-job-selection.v2") throw new Error("Expected quality result");
    expect(asyncParsed.places[0]!.lookup.regionPolicyVersion).toBe(marker);
    expect(JSON.stringify(wrapper)).toBe(frozen);
    for (const bad of ["future-region-v9", marker === "korean-admin-region-v2" ? "korean-first-level-region-v1" : "korean-admin-region-v2"]) {
      if (!row.effectiveRegion) continue;
      const syncBad = JSON.parse(JSON.stringify(wire)), asyncBad = JSON.parse(JSON.stringify(wrapper));
      syncBad.places[0].effectiveRegion.policyVersion = bad;
      asyncBad.result.places[0].effectiveRegion.policyVersion = bad;
      expect(() => parsePlaceCandidateResolutionResponseV4(syncBad)).toThrow();
      expect(() => parseExtractionJobSelectionV2(asyncBad)).toThrow();
    }
  });
  it("rejects lower administrative constraints on a new named region but keeps address-only identity", () => {
    const wire = quality(), row = wire.places[0];
    row.lookup.regionPolicyVersion = "korean-first-level-region-v1";
    row.effectiveRegion = { source: "ADDRESS", displayText: "대구 중구", canonicalFirstLevel: "대구광역시",
      lowerLevelTokens: ["중구"], canonicalProvenance: "ALIAS_TABLE", policyVersion: "korean-first-level-region-v1" };
    row.regionStatus = "CANONICAL";
    expect(() => parsePlaceCandidateResolutionResponseV4(wire)).toThrow();
    row.identityKind = "ADDRESS_ONLY";
    row.placeName = { value: null, evidence: null, warningCodes: [] };
    row.recovery = wire.recovery = { reason: "NEEDS_USER_INPUT", nextAction: "SELECT" };
    expect(parsePlaceCandidateResolutionResponseV4(wire).places[0]!.identityKind).toBe("ADDRESS_ONLY");
  });

  it("keeps grounded address-only identities nullable and never auto-selects even a single candidate", () => {
    const wire = quality(),
      p = wire.places[0];
    p.identityKind = "ADDRESS_ONLY";
    p.placeName = { value: null, evidence: null, warningCodes: [] };
    p.recovery = { reason: "NEEDS_USER_INPUT", nextAction: "SELECT" };
    wire.recovery = p.recovery;
    const parsed = parsePlaceCandidateResolutionResponseV4(wire),
      view = projectQualityPlaceResolution(parsed);
    expect(parsed.places[0]!.placeName.value).toBeNull();
    expect(view.rows[0]!.state).toBe("NEEDS_CHOICE");
    expect(createInitialCandidateChoices(view.rows)["pc-1"]).toBeNull();
    expect(
      sourceCandidateProofIds(parsed)[
        parsed.places[0]!.lookup.candidates[0]!.candidateId
      ],
    ).toMatch(/^pc-1:kakao:/);
  });
  it("rejects future schema, quote mismatch, missing region policy and invented nullable names", () => {
    for (const mutate of [
      (v: any) => (v.schemaVersion = "instagram-place-candidate-resolution.v5"),
      (v: any) => (v.places[0].placeName.evidence.quote = "다른 장소"),
      (v: any) =>
        (v.places[0].lookup.regionPolicyVersion = "korean-admin-region-v1"),
      (v: any) => (v.places[0].identityKind = "ADDRESS_ONLY"),
    ]) {
      const v = quality();
      mutate(v);
      expect(() => parsePlaceCandidateResolutionResponseV4(v)).toThrow();
    }
  });
  it("reads a quote-free zero-result v2 job without inventing an automatic row or proof", () => {
    const r = parseExtractionJobSelectionV2({
      schemaVersion: "extraction-job-selection.v2",
      profile: "QUALITY_V2",
      result: {
        schemaVersion: "extraction-job-selection.v2",
        jobId: searchId,
        resultRevision: 1,
        expiresAt: "2026-09-22T12:00:00Z",
        source: {
          platform: "INSTAGRAM",
          normalizedUrl: "https://www.instagram.com/p/Daegu123/",
          resolvedContentType: "POST",
          previewImageUrl: null,
          title: "게시글",
          tags: [],
        },
        places: [],
        saveProof: null,
        saveProofExpiresAt: null,
        recovery: { reason: "SOURCE_INCOMPLETE", nextAction: "SEARCH" },
      },
    });
    expect(r.places).toHaveLength(0);
    expect(r.saveProof).toBeNull();
  });
  it("retains accepted rows after provider failure without inventing a search recovery", () => {
    const source = quality().places[0];
    const row = {
      ...source,
      ...Object.fromEntries(["placeName", "branchHint", "regionHint", "addressHint", "contextHint"].map((name) =>
        [name, { value: source[name].value, warningCodes: [] }])),
      lookup: {
        ...source.lookup, status: "FAILED", reasonCode: "KAKAO_UPSTREAM_UNAVAILABLE",
        retryable: true, observedCount: 0, retainedCount: 0, rejectedCount: 0,
        requiresSelection: false, candidates: [],
      },
      recovery: { reason: "NONE", nextAction: "NONE" },
    };
    const result = {
      schemaVersion: "extraction-job-selection.v2", jobId: searchId, resultRevision: 1,
      expiresAt: "2026-09-22T12:00:00Z",
      source: { platform: "INSTAGRAM", normalizedUrl: "https://www.instagram.com/p/Daegu123/", resolvedContentType: "POST", previewImageUrl: null, title: "게시글", tags: [] },
      places: [row], saveProof: null, saveProofExpiresAt: null,
      recovery: { reason: "NONE", nextAction: "NONE" },
    };
    const parsePlaces = (places: unknown[], recovery = result.recovery) => parseExtractionJobSelectionV2({
      schemaVersion: "extraction-job-selection.v2", profile: "QUALITY_V2", result: { ...result, places, recovery },
    });
    const parsed = parsePlaces([row]);
    expect(parsed.places).toHaveLength(1);
    expect(() => parsePlaces([])).toThrow();
    const deadlineRow = { ...row, lookup: { ...row.lookup, status: "NOT_STARTED", reasonCode: null, retryable: false } };
    const deadline = parsePlaces([deadlineRow]);
    if (deadline.schemaVersion !== "extraction-job-selection.v2") throw new Error("Expected quality result");
    expect(deadline.places[0]!.lookup.status).toBe("NOT_STARTED");
    const noCandidateRow = {
      ...row, placeContextId: "pc-2",
      lookup: { ...row.lookup, status: "NO_CANDIDATE", reasonCode: "KAKAO_ZERO_RESULTS", retryable: false },
      recovery: { reason: "NO_CANDIDATE_FOUND", nextAction: "SEARCH" },
    };
    expect(parsePlaces([deadlineRow, noCandidateRow]).places).toHaveLength(2);
    expect(parsePlaces([{ ...noCandidateRow, placeContextId: "pc-1" }], {
      reason: "NO_CANDIDATE_FOUND", nextAction: "SEARCH",
    }).places).toHaveLength(1);
    expect(() => parsePlaces([{ ...noCandidateRow, placeContextId: "pc-1" }])).toThrow();
    const incompleteRow = {
      ...noCandidateRow,
      lookup: { ...row.lookup, status: "SOURCE_INCOMPLETE", reasonCode: "QUERY_TOO_LONG", retryable: false },
      recovery: { reason: "SOURCE_INCOMPLETE", nextAction: "SEARCH" },
    };
    expect(parsePlaces([deadlineRow, incompleteRow], {
      reason: "SOURCE_INCOMPLETE", nextAction: "SEARCH",
    }).places).toHaveLength(2);
    expect(() => parsePlaces([deadlineRow, incompleteRow])).toThrow();
  });
  it("requires explicit confirmation, ignores edited/source-stale results and blocks duplicates/expiry", () => {
    const start = reduceManualSearchDraft(
        createManualSearchDraft("owner:source", "pc-1", "언덕집"),
        { type: "SUBMIT" },
      ),
      result = search();
    const event = {
      type: "RESULT" as const,
      generation: start.generation,
      revision: start.requestRevision,
      result,
    };
    expect(
      reduceManualSearchDraft(start, { ...event, generation: "old-source" }),
    ).toBe(start);
    const edited = reduceManualSearchDraft(start, {
      type: "EDIT",
      query: "다른곳",
    });
    expect(reduceManualSearchDraft(edited, event)).toBe(edited);
    const rows = reduceManualSearchDraft(start, event),
      selected = reduceManualSearchDraft(rows, {
        type: "SELECT",
        candidateId: result.candidates[0]!.candidateId,
      });
    expect(
      confirmManualSearchDraft(
        selected,
        Date.parse("2026-09-21T12:00:00Z"),
        [],
      ),
    ).toBeNull();
    const confirmed = reduceManualSearchDraft(selected, { type: "CONFIRM" });
    expect(
      confirmManualSearchDraft(
        confirmed,
        Date.parse("2026-09-21T12:00:00Z"),
        [],
      )?.candidate.placeName,
    ).toBe("언덕집");
    expect(
      confirmManualSearchDraft(confirmed, Date.parse(result.expiresAt!), []),
    ).toBeNull();
    expect(confirmManualSearchDraft(confirmed, 0, ["123"])).toBeNull();
    expect(
      confirmManualSearchDraft(
        confirmed,
        0,
        Array.from({ length: 10 }, (_, i) => String(i)),
      ),
    ).toBeNull();
  });
  it("maps visible automatic IDs to signed inventory IDs for mixed composition", () => {
    const response = parsePlaceCandidateResolutionResponseV4(quality()),
      rows = projectQualityPlaceResolution(response).rows,
      id = rows[0]!.candidates[0]!.candidateId;
    expect(
      collectRecoverySelections(
        rows,
        { "pc-1": id },
        [],
        sourceCandidateProofIds(response),
      ),
    ).toEqual([
      { origin: "AUTO", candidateId: sourceCandidateProofIds(response)[id] },
    ]);
  });
  it("counts UTF-8 query bytes and retains nonretryable overflow", () => {
    expect(validateManualSearchQuery("a".repeat(512))).not.toBeNull();
    expect(validateManualSearchQuery("a".repeat(513))).toBeNull();
    expect(validateManualSearchQuery("가".repeat(171))).toBeNull();
    const problem = {
      type: "https://pinpop.example/problems/place-manual-search",
      title: "Search result too large",
      status: 502,
      code: "SEARCH_RESULT_TOO_LARGE",
      retryable: false,
    };
    expect(parseManualSearchProblem(problem, 502).retryable).toBe(false);
    expect(() =>
      parseManualSearchProblem({ ...problem, retryable: true }, 502),
    ).toThrow();
    expect(() =>
      parseManualSearchResponse({
        ...search(),
        expiresAt: "2026-02-30T00:00:00Z",
      }),
    ).toThrow();
  });
});
