export type Position = readonly [number, number];
export type Bounds = readonly [number, number, number, number];
export type DetailGeometry =
  | { readonly type: 'Point'; readonly coordinates: Position }
  | { readonly type: 'LineString'; readonly coordinates: readonly Position[] }
  | { readonly type: 'MultiLineString'; readonly coordinates: readonly (readonly Position[])[] }
  | { readonly type: 'Polygon'; readonly coordinates: readonly (readonly Position[])[] };
export interface DetailFeature {
  readonly type: 'Feature';
  readonly id: string;
  readonly geometry: DetailGeometry;
  readonly properties: {
    readonly id: string;
    readonly osmId: string;
    readonly kind: 'roof' | 'ridge' | 'tree';
    readonly cell: string;
    readonly priority: number;
    readonly colour?: string;
    readonly sparse?: boolean;
    readonly rotation?: number;
    readonly canopyRadiusMeters?: number;
  };
}
export interface DetailCollection {
  readonly type: 'FeatureCollection';
  readonly features: readonly DetailFeature[];
}
export const EMPTY_DETAILS: DetailCollection = Object.freeze({
  type: 'FeatureCollection',
  features: Object.freeze([]),
});
export const REGIONAL_BUDGET = Object.freeze({
  images: 8,
  dimension: 512,
  bitmapBytes: 8 * 1024 ** 2,
  imageBytes: 4 * 1024 ** 2,
  geojsonBytes: 2 * 1024 ** 2,
  features: 8_000,
  coordinates: 100_000,
  activePlants: 600,
  activeRoofs: 1_200,
  sources: 3,
  layers: 16,
});
export const REGIONAL_REVISION = 'dotolink-seongsu-vector-v1';
export const DETAIL_SOURCE_ID = 'dotolink-regional-details-v1';
export const REGIONAL_IMAGES = Object.freeze({
  paper: 'dotolink-regional-paper-v1',
  water: 'dotolink-regional-water-v1',
  roof: 'dotolink-regional-roof-v1',
  tree: 'dotolink-regional-tree-v1',
});
export const REGIONAL_PALETTE = Object.freeze({
  ground: '#F2E3C8',
  road: '#F7EAD1',
  cream: '#D8C8AA',
  clay: '#BC795B',
  ink: '#665044',
  green: '#8A9860',
  forest: '#657D68',
  water: '#9DBFB5',
});
