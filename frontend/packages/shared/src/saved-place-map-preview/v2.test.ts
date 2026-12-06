import { describe, expect, it } from "vitest";
import { utf8Bytes } from "../saved-place-card-query-v2/normalization";

import {
  SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
  SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION,
  buildSavedPlaceMapPreviewRequest,
  buildSavedPlaceMapPreviewV2Request,
  buildSavedPlaceMapPreviewV2Collection,
  createSavedPlaceMapPreviewController,
  createSavedPlaceMapPreviewV2Controller,
  parseSavedPlaceMapPreviewResponse,
  parseSavedPlaceMapPreviewV2Response,
  type SavedPlaceMapPreviewV2Item,
  type SavedPlaceMapPreviewV2Response,
} from "./index";

const id = (n: number) => `10000000-0000-4000-8000-${n.toString().padStart(12, "0")}`;
const item = (n: number, displayAddress: string | null = "서울 성동구 연무장길 12"): SavedPlaceMapPreviewV2Item => ({
  cardId: id(n), displayName: `장소 ${n}`, longitude: "126.978000000000000",
  latitude: "37.566500000000000", libraryCategory: "CAFE",
  displayCategoryLabel: "카페", displayKeywords: [], displayAddress,
});
const page = (items: readonly SavedPlaceMapPreviewV2Item[], nextCursor: string | null = null): SavedPlaceMapPreviewV2Response => ({
  schemaVersion: SAVED_PLACE_MAP_PREVIEW_V2_SCHEMA_VERSION,
  items, page: { limit: 100, nextCursor },
});
const legacy = (response: SavedPlaceMapPreviewV2Response) => ({
  ...response, schemaVersion: SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION,
  items: response.items.map(({ displayAddress: _address, ...base }) => base),
});
const parse = (value: unknown) => parseSavedPlaceMapPreviewV2Response(JSON.stringify(value));

describe("address-aware map preview compatibility", () => {
  it("keeps default v1 and requires explicit address opt-in on every v2 page and mode", () => {
    expect(buildSavedPlaceMapPreviewRequest().path).toBe("/api/v2/saved-place-map-pins");
    for (const inclusive of [false, true]) {
      const suffix = inclusive ? "&includeUserConfirmed=true" : "";
      expect(buildSavedPlaceMapPreviewV2Request(null, inclusive).path)
        .toBe(`/api/v2/saved-place-map-pins?includeAddress=true${suffix}`);
      expect(buildSavedPlaceMapPreviewV2Request("next+&= !", inclusive).path)
        .toBe(`/api/v2/saved-place-map-pins?cursor=next%2B%26%3D%20%21&includeAddress=true${suffix}`);
    }
    expect(() => buildSavedPlaceMapPreviewV2Request(null, "true" as never)).toThrow();
    for (const cursor of ["", "다음", "x".repeat(513), 42]) {
      expect(() => buildSavedPlaceMapPreviewV2Request(cursor)).toThrow();
    }
  });

  it("keeps v1 closed and separates both strict readers", () => {
    const v2 = page([item(1)]);
    const v1 = legacy(v2);
    expect(parseSavedPlaceMapPreviewResponse(JSON.stringify(v1))).toEqual(v1);
    expect(parse(v2)).toEqual(v2);
    expect(() => parseSavedPlaceMapPreviewResponse(JSON.stringify(v2))).toThrow();
    expect(() => parse(v1)).toThrow();
    expect(() => parseSavedPlaceMapPreviewResponse(JSON.stringify({
      ...v1, items: [{ ...v1.items[0], displayAddress: null }],
    }))).toThrow();
    expect(() => parse({ ...v2, schemaVersion: SAVED_PLACE_MAP_PREVIEW_SCHEMA_VERSION })).toThrow();
  });

  it("preserves the stored address bytes and nullable absence", () => {
    const raw = "  서울\u3000성동구 Ａ길 12  ";
    expect(parse(page([item(1, raw), item(2, null)])).items.map((v) => v.displayAddress))
      .toEqual([raw, null]);
    expect(parse(page([item(1, "x".repeat(1024))])).items[0]?.displayAddress).toHaveLength(1024);
    expect(parse(page([item(1, "가".repeat(341))])).items[0]?.displayAddress).toHaveLength(341);
  });

  it.each(["", " \t\u3000\ufeff", "a\0b", "\ud800", "\udc00", "x".repeat(1025), "가".repeat(342), 42, false, {}])(
    "rejects invalid non-null addresses (%#) without repairing or omitting a row",
    (address) => {
      expect(() => parse(page([item(1), item(2, address as never)]))).toThrow();
    },
  );

  it("requires exact fields and rejects duplicate wire members including escaped names", () => {
    const valid = page([item(1)]);
    const { displayAddress: _address, ...missing } = item(1);
    for (const invalid of [
      { ...valid, items: [missing] },
      { ...valid, items: [{ ...item(1), address: "extra" }] },
      { ...valid, extra: true },
      { ...valid, page: { ...valid.page, total: 1 } },
    ]) expect(() => parse(invalid)).toThrow();
    const wire = JSON.stringify(valid).replace('"displayAddress":', '"displayAddress":null,"display\\u0041ddress":');
    expect(() => parseSavedPlaceMapPreviewV2Response(wire)).toThrow(/duplicate object member/u);
  });

  it("retains page, identity, media, UTF-8 and coordinate rules", () => {
    for (const invalid of [
      page([item(1), item(1)]), page([item(1)], "continuation"),
      page(Array.from({ length: 101 }, (_, n) => item(n))),
      page([{ ...item(1), latitude: "90.000000000000001" }]),
      page([{ ...item(1), longitude: "1e2" }]),
      { ...page([]), page: { limit: 99, nextCursor: null } },
    ]) expect(() => parse(invalid)).toThrow();
    const wire = JSON.stringify(page([item(1)]));
    expect(() => parseSavedPlaceMapPreviewV2Response(wire, 201)).toThrow();
    expect(() => parseSavedPlaceMapPreviewV2Response(wire, 200, "text/plain")).toThrow();
    expect(() => parseSavedPlaceMapPreviewV2Response(Uint8Array.of(0xc0, 0xaf))).toThrow();
    expect(() => parseSavedPlaceMapPreviewV2Response(Uint8Array.of(0xef, 0xbb, 0xbf, 0x7b, 0x7d))).toThrow();
    expect(parseSavedPlaceMapPreviewV2Response(Uint8Array.from(utf8Bytes(wire, "response")), 200, 'Application/JSON; charset="UTF-8"'))
      .toEqual(page([item(1)]));
  });
});

