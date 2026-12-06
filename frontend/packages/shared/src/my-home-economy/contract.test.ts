import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { createDefaultMyHomeSelection, MY_HOME_STARTER_ITEM_IDS } from '../my-home-customization';
import * as economy from './index';
import type { MyHomeOperation, MyHomeSyncPendingReason, MyHomeErrorCode } from './index';

const fixture = JSON.parse(
  readFileSync(new URL('./fixtures/acorn-v4.json', import.meta.url), { encoding: 'utf8' }),
) as {
  economyVersion: string;
  starterBalance: number;
  maxBalance: number;
  journalBatchMax: number;
  prices: Record<string, number>;
  quests: unknown[];
  admission: [MyHomeSyncPendingReason, MyHomeOperation, string | null][];
  errors: [MyHomeErrorCode, number, boolean, boolean][];
};
const id = 'b1f4548c-0f1d-4e31-b273-a1a5c7662fd9';
const other = 'c1f4548c-0f1d-4e31-b273-a1a5c7662fd9';
const bytes = (text: string) =>
  Uint8Array.from(
    [...encodeURIComponent(text).matchAll(/%([0-9A-F]{2})|([^%])/g)].map((match) =>
      match[1] === undefined ? match[2]!.charCodeAt(0) : Number.parseInt(match[1], 16),
    ),
  );
const purchase = () => ({
  requestId: id,
  itemId: 'theme.sunny-forest',
  catalogVersion: 'my-home-v4',
  offerVersion: 'acorn-v1:theme.sunny-forest',
  expectedPrice: 100,
});
const claim = () => ({
  requestId: id,
  questId: 'weekly.save',
  periodKey: '2026-09-28',
  economyVersion: 'acorn-v1',
});
const quest = () => ({
  questId: 'weekly.save',
  periodKey: '2026-09-28',
  progress: 3,
  goal: 3,
  rewardAmount: 30,
  status: 'CLAIMABLE',
  claimUntil: '2026-10-11T15:00:00Z',
});
const home = () => ({
  serverTime: '2026-10-01T09:00:00Z',
  catalogVersion: 'my-home-v4',
  economyVersion: 'acorn-v1',
  customization: { revision: 0, selection: createDefaultMyHomeSelection() },
  wallet: { balance: 100 },
  ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS] as string[],
  quests: [quest()],
  syncPending: false,
  syncPendingReason: 'NONE',
});

describe('acorn-v1 independent launch policy', () => {
  it('agrees on all 29 prices, 27 purchasable offers, six quests and bounds', () => {
    expect(Object.fromEntries(economy.MY_HOME_OFFERS.map((o) => [o.itemId, o.price]))).toEqual(
      fixture.prices,
    );
    expect(economy.MY_HOME_OFFERS.filter((o) => o.purchasable)).toHaveLength(27);
    expect(economy.MY_HOME_QUESTS).toEqual(fixture.quests);
    expect(economy.MY_HOME_ECONOMY_VERSION).toBe(fixture.economyVersion);
    expect(economy.MY_HOME_STARTER_BALANCE).toBe(fixture.starterBalance);
    expect(economy.MY_HOME_BALANCE_MAX).toBe(fixture.maxBalance);
    expect(economy.MY_HOME_ACTIVITY_BATCH_MAX).toBe(fixture.journalBatchMax);
  });
  it.each(fixture.admission)('%s admission for %s is %s', (reason, op, failure) => {
    expect(economy.myHomeMutationAdmission(reason, op)).toBe(failure);
  });
  it('never automatically retries money or drops ambiguous request identity', () => {
    expect(economy.MY_HOME_CLIENT_DEADLINE_MS).toBe(10000);
    expect(economy.MY_HOME_READ_RETRIES).toBe(1);
    expect(economy.MY_HOME_MUTATION_RETRIES).toBe(0);
    expect(economy.MY_HOME_BACKLOG_REFRESH_MAX).toBe(3);
    expect(economy.MY_HOME_RECEIPT_RETENTION).toBe('ACCOUNT_LIFETIME');
    for (const code of [
      'TIMEOUT',
      'TRANSPORT_FAILURE',
      'ACTIVITY_SYNC_PENDING',
      'BALANCE_LIMIT',
      'HOME_UNAVAILABLE',
    ] as const)
      expect(economy.myHomeRetryIdentity(code)).toBe('SAME_FROZEN_REQUEST');
    expect(economy.myHomeRetryIdentity('OFFER_CHANGED')).toBe('NEW_REQUEST_AFTER_CONFIRMATION');
  });
});

