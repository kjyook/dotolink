import { currentQuests, legacyHome } from './quest-test-fixture';
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  createDefaultMyHomeSelection,
  MY_HOME_STARTER_ITEM_IDS,
} from '@pinpop/shared/my-home-customization';
import { MY_HOME_OFFERS, type MyHomeState } from '@pinpop/shared/my-home-economy';
import {
  createDefaultMyHomeSelection as legacySelection,
  MY_HOME_CATALOG as legacyCatalog,
} from '../../../../../packages/shared/src/my-home-customization/historical-v1';
import { MY_HOME_CATALOG as v2Catalog } from '../../../../../packages/shared/src/my-home-customization/historical-v2';
import { MY_HOME_CATALOG as v3Catalog } from '../../../../../packages/shared/src/my-home-customization/historical-v3';
import {
  NativeMyHomeController,
  myHomeEnabled,
  type MyHomePort,
  type HomeWireResponse,
} from './home-controller';

const uuid = (n: number) => `b1f4548c-0f1d-4e31-b273-${String(n).padStart(12, '0')}`;
const bytes = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));
const response = (value: unknown, status = 200): HomeWireResponse => ({
  kind: 'response',
  status,
  bytes: bytes(value),
});
const home = (): MyHomeState => ({
  serverTime: '2026-10-03T00:00:00Z',
  catalogVersion: 'my-home-v4',
  economyVersion: 'acorn-v1',
  customization: { revision: 0, selection: createDefaultMyHomeSelection() },
  wallet: { balance: 100 },
  ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest'],
  quests: currentQuests(),
  syncPending: false,
  syncPendingReason: 'NONE',
});
const controllers: NativeMyHomeController[] = [];
afterEach(() => {
  controllers.splice(0).forEach((controller) => controller.dispose());
});
async function flush() {
  for (let i = 0; i < 30; i++) await Promise.resolve();
}
function setup(value = home()) {
  let epoch = 9,
    sequence = 0;
  const current = { value };
  const port: MyHomePort = {
    currentEpoch: () => epoch,
    newId: vi.fn(async () => uuid(++sequence)),
    readRecentVisits: async () => ({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-recent-visits.v1',
        totalVisitCount: 0,
        visits: [],
      },
    }),
    readCounts: vi.fn(async () => ({ saved: 12, visited: 4 })),
    request: vi.fn(async (wire) => {
      if (wire.path === '/catalog')
        return response({
          catalogVersion: 'my-home-v4',
          economyVersion: 'acorn-v1',
          offers: MY_HOME_OFFERS,
        });
      if (wire.method === 'GET') return response(current.value);
      const input = JSON.parse(wire.body!);
      return response({
        requestId: input.requestId,
        outcome: 'ALREADY_GRANTED',
        amount: 0,
        home: legacyHome(current.value),
      });
    }),
  };
  const controller = new NativeMyHomeController(epoch, port);
  controllers.push(controller);
  return { controller, port, current, changeOwner: () => epoch++ };
}
describe('Native home owner and immutable mutations', () => {
  it.each([
    ['purchase', false],
    ['purchase', true],
    ['attendance', false],
    ['attendance', true],
  ] as const)(
    'settles a pre-cutover %s receipt without importing its home when refresh fails=%s',
    async (operation, failRead) => {
      const { controller, port, current } = setup();
      await controller.activate(true);
      const before = controller.snapshot().home;
      const requestId = uuid(99);
      const input = Object.freeze(
        operation === 'purchase'
          ? {
              requestId,
              itemId: 'furniture.plant',
              catalogVersion: 'my-home-v1',
              offerVersion: 'acorn-v1:furniture.plant',
              expectedPrice: 40,
            }
          : { requestId },
      );
      const wire = Object.freeze({
        method: 'POST',
        path: operation === 'purchase' ? '/purchases' : '/attendance',
        body: JSON.stringify(input),
      });
      // Restore only a pre-cutover memory attempt in the test host. Production has
      // no receipt journal/import API and its v2 state decoder never accepts v1.
      Object.assign(controller, {
        frozen: {
          operation,
          requestId,
          wire,
          purchase: operation === 'purchase' ? input : undefined,
          receiptContext: Object.freeze({
            catalogVersion: 'my-home-v1',
        quests: [],
            operation: operation === 'purchase' ? 'PURCHASE' : 'ATTENDANCE',
            request: input,
          }),
        },
        state: { ...controller.snapshot(), mutation: 'retry', mutationOperation: operation },
      });
      current.value = { ...home(), wallet: { balance: 555 } };
      const historical = {
        ...home(),
        catalogVersion: 'my-home-v1',
        quests: [],
        wallet: { balance: 60 },
        customization: { revision: 9, selection: legacySelection() },
        ownedItemIds: legacyCatalog.map((item) => item.id),
      };
      vi.mocked(port.request).mockImplementation(async (request) =>
        request.method === 'GET'
          ? failRead
            ? { kind: 'transport' }
            : response(current.value)
          : response(
              operation === 'purchase'
                ? { requestId, outcome: 'PURCHASED', chargedAmount: 40, home: historical }
                : { requestId, outcome: 'GRANTED', amount: 5, home: historical },
            ),
      );
      vi.mocked(port.request).mockClear();
      await controller.retry();
      expect(controller.snapshot()).toMatchObject({
        mutation: 'idle',
        mutationOperation: null,
        confirmedItem: null,
        confirmedCharge: null,
        invalidResponse: false,
        refreshFailed: failRead,
      });
      expect(controller.snapshot().home?.catalogVersion).toBe('my-home-v4');
      expect(controller.snapshot().home?.wallet.balance).toBe(
        failRead ? before!.wallet.balance : 555,
      );
      expect(
        controller.snapshot().home?.ownedItemIds.some((id) => id.startsWith('furniture.')),
      ).toBe(false);
      expect(
        Object.values(controller.snapshot().home!.customization.selection.home.slots).every(
          (value) => value === null,
        ),
      ).toBe(true);
      await controller.retry();
      const writes = vi
        .mocked(port.request)
        .mock.calls.filter(([request]) => request.method !== 'GET');
      expect(writes).toHaveLength(1);
      expect(writes[0]![0]).toBe(wire);
    },
  );
  it.each([
    ['purchase', false],
    ['purchase', true],
    ['attendance', false],
    ['attendance', true],
  ] as const)(
    'settles a v2 %s receipt without importing its home when refresh fails=%s',
    async (operation, failRead) => {
      const { controller, port, current } = setup();
      await controller.activate(true);
      const before = controller.snapshot().home;
      const requestId = uuid(99);
      const input = Object.freeze(
        operation === 'purchase'
          ? {
              requestId,
              itemId: 'theme.sunny-forest',
              catalogVersion: 'my-home-v2',
              offerVersion: 'acorn-v1:theme.sunny-forest',
              expectedPrice: 100,
            }
          : { requestId },
      );
      const wire = Object.freeze({
        method: 'POST',
        path: operation === 'purchase' ? '/purchases' : '/attendance',
        body: JSON.stringify(input),
      });
      // Restore only a pre-cutover memory attempt in the test host. Production has
      // no receipt journal/import API and its v2 state decoder never accepts v1.
      Object.assign(controller, {
        frozen: {
          operation,
          requestId,
          wire,
          purchase: operation === 'purchase' ? input : undefined,
          receiptContext: Object.freeze({
            catalogVersion: 'my-home-v2',
        quests: [],
            operation: operation === 'purchase' ? 'PURCHASE' : 'ATTENDANCE',
            request: input,
          }),
        },
        state: { ...controller.snapshot(), mutation: 'retry', mutationOperation: operation },
      });
      current.value = { ...home(), wallet: { balance: 555 } };
      const historical = {
        ...home(),
        catalogVersion: 'my-home-v2',
        quests: [],
        wallet: { balance: 60 },
        customization: { revision: 9, selection: createDefaultMyHomeSelection() },
        ownedItemIds: v2Catalog.map((item) => item.id),
      };
      vi.mocked(port.request).mockImplementation(async (request) =>
        request.method === 'GET'
          ? failRead
            ? { kind: 'transport' }
            : response(current.value)
          : response(
              operation === 'purchase'
                ? { requestId, outcome: 'PURCHASED', chargedAmount: 100, home: historical }
                : { requestId, outcome: 'GRANTED', amount: 5, home: historical },
            ),
      );
      vi.mocked(port.request).mockClear();
      await controller.retry();
      expect(controller.snapshot()).toMatchObject({
        mutation: 'idle',
        mutationOperation: null,
        confirmedItem: null,
        confirmedCharge: null,
        invalidResponse: false,
        refreshFailed: failRead,
      });
      expect(controller.snapshot().home?.catalogVersion).toBe('my-home-v4');
      expect(controller.snapshot().home?.wallet.balance).toBe(
        failRead ? before!.wallet.balance : 555,
      );
      expect(
        controller.snapshot().home?.ownedItemIds.some((id) => id.startsWith('furniture.')),
      ).toBe(false);
      expect(
        Object.values(controller.snapshot().home!.customization.selection.home.slots).every(
          (value) => value === null,
        ),
      ).toBe(true);
      await controller.retry();
      const writes = vi
        .mocked(port.request)
        .mock.calls.filter(([request]) => request.method !== 'GET');
      expect(writes).toHaveLength(1);
      expect(writes[0]![0]).toBe(wire);
    },
  );
  it.each([
    ['purchase', false],
    ['purchase', true],
    ['attendance', false],
    ['attendance', true],
  ] as const)(
    'settles a v3 %s receipt without importing its home when refresh fails=%s',
    async (operation, failRead) => {
      const { controller, port, current } = setup();
      await controller.activate(true);
      const before = controller.snapshot().home;
      const requestId = uuid(99);
      const input = Object.freeze(
        operation === 'purchase'
          ? {
              requestId,
              itemId: 'theme.sunny-forest',
              catalogVersion: 'my-home-v3',
              offerVersion: 'acorn-v1:theme.sunny-forest',
              expectedPrice: 100,
            }
          : { requestId },
      );
      const wire = Object.freeze({
        method: 'POST',
        path: operation === 'purchase' ? '/purchases' : '/attendance',
        body: JSON.stringify(input),
      });
      // Restore only a pre-cutover memory attempt in the test host. Production has
      // no receipt journal/import API and its v4 state decoder never accepts v3.
      Object.assign(controller, {
        frozen: {
          operation,
          requestId,
          wire,
          purchase: operation === 'purchase' ? input : undefined,
          receiptContext: Object.freeze({
            catalogVersion: 'my-home-v3',
        quests: [],
            operation: operation === 'purchase' ? 'PURCHASE' : 'ATTENDANCE',
            request: input,
          }),
        },
        state: { ...controller.snapshot(), mutation: 'retry', mutationOperation: operation },
      });
      current.value = { ...home(), wallet: { balance: 555 } };
      const historical = {
        ...home(),
        catalogVersion: 'my-home-v3',
        quests: [],
        wallet: { balance: 60 },
        customization: { revision: 9, selection: createDefaultMyHomeSelection() },
        ownedItemIds: v3Catalog.map((item) => item.id),
      };
      vi.mocked(port.request).mockImplementation(async (request) =>
        request.method === 'GET'
          ? failRead
            ? { kind: 'transport' }
            : response(current.value)
          : response(
              operation === 'purchase'
                ? { requestId, outcome: 'PURCHASED', chargedAmount: 100, home: historical }
                : { requestId, outcome: 'GRANTED', amount: 5, home: historical },
            ),
      );
      vi.mocked(port.request).mockClear();
      await controller.retry();
      expect(controller.snapshot()).toMatchObject({
        mutation: 'idle',
        mutationOperation: null,
        confirmedItem: null,
        confirmedCharge: null,
        invalidResponse: false,
        refreshFailed: failRead,
      });
      expect(controller.snapshot().home?.catalogVersion).toBe('my-home-v4');
      expect(controller.snapshot().home?.wallet.balance).toBe(
        failRead ? before!.wallet.balance : 555,
      );
      expect(
        controller.snapshot().home?.ownedItemIds.some((id) => id.startsWith('furniture.')),
      ).toBe(false);
      expect(
        Object.values(controller.snapshot().home!.customization.selection.home.slots).every(
          (value) => value === null,
        ),
      ).toBe(true);
      await controller.retry();
      const writes = vi
        .mocked(port.request)
        .mock.calls.filter(([request]) => request.method !== 'GET');
      expect(writes).toHaveLength(1);
      expect(writes[0]![0]).toBe(wire);
    },
  );
  it('purges recent visits and late activity after a place rights boundary while retaining wallet and editor', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    const retained = controller.snapshot();
    expect(retained.recentVisits).not.toBeNull();
    let finish!: (value: Awaited<ReturnType<MyHomePort['readRecentVisits']>>) => void;
    port.readRecentVisits = () =>
      new Promise((resolve) => {
        finish = resolve;
      });
    const activity = controller.refreshActivity(true);
    controller.clearPlaceProjection();
    finish({ kind: 'success', value: retained.recentVisits! });
    await activity;
    expect(controller.snapshot()).toMatchObject({
      recentVisits: null,
      counts: null,
      recentVisitsPhase: 'unavailable',
    });
    expect(controller.snapshot().home).toBe(retained.home);
    expect(controller.snapshot().draft).toBe(retained.draft);
    expect(controller.snapshot().editorBase).toBe(retained.editorBase);
  });
  it('replaces temporary items across slots without losing owned edits and resumes owned selection without a Close step', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    const ownedEdit = controller.snapshot().draft;
    const before = vi.mocked(port.request).mock.calls.length;
    controller.select({ type: 'select', itemId: 'theme.sunny-forest' });
    controller.select({ type: 'select', itemId: 'outfit.cloud-bunny' });
    expect(controller.snapshot().draft?.outfitId).toBe('outfit.cloud-bunny');
    expect(controller.snapshot().draft?.home.slots.greenery).toBeNull();
    expect(controller.snapshot().draft?.home.slots.lighting).toBeNull();
    expect(controller.snapshot().tryOnRestore).toEqual(ownedEdit);
    await controller.save(true);
    expect(vi.mocked(port.request).mock.calls).toHaveLength(before);
    controller.select({ type: 'select', itemId: 'body.acorn' });
    expect(controller.snapshot().tryOnRestore).toBeNull();
    expect(controller.snapshot().draft).toEqual(ownedEdit);
    expect(controller.draftOwned()).toBe(true);
  });
  it('keeps the editor revision and conflict when an owned shop item follows a newer home read', async () => {
    const { controller, current, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    controller.select({ type: 'select', itemId: 'theme.sunny-forest' });
    const editorBase = controller.snapshot().editorBase;
    controller.open('shop');
    const newer = { revision: 2, selection: createDefaultMyHomeSelection() };
    current.value = { ...home(), customization: newer };
    await controller.refresh(false);
    controller.equipOwned('body.acorn');
    expect(controller.snapshot().editorBase).toBe(editorBase);
    expect(controller.snapshot().draft?.home.slots.lighting).toBeNull();
    expect(controller.snapshot().draft?.home.slots.greenery).toBeNull();
    vi.mocked(port.request).mockResolvedValueOnce(
      response({ code: 'REVISION_CONFLICT', retryable: false, currentCustomization: newer }, 409),
    );
    await controller.save(true);
    const writes = vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT');
    expect(writes).toHaveLength(1);
    expect(JSON.parse(writes[0]![0].body!).expectedRevision).toBe(0);
    controller.open('shop');
    controller.equipOwned('body.acorn');
    expect(controller.hasConflict()).toBe(true);
    await controller.save(true);
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
    ).toHaveLength(1);
  });
  it('returns from shop and exploration with the same unsaved edit and comparison revision', async () => {
    const { controller } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    controller.select({ type: 'select', itemId: 'theme.sunny-forest' });
    const preview = controller.snapshot().draft;
    const editorBase = controller.snapshot().editorBase;
    controller.open('shop');
    controller.open('quests');
    controller.open('shop');
    expect(controller.returnFromShop()).toBe(true);
    expect(controller.snapshot().page).toBe('room');
    expect(controller.snapshot().draft).toBe(preview);
    expect(controller.snapshot().editorBase).toBe(editorBase);
    controller.endTryOn();
    expect(controller.snapshot().tryOnRestore).toBeNull();
    expect(controller.snapshot().draft?.home.slots.lighting).toBeNull();
  });
  it.each(['return', 'browse', 'equip'] as const)(
    'preserves owned edits and requires explicit equip after purchase when choosing %s',
    async (action) => {
      const { controller, port, current } = setup();
      await controller.activate(true);
      controller.open('room');
      controller.select({ type: 'select', itemId: 'theme.starry-forest' });
      const ownedEdit = controller.snapshot().draft;
      controller.select({ type: 'select', itemId: 'theme.sunny-forest' });
      controller.open('shop');
      vi.mocked(port.request).mockImplementationOnce(async (wire) => {
        current.value = {
          ...home(),
          wallet: { balance: 0 },
          ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest', 'theme.sunny-forest'],
        };
        return response({
          requestId: JSON.parse(wire.body!).requestId,
          outcome: 'PURCHASED',
          chargedAmount: 100,
          home: legacyHome(current.value),
        });
      });
      await controller.purchase('theme.sunny-forest');
      expect(controller.snapshot().confirmedCharge).toBe(100);
      expect(controller.snapshot().home?.customization.selection.home.slots.greenery).toBeNull();
      if (action === 'equip') {
        controller.equipConfirmed();
        expect(controller.snapshot().draft?.home.themeId).toBe('theme.sunny-forest');
      } else {
        if (action === 'browse') controller.continueShopping();
        expect(controller.returnFromShop()).toBe(true);
        expect(controller.snapshot().draft).toEqual(ownedEdit);
      }
      expect(controller.snapshot().draft?.home.slots.lighting).toBeNull();
      expect(controller.snapshot().tryOnRestore).toBeNull();
      expect(controller.snapshot().editorBase?.revision).toBe(0);
      expect(
        vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
      ).toHaveLength(0);
    },
  );
  it.each(['theme.cozy-attic', 'theme.rainy-bookroom'] as const)(
    'previews and purchases %s without an automatic selection save',
    async (themeId) => {
      const { controller, port, current } = setup();
      await controller.activate(true);
      controller.open('room');
      controller.select({ type: 'select', itemId: 'theme.starry-forest' });
      const ownedEdit = controller.snapshot().draft;
      controller.select({ type: 'select', itemId: themeId });
      controller.open('shop');
      vi.mocked(port.request).mockImplementationOnce(async (wire) => {
        current.value = {
          ...home(),
          wallet: { balance: 0 },
          ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest', themeId],
        };
        return response({
          requestId: JSON.parse(wire.body!).requestId,
          outcome: 'PURCHASED',
          chargedAmount: 100,
          home: legacyHome(current.value),
        });
      });
      await controller.purchase(themeId);
      expect(controller.snapshot().confirmedCharge).toBe(100);
      expect(controller.snapshot().home?.customization.selection.home.slots.greenery).toBeNull();
      expect(controller.snapshot().home?.customization.selection.home.themeId).toBe('theme.cozy');
      controller.equipConfirmed();
      expect(controller.snapshot().draft?.home.themeId).toBe(themeId);
      expect(controller.snapshot().draft?.home.slots.lighting).toBeNull();
      expect(controller.snapshot().tryOnRestore).toBeNull();
      expect(controller.snapshot().editorBase?.revision).toBe(0);
      expect(
        vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
      ).toHaveLength(0);
    },
  );
  it('blocks further saves after conflict while allowing preview until explicit latest load', async () => {
    const { controller, port, current } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    const newer = { revision: 2, selection: createDefaultMyHomeSelection() };
    vi.mocked(port.request).mockResolvedValueOnce(
      response({ code: 'REVISION_CONFLICT', retryable: false, currentCustomization: newer }, 409),
    );
    await controller.save(true);
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    await controller.save(true);
    expect(controller.snapshot().error?.code).toBe('REVISION_CONFLICT');
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
    ).toHaveLength(1);
    current.value = { ...home(), customization: newer };
    await controller.loadLatest();
    expect(controller.snapshot().editorBase?.revision).toBe(2);
    expect(controller.snapshot().error).toBeNull();
  });
  it('uses the existing My Page fallback if a previously ready server becomes unavailable', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    vi.mocked(port.request).mockResolvedValue(
      response({ code: 'HOME_UNAVAILABLE', retryable: true }, 503),
    );
    await controller.refresh();
    expect(controller.snapshot().phase).toBe('unavailable');
    expect(controller.snapshot().page).toBe('home');
    expect(controller.snapshot().home).not.toBeNull();
  });
  it('does not save a newly selected draft using readiness captured for the previous preview', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    const prepared = controller.snapshot().draft!;
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    await controller.save(true, prepared);
    expect(vi.mocked(port.request).mock.calls.some(([wire]) => wire.method === 'PUT')).toBe(false);
  });
  it('keeps the frozen body while returning home during an unknown save', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    vi.mocked(port.request).mockResolvedValueOnce({ kind: 'transport' });
    await controller.save(true);
    const attempt = vi.mocked(port.request).mock.calls.at(-1)![0];
    controller.returnHomeWithPending();
    expect(controller.snapshot().page).toBe('home');
    vi.mocked(port.request).mockResolvedValueOnce({ kind: 'transport' });
    await controller.retry();
    expect(vi.mocked(port.request).mock.calls.at(-1)![0]).toBe(attempt);
  });
  it('defaults off and performs no automatic repair on unsupported state', async () => {
    expect([undefined, '0', true, 1].map(myHomeEnabled)).toEqual([false, false, false, false]);
    const { controller, current, port } = setup();
    await controller.activate(true);
    current.value = { ...current.value, catalogVersion: 'future' } as unknown as MyHomeState;
    await controller.refresh();
    expect(controller.snapshot().invalidResponse).toBe(true);
    expect(controller.snapshot().home?.catalogVersion).toBe('my-home-v4');
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
    ).toHaveLength(0);
  });
  it('keeps independent choices, same-selection no-op, try-on restore and cancellation without writes', async () => {
    const { controller, port, current } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    const draft = controller.snapshot().draft;
    controller.select({ type: 'select', itemId: 'body.acorn' });
    expect(controller.snapshot().draft).toBe(draft);
    controller.select({ type: 'select', itemId: 'outfit.cloud-bunny' });
    expect(controller.draftOwned()).toBe(false);
    await controller.save(true);
    controller.endTryOn();
    expect(controller.snapshot().draft).toEqual(draft);
    controller.discard();
    expect(controller.snapshot().home?.customization).toEqual(current.value.customization);
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
    ).toHaveLength(0);
  });
  it('freezes exact save body/ID after unknown, coalesces taps and retries only explicitly', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    await controller.save(false);
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
    ).toHaveLength(0);
    let resolve!: (value: HomeWireResponse) => void;
    vi.mocked(port.request).mockImplementationOnce(
      () =>
        new Promise((done) => {
          resolve = done;
        }),
    );
    const first = controller.save(true);
    await flush();
    await controller.save(true);
    resolve({ kind: 'transport' });
    await first;
    expect(controller.snapshot().mutation).toBe('retry');
    const original = vi.mocked(port.request).mock.calls.at(-1)![0];
    vi.mocked(port.request).mockResolvedValueOnce({ kind: 'transport' });
    await controller.retry();
    expect(vi.mocked(port.request).mock.calls.at(-1)![0]).toBe(original);
    expect(port.newId).toHaveBeenCalledTimes(2); // One attendance plus one save.
  });
  it('uses a fresh UUID after terminal key reuse, without a repair PUT', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    vi.mocked(port.request).mockResolvedValueOnce(
      response({ code: 'IDEMPOTENCY_KEY_REUSED', retryable: false }, 409),
    );
    await controller.save(true);
    const first = JSON.parse(vi.mocked(port.request).mock.calls.at(-1)![0].body!);
    await controller.retry(); // Terminal refusal cannot reuse the old receipt.
    vi.mocked(port.request).mockResolvedValueOnce({ kind: 'transport' });
    await controller.save(true);
    const next = JSON.parse(vi.mocked(port.request).mock.calls.at(-1)![0].body!);
    expect(next.requestId).not.toBe(first.requestId);
    expect(next.selection).toEqual(first.selection);
  });
  it('retains a frozen request through hidden/foreground and drops late responses after account change', async () => {
    const { controller, port, changeOwner } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    let resolve!: (value: HomeWireResponse) => void;
    vi.mocked(port.request).mockImplementationOnce(
      () =>
        new Promise((done) => {
          resolve = done;
        }),
    );
    const save = controller.save(true);
    await flush();
    await controller.activate(false);
    expect(controller.snapshot().mutation).toBe('retry');
    changeOwner();
    resolve(response({}));
    await save;
    expect(controller.snapshot().message).not.toBe('저장했어요.');
    controller.dispose();
    expect(controller.snapshot().home).toBeNull();
  });
  it('does not leave a pending mutation when hidden during UUID preparation', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    let resolve!: (id: string) => void;
    vi.mocked(port.newId).mockImplementationOnce(
      () =>
        new Promise((done) => {
          resolve = done;
        }),
    );
    const save = controller.save(true);
    await controller.activate(false);
    resolve(uuid(77));
    await save;
    expect(controller.snapshot().mutation).toBe('idle');
  });
});
describe('Native balance admission and receipt refresh', () => {
  it('preserves a refused attendance while allowing a recovery purchase and retries its exact identity explicitly', async () => {
    const value = { ...home(), wallet: { balance: 2_147_483_647 } };
    const { controller, port, current } = setup(value);
    const original = vi.mocked(port.request).getMockImplementation()!;
    vi.mocked(port.request).mockImplementation(async (wire, signal) =>
      wire.path === '/attendance'
        ? response({ code: 'BALANCE_LIMIT', retryable: true }, 409)
        : original(wire, signal),
    );
    await controller.activate(true);
    const attendance = vi
      .mocked(port.request)
      .mock.calls.find(([wire]) => wire.path === '/attendance')![0];
    expect(controller.snapshot().mutation).toBe('idle');
    expect(controller.snapshot().waitingOperation).toBe('attendance');
    controller.open('shop');
    expect(controller.snapshot().page).toBe('shop');
    expect(controller.canPurchase()).toBe(true);
    current.value = {
      ...value,
      wallet: { balance: value.wallet.balance - 40 },
      ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest', 'theme.sunny-forest'],
    };
    vi.mocked(port.request).mockImplementationOnce(async (wire) =>
      response({
        requestId: JSON.parse(wire.body!).requestId,
        outcome: 'PURCHASED',
        chargedAmount: 100,
        home: legacyHome(current.value),
      }),
    );
    await controller.purchase('theme.sunny-forest');
    expect(controller.snapshot().waitingOperation).toBe('attendance');
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.path === '/attendance'),
    ).toHaveLength(1);
    vi.mocked(port.request).mockImplementationOnce(async (wire) =>
      response({
        requestId: JSON.parse(wire.body!).requestId,
        outcome: 'GRANTED',
        amount: 5,
        home: legacyHome(current.value),
      }),
    );
    await controller.retry();
    expect(
      vi
        .mocked(port.request)
        .mock.calls.filter(([wire]) => wire.path === '/attendance')
        .at(-1)![0],
    ).toBe(attendance);
    expect(controller.snapshot().waitingOperation).toBeNull();
    expect(port.newId).toHaveBeenCalledTimes(2);
  });
  it('retains both refused identities if a recovery purchase meets a newly pending activity', async () => {
    const { controller, port } = setup();
    const original = vi.mocked(port.request).getMockImplementation()!;
    vi.mocked(port.request).mockImplementation(async (wire, signal) =>
      wire.path === '/attendance' || wire.path === '/purchases'
        ? response(
            {
              code: wire.path === '/attendance' ? 'BALANCE_LIMIT' : 'ACTIVITY_SYNC_PENDING',
              retryable: true,
            },
            409,
          )
        : original(wire, signal),
    );
    await controller.activate(true);
    const attendance = vi.mocked(port.request).mock.calls.at(-1)![0];
    controller.open('shop');
    await controller.purchase('theme.sunny-forest');
    const purchase = vi.mocked(port.request).mock.calls.at(-1)![0];
    expect(controller.canPurchase()).toBe(false);
    vi.mocked(port.request).mockImplementationOnce(async (wire) =>
      response({
        requestId: JSON.parse(wire.body!).requestId,
        outcome: 'ALREADY_GRANTED',
        amount: 0,
        home: legacyHome(home()),
      }),
    );
    await controller.retry();
    expect(
      vi
        .mocked(port.request)
        .mock.calls.filter(([wire]) => wire.path === '/attendance')
        .at(-1)![0],
    ).toBe(attendance);
    expect(controller.snapshot().waitingOperation).toBe('purchase');
    vi.mocked(port.request).mockResolvedValueOnce({ kind: 'transport' });
    await controller.retry();
    expect(vi.mocked(port.request).mock.calls.at(-1)![0]).toBe(purchase);
    expect(controller.snapshot().mutation).toBe('retry');
  });
  it('locks Save and purchase after unsupported catalog until a supported authoritative refresh', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    const preview = controller.snapshot().draft;
    vi.mocked(port.request).mockResolvedValueOnce(
      response({ code: 'CATALOG_VERSION_UNSUPPORTED', retryable: false }, 409),
    );
    await controller.save(true);
    expect(controller.snapshot().invalidResponse).toBe(true);
    expect(controller.snapshot().message).toContain('업데이트');
    expect(controller.snapshot().draft).toBe(preview);
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    await controller.save(true);
    await controller.purchase('theme.sunny-forest');
    expect(controller.canPurchase()).toBe(false);
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
    ).toHaveLength(1);
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.path === '/purchases'),
    ).toHaveLength(0);
    vi.mocked(port.request)
      .mockResolvedValueOnce({ kind: 'transport' })
      .mockResolvedValueOnce({ kind: 'transport' });
    await controller.refresh();
    expect(controller.snapshot().invalidResponse).toBe(true);
    expect(controller.snapshot().message).toContain('업데이트');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    await controller.save(true);
    expect(controller.snapshot().draft).toBe(preview);
    expect(
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.method === 'PUT'),
    ).toHaveLength(1);
    await controller.refresh();
    expect(controller.snapshot().invalidResponse).toBe(false);
    expect(controller.canPurchase()).toBe(true);
  });
  it.each(['BACKLOG', 'BALANCE_LIMIT'] as const)(
    'bounds %s reads and admits only balance-cap purchases',
    async (reason) => {
      const value = { ...home(), syncPending: true, syncPendingReason: reason };
      const { controller, port } = setup(value);
      await controller.activate(true);
      expect(vi.mocked(port.request).mock.calls.filter(([wire]) => wire.path === '')).toHaveLength(
        reason === 'BACKLOG' ? 4 : 1,
      );
      expect(controller.canPurchase()).toBe(reason === 'BALANCE_LIMIT');
      expect(vi.mocked(port.request).mock.calls.some(([wire]) => wire.path === '/attendance')).toBe(
        false,
      );
    },
  );
  it('confirms inventory separately from failed GET, preserves the old wallet and equips only on explicit action', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    controller.open('shop');
    vi.mocked(port.request).mockImplementationOnce(async (wire) =>
      response({
        requestId: JSON.parse(wire.body!).requestId,
        outcome: 'PURCHASED',
        chargedAmount: 100,
        home: {
          ...legacyHome(home()),
          wallet: { balance: 0 },
          ownedItemIds: [...MY_HOME_STARTER_ITEM_IDS, 'theme.starry-forest', 'theme.sunny-forest'],
        },
      }),
    );
    vi.mocked(port.request).mockResolvedValue({ kind: 'transport' });
    await controller.purchase('theme.sunny-forest');
    expect(controller.snapshot().confirmedItem).toBe('theme.sunny-forest');
    expect(controller.snapshot().refreshFailed).toBe(true);
    expect(controller.snapshot().home?.wallet.balance).toBe(100);
    expect(controller.snapshot().draft?.home.slots.greenery).toBeNull();
    controller.equipConfirmed();
    expect(controller.snapshot().draft?.home.themeId).toBe('theme.sunny-forest');
    expect(controller.snapshot().draft?.home.slots.lighting).toBeNull();
    expect(controller.snapshot().home?.customization.selection.home.slots.greenery).toBeNull();
  });
  it('keeps all-owned balance-cap screens usable and takes authoritative current state instead of old replay snapshots', async () => {
    const value = {
      ...home(),
      syncPending: true,
      syncPendingReason: 'BALANCE_LIMIT' as const,
      ownedItemIds: MY_HOME_OFFERS.map((offer) => offer.itemId),
    };
    const { controller, current, port } = setup(value);
    await controller.activate(true);
    controller.open('room');
    expect(controller.snapshot().draft).not.toBeNull();
    controller.discard();
    controller.open('quests');
    await flush();
    expect(controller.snapshot().counts).toEqual({ saved: 12, visited: 4 });
    expect(vi.mocked(port.request).mock.calls.filter(([wire]) => wire.path === '')).toHaveLength(1);
    current.value = home();
    await controller.refresh();
    controller.open('room');
    controller.select({ type: 'select', itemId: 'theme.starry-forest' });
    const selected = controller.snapshot().draft!;
    current.value = {
      ...home(),
      customization: { revision: 8, selection: createDefaultMyHomeSelection() },
      wallet: { balance: 150 },
    };
    vi.mocked(port.request).mockImplementationOnce(async (wire) =>
      response({
        requestId: JSON.parse(wire.body!).requestId,
        outcome: 'SAVED',
        customization: { revision: 1, selection: selected },
      }),
    );
    await controller.save(true);
    expect(controller.snapshot().home?.customization.revision).toBe(8);
    expect(controller.snapshot().home?.wallet.balance).toBe(150);
  });
});

