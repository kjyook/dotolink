import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import * as C from "./index";

// Synthetic cross-language fixtures; no production owner, provider request or storage.
type Fixture = Record<string, any>;
const fixture = (file: string): Fixture => JSON.parse(readFileSync(new URL("./fixtures/" + file, import.meta.url), { encoding: "utf8" })) as Fixture;
const data = fixture("contract-v1.json"), golden = fixture("digest-golden-v1.json");
const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T;
const bytes = C.savedPlaceCourseUtf8Bytes;
const hash = (value: Uint8Array): string => createHash("sha256").update(value).digest("hex");
const reject = (call: () => unknown): void => { expect(call).toThrow(C.SavedPlaceCourseContractViolation); };
const courseBody = () => ({ name: "성수 코스", cardIds: data.cards as string[] });
const scheduleBody = () => ({ courseId: data.course.courseId as string, expectedCourseRevision: 2, plannedForDate: "2026-10-09" });

describe("manual course request contract", () => {
  it("normalizes ECMAScript trim without changing internal Unicode, spaces or input", () => {
    const input = { name: "\ufeff\u00a0  성수  / ☕ \u2029", cardIds: [...data.cards] };
    const before = clone(input), output = C.parseSavedPlaceCourseWriteRequest(input);
    expect(output.name).toBe("성수  / ☕"); expect(input).toEqual(before);
    input.cardIds.reverse(); expect(output.cardIds).toEqual(before.cardIds);
    expect(C.parseSavedPlaceCourseWriteRequest({ ...courseBody(), name: "😀".repeat(80) }).name).toHaveLength(160);
  });
  it.each(["", " \t\n", "x".repeat(81), "😀".repeat(81), "a\u0000b", "a\u0001b", "a\u007fb", "\ud800", "\udc00", null, 12, true])("rejects invalid name %j", value => {
    reject(() => C.parseSavedPlaceCourseWriteRequest({ ...courseBody(), name: value }));
  });
  it.each([[], Array(11).fill(data.cards[0]), [data.cards[0], data.cards[0]], ["not-uuid"], [data.cards[0].toUpperCase().replace("000000000101", "ABCDEFABCDEF")], [null], Array(2)].map(value => ({ value }))) ("rejects invalid membership %j", ({ value }) => {
    reject(() => C.parseSavedPlaceCourseWriteRequest({ ...courseBody(), cardIds: value }));
  });
  it.each(["memo", "userId", "expectedRevision", "Idempotency-Key"]) ("rejects extra business field %s", field => {
    reject(() => C.parseSavedPlaceCourseWriteRequest({ ...courseBody(), [field]: "private" }));
  });
  it.each(["0001-01-01", "1600-02-29", "2000-02-29", "9999-12-31"]) ("accepts real finite date %s without a clock-dependent business check", plannedForDate => {
    expect(C.parseSavedPlaceScheduleCreateRequest({ ...scheduleBody(), plannedForDate }).plannedForDate).toBe(plannedForDate);
  });
  it.each(["0000-01-01", "10000-01-01", "1900-02-29", "2026-02-29", "2026-04-31", "2026-1-01", "2026-01-00", "2026-13-01", "2026-01-01T00:00:00Z", null]) ("rejects malformed date %j", plannedForDate => {
    reject(() => C.parseSavedPlaceScheduleCreateRequest({ ...scheduleBody(), plannedForDate }));
  });
  it("omission/null canonicalize to no time; PUT omission clears, explicit midnight remains a value", () => {
    expect(C.parseSavedPlaceScheduleCreateRequest(scheduleBody()).startTime).toBeNull();
    expect(C.parseSavedPlaceScheduleCreateRequest({ ...scheduleBody(), startTime: null }).startTime).toBeNull();
    expect(C.parseSavedPlaceScheduleUpdateRequest({ plannedForDate: "2026-10-09" }).startTime).toBeNull();
    for (const startTime of ["00:00", "23:59"]) expect(C.parseSavedPlaceScheduleCreateRequest({ ...scheduleBody(), startTime }).startTime).toBe(startTime);
  });
  it.each(["", "24:00", "12:00:00", "1:00", "12:60", " 12:00", "12:00 ", 0, false, undefined])("rejects present invalid time %j", startTime => {
    reject(() => C.parseSavedPlaceScheduleUpdateRequest({ plannedForDate: "2026-10-09", startTime }));
  });
  it.each([0, -1, -0, 1.5, "1", true, Number.MAX_SAFE_INTEGER + 1])("rejects invalid revision %j", expectedCourseRevision => {
    reject(() => C.parseSavedPlaceScheduleCreateRequest({ ...scheduleBody(), expectedCourseRevision }));
  });
  it("accepts the safe bound and shapes REMOVED membership reorder for Backend business validation", () => {
    expect(C.parseSavedPlaceScheduleCreateRequest({ ...scheduleBody(), expectedCourseRevision: Number.MAX_SAFE_INTEGER }).expectedCourseRevision).toBe(Number.MAX_SAFE_INTEGER);
    const request = C.parseSavedPlaceCourseWriteRequest({ name: "순서 수정", cardIds: [data.cards[2], data.cards[0]] });
    expect(request.cardIds).toEqual([data.cards[2], data.cards[0]]);
  });
});

