import { getMyHomeCatalogItem, type MyHomeItemId } from './catalog';
import { readMyHomeSelection, readMyHomeItemId, type MyHomeSelection } from './contract';
import { MyHomeContractViolation } from './error';

export type MyHomeDraftAction =
  | { readonly type: 'select'; readonly itemId: MyHomeItemId }
  | { readonly type: 'unequip'; readonly slot: 'outfit' };
export interface MyHomeDraftTransition {
  readonly selection: MyHomeSelection;
  readonly changed: boolean;
}
/** Copy on entry or cancel/try-on exit. The caller owns the memory-only snapshot. */
export function restoreMyHomeDraft(snapshot: MyHomeSelection): MyHomeSelection {
  return readMyHomeSelection(snapshot);
}
/** Explicit user intent only. Never use a draft action to repair a server response. */
export function transitionMyHomeDraft(
  current: MyHomeSelection,
  action: MyHomeDraftAction,
): MyHomeDraftTransition {
  const parsed = readMyHomeSelection(current);
  let next = parsed;
  if (action.type === 'select') {
    const item = getMyHomeCatalogItem(readMyHomeItemId(action.itemId))!;
    switch (item.category) {
      case 'BODY':
        next = { ...next, bodyId: item.id };
        break;
      case 'OUTFIT':
        next = { ...next, outfitId: item.id };
        break;
      case 'THEME':
        next = { ...next, home: { ...next.home, themeId: item.id } };
        break;
    }
  } else if (action.type === 'unequip') {
    if (action.slot === 'outfit') next = { ...next, outfitId: null };
    else throw new MyHomeContractViolation('Cannot unequip a required or unknown slot');
  } else throw new MyHomeContractViolation('Unknown draft action');
  return JSON.stringify(next) === JSON.stringify(parsed)
    ? { selection: current, changed: false }
    : { selection: next, changed: true };
}
