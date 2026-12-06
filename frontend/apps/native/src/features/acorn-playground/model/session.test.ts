import { describe, expect, it } from 'vitest';
import { BUILDING_SHEET_COPY } from './copy';
import { PlaygroundSession } from './session';
import { TEN_PENDING_START_KEY, TEN_SLOT_KEY, TenPendingStartStore, TenSlotStore } from './ten-slot';
import { fakePort, flush, json, memoryStorage, PLAY, stateBody, unavailable } from './playground-test-support';

function setup(script: Parameters<typeof fakePort>[0] = {}, options: { myHomeEnabled?: boolean; slot?: Record<string, string>; now?: number } = {}) {
  const fake = fakePort(script);
  const storage = memoryStorage(options.slot);
  let economy = 0;
  const session = new PlaygroundSession(fake.port, 1, {
    myHomeEnabled: options.myHomeEnabled ?? true,
    onEconomyChanged: () => (economy += 1),
    slots: new TenSlotStore(async () => storage),
    pendingStarts: new TenPendingStartStore(async () => storage),
    now: () => options.now ?? Date.parse('2026-11-17T01:05:00Z'),
  });
  return { session, fake, storage, economy: () => economy };
}

describe('PlaygroundSession village entry', () => {
  it('opens the playground and ranking (weekly league) sheets only, without any API call', () => {
    const { session, fake } = setup();
    for (const index of [0, 1, 4, 5]) session.buildingPress(index);
    expect(session.snapshot().sheet).toBeNull();
    session.buildingPress(3);
    expect(session.snapshot()).toMatchObject({ sheet: 'playground', sheetSeen: true, pages: [] });
    // Other targets are ignored while a sheet is open.
    session.buildingPress(2);
    expect(session.snapshot().sheet).toBe('playground');
    session.closeSheet();
    session.buildingPress(2);
    expect(session.snapshot().sheet).toBe('league');
    expect(BUILDING_SHEET_COPY.league).toEqual({
      buildingLabel: '랭킹',
      title: '주간 리그',
      description: '이번 주 도토리 랭킹과 내 티어를 확인해요.',
      ctaLabel: '리그 보기',
    });
    expect(fake.requests).toHaveLength(0);
  });

  it('only glows while the My Home client flag is off', () => {
    const { session } = setup({}, { myHomeEnabled: false });
    session.buildingPress(3);
    session.buildingPress(2);
    expect(session.snapshot().sheet).toBeNull();
  });

  it('routes the CTAs to the hub or the rankings league tab and loads state once', async () => {
    const { session, fake } = setup({ '/playground': [json(200, stateBody()), json(200, stateBody())] });
    session.buildingPress(2);
    session.openFromSheet();
    expect(session.snapshot()).toMatchObject({ sheet: null, pages: ['rankings'], rankingTab: 'LEAGUE', phase: 'loading' });
    await flush();
    expect(session.snapshot().phase).toBe('ready');
    session.leave();
    session.buildingPress(3);
    session.openFromSheet();
    expect(session.snapshot().pages).toEqual(['hub']);
    await flush();
    expect(fake.requests.map((r) => `${r.method} ${r.path}`)).toEqual(['GET /playground', 'GET /playground']);
  });

  it('shows "놀이터 준비 중" after a 503 and keeps both buildings glow-only for the epoch', async () => {
    const { session, fake } = setup({ '/playground': [unavailable()] });
    session.buildingPress(3);
    session.openFromSheet();
    await flush();
    expect(session.snapshot()).toMatchObject({ phase: 'unavailable', glowOnly: true });
    session.leave();
    session.buildingPress(3);
    session.buildingPress(2);
    expect(session.snapshot().sheet).toBeNull();
    // A 503 is not retried as a read.
    expect(fake.requests).toHaveLength(1);
  });

  it('treats a 503 auth problem (My Home unavailable) the same way', async () => {
    const problem = { type: 'https://pinpop.example/problems/auth', title: 'x', status: 503, code: 'AUTH_SERVICE_UNAVAILABLE', retryable: true };
    const { session } = setup({ '/playground': [json(503, problem), json(503, problem)] });
    session.buildingPress(3);
    session.openFromSheet();
    await flush();
    expect(session.snapshot().glowOnly).toBe(true);
  });

  it('pops pages and returns to the village from the last one', async () => {
    const { session } = setup({ '/playground': [json(200, stateBody()), json(200, stateBody())] });
    session.buildingPress(3);
    session.openFromSheet();
    await flush();
    session.open('ten');
    session.open('ten');
    expect(session.snapshot().pages).toEqual(['hub', 'ten']);
    session.back();
    expect(session.snapshot().pages).toEqual(['hub']);
    session.back();
    expect(session.snapshot().pages).toEqual([]);
  });
});