describe('strict request boundaries', () => {
  const parsers = [
    { name: 'attendance', parse: economy.parseMyHomeAttendanceRequest, valid: { requestId: id } },
    { name: 'purchase', parse: economy.parseMyHomePurchaseRequest, valid: purchase() },
    { name: 'claim', parse: economy.parseMyHomeQuestClaimRequest, valid: claim() },
  ];
  it.each(parsers)(
    '$name rejects malformed, duplicate, oversized or owner-injected requests',
    ({ parse, valid }) => {
      expect(parse(bytes(JSON.stringify(valid)))).toEqual(valid);
      for (const invalid of [
        '',
        'null',
        '[]',
        '{}',
        '{',
        JSON.stringify({ ...valid, ownerId: 'someone' }),
        JSON.stringify({ ...valid, syncPendingReason: 'NONE' }),
        JSON.stringify({ ...valid, requestId: 'not-uuid' }),
        JSON.stringify(valid).replace('"requestId":', `"requestId":"${other}","requestId":`),
        JSON.stringify(valid).replace('"requestId":', `"requestId":"${other}","request\\u0049d":`),
        `${JSON.stringify(valid)} {}`,
        `\ufeff${JSON.stringify(valid)}`,
      ])
        expect(() => parse(bytes(invalid))).toThrow();
      const json = JSON.stringify(valid);
      expect(parse(bytes(json.padEnd(8192)))).toEqual(valid);
      expect(() => parse(bytes(json.padEnd(8193)))).toThrow();
      expect(() => parse(new Uint8Array([0xc0, 0xaf]))).toThrow();
      expect(() =>
        parse(bytes(JSON.stringify({ ...valid, requestId: id.replace('4e31', '1e31') }))),
      ).toThrow();
    },
  );
  it.each([-1, -0, 1.5, 2147483648, Number.MAX_SAFE_INTEGER, NaN, Infinity, '40', null])(
    'rejects invalid expected price %s',
    (expectedPrice) => {
      expect(() => economy.readMyHomePurchaseRequest({ ...purchase(), expectedPrice })).toThrow();
    },
  );
  it('preserves unknown business IDs and versions for server receipts, and freezes retries', () => {
    const request = economy.readMyHomePurchaseRequest({
      ...purchase(),
      itemId: 'accessory.retired',
      catalogVersion: 'future',
    });
    expect(request.itemId).toBe('accessory.retired');
    expect(Object.isFrozen(request)).toBe(true);
    expect(
      economy.readMyHomeQuestClaimRequest({
        ...claim(),
        questId: 'unknown',
        economyVersion: 'future',
      }).questId,
    ).toBe('unknown');
    for (const itemId of ['', 'x'.repeat(65), '색상', 'a\n', 'a b', null])
      expect(() => economy.readMyHomePurchaseRequest({ ...purchase(), itemId })).toThrow();
    for (const periodKey of ['2026-09-29', '2026-02-30', '2026-9-28', 'never'])
      expect(() => economy.readMyHomeQuestClaimRequest({ ...claim(), periodKey })).toThrow();
  });
});

