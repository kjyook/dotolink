// Frozen v2 monetary contract; never project its home into live state.
import {
  MY_HOME_CATALOG,
  MY_HOME_STARTER_ITEM_IDS,
  type MyHomeItemId,
  type MyHomeCategory,
  type MyHomeSlot,
} from '../../my-home-customization/historical-v2';

export const MY_HOME_ECONOMY_VERSION = 'acorn-v1' as const;
export const MY_HOME_BALANCE_MAX = 2_147_483_647;
export const MY_HOME_STARTER_BALANCE = 100;
export const MY_HOME_ACTIVITY_BATCH_MAX = 100;
export const MY_HOME_BACKLOG_REFRESH_MAX = 3;
export const MY_HOME_CLIENT_DEADLINE_MS = 10_000;
export const MY_HOME_READ_RETRIES = 1;
export const MY_HOME_MUTATION_RETRIES = 0;
export const MY_HOME_RECEIPT_RETENTION = 'ACCOUNT_LIFETIME' as const;
export const MY_HOME_SYNC_REASONS = ['NONE', 'BACKLOG', 'BALANCE_LIMIT'] as const;
export type MyHomeSyncPendingReason = (typeof MY_HOME_SYNC_REASONS)[number];
export type MyHomeOperation = 'CUSTOMIZATION' | 'ATTENDANCE' | 'PURCHASE' | 'QUEST_CLAIM';
export type MyHomeActivityKind = 'CHECK_IN' | 'SAVE' | 'VISIT';
export interface MyHomeOffer {
  readonly itemId: MyHomeItemId;
  readonly category: MyHomeCategory;
  readonly slot: MyHomeSlot;
  readonly price: number;
  readonly offerVersion: string;
  readonly purchasable: boolean;
}
const starter = new Set<string>(MY_HOME_STARTER_ITEM_IDS);
export const MY_HOME_OFFERS: readonly MyHomeOffer[] = Object.freeze(
  MY_HOME_CATALOG.map((item) => {
    const price = starter.has(item.id)
      ? 0
      : item.category === 'BODY'
        ? 180
        : item.category === 'OUTFIT'
          ? 120
          : 100;
    return Object.freeze({
      itemId: item.id,
      category: item.category,
      slot: item.slot,
      price,
      offerVersion: `${MY_HOME_ECONOMY_VERSION}:${item.id}`,
      purchasable: price > 0,
    });
  }),
);
export const MY_HOME_QUESTS = Object.freeze(
  [
    { questId: 'onboarding.check-in', kind: 'CHECK_IN', goal: 1, rewardAmount: 10 },
    { questId: 'onboarding.save', kind: 'SAVE', goal: 1, rewardAmount: 20 },
    { questId: 'onboarding.visit', kind: 'VISIT', goal: 1, rewardAmount: 30 },
    { questId: 'weekly.check-in', kind: 'CHECK_IN', goal: 3, rewardAmount: 20 },
    { questId: 'weekly.save', kind: 'SAVE', goal: 3, rewardAmount: 30 },
    { questId: 'weekly.visit', kind: 'VISIT', goal: 2, rewardAmount: 40 },
  ].map((quest) => Object.freeze(quest)),
);
export const MY_HOME_DAILY_WEEKLY_QUESTS = Object.freeze([
  { questId: 'daily.check-in', kind: 'CHECK_IN', goal: 1, rewardAmount: 10 },
  { questId: 'daily.save', kind: 'SAVE', goal: 1, rewardAmount: 30 },
  { questId: 'daily.visit', kind: 'VISIT', goal: 1, rewardAmount: 50 },
  { questId: 'weekly-v2.check-in', kind: 'CHECK_IN', goal: 5, rewardAmount: 50 },
  { questId: 'weekly-v2.save', kind: 'SAVE', goal: 10, rewardAmount: 80 },
  { questId: 'weekly-v2.visit', kind: 'VISIT', goal: 3, rewardAmount: 150 },
].map((quest) => Object.freeze(quest)));
export type MyHomeQuestId =
  | 'daily.check-in' | 'daily.save' | 'daily.visit'
  | 'weekly-v2.check-in' | 'weekly-v2.save' | 'weekly-v2.visit'
  | 'onboarding.check-in'
  | 'onboarding.save'
  | 'onboarding.visit'
  | 'weekly.check-in'
  | 'weekly.save'
  | 'weekly.visit';

// Projection only. The server computes this under the owner lock; clients never submit it.
export const myHomeMutationAdmission = (
  reason: MyHomeSyncPendingReason,
  operation: MyHomeOperation,
): 'ACTIVITY_SYNC_PENDING' | 'BALANCE_LIMIT' | null => {
  if (operation === 'CUSTOMIZATION' || reason === 'NONE') return null;
  if (reason === 'BACKLOG') return 'ACTIVITY_SYNC_PENDING';
  return operation === 'PURCHASE' ? null : 'BALANCE_LIMIT';
};
