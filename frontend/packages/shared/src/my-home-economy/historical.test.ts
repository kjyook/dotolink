import { describe, expect, it } from 'vitest';
import {
  createDefaultMyHomeSelection as legacySelection,
  MY_HOME_CATALOG as legacyCatalog,
} from '../my-home-customization/historical-v1';
import { createDefaultMyHomeSelection, readMyHomeSelection } from '../my-home-customization';
import {
  parseHistoricalMyHomeTerminal,
  readHistoricalMyHomeTerminal,
  readMyHomeState,
  type MyHomeReceiptContext,
} from './index';
const requestId = '38000000-0000-4000-8000-000000000011';
const home = () => ({
  serverTime: '2026-10-01T09:00:00Z',
  catalogVersion: 'my-home-v1',
  economyVersion: 'acorn-v1',
  customization: { revision: 9, selection: legacySelection() },
  wallet: { balance: 60 },
  ownedItemIds: legacyCatalog.map((item) => item.id),
  quests: [],
  syncPending: false,
  syncPendingReason: 'NONE',
});
const purchase = {
  requestId,
  itemId: 'furniture.plant',
  catalogVersion: 'my-home-v1',
  offerVersion: 'acorn-v1:furniture.plant',
  expectedPrice: 40,
};
const context = (
  operation: MyHomeReceiptContext['operation'],
  request: unknown,
): MyHomeReceiptContext => ({ catalogVersion: 'my-home-v1', operation, request });
describe('isolated strict v1 terminal receipts', () => {
  it.each(['PURCHASED', 'ALREADY_OWNED'] as const)(
    'accepts %s with the original 24-item inventory and returns no historical home',
    (outcome) => {
      const response = {
        requestId,
        outcome,
        chargedAmount: outcome === 'PURCHASED' ? 40 : 0,
        home: home(),
      };
      const terminal = readHistoricalMyHomeTerminal(response, context('PURCHASE', purchase));
      expect(terminal).toEqual({ outcome, amount: response.chargedAmount });
      expect(terminal).not.toHaveProperty('home');
      expect(() => readMyHomeState(response.home)).toThrow();
      expect(() => readMyHomeSelection(response.home.customization.selection)).toThrow();
    },
  );
  it('binds SAVED to the exact original selection/revision/catalog instead of guessing a version', () => {
    const request = {
      requestId,
      catalogVersion: 'my-home-v1',
      expectedRevision: 8,
      selection: legacySelection(),
    };
    const result = { requestId, outcome: 'SAVED', customization: home().customization };
    expect(readHistoricalMyHomeTerminal(result, context('CUSTOMIZATION', request))).toEqual({
      outcome: 'SAVED',
      amount: 0,
    });
    for (const wrong of [
      context('CUSTOMIZATION', { ...request, expectedRevision: 7 }),
      context('CUSTOMIZATION', { ...request, selection: createDefaultMyHomeSelection() }),
      { ...context('CUSTOMIZATION', request), catalogVersion: 'my-home-v2' },
      context('CUSTOMIZATION', { ...request, catalogVersion: 'my-home-v2' }),
    ])
      expect(() => readHistoricalMyHomeTerminal(result, wrong)).toThrow();
  });
  it('requires attendance/claim catalog context captured before the request and validates their full terminal response', () => {
    const attendance = { requestId, outcome: 'GRANTED', amount: 5, home: home() };
    expect(readHistoricalMyHomeTerminal(attendance, context('ATTENDANCE', { requestId }))).toEqual({
      outcome: 'GRANTED',
      amount: 5,
      serverTime: home().serverTime,
    });
    expect(() =>
      readHistoricalMyHomeTerminal(attendance, {
        ...context('ATTENDANCE', { requestId }),
        catalogVersion: 'my-home-v2',
      }),
    ).toThrow();
    const request = {
      requestId,
      questId: 'onboarding.save',
      periodKey: 'once',
      economyVersion: 'acorn-v1',
    };
    const result = {
      requestId,
      outcome: 'CLAIMED',
      amount: 20,
      home: {
        ...home(),
        quests: [
          {
            questId: 'onboarding.save',
            periodKey: 'once',
            progress: 1,
            goal: 1,
            rewardAmount: 20,
            status: 'CLAIMED',
            claimUntil: null,
          },
        ],
      },
    };
    expect(readHistoricalMyHomeTerminal(result, context('QUEST_CLAIM', request))).toEqual({
      outcome: 'CLAIMED',
      amount: 20,
    });
    expect(() =>
      readHistoricalMyHomeTerminal(
        result,
        context('QUEST_CLAIM', { ...request, questId: 'onboarding.visit' }),
      ),
    ).toThrow();
  });
  it.each([
    { requestId: '38000000-0000-4000-8000-000000000012' },
    { chargedAmount: 41 },
    { home: { ...home(), catalogVersion: 'my-home-v2' } },
    { home: { ...home(), ownedItemIds: [...legacyCatalog.map((item) => item.id), 'body.acorn'] } },
    {
      home: {
        ...home(),
        ownedItemIds: [...legacyCatalog.map((item) => item.id).slice(1), 'outfit.clover-frog'],
      },
    },
    {
      home: {
        ...home(),
        customization: {
          ...home().customization,
          selection: { ...legacySelection(), ownerId: 'other' },
        },
      },
    },
  ])('rejects a foreign/corrupt historical result %#', (change) => {
    expect(() =>
      readHistoricalMyHomeTerminal(
        { requestId, outcome: 'PURCHASED', chargedAmount: 40, home: home(), ...change },
        context('PURCHASE', purchase),
      ),
    ).toThrow();
  });
  it('keeps operation/body correlation and rejects duplicate JSON fields', () => {
    const result = { requestId, outcome: 'PURCHASED', chargedAmount: 40, home: home() };
    for (const wrong of [
      context('PURCHASE', { ...purchase, itemId: 'furniture.bookshelf' }),
      context('PURCHASE', { ...purchase, expectedPrice: 80 }),
      context('PURCHASE', { ...purchase, offerVersion: 'future' }),
      context('ATTENDANCE', purchase),
    ])
      expect(() => readHistoricalMyHomeTerminal(result, wrong)).toThrow();
    const duplicateJson = JSON.stringify(result).replace(
      '"outcome":',
      '"outcome":"ALREADY_OWNED","outcome":',
    );
    const bytes = Uint8Array.from(
      [...encodeURIComponent(duplicateJson).matchAll(/%([0-9A-F]{2})|([^%])/g)].map((match) =>
        match[1] === undefined ? match[2]!.charCodeAt(0) : Number.parseInt(match[1], 16),
      ),
    );
    expect(() => parseHistoricalMyHomeTerminal(bytes, context('PURCHASE', purchase))).toThrow();
  });
});
