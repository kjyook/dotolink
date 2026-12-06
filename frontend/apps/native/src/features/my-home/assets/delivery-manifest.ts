import pinned from '../../../../assets/my-home/delivery/my-home-v4-r1/manifest.json';
import { MY_HOME_CATALOG, type MyHomeSelection } from '@pinpop/shared/my-home-customization';

export const MY_HOME_RELEASE = Object.freeze({
  releaseId: 'my-home-v4-r1',
  catalogVersion: 'my-home-v4',
  geometryVersion: 'squirrel-motion-v3',
  manifestSha256: 'c436dd30c7f78a69d59ad3d0937eec0cddd4764e213ca068876b5d3339c7392c',
});
export const MANIFEST_LIMIT = 256 * 1024;
/** 12 colors x (none + 12 outfits) x two densities, 29 thumbnails and five themes x two views. */
export const MY_HOME_DELIVERY_COUNT = 12 * 13 * 2 + 29 + 5 * 2;
export const IMAGE_LIMIT = 8 * 1024 * 1024;
export const CACHE_LIMIT = 128 * 1024 * 1024;
export interface DeliveryRecord {
  readonly id: string;
  readonly scale: 1 | 2;
  readonly key: string;
  readonly bytes: number;
  readonly width: number;
  readonly height: number;
  readonly mime: 'image/webp';
  readonly sha256: string;
}
export type DeliveryManifest = Omit<typeof pinned, 'assets'> & {
  readonly assets: readonly DeliveryRecord[];
};
export type AssetFailureReason =
  | 'status'
  | 'timeout'
  | 'size'
  | 'mime'
  | 'hash'
  | 'dimensions'
  | 'storage'
  | 'stale'
  | 'manifest'
  | 'configuration';
export class MyHomeAssetFailure extends Error {
  constructor(readonly reason: AssetFailureReason) {
    super(`MyHome artwork ${reason}`);
  }
}
export const assetFailure = (reason: AssetFailureReason): never => {
  throw new MyHomeAssetFailure(reason);
};
export function assetRecord(id: string, scale: 1 | 2): DeliveryRecord {
  const record = pinned.assets.find((record) => record.id === id && record.scale === scale);
  if (!record) return assetFailure('manifest');
  return record as DeliveryRecord;
}
export function avatarAssetId(selection: MyHomeSelection) {
  return `avatar.${selection.bodyId.slice(5)}.${selection.outfitId?.slice(7) ?? 'none'}`;
}
const exact = (value: unknown, keys: readonly string[]): Record<string, unknown> => {
  if (
    !value ||
    typeof value !== 'object' ||
    Array.isArray(value) ||
    Object.keys(value).sort().join('\0') !== [...keys].sort().join('\0')
  )
    return assetFailure('manifest');
  return value as Record<string, unknown>;
};
/** Strict bounded UTF-8 JSON; decoded duplicate keys and unknown inventory are rejected. */
export function readDeliveryManifest(bytes: Uint8Array): DeliveryManifest {
  if (!bytes.length || bytes.length > MANIFEST_LIMIT) return assetFailure('size');
  let text: string, value: unknown;
  try {
    text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
    value = JSON.parse(text);
  } catch {
    return assetFailure('manifest');
  }
  const stack: (Set<string> | null)[] = [];
  for (let i = 0; i < text.length; i++) {
    const char = text[i];
    if (char === '{' || char === '[') {
      stack.push(char === '{' ? new Set() : null);
      if (stack.length > 12) return assetFailure('manifest');
    } else if (char === '}' || char === ']') stack.pop();
    else if (char === '"') {
      const start = i++;
      while (text[i] !== '"') {
        if (text[i] === '\\') i++;
        i++;
      }
      let next = i + 1;
      while (next < text.length && /\s/.test(text[next]!)) next++;
      if (text[next] === ':') {
        const key = JSON.parse(text.slice(start, i + 1)) as string,
          keys = stack.at(-1);
        if (!keys || keys.has(key)) return assetFailure('manifest');
        keys.add(key);
      }
    }
  }
  const manifest = exact(value, [
    'schemaVersion',
    'catalogVersion',
    'releaseId',
    'geometryVersion',
    'assets',
  ]);
  for (const key of ['schemaVersion', 'catalogVersion', 'releaseId', 'geometryVersion'] as const)
    if (manifest[key] !== pinned[key]) return assetFailure('manifest');
  if (!Array.isArray(manifest['assets']) || manifest['assets'].length !== MY_HOME_DELIVERY_COUNT)
    return assetFailure('manifest');
  const seen = new Set<string>();
  let total = 0;
  for (const value of manifest['assets']) {
    const r = exact(value, ['id', 'scale', 'key', 'bytes', 'width', 'height', 'mime', 'sha256']);
    const expected = pinned.assets.find((a) => a.id === r['id'] && a.scale === r['scale']);
    const identity = `${r['id']}@${r['scale']}`;
    if (!expected || seen.has(identity) || Object.entries(expected).some(([k, v]) => r[k] !== v))
      return assetFailure('manifest');
    seen.add(identity);
    total += expected.bytes;
    if (expected.bytes > IMAGE_LIMIT || expected.width > 2048 || expected.height > 2048)
      return assetFailure('size');
  }
  if (total > 40 * 1024 * 1024 || MY_HOME_CATALOG.length !== 29) return assetFailure('manifest');
  return value as DeliveryManifest;
}
