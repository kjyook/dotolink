import { describe, it, expect } from "vitest";
import wire from "./fixtures/neutral-course-wire.json";
import { parseNeutralCourseDetail, parseNeutralCourseList, parseNeutralScheduleDetail, parseNeutralScheduleList,
  parseNeutralScheduleCalendar, parseNeutralCourseMutationReceipt, parseNeutralCourseProblem,
  buildNeutralCourseMutationRequest, buildNeutralCourseReadRequest, decodeNeutralCourseDetail,
  buildTikTokCourseReadRequest, parseTikTokCourseDetail, parseTikTokCourseList,
  parseTikTokScheduleDetail, parseTikTokScheduleList } from "./neutral";
import { parseSavedPlaceCourseDetail } from "./responses";

describe("neutral course actual Backend wire", () => {
  it("keeps the existing wrappers and ordered UUID/private branches without Kakao codes", () => {
    const course = parseNeutralCourseDetail(wire.detail), epoch = course.dataEpoch;
    expect(course.stops).toHaveLength(4);
    expect(course.stops.map(stop => stop.place?.origin)).toEqual(["NAVER", "NAVER", "NAVER", "USER_CONFIRMED"]);
    expect(course.stops.map(stop => stop.place?.libraryCategory)).toEqual(["CAFE", "FOOD", "OTHER", "OTHER"]);
    const place = course.stops[0]!.place!;
    if (place.origin !== "NAVER") throw Error("expected Naver");
    expect(place.location?.longitude).toBe("126.987388200000000");
    expect(place.category.groupCode).toBeNull();
    expect(parseNeutralScheduleDetail(wire.schedule, epoch).course.courseId).toBe(course.courseId);
    expect(parseNeutralScheduleList(wire.schedules, epoch).items).toHaveLength(1);
    expect(parseNeutralCourseList(wire.courses, epoch).items).toHaveLength(1);
    expect(parseNeutralScheduleCalendar(wire.calendar, epoch).days.reduce((sum, day) => sum + day.scheduleCount, 0)).toBe(1);
    expect(wire.receipts.map(receipt => parseNeutralCourseMutationReceipt(receipt, epoch).action)).toEqual([
      "CREATE_COURSE", "CREATE_SCHEDULE", "UPDATE_COURSE", "UPDATE_SCHEDULE", "DELETE_SCHEDULE", "DELETE_COURSE",
    ]);
    expect(decodeNeutralCourseDetail(JSON.stringify(wire.detail), epoch)).toEqual(course);
    expect(() => parseSavedPlaceCourseDetail(wire.detail)).toThrow();
  });
  it("rejects mixed epochs, row identities, fabricated codes, private provider projection and partial removal", () => {
    const altered = (change: (value: typeof wire.detail) => void) => { const value = JSON.parse(JSON.stringify(wire.detail)) as typeof wire.detail; change(value); return value; };
    expect(() => parseNeutralCourseDetail(wire.detail, "00000000-0000-4000-8000-000000000001")).toThrow();
    expect(() => parseNeutralCourseDetail(altered(v => { v.stops[0]!.cardId = v.stops[1]!.cardId; }))).toThrow();
    expect(() => parseNeutralCourseDetail(altered(v => { Object.assign(v.stops[0]!.place!, { dataEpoch: "00000000-0000-4000-8000-000000000001" }); }))).toThrow();
    expect(() => parseNeutralCourseDetail(altered(v => { Object.assign(v.stops[0]!.place!.category, { groupCode: "CE7" }); }))).toThrow();
    expect(() => parseNeutralCourseDetail(altered(v => { Object.assign(v.stops[3]!.place!, { providerCategoryRaw: "카페" }); }))).toThrow();
    expect(() => parseNeutralCourseDetail(altered(v => { v.stops[0]!.availability = "REMOVED"; }))).toThrow();
    expect(() => decodeNeutralCourseDetail(JSON.stringify(wire.detail).replace('"schemaVersion":', '"dataEpoch":"00000000-0000-4000-8000-000000000001","schemaVersion":'))).toThrow();
  });
  it("sends the negotiated header in the final descriptors and preserves existing PUT/preconditions", () => {
    const header = { "X-PinPop-Place-Contract": "neutral-v2" };
    expect(buildNeutralCourseReadRequest("COURSE", wire.detail.courseId).headers).toEqual(header);
    expect(buildNeutralCourseReadRequest("COURSES", {}).headers).toEqual(header);
    const metadata = { key: "00000000-0000-4000-8000-000000000001", expectedRevision: 1, expectedLinkedScheduleCount: null };
    const request = buildNeutralCourseMutationRequest("UPDATE_COURSE", { name: "내 코스", cardIds: wire.detail.stops.map(stop => stop.cardId) }, metadata, wire.detail.courseId);
    expect(request.method).toBe("PUT"); expect(request.headers).toMatchObject({ ...header, "X-PinPop-Expected-Revision": "1" });
    expect(request.body).toBeInstanceOf(Uint8Array);
    expect(request.headers["Content-Type"]).toBe("application/json");
    for (const action of ["DELETE_COURSE", "DELETE_SCHEDULE"] as const) {
      const deletion = buildNeutralCourseMutationRequest(action, undefined,
        { ...metadata, expectedLinkedScheduleCount: action === "DELETE_COURSE" ? 0 : null },
        action === "DELETE_COURSE" ? wire.detail.courseId : wire.schedule.scheduleId);
      expect(deletion.method).toBe("DELETE");
      expect(deletion).not.toHaveProperty("body");
      expect(deletion.headers).not.toHaveProperty("Content-Type");
      expect(deletion.headers).toMatchObject({ ...header, "Idempotency-Key": metadata.key, "X-PinPop-Expected-Revision": "1" });
      if (action === "DELETE_COURSE") expect(deletion.headers["X-PinPop-Expected-Linked-Schedule-Count"]).toBe("0");
    }
    const creation = buildNeutralCourseMutationRequest("CREATE_COURSE", { name: "내 코스", cardIds: wire.detail.stops.map(stop => stop.cardId) },
      { ...metadata, expectedRevision: null });
    expect(creation.headers["Content-Type"]).toBe("application/json"); expect(creation.body).toBeInstanceOf(Uint8Array);
    for (const [code, status] of [["PLACE_CONTRACT_REQUIRED", 409], ["PLACE_DATA_EPOCH_EXPIRED", 410], ["PLACE_CAPABILITY_UNAVAILABLE", 503]] as const) {
      expect(parseNeutralCourseProblem({ type: "https://pinpop.example/problems/saved-place-course", title: "Saved place course request failed", status, code, retryable: false }).code).toBe(code);
    }
  });
});

