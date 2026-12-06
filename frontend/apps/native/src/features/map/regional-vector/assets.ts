import paper from '../../../../assets/regional-vector/paper-v1.png';
import water from '../../../../assets/regional-vector/water-v1.png';
import roof from '../../../../assets/regional-vector/roof-v1.png';
import tree from '../../../../assets/regional-vector/tree-v1.png';
import manifest from '../../../../assets/regional-vector/image-manifest.json';
import { REGIONAL_BUDGET, REGIONAL_IMAGES } from './model';
import type {
  NativeAssetSourceResolver,
  NativeUserApprovedThemeImageEntry,
} from '../native-user-approved-theme-assets';

const MODULES: Readonly<Record<string, number>> = {
  'paper-v1.png': paper,
  'water-v1.png': water,
  'roof-v1.png': roof,
  'tree-v1.png': tree,
};
export const REGIONAL_IMAGE_MANIFEST = manifest;
export function validateImageManifest(value: unknown): boolean {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as typeof manifest;
  if (
    candidate.revision !== manifest.revision ||
    !Array.isArray(candidate.entries) ||
    candidate.entries.length !== 4 ||
    candidate.entries.length > REGIONAL_BUDGET.images
  )
    return false;
  const ids = new Set<string>();
  let bytes = 0,
    bitmap = 0;
  for (const e of candidate.entries) {
    if (
      !e ||
      typeof e.id !== 'string' ||
      ids.has(e.id) ||
      !(Object.values(REGIONAL_IMAGES) as readonly string[]).includes(e.id) ||
      !Object.hasOwn(MODULES, e.file) ||
      !['paper', 'water', 'roof', 'tree'].includes(e.role) ||
      e.id !== `dotolink-regional-${e.role}-v1` ||
      e.file !== `${e.role}-v1.png` ||
      !Number.isInteger(e.width) ||
      !Number.isInteger(e.height) ||
      e.width <= 0 ||
      e.height <= 0 ||
      e.width > REGIONAL_BUDGET.dimension ||
      e.height > REGIONAL_BUDGET.dimension ||
      !Number.isInteger(e.encodedBytes) ||
      e.encodedBytes <= 0 ||
      !/^[a-f0-9]{64}$/.test(e.sha256) ||
      e.pixelRatio !== (e.role === 'tree' ? 4 : 1)
    )
      return false;
    ids.add(e.id);
    bytes += e.encodedBytes;
    bitmap += e.width * e.height * 4;
  }
  return bytes <= REGIONAL_BUDGET.imageBytes && bitmap <= REGIONAL_BUDGET.bitmapBytes;
}
export function createRegionalImages(
  resolve: NativeAssetSourceResolver,
  occupied: readonly string[],
): Readonly<Record<string, NativeUserApprovedThemeImageEntry>> | null {
  if (!validateImageManifest(manifest) || manifest.entries.some((e) => occupied.includes(e.id)))
    return null;
  const images: Record<string, NativeUserApprovedThemeImageEntry> = {};
  try {
    for (const e of manifest.entries) {
      const source = resolve(MODULES[e.file]!);
      if (
        !source?.uri ||
        !Number.isFinite(source.width) ||
        !Number.isFinite(source.height) ||
        source.width !== e.width ||
        source.height !== e.height
      )
        return null;
      images[e.id] = { source: { ...source, scale: e.pixelRatio }, sdf: false };
    }
    return Object.freeze(images);
  } catch {
    return null;
  }
}
