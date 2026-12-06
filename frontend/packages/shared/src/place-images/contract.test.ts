import { describe, expect, it } from "vitest";
import { createPlaceImagesRequest, parsePlaceImagesResponse, parsePlaceImagesProblem, validatePlaceImagesOrigin,
  PLACE_IMAGES_SCHEMA, type PlaceImagesStatus } from "./index";
const card = "10000000-0000-4000-8000-000000000001";
const other = "10000000-0000-4000-8000-000000000002";
const origin = "https://images.example.test";
const photo = (order = 1) => {
  const id = `20000000-0000-4000-8000-${String(order).padStart(12, "0")}`;
  return { id, url: `${origin}/place-images/v1/${id}.webp`, width: 1280, height: 720, order, label: `장소 사진 ${order}` };
};
const body = (count = 1, status: PlaceImagesStatus = "READY") => ({ schemaVersion: PLACE_IMAGES_SCHEMA,
  items: [{ cardId: card, status, images: Array.from({ length: count }, (_, n) => photo(n + 1)) }] });
const parse = (value: unknown) => parsePlaceImagesResponse(JSON.stringify(value), [card], origin);

describe("owner image batch contract", () => {
  it("accepts bounded zero to three photos and retains old images with pending/failed/empty states", () => {
    for (const status of ["NOT_COLLECTED", "READY", "EMPTY", "FAILED", "SKIPPED", "PENDING"] as const) {
      for (let count = 0; count <= 3; count++) {
        if (status === "READY" && count === 0 || status === "NOT_COLLECTED" && count !== 0) continue;
        expect(parse(body(count, status))).toEqual(body(count, status));
      }
    }
  });
  it("bounds unique ordered request identities and exact response coverage", () => {
    expect(JSON.parse(createPlaceImagesRequest([card, other]))).toEqual({ cardIds: [card, other] });
    for (const ids of [[], [card, card], ["not-uuid"], Array.from({ length: 51 }, (_, n) => `10000000-0000-4000-8000-${String(n).padStart(12, "0")}`)])
      expect(() => createPlaceImagesRequest(ids)).toThrow();
    const ids = Array.from({ length: 50 }, (_, n) => `10000000-0000-4000-8000-${String(n).padStart(12, "0")}`);
    expect(createPlaceImagesRequest(ids).length).toBeLessThan(4096);
    expect(() => parsePlaceImagesResponse(JSON.stringify(body()), [other], origin)).toThrow();
    expect(() => parsePlaceImagesResponse(JSON.stringify(body()), [card, other], origin)).toThrow();
  });
  it("rejects all projection escapes and inconsistent states", () => {
    const invalid = [ { ...body(), extra: true }, { ...body(), schemaVersion: "pinpop-place-images.v2" }, body(4), body(0), body(1, "NOT_COLLECTED") ];
    for (const value of invalid) expect(() => parse(value)).toThrow();
    for (const patch of [ { url: "https://source.invalid/image?secret=1" }, { url: photo().url + "?signature=secret" },
      { url: photo().url.replace("/v1/", "/v1/../v1/") }, { id: other }, { order: 2 }, { width: 1281 }, { height: 0 },
      { label: "raw caption" }, { originalUrl: "secret" }, { bytes: 200 } ]) {
      const value = body(); value.items[0]!.images[0] = { ...photo(), ...patch };
      expect(() => parse(value)).toThrow();
    }
    const duplicate = body(2); duplicate.items[0]!.images[1] = { ...photo(), order: 2, label: "장소 사진 2" };
    expect(() => parse(duplicate)).toThrow();
  });
  it("rejects malformed UTF-8, BOM, duplicate decoded members, trailing JSON and oversized bodies", () => {
    const valid = JSON.stringify(body());
    for (const raw of ["\ufeff" + valid, valid + "{}", valid.replace('"width":1280', '"width":1280,"w\\u0069dth":100'),
      valid.replace('"width":1280', '"width":1e3'), valid.replace('"width":1280', '"width":-0'),
      valid.replace('"label":"장소 사진 1"', '"label":"\\ud800"'), " ".repeat(131073), "[".repeat(10) + "]".repeat(10)])
      expect(() => parsePlaceImagesResponse(raw, [card], origin)).toThrow();
    expect(() => parsePlaceImagesResponse(Uint8Array.from([0xc0, 0xaf]), [card], origin)).toThrow();
  });
  it("requires the configured canonical HTTPS origin and exact typed problems", () => {
    expect(validatePlaceImagesOrigin(origin)).toBe(origin);
    for (const value of ["http://images.example.test", origin + "/", origin + "/a", origin + "?secret=1", "https://user@images.example.test", "https://IMAGES.example.test", origin + ":443"])
      expect(() => validatePlaceImagesOrigin(value)).toThrow();
    const problem = { type: "https://pinpop.example/problems/place-images", title: "Place image query failed", status: 404, code: "PLACE_IMAGES_NOT_FOUND", retryable: false };
    expect(parsePlaceImagesProblem(JSON.stringify(problem), 404)).toEqual(problem);
    for (const patch of [{ status: 400 }, { retryable: true }, { detail: card }, { code: "UNKNOWN" }])
      expect(() => parsePlaceImagesProblem(JSON.stringify({ ...problem, ...patch }), 404)).toThrow();
  });
  it("exports the same strict parser through both public package entries", async () => {
    const root = await import("@pinpop/shared"); const subpath = await import("@pinpop/shared/place-images");
    expect(root.parsePlaceImagesResponse).toBe(subpath.parsePlaceImagesResponse);
    expect(subpath.PLACE_IMAGES_PATH).toBe("/api/v2/saved-place-card-images/query");
  });
});
