import {NaverDirectVisibility} from '../auth/naver-direct-visibility';
import { describe, expect, it, vi } from 'vitest';
import type {
  SavedPlaceLibraryItem,
  SavedPlaceLibraryResponse,
} from '@pinpop/shared/saved-place-library-ux';

import {
  NativeArchiveListController,
  applyNativeArchiveSearch,
  selectOrphanedNativeArchiveMutations,
  type NativeArchiveListRuntimePort,
  type NativeArchiveQueryState,
} from './archive-controller';

const EMPTY: SavedPlaceLibraryResponse = {
  schemaVersion: 'pinpop-saved-place-library.v1',
  query: {
    category: 'ALL',
    favoriteOnly: false,
    execution: 'ALL',
    sort: 'RECENT',
    timeZone: 'Asia/Seoul',
    weekStart: '2026-09-07',
    weekEndExclusive: '2026-09-14',
  },
  library: { activeTotal: 0 },
  counts: { total: 0, pending: 0, thisWeek: 0, visited: 0 },
  items: [],
  page: { limit: 20, nextCursor: null },
};

const CARD: SavedPlaceLibraryItem = {
  cardId: '19500000-0000-4000-8000-000000000001',
  displayName: '성수 테스트 카페',
  region: { status: 'AVAILABLE', code: 'SEOUL', label: '서울', reason: null },
  address: { displayLabel: '서울 성동구 성수동', road: '서울 성동구 성수동', lot: null },
  category: { displayLabel: '카페', name: '카페', groupCode: 'CE7', groupName: '카페' },
  lastSavedAt: '2026-09-13T00:00:00Z',
  thumbnail: null,
  libraryCategory: 'CAFE',
  displayCategoryLabel: '카페',
  displayKeywords: ['디저트'],
  executionStatus: 'PENDING',
  visitCount: 0,
  lastVisitedAt: null,
  nextPlannedForDate: null,
  favorite: false,
  keywordCount: 1,
  hasAdditionalKeywords: false,
  revision: 3,
};

const PAGE: SavedPlaceLibraryResponse = {
  ...EMPTY,
  library: { activeTotal: 1 },
  counts: { total: 1, pending: 1, thisWeek: 0, visited: 0 },
  items: [CARD],
  page: { limit: 20, nextCursor: 'opaque-next' },
};

const flush = () => new Promise<void>((resolve) => setTimeout(resolve, 0));

function port(overrides: Partial<NativeArchiveListRuntimePort> = {}): NativeArchiveListRuntimePort {
  return {
    list: vi.fn(async () => ({ kind: 'success', value: EMPTY }) as const),
    keywords: vi.fn(async () => ({ kind: 'transport', outcomeUnknown: false }) as const),
    favorite: vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const),
    remove: vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const),
    recoverAuth: vi.fn(async () => false),
    confirmSession: vi.fn(async () => false),
    requestAuthHandoff: vi.fn(async () => undefined),
    now: vi.fn(() => 0),
    createIdempotencyKey: vi.fn(async () => '19500000-0000-4000-8000-000000000002'),
    ...overrides,
  };
}

