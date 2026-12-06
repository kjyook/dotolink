import type { MockPoiBuildingFixture, PoiBuildingRenderInput } from "./types";

export const MOCK_POI_BUILDING_FIXTURES: readonly MockPoiBuildingFixture[] = [
  {
    schemaVersion: 1,
    origin: "repository-synthetic",
    id: "synthetic-seoul-cafe-01",
    name: "PinPop 테스트 카페",
    category: "cafe",
    anchor: [126.9784, 37.5665],
    geometry: {
      type: "Polygon",
      coordinates: [
        [
          [126.97831, 37.56644],
          [126.97849, 37.56644],
          [126.97849, 37.56656],
          [126.97831, 37.56656],
          [126.97831, 37.56644],
        ],
      ],
    },
  },
  {
    schemaVersion: 1,
    origin: "repository-synthetic",
    id: "synthetic-seoul-restaurant-01",
    name: "PinPop 테스트 식당",
    category: "restaurant",
    anchor: [126.9792, 37.56615],
    geometry: {
      type: "Polygon",
      coordinates: [
        [
          [126.97908, 37.56608],
          [126.97932, 37.56608],
          [126.97932, 37.56622],
          [126.97908, 37.56622],
          [126.97908, 37.56608],
        ],
      ],
    },
  },
  {
    schemaVersion: 1,
    origin: "repository-synthetic",
    id: "synthetic-seoul-exhibition-popup-01",
    name: "PinPop 테스트 전시 팝업",
    category: "exhibition-popup",
    anchor: [126.9776, 37.56685],
    geometry: {
      type: "MultiPolygon",
      coordinates: [
        [
          [
            [126.97748, 37.56678],
            [126.97763, 37.56678],
            [126.97763, 37.56691],
            [126.97748, 37.56691],
            [126.97748, 37.56678],
          ],
        ],
        [
          [
            [126.97766, 37.56681],
            [126.97775, 37.56681],
            [126.97775, 37.56689],
            [126.97766, 37.56689],
            [126.97766, 37.56681],
          ],
        ],
      ],
    },
  },
];

export function toPoiBuildingRenderInput(
  fixture: MockPoiBuildingFixture,
): PoiBuildingRenderInput {
  return {
    id: fixture.id,
    name: fixture.name,
    category: fixture.category,
    anchor: fixture.anchor,
    geometry: fixture.geometry,
  };
}

export const MOCK_POI_BUILDING_RENDER_INPUTS: readonly PoiBuildingRenderInput[] =
  MOCK_POI_BUILDING_FIXTURES.map(toPoiBuildingRenderInput);
