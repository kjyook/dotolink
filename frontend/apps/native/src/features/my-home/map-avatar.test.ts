import { beforeEach, describe, expect, it, vi } from 'vitest';

const NEW = ['peach-mochi', 'baby-dinosaur', 'honey-bee', 'strawberry-mochi', 'baby-penguin', 'lavender-lamb'];
const acquire = vi.fn(async (key: string) => ({
  key,
  uri: `file:///${key}.webp`,
  record: { width: 128, height: 128 },
  release: () => undefined,
}));
vi.mock('./assets/delivery-native', () => ({ nativeMyHomeArtworkCache: () => ({ acquire }) }));

/** The public avatar resolver as built with the current (v4) catalog or with the frozen v3 catalog of an existing app. */
async function rankingResolver(catalog: 'current' | 'v3') {
  vi.resetModules();
  if (catalog === 'v3')
    vi.doMock('@pinpop/shared/my-home-customization', () =>
      import('../../../../../packages/shared/src/my-home-customization/historical-v3'),
    );
  else vi.doUnmock('@pinpop/shared/my-home-customization');
  return (await import('./map-avatar')).selectNativeMyHomeRankingAvatar;
}

describe('public ranking/board avatars carrying the six v4 outfits', () => {
  beforeEach(() => acquire.mockClear());

  it('an existing v3 app rejects each v4-only outfit before any download, so the row keeps its placeholder', async () => {
    const select = await rankingResolver('v3');
    for (const outfit of NEW)
      await expect(select({ bodyId: 'body.acorn', outfitId: `outfit.${outfit}` })).rejects.toThrow();
    expect(acquire).not.toHaveBeenCalled();
    // A v3 outfit still resolves through the same artwork cache, so the rejection is the unknown ID alone.
    const known = await select({ bodyId: 'body.acorn', outfitId: 'outfit.clover-frog' });
    expect(acquire).toHaveBeenCalledTimes(1);
    expect(acquire).toHaveBeenCalledWith('avatar.acorn.clover-frog', 1);
    expect(known.id).toBe('avatar.acorn.clover-frog');
  });

  it('the updated app resolves each v4 outfit to its own avatar in one download', async () => {
    const select = await rankingResolver('current');
    for (const outfit of NEW) {
      const avatar = await select({ bodyId: 'body.acorn', outfitId: `outfit.${outfit}` });
      expect(avatar.id).toBe(`avatar.acorn.${outfit}`);
      expect(acquire).toHaveBeenLastCalledWith(`avatar.acorn.${outfit}`, 1);
    }
    expect(acquire).toHaveBeenCalledTimes(NEW.length);
  });
});
