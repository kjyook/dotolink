import { utf8Bytes } from "@pinpop/shared/saved-place-card-query-v2";
import { describe, expect, it } from "vitest";
import * as library from "@pinpop/shared/saved-place-library-ux";

const CARD = "af000000-0000-4000-8000-000000000001";
const textBytes = (value: string) => Uint8Array.from(utf8Bytes(value, "test fixture"));
const bytes = (value: unknown) => textBytes(JSON.stringify(value));
const visit = (index = 1) => ({
  visitId: `bf000000-0000-4000-8000-${String(index).padStart(12, "0")}`,
  cardId: CARD,
  displayName: "다시 들른 숲 카페 🌲",
  visitedAt: `2026-10-04T01:02:03.${String(index).padStart(6, "0")}Z`,
});
const response = (totalVisitCount = 1, visits = [visit()]) => ({
  schemaVersion: library.SAVED_PLACE_RECENT_VISITS_SCHEMA,
  totalVisitCount,
  visits,
});
const read = library.parseSavedPlaceRecentVisitsResponse;

describe("recent visits public wire contract", () => {
  it("exports the exact endpoint and bounded schema from the existing subpath", () => {
    expect(library.SAVED_PLACE_RECENT_VISITS_ENDPOINT).toBe("/api/v2/saved-place-library/recent-visits");
    expect(library.SAVED_PLACE_RECENT_VISITS_SCHEMA).toBe("pinpop-saved-place-recent-visits.v1");
    expect(library.SAVED_PLACE_RECENT_VISITS_CAP).toBe(65_536);
  });

  it.each(Array.from({ length: 11 }, (_, count) => count))(
    "reads %i ordered visits including revisits to the same card", (count) => {
      const value = response(count, Array.from({ length: count }, (_, index) => visit(index + 1)));
      expect(read(bytes(value))).toEqual(value);
    },
  );

  it("keeps a positive retained total when no ACTIVE visits remain", () => {
    expect(read(bytes(response(21, [])))).toEqual(response(21, []));
    expect(read(bytes(response(Number.MAX_SAFE_INTEGER, []))).totalVisitCount).toBe(Number.MAX_SAFE_INTEGER);
  });

  it("accepts names by UTF-8 bytes without rewriting the current display name", () => {
    for (const displayName of ["a".repeat(1_024), "가".repeat(341) + "a", "𠮷".repeat(256)]) {
      const value = response(1, [{ ...visit(), displayName }]);
      expect(read(bytes(value)).visits[0]?.displayName).toBe(displayName);
    }
  });

  it("fits ten maximally escaped 1024-byte names within the wire budget", () => {
    const value = response(10, Array.from({ length: 10 }, (_, index) => ({
      ...visit(index + 1), displayName: "\u0001".repeat(1_024),
    })));
    expect(bytes(value).length).toBeLessThan(library.SAVED_PLACE_RECENT_VISITS_CAP);
    expect(read(bytes(value))).toEqual(value);
  });

  it("breaks equal timestamp ties by PostgreSQL unsigned UUID byte order", () => {
    const early = { ...visit(), visitId: "7f000000-0000-4000-8000-000000000001" };
    const late = { ...visit(), visitId: "ff000000-0000-4000-8000-000000000001" };
    expect(read(bytes(response(2, [early, late]))).visits).toEqual([early, late]);
    expect(() => read(bytes(response(2, [late, early])))).toThrow();
  });

  it.each(["0", "-1", "-0", "1.0", "1e0", "1.1", "9007199254740992", "9007199254740991.1", "01", "null", "true", '"1"', "NaN", "Infinity"])(
    "rejects invalid totalVisitCount wire %s", (value) => {
      const wire = JSON.stringify(response()).replace('"totalVisitCount":1', `"totalVisitCount":${value}`);
      expect(() => read(textBytes(wire))).toThrow();
    },
  );

  it.each([
    { ...response(), totalVisitCount: undefined },
    { ...response(), schemaVersion: "pinpop-saved-place-recent-visits.v2" },
    { ...response(), owner: CARD },
    { ...response(), visits: null },
    { ...response(), visits: {} },
    response(1, [visit(), visit(2)]),
    response(11, Array.from({ length: 11 }, (_, index) => visit(index + 1))),
  ])("rejects a malformed envelope %#", (value) => {
    expect(() => read(bytes(value))).toThrow();
  });

  it.each([
    { ...visit(), owner: CARD },
    { ...visit(), cardId: undefined },
    { ...visit(), cardId: CARD.toUpperCase() },
    { ...visit(), visitId: "not-a-uuid" },
    { ...visit(), displayName: "" },
    { ...visit(), displayName: null },
    { ...visit(), displayName: "a".repeat(1_025) },
    { ...visit(), displayName: "가".repeat(342) },
    { ...visit(), displayName: "\ud800" },
    { ...visit(), visitedAt: "2026-02-30T01:02:03.000001Z" },
    { ...visit(), visitedAt: "1969-12-31T23:59:59.999999Z" },
    { ...visit(), visitedAt: "2026-10-04T01:02:03.001Z" },
    { ...visit(), visitedAt: "2026-10-04T01:02:03.000001+00:00" },
  ])("rejects a malformed visit %#", (value) => {
    expect(() => read(bytes({ ...response(), visits: [value] }))).toThrow();
  });

  it("accepts canonical timestamp boundaries and preserves all microseconds", () => {
    for (const visitedAt of ["1970-01-01T00:00:00.000000Z", "9999-12-31T23:59:59.999999Z"]) {
      expect(read(bytes(response(1, [{ ...visit(), visitedAt }]))).visits[0]?.visitedAt).toBe(visitedAt);
    }
  });

  it("rejects out-of-order records and duplicate visit identities across times", () => {
    expect(() => read(bytes(response(2, [visit(2), visit()])))).toThrow();
    expect(() => read(bytes(response(2, [visit(), { ...visit(2), visitId: visit().visitId }])))).toThrow();
  });

  it("rejects duplicate members, including escaped duplicate names and nested members", () => {
    const wire = JSON.stringify(response());
    for (const value of [
      wire.replace('"totalVisitCount":1', '"totalVisitCount":1,"totalVisitCount":1'),
      wire.replace('"totalVisitCount":1', '"totalVisitCount":1,"\\u0074otalVisitCount":1'),
      wire.replace('"cardId":', `"cardId":"${CARD}","cardId":`),
    ]) expect(() => read(textBytes(value))).toThrow();
  });

  it("rejects noncanonical JSON, reordered members, malformed UTF-8 and oversized input", () => {
    const value = response();
    for (const wire of [" " + JSON.stringify(value), JSON.stringify(value, null, 2), JSON.stringify(value) + "{}"])
      expect(() => read(textBytes(wire))).toThrow();
    expect(() => read(bytes({ totalVisitCount: 1, schemaVersion: value.schemaVersion, visits: value.visits }))).toThrow();
    expect(() => read(new Uint8Array([0xc0, 0xaf]))).toThrow();
    expect(() => read(new Uint8Array(library.SAVED_PLACE_RECENT_VISITS_CAP + 1))).toThrow(/byte cap/);
  });
});

describe("ten-visit footprint board", () => {
  it.each([[0, 0], [1, 1], [4, 4], [5, 5], [9, 9], [10, 10], [11, 1], [20, 10], [21, 1], [Number.MAX_SAFE_INTEGER, 1]])(
    "shows %i retained visits as %i filled stamps", (total, expected) => {
      expect(library.getSavedPlaceVisitFootprintCount(total)).toBe(expected);
    },
  );
  it.each([-1, -0, 1.5, Number.NaN, Infinity, Number.MAX_SAFE_INTEGER + 1])("rejects invalid count %s", (value) => {
    expect(() => library.getSavedPlaceVisitFootprintCount(value)).toThrow();
  });
});
