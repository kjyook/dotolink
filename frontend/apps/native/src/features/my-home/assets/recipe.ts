import {
  MY_HOME_CATALOG,
  readMyHomeSelection,
  type MyHomeItemId,
  type MyHomeSelection,
} from '@pinpop/shared/my-home-customization';
import pinned from '../../../../assets/my-home/delivery/my-home-v4-r1/manifest.json';
import {
  MY_HOME_RELEASE,
  assetRecord,
  avatarAssetId,
  type DeliveryRecord,
} from './delivery-manifest';

export type MyHomeLayerId = string;
export interface MyHomeLayer {
  readonly space: 'avatar' | 'room' | 'thumbnail';
  readonly width: number;
  readonly height: number;
  readonly bodyId?: string;
  readonly outfitId?: string | null;
  readonly itemId?: string;
  readonly order: number;
  readonly origin: readonly [number, number];
  readonly pivot: readonly [number, number];
  readonly files: readonly DeliveryRecord[];
}
export interface MyHomeDrawLayer {
  readonly id: MyHomeLayerId;
  readonly asset: MyHomeLayer;
  readonly x: number;
  readonly y: number;
}
export interface MyHomeSceneRecipe {
  readonly avatar: readonly [MyHomeDrawLayer];
  readonly room: readonly MyHomeDrawLayer[];
  readonly avatarRect: readonly number[];
  readonly layerCount: number;
}
const layers: Record<string, MyHomeLayer> = {};
const avatars: Record<string, string> = {};
for (const r of pinned.assets) {
  if (layers[r.id]) continue;
  const avatar = r.id.startsWith('avatar.'),
    thumbnail = r.id.endsWith('.thumbnail');
  const [, body, outfit] = r.id.split('.');
  const files = pinned.assets.filter((file) => file.id === r.id) as DeliveryRecord[];
  layers[r.id] = Object.freeze({
    space: avatar ? 'avatar' : thumbnail ? 'thumbnail' : 'room',
    width: r.width,
    height: r.height,
    order: avatar ? 1 : 0,
    origin: [0, 0] as const,
    pivot: avatar ? ([256, 256] as const) : ([0, 0] as const),
    files,
    ...(avatar
      ? { bodyId: `body.${body}`, outfitId: outfit === 'none' ? null : `outfit.${outfit}` }
      : { itemId: r.id.replace(/\.(?:hero|preview|thumbnail)$/, '') }),
  });
  if (avatar) avatars[`body.${body}|${outfit === 'none' ? '-' : `outfit.${outfit}`}`] = r.id;
}
export const MY_HOME_ASSET_MANIFEST = Object.freeze({
  ...MY_HOME_RELEASE,
  layers: Object.freeze(layers),
  avatars: Object.freeze(avatars),
  items: Object.freeze(
    Object.fromEntries(
      MY_HOME_CATALOG.map((item) => [item.id, { ...item, thumbnail: `${item.id}.thumbnail` }]),
    ),
  ),
  roomAvatarRect: Object.freeze([468, 425, 245, 245]),
  maxLayers: 2,
});
export function getMyHomeAssetLayer(id: string): MyHomeLayer {
  if (!Object.hasOwn(layers, id)) throw new Error('Missing my-home delivery asset');
  return layers[id]!;
}
export function getMyHomeAssetCacheKey(id: MyHomeLayerId, scale: 1 | 2): string {
  const r = assetRecord(id, scale);
  return `${MY_HOME_RELEASE.releaseId}:${MY_HOME_RELEASE.manifestSha256}:${MY_HOME_RELEASE.geometryVersion}:${id}@${scale}:${r.sha256}`;
}
export function getMyHomeThumbnail(id: MyHomeItemId): MyHomeLayerId {
  const key = `${id}.thumbnail`;
  getMyHomeAssetLayer(key);
  return key;
}
/** Geometry is build-owned. Remote records cannot add room layers or change the avatar anchor. */
export function resolveMyHomeScene(value: MyHomeSelection, immersive = false): MyHomeSceneRecipe {
  const selection = readMyHomeSelection(value),
    id = avatarAssetId(selection);
  const avatar = { id, asset: getMyHomeAssetLayer(id), x: 0, y: 0 };
  if (avatar.asset.bodyId !== selection.bodyId || avatar.asset.outfitId !== selection.outfitId)
    throw new Error('Mismatched complete my-home avatar');
  const roomId = `${selection.home.themeId}.${immersive ? 'hero' : 'preview'}`;
  return {
    avatar: [avatar],
    room: [{ id: roomId, asset: getMyHomeAssetLayer(roomId), x: 0, y: 0 }],
    avatarRect: MY_HOME_ASSET_MANIFEST.roomAvatarRect,
    layerCount: 2,
  };
}
