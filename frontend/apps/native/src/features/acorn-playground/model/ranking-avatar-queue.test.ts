import { beforeEach, describe, expect, it, vi } from 'vitest';

const acquire = vi.fn();
vi.mock('../../my-home/assets/delivery-native', () => ({ nativeMyHomeArtworkCache: () => ({ acquire }) }));
vi.mock('../../my-home/assets/delivery-manifest', () => ({ avatarAssetId: () => 'avatar.test' }));

const { RankingAvatarCancelled, selectNativeMyHomeRankingAvatar } = await import('../../my-home/map-avatar');
const avatar = { bodyId: 'body.acorn', outfitId: null };

describe('ranking avatar queue', () => {
  beforeEach(() => {
    acquire.mockReset();
  });

  it('skips a queued row that unmounted before its turn and serves the next visible one', async () => {
    const gates: (() => void)[] = [];
    acquire.mockImplementation(
      () =>
        new Promise((resolve) =>
          gates.push(() => resolve({ key: 'k', uri: 'file:///a.png', record: { width: 64, height: 64 }, release: () => undefined })),
        ),
    );
    const first = selectNativeMyHomeRankingAvatar(avatar);
    const second = selectNativeMyHomeRankingAvatar(avatar);
    let offscreen = true;
    const gone = selectNativeMyHomeRankingAvatar(avatar, () => !offscreen);
    const visible = selectNativeMyHomeRankingAvatar(avatar);
    await Promise.resolve();
    expect(acquire).toHaveBeenCalledTimes(2);
    offscreen = true;
    gates.shift()!();
    await first;
    await expect(gone).rejects.toBeInstanceOf(RankingAvatarCancelled);
    await vi.waitFor(() => expect(acquire).toHaveBeenCalledTimes(3));
    gates.shift()!();
    gates.shift()!();
    await Promise.all([second, visible]);
    expect(acquire).toHaveBeenCalledTimes(3);
  });
});
