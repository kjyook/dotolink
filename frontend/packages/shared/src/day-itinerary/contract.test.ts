import { describe, expect, it } from "vitest";
import legacy from "../saved-place-course/fixtures/neutral-course-wire.json";
import { parseNeutralCourseMutationReceipt, parseNeutralScheduleDetail } from "../saved-place-course";
import { DAY_ITINERARY_SCHEMAS as S, DAY_ITINERARY_MAX_BYTES as CAP, buildDayItineraryDetailRequest,
  buildDayItineraryMutationRequest, buildDayRecommendationRequest, decodeDayItineraryDetail, decodeDayItineraryWriteRequest,
  decodeDayItineraryMutationReceipt, decodeDayRecommendationRequest, decodeDayRecommendationResponse,
  parseDayItineraryDetail, parseDayItineraryMutationReceipt, parseDayItineraryWriteRequest,
  parseDayRecommendationRequest, parseDayRecommendationResponse } from "./index";

const epoch = legacy.schedule.dataEpoch;
const other = "00000000-0000-4000-8000-000000000099";
const publicId = "00000000-0000-5000-8000-000000000001";
const proof = "ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA";
const context = { searchId: other, selectionProof: proof, expiresAt: "2026-11-13T10:00:00Z", dataEpoch: epoch };
const stops = legacy.schedule.course.stops.map((stop, i) => ({ cardId: stop.cardId, arrivalTime: `${10 + i}:00`, stayMinutes: 30, travelMinutesToNext: i === 3 ? 0 : 15 }));
const write = { name: "하루 일정", plannedForDate: "2026-11-14", stops };
const schedule = { ...legacy.schedule, startTime: "10:00" };
const detail = { schemaVersion: S.detail, kind: "DAY_ITINERARY", schedule, timetable: { version: 1, stops } };
const receipt = { schemaVersion: S.mutation, dataEpoch: epoch, action: "CREATE_DAY_ITINERARY", result: { courseId: schedule.course.courseId, scheduleId: schedule.scheduleId, revision: 1 } };
const item = { candidateId: "owned-1", source: "OWNED", cardId: stops[0]!.cardId, publicPlaceId: null,
  name: "동네 책방", address: null, category: "OTHER", coordinate: null, reason: "책을 읽으며 쉬기 좋아요", businessHoursStatus: "UNCONFIRMED", naverCandidate: null, searchContextId: null };
const response = { schemaVersion: S.recommendation, dataEpoch: epoch, status: "READY", kind: "DAY_ITINERARY", scope: "MY_PLACES",
  items: [item], timetable: { startTime: "10:00", endTime: "18:00", stops: [{ candidateId: item.candidateId, arrivalTime: "10:00", stayMinutes: 60, travelMinutesToNext: 0 }] }, issues: [], searchContexts: [] };
const naver = { candidateId: "naver-1", sourceEntryId: null, name: "헤이트커피", providerCategoryRaw: null, libraryCategory: "OTHER", categoryPolicyVersion: "saved-place-library-category.v2",
  roadAddress: "대구 중구 교동", lotAddress: null, regionMatch: "MATCHED", floorUnitMatch: { floor: "NOT_CONSTRAINED", unit: "NOT_CONSTRAINED" },
  coordinate: { lat: 35.87, lng: 128.6, kind: "NAVER_POI" }, externalAlias: null, websiteUrl: null, observedPlaceUrl: null,
  savedCardId: null, identitySelection: "NEW", identityOptions: [], mapAction: { provider: "NAVER", mode: "SEARCH", provenance: "NAME_ADDRESS", url: "https://map.naver.com/p/search/" + encodeURIComponent("헤이트커피 대구 중구 교동") },
  evidenceKind: "NAVER_LOCAL", observationDigest: "a".repeat(64), rightsProfileId: "naver-place-v1", dataEpoch: epoch, placeId: publicId, identityScheme: "NAVER_LOCAL_PUBLIC_V1", mapActionEvidenceKind: "NAVER_LOCAL" };
