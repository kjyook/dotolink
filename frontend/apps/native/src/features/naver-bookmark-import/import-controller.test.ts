import { describe, expect, it, vi } from 'vitest';
import { naverBookmarkImportContract as wire } from '@pinpop/shared';
import { NaverImportController, type ImportOwner, type NaverImportPort } from './import-controller';
import { advanceAndroidNaverOwner, bindAndroidNaverShare, isNaverShareSource } from '../share-intent/naver-import-entry';

const url = 'https://naver.me/abcdefgh';
const at = Date.parse('2026-11-09T00:00:00Z');
const id = (n: number) => `10000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const encode = (value: unknown) => new TextEncoder().encode(JSON.stringify(value));
const expiresAt = new Date(at + 1_800_000).toISOString();
const snapshot = (length: number, partial = false, snapshotId = id(5000)) => wire.parseNaverImportPreview(encode({
  schemaVersion: 'naver-bookmark-import.v1', snapshotId, observedAt: new Date(at).toISOString(), expiresAt,
  listTitle: '합성 목록', reportedCount: partial ? length + 2 : length, collectedCount: length,
  completeness: partial ? 'PARTIAL' : 'COMPLETE', selectionScope: partial ? 'OBSERVED_ROWS' : 'COMPLETE_LIST',
  reason: partial ? 'FETCH_INCOMPLETE' : null,
  items: Array.from({ length }, (_, position) => ({ itemId: id(position + 1), position, name: `장소 ${position}`, address: '서울 예시 주소',
    eligibility: 'IMPORTABLE', reason: null, itemToken: `token-${position}` })),
}));
const resolved = wire.parseNaverImportResolution(encode({ state: 'READY', reason: null,
  saveRequest: { saveProof: `ppsp1.test.AAAAAAAAAAAAAAAA.${'A'.repeat(24)}`, selectedCandidateIds: ['candidate'], identityChoices: [] },
  saveAuthorizationToken: 'fixture', dataEpoch: id(5001), expiresAt,
}));
const success = <T,>(value: T) => ({ kind: 'success' as const, value });

function fixture(length: number, partial = false) {
  const clock = { now: at };
  const owner: { current: ImportOwner | null } = { current: { principal: 1, dataEpoch: id(5001) } };
  const calls: string[] = [];
  let keys = 6000;
  const preview = vi.fn<NaverImportPort['preview']>().mockResolvedValue(success(snapshot(length, partial)));
  const resolve = vi.fn<NaverImportPort['resolve']>().mockImplementation(async (token) => { calls.push(token); return success(resolved); });
  const save = vi.fn<NaverImportPort['save']>().mockImplementation(async (rows) => {
    calls.push(`save:${rows.length}`);
    return success(rows.map((row) => ({ itemId: row.itemId, state: 'SAVED', cardId: row.itemId, placeId: id(5002), revision: 1 })));
  });
  const saved = vi.fn();
  const controller = new NaverImportController({ owner: () => owner.current, now: () => clock.now,
    preview, resolve, save, createKey: async () => id(++keys), saved });
  const load = async () => { controller.open(); controller.editInput(url); await controller.load(); };
  return { controller, preview, resolve, save, saved, load, calls, owner, clock };
}

describe('Naver import selection and saved-row lifecycle', () => {
  it('shows the list first and saves selected ready rows while the next resolve is pending', async () => {
    const f = fixture(3);
    let resolveSecond!: (response: Awaited<ReturnType<NaverImportPort['resolve']>>) => void;
    f.resolve.mockImplementation((token) => {
      f.calls.push(token);
      return token === 'token-1' ? new Promise((resolve) => { resolveSecond = resolve; })
        : Promise.resolve(success(resolved));
    });
    await f.load();
    expect(f.controller.getSnapshot().phase).toBe('list');
    await vi.waitFor(() => expect(f.calls).toEqual(['token-0', 'token-1']));
    f.controller.toggle(id(1));
    f.controller.toggle(id(2));
    const saving = f.controller.save();
    await vi.waitFor(() => expect(f.calls).toEqual(['token-0', 'token-1', 'save:1']));
    resolveSecond(success(resolved));
    await saving;
    expect(f.calls).toEqual(['token-0', 'token-1', 'save:1', 'save:1']);
  });

  it('limits speculative confirmation to ten of 1000 rows and saves 100 selected rows in ten-row batches', async () => {
    const f = fixture(1000);
    await f.load();
    await vi.waitFor(() => expect(f.resolve).toHaveBeenCalledTimes(10));
    for (let n = 1; n <= 100; n += 1) f.controller.toggle(id(n));
    await f.controller.save();
    expect(f.resolve).toHaveBeenCalledTimes(100);
    expect(f.save).toHaveBeenCalledTimes(10);
    expect(f.save.mock.calls.every(([rows]) => rows.length === 10)).toBe(true);
    expect(f.saved.mock.calls.flatMap(([rows]) => rows)).toHaveLength(100);
  });

  it('keeps 1000 source positions and refuses an oversized selection without altering the existing choice', async () => {
    const f = fixture(1000, false);
    await f.load();
    expect(f.controller.getSnapshot().snapshot?.items.at(-1)?.position).toBe(999);
    expect(f.controller.getSnapshot().selected).toEqual([]);
    f.controller.toggle(id(900));
    f.controller.toggleAll();
    expect(f.controller.getSnapshot().selected).toEqual([id(900)]);
    await f.controller.save();
    expect(f.calls).toEqual(['token-899', 'save:1']);
  });

  it('saves observed rows immediately, and atomically replaces a successful reload with zero selections', async () => {
    const f = fixture(3, true);
    await f.load();
    f.controller.toggle(id(1));
    f.preview.mockResolvedValueOnce({ kind: 'unobserved' });
    await f.controller.load();
    expect(f.controller.getSnapshot().selected).toEqual([id(1)]);
    f.preview.mockResolvedValueOnce(success(snapshot(2, true, id(5003))));
    await f.controller.load();
    expect(f.controller.getSnapshot().selected).toEqual([]);
    expect(f.controller.getSnapshot().snapshot?.snapshotId).toBe(id(5003));
    f.controller.toggle(id(2));
    await f.controller.save();
    expect(f.calls).toEqual(['token-1', 'save:1']);
    expect(f.controller.getSnapshot().snapshot?.selectionScope).toBe('OBSERVED_ROWS');
  });

  it('locks old rows after a response proves access was revoked', async () => {
    const f = fixture(3, true);
    await f.load();
    f.controller.toggleAll();
    f.preview.mockResolvedValueOnce({ kind: 'problem', status: 403, code: 'IMPORT_ACCESS_DENIED', retryAt: null });
    await f.controller.load();
    await f.controller.save();
    expect(f.controller.getSnapshot()).toMatchObject({ phase: 'error', snapshot: null, selected: [] });
    expect(f.resolve).not.toHaveBeenCalled();
  });

  it('never resolves NONE or unavailable rows and keeps an unknown total usable', async () => {
    const f = fixture(2, true);
    f.preview.mockResolvedValueOnce(success({ ...snapshot(2, true), reportedCount: null,
      items: snapshot(2, true).items.map((item, index) => index === 0 ? item : {
        ...item, eligibility: 'UNAVAILABLE', reason: 'UNAVAILABLE', itemToken: null,
      }),
    }));
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.calls).toEqual(['token-0', 'save:1']);
    expect(f.controller.getSnapshot().snapshot?.reportedCount).toBeNull();

    f.controller.close();
    f.preview.mockResolvedValueOnce(success({ ...snapshot(2, true), selectionScope: 'NONE',
      items: snapshot(2, true).items.map((item) => ({ ...item, itemToken: null })),
    }));
    await f.load(); f.controller.toggleAll(); f.controller.toggle(id(1)); await f.controller.save();
    expect(f.controller.getSnapshot()).toMatchObject({ phase: 'error', selected: [] });
    expect(f.calls).toEqual(['token-0', 'save:1']);
  });

  it('locks selection during reload and rejects an old response after owner replacement', async () => {
    const f = fixture(2, true);
    await f.load(); f.controller.toggle(id(1));
    let finish!: (response: Awaited<ReturnType<NaverImportPort['preview']>>) => void;
    f.preview.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }));
    const loading = f.controller.load();
    f.controller.toggle(id(2)); f.controller.toggleAll(); await f.controller.save();
    expect(f.controller.getSnapshot().selected).toEqual([id(1)]);
    expect(f.resolve).not.toHaveBeenCalled();
    f.owner.current = { principal: 2, dataEpoch: id(5001) };
    f.controller.syncOwner();
    finish(success(snapshot(2, true, id(5003)))); await loading;
    expect(f.controller.getSnapshot()).toMatchObject({ open: false, snapshot: null, selected: [] });
  });

  it('flushes 10 rows before resolving the eleventh and ignores duplicate presses', async () => {
    const f = fixture(12);
    await f.load();
    f.controller.toggleAll();
    await Promise.all([f.controller.save(), f.controller.save()]);
    expect(f.calls).toEqual([...Array.from({ length: 10 }, (_, n) => `token-${n}`), 'save:10', 'token-10', 'token-11', 'save:2']);
    expect(f.saved).toHaveBeenCalledTimes(2);
  });

  it('stops dispatch when the provider data rights fail during resolution', async () => {
    const f = fixture(3);
    f.resolve.mockResolvedValueOnce(success(resolved)).mockResolvedValueOnce({
      kind: 'problem', status: 503, code: 'PLACE_DATA_RIGHTS_UNAVAILABLE', retryAt: null,
    });
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.resolve).toHaveBeenCalledTimes(2);
    expect(f.save).not.toHaveBeenCalled();
  });

  it('flushes a small ready group before resolving the next row once ten seconds elapse', async () => {
    const f = fixture(3);
    f.resolve.mockImplementationOnce(async () => { f.calls.push('token-0'); return success(resolved); })
      .mockImplementationOnce(async () => {
        f.clock.now += 11_000;
        f.calls.push('token-1');
        return success(resolved);
      });
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.calls).toEqual(['token-0', 'token-1', 'save:2', 'token-2', 'save:1']);
  });

  it('flushes buffered rows on quota, without resolving later selections', async () => {
    const f = fixture(3);
    f.resolve.mockResolvedValueOnce(success(resolved)).mockResolvedValueOnce({ kind: 'problem', status: 429, code: 'RATE_LIMITED', retryAt: at + 30_000 });
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.resolve).toHaveBeenCalledTimes(2);
    expect(f.save.mock.calls[0]?.[0]).toHaveLength(1);
    expect(f.controller.getSnapshot().outcomes).toMatchObject({ [id(1)]: 'SAVED', [id(3)]: 'NOT_ATTEMPTED' });
    await f.controller.save();
    expect(f.resolve).toHaveBeenCalledTimes(2);
  });

  it('flushes the ready row before resolving another when its proof is close to expiry', async () => {
    const f = fixture(2);
    f.resolve.mockImplementationOnce(async () => {
      f.calls.push('token-0');
      return success({ ...resolved, expiresAt: new Date(at + 29_000).toISOString() });
    });
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.calls).toEqual(['token-0', 'save:1', 'token-1', 'save:1']);
  });

  it('only replays unknown rows first and retries known failures without saving successful rows again', async () => {
    const f = fixture(3);
    const saved = (itemId: string) => ({
      itemId, state: 'SAVED' as const, cardId: itemId, placeId: id(5002), revision: 1,
    });
    f.save.mockResolvedValueOnce(success<wire.NaverImportSaveResult[]>([
      saved(id(1)),
      { itemId: id(2), state: 'REJECTED', reason: 'UNAVAILABLE' },
      { itemId: id(3), state: 'UNKNOWN', reason: 'UNAVAILABLE' },
    ]));
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    await f.controller.save();
    await f.controller.save();
    expect(f.save.mock.calls.map(([rows]) => rows.map((row) => row.itemId))).toEqual([
      [id(1), id(2), id(3)], [id(3)], [id(2)],
    ]);
    expect(f.save.mock.calls[1]?.[0][0]).toEqual(f.save.mock.calls[0]?.[0][2]);
    expect(f.controller.getSnapshot().outcomes).toEqual({ [id(1)]: 'SAVED', [id(2)]: 'SAVED', [id(3)]: 'SAVED' });
  });

  it.each(['close', 'background'] as const)('stops new rows during in-flight %s and retains the frozen request', async (action) => {
    const f = fixture(12);
    let finish!: (result: Awaited<ReturnType<NaverImportPort['save']>>) => void;
    f.save.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }));
    await f.load(); f.controller.toggleAll();
    const first = f.controller.save();
    await vi.waitFor(() => expect(f.save).toHaveBeenCalledOnce());
    if (action === 'close') f.controller.close();
    else f.controller.setForeground(false);
    finish({ kind: 'unobserved' });
    await first;
    expect(f.resolve).toHaveBeenCalledTimes(10);
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('UNKNOWN');
    expect(f.controller.getSnapshot().outcomes[id(11)]).toBe('NOT_ATTEMPTED');
    if (action === 'close') expect(f.controller.open()).toBe(true);
    else f.controller.setForeground(true);
    await f.controller.save();
    expect(f.save.mock.calls[1]?.[0]).toEqual(f.save.mock.calls[0]?.[0]);
  });

  it('replays the same frozen rows after timeout, close and expiry before any new resolution', async () => {
    const f = fixture(2);
    f.save.mockResolvedValueOnce({ kind: 'unobserved' });
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('UNKNOWN');
    const frozen = wire.naverImportSaveBody(f.save.mock.calls[0]![0]);
    f.controller.close();
    f.clock.now += 1_800_100;
    expect(f.controller.open()).toBe(true);
    await f.controller.save();
    expect(wire.naverImportSaveBody(f.save.mock.calls[1]![0])).toBe(frozen);
    expect(f.resolve).toHaveBeenCalledTimes(2);
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('SAVED');
  });

  it.each([401, 403])('keeps the frozen save when a %i response may have hidden a receipt', async (status) => {
    const f = fixture(1);
    f.save.mockResolvedValueOnce({ kind: 'problem', status, code: 'AUTH_ACCESS_REVOKED', retryAt: null });
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('UNKNOWN');
    await f.controller.save();
    expect(f.resolve).toHaveBeenCalledOnce();
    expect(f.save.mock.calls[1]?.[0]).toEqual(f.save.mock.calls[0]?.[0]);
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('SAVED');
  });

  it('keeps the original proof when a replay cannot reach an unresolved row', async () => {
    const f = fixture(1);
    f.save.mockResolvedValueOnce({ kind: 'unobserved' });
    f.save.mockResolvedValueOnce(success([{ itemId: id(1), state: 'NOT_ATTEMPTED', reason: 'DEADLINE_EXCEEDED' }]));
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    await f.controller.save();
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('UNKNOWN');
    await f.controller.save();
    expect(f.save.mock.calls[2]?.[0]).toEqual(f.save.mock.calls[0]?.[0]);
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('SAVED');
  });

  it('allows reload after a frozen save is authoritatively rejected by row', async () => {
    const f = fixture(1);
    f.save.mockResolvedValueOnce({ kind: 'unobserved' });
    f.save.mockResolvedValueOnce(success([{ itemId: id(1), state: 'REJECTED', reason: 'TOKEN_INVALID' }]));
    await f.load(); f.controller.toggleAll(); await f.controller.save();
    expect(f.controller.getSnapshot().outcomes[id(1)]).toBe('UNKNOWN');
    await f.controller.save();
    expect(f.save.mock.calls[1]?.[0]).toEqual(f.save.mock.calls[0]?.[0]);
    expect(f.controller.getSnapshot()).toMatchObject({ phase: 'error', outcomes: { [id(1)]: 'REJECTED' } });
    await f.controller.load();
    expect(f.controller.getSnapshot().phase).toBe('list');
    expect(f.preview).toHaveBeenCalledTimes(2);
  });

  it('fences an outgoing owner while a mutation is in flight and ignores its late result', async () => {
    const f = fixture(1);
    let finish!: (result: Awaited<ReturnType<NaverImportPort['save']>>) => void;
    f.save.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }));
    await f.load(); f.controller.toggleAll();
    const saving = f.controller.save();
    await vi.waitFor(() => expect(f.save).toHaveBeenCalledOnce());
    f.owner.current = { principal: 2, dataEpoch: id(5001) };
    f.controller.syncOwner();
    expect(f.controller.open()).toBe(false);
    finish(success([{ itemId: id(1), state: 'SAVED', cardId: id(1), placeId: id(5002), revision: 1 }]));
    await saving;
    expect(f.saved).not.toHaveBeenCalled();
    expect(f.controller.getSnapshot()).toMatchObject({ open: false, snapshot: null, input: '' });
    expect(f.controller.open()).toBe(true);
  });
});

it('keeps Naver shares separate from Instagram and discards stale Android ownership', () => {
  expect(isNaverShareSource(url)).toBe(true);
  expect(isNaverShareSource('https://www.instagram.com/p/ABCDE/')).toBe(false);
  expect(isNaverShareSource('https://naver.me.evil.test/abcdefgh')).toBe(false);
  const entry = { url, createdAt: at, owner: null, revision: 1 };
  const bound = bindAndroidNaverShare(entry, 10, 'NAVER_V1', 'authenticated', at)!;
  expect(bound.owner).toBe(10);
  expect(bindAndroidNaverShare(bound, 11, 'NAVER_V1', 'authenticated', at)).toBeNull();
  expect(bindAndroidNaverShare(bound, null, 'NAVER_V1', 'logging-out', at)).toBeNull();
  expect(bindAndroidNaverShare(entry, 10, 'NAVER_V1', 'authenticated', at - 1)).toBeNull();
  expect(bindAndroidNaverShare(entry, 10, 'NAVER_V1', 'authenticated', at + 900_000)).toBeNull();
});

it('binds an in-progress Android read to its first owner even before a payload is available', () => {
  const firstOwner = advanceAndroidNaverOwner(null, 1, 'NAVER_V1', 'authenticated');
  expect(firstOwner).toEqual({ owner: 1 });
  expect(advanceAndroidNaverOwner(firstOwner!.owner, null, 'NAVER_V1', 'logging-out')).toBeNull();
  expect(advanceAndroidNaverOwner(firstOwner!.owner, 2, 'NAVER_V1', 'authenticated')).toBeNull();
});
