import { describe, expect, it } from "vitest";
import { changeDayArrivalTime, changeDayStartTime, changeDayStopDuration, estimateDayWalkingMinutes, inspectDayTimetable,
  parseDayItineraryWriteRequest, reorderDayTimetableStops, type DayTimetableStop } from "./index";

const stops: readonly DayTimetableStop[] = [
  { candidateId: "a", arrivalTime: "10:00", stayMinutes: 60, travelMinutesToNext: 15 },
  { candidateId: "b", arrivalTime: "12:00", stayMinutes: 30, travelMinutesToNext: 20 },
  { candidateId: "c", arrivalTime: "14:00", stayMinutes: 45, travelMinutesToNext: 0 },
];
describe("edited day timetable", () => {
  it("propagates start, stay and travel changes from the intended boundary without mutating input", () => {
    expect(changeDayStartTime(stops, "11:00").map(stop => stop.arrivalTime)).toEqual(["11:00", "12:15", "13:05"]);
    const stay = changeDayStopDuration(stops, 1, { stayMinutes: 90 });
    expect(stay.map(stop => stop.arrivalTime)).toEqual(["10:00", "12:00", "13:50"]);
    expect(changeDayStopDuration(stops, 0, { travelMinutesToNext: 30 }).map(stop => stop.arrivalTime)).toEqual(["10:00", "11:30", "12:20"]);
    expect(stops.map(stop => stop.arrivalTime)).toEqual(["10:00", "12:00", "14:00"]);
  });
  it("keeps other visit times after a direct arrival edit and reports the resulting overlap", () => {
    const changed = changeDayArrivalTime(stops, 1, "10:30");
    expect(changed.map(stop => stop.arrivalTime)).toEqual(["10:00", "10:30", "14:00"]);
    expect(inspectDayTimetable(changed)).toEqual([{ code: "OVERLAP", index: 1 }]);
    expect(inspectDayTimetable(changeDayArrivalTime(stops, 1, "11:15"))).toEqual([]);
  });
  it("preserves times when reordering and recalculates only changed travel edges", () => {
    const reordered = reorderDayTimetableStops(stops, [stops[1]!, stops[0]!, stops[2]!], {});
    expect(reordered.map(stop => stop.arrivalTime)).toEqual(["12:00", "10:00", "14:00"]);
    expect(reordered.map(stop => stop.travelMinutesToNext)).toEqual([15, 15, 0]);
    expect(inspectDayTimetable(reordered)).toContainEqual({ code: "OVERLAP", index: 1 });
    const added = { candidateId: "d", arrivalTime: null, stayMinutes: 60, travelMinutesToNext: 0 };
    const expanded = reorderDayTimetableStops(stops, [...stops, added], {});
    expect(expanded.map(stop => stop.travelMinutesToNext)).toEqual([15, 20, 15, 0]);
    expect(expanded[3]!.arrivalTime).toBeNull();
    expect(inspectDayTimetable(expanded)).toContainEqual({ code: "TIME_REQUIRED", index: 3 });
  });
  it("uses the editable 15-minute fallback, rounds known distances, and permits long estimates", () => {
    const a = { lat: 37.5, lng: 127, kind: "NAVER_POI" } as const;
    expect(estimateDayWalkingMinutes(null, a)).toBe(15);
    expect(estimateDayWalkingMinutes(a, a)).toBe(5);
    expect(estimateDayWalkingMinutes(a, { ...a, lat: 37.51 })).toBe(25);
    const minutes = estimateDayWalkingMinutes(a, { ...a, lat: 37.55 });
    expect(minutes).toBeGreaterThan(30); expect(minutes % 5).toBe(0);
    expect(inspectDayTimetable([
      { ...stops[0]!, travelMinutesToNext: minutes }, { ...stops[1]!, arrivalTime: "14:00", travelMinutesToNext: 0 },
    ])).toEqual([]);
    const card = "00000000-0000-4000-8000-000000000001";
    expect(parseDayItineraryWriteRequest({ name: "직접 수정한 일정", plannedForDate: "2026-11-14", stops: [
      { cardId: card, arrivalTime: "19:00", stayMinutes: 60, travelMinutesToNext: minutes },
      { cardId: "00000000-0000-4000-8000-000000000002", arrivalTime: "23:00", stayMinutes: 30, travelMinutesToNext: 0 },
    ] }).stops).toHaveLength(2);
  });
  it("keeps gaps and edited times without enforcing the original proposed range", () => {
    const edited = changeDayArrivalTime(stops, 2, "21:00");
    expect(inspectDayTimetable(edited)).toEqual([]);
    expect(inspectDayTimetable(stops)).toEqual([]);
    expect(changeDayStopDuration(stops, 2, { stayMinutes: 60 })[1]!.arrivalTime).toBe("12:00");
  });
  it("reports same-day overflow and unresolved times without wrapping into the next day", () => {
    const late = changeDayStartTime(stops, "23:00");
    expect(late.map(stop => stop.arrivalTime)).toEqual(["23:00", null, null]);
    expect(inspectDayTimetable(late)).toContainEqual({ code: "OUTSIDE_DAY", index: 0 });
    const partial = changeDayStopDuration(stops, 0, { stayMinutes: null });
    expect(partial.map(stop => stop.arrivalTime)).toEqual(["10:00", null, null]);
    expect(inspectDayTimetable(partial)).toHaveLength(3);
    expect(() => changeDayStopDuration(stops, 2, { travelMinutesToNext: 15 })).toThrow();
    expect(() => changeDayArrivalTime(stops, 3, "10:00")).toThrow();
  });
});