const externalItem = { ...item, candidateId: naver.candidateId, source: "NAVER", cardId: null, publicPlaceId: publicId, name: naver.name,
  address: naver.roadAddress, coordinate: naver.coordinate, naverCandidate: naver, searchContextId: context.searchId };

describe("day recommendation wire", () => {
  it("supports saved preferences with an empty query and no forced category or date", () => {
    expect(parseDayRecommendationRequest({ query: "", scope: "MY_PLACES" })).toEqual({ query: "", scope: "MY_PLACES", allowExternal: false, intent: "AUTO" });
    const request = buildDayRecommendationRequest({ query: "점심 먹고 책방 가기", scope: "ALL_PLACES", intent: "DAY_ITINERARY", startTime: "10:00", endTime: "18:00" });
    expect(request).toMatchObject({ path: "/api/v2/recommendations", method: "POST" });
    expect(decodeDayRecommendationRequest(request.body).intent).toBe("DAY_ITINERARY");
  });
  it("reuses owned, public and Naver confirmations with existing identity choice and search context", () => {
    const request = { query: "이 장소들로 하루 일정", scope: "MY_PLACES", allowExternal: true,
      confirmedPlaces: [{ source: "OWNED", cardId: stops[0]!.cardId }, { source: "PUBLIC_DB", publicPlaceId: publicId },
        { source: "NAVER", searchContextId: context.searchId, candidateId: naver.candidateId, identityChoice: { kind: "NEW" } }], confirmedSearchContexts: [context] };
    expect(parseDayRecommendationRequest(request).confirmedPlaces).toEqual(request.confirmedPlaces);
    expect(() => parseDayRecommendationRequest({ ...request, allowExternal: false })).toThrow();
    expect(() => parseDayRecommendationRequest({ ...request, confirmedSearchContexts: [] })).toThrow();
    expect(() => parseDayRecommendationRequest({ ...request, confirmedSearchContexts: [context, context] })).toThrow();
    expect(() => parseDayRecommendationRequest({ ...request, confirmedPlaces: [request.confirmedPlaces[0], request.confirmedPlaces[0]] })).toThrow();
  });
  it.each([
    { query: "x".repeat(501) }, { query: "\ud800" }, { region: "x".repeat(81) }, { category: "CAFE" }, { intent: "PLACE" },
    { startTime: "24:00" }, { startTime: "18:00", endTime: "10:00" }, { plannedForDate: "2026-02-29" },
    { allowExternal: "true" }, { confirmedPlaces: null }, { confirmedSearchContexts: null },
  ])("rejects unsupported recommendation input %j", patch => {
    expect(() => parseDayRecommendationRequest({ query: "하루", scope: "MY_PLACES", ...patch })).toThrow();
  });
  it("parses complete day and place results while retaining unconfirmed business hours", () => {
    const expected = { dataEpoch: epoch, scope: "MY_PLACES", allowExternal: false } as const;
    expect(decodeDayRecommendationResponse(JSON.stringify(response), expected)).toEqual(response);
    expect(parseDayRecommendationResponse({ ...response, kind: "PLACE", timetable: null }, expected).timetable).toBeNull();
    expect(() => parseDayRecommendationResponse(response, { dataEpoch: other })).toThrow();
    expect(() => parseDayRecommendationResponse(response, { scope: "ALL_PLACES" })).toThrow();
  });
  it("represents empty, choice-required and incomplete day drafts without calling them READY", () => {
    expect(parseDayRecommendationResponse({ ...response, status: "EMPTY", items: [], timetable: null }).status).toBe("EMPTY");
    const issue = { code: "REGION_REQUIRED", message: "지역을 알려주세요", candidateIds: [] };
    expect(parseDayRecommendationResponse({ ...response, status: "NEEDS_INPUT", items: [], timetable: null, issues: [issue] }).status).toBe("NEEDS_INPUT");
    const partial = { ...response, status: "PARTIAL", timetable: { startTime: null, endTime: null, stops: [{ candidateId: item.candidateId, arrivalTime: null, stayMinutes: null, travelMinutesToNext: null }] } };
    expect(parseDayRecommendationResponse(partial).timetable?.stops[0]!.arrivalTime).toBeNull();
    expect(() => parseDayRecommendationResponse({ ...partial, status: "READY" })).toThrow();
    expect(() => parseDayRecommendationResponse({ ...response, timetable: null })).toThrow();
    expect(() => parseDayRecommendationResponse({ ...response, issues: [issue] })).toThrow();
    expect(() => parseDayRecommendationResponse({ ...response, status: "PARTIAL", items: [], timetable: null })).toThrow();
  });
  it("reuses the Naver public candidate and binds its epoch and inventory context", () => {
    const value = { ...response, kind: "PLACE", scope: "ALL_PLACES", items: [externalItem], timetable: null, searchContexts: [context] };
    expect(decodeDayRecommendationResponse(JSON.stringify(value)).items[0]!.naverCandidate?.placeId).toBe(publicId);
    expect(() => parseDayRecommendationResponse({ ...value, searchContexts: [] })).toThrow();
    expect(() => parseDayRecommendationResponse({ ...value, searchContexts: [{ ...context, dataEpoch: other }] })).toThrow();
    expect(() => parseDayRecommendationResponse({ ...value, items: [{ ...externalItem, naverCandidate: { ...naver, dataEpoch: other } }] })).toThrow();
    expect(() => parseDayRecommendationResponse({ ...value, items: [{ ...externalItem, naverCandidate: { kind: "ADDRESS", coordinate: naver.coordinate } }] })).toThrow();
    expect(() => parseDayRecommendationResponse({ ...value, scope: "MY_PLACES" }, { allowExternal: false })).toThrow();
    expect(parseDayRecommendationResponse({ ...value, scope: "MY_PLACES" }, { allowExternal: true }).items).toHaveLength(1);
    const publicItem = { ...item, source: "PUBLIC_DB", cardId: null, publicPlaceId: publicId };
    expect(parseDayRecommendationResponse({ ...value, items: [publicItem], searchContexts: [] }).items[0]!.source).toBe("PUBLIC_DB");
  });
  it("rejects foreign IDs, duplicates, invalid ranges and fabricated response fields", () => {
    for (const patch of [ { status: "UNKNOWN" }, { items: [item, item] }, { businessHoursVerified: true },
      { timetable: { ...response.timetable, stops: [{ ...response.timetable.stops[0], candidateId: "foreign" }] } },
      { timetable: { ...response.timetable, stops: [{ ...response.timetable.stops[0], arrivalTime: "17:30" }] } },
      { items: [{ ...item, source: "KAKAO" }] }, { items: [{ ...item, cardId: null }] },
      { items: [{ ...item, reason: "x".repeat(201) }] } ]) expect(() => parseDayRecommendationResponse({ ...response, ...patch })).toThrow();
  });
});