it("validates negotiated source summaries without changing stop identity or the legacy contract", () => {
  const schemaVersion = "saved-place-course.tiktok.v1";
  const source = {platform: "TIKTOK", url: "https://www.tiktok.com/@pinpop/video/12345"};
  const thumbnail = {kind: "SOURCE_PREVIEW", url: "https://p16-common-sign.tiktokcdn.com/preview?signature=1"};
  const detail = {...wire.detail, schemaVersion, stops: wire.detail.stops.map((stop, index) => ({
    ...stop, place: stop.place === null ? null : {...stop.place, primarySource: index === 0 ? source : null,
      thumbnail: index === 0 ? thumbnail : stop.place.thumbnail},
  }))};
  const course = parseTikTokCourseDetail(detail);
  expect(course.stops.map(stop => stop.cardId)).toEqual(wire.detail.stops.map(stop => stop.cardId));
  expect(course.stops[0]?.place).toMatchObject({primarySource: source, thumbnail});
  expect(() => parseNeutralCourseDetail(detail)).toThrow();
  const list = {...wire.courses, schemaVersion, items: wire.courses.items.map(row => ({
    ...row, representativeSource: source, representativeThumbnail: thumbnail,
  }))};
  expect(parseTikTokCourseList(list).items[0]?.representativeSource).toEqual(source);
  const schedule = {...wire.schedule, schemaVersion, course: detail};
  expect(parseTikTokScheduleDetail(schedule).course.stops[0]?.place).toMatchObject({primarySource: source});
  expect(parseTikTokScheduleList({...wire.schedules, schemaVersion, items: [schedule]}).items[0]?.course.courseId)
    .toBe(detail.courseId);
  expect(buildTikTokCourseReadRequest("COURSE", detail.courseId).headers["X-PinPop-Source-Contract"]).toBe("tiktok-v1");
  expect(() => parseTikTokCourseList({...list, items: list.items.map(item => ({
    ...item, representativeSource: {...source, url: "https://vt.tiktok.com/code"},
  }))})).toThrow();
});
