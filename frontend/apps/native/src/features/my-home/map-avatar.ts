import {
  createDefaultMyHomeSelection,
  readMyHomeSelection,
  type MyHomeSelection,
} from '@pinpop/shared/my-home-customization';
import { avatarAssetId } from './assets/delivery-manifest';
import { nativeMyHomeArtworkCache } from './assets/delivery-native';

/** Only an explicitly supplied committed selection; no private state GET in the resolver. */
export async function selectNativeMyHomeMapAvatar(value: MyHomeSelection) {
  const selection = readMyHomeSelection(value);
  const file = await nativeMyHomeArtworkCache().acquire(avatarAssetId(selection), 1);
  return {
    id: file.key,
    source: { uri: file.uri },
    width: file.record.width,
    height: file.record.height,
    pixelRatio: file.record.width / 64,
    release: file.release,
  };
}

/** Public ranking projection: only the body and outfit ids, never another owner's room. */
export type RankingAvatar = Readonly<{ bodyId: string; outfitId: string | null }>;

const RANKING_AVATAR_CONCURRENCY = 2;
let rankingInFlight = 0;
const rankingQueue: (() => void)[] = [];
/** Thrown when the row unmounted while its avatar waited for a slot; nothing was fetched. */
export class RankingAvatarCancelled extends Error {}
async function rankingSlot<T>(task: () => Promise<T>, live: () => boolean): Promise<T> {
  if (rankingInFlight >= RANKING_AVATAR_CONCURRENCY)
    await new Promise<void>((resolve) => rankingQueue.push(resolve));
  if (!live()) {
    // Hand the slot straight to the next waiter so off-screen rows never fetch ahead of visible ones.
    rankingQueue.shift()?.();
    throw new RankingAvatarCancelled();
  }
  rankingInFlight += 1;
  try {
    return await task();
  } finally {
    rankingInFlight -= 1;
    rankingQueue.shift()?.();
  }
}

/**
 * Resolves another player's ranking avatar through the same artwork cache as the map avatar,
 * at most two at a time. Unknown catalog ids reject so the caller keeps its placeholder. A row that
 * unmounted while queued (`live()` false) is skipped before any download starts.
 */
export function selectNativeMyHomeRankingAvatar(avatar: RankingAvatar, live: () => boolean = () => true) {
  const base = createDefaultMyHomeSelection();
  return rankingSlot(
    () => selectNativeMyHomeMapAvatar({ ...base, bodyId: avatar.bodyId, outfitId: avatar.outfitId } as MyHomeSelection),
    live,
  );
}