describe('PlaygroundSession celebration', () => {
  const celebration = {
    weekKey: '2026-11-09', previousTier: 'SPROUT', newTier: 'LEAF', outcome: 'PROMOTED', rank: 2, reward: 30, creditStatus: 'PAID',
  };
  it('shows the weekly result once on hub entry and acknowledges it', async () => {
    const body = stateBody({ league: { ...stateBody().league, celebration } });
    const { session, fake } = setup({
      '/playground/league': [{ kind: 'response', status: 204, bytes: new Uint8Array() }],
      '/playground': [json(200, body), json(200, body)],
    });
    session.buildingPress(3);
    session.openFromSheet();
    await flush();
    expect(session.snapshot().pages).toEqual(['hub', 'celebration']);
    await session.acknowledgeCelebration();
    expect(session.snapshot().pages).toEqual(['hub']);
    await session.refresh(false);
    expect(session.snapshot().pages).toEqual(['hub']);
    expect(fake.requests.map((r) => r.path)).toContain('/playground/league/celebrations/2026-11-09/ack');
  });
  it('shows it again on the next entry when the ack was not confirmed', async () => {
    const body = stateBody({ league: { ...stateBody().league, celebration } });
    const { session } = setup({
      '/playground/league': [json(500, { code: 'INTERNAL', retryable: true })],
      '/playground': [json(200, body), json(200, body)],
    });
    session.buildingPress(3);
    session.openFromSheet();
    await flush();
    await session.acknowledgeCelebration();
    expect(session.snapshot().pages).toEqual(['hub']);
    await session.refresh(true);
    expect(session.snapshot().pages).toEqual(['hub', 'celebration']);
  });
  it('also shows it when the playground is entered from the ranking building (R15 next entry)', async () => {
    const body = stateBody({ league: { ...stateBody().league, celebration } });
    const { session } = setup({ '/playground': [json(200, body)] });
    session.buildingPress(2);
    session.openFromSheet();
    await flush();
    expect(session.snapshot().pages).toEqual(['rankings', 'celebration']);
  });
});

