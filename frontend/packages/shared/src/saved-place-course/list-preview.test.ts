import { describe, expect, it } from "vitest";
import wire from "./fixtures/list-preview-wire.json";
import { buildTikTokCourseListPreviewRequest, parseTikTokCourseListPreview } from "./list-preview";
import { parseTikTokCourseList } from "./neutral";

const courses = () => JSON.parse(JSON.stringify(wire.courses)) as typeof wire.courses;
type Row = (typeof wire.courses.items)[number];
const withRow = (change: (row: Row) => void) => { const value = courses(); change(value.items[0]!); return value; };

describe("course list preview projection", () => {
  it("parses the shared Backend wire with leading ACTIVE stops and both preview allowlists", () => {
    const page = parseTikTokCourseListPreview(wire.courses, wire.courses.dataEpoch);
    expect(page.items[0]!.previewStops.map(stop => stop.ordinal)).toEqual([1, 2, 3]);
    expect(page.items[0]!.previewStops.map(stop => stop.thumbnail?.url ?? null)).toEqual([
      "https://p16-common-sign.tiktokcdn.com/preview?signature=1", "https://scontent.cdninstagram.com/v/t51.2885-15/preview.jpg", null]);
    expect(page.items[0]!.representativeSource?.platform).toBe("TIKTOK");
    expect(page.items[1]!.previewStops).toEqual([]);
  });
  it("leaves the existing parser exact so an unechoed page never carries preview fields", () => {
    expect(() => parseTikTokCourseList(wire.courses)).toThrow();
    const plain = courses();
    plain.items.forEach(row => { delete (row as Partial<Row>).previewStops; });
    expect(parseTikTokCourseList(plain).items).toHaveLength(2);
    expect(() => parseTikTokCourseListPreview(plain)).toThrow();
  });
  it("rejects unknown keys, more than three stops, order violations, duplicates and removed-free gaps", () => {
    const extra = { ordinal: 4, cardId: "55555555-5555-4555-8555-555555555555", thumbnail: null };
    for (const value of [
      withRow(row => { Object.assign(row.previewStops[0]!, { availability: "ACTIVE" }); }),
      withRow(row => { row.previewStops.push(extra as never); }),
      withRow(row => { row.previewStops.reverse(); }),
      withRow(row => { row.previewStops[1]!.cardId = row.previewStops[0]!.cardId; }),
      withRow(row => { row.previewStops[0]!.ordinal = 4; }),
      withRow(row => { row.previewStops[0]!.thumbnail = { kind: "SOURCE_PREVIEW", url: "https://example.com/a.jpg" } as never; }),
      withRow(row => { row.hasRemovedStops = false; }),
      withRow(row => { Object.assign(row, { unknown: true }); }),
    ]) expect(() => parseTikTokCourseListPreview(value)).toThrow();
  });
  it("adds the opt-in header only to the dedicated list descriptor", () => {
    expect(buildTikTokCourseListPreviewRequest("COURSES", { limit: "20" }).headers).toMatchObject({
      "X-PinPop-Course-List-Projection": "list-preview-v1", "X-PinPop-Source-Contract": "tiktok-v1", "X-PinPop-Place-Contract": "neutral-v2" });
  });
});
