// Frozen v3 monetary contract; never project its home into live state.
import {
  decodeMyHomeJson,
  readMyHomeCatalogVersion,
  readMyHomeCustomization,
  readMyHomeItemId,
  readMyHomeOwnedItemIds,
  readMyHomeRequestId,
  requireMyHomeSelectionOwned,
  type MyHomeCustomization,
  type MyHomeItemId,
} from '../../my-home-customization/historical-v3';
import {
  MY_HOME_ECONOMY_VERSION,
  MY_HOME_OFFERS,
  MY_HOME_QUESTS,
  MY_HOME_DAILY_WEEKLY_QUESTS,
  MY_HOME_SYNC_REASONS,
  type MyHomeOffer,
  type MyHomeQuestId,
  type MyHomeSyncPendingReason,
} from './policy';
import { economyVersion, exact, fail, integer, member, utc, weekStart, dayStart } from './validation';
import {
  readMyHomePurchaseRequest,
  readMyHomeQuestClaimRequest,
  type MyHomePurchaseRequest,
  type MyHomeQuestClaimRequest,
} from './requests';

export interface MyHomeQuest {
  readonly questId: MyHomeQuestId;
  readonly periodKey: string;
  readonly progress: number;
  readonly goal: number;
  readonly rewardAmount: number;
  readonly status: 'IN_PROGRESS' | 'CLAIMABLE' | 'CLAIMED' | 'EXPIRED';
  readonly claimUntil: string | null;
}
export interface MyHomeState {
  readonly serverTime: string;
  readonly catalogVersion: 'my-home-v3';
  readonly economyVersion: typeof MY_HOME_ECONOMY_VERSION;
  readonly customization: MyHomeCustomization;
  readonly wallet: { readonly balance: number };
  readonly ownedItemIds: readonly MyHomeItemId[];
  readonly quests: readonly MyHomeQuest[];
  readonly syncPending: boolean;
  readonly syncPendingReason: MyHomeSyncPendingReason;
}
export const readMyHomeOffer = (value: unknown): MyHomeOffer => {
  const r = exact(value, ['itemId', 'category', 'slot', 'price', 'offerVersion', 'purchasable']);
  const itemId = readMyHomeItemId(r['itemId']);
  const expected = MY_HOME_OFFERS.find((offer) => offer.itemId === itemId)!;
  if (
    Object.entries(expected).some(([key, field]) => r[key] !== field) ||
    Object.is(r['price'], -0)
  )
    return fail('Offer does not match the supported catalog/economy version');
  return { ...expected };
};
export const readMyHomeCatalog = (value: unknown) => {
  const r = exact(value, ['catalogVersion', 'economyVersion', 'offers']);
  const catalogVersion = readMyHomeCatalogVersion(r['catalogVersion']);
  const version = economyVersion(r['economyVersion']);
  if (!Array.isArray(r['offers']) || r['offers'].length !== 23)
    return fail('Expected the complete launch catalog');
  const offers = r['offers'].map(readMyHomeOffer);
  if (new Set(offers.map((offer) => offer.itemId)).size !== 23) return fail('Duplicate offer');
  return { catalogVersion, economyVersion: version, offers };
};
const readQuest = (value: unknown, serverTime: string, dailyWeekly = false, currentOnly = false): MyHomeQuest => {
  const r = exact(value, [
    'questId',
    'periodKey',
    'progress',
    'goal',
    'rewardAmount',
    'status',
    'claimUntil',
  ]);
  const definition = (dailyWeekly ? MY_HOME_DAILY_WEEKLY_QUESTS : MY_HOME_QUESTS).find((quest) => quest.questId === r['questId']);
  if (definition === undefined) return fail('Unknown quest');
  const questId = definition.questId as MyHomeQuestId;
  const daily = dailyWeekly && questId.startsWith('daily.');
  const weekly = questId.startsWith('weekly.') || questId.startsWith('weekly-v2.');
  const periodKey = daily ? dayStart(r['periodKey']) : weekly ? weekStart(r['periodKey']) : member(r['periodKey'], ['once']);
  const progress = integer(r['progress'], definition.goal);
  if (r['goal'] !== definition.goal || r['rewardAmount'] !== definition.rewardAmount)
    return fail('Invalid quest policy');
  const status = member(r['status'], ['IN_PROGRESS', 'CLAIMABLE', 'CLAIMED', 'EXPIRED']);
  const claimUntil = weekly || daily
    ? utc(r['claimUntil'])
    : r['claimUntil'] === null
      ? null
      : fail('Onboarding never expires');
  const now = Date.parse(serverTime);
  if (weekly || daily) {
    const start = Date.parse(`${periodKey}T00:00:00+09:00`);
    const weekMs = (daily ? 1 : 7) * 86_400_000;
    if (start > now || now >= start + (currentOnly ? 1 : 2) * weekMs || Date.parse(claimUntil!) !== start + (currentOnly ? 1 : 2) * weekMs)
      return fail(currentOnly ? 'Quest must belong to the current period with the exact deadline' : 'Quest must belong to this week or last week with the exact grace deadline');
    // Late journal entries still belong to their event week during the claim grace period.
  } else if (status === 'EXPIRED') return fail('Onboarding never expires');
  if (status === 'EXPIRED' && (claimUntil === null || now < Date.parse(claimUntil)))
    return fail('Quest has not expired');
  if (
    (status === 'IN_PROGRESS' && progress === definition.goal) ||
    ((status === 'CLAIMABLE' || status === 'CLAIMED') && progress !== definition.goal) ||
    (status === 'EXPIRED' && progress === definition.goal) ||
    (!weekly && !daily && progress < definition.goal && status !== 'IN_PROGRESS')
  )
    return fail('Quest state disagrees with progress');
  return {
    questId,
    periodKey,
    progress,
    goal: definition.goal,
    rewardAmount: definition.rewardAmount,
    status,
    claimUntil,
  };
};
const readState = (value: unknown, dailyWeekly: boolean, currentOnly = false): MyHomeState => {
  const r = exact(value, [
    'serverTime',
    'catalogVersion',
    'economyVersion',
    'customization',
    'wallet',
    'ownedItemIds',
    'quests',
    'syncPending',
    'syncPendingReason',
  ]);
  const serverTime = utc(r['serverTime']);
  const catalogVersion = readMyHomeCatalogVersion(r['catalogVersion']);
  const version = economyVersion(r['economyVersion']);
  const customization = readMyHomeCustomization(r['customization']);
  const wallet = exact(r['wallet'], ['balance']);
  const ownedItemIds = readMyHomeOwnedItemIds(r['ownedItemIds']);
  requireMyHomeSelectionOwned(customization.selection, ownedItemIds);
  const reason = member(r['syncPendingReason'], MY_HOME_SYNC_REASONS);
  if (r['syncPending'] !== (reason !== 'NONE'))
    return fail('syncPending disagrees with its reason');
  if (!Array.isArray(r['quests']) || r['quests'].length > (dailyWeekly ? 12 : 9)) return fail('Too many quests');
  if (currentOnly && r['quests'].length !== 6) return fail('Expected exactly six current quests');
  const quests = r['quests'].map((quest) => readQuest(quest, serverTime, dailyWeekly, currentOnly));
  if (new Set(quests.map((quest) => `${quest.questId}:${quest.periodKey}`)).size !== quests.length)
    return fail('Duplicate quest period');
  if (dailyWeekly) {
    const day = new Date(Date.parse(serverTime) + 9 * 3_600_000);
    const today = day.toISOString().slice(0, 10);
    day.setUTCDate(day.getUTCDate() - (day.getUTCDay() + 6) % 7);
    const week = day.toISOString().slice(0, 10);
    if (MY_HOME_DAILY_WEEKLY_QUESTS.some((definition) => !quests.some((quest) =>
      quest.questId === definition.questId && quest.periodKey === (definition.questId.startsWith('daily.') ? today : week))))
      return fail('Missing current daily or weekly quest');
  }
  return {
    serverTime,
    catalogVersion,
    economyVersion: version,
    customization,
    wallet: { balance: integer(wallet['balance']) },
    ownedItemIds,
    quests,
    syncPending: reason !== 'NONE',
    syncPendingReason: reason,
  };
};
export const readMyHomeState = (value: unknown): MyHomeState => readState(value, false);
export const readDailyWeeklyMyHomeState = (value: unknown): MyHomeState => readState(value, true);
export const readCurrentPeriodMyHomeState = (value: unknown): MyHomeState => readState(value, true, true);
const response = (value: unknown, requestId: string, amountKey: 'amount' | 'chargedAmount') => {
  const r = exact(value, ['requestId', 'outcome', amountKey, 'home']);
  // UUID spelling is case-insensitive; java.util.UUID emits lowercase. Keep the
  // caller's frozen request unchanged and normalize only the correlation values.
  const expectedId = readMyHomeRequestId(requestId).toLowerCase();
  if (readMyHomeRequestId(r['requestId']).toLowerCase() !== expectedId)
    return fail('Mismatched request ID');
  return { r, home: readMyHomeState(r['home']), amount: integer(r[amountKey]) };
};
export const readMyHomeAttendanceResponse = (value: unknown, requestId: string) => {
  const { r, home, amount } = response(value, requestId, 'amount');
  const outcome = member(r['outcome'], ['GRANTED', 'ALREADY_GRANTED']);
  if (amount !== (outcome === 'GRANTED' ? 5 : 0)) return fail('Invalid attendance amount');
  return { requestId, outcome, amount, home };
};
export const readMyHomePurchaseResponse = (value: unknown, request: MyHomePurchaseRequest) => {
  const frozen = readMyHomePurchaseRequest(request);
  readMyHomeCatalogVersion(frozen.catalogVersion);
  const itemId = readMyHomeItemId(frozen.itemId);
  const offer = MY_HOME_OFFERS.find((candidate) => candidate.itemId === itemId)!;
  if (frozen.offerVersion !== offer.offerVersion || frozen.expectedPrice !== offer.price)
    return fail('Successful purchase must use the supported offer and price');
  const { r, home, amount } = response(value, frozen.requestId, 'chargedAmount');
  const outcome = member(r['outcome'], ['PURCHASED', 'ALREADY_OWNED']);
  if (
    !home.ownedItemIds.includes(itemId) ||
    amount !== (outcome === 'PURCHASED' ? frozen.expectedPrice : 0) ||
    (outcome === 'PURCHASED' && amount === 0)
  )
    return fail('Invalid purchase outcome');
  return { requestId: frozen.requestId, outcome, chargedAmount: amount, home };
};
export const readMyHomeQuestClaimResponse = (value: unknown, request: MyHomeQuestClaimRequest) => {
  const frozen = readMyHomeQuestClaimRequest(request);
  economyVersion(frozen.economyVersion);
  const definition = [...MY_HOME_QUESTS, ...MY_HOME_DAILY_WEEKLY_QUESTS].find((candidate) => candidate.questId === frozen.questId);
  if (definition === undefined) return fail('Unknown claimed quest');
  const current = MY_HOME_DAILY_WEEKLY_QUESTS.some((quest) => quest.questId === definition.questId);
  const weekly = definition.questId.startsWith('weekly.') || definition.questId.startsWith('weekly-v2.');
  if (definition.questId.startsWith('daily.')) dayStart(frozen.periodKey);
  else if (weekly) weekStart(frozen.periodKey);
  else if (frozen.periodKey !== 'once') return fail('Invalid onboarding claim period');
  const { r, home, amount } = response(value, frozen.requestId, 'amount');
  const outcome = member(r['outcome'], ['CLAIMED', 'ALREADY_CLAIMED']);
  const quest = home.quests.find(
    (q) => q.questId === frozen.questId && q.periodKey === frozen.periodKey,
  );
  // A new request for an already-paid old week returns zero plus CURRENT home. That
  // old quest may no longer be in home's bounded current/previous-week projection.
  const historicalPaidWeek =
    outcome === 'ALREADY_CLAIMED' &&
    weekly &&
    quest === undefined &&
    Date.parse(home.serverTime) >=
      Date.parse(`${frozen.periodKey}T00:00:00+09:00`) + 14 * 86_400_000;
  if (
    (!current && !historicalPaidWeek && quest?.status !== 'CLAIMED') ||
    amount !== (outcome === 'CLAIMED' ? definition.rewardAmount : 0)
  )
    return fail('Invalid claim outcome');
  return { requestId: frozen.requestId, outcome, amount, home };
};
export type MyHomeAttendanceResponse = ReturnType<typeof readMyHomeAttendanceResponse>;
export type MyHomePurchaseResponse = ReturnType<typeof readMyHomePurchaseResponse>;
export type MyHomeQuestClaimResponse = ReturnType<typeof readMyHomeQuestClaimResponse>;
export const parseDailyWeeklyMyHomeState = (bytes: Uint8Array) => readDailyWeeklyMyHomeState(decodeMyHomeJson(bytes));
export const parseCurrentPeriodMyHomeState = (bytes: Uint8Array) => readCurrentPeriodMyHomeState(decodeMyHomeJson(bytes));
export const parseMyHomeState = (bytes: Uint8Array) => readMyHomeState(decodeMyHomeJson(bytes));
export const parseMyHomeCatalog = (bytes: Uint8Array) => readMyHomeCatalog(decodeMyHomeJson(bytes));
export const parseMyHomeAttendanceResponse = (bytes: Uint8Array, requestId: string) =>
  readMyHomeAttendanceResponse(decodeMyHomeJson(bytes), requestId);
export const parseMyHomePurchaseResponse = (bytes: Uint8Array, request: MyHomePurchaseRequest) =>
  readMyHomePurchaseResponse(decodeMyHomeJson(bytes), request);
export const parseMyHomeQuestClaimResponse = (
  bytes: Uint8Array,
  request: MyHomeQuestClaimRequest,
) => readMyHomeQuestClaimResponse(decodeMyHomeJson(bytes), request);