describe('NativeArchiveListController v2', () => {
  it('confirms a favorite without refetching or losing appended cards, scroll, images and the next cursor', async () => {
    const secondCard = { ...CARD, cardId: '19500000-0000-4000-8000-000000000003' };
    const runtime = port({
      list: vi.fn().mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'success', value: { ...PAGE, items: [secondCard], page: { limit: 20, nextCursor: 'third-page' } } }),
      favorite: vi.fn(async (_id, revision, favorite) => ({ kind: 'success', value: {
        schemaVersion: 'pinpop-saved-place-library-favorite.v1', cardId: CARD.cardId, favorite, revision: revision + 1,
      } }) as const),
    });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true); await flush(); await controller.append();
    controller.setScrollOffset(640);
    controller.openSheet({ kind: 'more', cardId: secondCard.cardId });
    const before = controller.snapshot();
    const phases: string[] = [];
    controller.subscribe(() => phases.push(controller.snapshot().phase));
    const pending = controller.favorite(CARD);
    expect(controller.snapshot().optimisticFavorites?.[CARD.cardId]).toBe(true);
    await pending;
    expect(runtime.list).toHaveBeenCalledTimes(2);
    expect(phases).not.toContain('loading');
    expect(controller.snapshot()).toMatchObject({ phase: 'loaded', imageGeneration: before.imageGeneration,
      scrollOffset: 640, sheet: before.sheet, response: { page: { nextCursor: 'third-page' } },
      items: [{ cardId: CARD.cardId, favorite: true, revision: 4 }, secondCard], optimisticFavorites: {} });
    await controller.favorite(controller.snapshot().items[0]!);
    expect(runtime.favorite).toHaveBeenLastCalledWith(CARD.cardId, 4, false, expect.any(String), false, expect.any(AbortSignal));
    expect(runtime.list).toHaveBeenCalledTimes(2);
    controller.dispose();
  });

  it.each(['PENDING', 'THIS_WEEK', 'VISITED'] as const)('reconciles the favorite filter and %s count locally after unfavoriting', async executionStatus => {
    const item = { ...CARD, favorite: true, executionStatus };
    const countKey = executionStatus === 'VISITED' ? 'visited' : executionStatus === 'THIS_WEEK' ? 'thisWeek' : 'pending';
    const page = { ...PAGE, query: { ...PAGE.query, favoriteOnly: true }, items: [item],
      counts: { total: 1, pending: 0, thisWeek: 0, visited: 0, [countKey]: 1 } };
    const runtime = port({ list: vi.fn(async () => ({ kind: 'success', value: page }) as const),
      favorite: vi.fn(async () => ({ kind: 'success', value: { schemaVersion: 'pinpop-saved-place-library-favorite.v1',
        cardId: CARD.cardId, favorite: false, revision: 4 } }) as const) });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setQuery({ q: null, primary: 'FAVORITE', execution: 'ALL', sort: 'RECENT' });
    controller.setVisible(true); controller.setQuery({ q: null, primary: 'FAVORITE', execution: 'ALL', sort: 'RECENT' });
    await flush(); const reads = vi.mocked(runtime.list).mock.calls.length;
    await controller.favorite(item);
    expect(runtime.list).toHaveBeenCalledTimes(reads);
    expect(controller.snapshot()).toMatchObject({ phase: 'loaded', items: [], response: {
      library: { activeTotal: 1 }, counts: { total: 0, pending: 0, thisWeek: 0, visited: 0 } } });
    controller.dispose();
  });

  it('rechecks an unchanged first page without loading, remounting images or losing appended cards and the open sheet', async () => {
    let finish!: (value: any) => void;
    const secondCard = { ...CARD, cardId: '19500000-0000-4000-8000-000000000003' };
    const nextPage = { ...PAGE, items: [secondCard], page: { limit: 20, nextCursor: 'third-page' } };
    const runtime = port({ list: vi.fn()
      .mockResolvedValueOnce({ kind: 'success', value: PAGE })
      .mockResolvedValueOnce({ kind: 'success', value: nextPage })
      .mockImplementationOnce(() => new Promise(resolve => { finish = resolve; })) });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true); await flush(); await controller.append();
    controller.setScrollOffset(640);
    controller.openSheet({ kind: 'more', cardId: secondCard.cardId });
    const before = controller.snapshot();
    const phases: string[] = [];
    controller.subscribe(() => phases.push(controller.snapshot().phase));
    controller.revalidateShared(); controller.revalidateShared();
    expect(controller.snapshot()).toBe(before);
    expect(runtime.list).toHaveBeenCalledTimes(3);
    finish({ kind: 'success', value: { ...PAGE, page: { ...PAGE.page, nextCursor: 'renewed-cursor' } } });
    await flush();
    expect(controller.snapshot()).toMatchObject({
      phase: 'loaded', imageGeneration: before.imageGeneration, scrollOffset: 640,
      sheet: before.sheet, append: 'idle', response: nextPage,
    });
    expect(controller.snapshot().items).toBe(before.items);
    expect(phases).not.toContain('loading');
    controller.dispose();
  });

  it.each([PAGE, EMPTY].flatMap(initialPage => ['transport','problem'].map(failure => ({ initialPage, failure }))))('keeps loaded content during a failed background read, then accepts an actual change without a spinner', async ({ initialPage, failure }) => {
    let finish!: (value: any) => void;
    const changed = { ...PAGE, items: [{ ...CARD, displayKeywords: ['새 보강 정보'], keywordCount: 1 }], page: { limit: 20, nextCursor: null } };
    const runtime = port({ list: vi.fn()
      .mockResolvedValueOnce({ kind: 'success', value: initialPage })
      .mockResolvedValueOnce(failure === 'transport' ? { kind: 'transport', outcomeUnknown: false } : { kind: 'problem', problem: { status: 503, code: 'SERVICE_UNAVAILABLE' } })
      .mockImplementationOnce(() => new Promise(resolve => { finish = resolve; })) });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true); await flush(); controller.setScrollOffset(120);
    const before = controller.snapshot();
    controller.revalidateShared(); await flush();
    expect(controller.snapshot()).toBe(before);
    controller.revalidateShared();
    expect(controller.snapshot()).toBe(before);
    finish({ kind: 'success', value: changed }); await flush();
    expect(controller.snapshot()).toMatchObject({
      phase: 'loaded', imageGeneration: before.imageGeneration, items: changed.items,
      scrollOffset: 120, append: 'end',
    });
    controller.dispose();
  });

  it.each(['append', 'refresh', 'query', 'favorite', 'hidden', 'dispose'] as const)(
    'lets %s supersede a background read and rejects its late response', async (action) => {
      let finish!: (value: any) => void;
      const runtime = port({ list: vi.fn()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }))
        .mockResolvedValue({ kind: 'success', value: PAGE }) });
      const controller = new NativeArchiveListController(4, runtime);
      controller.setVisible(true); await flush(); controller.revalidateShared();
      const signal = vi.mocked(runtime.list).mock.calls[1]![2];
      if (action === 'append') await controller.append();
      else if (action === 'refresh') controller.refresh();
      else if (action === 'query') controller.setQuery({ ...controller.snapshot().query, q: '새 검색' });
      else if (action === 'favorite') await controller.favorite(CARD);
      else if (action === 'hidden') controller.setVisible(false);
      else controller.dispose();
      await flush();
      const before = controller.snapshot();
      expect(signal.aborted).toBe(true);
      finish({ kind: 'success', value: EMPTY }); await flush();
      expect(controller.snapshot()).toBe(before);
      controller.dispose();
    },
  );

  it('does not start a background read while hidden, loading, appending or preparing a mutation', async () => {
    let finish!: (value: any) => void;
    let releaseKey!: (value: string) => void;
    const runtime = port({
      list: vi.fn().mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }))
        .mockResolvedValue({ kind: 'success', value: PAGE }),
      createIdempotencyKey: vi.fn(() => new Promise<string>(resolve => { releaseKey = resolve; })),
    });
    const controller = new NativeArchiveListController(4, runtime);
    controller.revalidateShared(); expect(runtime.list).not.toHaveBeenCalled();
    controller.setVisible(true); controller.revalidateShared(); expect(runtime.list).toHaveBeenCalledOnce();
    finish({ kind: 'success', value: PAGE }); await flush();
    const append = controller.append(); controller.revalidateShared(); await append;
    expect(runtime.list).toHaveBeenCalledTimes(2);
    const favorite = controller.favorite(CARD); controller.revalidateShared();
    expect(runtime.list).toHaveBeenCalledTimes(2);
    releaseKey('19500000-0000-4000-8000-000000000002'); await favorite;
    controller.dispose();
  });

  it('still exposes required auth recovery when a background read loses access', async () => {
    const runtime = port({ list: vi.fn()
      .mockResolvedValueOnce({ kind: 'success', value: PAGE })
      .mockResolvedValueOnce({ kind: 'auth', projection: { result: 'auth-required', cleanup: 'none', action: 'login' } }) });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true); await flush();
    controller.revalidateShared(); await flush();
    expect(controller.snapshot().phase).toBe('error');
    expect(controller.snapshot().authRecoveries).toMatchObject([
      { projection: { result: 'auth-required', action: 'login' }, target: { kind: 'initial' } },
    ]);
    controller.revalidateShared();
    expect(runtime.list).toHaveBeenCalledTimes(2);
    controller.dispose();
  });

  it('retries a failed first read on foreground when no user auth action is pending', async () => {
    const runtime = port({ list: vi.fn()
      .mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: false })
      .mockResolvedValueOnce({ kind: 'success', value: PAGE }) });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true); await flush();
    expect(controller.snapshot()).toMatchObject({ phase: 'error', items: [] });
    controller.revalidateShared(); await flush();
    expect(controller.snapshot()).toMatchObject({ phase: 'loaded', items: PAGE.items });
    controller.dispose();
  });

  it('revalidates on entry while retaining the list and rejects an old append after refresh', async () => {
    let finishAppend!: (value: any) => void;
    const updated = { ...PAGE, items: [{ ...CARD, displayKeywords: ['원문', '보강'], keywordCount: 2 }], page: { limit: 20, nextCursor: null } };
    const runtime = port({ list: vi.fn()
      .mockResolvedValueOnce({ kind: 'success', value: PAGE })
      .mockImplementationOnce(() => new Promise(resolve => { finishAppend = resolve; }))
      .mockResolvedValueOnce({ kind: 'success', value: updated })
      .mockResolvedValueOnce({ kind: 'success', value: PAGE }) });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true); await flush(); controller.setScrollOffset(120);
    const append = controller.append(); await flush();
    controller.refresh(); await flush();
    finishAppend({ kind: 'success', value: { ...PAGE, items: [{...CARD, cardId: 'late'}] } });
    await append;
    expect(controller.snapshot().items).toEqual(updated.items);
    controller.setVisible(false); controller.setVisible(true);
    expect(controller.snapshot().items).toEqual(updated.items);
    expect(controller.snapshot().phase).toBe('loading');
    expect(controller.snapshot().scrollOffset).toBe(120);
    await flush();
    expect(controller.snapshot().items).toEqual(PAGE.items);
    expect(runtime.list).toHaveBeenCalledTimes(4);
    expect((runtime.list as any).mock.calls[3][0].cursor).toBeUndefined();
  });
  it('never revives a hidden or disposed owner from a late reentry response', async () => {
    let finish!: (value: any) => void;
    const runtime = port({ list: vi.fn().mockResolvedValueOnce({ kind: 'success', value: PAGE })
      .mockImplementationOnce(() => new Promise(resolve => { finish = resolve; })) });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true); await flush(); controller.setVisible(false); controller.setVisible(true);
    controller.dispose(); finish({ kind: 'success', value: PAGE }); await flush();
    expect(controller.snapshot().items).toEqual([]);
  });

  it('shows an immediate favorite without changing server data, then rolls back and replays an unknown result', async () => {
    let keyReady!: (key: string) => void;
    let finish!: (result: Awaited<ReturnType<NativeArchiveListRuntimePort['favorite']>>) => void;
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      createIdempotencyKey: vi.fn(
        () =>
          new Promise<string>((resolve) => {
            keyReady = resolve;
          }),
      ),
      favorite: vi.fn(
        () =>
          new Promise<Awaited<ReturnType<NativeArchiveListRuntimePort['favorite']>>>((resolve) => {
            finish = resolve;
          }),
      ),
    });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true);
    await flush();
    const pending = controller.favorite(CARD);
    expect(controller.snapshot().optimisticFavorites?.[CARD.cardId]).toBe(true);
    expect(controller.snapshot().items[0]).toEqual(CARD);
    void controller.favorite(CARD);
    expect(runtime.createIdempotencyKey).toHaveBeenCalledTimes(1);
    keyReady('19500000-0000-4000-8000-000000000002');
    await flush();
    expect(controller.snapshot().optimisticFavorites?.[CARD.cardId]).toBe(true);
    finish({ kind: 'transport', outcomeUnknown: true });
    await pending;
    expect(controller.snapshot().optimisticFavorites?.[CARD.cardId]).toBeUndefined();
    expect(controller.snapshot().items[0]?.favorite).toBe(false);
    controller.retryFrozenFavorite(CARD.cardId);
    expect(controller.snapshot().optimisticFavorites?.[CARD.cardId]).toBe(true);
    expect(vi.mocked(runtime.favorite).mock.calls[1]?.slice(0, 4)).toEqual(
      vi.mocked(runtime.favorite).mock.calls[0]?.slice(0, 4),
    );
    controller.setVisible(false);
    expect(controller.snapshot().optimisticFavorites).toEqual({});
    finish({ kind: 'transport', outcomeUnknown: true });
    await flush();
    expect(controller.snapshot().optimisticFavorites).toEqual({});
    controller.dispose();
  });

  it('rolls back the optimistic favorite if preparing the request fails', async () => {
    const runtime = port({
      createIdempotencyKey: vi.fn(async () => {
        throw new Error('unavailable');
      }),
    });
    const controller = new NativeArchiveListController(4, runtime);
    controller.setVisible(true);
    await flush();
    const pending = controller.favorite(CARD);
    expect(controller.snapshot().optimisticFavorites?.[CARD.cardId]).toBe(true);
    await pending;
    expect(controller.snapshot().optimisticFavorites?.[CARD.cardId]).toBeUndefined();
    expect(runtime.favorite).not.toHaveBeenCalled();
    controller.dispose();
  });

  it('applies and cancels search while preserving primary/sort and resetting execution', () => {
    const filtered: NativeArchiveQueryState = {
      q: null,
      primary: 'CAFE',
      execution: 'VISITED',
      sort: 'NAME',
    };
    expect(applyNativeArchiveSearch(filtered, '성수')).toEqual({
      q: '성수',
      primary: 'CAFE',
      execution: 'ALL',
      sort: 'NAME',
    });
    expect(applyNativeArchiveSearch(filtered, null)).toEqual({
      q: null,
      primary: 'CAFE',
      execution: 'ALL',
      sort: 'NAME',
    });
  });

  it('loads only while visible and retains the validated server counts', async () => {
    const runtime = port();
    const controller = new NativeArchiveListController(4, runtime);
    expect(runtime.list).not.toHaveBeenCalled();
    controller.setVisible(true);
    await flush();
    expect(runtime.list).toHaveBeenCalledWith(
      {
        q: null,
        category: 'ALL',
        favoriteOnly: false,
        execution: 'ALL',
        sort: 'RECENT',
        cursor: undefined,
        limit: 20,
      },
      false,
      expect.any(AbortSignal),
    );
    expect(controller.snapshot()).toMatchObject({ phase: 'loaded', response: EMPTY, items: [] });
    controller.setVisible(false);
    controller.invalidate();
    expect(runtime.list).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().invalidated).toBe(true);
  });

  it('restarts an interrupted retained refresh when the archive becomes visible again', async () => {
    let interruptedSignal!: AbortSignal;
    let resolveInterrupted!: (
      value: Awaited<ReturnType<NativeArchiveListRuntimePort['list']>>,
    ) => void;
    const runtime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockImplementationOnce(
          (_query, _afterAuth, signal) =>
            new Promise((resolve) => {
              interruptedSignal = signal;
              resolveInterrupted = resolve;
            }),
        )
        .mockResolvedValueOnce({ kind: 'success', value: PAGE }),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();

    controller.refresh();
    await flush();
    controller.setVisible(false);
    expect(interruptedSignal.aborted).toBe(true);
    expect(controller.snapshot().invalidated).toBe(true);

    controller.setVisible(true);
    await flush();
    expect(runtime.list).toHaveBeenCalledTimes(3);
    expect(controller.snapshot().invalidated).toBe(false);
    resolveInterrupted({ kind: 'success', value: EMPTY });
    await flush();
    expect(controller.snapshot().response).toBe(PAGE);
  });

  it('resets execution for the supplied search query and fences an older response', async () => {
    const completions: Array<
      (value: Awaited<ReturnType<NativeArchiveListRuntimePort['list']>>) => void
    > = [];
    const list: NativeArchiveListRuntimePort['list'] = () =>
      new Promise((resolve) => {
        completions.push(resolve);
      });
    const runtime = port({
      list: vi.fn(list),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    controller.setQuery({ q: '성수', primary: 'CAFE', execution: 'ALL', sort: 'NAME' });
    completions[0]?.({ kind: 'success', value: EMPTY });
    completions[1]?.({
      kind: 'success',
      value: {
        ...EMPTY,
        query: { ...EMPTY.query, category: 'CAFE', sort: 'NAME' },
      },
    });
    await flush();
    expect(controller.snapshot().query).toEqual({
      q: '성수',
      primary: 'CAFE',
      execution: 'ALL',
      sort: 'NAME',
    });
  });

  it('resets scroll only for a replacement query and retains it for same-query refresh', async () => {
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();
    controller.setScrollOffset(480);
    controller.setQuery({ ...controller.snapshot().query, q: '성수' });
    expect(controller.snapshot().scrollOffset).toBe(0);
    await flush();
    controller.setScrollOffset(240);
    controller.refresh();
    expect(controller.snapshot().scrollOffset).toBe(240);
  });

  it('does not notify for duplicate, invalid, or disposed scroll positions', () => {
    const controller = new NativeArchiveListController(1, port());
    const listener = vi.fn();
    controller.subscribe(listener);
    const original = controller.snapshot();
    for (const value of [0, -1, Number.NaN, Number.POSITIVE_INFINITY]) {
      controller.setScrollOffset(value);
    }
    expect(controller.snapshot()).toBe(original);
    expect(listener).not.toHaveBeenCalled();

    controller.setScrollOffset(240);
    const settled = controller.snapshot();
    controller.setScrollOffset(240);
    expect(controller.snapshot()).toBe(settled);
    expect(listener).toHaveBeenCalledOnce();
    controller.dispose();
    controller.setScrollOffset(480);
    expect(controller.snapshot().scrollOffset).toBe(0);
  });

  it('deduplicates an opaque append cursor and card identities', async () => {
    let resolveAppend!: (value: Awaited<ReturnType<NativeArchiveListRuntimePort['list']>>) => void;
    const runtime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockImplementationOnce(
          () =>
            new Promise((resolve) => {
              resolveAppend = resolve;
            }),
        ),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();

    const first = controller.append();
    const duplicate = controller.append();
    expect(runtime.list).toHaveBeenCalledTimes(2);
    resolveAppend({
      kind: 'success',
      value: { ...PAGE, items: [CARD], page: { limit: 20, nextCursor: null } },
    });
    await Promise.all([first, duplicate]);
    expect(controller.snapshot().items).toEqual([CARD]);
    expect(controller.snapshot().append).toBe('end');
    await controller.append();
    expect(runtime.list).toHaveBeenCalledTimes(2);
  });

  it('stops same-cursor and cyclic-cursor pagination without issuing a cursor twice', async () => {
    const sameCursorRuntime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'success', value: PAGE }),
    });
    const sameCursor = new NativeArchiveListController(1, sameCursorRuntime);
    sameCursor.setVisible(true);
    await flush();
    await sameCursor.append();
    expect(sameCursor.snapshot().append).toBe('refresh');
    await sameCursor.append();
    expect(sameCursorRuntime.list).toHaveBeenCalledTimes(2);

    const pageB = { ...PAGE, page: { limit: 20, nextCursor: 'opaque-b' } };
    const cyclicList = vi
      .fn<NativeArchiveListRuntimePort['list']>()
      .mockResolvedValueOnce({ kind: 'success', value: PAGE })
      .mockResolvedValueOnce({ kind: 'success', value: pageB })
      .mockResolvedValueOnce({ kind: 'success', value: PAGE });
    const cyclicRuntime = port({ list: cyclicList });
    const cyclic = new NativeArchiveListController(1, cyclicRuntime);
    cyclic.setVisible(true);
    await flush();
    await cyclic.append();
    await cyclic.append();
    expect(cyclic.snapshot().append).toBe('refresh');
    expect(cyclicList.mock.calls.map(([query]) => query.cursor)).toEqual([
      undefined,
      'opaque-next',
      'opaque-b',
    ]);
  });

  it('replays an ambiguous favorite with the exact frozen key, revision and desired value', async () => {
    const favorite = vi
      .fn<NativeArchiveListRuntimePort['favorite']>()
      .mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: true })
      .mockResolvedValueOnce({
        kind: 'success',
        value: {
          schemaVersion: 'pinpop-saved-place-library-favorite.v1',
          cardId: CARD.cardId,
          favorite: true,
          revision: 4,
        },
      });
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      favorite,
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();

    await controller.favorite(CARD);
    expect(controller.snapshot().frozenMutations).toMatchObject([
      {
        action: 'favorite',
        cardId: CARD.cardId,
        displayName: CARD.displayName,
        revision: 3,
        favorite: true,
        idempotencyKey: '19500000-0000-4000-8000-000000000002',
      },
    ]);
    controller.retryFrozen(CARD.cardId);
    await flush();
    expect(favorite).toHaveBeenCalledTimes(2);
    expect(favorite.mock.calls[1]?.slice(0, 5)).toEqual(favorite.mock.calls[0]?.slice(0, 5));
  });

  it('blocks duplicate mutation preparation and discards a key that resolves after hiding', async () => {
    let resolveKey!: (value: string) => void;
    const createIdempotencyKey = vi.fn(
      () =>
        new Promise<string>((resolve) => {
          resolveKey = resolve;
        }),
    );
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      createIdempotencyKey,
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();

    const first = controller.favorite(CARD);
    const duplicate = controller.favorite(CARD);
    expect(createIdempotencyKey).toHaveBeenCalledTimes(1);
    controller.setVisible(false);
    resolveKey('19500000-0000-4000-8000-000000000003');
    await Promise.all([first, duplicate]);
    controller.setVisible(true);
    await flush();
    expect(runtime.favorite).not.toHaveBeenCalled();
  });

  it.each(['favorite', 'remove'] as const)(
    'surfaces a retryable notice when %s idempotency preparation fails',
    async (action) => {
      const runtime = port({
        list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
        createIdempotencyKey: vi.fn(async () => {
          throw new Error('secure random unavailable');
        }),
      });
      const controller = new NativeArchiveListController(1, runtime);
      controller.setVisible(true);
      await flush();

      await controller[action](CARD);

      expect(runtime[action]).not.toHaveBeenCalled();
      expect(controller.snapshot()).toMatchObject({
        frozenMutations: [],
        pendingCardIds: [],
        notice: { tone: 'error', message: '요청을 준비하지 못했어요. 다시 시도해 주세요.' },
      });
      await controller[action](CARD);
      expect(runtime.createIdempotencyKey).toHaveBeenCalledTimes(2);
    },
  );

  it('keeps an in-flight mutation frozen across background and never auto-replays it', async () => {
    let resolveFavorite!: (
      value: Awaited<ReturnType<NativeArchiveListRuntimePort['favorite']>>,
    ) => void;
    const favorite = vi.fn<NativeArchiveListRuntimePort['favorite']>(
      () =>
        new Promise((resolve) => {
          resolveFavorite = resolve;
        }),
    );
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      favorite,
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();

    const pending = controller.favorite(CARD);
    await flush();
    controller.setVisible(false);
    expect(controller.snapshot().frozenMutations).toHaveLength(1);
    resolveFavorite({ kind: 'transport', outcomeUnknown: true });
    await pending;
    controller.setVisible(true);
    await flush();
    expect(favorite).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().frozenMutations).toHaveLength(1);
  });

  it('reconciles a frozen mutation only from an authoritative resumed first page', async () => {
    const confirmedFavorite = {
      ...PAGE,
      items: [{ ...CARD, favorite: true, revision: 4 }],
      page: { limit: 20, nextCursor: null },
    };
    const runtime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'success', value: confirmedFavorite }),
      favorite: vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();
    await controller.favorite(CARD);
    expect(controller.snapshot().frozenMutations).toHaveLength(1);
    controller.setVisible(false);
    controller.setVisible(true);
    await flush();
    expect(controller.snapshot().frozenMutations).toHaveLength(0);

    const pageOutside = { ...EMPTY, page: { limit: 20, nextCursor: 'more' } };
    const removalRuntime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'success', value: pageOutside }),
      remove: vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const),
    });
    const removal = new NativeArchiveListController(1, removalRuntime);
    removal.setVisible(true);
    await flush();
    await removal.remove(CARD);
    removal.setVisible(false);
    removal.setVisible(true);
    await flush();
    expect(removal.snapshot().frozenMutations).toHaveLength(1);

    const confirmedRemovalRuntime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'success', value: EMPTY }),
      remove: vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const),
    });
    const confirmedRemoval = new NativeArchiveListController(1, confirmedRemovalRuntime);
    confirmedRemoval.setVisible(true);
    await flush();
    await confirmedRemoval.remove(CARD);
    confirmedRemoval.setVisible(false);
    confirmedRemoval.setVisible(true);
    await flush();
    expect(confirmedRemoval.snapshot().frozenMutations).toHaveLength(0);

    const filteredEmpty = {
      ...EMPTY,
      query: { ...EMPTY.query, favoriteOnly: true },
    };
    const filteredRuntime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'success', value: filteredEmpty }),
      remove: vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const),
    });
    const filtered = new NativeArchiveListController(1, filteredRuntime);
    filtered.setVisible(true);
    await flush();
    await filtered.remove(CARD);
    filtered.setQuery({ q: null, primary: 'FAVORITE', execution: 'ALL', sort: 'RECENT' });
    await flush();
    expect(filtered.snapshot().frozenMutations).toHaveLength(1);
  });

  it.each(['favorite', 'remove'] as const)(
    'keeps an orphaned filtered %s attempt explicitly retryable with its exact tuple',
    async (action) => {
      const mutation = vi
        .fn<NativeArchiveListRuntimePort[typeof action]>()
        .mockResolvedValue({ kind: 'transport', outcomeUnknown: true });
      const filteredEmpty = {
        ...EMPTY,
        query: { ...EMPTY.query, favoriteOnly: true },
      };
      const runtime = port({
        list: vi
          .fn<NativeArchiveListRuntimePort['list']>()
          .mockResolvedValueOnce({ kind: 'success', value: PAGE })
          .mockResolvedValueOnce({ kind: 'success', value: filteredEmpty }),
        [action]: mutation,
      });
      const controller = new NativeArchiveListController(1, runtime);
      controller.setVisible(true);
      await flush();

      await controller[action](CARD);
      controller.setQuery({ q: null, primary: 'FAVORITE', execution: 'ALL', sort: 'RECENT' });
      await flush();

      expect(controller.snapshot().items).toEqual([]);
      expect(selectOrphanedNativeArchiveMutations(controller.snapshot())).toMatchObject([
        {
          action,
          cardId: CARD.cardId,
          displayName: CARD.displayName,
          revision: CARD.revision,
          idempotencyKey: '19500000-0000-4000-8000-000000000002',
        },
      ]);
      controller.retryFrozen(CARD.cardId);
      await flush();
      expect(mutation).toHaveBeenCalledTimes(2);
      expect(mutation.mock.calls[1]?.slice(0, action === 'favorite' ? 5 : 4)).toEqual(
        mutation.mock.calls[0]?.slice(0, action === 'favorite' ? 5 : 4),
      );
    },
  );

  it('removes a server-confirmed absent card even when the count refresh fails', async () => {
    const runtime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'transport', outcomeUnknown: false }),
      remove: vi.fn(
        async () =>
          ({
            kind: 'problem',
            problem: {
              type: 'https://pinpop.example/problems/saved-place-library',
              title: 'Saved place library request failed',
              status: 404,
              code: 'SAVED_PLACE_LIBRARY_NOT_FOUND',
              retryable: false,
            },
          }) as const,
      ),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();
    controller.openSheet({ kind: 'delete', cardId: CARD.cardId });
    await controller.remove(CARD);
    expect(controller.snapshot()).toMatchObject({
      phase: 'error',
      invalidated: true,
      items: [],
      response: PAGE,
      sheet: null,
    });
    controller.setVisible(false);
    controller.setVisible(true);
    await flush();
    expect(runtime.list).toHaveBeenCalledTimes(3);
  });

  it('never routes a heart retry into a frozen removal attempt', async () => {
    const remove = vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const);
    const favorite = vi.fn(async () => ({ kind: 'transport', outcomeUnknown: true }) as const);
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      favorite,
      remove,
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();
    await controller.remove(CARD);
    controller.closeSheet();
    controller.retryFrozenFavorite(CARD.cardId);
    await flush();
    expect(remove).toHaveBeenCalledTimes(1);
    expect(favorite).not.toHaveBeenCalled();
    expect(controller.snapshot().frozenMutations).toMatchObject([{ action: 'remove' }]);
  });

  it('aborts a keyword request when its sheet closes and ignores the late response', async () => {
    let resolveKeywords!: (
      value: Awaited<ReturnType<NativeArchiveListRuntimePort['keywords']>>,
    ) => void;
    let keywordSignal!: AbortSignal;
    const keywords: NativeArchiveListRuntimePort['keywords'] = (_cardId, _afterAuth, signal) =>
      new Promise((resolve) => {
        keywordSignal = signal;
        resolveKeywords = resolve;
      });
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      keywords: vi.fn(keywords),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();

    const pending = controller.openKeywords(CARD.cardId);
    await flush();
    controller.closeSheet();
    expect(keywordSignal.aborted).toBe(true);
    resolveKeywords({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-library-keywords.v1',
        cardId: CARD.cardId,
        keywords: ['늦은 응답'],
        totalCount: 1,
      },
    });
    await pending;
    expect(controller.snapshot()).toMatchObject({ sheet: null, keywords: 'idle' });
  });

  it('closes a card sheet and aborts keyword work when a first-page replacement removes it', async () => {
    let keywordSignal!: AbortSignal;
    let finishKeywords!: (
      value: Awaited<ReturnType<NativeArchiveListRuntimePort['keywords']>>,
    ) => void;
    const runtime = port({
      list: vi
        .fn<NativeArchiveListRuntimePort['list']>()
        .mockResolvedValueOnce({ kind: 'success', value: PAGE })
        .mockResolvedValueOnce({ kind: 'success', value: EMPTY }),
      keywords: vi.fn(
        (_cardId, _afterAuth, signal) =>
          new Promise<Awaited<ReturnType<NativeArchiveListRuntimePort['keywords']>>>((resolve) => {
            keywordSignal = signal;
            finishKeywords = resolve;
          }),
      ),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();

    const keywordRequest = controller.openKeywords(CARD.cardId);
    await vi.waitFor(() => expect(runtime.keywords).toHaveBeenCalledOnce());
    expect(controller.snapshot()).toMatchObject({
      sheet: { kind: 'keywords', cardId: CARD.cardId },
      keywords: 'loading',
    });

    controller.refresh();
    await flush();
    expect(keywordSignal.aborted).toBe(true);
    expect(controller.snapshot()).toMatchObject({ sheet: null, keywords: 'idle', items: [] });

    finishKeywords({
      kind: 'success',
      value: {
        schemaVersion: 'pinpop-saved-place-library-keywords.v1',
        cardId: CARD.cardId,
        keywords: ['stale'],
        totalCount: 1,
      },
    });
    await keywordRequest;
    expect(controller.snapshot()).toMatchObject({ sheet: null, keywords: 'idle', items: [] });
  });

  it('preserves an initial session-confirmation projection until explicit confirm and retry', async () => {
    const list = vi
      .fn<NativeArchiveListRuntimePort['list']>()
      .mockResolvedValueOnce({
        kind: 'auth',
        projection: {
          result: 'retryable',
          cleanup: 'none',
          action: 'confirm-session',
          retryNotBeforeEpochMs: null,
        },
      })
      .mockResolvedValueOnce({ kind: 'success', value: PAGE });
    const runtime = port({ list, confirmSession: vi.fn(async () => true) });
    const controller = new NativeArchiveListController(7, runtime);
    controller.setVisible(true);
    await flush();

    const recovery = controller.snapshot().authRecoveries[0]!;
    expect(recovery).toMatchObject({
      key: 'initial',
      projection: { result: 'retryable', action: 'confirm-session' },
      target: { kind: 'initial', retain: false },
    });
    controller.activateAuthRecovery(recovery.key);
    await flush();
    expect(runtime.confirmSession).toHaveBeenCalledWith(7);
    expect(list).toHaveBeenCalledTimes(1);
    expect(controller.snapshot().authRecoveries[0]?.projection).toMatchObject({
      result: 'retryable',
      action: 'retry',
    });

    controller.activateAuthRecovery('initial');
    await flush();
    expect(list).toHaveBeenCalledTimes(2);
    expect(controller.snapshot()).toMatchObject({ phase: 'loaded', authRecoveries: [] });
  });

  it('enforces retry-after admission and replays the exact append query at the boundary', async () => {
    let now = 499;
    const nextPage = { ...EMPTY, page: { limit: 20, nextCursor: null } };
    const list = vi
      .fn<NativeArchiveListRuntimePort['list']>()
      .mockResolvedValueOnce({ kind: 'success', value: PAGE })
      .mockResolvedValueOnce({
        kind: 'auth',
        projection: {
          result: 'retryable',
          cleanup: 'none',
          action: 'retry',
          retryNotBeforeEpochMs: 500,
        },
      })
      .mockResolvedValueOnce({ kind: 'success', value: nextPage });
    const runtime = port({ list, now: () => now });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();
    await controller.append();

    const recovery = controller.snapshot().authRecoveries[0]!;
    expect(recovery).toMatchObject({
      projection: { action: 'retry', retryNotBeforeEpochMs: 500 },
      target: { kind: 'append', cursor: 'opaque-next' },
    });
    controller.activateAuthRecovery(recovery.key);
    await flush();
    expect(list).toHaveBeenCalledTimes(2);
    expect(controller.snapshot().notice?.message).toBe('잠시 후 다시 시도해 주세요.');

    now = 500;
    controller.activateAuthRecovery(recovery.key);
    await flush();
    expect(list).toHaveBeenCalledTimes(3);
    expect(list.mock.calls[2]?.[0]).toEqual(list.mock.calls[1]?.[0]);
  });

  it('routes a keyword policy projection through policy handoff without a blind retry', async () => {
    const keywords = vi.fn<NativeArchiveListRuntimePort['keywords']>(async () => ({
      kind: 'auth',
      projection: {
        result: 'auth-required',
        cleanup: 'none',
        action: 'show-policy-consent',
      },
    }));
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      keywords,
    });
    const controller = new NativeArchiveListController(5, runtime);
    controller.setVisible(true);
    await flush();
    await controller.openKeywords(CARD.cardId);

    const recovery = controller.snapshot().authRecoveries[0]!;
    expect(recovery.target).toEqual({ kind: 'keywords', cardId: CARD.cardId });
    controller.activateAuthRecovery(recovery.key);
    await flush();
    expect(runtime.requestAuthHandoff).toHaveBeenCalledWith('show-policy-consent', 5);
    expect(keywords).toHaveBeenCalledTimes(1);
  });

  it('freezes the exact mutation tuple while routing a login-required projection', async () => {
    const favorite = vi.fn<NativeArchiveListRuntimePort['favorite']>(async () => ({
      kind: 'auth',
      projection: {
        result: 'auth-required',
        cleanup: 'none',
        action: 'login',
      },
    }));
    const runtime = port({
      list: vi.fn(async () => ({ kind: 'success', value: PAGE }) as const),
      favorite,
    });
    const controller = new NativeArchiveListController(9, runtime);
    controller.setVisible(true);
    await flush();
    await controller.favorite(CARD);

    expect(controller.snapshot().frozenMutations).toMatchObject([
      {
        action: 'favorite',
        cardId: CARD.cardId,
        favorite: true,
        revision: CARD.revision,
        idempotencyKey: '19500000-0000-4000-8000-000000000002',
      },
    ]);
    const recovery = controller.snapshot().authRecoveries[0]!;
    controller.retryFrozenFavorite(CARD.cardId);
    await flush();
    expect(runtime.requestAuthHandoff).toHaveBeenCalledWith('login', 9);
    expect(favorite).toHaveBeenCalledTimes(1);
    expect(recovery.target).toMatchObject({ kind: 'mutation', attempt: { cardId: CARD.cardId } });
  });

  it('does not run automatic auth recovery for a stale hidden list request', async () => {
    let resolveList!: (value: Awaited<ReturnType<NativeArchiveListRuntimePort['list']>>) => void;
    const list: NativeArchiveListRuntimePort['list'] = () =>
      new Promise((resolve) => {
        resolveList = resolve;
      });
    const runtime = port({
      list: vi.fn(list),
    });
    const controller = new NativeArchiveListController(1, runtime);
    controller.setVisible(true);
    await flush();
    controller.setVisible(false);
    resolveList({
      kind: 'auth',
      projection: {
        result: 'auto-auth-once',
        cleanup: 'none',
        operation: 'refresh',
        replayExactQueryOnSuccess: true,
        maxAttempts: 1,
      },
    });
    await flush();
    expect(runtime.recoverAuth).not.toHaveBeenCalled();
  });
});


