import { utf8ByteLength } from "../extraction/code-points";
import {parseNeutralSaveBatchRequest, parseNeutralSourceComparison, parseTikTokSaveBatchRequest,
  parseTikTokSourceComparison, parseTikTokSourceComparisonRequest} from "./neutral-save";

import { describe, it, expect } from "vitest";
import { parsePlaceSourceInformation, sourceInformationNote } from "../place-resolution/source-information";
import { parseMixedSavedPlaceCardBatchRequest } from "./mixed";
import { createSourceInformationComparisonRequest, parseSourceInformationComparison, parseSavedPlaceSourceInformation,
  completeSourceInformationChoices, sameSourceInformation } from "./source-information";
import { createInitialSavedPlaceCardState, startSavedPlaceCardSaveRequest, completeSavedPlaceCardSaveFailure,
  retrySavedPlaceCardSave } from "../saved-place-card-client/state";
import { parseSavedPlaceCardProblem } from "./parse";

const URL = "https://www.instagram.com/p/DemoPlace2X/";
const NEXT = "https://www.instagram.com/p/AnotherPost/";
const KEY = "00000000-0000-4000-8000-000000000210";
const CARD = "00000000-0000-4000-8000-000000000211";
const PROOF = "ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
const ID = "pc-1:kakao:123";
const old = { sourceUrl: URL, summary: "기존 소개", displayTexts: ["작업"] };
const incoming = { sourceUrl: NEXT, summary: "새 소개", displayTexts: ["데이트"] };
const request = createSourceInformationComparisonRequest(NEXT, PROOF, [ID]);
function response(action = "CHOOSE") { return { schemaVersion: "saved-place-source-information-comparison.v1", items: [
  { candidateId: ID, expectedCardId: CARD, expectedRevision: 2, action, existingInformation: old, incomingInformation: incoming },
] }; }
describe("source description comparison and confirmed mixed save", () => {
  it("never preselects a side and compares whole descriptions without source URL", () => {
    const comparison = parseSourceInformationComparison(response(), request);
    expect(completeSourceInformationChoices(comparison, {})).toBeNull();
    expect(completeSourceInformationChoices(comparison, { [ID]: "AUTO" })).toBeNull();
    expect(completeSourceInformationChoices(comparison, { [ID]: "KEEP_EXISTING" })).toEqual([
      { expectedCardId: CARD, expectedRevision: 2, decision: "KEEP_EXISTING" },
    ]);
    expect(sameSourceInformation(old, { ...old, sourceUrl: NEXT })).toBe(true);
    expect(sameSourceInformation({ ...old, displayTexts: ["A", "B"] }, { ...old, displayTexts: ["B", "A"] })).toBe(false);
    for (const delta of [{ expectedCardId: null }, { expectedRevision: 0 }, { expectedRevision: Number.MAX_SAFE_INTEGER + 1 },
      { action: "ATTACH_ONLY" }, { incomingInformation: { ...incoming, sourceUrl: URL } }, { candidateId: "pc-2:kakao:123" }, { ownerId: CARD }]) {
      const wire = response(); Object.assign(wire.items[0]!, delta);
      expect(() => parseSourceInformationComparison(wire, request)).toThrow();
    }
  });
  it("keeps exact Unicode and all accepted text within the largest escaped comparison envelope", () => {
    const info = { sourceUrl: NEXT, summary: "\u0001".repeat(600), displayTexts: Array.from({ length: 5 }, (_, i) => String(i) + "\u0002".repeat(63)) };
    expect(parseSavedPlaceSourceInformation(info)).toEqual(info);
    expect(() => parseSavedPlaceSourceInformation({ ...info, summary: "가".repeat(200) + "a" })).toThrow();
    expect(() => parseSavedPlaceSourceInformation({ ...info, displayTexts: ["\ud800"] })).toThrow();
    expect(() => parseSavedPlaceSourceInformation({ ...info, displayTexts: ["\0"] })).toThrow();
    const ids = Array.from({ length: 10 }, (_, i) => `pc-${i + 1}:kakao:${i}`);
    const all = createSourceInformationComparisonRequest(NEXT, PROOF, ids);
    const wire = { schemaVersion: "saved-place-source-information-comparison.v1", items: ids.map(candidateId => ({
      candidateId, expectedCardId: CARD, expectedRevision: 1, action: "ATTACH_ONLY", existingInformation: { ...info, sourceUrl: URL }, incomingInformation: info,
    })) };
    expect(utf8ByteLength(JSON.stringify(wire))).toBeLessThan(262144);
    expect(parseSourceInformationComparison(wire, all).items).toHaveLength(10);
  });
  it("prefills only accepted row descriptions, using summary first and exact-deduplicated keywords/items otherwise", () => {
    const info = parsePlaceSourceInformation({ summary: null, keywords: ["작업", "콘센트"], mentionedItems: [
      { type: "AMENITY", text: "콘센트" }, { type: "MENU_ITEM", text: "디카페인 커피" },
    ] });
    expect(sourceInformationNote(info)).toBe("작업\n콘센트\n디카페인 커피");
    expect(sourceInformationNote({ ...info!, summary: "해당 장소 요약" })).toBe("해당 장소 요약");
    expect(sourceInformationNote(null)).toBe("");
    for (const value of [undefined, { summary: null, keywords: [], mentionedItems: [] }, { ...info, contextHint: "다른 설명" },
      { ...info, mentionedItems: [{ type: "AMENITY", text: "가".repeat(43) }] }]) expect(() => parsePlaceSourceInformation(value)).toThrow();
  });
  it("deep-freezes all mixed request fields and retries an unknown outcome with the same key/body", () => {
    const input = { url: NEXT, saveProof: PROOF, idempotencyKey: KEY, selections: [
      { origin: "KAKAO_VERIFIED", candidateId: ID, sourceInformationChoice: { expectedCardId: CARD, expectedRevision: 2, decision: "USE_INCOMING" } },
      { origin: "USER_CONFIRMED", draftId: KEY, name: "느린꿈", address: "대구 남구", longitude: "128.000000000000000", latitude: "35.000000000000000", note: "확인한 소개" },
    ] };
    const parsed = parseMixedSavedPlaceCardBatchRequest(input);
    const started = startSavedPlaceCardSaveRequest(createInitialSavedPlaceCardState(), { request: parsed, principalEpoch: 1 });
    const frozen = started.dispatch!.request;
    input.selections[0]!.sourceInformationChoice!.decision = "KEEP_EXISTING";
    expect(JSON.stringify(frozen)).toContain("USE_INCOMING");
    expect(Object.isFrozen(parsed.selections[0])).toBe(true);
    const failed = completeSavedPlaceCardSaveFailure(started.state, started.dispatch!.fence, 1, { kind: "outcome-unknown" });
    const retry = retrySavedPlaceCardSave(failed, { currentPrincipalEpoch: 1, nowEpochMs: 1 });
    expect(retry.dispatch!.request).toBe(frozen);
    expect(() => parseMixedSavedPlaceCardBatchRequest({ ...input, selections: [{ ...input.selections[1], providerPlaceId: "123" }] })).toThrow();
    expect(() => parseMixedSavedPlaceCardBatchRequest({ ...input, selections: [input.selections[0], input.selections[0]] })).toThrow();
  });
  it("treats stale information as terminal and requires a new comparison instead of replaying the choice", () => {
    const problem = parseSavedPlaceCardProblem({ type: "https://pinpop.example/problems/saved-place-card", title: "Saved place information changed",
      status: 409, code: "SAVED_PLACE_CARD_SOURCE_INFORMATION_STALE", retryable: false }, 409);
    const started = startSavedPlaceCardSaveRequest(createInitialSavedPlaceCardState(), { request: { saveProof: PROOF, selectedCandidateIds: [ID], idempotencyKey: KEY }, principalEpoch: 1 });
    const failed = completeSavedPlaceCardSaveFailure(started.state, started.dispatch!.fence, 1, { kind: "saved-place-problem", problem });
    expect(failed.phase).toBe("terminal-failed");
    expect(retrySavedPlaceCardSave(failed, { currentPrincipalEpoch: 1, nowEpochMs: 1 }).dispatch).toBeNull();
  });
});

