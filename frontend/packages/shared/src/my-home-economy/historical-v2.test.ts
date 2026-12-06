import { describe, expect, it } from 'vitest';
import { createDefaultMyHomeSelection, MY_HOME_CATALOG } from '../my-home-customization/historical-v2';
import { MY_HOME_DAILY_WEEKLY_QUESTS, readHistoricalMyHomeTerminal, readMyHomeState } from './index';
const requestId = '43000000-0000-4000-8000-000000000001';
const home = () => ({ serverTime: '2026-10-26T00:00:00Z', catalogVersion: 'my-home-v2', economyVersion: 'acorn-v1',
  customization: { revision: 9, selection: createDefaultMyHomeSelection() }, wallet: { balance: 60 },
  ownedItemIds: MY_HOME_CATALOG.map(item => item.id), quests: [], syncPending: false, syncPendingReason: 'NONE' });
describe('frozen v2 terminal receipts in a v3 client', () => {
  it('returns only the original purchase amount and rejects v3 IDs, catalog, foreign identity and body', () => {
    const request = { requestId, itemId: 'theme.sunny-forest', catalogVersion: 'my-home-v2', offerVersion: 'acorn-v1:theme.sunny-forest', expectedPrice: 100 };
    const context = { catalogVersion: 'my-home-v2', operation: 'PURCHASE' as const, request };
    const result = { requestId, outcome: 'PURCHASED', chargedAmount: 100, home: home() };
    expect(readHistoricalMyHomeTerminal(result, context)).toEqual({ outcome: 'PURCHASED', amount: 100 });
    expect(() => readMyHomeState(result.home)).toThrow();
    for (const changed of [ { ...result, requestId: requestId.replace(/1$/, '2') }, { ...result, chargedAmount: 99 },
      { ...result, home: { ...home(), catalogVersion: 'my-home-v3' } },
      { ...result, home: { ...home(), ownedItemIds: [...home().ownedItemIds, 'theme.cozy-attic'] } } ])
      expect(() => readHistoricalMyHomeTerminal(changed, context)).toThrow();
    for (const catalogVersion of ['my-home-v1', 'my-home-v3', 'my-home-v99'])
      expect(() => readHistoricalMyHomeTerminal(result, { ...context, catalogVersion })).toThrow();
    expect(() => readHistoricalMyHomeTerminal(result, { ...context, request: { ...request, expectedPrice: 99 } })).toThrow();
  });
  it.each(MY_HOME_DAILY_WEEKLY_QUESTS)('preserves $questId reward and validates legacy embedded home', quest => {
    const request = { requestId, questId: quest.questId, periodKey: '2026-10-26', economyVersion: 'acorn-v1' };
    const context = { catalogVersion: 'my-home-v2', operation: 'QUEST_CLAIM' as const, request };
    const result = { requestId, outcome: 'CLAIMED', amount: quest.rewardAmount, home: home() };
    expect(readHistoricalMyHomeTerminal(result, context)).toEqual({ outcome: 'CLAIMED', amount: quest.rewardAmount });
    expect(() => readHistoricalMyHomeTerminal({ ...result, amount: quest.rewardAmount + 1 }, context)).toThrow();
    expect(() => readHistoricalMyHomeTerminal(result, { ...context, request: { ...request, periodKey: '2026-02-30' } })).toThrow();
  });
  it('correlates saved revision and exact v2 selection without returning it as live state', () => {
    const request = { requestId, catalogVersion: 'my-home-v2', expectedRevision: 8, selection: createDefaultMyHomeSelection() };
    const context = { catalogVersion: 'my-home-v2', operation: 'CUSTOMIZATION' as const, request };
    const result = { requestId, outcome: 'SAVED', customization: home().customization };
    expect(readHistoricalMyHomeTerminal(result, context)).toEqual({ outcome: 'SAVED', amount: 0 });
    expect(() => readHistoricalMyHomeTerminal(result, { ...context, request: { ...request, expectedRevision: 7 } })).toThrow();
    expect(() => readHistoricalMyHomeTerminal(result, { ...context, request: { ...request, catalogVersion: 'my-home-v3' } })).toThrow();
  });
});