describe('closed response decoding', () => {
  it('reads catalog/state and all pending reasons without altering selection', () => {
    expect(
      economy.readMyHomeCatalog({
        catalogVersion: 'my-home-v4',
        economyVersion: 'acorn-v1',
        offers: economy.MY_HOME_OFFERS,
      }).offers,
    ).toHaveLength(29);
    for (const reason of ['NONE', 'BACKLOG', 'BALANCE_LIMIT'] as const) {
      const state = home();
      state.syncPendingReason = reason;
      state.syncPending = reason !== 'NONE';
      expect(economy.parseMyHomeState(bytes(JSON.stringify(state)))).toEqual(state);
      expect(() =>
        economy.readMyHomeState({ ...state, syncPending: !state.syncPending }),
      ).toThrow();
    }
  });
  it('rejects unsupported and inconsistent offers', () => {
    const offer = economy.MY_HOME_OFFERS.find((o) => o.itemId === 'theme.sunny-forest')!;
    for (const change of [
      { category: 'ACCESSORY' },
      { slot: 'back' },
      { slot: 'floor' },
      { price: 0 },
      { purchasable: false },
      { itemId: 'accessory.retired' },
      { offerVersion: 'old' },
      { url: 'https://example.org' },
    ])
      expect(() => economy.readMyHomeOffer({ ...offer, ...change })).toThrow();
    expect(() =>
      economy.readMyHomeCatalog({
        catalogVersion: 'my-home-v4',
        economyVersion: 'acorn-v1',
        offers: Array(29).fill(offer),
      }),
    ).toThrow();
  });
  it('rejects invalid private state, inventory, revisions and legacy selections', () => {
    for (const change of [
      { ownerId: 'other' },
      { syncPendingReason: 'UNKNOWN' },
      { economyVersion: 'future' },
      { catalogVersion: 'future' },
      { wallet: { balance: -1 } },
      { wallet: { balance: 2147483648 } },
      { ownedItemIds: [] },
      { ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'accessory.old'] },
      { ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'body.acorn'] },
      { ownedItemIds: Array(25).fill('body.acorn') },
      { serverTime: '2026-02-30T00:00:00Z' },
      { serverTime: '2026-10-01T18:00:00+09:00' },
      { customization: { revision: 9007199254740992, selection: createDefaultMyHomeSelection() } },
      {
        customization: {
          revision: 0,
          selection: { ...createDefaultMyHomeSelection(), accessories: {} },
        },
      },
    ])
      expect(() => economy.readMyHomeState({ ...home(), ...change })).toThrow();
    const state = home();
    state.customization.revision = Number.MAX_SAFE_INTEGER;
    expect(economy.readMyHomeState(state).customization.revision).toBe(Number.MAX_SAFE_INTEGER);
  });
  it('bounds quest periods, duplicates, deadlines, values and statuses', () => {
    for (const change of [
      { questId: 'new' },
      { progress: 4 },
      { progress: 1.5 },
      { goal: 4 },
      { rewardAmount: 999 },
      { status: 'READY' },
      { status: 'IN_PROGRESS' },
      { status: 'EXPIRED', progress: 1 },
      { periodKey: '2026-10-05' },
      { periodKey: '2026-09-14' },
      { claimUntil: null },
      { claimUntil: '2026-10-11T14:59:59Z' },
      { owner: 'other' },
    ])
      expect(() =>
        economy.readMyHomeState({ ...home(), quests: [{ ...quest(), ...change }] }),
      ).toThrow();
    expect(() => economy.readMyHomeState({ ...home(), quests: [quest(), quest()] })).toThrow();
    expect(() => economy.readMyHomeState({ ...home(), quests: Array(10).fill(quest()) })).toThrow();
    expect(
      economy.readMyHomeState({
        ...home(),
        quests: [
          {
            ...quest(),
            periodKey: '2026-09-21',
            claimUntil: '2026-10-04T15:00:00Z',
            progress: 1,
            status: 'IN_PROGRESS',
          },
        ],
      }).quests[0]?.progress,
    ).toBe(1);
    expect(
      economy.readMyHomeState({
        ...home(),
        quests: [
          {
            ...quest(),
            questId: 'onboarding.save',
            periodKey: 'once',
            progress: 1,
            goal: 1,
            rewardAmount: 20,
            claimUntil: null,
          },
        ],
      }).quests[0]?.claimUntil,
    ).toBeNull();
  });
  it('validates request binding and zero amounts on ALREADY outcomes', () => {
    for (const [outcome, amount] of [
      ['GRANTED', 5],
      ['ALREADY_GRANTED', 0],
    ] as const) {
      expect(
        economy.readMyHomeAttendanceResponse({ requestId: id, outcome, amount, home: home() }, id)
          .amount,
      ).toBe(amount);
      expect(() =>
        economy.readMyHomeAttendanceResponse(
          { requestId: other, outcome, amount, home: home() },
          id,
        ),
      ).toThrow();
    }
    expect(() =>
      economy.readMyHomeAttendanceResponse(
        { requestId: id, outcome: 'ALREADY_GRANTED', amount: 5, home: home() },
        id,
      ),
    ).toThrow();
    const after = home();
    after.ownedItemIds.push('theme.sunny-forest');
    after.wallet.balance = 0;
    const result = economy.readMyHomePurchaseResponse(
      { requestId: id, outcome: 'PURCHASED', chargedAmount: 100, home: after },
      purchase(),
    );
    expect(result.home.customization).toEqual(home().customization);
    expect(() =>
      economy.readMyHomePurchaseResponse(
        { requestId: id, outcome: 'ALREADY_OWNED', chargedAmount: 100, home: after },
        purchase(),
      ),
    ).toThrow();
    const claimed = { ...home(), quests: [{ ...quest(), status: 'CLAIMED' }] };
    expect(
      economy.readMyHomeQuestClaimResponse(
        { requestId: id, outcome: 'CLAIMED', amount: 30, home: claimed },
        claim(),
      ).amount,
    ).toBe(30);
    expect(() =>
      economy.readMyHomeQuestClaimResponse(
        { requestId: id, outcome: 'ALREADY_CLAIMED', amount: 30, home: claimed },
        claim(),
      ),
    ).toThrow();
  });
  it.each(fixture.errors)(
    'preserves %s status, retry and terminal receipt policy',
    (code, status, retryable, terminalReceipt) => {
      const extras =
        code === 'REVISION_CONFLICT'
          ? { currentCustomization: home().customization }
          : code === 'OFFER_CHANGED'
            ? { currentOffer: economy.MY_HOME_OFFERS[0] }
            : {};
      const body = { code, retryable, ...extras };
      expect(economy.MY_HOME_ERROR_POLICY[code]).toEqual({ status, retryable, terminalReceipt });
      expect(economy.readMyHomeError(status, body)).toEqual(body);
      expect(() => economy.readMyHomeError(status, { ...body, retryable: !retryable })).toThrow();
      expect(() => economy.readMyHomeError(status + 1, body)).toThrow();
      expect(() => economy.readMyHomeError(status, { ...body, ownerId: 'other' })).toThrow();
    },
  );
  it('rejects unknown errors and invalid revision-conflict customization rather than repairing it', () => {
    expect(() =>
      economy.readMyHomeError(409, { code: 'CUSTOMIZATION_INCOMPATIBLE', retryable: false }),
    ).toThrow();
    expect(() =>
      economy.readMyHomeError(409, {
        code: 'REVISION_CONFLICT',
        retryable: false,
        currentCustomization: {
          revision: 0,
          selection: { ...createDefaultMyHomeSelection(), outfitId: 'accessory.old' },
        },
      }),
    ).toThrow();
  });
});