it('suppression removes cached keywords without a GET; a fresh row survives delayed visibility effects',async()=>{
  const store=new NaverDirectVisibility(()=>{}),start=store.snapshot('a');
  const runtime=port({currentNaverVisibility:()=>store.snapshot('a'),list:vi.fn<NativeArchiveListRuntimePort['list']>(async()=>({kind:'success',value:PAGE,publication:store.stamp('library',[CARD.cardId])}))});
  const controller=new NativeArchiveListController(7,runtime);controller.setVisible(true);await flush();
  expect(controller.snapshot().items[0]!.displayKeywords).toEqual(CARD.displayKeywords);
  store.accept(start,CARD.cardId,'detail',true);const hidden=store.snapshot('a');controller.applyNaverVisibility(hidden);
  expect(controller.snapshot().items[0]).toMatchObject({displayKeywords:[],favorite:CARD.favorite,revision:CARD.revision});
  expect(runtime.list).toHaveBeenCalledOnce();
  controller.refresh();await flush();controller.applyNaverVisibility(hidden);
  expect(controller.snapshot().items[0]!.displayKeywords).toEqual(CARD.displayKeywords);controller.dispose();
});


it('advertises venue tabs only for the live reply and applies the rollback page in place of an append', async () => {
  const base = {...EMPTY, schemaVersion: 'saved-place-library.neutral.v2' as const,
    dataEpoch: '19500000-0000-4000-8000-000000000004', query: {...EMPTY.query, regionCode: null}};
  const venue = {...base, venueFilters: true as const, query: {...base.query, category: 'HOTEL' as const},
    page: {limit: 20, nextCursor: 'pplq1.test.x.y'}};
  const list = vi.fn()
    .mockResolvedValueOnce({kind: 'success', value: {...base, venueFilters: true}})
    .mockResolvedValueOnce({kind: 'success', value: venue})
    .mockResolvedValueOnce({kind: 'success', value: base});
  const controller = new NativeArchiveListController(1, port({list}));
  expect(controller.snapshot().venueFilters).toBeFalsy();
  controller.setVisible(true);
  await flush();
  expect(controller.snapshot().venueFilters).toBe(true);
  controller.setQuery({q: '서울 호텔', primary: 'HOTEL', execution: 'ALL', sort: 'NAME'});
  await flush();
  expect(list).toHaveBeenLastCalledWith(expect.objectContaining({category: 'HOTEL', q: '서울 호텔', sort: 'NAME'}), false, expect.any(AbortSignal));
  expect(controller.snapshot().venueFilters).toBe(true);
  controller.setScrollOffset(100);
  await controller.append();
  expect(list).toHaveBeenLastCalledWith(expect.objectContaining({category: 'HOTEL', cursor: 'pplq1.test.x.y'}), false, expect.any(AbortSignal));
  expect(controller.snapshot()).toMatchObject({phase: 'loaded', venueFilters: false,
    query: {q: '서울 호텔', primary: 'ALL', sort: 'NAME'}, append: 'end', scrollOffset: 0, scrollResetGeneration: 1});
  controller.dispose();
});