describe("request carrier bounds", () => {
  it("rejects duplicate decoded JSON keys and trailing documents", () => {
    for (const body of ['{"name":"x","name":"y"}', '{"name":"x","\\u006eame":"y"}', '{}{}', '{', '[1.0]', '[1e0]', '[9007199254740992]', '[-0]']) reject(() => C.decodeSavedPlaceCourseJson(body, "request"));
  });
  it.each([[0xef,0xbb,0xbf,0x7b,0x7d], [0xc0,0xaf], [0xed,0xa0,0x80], [0xe2,0x82], [0xf4,0x90,0x80,0x80]].map(value => ({ value }))) ("rejects invalid UTF-8/BOM %j", ({ value }) => {
    reject(() => C.decodeSavedPlaceCourseJson(Uint8Array.from(value), "request"));
  });
  it("bounds actual UTF-8 bytes without truncating", () => {
    expect(C.decodeSavedPlaceCourseJson(" ".repeat(4094) + "{}", "request")).toEqual({});
    expect(() => C.decodeSavedPlaceCourseJson(" ".repeat(4095) + "{}", "request")).toThrow();
    expect(C.savedPlaceCourseUtf8Bytes("😀")).toEqual(Uint8Array.from([0xf0,0x9f,0x98,0x80]));
    for (const kind of ["receipt", "problem", "calendar"] as const) reject(() => C.decodeSavedPlaceCourseJson(" ".repeat(4095) + "{}", kind));
    reject(() => C.decodeSavedPlaceCourseJson(" ".repeat(4 * 1024 * 1024) + "{}", "success"));
  });
  it("decodes escaped strings, canonical integers and an exact request", () => {
    const json = JSON.stringify({ ...courseBody(), name: "카페 / ☕" }).replace("/", "\\/");
    expect(C.parseSavedPlaceCourseWriteRequest(C.decodeSavedPlaceCourseJson(json, "request")).name).toBe("카페 / ☕");
    reject(() => C.decodeSavedPlaceCourseJson('"\\ud800"', "request"));
  });
  it.each(["limit=0", "limit=51", "limit=01", "limit=1.0", "limit=", "limit=1&limit=2", "LIMIT=2", "limit=%FF", "x=1", "=1", "limit", "cursor=AB"]) ("rejects bad course query %s", raw => {
    reject(() => C.parseSavedPlaceCourseListQuery(C.parseSavedPlaceCourseRawQuery(raw)));
  });
  it("uses closed list/calendar fields and byte-bounded raw queries", () => {
    expect(C.parseSavedPlaceCourseListQuery({})).toEqual({ cursor: null, limit: 20 });
    expect(C.parseSavedPlaceScheduleListQuery(C.parseSavedPlaceCourseRawQuery("plannedForDate=0001-01-01&limit=50"))).toEqual({ plannedForDate: "0001-01-01", cursor: null, limit: 50 });
    expect(C.parseSavedPlaceScheduleCalendarQuery({ weekStart: "0001-01-01" })).toEqual({ weekStart: "0001-01-01" });
    reject(() => C.parseSavedPlaceScheduleCalendarQuery({ weekStart: "9999-12-27" }));
    reject(() => C.parseSavedPlaceScheduleCalendarQuery({ weekStart: "2026-10-06" }));
    reject(() => C.parseSavedPlaceCourseRawQuery("x=" + "😀".repeat(512)));
  });
  it("round-trips singleton headers for all six actions", () => {
    for (const row of golden.mutations) {
      const headers = C.buildSavedPlaceCourseMutationHeaders(row.input.action, row.input.metadata);
      expect(C.parseSavedPlaceCourseMutationHeaders(row.input.action, Object.entries(headers))).toEqual(row.input.metadata);
    }
  });
  it("distinguishes absent preconditions and malformed metadata", () => {
    try { C.parseSavedPlaceCourseMutationHeaders("DELETE_COURSE", [["Idempotency-Key", data.key]]); throw new Error("expected rejection"); }
    catch (error) { expect(error).toBeInstanceOf(C.SavedPlaceCourseContractViolation); expect((error as C.SavedPlaceCourseContractViolation).code).toBe("COURSE_PRECONDITION_REQUIRED"); }
    for (const invalid of ["01", "+1", "1.0", "1e0", "9007199254740992", " 1", ""]) {
      reject(() => C.parseSavedPlaceCourseMutationHeaders("DELETE_COURSE", [["Idempotency-Key",data.key],["X-PinPop-Expected-Revision",invalid],["X-PinPop-Expected-Linked-Schedule-Count","0"]]));
    }
    for (const invalid of ["01", "-1", "-0", "0.0", "9007199254740992", "0,0"]) {
      reject(() => C.parseSavedPlaceCourseMutationHeaders("DELETE_COURSE", [["Idempotency-Key",data.key],["X-PinPop-Expected-Revision","1"],["X-PinPop-Expected-Linked-Schedule-Count",invalid]]));
    }
    const valid: readonly (readonly [string,string])[] = [["Idempotency-Key",data.key],["X-PinPop-Expected-Revision","1"],["X-PinPop-Expected-Linked-Schedule-Count","0"]];
    expect(C.parseSavedPlaceCourseMutationHeaders("DELETE_COURSE", valid)?.expectedLinkedScheduleCount).toBe(0);
    for (const [name,value] of [["Idempotency-Key",data.key],["If-Match","*"],["X-PinPop-Expected-Revision","01"],["X-PinPop-Expected-Linked-Schedule-Count","0,0"]] as const) reject(() => C.parseSavedPlaceCourseMutationHeaders("DELETE_COURSE", [...valid,[name,value]]));
    reject(() => C.parseSavedPlaceCourseMutationHeaders(null, [["Idempotency-Key", data.key]]));
    reject(() => C.parseSavedPlaceCourseMutationHeaders("CREATE_SCHEDULE", [["Idempotency-Key",data.key],["X-PinPop-Expected-Revision","1"]]));
    for (const invalid of [data.key.toUpperCase().replace("40000000", "ABCDEF00"), " " + data.key, data.key + "," + data.key, data.key.replace("-8000-","-7000-")]) reject(() => C.parseSavedPlaceCourseMutationHeaders("CREATE_COURSE", [["Idempotency-Key", invalid]]));
  });
});