it("validates TikTok proof-bound save requests and source comparison separately", () => {
  const url = "https://www.tiktok.com/@fixture/photo/12345";
  const saveProof = "ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
  const dataEpoch = "eeeeeeee-eeee-7eee-8eee-eeeeeeeeeeee";
  const card = "11111111-1111-4111-8111-111111111111";
  const request = parseTikTokSourceComparisonRequest({url, saveProof, selectedCandidateIds: ["candidate"], identityChoices: []});
  const batch = {url, saveProof, idempotencyKey: card, selections: [{origin: "NAVER_VERIFIED", candidateId: "candidate",
    sourceInformationChoice: {expectedCardId: card, expectedRevision: 1, decision: "AUTO"}}]};
  expect(parseTikTokSaveBatchRequest(batch)).toEqual(batch);
  expect(() => parseNeutralSaveBatchRequest(batch)).toThrow();
  const row = {candidateId: "candidate", action: "KEEP_EXISTING", expectedCardId: card, expectedRevision: 1,
    existingInformation: {sourceUrl: url, summary: "카페", displayTexts: []}, incomingInformation: null,
    placeId: "11111111-1111-5111-8111-111111111111", identityScheme: "NAVER_LOCAL_PUBLIC_V1"};
  const response = {schemaVersion: "saved-place-source-information-comparison.tiktok.v1", dataEpoch, items: [row]};
  expect(parseTikTokSourceComparison(response, request)).toEqual(response);
  expect(() => parseNeutralSourceComparison(response, request)).toThrow();
  expect(() => parseTikTokSourceComparison({...response, items: [{...row,
    existingInformation: {...row.existingInformation, sourceUrl: "https://vt.tiktok.com/code"}}]}, request)).toThrow();
});
