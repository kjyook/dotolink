import { describe, expect, it } from 'vitest';
import { createDefaultMyHomeSelection, MY_HOME_STARTER_ITEM_IDS } from '../my-home-customization';
import { MY_HOME_DAILY_WEEKLY_QUESTS, readCurrentPeriodMyHomeState, readDailyWeeklyMyHomeState, readMyHomeState, readMyHomeQuestClaimResponse, readMyHomeQuestClaimRequest } from './index';
const id = 'b1f4548c-0f1d-4e31-b273-a1a5c7662fd9';
function home() {
  return {
    serverTime: '2026-10-26T00:00:00Z', catalogVersion: 'my-home-v4', economyVersion: 'acorn-v1',
    customization: { revision: 0, selection: createDefaultMyHomeSelection() },
    wallet: { balance: 100 }, ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS], syncPending: false, syncPendingReason: 'NONE',
    quests: MY_HOME_DAILY_WEEKLY_QUESTS.map((q) => ({ questId: q.questId, periodKey: '2026-10-26', progress: 0,
      goal: q.goal, rewardAmount: q.rewardAmount, status: 'IN_PROGRESS',
      claimUntil: q.questId.startsWith('daily.') ? '2026-10-27T15:00:00Z' : '2026-11-08T15:00:00Z' })),
  };
}
describe('daily-weekly-v2 strict projection and legacy receipt compatibility', () => {
  it('has exact goals/rewards and distinct daily/weekly identities on Monday', () => {
    const value = readDailyWeeklyMyHomeState(home());
    expect(value.quests.map((q) => [q.goal, q.rewardAmount])).toEqual([[1, 10], [1, 30], [1, 50], [5, 50], [10, 80], [3, 150]]);
    expect(() => readMyHomeState(home())).toThrow();
    expect(readMyHomeState({ ...home(), quests: [] }).quests).toEqual([]);
    expect(() => readDailyWeeklyMyHomeState({ ...home(), quests: [] })).toThrow();
  });
  it.each(['goal', 'rewardAmount', 'periodKey', 'claimUntil', 'questId', 'status'] as const)('rejects an altered %s', (key) => {
    const value = home();
    Object.assign(value.quests[0]!, { [key]: ({ goal: 2, rewardAmount: 11, periodKey: '2026-10-27', claimUntil: '2026-10-28T15:00:00Z', questId: 'onboarding.check-in', status: 'CLAIMED' })[key] });
    expect(() => readDailyWeeklyMyHomeState(value)).toThrow();
  });
  it('bounds current and previous periods by ID family, never mixing Monday daily/weekly', () => {
    const value = home();
    const previous = value.quests.map((q) => ({ ...q,
      periodKey: q.questId.startsWith('daily.') ? '2026-10-25' : '2026-10-19',
      claimUntil: q.questId.startsWith('daily.') ? '2026-10-26T15:00:00Z' : '2026-11-01T15:00:00Z',
    }));
    expect(readDailyWeeklyMyHomeState({ ...value, quests: [...value.quests, ...previous] }).quests).toHaveLength(12);
    expect(() => readDailyWeeklyMyHomeState({ ...value, quests: [...value.quests, value.quests[0]] })).toThrow();
    expect(() => readDailyWeeklyMyHomeState({ ...value, quests: [...value.quests, { ...previous[0], periodKey: '2026-10-19' }] })).toThrow();
    expect(() => readDailyWeeklyMyHomeState({ ...value, quests: value.quests.slice(1) })).toThrow();
  });
  it('accepts non-Monday daily claim dates while requiring Monday weekly dates', () => {
    const request = { requestId: id, questId: 'daily.save', periodKey: '2026-10-27', economyVersion: 'acorn-v1' };
    expect(readMyHomeQuestClaimRequest(request)).toEqual(request);
    expect(() => readMyHomeQuestClaimRequest({ ...request, questId: 'weekly-v2.save' })).toThrow();
    expect(() => readMyHomeQuestClaimRequest({ ...request, periodKey: '2026-02-30' })).toThrow();
  });
  it.each(MY_HOME_DAILY_WEEKLY_QUESTS)('binds $questId terminal reward while embedded home remains strictly legacy', (quest) => {
    const request = { requestId: id, questId: quest.questId, periodKey: '2026-10-26', economyVersion: 'acorn-v1' };
    const value = { requestId: id, outcome: 'CLAIMED', amount: quest.rewardAmount, home: { ...home(), quests: [] } };
    expect(readMyHomeQuestClaimResponse(value, request).amount).toBe(quest.rewardAmount);
    expect(readMyHomeQuestClaimResponse({ ...value, outcome: 'ALREADY_CLAIMED', amount: 0 }, request).amount).toBe(0);
    expect(() => readMyHomeQuestClaimResponse({ ...value, amount: quest.rewardAmount + 1 }, request)).toThrow();
    expect(() => readMyHomeQuestClaimResponse({ ...value, home: home() }, request)).toThrow();
    expect(() => readMyHomeQuestClaimResponse(value, { ...request, questId: 'daily.arbitrary' })).toThrow();
  });
});

describe('current-period-v3 preserves strict old profiles', () => {
  const current = () => { const value = home(); return { ...value, quests: value.quests.map(q => ({ ...q,
    claimUntil: q.questId.startsWith('daily.') ? '2026-10-26T15:00:00Z' : '2026-11-01T15:00:00Z' })) }; };
  it('requires exactly six current quests with truthful deadlines and leaves v2 intact', () => {
    expect(readCurrentPeriodMyHomeState(current()).quests).toHaveLength(6);
    expect(readDailyWeeklyMyHomeState(home()).quests).toHaveLength(6);
    expect(() => readCurrentPeriodMyHomeState(home())).toThrow();
    expect(() => readDailyWeeklyMyHomeState(current())).toThrow();
    for (const quests of [current().quests.slice(1), [...current().quests, current().quests[0]!]])
      expect(() => readCurrentPeriodMyHomeState({...current(), quests})).toThrow();
  });
  it.each(['2026-10-25', '2026-10-27'])('rejects a non-current daily period %s', periodKey => {
    const value = current(); Object.assign(value.quests[0]!, {periodKey});
    expect(() => readCurrentPeriodMyHomeState(value)).toThrow();
  });
  it('rejects stale completed or duplicated identities even on Monday', () => {
    const value = current(); value.quests[1] = {...value.quests[0]!};
    expect(() => readCurrentPeriodMyHomeState(value)).toThrow();
    expect(() => readCurrentPeriodMyHomeState({...current(), serverTime: '2026-10-26T15:00:00Z'})).toThrow();
  });
});
