import type { MapVisualStyleDocument } from '@pinpop/shared';
import type { ViewState } from '@maplibre/maplibre-react-native';

export const ART_ORIGIN = 'https://dev.dotolink.example';
export { ART_REGIONS, artRegion, selectArtRegion } from './regions';
import { artRegion, selectArtRegion, type ArtRegion, type ArtRegionId } from './regions';
// Retained public Seongsu profile for existing source consumers.
export const ART_REGION = { ...artRegion('seongsu'), focusBounds: artRegion('seongsu').focusBounds! };
export const ART_CACHE_BYTES = 128 * 1024 ** 2;
export const ART_MIN_ZOOM = 14;
/** Camera zoom differs from canonical XYZ zoom for the existing dense 256px source. */
export const artDisplayMinimumZoom = (logicalTileSize: 256 | 512) =>
  ART_MIN_ZOOM - Math.log2(512 / logicalTileSize);
export const ART_FOCUS_ZOOM = 17;
/** Stored XYZ images stay 512px. A smaller logical tile requests one finer LOD. */
export function artLogicalTileSize(pixelRatio: number): 256 | 512 {
  return Number.isFinite(pixelRatio) && pixelRatio >= 2 ? 256 : 512;
}
export type ArtStatus = 'off' | 'preparing' | 'mounted' | 'fallback';
export type ArtReason = 'ART_CACHE_UNAVAILABLE' | 'ART_RELEASE_INVALID' | 'ART_RELEASE_UNAVAILABLE';
export type ArtView = Pick<ViewState, 'bounds' | 'zoom'>;
export interface RasterConfig {
  readonly tiles: string[];
  readonly minzoom: number;
  readonly maxzoom: number;
  readonly tileSize: 512;
  readonly scheme: 'xyz';
  readonly attribution: string;
}
export interface RasterPack {
  readonly region: ArtRegionId;
  readonly revision: string;
  readonly base: RasterConfig;
  readonly focus?: RasterConfig;
}
export type ArtHistory = {
  readonly ready: Set<string>;
  readonly failed: Set<string>;
  readonly packs: Map<string, RasterPack>;
  readonly probe: { id: string | null; timedOut: boolean; listeners: Set<() => void> };
  readonly reasons: Map<ArtRegionId, ArtReason>;
  reason?: ArtReason;
};
export const createArtHistory = (): ArtHistory => ({
  ready: new Set(),
  failed: new Set(),
  packs: new Map(),
  reasons: new Map(),
  probe: { id: null, timedOut: false, listeners: new Set() },
});
export function intersects(a: readonly number[], b: readonly number[]) {
  return (
    a.length === 4 &&
    a.every(Number.isFinite) &&
    a[0]! < a[2]! &&
    a[1]! < a[3]! &&
    a[0]! < b[2]! &&
    a[2]! > b[0]! &&
    a[1]! < b[3]! &&
    a[3]! > b[1]!
  );
}
export function rasterVisible(view?: ArtView) {
  return (
    !!view &&
    Number.isFinite(view.zoom) &&
    view.zoom >= ART_MIN_ZOOM &&
    !!selectArtRegion(view.bounds)
  );
}
export function artAnchor(style: MapVisualStyleDocument) {
  if (
    Object.keys(style.sources ?? {}).some((id) => id.startsWith('dotolink-art-')) ||
    style.layers.some((l) => l.id.startsWith('dotolink-art-'))
  )
    return null;
  return (
    style.layers.find(
      (l) =>
        l.type === 'symbol' &&
        (l.layout as Record<string, unknown> | undefined)?.visibility !== 'none',
    )?.id ?? null
  );
}
const isObject = (v: unknown): v is Record<string, unknown> =>
  !!v && typeof v === 'object' && !Array.isArray(v);
const exactKeys = (v: Record<string, unknown>, keys: string[]) =>
  Object.keys(v).sort().join('|') === keys.sort().join('|');
const sameBounds = (v: unknown, b: readonly number[]) =>
  Array.isArray(v) &&
  v.length === 4 &&
  v.every((n, i) => typeof n === 'number' && Number.isFinite(n) && Math.abs(n - b[i]!) < 1e-9);
export function validateRelease(v: unknown, region: ArtRegion = ART_REGION): {
  revision: string;
  base: { path: string; sha256: string };
  focus?: { path: string; sha256: string };
} {
  if (
    !isObject(v) ||
    !exactKeys(v, [
      'schemaVersion',
      'region',
      'bounds',
      'revision',
      'base',
      ...(v.focus === undefined ? [] : ['focus']),
    ]) ||
    v.schemaVersion !== 1 ||
    v.region !== region.id ||
    !sameBounds(v.bounds, region.bounds) ||
    typeof v.revision !== 'string' ||
    !/^[a-f0-9]{64}$/.test(v.revision)
  )
    throw new Error('ART_RELEASE_INVALID');
  if (v.focus !== undefined && !region.focusBounds) throw new Error('ART_RELEASE_INVALID');
  const revision = v.revision;
  const part = (role: string, raw: unknown) => {
    if (
      !isObject(raw) ||
      !exactKeys(raw, ['path', 'sha256']) ||
      raw.path !== `/maps/${region.id}/${revision}/${role}/tilejson.json` ||
      typeof raw.sha256 !== 'string' ||
      !/^[a-f0-9]{64}$/.test(raw.sha256)
    )
      throw new Error('ART_RELEASE_INVALID');
    return { path: raw.path as string, sha256: raw.sha256 };
  };
  return {
    revision,
    base: part('base', v.base),
    ...(v.focus === undefined ? {} : { focus: part('focus', v.focus) }),
  };
}
export function validateTileJSON(
  v: unknown,
  revision: string,
  role: 'base' | 'focus',
  region: ArtRegion = ART_REGION,
): RasterConfig {
  const minzoom = role === 'base' ? 14 : 17,
    maxzoom = role === 'base' ? region.maxzoom : 19;
  if (role === 'focus' && !region.focusBounds) throw new Error('ART_RELEASE_INVALID');
  if (
    !isObject(v) ||
    !exactKeys(v, [
      'tilejson',
      'scheme',
      'tileSize',
      'bounds',
      'minzoom',
      'maxzoom',
      'tiles',
      'attribution',
    ]) ||
    v.tilejson !== '3.0.0' ||
    v.scheme !== 'xyz' ||
    v.tileSize !== 512 ||
    v.minzoom !== minzoom ||
    v.maxzoom !== maxzoom ||
    !sameBounds(v.bounds, role === 'base' ? region.bounds : region.focusBounds!) ||
    !Array.isArray(v.tiles) ||
    v.tiles.length !== 1 ||
    v.tiles[0] !== `${ART_ORIGIN}/maps/${region.id}/${revision}/${role}/tiles/{z}/{x}/{y}` ||
    v.attribution !== region.attribution
  )
    throw new Error('ART_RELEASE_INVALID');
  return {
    tiles: [v.tiles[0]],
    minzoom,
    maxzoom,
    tileSize: 512,
    scheme: 'xyz',
    attribution: v.attribution,
  };
}
