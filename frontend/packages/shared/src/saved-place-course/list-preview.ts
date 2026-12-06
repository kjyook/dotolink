import { isTikTokPreviewUrl } from "../extraction/tiktok-url";
import { buildTikTokCourseReadRequest, parseTikTokCourseList, parseTikTokScheduleList } from "./neutral";
import { parseSavedPlaceCourseThumbnail } from "./responses";
import type { SavedPlaceCourseThumbnail } from "./types";
import { fail, integer, list, literal, record, unique, uuid } from "./validation";

/** Opt-in list projection; the response echoes it so old servers fall back to the existing wire. */
export const COURSE_LIST_PROJECTION_HEADER = "X-PinPop-Course-List-Projection" as const;
export const COURSE_LIST_PREVIEW = "list-preview-v1" as const;
export const COURSE_LIST_PREVIEW_HEADERS = { [COURSE_LIST_PROJECTION_HEADER]: COURSE_LIST_PREVIEW } as const;
export const COURSE_LIST_PREVIEW_STOP_LIMIT = 3;

export type CourseListPreviewStop = Readonly<{ ordinal: number; cardId: string; thumbnail: SavedPlaceCourseThumbnail | null }>;

/** Preview stops carry no source field, so either persisted preview allowlist is accepted. */
function previewThumbnail(value: unknown): SavedPlaceCourseThumbnail | null {
  if (value === null) return null;
  const input = record(value, ["kind", "url"]);
  if (isTikTokPreviewUrl(input.url)) return { kind: literal(input.kind, "SOURCE_PREVIEW"), url: input.url };
  return parseSavedPlaceCourseThumbnail(input);
}
function previewStops(value: unknown, stopCount: number, hasRemovedStops: boolean): readonly CourseListPreviewStop[] {
  const stops = list(value, 0, COURSE_LIST_PREVIEW_STOP_LIMIT).map(item => {
    const stop = record(item, ["ordinal", "cardId", "thumbnail"]);
    return { ordinal: integer(stop.ordinal, 0, stopCount - 1), cardId: uuid(stop.cardId), thumbnail: previewThumbnail(stop.thumbnail) };
  });
  unique(stops.map(stop => stop.cardId));
  stops.forEach((stop, index) => { const previous = stops[index - 1]; if (previous && previous.ordinal >= stop.ordinal) fail("Preview stops are not in visit order"); });
  // Without removed stops every leading stop is ACTIVE, so the projection is exactly the first min(3, n) ordinals.
  if (!hasRemovedStops && (stops.length !== Math.min(stopCount, COURSE_LIST_PREVIEW_STOP_LIMIT) || stops.some((stop, index) => stop.ordinal !== index)))
    return fail("Preview stops differ from the course");
  if (hasRemovedStops && stops.length === stopCount) return fail("Preview includes a removed stop");
  return stops;
}
function withoutKeys(value: unknown, keys: readonly string[]) {
  if (value === null || typeof value !== "object" || Array.isArray(value) || keys.some(key => !Object.hasOwn(value, key)))
    return fail("Missing list preview fields");
  const fields = { ...(value as Record<string, unknown>) }, picked: Record<string, unknown> = {};
  for (const key of keys) { picked[key] = fields[key]; delete fields[key]; }
  return { fields, picked };
}
function previewItems(value: unknown, keys: readonly string[]) {
  const input = record(value, ["schemaVersion", "dataEpoch", "items"], ["plannedForDate", "timeZone", "page"]);
  const split = list(input.items, 0, 50).map(item => withoutKeys(item, keys));
  return { body: { ...input, items: split.map(item => item.fields) }, picked: split.map(item => item.picked) };
}

export const parseTikTokCourseListPreview = (value: unknown, expectedEpoch?: string) => {
  const { body, picked } = previewItems(value, ["previewStops"]);
  const page = parseTikTokCourseList(body, expectedEpoch);
  return { ...page, items: page.items.map((row, index) => ({ ...row,
    previewStops: previewStops(picked[index]!.previewStops, row.stopCount, row.hasRemovedStops) })) };
};
/** Shared by the day-itinerary list parser; the timetable is validated there against each item's course. */
export const splitTikTokScheduleListPreview = (value: unknown, expectedEpoch?: string) => {
  const { body, picked } = previewItems(value, ["kind", "timetable"]);
  return { page: parseTikTokScheduleList(body, expectedEpoch), picked };
};
export const buildTikTokCourseListPreviewRequest = (kind: "COURSES" | "SCHEDULES", input: unknown) => {
  const request = buildTikTokCourseReadRequest(kind, input);
  return { ...request, headers: { ...request.headers, ...COURSE_LIST_PREVIEW_HEADERS } };
};