describe('owner-private visit activity lifecycle', () => {
  const recent = (totalVisitCount: number) =>
    ({
      kind: 'success',
      value: { schemaVersion: 'pinpop-saved-place-recent-visits.v1', totalVisitCount, visits: [] },
    }) as const;
  it('deduplicates a pending refresh, then supersedes it after a successful new visit', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    let finish!: (value: ReturnType<typeof recent>) => void;
    let firstSignal!: AbortSignal;
    port.readRecentVisits = vi.fn<MyHomePort['readRecentVisits']>((signal) => {
      firstSignal = signal;
      return new Promise((resolve) => {
        finish = resolve;
      });
    });
    const first = controller.refreshActivity();
    expect(controller.refreshActivity()).toBe(first);
    expect(port.readRecentVisits).toHaveBeenCalledOnce();
    port.readRecentVisits = vi.fn(async () => recent(11));
    await controller.refreshActivity(true);
    expect(firstSignal.aborted).toBe(true);
    finish(recent(10));
    await first;
    expect(controller.snapshot().recentVisits?.totalVisitCount).toBe(11);
    expect(controller.snapshot().recentVisitsPhase).toBe('ready');
    expect(port.readRecentVisits).toHaveBeenCalledOnce();
  });
  it.each(['background', 'owner', 'dispose'] as const)(
    'rejects late visit data after %s',
    async (mode) => {
      const { controller, port, changeOwner } = setup();
      await controller.activate(true);
      let finish!: (value: ReturnType<typeof recent>) => void;
      port.readRecentVisits = () =>
        new Promise((resolve) => {
          finish = resolve;
        });
      const task = controller.refreshActivity(true);
      if (mode === 'background') await controller.activate(false);
      else if (mode === 'owner') changeOwner();
      else controller.dispose();
      finish(recent(999));
      await task;
      expect(controller.snapshot().recentVisits?.totalVisitCount).toBe(
        mode === 'dispose' ? undefined : 0,
      );
    },
  );
  it('keeps independent counts/home data and does not poll after unavailable or failed visits', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    const home = controller.snapshot().home;
    port.readRecentVisits = vi.fn<MyHomePort['readRecentVisits']>(async () => ({
      kind: 'unavailable',
    }));
    await controller.refreshActivity(true);
    expect(controller.snapshot()).toMatchObject({
      home,
      countsPhase: 'ready',
      recentVisitsPhase: 'unavailable',
      counts: { saved: 12, visited: 4 },
    });
    await flush();
    expect(port.readRecentVisits).toHaveBeenCalledOnce();
    port.readRecentVisits = vi.fn(async () => {
      throw new Error('offline');
    });
    port.readCounts = vi.fn(async () => null);
    await controller.refreshActivity(true);
    expect(controller.snapshot()).toMatchObject({
      home,
      countsPhase: 'error',
      recentVisitsPhase: 'error',
    });
    expect(port.readRecentVisits).toHaveBeenCalledOnce();
    port.readRecentVisits = vi.fn(async () => recent(21));
    await controller.activate(false);
    await controller.activate(true);
    expect(controller.snapshot().recentVisits?.totalVisitCount).toBe(21);
    expect(port.readRecentVisits).toHaveBeenCalledOnce();
  });
});