describe('independent verification regressions', () => {
  it('accepts already-paid historical weeks without requiring them in current home', () => {
    const request = { ...claim(), periodKey: '2026-09-14' };
    const result = { requestId: id, outcome: 'ALREADY_CLAIMED', amount: 0, home: home() };
    expect(economy.readMyHomeQuestClaimResponse(result, request).amount).toBe(0);
    expect(() =>
      economy.readMyHomeQuestClaimResponse({ ...result, amount: 30 }, request),
    ).toThrow();
    expect(() =>
      economy.readMyHomeQuestClaimResponse({ ...result, outcome: 'CLAIMED' }, request),
    ).toThrow();
    expect(() =>
      economy.readMyHomeQuestClaimResponse(result, { ...request, questId: 'unknown' }),
    ).toThrow();
    expect(() =>
      economy.readMyHomeQuestClaimResponse(result, { ...request, periodKey: '2026-10-05' }),
    ).toThrow();
    expect(() =>
      economy.readMyHomeQuestClaimResponse(result, { ...request, questId: 'onboarding.save' }),
    ).toThrow();
  });
  it('rejects purchase success for mismatched price or unsupported catalog/offer', () => {
    const after = home();
    after.ownedItemIds.push('theme.sunny-forest');
    for (const outcome of ['PURCHASED', 'ALREADY_OWNED']) {
      for (const changes of [
        { expectedPrice: 80 },
        { catalogVersion: 'future' },
        { offerVersion: 'future:theme.sunny-forest' },
      ]) {
        const request = { ...purchase(), ...changes };
        const result = {
          requestId: id,
          outcome,
          chargedAmount: outcome === 'PURCHASED' ? request.expectedPrice : 0,
          home: after,
        };
        expect(() => economy.readMyHomePurchaseResponse(result, request)).toThrow();
      }
    }
  });
  it('rejects claim success for unsupported economy in either terminal outcome', () => {
    const after = { ...home(), quests: [{ ...quest(), status: 'CLAIMED' }] };
    for (const outcome of ['CLAIMED', 'ALREADY_CLAIMED']) {
      const result = {
        requestId: id,
        outcome,
        amount: outcome === 'CLAIMED' ? 30 : 0,
        home: after,
      };
      expect(() =>
        economy.readMyHomeQuestClaimResponse(result, { ...claim(), economyVersion: 'future' }),
      ).toThrow();
    }
  });
});