describe('PlaygroundSession Acorn Ten recovery (R9)', () => {
  const active = { playId: PLAY, startedAt: '2026-11-17T01:00:00Z', endsAt: '2026-11-17T01:02:00Z', finishDeadline: '2026-11-17T01:12:00Z' };
  const slot = (playId = PLAY) =>
    JSON.stringify({ playId, finishRequestId: '44444444-4444-4444-8444-444444444444', startedAt: active.startedAt, finishDeadline: active.finishDeadline, moves: [[0, 0, 0, 1, 0, 500]] });
  const finished = { playId: PLAY, score: 2, boardsCleared: 0, truncatedAt: null, reward: 0, rewardBlocked: null, dailyBest: 42, balance: 120, earnedToday: 4 };

  it('resubmits the stored slot with the same requestId and moves', async () => {
    const { session, fake, storage, economy } = setup(
      { '/playground/acorn-ten': [json(200, finished)], '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } })), json(200, stateBody())] },
      { slot: { [TEN_SLOT_KEY]: slot() } },
    );
    await session.refresh(true);
    await flush();
    await flush();
    const finish = fake.requests.find((r) => r.path.endsWith('/finish'))!;
    expect(finish.path).toBe(`/playground/acorn-ten/plays/${PLAY}/finish`);
    expect(JSON.parse(finish.body!)).toEqual({ requestId: '44444444-4444-4444-8444-444444444444', moves: [[0, 0, 0, 1, 0, 500]] });
    expect(storage.data[TEN_SLOT_KEY]).toBeUndefined();
    expect(economy()).toBe(1);
  });

  it('leaves the active play alone when the slot cannot be read (not a confirmed absence)', async () => {
    const { session, fake, storage } = setup(
      { '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } }))] },
      { slot: { [TEN_SLOT_KEY]: slot() } },
    );
    storage.getItem = () => Promise.reject(new Error('storage unavailable'));
    await session.refresh(true);
    await flush();
    await flush();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(false);
    expect(storage.data[TEN_SLOT_KEY]).toBe(slot());
  });

  it('closes an active play without a slot using no moves', async () => {
    const { session, fake } = setup({
      '/playground/acorn-ten': [json(200, finished)],
      '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } })), json(200, stateBody())],
    });
    await session.refresh(true);
    await flush();
    await flush();
    const finish = fake.requests.find((r) => r.path.endsWith('/finish'))!;
    expect(JSON.parse(finish.body!).moves).toEqual([]);
  });

  it('drops a slot for another or finished play and on 404', async () => {
    const { session, storage, fake } = setup({ '/playground': [json(200, stateBody())] }, { slot: { [TEN_SLOT_KEY]: slot() } });
    await session.refresh(true);
    await flush();
    expect(storage.data[TEN_SLOT_KEY]).toBeUndefined();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(false);
    const other = setup(
      {
        '/playground/acorn-ten': [json(404, { code: 'PLAY_NOT_FOUND', retryable: false })],
        '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } })), json(200, stateBody())],
      },
      { slot: { [TEN_SLOT_KEY]: slot() } },
    );
    await other.session.refresh(true);
    await flush();
    await flush();
    expect(other.storage.data[TEN_SLOT_KEY]).toBeUndefined();
  });

  it('never finishes the play the Ten page owns', async () => {
    const { session, fake } = setup(
      { '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } }))] },
      { slot: { [TEN_SLOT_KEY]: slot() } },
    );
    session.setTenLive(true);
    await session.refresh(true);
    await flush();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(false);
  });

  it('clears the slot on owner reset and ignores late replies', async () => {
    const { session, storage, fake } = setup({ '/playground': [json(200, stateBody())] }, { slot: { [TEN_SLOT_KEY]: slot('55555555-5555-4555-8555-555555555555') } });
    fake.changeOwner();
    expect(await session.refresh(true)).toBeNull();
    await session.reset();
    expect(storage.data[TEN_SLOT_KEY]).toBeUndefined();
    expect(session.isDisposed).toBe(true);
  });

  it('resubmits a stored slot at launch with the same requestId and no state GET', async () => {
    const { session, fake, storage, economy } = setup(
      { '/playground/acorn-ten': [json(200, finished)] },
      { slot: { [TEN_SLOT_KEY]: slot() } },
    );
    await session.resumeStoredPlay();
    await flush();
    expect(fake.requests.map((r) => r.path)).toEqual([`/playground/acorn-ten/plays/${PLAY}/finish`]);
    expect(JSON.parse(fake.requests[0]!.body!)).toEqual({ requestId: '44444444-4444-4444-8444-444444444444', moves: [[0, 0, 0, 1, 0, 500]] });
    expect(storage.data[TEN_SLOT_KEY]).toBeUndefined();
    expect(economy()).toBe(1);
  });

  it('keeps the slot at launch when the outcome is unknown and resubmits it on the next call', async () => {
    const { session, fake, storage } = setup(
      { '/playground/acorn-ten': [{ kind: 'transport' }, json(200, finished)] },
      { slot: { [TEN_SLOT_KEY]: slot() } },
    );
    await session.resumeStoredPlay();
    expect(storage.data[TEN_SLOT_KEY]).toBe(slot());
    await session.resumeStoredPlay();
    const bodies = fake.requests.map((r) => JSON.parse(r.body!).requestId);
    expect(bodies).toEqual(['44444444-4444-4444-8444-444444444444', '44444444-4444-4444-8444-444444444444']);
    expect(storage.data[TEN_SLOT_KEY]).toBeUndefined();
  });

  it('makes no playground request at launch without a slot, and drops an expired slot without one', async () => {
    const empty = setup({});
    await empty.session.resumeStoredPlay();
    expect(empty.fake.requests).toEqual([]);
    const expired = setup({}, { slot: { [TEN_SLOT_KEY]: slot() }, now: Date.parse('2026-11-17T01:13:00Z') });
    await expired.session.resumeStoredPlay();
    expect(expired.fake.requests).toEqual([]);
    expect(expired.storage.data[TEN_SLOT_KEY]).toBeUndefined();
  });

  it('does not resubmit at launch while the Ten page owns the play or with the My Home flag off', async () => {
    const live = setup({}, { slot: { [TEN_SLOT_KEY]: slot() } });
    live.session.setTenLive(true);
    await live.session.resumeStoredPlay();
    expect(live.fake.requests).toEqual([]);
    const off = setup({}, { slot: { [TEN_SLOT_KEY]: slot() }, myHomeEnabled: false });
    await off.session.resumeStoredPlay();
    expect(off.fake.requests).toEqual([]);
    expect(off.storage.data[TEN_SLOT_KEY]).toBe(slot());
  });

  it('leaves the playground closed after a launch resubmission (no state GET, no page)', async () => {
    const { session, fake } = setup({ '/playground/acorn-ten': [json(404, { code: 'PLAY_NOT_FOUND', retryable: false })] }, { slot: { [TEN_SLOT_KEY]: slot() } });
    await session.resumeStoredPlay();
    await flush();
    expect(fake.requests.filter((r) => r.path === '/playground')).toEqual([]);
    expect(session.snapshot().pages).toEqual([]);
  });
});

describe('PlaygroundSession Acorn Ten start requestIds (R21)', () => {
  const active = { playId: PLAY, startedAt: '2026-11-17T01:00:00Z', endsAt: '2026-11-17T01:02:00Z', finishDeadline: '2026-11-17T01:12:00Z' };

  it('reuses the same start and finish requestIds until the start is settled', async () => {
    const { session } = setup();
    const first = await session.tenStartIds();
    expect(first).not.toBeNull();
    expect(first!.requestId).not.toBe(first!.finishRequestId);
    expect(await session.tenStartIds()).toBe(first);
    session.settleTenStart();
    const next = await session.tenStartIds();
    expect(next!.requestId).not.toBe(first!.requestId);
  });

  it('returns null without sending when no requestId can be generated', async () => {
    const { session, fake } = setup();
    fake.port.newId = () => Promise.reject(new Error('crypto unavailable'));
    expect(await session.tenStartIds()).toBeNull();
    expect(fake.requests).toEqual([]);
  });

  it('never closes an active play while a start with an unknown outcome is pending', async () => {
    const body = stateBody({ ten: { ...stateBody().ten, activePlay: active } });
    const { session, fake } = setup({ '/playground/acorn-ten': [json(200, { playId: PLAY, score: 0, boardsCleared: 0, truncatedAt: null, reward: 0, rewardBlocked: null, dailyBest: 42, balance: 120, earnedToday: 4 })], '/playground': [json(200, body), json(200, body), json(200, stateBody())] });
    await session.tenStartIds();
    await session.refresh(true);
    await flush();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(false);
    session.settleTenStart();
    await session.refresh(false);
    await flush();
    await flush();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(true);
  });

  it('stores the pending start before sending so a relaunch replays the same pair', async () => {
    const { session, storage } = setup();
    const ids = await session.tenStartIds();
    expect(JSON.parse(storage.data[TEN_PENDING_START_KEY]!)).toMatchObject(ids!);
    const relaunched = setup({}, { slot: { [TEN_PENDING_START_KEY]: storage.data[TEN_PENDING_START_KEY]! } });
    expect(await relaunched.session.tenStartIds()).toEqual(ids);
    expect(relaunched.fake.requests).toEqual([]);
    relaunched.session.settleTenStart();
    await flush();
    expect(relaunched.storage.data[TEN_PENDING_START_KEY]).toBeUndefined();
  });

  it('after a relaunch, never closes the active play a stored pending start may own, and offers its replay', async () => {
    const pending = JSON.stringify({ requestId: '66666666-6666-4666-8666-666666666666', finishRequestId: '77777777-7777-4777-8777-777777777777', createdAt: Date.parse('2026-11-17T01:00:00Z') });
    const { session, fake } = setup(
      { '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } }))] },
      { slot: { [TEN_PENDING_START_KEY]: pending } },
    );
    expect(session.hasPendingTenStart).toBe(false);
    await session.resumeStoredPlay();
    expect(session.hasPendingTenStart).toBe(true);
    await session.refresh(true);
    await flush();
    await flush();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(false);
  });

  it('drops a stored pending start older than the play window and closes the orphaned play', async () => {
    const stale = JSON.stringify({ requestId: '66666666-6666-4666-8666-666666666666', finishRequestId: '77777777-7777-4777-8777-777777777777', createdAt: Date.parse('2026-11-17T00:40:00Z') });
    const { session, fake, storage } = setup(
      { '/playground/acorn-ten': [json(200, { playId: PLAY, score: 0, boardsCleared: 0, truncatedAt: null, reward: 0, rewardBlocked: null, dailyBest: 42, balance: 120, earnedToday: 4 })], '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } })), json(200, stateBody())] },
      { slot: { [TEN_PENDING_START_KEY]: stale } },
    );
    await session.refresh(true);
    await flush();
    await flush();
    expect(storage.data[TEN_PENDING_START_KEY]).toBeUndefined();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(true);
  });

  it('settles a pending marker left with its slot (kill before the marker removal) during launch recovery', async () => {
    const finishRequestId = '44444444-4444-4444-8444-444444444444';
    const pending = JSON.stringify({ requestId: '66666666-6666-4666-8666-666666666666', finishRequestId, createdAt: Date.parse('2026-11-17T01:00:00Z') });
    const slotText = JSON.stringify({ playId: PLAY, finishRequestId, startedAt: active.startedAt, finishDeadline: active.finishDeadline, moves: [] });
    const { session, storage } = setup(
      { '/playground/acorn-ten': [json(200, { playId: PLAY, score: 0, boardsCleared: 0, truncatedAt: null, reward: 0, rewardBlocked: null, dailyBest: 42, balance: 120, earnedToday: 4 })] },
      { slot: { [TEN_SLOT_KEY]: slotText, [TEN_PENDING_START_KEY]: pending } },
    );
    await session.resumeStoredPlay();
    expect(storage.data[TEN_SLOT_KEY]).toBeUndefined();
    expect(storage.data[TEN_PENDING_START_KEY]).toBeUndefined();
    expect(session.hasPendingTenStart).toBe(false);
    const next = await session.tenStartIds();
    expect(next!.requestId).not.toBe('66666666-6666-4666-8666-666666666666');
  });

  it('keeps an unrelated pending marker when recovering another slot', async () => {
    const pending = JSON.stringify({ requestId: '66666666-6666-4666-8666-666666666666', finishRequestId: '77777777-7777-4777-8777-777777777777', createdAt: Date.parse('2026-11-17T01:00:00Z') });
    const slotText = JSON.stringify({ playId: PLAY, finishRequestId: '44444444-4444-4444-8444-444444444444', startedAt: active.startedAt, finishDeadline: active.finishDeadline, moves: [] });
    const { session, storage } = setup(
      { '/playground/acorn-ten': [json(200, { playId: PLAY, score: 0, boardsCleared: 0, truncatedAt: null, reward: 0, rewardBlocked: null, dailyBest: 42, balance: 120, earnedToday: 4 })] },
      { slot: { [TEN_SLOT_KEY]: slotText, [TEN_PENDING_START_KEY]: pending } },
    );
    await session.resumeStoredPlay();
    expect(storage.data[TEN_PENDING_START_KEY]).toBe(pending);
  });

  it('does not send a start when the pending marker cannot be stored', async () => {
    const { session, storage } = setup();
    storage.setItem = () => Promise.reject(new Error('storage full'));
    expect(await session.tenStartIds()).toBeNull();
    expect(session.hasPendingTenStart).toBe(false);
  });

  it('never mints new start ids while the pending-start store is unreadable, and keeps the retry open', async () => {
    const { session, storage } = setup();
    const getItem = storage.getItem;
    let broken = true;
    storage.getItem = (key) => (broken && key === TEN_PENDING_START_KEY ? Promise.reject(new Error('storage unavailable')) : getItem(key));
    expect(await session.tenStartIds()).toBeNull();
    expect(session.hasPendingTenStart).toBe(true);
    expect(storage.data[TEN_PENDING_START_KEY]).toBeUndefined();
    broken = false;
    const ids = await session.tenStartIds();
    expect(ids).not.toBeNull();
    expect(JSON.parse(storage.data[TEN_PENDING_START_KEY]!)).toMatchObject(ids!);
  });

  it('treats an unreadable pending-start store as possibly pending', async () => {
    const { session, fake, storage } = setup({ '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } }))] });
    const getItem = storage.getItem;
    storage.getItem = (key) => (key === TEN_PENDING_START_KEY ? Promise.reject(new Error('storage unavailable')) : getItem(key));
    await session.refresh(true);
    await flush();
    await flush();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(false);
  });

  it('does not close an active play when the finish requestId cannot be generated', async () => {
    const { session, fake } = setup({ '/playground': [json(200, stateBody({ ten: { ...stateBody().ten, activePlay: active } }))] });
    fake.port.newId = () => Promise.reject(new Error('crypto unavailable'));
    await session.refresh(true);
    await flush();
    await flush();
    expect(fake.requests.some((r) => r.path.endsWith('/finish'))).toBe(false);
  });
});
