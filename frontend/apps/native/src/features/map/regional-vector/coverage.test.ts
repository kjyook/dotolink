import { describe, expect, it } from 'vitest';
import { isRoofCovered, retainCoveredDetails } from './coverage';
import type { DetailFeature, Position } from './model';
const box = (a: number, b: number, c: number, d: number): Position[] => [
  [a, b],
  [c, b],
  [c, d],
  [a, d],
  [a, b],
];
const roof = (ring: Position[]): DetailFeature => ({
  type: 'Feature',
  id: 'fixture',
  properties: {
    id: 'fixture',
    osmId: 'way/1',
    cell: '0:0',
    priority: 1,
    kind: 'roof',
    colour: '#D8C8AA',
  },
  geometry: { type: 'Polygon', coordinates: [ring] },
});
describe('provider coverage omission', () => {
  it('accepts contained original geometry and excludes a shifted footprint, courtyard and concavity crossing', () => {
    const original = roof(box(2, 2, 8, 8));
    expect(isRoofCovered(original, [box(0, 0, 10, 10)])).toBe(true);
    expect(isRoofCovered(original, [box(4, 0, 10, 10)])).toBe(false);
    expect(isRoofCovered(original, [box(0, 0, 10, 10), box(4, 4, 6, 6)])).toBe(false);
    expect(
      isRoofCovered(original, [
        [
          [0, 0],
          [10, 0],
          [10, 10],
          [6, 10],
          [6, 4],
          [4, 4],
          [4, 10],
          [0, 10],
          [0, 0],
        ],
      ]),
    ).toBe(false);
    const data = { type: 'FeatureCollection' as const, features: [original] };
    const provider = [
      {
        type: 'Feature' as const,
        properties: {},
        geometry: {
          type: 'Polygon' as const,
          coordinates: [box(0, 0, 10, 10).map((point) => [...point])],
        },
      },
    ];
    expect(retainCoveredDetails(data, provider)).toBe(data);
    expect(retainCoveredDetails(data, []).features).toEqual([]);
    expect(provider[0]!.geometry.coordinates).toEqual([box(0, 0, 10, 10)]);
  });
  it('keeps a courtyard already present in both shapes and conservatively omits over-budget coverage', () => {
    const original = {
      ...roof(box(1, 1, 9, 9)),
      geometry: { type: 'Polygon' as const, coordinates: [box(1, 1, 9, 9), box(3, 3, 7, 7)] },
    };
    expect(isRoofCovered(original, [box(0, 0, 10, 10), box(4, 4, 6, 6)])).toBe(true);
    const data = { type: 'FeatureCollection' as const, features: [original] };
    expect(retainCoveredDetails(data, Array(3001).fill({})).features).toEqual([]);
  });
  it('omits ridge crossings through courtyard vertices and collinear boundary contact', () => {
    const ridge: DetailFeature = {
      ...roof(box(0, 0, 1, 1)),
      properties: { id: 'fixture', osmId: 'way/1', cell: '0:0', priority: 1, kind: 'ridge' },
      geometry: {
        type: 'LineString',
        coordinates: [
          [1, 5],
          [9, 5],
        ],
      },
    };
    expect(
      isRoofCovered(ridge, [
        box(0, 0, 10, 10),
        [
          [2, 5],
          [3, 6],
          [4, 5],
          [3, 4],
          [2, 5],
        ],
      ]),
    ).toBe(false);
    expect(isRoofCovered(ridge, [box(0, 0, 10, 10), box(2, 5, 4, 6)])).toBe(false);
  });
});
