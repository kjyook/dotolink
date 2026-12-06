import { describe, expect, it } from 'vitest';
import { readRanking } from '../acorn-playground/contract';
import { readCommunityFeed, readCommunityPostDetail } from '../community-board/contract';
import * as v3Catalog from '../my-home-customization/historical-v3';
import { MY_HOME_CATALOG, createDefaultMyHomeSelection, isMyHomeItemId } from '../my-home-customization';
import * as v3 from './historical-v3/responses';
import { readHistoricalMyHomeTerminal, readMyHomeState } from './index';

const requestId = '58000000-0000-4000-8000-000000000001';
const home = () => ({ serverTime: '2026-11-20T00:00:00Z', catalogVersion: 'my-home-v3', economyVersion: 'acorn-v1',
  customization: { revision: 4, selection: v3Catalog.createDefaultMyHomeSelection() }, wallet: { balance: 105 },
  ownedItemIds: ['body.acorn', 'theme.cozy'], quests: [], syncPending: false, syncPendingReason: 'NONE' });
const NEW = ['outfit.peach-mochi', 'outfit.baby-dinosaur', 'outfit.honey-bee',
  'outfit.strawberry-mochi', 'outfit.baby-penguin', 'outfit.lavender-lamb'];

describe('frozen v3 terminal receipts in a v4 client', () => {
  it('keeps the existing 23-item v3 reader byte-for-byte separate from v4', () => {
    expect(v3Catalog.MY_HOME_CATALOG_VERSION).toBe('my-home-v3');
    expect(v3Catalog.MY_HOME_CATALOG.map((item) => item.id)).toEqual(
      MY_HOME_CATALOG.map((item) => item.id).filter((id) => !NEW.includes(id)));
    for (const id of NEW) {
      expect(v3Catalog.isMyHomeItemId(id)).toBe(false);
      expect(isMyHomeItemId(id)).toBe(true);
    }
    expect(() => v3Catalog.readMyHomeOwnedItemIds(MY_HOME_CATALOG.map((item) => item.id))).toThrow();
  });
  it('replays an original v3 attendance receipt as terminal only and never as live v4 state', () => {
    const request = { requestId };
    const context = { catalogVersion: 'my-home-v3', operation: 'ATTENDANCE' as const, request };
    const result = { requestId, outcome: 'GRANTED', amount: 5, home: home() };
    expect(readHistoricalMyHomeTerminal(result, context)).toEqual({ outcome: 'GRANTED', amount: 5, serverTime: home().serverTime });
    expect(() => readMyHomeState(result.home)).toThrow();
    expect(v3.readMyHomeState(result.home).catalogVersion).toBe('my-home-v3');
    for (const changed of [{ ...result, amount: 0 }, { ...result, requestId: requestId.replace(/1$/, '2') },
      { ...result, home: { ...home(), catalogVersion: 'my-home-v4' } },
      { ...result, home: { ...home(), ownedItemIds: [...home().ownedItemIds, 'outfit.honey-bee'] } }])
      expect(() => readHistoricalMyHomeTerminal(changed, context)).toThrow();
    for (const catalogVersion of ['my-home-v2', 'my-home-v4', 'my-home-v99'])
      expect(() => readHistoricalMyHomeTerminal(result, { ...context, catalogVersion })).toThrow();
  });
  it('reads a v3 purchase and saved receipt with their frozen request and rejects v4 IDs', () => {
    const purchase = { requestId, itemId: 'outfit.clover-frog', catalogVersion: 'my-home-v3', offerVersion: 'acorn-v1:outfit.clover-frog', expectedPrice: 120 };
    const owned = { ...home(), ownedItemIds: [...home().ownedItemIds, 'outfit.clover-frog'] };
    const context = { catalogVersion: 'my-home-v3', operation: 'PURCHASE' as const, request: purchase };
    expect(readHistoricalMyHomeTerminal({ requestId, outcome: 'PURCHASED', chargedAmount: 120, home: owned }, context))
      .toEqual({ outcome: 'PURCHASED', amount: 120 });
    const honey = { ...purchase, itemId: 'outfit.honey-bee', offerVersion: 'acorn-v1:outfit.honey-bee' };
    expect(() => readHistoricalMyHomeTerminal({ requestId, outcome: 'PURCHASED', chargedAmount: 120, home: owned },
      { ...context, request: honey })).toThrow();
    const save = { requestId, catalogVersion: 'my-home-v3', expectedRevision: 3, selection: v3Catalog.createDefaultMyHomeSelection() };
    const saved = { requestId, outcome: 'SAVED', customization: home().customization };
    expect(readHistoricalMyHomeTerminal(saved, { catalogVersion: 'my-home-v3', operation: 'CUSTOMIZATION', request: save }))
      .toEqual({ outcome: 'SAVED', amount: 0 });
    expect(() => readHistoricalMyHomeTerminal(saved, { catalogVersion: 'my-home-v3', operation: 'CUSTOMIZATION',
      request: { ...save, selection: { ...createDefaultMyHomeSelection(), outfitId: 'outfit.honey-bee' } } })).toThrow();
  });
  it('lets the existing public ranking reader keep a v4-only outfit ID that v3 artwork cannot resolve', () => {
    const ranking = readRanking({ board: 'RICH_TOTAL', periodKey: null, me: { rank: 1, value: 105, hidden: false },
      rows: [{ rank: 1, displayName: '꿀벌', avatar: { bodyId: 'body.acorn', outfitId: 'outfit.honey-bee' }, value: 105, anonymous: false, isMe: true }] });
    expect(ranking.rows[0]!.avatar).toEqual({ bodyId: 'body.acorn', outfitId: 'outfit.honey-bee' });
    // The v3 app resolves artwork only for its own catalog, so this row keeps its placeholder.
    expect(v3Catalog.isMyHomeItemId(ranking.rows[0]!.avatar!.outfitId)).toBe(false);
  });
  it('lets the existing community-board readers keep each v4-only author outfit ID', () => {
    const at = '2026-11-20T01:02:03.123456Z';
    for (const outfitId of NEW) {
      const author = { displayName: '꿀벌 #0001', avatar: { bodyId: 'body.acorn', outfitId }, isMe: false };
      const post = { postId: '0f8fad5b-d9cb-469f-a165-70867728950e', topic: 'FREE', body: '새 옷', bodyTruncated: false, author,
        places: [{ position: 0, available: true, name: '샘플카페', categoryLabel: '카페', regionLabel: '서울 마포구', thumbnailAvailable: true, savedByMe: false }],
        reactions: { like: { count: 0, mine: false }, wantToGo: { count: 0, mine: false } }, commentCount: 0,
        createdAt: at, editedAt: null, revision: 1, review: null };
      const feed = readCommunityFeed({ schemaVersion: 'community-board.v1', serverTime: at, items: [post], nextCursor: null });
      expect(feed.items[0]!.author.avatar).toEqual({ bodyId: 'body.acorn', outfitId });
      expect(readCommunityPostDetail({ schemaVersion: 'community-board.v1', serverTime: at, post }).post.author.avatar!.outfitId).toBe(outfitId);
      // The v3 app cannot resolve that artwork, so the author keeps the placeholder (Native map-avatar test).
      expect(v3Catalog.isMyHomeItemId(outfitId)).toBe(false);
    }
  });
});