describe('bounded attendance and unsupported offers', () => {
  it('reads on every foreground but checks attendance once per completed KST server day', async () => {
    const { controller, port, current } = setup({ ...home(), serverTime: '2026-10-03T14:59:59Z' });
    await controller.activate(true);
    const attendanceCalls = () =>
      vi.mocked(port.request).mock.calls.filter(([wire]) => wire.path === '/attendance');
    expect(attendanceCalls()).toHaveLength(1);
    await controller.activate(false);
    await controller.activate(true);
    expect(attendanceCalls()).toHaveLength(1);
    current.value = { ...current.value, serverTime: '2026-10-03T15:00:00Z', quests: currentQuests('2026-10-03T15:00:00Z') };
    await controller.activate(false);
    await controller.activate(true);
    expect(attendanceCalls()).toHaveLength(2);
    await controller.activate(false);
    await controller.activate(true);
    expect(attendanceCalls()).toHaveLength(2);
    expect(port.readCounts).toHaveBeenCalledTimes(4);
  });
  it('retains an unknown attendance identity across a server-day change before a fresh check-in', async () => {
    const { controller, port, current } = setup({ ...home(), serverTime: '2026-10-03T14:59:59Z' });
    const original = vi.mocked(port.request).getMockImplementation()!;
    const oldHome = current.value;
    vi.mocked(port.request).mockImplementation(async (wire, signal) =>
      wire.path === '/attendance' ? { kind: 'transport' } : original(wire, signal),
    );
    await controller.activate(true);
    const frozen = vi
      .mocked(port.request)
      .mock.calls.find(([wire]) => wire.path === '/attendance')![0];
    current.value = { ...current.value, serverTime: '2026-10-03T15:00:00Z', quests: currentQuests('2026-10-03T15:00:00Z') };
    await controller.activate(false);
    await controller.activate(true);
    expect(port.newId).toHaveBeenCalledTimes(1);
    vi.mocked(port.request).mockImplementation(async (wire, signal) =>
      wire.path === '/attendance'
        ? response({
            requestId: JSON.parse(wire.body!).requestId,
            outcome: 'ALREADY_GRANTED',
            amount: 0,
            home: legacyHome(oldHome),
          })
        : original(wire, signal),
    );
    await controller.retry();
    expect(
      vi
        .mocked(port.request)
        .mock.calls.filter(([wire]) => wire.path === '/attendance')
        .at(-1)![0],
    ).toBe(frozen);
    expect(port.newId).toHaveBeenCalledTimes(1);
    vi.mocked(port.request).mockImplementation(original);
    await controller.activate(false);
    await controller.activate(true);
    expect(port.newId).toHaveBeenCalledTimes(2);
  });
  it('locks unsupported changed prices instead of repeatedly minting purchase IDs', async () => {
    const { controller, port } = setup();
    await controller.activate(true);
    const offer = MY_HOME_OFFERS.find((item) => item.itemId === 'theme.sunny-forest')!;
    vi.mocked(port.request).mockResolvedValueOnce(
      response(
        {
          code: 'OFFER_CHANGED',
          retryable: false,
          currentOffer: { ...offer, price: offer.price + 1 },
        },
        409,
      ),
    );
    await controller.purchase('theme.sunny-forest');
    expect(controller.snapshot().invalidResponse).toBe(true);
    expect(controller.canPurchase()).toBe(false);
    const count = vi.mocked(port.newId).mock.calls.length;
    await controller.purchase('theme.sunny-forest');
    expect(port.newId).toHaveBeenCalledTimes(count);
  });
});

it('settles a new daily claim with legacy embedded home even when the follow-up GET fails', async () => {
  const value = home();
  const quest = { ...value.quests.find((q) => q.questId === 'daily.save')!, progress: 1, status: 'CLAIMABLE' as const };
  const { controller, port } = setup({ ...value, quests: value.quests.map((q) => q.questId === quest.questId ? quest : q) });
  await controller.activate(true);
  const before = controller.snapshot().home;
  vi.mocked(port.request).mockImplementation(async (wire) => wire.method === 'GET' ? { kind: 'transport' } : response({
    requestId: JSON.parse(wire.body!).requestId, outcome: 'CLAIMED', amount: 30, home: legacyHome({ ...value, wallet: { balance: 130 } }),
  }));
  await controller.claim(quest);
  expect(controller.snapshot()).toMatchObject({ mutation: 'idle', refreshFailed: true, invalidResponse: false });
  expect(controller.snapshot().home).toBe(before);
  expect(vi.mocked(port.request).mock.calls.filter(([wire]) => wire.path === '/quest-claims')).toHaveLength(1);
});