describe("day itinerary wire and legacy compatibility", () => {
  it("builds atomic create/update descriptors with the existing idempotency and revision headers", () => {
    const create = buildDayItineraryMutationRequest("CREATE_DAY_ITINERARY", write, { key: other, expectedRevision: null });
    expect(create).toMatchObject({ path: "/api/v1/day-itineraries", method: "POST", headers: { "X-PinPop-Place-Contract": "neutral-v2", "Idempotency-Key": other } });
    expect(decodeDayItineraryWriteRequest(create.body)).toEqual(write);
    const update = buildDayItineraryMutationRequest("UPDATE_DAY_ITINERARY", write, { key: other, expectedRevision: 3 }, schedule.scheduleId);
    expect(update.headers["X-PinPop-Expected-Revision"]).toBe("3");
    expect(update.path).toBe("/api/v1/day-itineraries/" + schedule.scheduleId);
    expect(() => buildDayItineraryMutationRequest("UPDATE_DAY_ITINERARY", write, { key: other, expectedRevision: null }, schedule.scheduleId)).toThrow();
    expect(() => buildDayItineraryMutationRequest("CREATE_DAY_ITINERARY", write, { key: other, expectedRevision: null }, schedule.scheduleId)).toThrow();
  });
  it("reopens the saved timetable with course order, removed placeholders and opt-in projection", () => {
    expect(decodeDayItineraryDetail(JSON.stringify(detail), epoch, schedule.scheduleId).timetable?.stops).toEqual(stops);
    expect(buildDayItineraryDetailRequest(schedule.scheduleId).path).toBe(`/api/v1/saved-place-schedules/${schedule.scheduleId}?projection=day-itinerary-v1`);
    const removed = { ...schedule, course: { ...schedule.course, canSchedule: false,
      stops: schedule.course.stops.map((stop, i) => i === 0 ? { ...stop, availability: "REMOVED", place: null } : stop) } };
    expect(parseDayItineraryDetail({ ...detail, schedule: removed }).timetable?.stops).toEqual(stops);
    expect(parseDayItineraryDetail({ ...detail, kind: "REUSABLE", timetable: null }).timetable).toBeNull();
    expect(parseNeutralScheduleDetail(legacy.schedule)).toEqual(legacy.schedule);
    for (const old of legacy.receipts) expect(parseNeutralCourseMutationReceipt(old).action).toBe(old.action);
    expect(() => parseNeutralScheduleDetail(detail)).toThrow();
    expect(() => parseNeutralCourseMutationReceipt(receipt)).toThrow();
  });
  it("binds receipts to the epoch, action and actual saved IDs/revision", () => {
    expect(decodeDayItineraryMutationReceipt(JSON.stringify(receipt), epoch, { action: "CREATE_DAY_ITINERARY", scheduleId: schedule.scheduleId, revision: 1 })).toEqual(receipt);
    expect(parseDayItineraryMutationReceipt({ ...receipt, action: "UPDATE_DAY_ITINERARY", result: { ...receipt.result, revision: 2 } }).result.revision).toBe(2);
    expect(() => parseDayItineraryMutationReceipt(receipt, other)).toThrow();
    expect(() => parseDayItineraryMutationReceipt(receipt, epoch, { scheduleId: other })).toThrow();
    expect(() => parseDayItineraryMutationReceipt({ ...receipt, result: { ...receipt.result, revision: 2 } })).toThrow();
    expect(() => parseDayItineraryMutationReceipt({ ...receipt, action: "CREATE_COURSE" })).toThrow();
  });
  it("rejects invalid saves and inconsistent stored timetable projections", () => {
    for (const replacement of [[], [stops[0], stops[0]], [{ ...stops[0], arrivalTime: null }], [{ ...stops[0], arrivalTime: "23:50", travelMinutesToNext: 0 }],
      [{ ...stops[0], stayMinutes: 0, travelMinutesToNext: 0 }], [{ ...stops[0], stayMinutes: 1.5, travelMinutesToNext: 0 }],
      [{ ...stops[0], travelMinutesToNext: 1 }], [stops[0], { ...stops[1], arrivalTime: "10:20", travelMinutesToNext: 0 }]]) {
      expect(() => parseDayItineraryWriteRequest({ ...write, stops: replacement })).toThrow();
    }
    expect(() => parseDayItineraryDetail({ ...detail, timetable: { version: 1, stops: [...stops].reverse() } })).toThrow();
    expect(() => parseDayItineraryDetail({ ...detail, schedule: { ...schedule, startTime: "10:01" } })).toThrow();
    expect(() => parseDayItineraryDetail({ ...detail, kind: "REUSABLE" })).toThrow();
  });
  it("keeps bounded fatal UTF-8 and duplicate-member decoding for every new wire", () => {
    expect(() => decodeDayItineraryWriteRequest('{"name":"a","name":"b"}')).toThrow();
    expect(() => decodeDayRecommendationRequest('{"query":"x","scope":"MY_PLACES","scope":"ALL_PLACES"}')).toThrow();
    expect(() => decodeDayRecommendationResponse(new Uint8Array([0xff]))).toThrow();
    expect(() => decodeDayRecommendationResponse("\ufeff" + JSON.stringify(response))).toThrow();
    expect(() => decodeDayRecommendationResponse(" ".repeat(CAP.recommendationResponse + 1))).toThrow();
    expect(() => decodeDayItineraryWriteRequest(" ".repeat(CAP.mutation + 1))).toThrow();
  });
});
