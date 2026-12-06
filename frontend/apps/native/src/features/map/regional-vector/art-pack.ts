import manifest from '../../../../assets/regional-vector/illustrated-region/manifest.json';
import { ART_MODULES } from './art-modules';
import type { MapVisualStyleDocument } from '@pinpop/shared';
import type { ViewState } from '@maplibre/maplibre-react-native';
import type { NativeAssetSourceResolver } from '../native-user-approved-theme-assets';

export const ART_MANIFEST = manifest;
export const ART_PREFIX = 'dotolink-art-region-';
export const ART_BUDGET = {
  sources: 13,
  layers: 13,
  encodedBytes: 96 * 1024 ** 2,
  rgbaBytes: 32 * 1024 ** 2,
} as const;
// These are presentation choices; tests exercise their actual fractional boundaries.
export const ART_MIN_ZOOM = 14;
export const ART_MIDDLE_ZOOM = 14.2;
export const ART_DETAIL_ZOOM = 15;
export const ART_FOCUS_ZOOM = 17;
export type ArtLod = 'off' | 'overview' | 'middle' | 'detail';
export type ArtStatus = 'off' | 'preparing' | 'mounted' | 'fallback';
export type ArtView = Pick<ViewState, 'bounds' | 'zoom'>;
export type ArtCorners = [[number, number], [number, number], [number, number], [number, number]];
export type ArtEntry = (typeof manifest.entries)[number];
export type ArtPage = ArtEntry & { readonly uri: string };
export type ArtHistory = {
  readonly ready: Set<string>;
  readonly failed: Set<string>;
  readonly probe: { id: string | null; timedOut: boolean; listeners: Set<() => void> };
};
export const createArtHistory = (): ArtHistory => ({
  ready: new Set(),
  failed: new Set(),
  probe: { id: null, timedOut: false, listeners: new Set() },
});
const equal = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

export function validateArtManifest(input: unknown): input is typeof manifest {
  if (!input || typeof input !== 'object') return false;
  const m = input as typeof manifest;
  if (
    m.revision !== manifest.revision ||
    !equal(m.bounds, [127.0298, 37.53744728314696, 127.0642, 37.5526]) ||
    !equal(m.mercatorBounds, manifest.mercatorBounds) ||
    !equal(m.atlasSize, manifest.atlasSize) ||
    !equal(m.panels, manifest.panels) ||
    !equal(m.master, manifest.master) ||
    !equal(m.focus, manifest.focus) ||
    !Array.isArray(m.entries) ||
    m.entries.length !== manifest.entries.length ||
    ![m.sourceSnapshotSha256, m.gridSha256, m.exporterSha256].every(
      (s) => typeof s === 'string' && /^[a-f0-9]{64}$/.test(s),
    ) ||
    m.sourceSnapshotSha256 !== manifest.sourceSnapshotSha256 ||
    m.gridSha256 !== manifest.gridSha256 ||
    m.exporterSha256 !== manifest.exporterSha256
  )
    return false;
  let bytes = 0;
  const ids = new Set<string>();
  for (let i = 0; i < m.entries.length; i++) {
    const e = m.entries[i];
    if (
      !e ||
      !equal(e, manifest.entries[i]) ||
      ids.has(e.id) ||
      !e.id.startsWith(ART_PREFIX) ||
      !Object.hasOwn(ART_MODULES, e.file) ||
      !Number.isInteger(e.width) ||
      !Number.isInteger(e.height) ||
      e.width <= 0 ||
      e.height <= 0 ||
      e.width > 2048 ||
      e.height > 2048 ||
      !Number.isSafeInteger(e.encodedBytes) ||
      e.encodedBytes <= 0
    )
      return false;
    ids.add(e.id);
    bytes += e.encodedBytes;
  }
  return bytes <= ART_BUDGET.encodedBytes;
}