describe("current projection, independent schedule identity and closed receipts", () => {
  it("reads a course with current Kakao/personal projection and a REMOVED placeholder", () => {
    const course = C.decodeSavedPlaceCourseDetail(JSON.stringify(data.course), data.course.courseId);
    expect(course.canSchedule).toBe(false); expect(course.stops[2]?.place).toBeNull();
    expect(course.stops[1]?.place?.address.kind).toBe("USER_CONFIRMED");
    expect(C.decodeSavedPlaceCourseList(JSON.stringify(data.courses))).toEqual(data.courses);
    const reordered = clone(data.course); reordered.stops = [reordered.stops[2],reordered.stops[0],reordered.stops[1]].map((stop: Fixture,ordinal: number) => ({...stop,ordinal}));
    expect(C.parseSavedPlaceCourseDetail(reordered).stops[0]?.availability).toBe("REMOVED");
  });
  it("keeps four duplicate business schedules as four rows, including two null times", () => {
    const response = C.decodeSavedPlaceScheduleList(JSON.stringify(data.schedules));
    expect(response.items).toHaveLength(4); expect(new Set(response.items.map(item => item.scheduleId)).size).toBe(4);
    expect(response.items.map(item => item.startTime)).toEqual(["00:00","00:00",null,null]);
    const past = { ...data.schedules.items[0], plannedForDate: "0001-01-01" };
    expect(C.parseSavedPlaceScheduleDetail(past).plannedForDate).toBe("0001-01-01");
  });
  it("rejects duplicate identity, mismatched date and broken nullable keyset order", () => {
    const duplicate = clone(data.schedules); duplicate.items[1].scheduleId = duplicate.items[0].scheduleId;
    reject(() => C.parseSavedPlaceScheduleList(duplicate));
    const order = clone(data.schedules); order.items.reverse(); reject(() => C.parseSavedPlaceScheduleList(order));
    reject(() => C.parseSavedPlaceScheduleList({ ...data.schedules, plannedForDate: "2026-10-10" }));
    reject(() => C.parseSavedPlaceScheduleDetail(data.schedules.items[0],data.schedules.items[1].scheduleId));
  });
  it.each(["ordinal", "cardId", "availability", "place", "canSchedule", "name", "revision", "audit", "address", "category", "personal", "thumbnail", "field"]) ("rejects malformed projection %s", kind => {
    const value = clone(data.course);
    if (kind === "ordinal") value.stops[0].ordinal=1;
    if (kind === "cardId") value.stops[1].cardId=value.stops[0].cardId;
    if (kind === "availability") value.stops[2].availability="UNKNOWN";
    if (kind === "place") value.stops[2].place=value.stops[0].place;
    if (kind === "canSchedule") value.canSchedule=true;
    if (kind === "name") value.name=" " + value.name;
    if (kind === "revision") value.revision=Number.MAX_SAFE_INTEGER+1;
    if (kind === "audit") value.updatedAt="0001-01-01T00:00:00.000000Z";
    if (kind === "address") value.stops[0].place.address.displayLabel="other";
    if (kind === "category") value.stops[0].place.category.groupName="other";
    if (kind === "personal") value.stops[1].place.address.road="invented";
    if (kind === "thumbnail") value.stops[0].place.thumbnail.url="https://evil.example/image.jpg";
    if (kind === "field") value.memo="private";
    reject(() => C.parseSavedPlaceCourseDetail(value));
  });
  it("applies inherited projection byte bounds and response identity", () => {
    for (const value of [1025,2048]) { const bad = clone(data.course); bad.stops[0].place.displayName="x".repeat(value); reject(() => C.parseSavedPlaceCourseDetail(bad)); }
    const longUrl=clone(data.course); longUrl.stops[0].place.thumbnail.url="https://cdninstagram.com/" + "x".repeat(4096); reject(() => C.parseSavedPlaceCourseDetail(longUrl));
    reject(() => C.parseSavedPlaceCourseDetail(data.course, data.cards[0]));
    const noPhoto = clone(data.course); noPhoto.stops[0].place.thumbnail=null; expect(C.parseSavedPlaceCourseDetail(noPhoto).stops[0]?.place?.thumbnail).toBeNull();
  });
  it("returns seven Monday-based calendar counts including empty days", () => {
    expect(C.decodeSavedPlaceScheduleCalendar(JSON.stringify(data.calendar))).toEqual(data.calendar);
    const short=clone(data.calendar); short.days.pop(); reject(() => C.parseSavedPlaceScheduleCalendar(short));
    const wrong=clone(data.calendar); wrong.days[0].date="2026-10-06"; reject(() => C.parseSavedPlaceScheduleCalendar(wrong));
    const negative=clone(data.calendar); negative.days[0].scheduleCount=-1; reject(() => C.parseSavedPlaceScheduleCalendar(negative));
  });
  it("checks action/status/result and the exact individual delete target", () => {
    for (const row of golden.mutations) {
      const receipt = C.decodeSavedPlaceCourseMutationReceipt(JSON.stringify(row.receipt), { action: row.input.action, status: row.status });
      expect(receipt).toEqual(row.receipt);
      reject(() => C.parseSavedPlaceCourseMutationReceipt({ ...row.receipt, replayed: true }));
      reject(() => C.parseSavedPlaceCourseMutationReceipt(row.receipt, {status:204}));
    }
    const deleted=golden.mutations.find((row: Fixture) => row.input.action==="DELETE_SCHEDULE");
    expect(C.parseSavedPlaceCourseMutationReceipt(deleted.receipt,{targetId:data.schedules.items[0].scheduleId}).action).toBe("DELETE_SCHEDULE");
    reject(() => C.parseSavedPlaceCourseMutationReceipt(deleted.receipt,{targetId:data.schedules.items[1].scheduleId}));
  });
  it("requires revision one for create receipts while accepting later update revisions", () => {
    for (const row of golden.mutations.filter((row: Fixture) => row.input.action.startsWith("CREATE_"))) {
      reject(() => C.parseSavedPlaceCourseMutationReceipt({...row.receipt,result:{...row.receipt.result,revision:2}}));
    }
    for (const row of golden.mutations.filter((row: Fixture) => row.input.action.startsWith("UPDATE_"))) {
      expect(C.parseSavedPlaceCourseMutationReceipt({...row.receipt,result:{...row.receipt.result,revision:2}})).toEqual({...row.receipt,result:{...row.receipt.result,revision:2}});
    }
  });
  it("keeps feature problem codes, statuses and retryability closed", () => {
    for (const [code,status] of Object.entries(C.SAVED_PLACE_COURSE_PROBLEM_STATUS)) {
      const problem={type:C.SAVED_PLACE_COURSE_PROBLEM_TYPE,title:C.SAVED_PLACE_COURSE_PROBLEM_TITLE,status,code,retryable:code==="COURSE_TEMPORARILY_UNAVAILABLE"};
      expect(C.decodeSavedPlaceCourseProblem(JSON.stringify(problem))).toEqual(problem);
      reject(() => C.parseSavedPlaceCourseProblem({...problem,retryable:!problem.retryable}));
      reject(() => C.parseSavedPlaceCourseProblem({...problem,status:418}));
      reject(() => C.parseSavedPlaceCourseProblem({...problem,detail:"private"}));
    }
  });
});

