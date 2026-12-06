import catalog from '../../../../assets/regional-vector/illustrated-regions/catalog.json';
import busanLicense from '../../../../assets/regional-vector/illustrated-regions/busan-seomyeon-jeonpo/source-license.json';
import daeguLicense from '../../../../assets/regional-vector/illustrated-regions/daegu-central/source-license.json';
import seoulLicense from '../../../../assets/regional-vector/illustrated-regions/seoul-city/source-license.json';
import busanRuntime from '../../../../assets/regional-vector/illustrated-regions/busan-seomyeon-jeonpo/runtime.json';
import daeguRuntime from '../../../../assets/regional-vector/illustrated-regions/daegu-central/runtime.json';
export type ArtRegionId = 'seongsu' | 'busan-seomyeon-jeonpo' | 'daegu-central' | 'seoul-city' | 'daegu-city' | 'busan-city';
export interface ArtRegion {
  readonly id: ArtRegionId;
  readonly bounds: readonly number[];
  readonly maxzoom: 18 | 19;
  readonly focusBounds?: readonly number[];
  readonly available: boolean;
  readonly municipal?: boolean;
  readonly maskSha256?: string;
  readonly attribution: string;
  readonly release: string;
}
export const ART_REGIONS: readonly ArtRegion[] = catalog.map((region) => ({
  ...region, id: region.id as ArtRegionId, maxzoom: region.maxzoom as 18 | 19,
  release: `/maps/${region.id}/release.json`,
  available: region.id === busanRuntime.region ? busanRuntime.available :
    region.id === daeguRuntime.region ? daeguRuntime.available : region.available,
  attribution: region.id === busanLicense.region ? busanLicense.attribution :
    region.id === daeguLicense.region ? daeguLicense.attribution :
    region.id === seoulLicense.region ? seoulLicense.attribution : '© OpenStreetMap contributors · ODbL',
}));
export const availableArtRegions = () => ART_REGIONS.filter((region) => region.available);
export const artRegion = (id: string): ArtRegion => {
  const region = ART_REGIONS.find((region) => region.id === id);
  if (!region) throw new Error('ART_RELEASE_INVALID');
  return region;
};
const mercatorY = (lat: number) => Math.log(Math.tan(Math.PI / 4 + lat * Math.PI / 360));
/** Deterministic greatest Mercator intersection; no retained viewport coordinates. */
export function selectArtRegion(bounds: readonly number[], regions = availableArtRegions()) {
  if (bounds.length !== 4 || !bounds.every(Number.isFinite) || bounds[0]! >= bounds[2]! ||
      bounds[1]! >= bounds[3]! || bounds[1]! <= -85.051129 || bounds[3]! >= 85.051129) return null;
  let selected: ArtRegion | null = null, largest = 0;
  for (const region of regions) {
    if (!region.available) continue;
    const b = region.bounds;
    const west = Math.max(bounds[0]!, b[0]!), south = Math.max(bounds[1]!, b[1]!);
    const east = Math.min(bounds[2]!, b[2]!), north = Math.min(bounds[3]!, b[3]!);
    const area = east > west && north > south ? (east - west) * (mercatorY(north) - mercatorY(south)) : 0;
    if (area > largest || (area > 0 && area === largest && (Number(region.municipal === true) > Number(selected!.municipal === true) ||
        region.municipal === selected!.municipal && region.id < selected!.id))) {
      selected = region; largest = area;
    }
  }
  return selected;
}

/** Only the two pre-enabled cities may fall back to their existing neighborhood. */
export function artRegionCandidates(bounds: readonly number[], regions = availableArtRegions()) {
  const preferred = selectArtRegion(bounds, regions);
  if (!preferred) return [];
  const fallbackId = preferred.id === 'daegu-city' ? 'daegu-central' :
    preferred.id === 'busan-city' ? 'busan-seomyeon-jeonpo' : null;
  const fallback = fallbackId && selectArtRegion(bounds, regions.filter((r) => r.id === fallbackId));
  return fallback ? [preferred, fallback] : [preferred];
}