describe('PR retry and UUID regressions', () => {
  it('requires a fresh ID for key reuse while preserving the original receipt and ambiguous retries', () => {
    expect(economy.myHomeRetryIdentity('IDEMPOTENCY_KEY_REUSED')).toBe(
      'NEW_REQUEST_AFTER_CONFIRMATION',
    );
    expect(economy.MY_HOME_ERROR_POLICY.IDEMPOTENCY_KEY_REUSED).toEqual({
      status: 409,
      retryable: false,
      terminalReceipt: false,
    });
    expect(economy.myHomeRetryIdentity('INVALID_REQUEST')).toBe('CORRECT_REQUEST');
    expect(economy.myHomeRetryIdentity('TIMEOUT')).toBe('SAME_FROZEN_REQUEST');
    expect(economy.myHomeRetryIdentity('TRANSPORT_FAILURE')).toBe('SAME_FROZEN_REQUEST');
    expect(economy.myHomeRetryIdentity('BALANCE_LIMIT')).toBe('SAME_FROZEN_REQUEST');
  });
  const readers = [
    ...(['GRANTED', 'ALREADY_GRANTED'] as const).map((outcome) => ({
      name: `attendance ${outcome}`,
      read: (responseId: string, expectedId: string) => {
        const request = economy.readMyHomeAttendanceRequest({ requestId: expectedId });
        return economy.parseMyHomeAttendanceResponse(
          bytes(
            JSON.stringify({
              requestId: responseId,
              outcome,
              amount: outcome === 'GRANTED' ? 5 : 0,
              home: home(),
            }),
          ),
          request.requestId,
        );
      },
    })),
    ...(['PURCHASED', 'ALREADY_OWNED'] as const).map((outcome) => ({
      name: `purchase ${outcome}`,
      read: (responseId: string, expectedId: string) => {
        const request = economy.readMyHomePurchaseRequest({ ...purchase(), requestId: expectedId });
        const after = home();
        after.ownedItemIds.push('theme.sunny-forest');
        return economy.parseMyHomePurchaseResponse(
          bytes(
            JSON.stringify({
              requestId: responseId,
              outcome,
              chargedAmount: outcome === 'PURCHASED' ? 100 : 0,
              home: after,
            }),
          ),
          request,
        );
      },
    })),
    ...(['CLAIMED', 'ALREADY_CLAIMED'] as const).map((outcome) => ({
      name: `quest ${outcome}`,
      read: (responseId: string, expectedId: string) => {
        const request = economy.readMyHomeQuestClaimRequest({ ...claim(), requestId: expectedId });
        const after = { ...home(), quests: [{ ...quest(), status: 'CLAIMED' }] };
        return economy.parseMyHomeQuestClaimResponse(
          bytes(
            JSON.stringify({
              requestId: responseId,
              outcome,
              amount: outcome === 'CLAIMED' ? 30 : 0,
              home: after,
            }),
          ),
          request,
        );
      },
    })),
  ];
  it.each(readers)(
    '$name correlates the same UUID regardless of case and rejects different or malformed IDs',
    ({ read }) => {
      const spellings = [id, id.toUpperCase(), id.slice(0, 8).toUpperCase() + id.slice(8)];
      for (const expectedId of spellings) {
        for (const responseId of spellings)
          expect(read(responseId, expectedId).requestId).toBe(expectedId);
        for (const responseId of [
          other,
          other.toUpperCase(),
          'not-a-uuid',
          id.replace('4e31', '1e31'),
        ])
          expect(() => read(responseId, expectedId)).toThrow();
      }
      expect(() => read(id, 'not-a-uuid')).toThrow();
    },
  );
});
