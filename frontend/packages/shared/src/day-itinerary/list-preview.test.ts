import { describe, expect, it } from "vitest";
import wire from "../saved-place-course/fixtures/list-preview-wire.json";
import { parseTikTokScheduleList } from "../saved-place-course";
import { buildTikTokScheduleListPreviewRequest, parseTikTokScheduleListPreview } from "./list-preview";

const schedules = () => JSON.parse(JSON.stringify(wire.schedules)) as typeof wire.schedules;
const altered = (change: (value: ReturnType<typeof schedules>) => void) => { const value = schedules(); change(value); return value; };

describe("schedule list day-itinerary projection", () => {
  it("parses kind and stored timetable per item with the detail rules", () => {
    const page = parseTikTokScheduleListPreview(wire.schedules, wire.schedules.dataEpoch);
    expect(page.items.map(item => item.kind)).toEqual(["DAY_ITINERARY", "REUSABLE"]);
    expect(page.items[0]!.timetable?.stops[0]).toEqual({ cardId: "11111111-1111-4111-8111-111111111111", arrivalTime: "10:00", stayMinutes: 60, travelMinutesToNext: 0 });
    expect(page.items[1]!.timetable).toBeNull();
    expect(() => parseTikTokScheduleList(wire.schedules)).toThrow();
  });
  it("rejects REUSABLE timetables, course mismatches, start time drift and missing fields", () => {
    for (const value of [
      altered(v => { v.items[1]!.timetable = v.items[0]!.timetable as never; }),
      altered(v => { v.items[0]!.timetable!.stops[0]!.cardId = "22222222-2222-4222-8222-222222222222"; }),
      altered(v => { v.items[0]!.timetable!.stops[0]!.arrivalTime = "10:30"; }),
      altered(v => { v.items[0]!.timetable = null as never; }),
      altered(v => { v.items[0]!.kind = "OTHER"; }),
      altered(v => { delete (v.items[1] as Partial<(typeof v.items)[number]>).kind; }),
    ]) expect(() => parseTikTokScheduleListPreview(value)).toThrow();
  });
  it("builds the schedule list descriptor with the opt-in header", () => {
    const request = buildTikTokScheduleListPreviewRequest({ plannedForDate: "2026-11-20", limit: "20" });
    expect(request.path).toBe("/api/v1/saved-place-schedules?plannedForDate=2026-11-20&limit=20");
    expect(request.headers["X-PinPop-Course-List-Projection"]).toBe("list-preview-v1");
  });
});
