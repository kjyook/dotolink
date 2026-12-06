import { describe, expect, it } from "vitest";

import {
  MOCK_POI_BUILDING_FIXTURES,
  MOCK_POI_BUILDING_RENDER_INPUTS,
  toPoiBuildingRenderInput,
} from "./fixtures";
import type { GeoJsonPosition, PoiBuildingGeometry } from "./types";

function geometryRings(geometry: PoiBuildingGeometry): GeoJsonPosition[][] {
  return geometry.type === "Polygon"
    ? geometry.coordinates
    : geometry.coordinates.flat();
}

function pointIsOnSegment(
  [pointX, pointY]: GeoJsonPosition,
  [startX, startY]: GeoJsonPosition,
  [endX, endY]: GeoJsonPosition,
): boolean {
  const crossProduct =
    (pointY - startY) * (endX - startX) -
    (pointX - startX) * (endY - startY);

  if (Math.abs(crossProduct) > Number.EPSILON) return false;

  return (
    pointX >= Math.min(startX, endX) &&
    pointX <= Math.max(startX, endX) &&
    pointY >= Math.min(startY, endY) &&
    pointY <= Math.max(startY, endY)
  );
}

function ringContainsPoint(
  point: GeoJsonPosition,
  ring: GeoJsonPosition[],
): boolean {
  let inside = false;

  for (let index = 0, previous = ring.length - 1; index < ring.length; previous = index++) {
    const start = ring[previous]!;
    const end = ring[index]!;

    if (pointIsOnSegment(point, start, end)) return true;

    const crossesLatitude = (start[1] > point[1]) !== (end[1] > point[1]);

    if (!crossesLatitude) continue;

    const crossingLongitude =
      ((end[0] - start[0]) * (point[1] - start[1])) /
        (end[1] - start[1]) +
      start[0];

    if (point[0] < crossingLongitude) inside = !inside;
  }

  return inside;
}

function polygonContainsPoint(
  point: GeoJsonPosition,
  rings: GeoJsonPosition[][],
): boolean {
  const [exterior, ...holes] = rings;

  return (
    exterior !== undefined &&
    ringContainsPoint(point, exterior) &&
    holes.every((hole) => !ringContainsPoint(point, hole))
  );
}

function geometryContainsPoint(
  point: GeoJsonPosition,
  geometry: PoiBuildingGeometry,
): boolean {
  const polygons = geometry.type === "Polygon"
    ? [geometry.coordinates]
    : geometry.coordinates;

  return polygons.some((polygon) => polygonContainsPoint(point, polygon));
}

describe("synthetic POI building fixtures", () => {
  it("exports exactly one strict fixture per approved category", () => {
    expect(MOCK_POI_BUILDING_FIXTURES).toHaveLength(3);
    expect(MOCK_POI_BUILDING_FIXTURES.map(({ category }) => category)).toEqual([
      "cafe",
      "restaurant",
      "exhibition-popup",
    ]);
    expect(new Set(MOCK_POI_BUILDING_FIXTURES.map(({ id }) => id)).size).toBe(
      3,
    );

    for (const fixture of MOCK_POI_BUILDING_FIXTURES) {
      expect(fixture.schemaVersion).toBe(1);
      expect(fixture.origin).toBe("repository-synthetic");
      expect(fixture.id).toMatch(/^synthetic-seoul-/);
      expect(fixture.name).toContain("테스트");
      expect(fixture.anchor).toHaveLength(2);
      expect(["Polygon", "MultiPolygon"]).toContain(fixture.geometry.type);
    }
  });

  it("keeps valid Seoul coordinates and closed GeoJSON polygon rings", () => {
    for (const fixture of MOCK_POI_BUILDING_FIXTURES) {
      const [longitude, latitude] = fixture.anchor;

      expect(longitude).toBeGreaterThanOrEqual(126.8);
      expect(longitude).toBeLessThanOrEqual(127.2);
      expect(latitude).toBeGreaterThanOrEqual(37.4);
      expect(latitude).toBeLessThanOrEqual(37.7);

      for (const ring of geometryRings(fixture.geometry)) {
        expect(ring.length).toBeGreaterThanOrEqual(4);
        expect(ring.at(0)).toEqual(ring.at(-1));

        for (const [ringLongitude, ringLatitude] of ring) {
          expect(ringLongitude).toBeGreaterThanOrEqual(-180);
          expect(ringLongitude).toBeLessThanOrEqual(180);
          expect(ringLatitude).toBeGreaterThanOrEqual(-90);
          expect(ringLatitude).toBeLessThanOrEqual(90);
        }
      }
    }
  });

  it("keeps every canonical anchor inside its associated filled polygon area", () => {
    for (const fixture of MOCK_POI_BUILDING_FIXTURES) {
      expect(
        geometryContainsPoint(fixture.anchor, fixture.geometry),
        `${fixture.id} anchor must stay inside its associated footprint`,
      ).toBe(true);
    }
  });

  it("treats polygon holes as empty and accepts any filled MultiPolygon component", () => {
    const polygonWithHole = {
      type: "Polygon",
      coordinates: [
        [[0, 0], [4, 0], [4, 4], [0, 4], [0, 0]],
        [[1, 1], [3, 1], [3, 3], [1, 3], [1, 1]],
      ],
    } satisfies PoiBuildingGeometry;
    const separatedComponents = {
      type: "MultiPolygon",
      coordinates: [
        [[[0, 0], [1, 0], [1, 1], [0, 1], [0, 0]]],
        [[[3, 3], [4, 3], [4, 4], [3, 4], [3, 3]]],
      ],
    } satisfies PoiBuildingGeometry;

    expect(geometryContainsPoint([0.5, 2], polygonWithHole)).toBe(true);
    expect(geometryContainsPoint([0, 2], polygonWithHole)).toBe(true);
    expect(geometryContainsPoint([2, 2], polygonWithHole)).toBe(false);
    expect(geometryContainsPoint([1, 2], polygonWithHole)).toBe(false);
    expect(geometryContainsPoint([3.5, 3.5], separatedComponents)).toBe(true);
    expect(geometryContainsPoint([2, 2], separatedComponents)).toBe(false);
  });

  it("converts canonical fixtures without weakening their required data", () => {
    expect(MOCK_POI_BUILDING_RENDER_INPUTS).toEqual(
      MOCK_POI_BUILDING_FIXTURES.map(toPoiBuildingRenderInput),
    );

    for (const [index, fixture] of MOCK_POI_BUILDING_FIXTURES.entries()) {
      const renderInput = MOCK_POI_BUILDING_RENDER_INPUTS[index];

      expect(renderInput?.anchor).toBe(fixture.anchor);
      expect(renderInput?.geometry).toBe(fixture.geometry);
    }
  });
});
