import { describe, expect, it } from "vitest";
import { createUserConfirmedDraft, reduceUserConfirmedDraft, confirmedDraftValue, parseUserConfirmedPlace,
  parseAddressSearchResponse, isConfirmedCoordinate, projectUserConfirmedRows, privateCandidateId } from "./user-confirmed";
const id = "a3206f54-e6dc-4373-a994-a99c74a49c4e";
const response = { schemaVersion: "place-address-search.v1", searchId: id, status: "FOUND",
  locations: [{ locationId: `as:${id}:0`, address: "대구 남구 테스트로 12", longitude: "128.100000000000000", latitude: "35.200000000000000" }] };
describe("explicit personal place confirmation", () => {
  it("does not confirm a singleton geocode or initial center, invalidates on address edits and ignores stale lookup", () => {
    let state = createUserConfirmedDraft(id, "느린꿈", "대구 남구 테스트로 12", "작업하기 좋은 공간");
    state = reduceUserConfirmedDraft(state, { type: "SEARCH" });
    state = reduceUserConfirmedDraft(state, { type: "RESULT", revision: state.revision, result: parseAddressSearchResponse(response) });
    expect(state.pin).toBeNull(); expect(confirmedDraftValue(state)).toBeNull();
    state = reduceUserConfirmedDraft(state, { type: "SELECT_LOCATION", locationId: response.locations[0]!.locationId });
    expect(confirmedDraftValue(state)).toBeNull();
    state = reduceUserConfirmedDraft(state, { type: "CONFIRM_PIN" });
    state = reduceUserConfirmedDraft(state, { type: "CONFIRM" });
    expect(state.confirming).toBe(true);
    expect(confirmedDraftValue(state)).toMatchObject({ origin: "USER_CONFIRMED", name: "느린꿈", note: "작업하기 좋은 공간" });
    state = reduceUserConfirmedDraft(state, { type: "EDIT", field: "note", value: "수정 메모" });
    expect(state.confirming).toBe(false); expect(state.pinConfirmed).toBe(true);
    const revision = state.revision;
    state = reduceUserConfirmedDraft(state, { type: "EDIT", field: "address", value: "다른 주소" });
    expect(state.pin).toBeNull(); expect(state.locations).toEqual([]);
    expect(reduceUserConfirmedDraft(state, { type: "RESULT", revision, result: parseAddressSearchResponse(response) })).toBe(state);
  });
  it("rejects signed/provider fields, byte overflow, controls, malformed Unicode and noncanonical/out-of-range coordinates", () => {
    const value = { origin: "USER_CONFIRMED", draftId: id, name: "가".repeat(341) + "a", address: "도로 주소",
      longitude: "180.000000000000000", latitude: "-90.000000000000000", note: "가".repeat(1365) + "a" };
    expect(parseUserConfirmedPlace(value).note).toBe(value.note);
    for (const delta of [{ name: value.name + "a" }, { note: value.note + "a" }, { provider: "KAKAO" }, { note: "a\tb" },
      { address: "\ud800" }, { longitude: "180.000000000000001" }, { latitude: "-0.000000000000000" }, { longitude: "01.000000000000000" }])
      expect(() => parseUserConfirmedPlace({ ...value, ...delta })).toThrow();
    expect(parseUserConfirmedPlace({ ...value, note: "줄1\n줄2" }).note).toBe("줄1\n줄2");
    expect(parseUserConfirmedPlace({ ...value, note: "\n \n" }).note).toBeNull();
    expect(isConfirmedCoordinate("90.000000000000001", 90)).toBe(false);
  });
  it("requires exact source-free geocode envelopes and explicit map selection", () => {
    expect(parseAddressSearchResponse(response).locations).toHaveLength(1);
    expect(() => parseAddressSearchResponse({ ...response, locations: [] })).toThrow();
    expect(() => parseAddressSearchResponse({ ...response, locations: [{ ...response.locations[0], providerPlaceId: "1" }] })).toThrow();
    let state = createUserConfirmedDraft(id, "내 장소", "주소", "");
    state = reduceUserConfirmedDraft(state, { type: "MAP_PIN", longitude: 128, latitude: 35 });
    expect(state.pinConfirmed).toBe(false); expect(state.confirming).toBe(false);
    expect(reduceUserConfirmedDraft(state, { type: "MAP_PIN", longitude: Infinity, latitude: 35 })).toBe(state);
  });
});

it("projects private choices without provider URL, verified region or inherited Caption context", () => {
  const place = parseUserConfirmedPlace({ origin: "USER_CONFIRMED", draftId: id, name: "느린꿈", address: "사용자가 확인한 주소", longitude: "128.000000000000000", latitude: "35.000000000000000", note: "개인 메모" });
  const original = { placeContextId: "pc-1", captionPlaceName: "원래 상호", addressHint: "게시글 주소", state: "UNRESOLVED" as const, retryable: false, candidates: [] };
  const rows = projectUserConfirmedRows([original], [{ rowKey: "pc-1", place }, { rowKey: "private-row", place: { ...place, draftId: "b3206f54-e6dc-4373-a994-a99c74a49c4e" } }]);
  expect(rows).toHaveLength(2);
  expect(rows[0]).toMatchObject({ captionPlaceName: "느린꿈", addressHint: null, candidates: [{ provider: "USER_CONFIRMED", candidateId: privateCandidateId(place), placeUrl: null, isRegionVerified: false }] });
  expect(rows[1]?.placeContextId).toBe("private-row");
  expect(original.candidates).toEqual([]);
  expect(JSON.stringify(rows)).not.toContain("개인 메모");
});
