import grass from '../../../../assets/regional-vector/grass-v2.png';
import light from '../../../../assets/regional-vector/canopy-light-v2.png';
import dark from '../../../../assets/regional-vector/canopy-dark-v2.png';
import shrub from '../../../../assets/regional-vector/shrub-v2.png';
import manifest from '../../../../assets/regional-vector/forest-image-manifest-v2.json';
import base from '../../../../assets/regional-vector/image-manifest.json';
import { REGIONAL_BUDGET } from './model';
import { FOREST_IMAGES } from './forest-pack';
import type {
  NativeAssetSourceResolver,
  NativeUserApprovedThemeImageEntry,
} from '../native-user-approved-theme-assets';

const modules: Readonly<Record<string, number>> = {
  'grass-v2.png': grass,
  'canopy-light-v2.png': light,
  'canopy-dark-v2.png': dark,
  'shrub-v2.png': shrub,
};
export function validateForestImages(value: unknown): boolean {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as typeof manifest;
  if (
    candidate.revision !== manifest.revision ||
    !Array.isArray(candidate.entries) ||
    candidate.entries.length !== 4
  )
    return false;
  const all = [...base.entries, ...candidate.entries];
  if (all.length > REGIONAL_BUDGET.images || new Set(all.map((e) => e.id)).size !== all.length)
    return false;
  for (const e of candidate.entries) {
    if (
      !e ||
      !(Object.values(FOREST_IMAGES) as string[]).includes(e.id) ||
      e.id !== `dotolink-forest-${e.role}-v2` ||
      e.file !== `${e.role}-v2.png` ||
      !Object.hasOwn(modules, e.file) ||
      e.width !== 256 ||
      e.height !== 256 ||
      e.pixelRatio !== (e.role === 'grass' ? 1 : 4) ||
      !Number.isInteger(e.encodedBytes) ||
      e.encodedBytes <= 0 ||
      !/^[a-f0-9]{64}$/.test(e.sha256)
    )
      return false;
  }
  return (
    all.reduce((sum, e) => sum + e.width * e.height * 4, 0) <= REGIONAL_BUDGET.bitmapBytes &&
    all.reduce((sum, e) => sum + e.encodedBytes, 0) <= REGIONAL_BUDGET.imageBytes
  );
}
export function createForestImages(
  resolve: NativeAssetSourceResolver,
  occupied: readonly string[],
) {
  if (!validateForestImages(manifest) || manifest.entries.some((e) => occupied.includes(e.id)))
    return null;
  const images: Record<string, NativeUserApprovedThemeImageEntry> = {};
  try {
    for (const e of manifest.entries) {
      const source = resolve(modules[e.file]!);
      if (!source?.uri || source.width !== e.width || source.height !== e.height) return null;
      images[e.id] = { source: { ...source, scale: e.pixelRatio }, sdf: false };
    }
    return images;
  } catch {
    return null;
  }
}
