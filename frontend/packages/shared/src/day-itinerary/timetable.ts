import type { NeutralCoordinate } from "../place-resolution";
import { parseNeutralCoordinate } from "../place-resolution";
import { integer, unique, time } from "../saved-place-course/validation";
import type { DayTimetableStop } from "./types";
import { clockTime, fail, formatMinute, minuteOfDay, nullableMinutes } from "./validation";

export type DayTimetableIssue = Readonly<{ code: "TIME_REQUIRED" | "OVERLAP" | "OUTSIDE_DAY" | "LAST_TRAVEL_NOT_ZERO"; index: number }>;

/** Checks edited values only; original prompt constraints and travel estimates are not save requirements. */
export function inspectDayTimetable(stops: readonly DayTimetableStop[]): readonly DayTimetableIssue[] {
  const issues: DayTimetableIssue[] = [];
  stops.forEach((stop, index) => {
    const arrival = time(stop.arrivalTime), stay = nullableMinutes(stop.stayMinutes, 1), travel = nullableMinutes(stop.travelMinutesToNext, 0);
    if (arrival === null || stay === null || travel === null) issues.push({ code: "TIME_REQUIRED", index });
    if (index === stops.length - 1 && travel !== null && travel !== 0) issues.push({ code: "LAST_TRAVEL_NOT_ZERO", index });
    if (arrival === null || stay === null || travel === null) return;
    const end = minuteOfDay(arrival) + stay + travel;
    if (end >= 1440) issues.push({ code: "OUTSIDE_DAY", index });
    const next = stops[index + 1];
    if (next !== undefined && next.arrivalTime !== null && minuteOfDay(next.arrivalTime) < end) issues.push({ code: "OVERLAP", index: index + 1 });
  });
  return issues;
}

function propagate<T extends DayTimetableStop>(stops: readonly T[], from: number): readonly T[] {
  const result = stops.map(stop => ({ ...stop }));
  for (let i = Math.max(1, from); i < result.length; i++) {
    const previous = result[i - 1]!;
    const arrivalTime = previous.arrivalTime === null || previous.stayMinutes === null || previous.travelMinutesToNext === null
      ? null : formatMinute(minuteOfDay(previous.arrivalTime) + previous.stayMinutes + previous.travelMinutesToNext);
    result[i] = { ...result[i]!, arrivalTime };
  }
  return result;
}
export function changeDayStartTime<T extends DayTimetableStop>(stops: readonly T[], startTime: string): readonly T[] {
  if (stops.length === 0) return fail("A timetable needs a stop");
  return propagate(stops.map((stop, index) => index === 0 ? { ...stop, arrivalTime: clockTime(startTime) } : { ...stop }), 1);
}
export function changeDayStopDuration<T extends DayTimetableStop>(stops: readonly T[], index: number, change: Readonly<{ stayMinutes?: number | null; travelMinutesToNext?: number | null }>): readonly T[] {
  integer(index, 0, stops.length - 1);
  const current = stops[index]!;
  const stayMinutes = change.stayMinutes === undefined ? current.stayMinutes : nullableMinutes(change.stayMinutes, 1);
  const travelMinutesToNext = change.travelMinutesToNext === undefined ? current.travelMinutesToNext : nullableMinutes(change.travelMinutesToNext, 0);
  if (index === stops.length - 1 && travelMinutesToNext !== null && travelMinutesToNext !== 0) return fail("Last travel must be zero");
  return propagate(stops.map((stop, i) => i === index ? { ...stop, stayMinutes, travelMinutesToNext } : { ...stop }), index + 1);
}
/** A direct visit-time edit preserves every other entered time and exposes overlaps through inspectDayTimetable. */
export function changeDayArrivalTime<T extends DayTimetableStop>(stops: readonly T[], index: number, arrivalTime: string | null): readonly T[] {
  integer(index, 0, stops.length - 1);
  return stops.map((stop, i) => i === index ? { ...stop, arrivalTime: time(arrivalTime) } : { ...stop });
}
export function estimateDayWalkingMinutes(from: NeutralCoordinate | null, to: NeutralCoordinate | null): number {
  const a = parseNeutralCoordinate(from), b = parseNeutralCoordinate(to);
  if (a === null || b === null) return 15;
  const radians = (value: number) => value * Math.PI / 180;
  const h = Math.sin(radians(b.lat - a.lat) / 2) ** 2 + Math.cos(radians(a.lat)) * Math.cos(radians(b.lat)) * Math.sin(radians(b.lng - a.lng) / 2) ** 2;
  const metres = 6371000 * 2 * Math.asin(Math.min(1, Math.sqrt(h)));
  return Math.max(5, Math.ceil(metres * 1.3 / 67 / 5) * 5);
}
/** Accepts the edited order, keeps arrival times, and updates only edges whose endpoints changed. */
export function reorderDayTimetableStops<T extends DayTimetableStop>(previous: readonly T[], next: readonly T[], coordinates: Readonly<Record<string, NeutralCoordinate | null>>): readonly T[] {
  unique(next.map(stop => stop.candidateId));
  const successors = new Map(previous.map((stop, i) => [stop.candidateId, previous[i + 1]?.candidateId]));
  return next.map((stop, i) => {
    const following = next[i + 1];
    const travelMinutesToNext = following === undefined ? 0 : successors.has(stop.candidateId) && successors.get(stop.candidateId) === following.candidateId
      ? stop.travelMinutesToNext : estimateDayWalkingMinutes(coordinates[stop.candidateId] ?? null, coordinates[following.candidateId] ?? null);
    return { ...stop, travelMinutesToNext };
  });
}
