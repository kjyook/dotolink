import { buildTikTokCourseListPreviewRequest, splitTikTokScheduleListPreview } from "../saved-place-course";
import { parseDayItineraryKind } from "./itinerary";

/** Echoed schedule list: each item keeps its schedule wire and adds the day-itinerary kind and timetable. */
export const parseTikTokScheduleListPreview = (value: unknown, expectedEpoch?: string) => {
  const { page, picked } = splitTikTokScheduleListPreview(value, expectedEpoch);
  return { ...page, items: page.items.map((schedule, index) => {
    const { kind, timetable } = parseDayItineraryKind(picked[index]!.kind, picked[index]!.timetable, schedule);
    return { ...schedule, kind, timetable };
  }) };
};
export const buildTikTokScheduleListPreviewRequest = (input: unknown) => buildTikTokCourseListPreviewRequest("SCHEDULES", input);