describe("private address projection and atomic traversal", () => {
  it("retains addresses in private text, with identity-only GeoJSON and list-only coordinates", () => {
    const collection = buildSavedPlaceMapPreviewV2Collection([
      item(1), { ...item(2, null), latitude: "90.000000000000000" },
    ]);
    expect(collection.orderedCardIds).toEqual([id(1), id(2)]);
    expect(collection.accessibleListOnlyCardIds).toEqual([id(2)]);
    expect(collection.previewByCardId.get(id(1))?.displayAddress).toBe("서울 성동구 연무장길 12");
    expect(collection.previewByCardId.get(id(2))?.displayAddress).toBeNull();
    expect(collection.geoJson.features.map((v) => v.properties)).toEqual([{ cardId: id(1) }]);
    expect(JSON.stringify(collection.geoJson)).not.toContain("displayAddress");
    expect(JSON.stringify(collection.geoJson)).not.toContain("연무장길");
    expect(() => buildSavedPlaceMapPreviewV2Collection([item(1), item(1)])).toThrow();
  });

  it("publishes all pages together and preserves the fixed collection mode", () => {
    const controller = createSavedPlaceMapPreviewV2Controller(true);
    const first = controller.start(7);
    expect(first.dispatch?.request.path).toContain("includeAddress=true&includeUserConfirmed=true");
    const next = controller.completePage(first.dispatch!.fence,
      page(Array.from({ length: 100 }, (_, n) => item(n)), "cursor-2"), 7);
    expect(next.snapshot.collection).toBeNull();
    expect(next.dispatch?.request.path).toBe("/api/v2/saved-place-map-pins?cursor=cursor-2&includeAddress=true&includeUserConfirmed=true");
    const done = controller.completePage(next.dispatch!.fence, page([item(100, null)]), 7);
    expect(done.snapshot.phase).toBe("READY");
    expect(done.snapshot.collection?.orderedCardIds).toHaveLength(101);
    expect(done.snapshot.collection?.previewByCardId.get(id(100))?.displayAddress).toBeNull();
  });

  it.each(["legacy", "missing", "invalid", "duplicate"]) (
    "discards every staged address on a bad continuation (%s), then retries from page one", (kind) => {
      const controller = createSavedPlaceMapPreviewV2Controller();
      const first = controller.start(7);
      const next = controller.completePage(first.dispatch!.fence,
        page(Array.from({ length: 100 }, (_, n) => item(n)), "cursor-2"), 7);
      let bad: unknown = page([item(100)]);
      if (kind === "legacy") bad = legacy(page([item(100)]));
      if (kind === "missing") {
        const { displayAddress: _address, ...missing } = item(100);
        bad = { ...page([]), items: [missing] };
      }
      if (kind === "invalid") bad = page([item(100, "\0")]);
      if (kind === "duplicate") bad = page([item(1)]);
      const failed = controller.completePage(next.dispatch!.fence, bad as SavedPlaceMapPreviewV2Response, 7);
      expect(failed.snapshot.phase).toBe("ERROR");
      expect(failed.snapshot.collection).toBeNull();
      expect(failed.snapshot.canRetry).toBe(true);
      const retry = controller.retry(7);
      expect(retry.dispatch?.fence.cursor).toBeNull();
      const done = controller.completePage(retry.dispatch!.fence, page([item(200)]), 7);
      expect(done.snapshot.collection?.orderedCardIds).toEqual([id(200)]);
    },
  );

  it("ignores old principal/traversal completions and drops address state on cleanup", () => {
    const controller = createSavedPlaceMapPreviewV2Controller();
    const old = controller.start(7).dispatch!.fence;
    const next = controller.start(8).dispatch!.fence;
    expect(controller.completePage(old, page([item(1)]), 7).snapshot.collection).toBeNull();
    controller.completePage(next, page([item(2)]), 8);
    expect(controller.snapshot().collection?.orderedCardIds).toEqual([id(2)]);
    expect(controller.clear("native-background").snapshot.collection).toBeNull();
    expect(controller.completePage(next, page([item(2)]), 8).snapshot.phase).toBe("NO_SESSION");
    const v1 = createSavedPlaceMapPreviewController();
    expect(v1.start(9).dispatch?.request.path).toBe("/api/v2/saved-place-map-pins");
  });
});