describe("canonical request SHA-256 and untrusted pagination anchor fixtures", () => {
  it("matches independent compact UTF-8 JSON/hash goldens for all six actions", () => {
    for (const row of golden.mutations) {
      const actual=C.savedPlaceCourseMutationDigestBytes(row.input);
      expect(actual).toEqual(bytes(row.canonicalJson)); expect(hash(actual)).toBe(row.sha256);
    }
    expect(C.savedPlaceCourseKeyDigestBytes(data.key)).toEqual(bytes(golden.keyDigest.canonicalText));
    expect(hash(C.savedPlaceCourseKeyDigestBytes(data.key))).toBe(golden.keyDigest.sha256);
    expect(hash(C.savedPlaceCourseCursorBindingBytes(data.ownerId))).toBe(golden.ownerBinding.sha256);
  });
  it("binds schedule creation to its course and body revision without adding a revision header", () => {
    const row=golden.mutations.find((row: Fixture) => row.input.action==="CREATE_SCHEDULE");
    const canonical=C.decodeSavedPlaceCourseJson(C.savedPlaceCourseMutationDigestBytes(row.input),"request") as unknown[];
    expect(canonical.slice(3,6)).toEqual([row.input.body.courseId,row.input.body.expectedCourseRevision,null]);
    expect(C.buildSavedPlaceCourseMutationHeaders(row.input.action,row.input.metadata)).toEqual({"Idempotency-Key":data.key});
    reject(() => C.savedPlaceCourseMutationDigestBytes({...row.input,targetId:null}));
    reject(() => C.savedPlaceCourseMutationDigestBytes({...row.input,targetId:data.cards[0]}));
    expect(hash(C.savedPlaceCourseMutationDigestBytes({...row.input,body:{...row.input.body,expectedCourseRevision:3}}))).not.toBe(row.sha256);
  });
  it("canonicalizes omitted/null time equally and binds owner, order and concurrency", () => {
    for (const action of ["CREATE_SCHEDULE","UPDATE_SCHEDULE"]) {
      const row=golden.mutations.find((row: Fixture) => row.input.action===action);
      expect(hash(C.savedPlaceCourseMutationDigestBytes({...row.input,body:{...row.input.body,startTime:null}}))).toBe(row.sha256);
      expect(hash(C.savedPlaceCourseMutationDigestBytes({...row.input,body:{...row.input.body,startTime:"00:00"}}))).not.toBe(row.sha256);
    }
    const row=golden.mutations[1];
    expect(hash(C.savedPlaceCourseMutationDigestBytes({...row.input,body:{...row.input.body,cardIds:[...row.input.body.cardIds].reverse()}}))).not.toBe(row.sha256);
    expect(hash(C.savedPlaceCourseMutationDigestBytes({...row.input,ownerId:data.cards[0]}))).not.toBe(row.sha256);
    expect(hash(C.savedPlaceCourseMutationDigestBytes({...row.input,metadata:{...row.input.metadata,expectedRevision:1}}))).not.toBe(row.sha256);
  });
  it("matches canonical base64url shapes with owner/kind/limit/date context", () => {
    for (const row of golden.cursors) {
      expect(C.encodeSavedPlaceCourseCursor(row.payload)).toBe(row.encoded);
      expect(C.parseSavedPlaceCourseCursor(row.encoded,row.payload)).toEqual(row.payload);
      reject(() => C.parseSavedPlaceCourseCursor(row.encoded,{...row.payload,ownerBinding:"0".repeat(64)}));
      reject(() => C.parseSavedPlaceCourseCursor(row.encoded,{...row.payload,limit:1}));
      reject(() => C.parseSavedPlaceCourseCursor(row.encoded,{...row.payload,kind:row.payload.kind==="COURSES"?"SCHEDULES":"COURSES"}));
    }
    const row=golden.cursors[1]; reject(() => C.parseSavedPlaceCourseCursor(row.encoded,{...row.payload,plannedForDate:"2026-10-10"}));
    for (const encoded of [...golden.invalidCursors, "AB", "A", "=", "A".repeat(1025)]) reject(() => C.parseSavedPlaceCourseCursor(encoded,golden.cursors[0].payload));
  });
  it("accepts a well-formed arbitrary anchor without pretending it is a credential or live row", () => {
    const anchor={...golden.cursors[0].payload,updatedAt:"0001-01-01T00:00:00.000000Z",courseId:data.cards[0]};
    expect(C.parseSavedPlaceCourseCursor(C.encodeSavedPlaceCourseCursor(anchor),anchor)).toEqual(anchor);
  });
});