it('does not resurrect venue tabs from an aborted older query', async () => {
  let resolveOld!: (result: unknown) => void;
  const list = vi.fn()
    .mockImplementationOnce(() => new Promise(resolve => {resolveOld = resolve;}))
    .mockResolvedValueOnce({kind: 'success', value: EMPTY});
  const controller = new NativeArchiveListController(1, port({list}));
  controller.setVisible(true);
  controller.setQuery({q: '새 장소', primary: 'ALL', execution: 'ALL', sort: 'RECENT'});
  await flush();
  resolveOld({kind: 'success', value: {...EMPTY, venueFilters: true}});
  await flush();
  expect((list.mock.calls[0]?.[2] as AbortSignal).aborted).toBe(true);
  expect(controller.snapshot()).toMatchObject({phase: 'loaded', venueFilters: false, query: {q: '새 장소'}});
  controller.dispose();
});

it('keeps idle Archive cards mounted through repeated shared updates while invalidating keywords and cursors', async () => {
  const pending: Array<(value: any) => void> = [];
  const runtime = port({list: vi.fn().mockResolvedValueOnce({kind: 'success', value: PAGE})
    .mockImplementation(() => new Promise(resolve => pending.push(resolve)))});
  const controller = new NativeArchiveListController(4, runtime);
  controller.setVisible(true); await flush();
  controller.setScrollOffset(120);
  const generation = controller.snapshot().imageGeneration;
  const visibleIds: string[][] = [];
  controller.subscribe(() => visibleIds.push(controller.snapshot().items.map(item => item.cardId)));
  for (let cycle = 0; cycle < 3; cycle++) {
    controller.invalidateShared(); controller.invalidateShared(); await flush();
    expect(controller.snapshot()).toMatchObject({phase: 'loaded', scrollOffset: 120,
      imageGeneration: generation, items: [{cardId: CARD.cardId, displayKeywords: [], keywordCount: 0}],
      response: {page: {nextCursor: null}}});
    const calls = vi.mocked(runtime.list).mock.calls.length;
    await controller.append();
    expect(runtime.list).toHaveBeenCalledTimes(calls);
    pending.shift()!({kind: 'success', value: PAGE}); await flush();
  }
  expect(visibleIds.length).toBeGreaterThan(0);
  expect(visibleIds.every(ids => ids.length === 1 && ids[0] === CARD.cardId)).toBe(true);
  expect(runtime.list).toHaveBeenCalledTimes(4);
  controller.dispose();
});

it('clears keyword-dependent search matches when shared data is invalidated', async () => {
  const runtime = port({list: vi.fn(async () => ({kind: 'success', value: PAGE}) as const)});
  const controller = new NativeArchiveListController(4, runtime);
  controller.setVisible(true); await flush();
  controller.setQuery({...controller.snapshot().query, q: '디저트'}); await flush();
  vi.mocked(runtime.list).mockImplementation(() => new Promise(() => {}));
  controller.invalidateShared(); await flush();
  expect(controller.snapshot().items).toEqual([]);
  expect(controller.snapshot().response).toBeNull();
  controller.dispose();
});