/** Release bundle files only; metadata selection never fetches or decodes an image. */
export function isLocalArtUri(uri: string) {
  return /^file:\/\/\/(?!\/)/.test(uri) && !/[?#\u0000-\u001f]/.test(uri);
}
export function resolveArtPage(
  entry: ArtEntry,
  resolve: NativeAssetSourceResolver,
): ArtPage | null {
  try {
    const module = ART_MODULES[entry.file];
    if (module === undefined) return null;
    const source = resolve(module);
    if (
      !source ||
      !isLocalArtUri(source.uri) ||
      source.width !== entry.width ||
      source.height !== entry.height
    )
      return null;
    return { ...entry, uri: source.uri };
  } catch {
    return null;
  }
}
export function artAnchor(style: MapVisualStyleDocument): string | null {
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
export function validArtView(view?: ArtView): view is ArtView {
  return (
    !!view &&
    Number.isFinite(view.zoom) &&
    Array.isArray(view.bounds) &&
    view.bounds.length === 4 &&
    view.bounds.every(Number.isFinite) &&
    view.bounds[0] < view.bounds[2] &&
    view.bounds[1] < view.bounds[3]
  );
}
export function artIntersects(a: readonly number[], b: readonly number[]) {
  return a[0]! < b[2]! && a[2]! > b[0]! && a[1]! < b[3]! && a[3]! > b[1]!;
}
export function selectArtLod(view?: ArtView): ArtLod {
  if (
    !validArtView(view) ||
    view.zoom < ART_MIN_ZOOM ||
    !artIntersects(view.bounds, manifest.bounds)
  )
    return 'off';
  return view.zoom >= ART_DETAIL_ZOOM
    ? 'detail'
    : view.zoom >= ART_MIDDLE_ZOOM
      ? 'middle'
      : 'overview';
}
export const artSelectionKey = (pages: readonly ArtEntry[]) => pages.map((p) => p.id).join('|');
export function artWithinBudget(pages: readonly ArtEntry[]) {
  const union = [...new Map(pages.map((p) => [p.id, p])).values()];
  return (
    union.length <= ART_BUDGET.sources &&
    union.reduce((n, p) => n + p.width * p.height * 4, 0) <= ART_BUDGET.rgbaBytes
  );
}
/** Whole-view LOD downgrade: never leave a random subset of detailed pages. */
export function selectArtPages(
  view?: ArtView,
  failed: ReadonlySet<string> = new Set(),
  held: readonly ArtEntry[] = [],
): readonly ArtEntry[] {
  const lod = selectArtLod(view);
  if (lod === 'off' || !view) return [];
  const visible = manifest.entries.filter((p) => artIntersects(view.bounds, p.bounds));
  const overview = visible.filter((p) => p.role === 'overview');
  if (overview.some((p) => failed.has(p.id))) return [];
  const focus = view.zoom >= ART_FOCUS_ZOOM ? visible.filter((p) => p.role === 'focus') : [];
  const levels =
    lod === 'detail'
      ? ['detail', 'middle', 'overview']
      : lod === 'middle'
        ? ['middle', 'overview']
        : ['overview'];
  for (const level of levels) {
    const pages = [
      ...overview,
      ...visible.filter((p) => p.role === level && p.role !== 'overview'),
    ];
    if (pages.some((p) => failed.has(p.id))) continue;
    if (
      focus.length &&
      !focus.some((p) => failed.has(p.id)) &&
      artWithinBudget([...held, ...pages, ...focus])
    )
      return [...pages, ...focus];
    if (artWithinBudget([...held, ...pages])) return pages;
  }
  // First release the previous detail set. The loader upgrades again after commit.
  return artWithinBudget([...held, ...overview]) ? overview : [];
}

/** Readability/dimensions only, never a native draw acknowledgement. */
export function preflightArt(options: {
  pages: readonly ArtPage[];
  measure: (uri: string, success: (w: number, h: number) => void, fail: () => void) => void;
  ready: () => void;
  fail: (ids: readonly string[]) => void;
}) {
  let retired = false;
  const pending = new Set(options.pages.map((p) => p.id));
  const finish = (failed?: readonly string[]) => {
    if (retired) return;
    retired = true;
    clearTimeout(timer);
    if (failed) options.fail(failed);
    else options.ready();
  };
  const timer = setTimeout(() => finish([...pending]), 3000);
  if (!pending.size || !artWithinBudget(options.pages)) finish([...pending]);
  let index = 0;
  const next = () => {
    if (retired) return;
    const page = options.pages[index++];
    if (!page) {
      finish();
      return;
    }
    try {
      if (!isLocalArtUri(page.uri)) {
        finish([page.id]);
        return;
      }
      options.measure(
        page.uri,
        (w, h) => {
          if (retired || !pending.has(page.id)) return;
          if (w !== page.width || h !== page.height) {
            finish([page.id]);
            return;
          }
          pending.delete(page.id);
          next();
        },
        () => finish([page.id]),
      );
    } catch {
      finish([page.id]);
    }
  };
  next();
  return () => {
    retired = true;
    clearTimeout(timer);
  };
}
