import { describe, expect, it } from "vitest";
import { locationMapCommand, parseLocationMapEvent } from "./location-map";
const session = "00000000-0000-4000-8000-000000000210";
const event = { schemaVersion: 2, sessionId: session, revision: 2, type: "LOCATION_SELECTED", longitude: 128.6, latitude: 35.8 };
describe("coordinate-only map picker boundary", () => {
  it("keeps the display center separate from an explicit selection", () => {
    expect(JSON.parse(locationMapCommand(session, 2, null))).toEqual({ schemaVersion: 2, sessionId: session, revision: 2, mode: "PICK_LOCATION", center: null });
    expect(parseLocationMapEvent(locationMapCommand(session, 2, { longitude: 128.6, latitude: 35.8 }), session, 2)).toBeNull();
    expect(parseLocationMapEvent(JSON.stringify(event), session, 2)).toEqual({ longitude: 128.6, latitude: 35.8 });
  });
  it("rejects stale, duplicate, oversized, extra data and nonfinite coordinates", () => {
    for (const value of [{...event, sessionId: session.replace("210", "211")}, {...event, revision: 1},
      {...event, longitude: 180.1}, {...event, latitude: null}, {...event, name: "private"},
      {...event, type: "CAMERA_MOVED"}, {...event, longitude: "128.6"}])
      expect(parseLocationMapEvent(JSON.stringify(value), session, 2)).toBeNull();
    const raw = JSON.stringify(event);
    expect(parseLocationMapEvent(raw.replace('"revision":2', '"revision":1,"revision":2'), session, 2)).toBeNull();
    expect(parseLocationMapEvent(raw + " ".repeat(4096 - raw.length), session, 2)).not.toBeNull();
    expect(parseLocationMapEvent(raw + " ".repeat(4097 - raw.length), session, 2)).toBeNull();
  });
});
