import { describe, expect, it } from 'vitest';
import {
  MY_HOME_STARTER_ITEM_IDS,
  createDefaultMyHomeSelection,
  readMyHomeSelection,
  requireMyHomeSelectionOwned,
  restoreMyHomeDraft,
  transitionMyHomeDraft,
  type MyHomeSelection,
  type MyHomeItemId,
} from './index';
const select = (s: MyHomeSelection, itemId: MyHomeItemId) =>
  transitionMyHomeDraft(s, { type: 'select', itemId });
const base = createDefaultMyHomeSelection;
describe('explicit my-home draft edits', () => {
  it('keeps body, pajamas and house independent and never mutates the entry snapshot', () => {
    const entry = base();
    const snapshot = restoreMyHomeDraft(entry);
    let draft = select(entry, 'outfit.honey-bear').selection;
    draft = select(draft, 'body.black-sesame').selection;
    expect(draft.outfitId).toBe('outfit.honey-bear');
    expect(draft.home).toEqual(entry.home);
    draft = select(draft, 'theme.starry-forest').selection;
    expect(draft.bodyId).toBe('body.black-sesame');
    expect(draft.outfitId).toBe('outfit.honey-bear');
    const changed = select(draft, 'outfit.cloud-bunny').selection;
    expect(changed.bodyId).toBe(draft.bodyId);
    expect(changed.home).toEqual(draft.home);
    const bare = transitionMyHomeDraft(changed, {
      type: 'unequip',
      slot: 'outfit',
    }).selection;
    expect(bare.outfitId).toBe(null);
    expect(bare.bodyId).toBe(changed.bodyId);
    expect(bare.home).toEqual(changed.home);
    expect(entry).toEqual(snapshot);
    expect(restoreMyHomeDraft(snapshot)).toEqual(entry);
    expect(restoreMyHomeDraft(snapshot).home.slots).not.toBe(snapshot.home.slots);
  });
  it('treats identical selection and already-empty slots as no-op', () => {
    const s = base();
    expect(select(s, 'body.acorn')).toEqual({ selection: s, changed: false });
    expect(select(s, 'theme.cozy').selection).toBe(s);
    expect(transitionMyHomeDraft(s, { type: 'unequip', slot: 'outfit' }).changed).toBe(false);
    expect(() =>
      transitionMyHomeDraft(s, { type: 'unequip', slot: 'greenery' } as never),
    ).toThrow();
    const dressed = select(s, 'outfit.moonlight-pajamas').selection;
    expect(select(dressed, 'outfit.moonlight-pajamas').selection).toBe(dressed);
  });
  it('restores pre-try-on draft while ownership remains a separate save gate', () => {
    const draft = select(base(), 'body.black-sesame').selection;
    const snapshot = restoreMyHomeDraft(draft);
    const preview = select(draft, 'outfit.honey-bear').selection;
    expect(() => requireMyHomeSelectionOwned(preview, MY_HOME_STARTER_ITEM_IDS)).toThrow();
    expect(restoreMyHomeDraft(snapshot)).toEqual(draft);
    expect(draft.outfitId).toBeNull();
  });
  it('keeps all five retired furniture slots null and rejects clearing/selecting furniture', () => {
    const s = select(base(), 'outfit.cloud-bunny').selection;
    for (const slot of ['resting', 'lighting', 'greenery', 'shelf', 'floor']) {
      expect(s.home.slots[slot as keyof typeof s.home.slots]).toBeNull();
      expect(() => transitionMyHomeDraft(s, { type: 'unequip', slot } as never)).toThrow();
    }
    for (const id of [
      'furniture.bed',
      'furniture.lamp',
      'furniture.rug',
      'furniture.plant',
      'furniture.bookshelf',
      'furniture.hideaway',
    ])
      expect(() => select(s, id as never)).toThrow();
  });
  it('rejects removed actions and invalid snapshots instead of repairing them', () => {
    for (const slot of ['body', 'theme', 'head', 'face', 'neck', 'back', 'tail'])
      expect(() => transitionMyHomeDraft(base(), { type: 'unequip', slot } as never)).toThrow();
    for (const id of ['accessory.leaf-backpack', 'outfit.star-cape', 'unknown'])
      expect(() => select(base(), id as MyHomeItemId)).toThrow();
    const invalid = { ...base(), accessories: {} };
    expect(() => restoreMyHomeDraft(invalid)).toThrow();
    expect(() => select(invalid, 'body.acorn')).toThrow();
    expect(() => readMyHomeSelection({ ...base(), bodyId: 'outfit.honey-bear' })).toThrow();
    expect(() => transitionMyHomeDraft(base(), { type: 'repair' } as never)).toThrow();
  });
});
